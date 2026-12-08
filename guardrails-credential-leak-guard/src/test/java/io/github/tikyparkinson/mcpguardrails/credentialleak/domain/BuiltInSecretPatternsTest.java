/*
 * Copyright 2026 TikyParkinson
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.github.tikyparkinson.mcpguardrails.credentialleak.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class BuiltInSecretPatternsTest {

  private static RedactedText redact(String text) {
    return SecretRedactor.redact(text, BuiltInSecretPatterns.defaults(), "result.text[0]");
  }

  @Test
  void shouldExposeElevenPatternsWhenAskedForDefaults() {
    // given / when / then
    assertEquals(11, BuiltInSecretPatterns.defaults().size());
  }

  @Test
  void shouldExposeDistinctIdsWhenAskedForDefaults() {
    // given: ids end up in redaction markers, duplicates would be ambiguous
    List<String> ids = BuiltInSecretPatterns.defaults().stream().map(SecretPattern::id).toList();

    // when / then
    assertEquals(ids.size(), ids.stream().distinct().count());
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "aws-access-key-id  | key AKIAIOSFODNN7EXAMPLE here",
        "openai-api-key     | token sk-proj-abcdefghij1234567890XY",
        "github-token       | ghp_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "slack-token        | xoxb-1234567890-abcdefghij",
        "google-api-key     | AIzaBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB",
        "jwt                | eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjMifQ.dozjgNryP4J3jVm",
        "private-key-block  | -----BEGIN RSA PRIVATE KEY-----",
      })
  void shouldDetectAndRedactWhenSampleContainsKnownCredential(String patternId, String sample) {
    // given / when
    RedactedText redacted = redact(sample);

    // then
    assertEquals(
        List.of(patternId.strip() + "@result.text[0]"),
        redacted.findings().stream().map(SecretFinding::describe).toList());
  }

  @Test
  void shouldKeepMatchBoundsWhenJwtIsEmbeddedInOtherText() {
    String jwt = "eYjabcdef_-.EYJabcdefgh.ABcdef_-";
    String text = "eyJshort.word," + "label" + jwt + "!" + jwt + "?";

    RedactedText redacted = redact(text);

    assertEquals("eyJshort.word,label[REDACTED:jwt]![REDACTED:jwt]?", redacted.sanitizedText());
    assertEquals(2, redacted.findings().size());
    assertEquals(
        1,
        SecretScanner.scan(Map.of("value", text), BuiltInSecretPatterns.defaults(), "arguments")
            .findings()
            .size());
  }

  @Test
  void shouldFinishScanningRepeatedJwtPrefixesAndRedactFollowingToken() {
    String prefix = "eyJ".repeat(40_000);
    String token = "eyJabcdefgh.eyJabcdefgh.abcdefgh";
    String text = prefix + "!" + token;

    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          SecretScanResult scan =
              SecretScanner.scan(
                  Map.of("value", text), BuiltInSecretPatterns.defaults(), "arguments");
          assertEquals(1, scan.findings().size());
          assertEquals(prefix + "![REDACTED:jwt]", redact(text).sanitizedText());
        });
  }

  @Test
  void shouldDetectJwtWhenItIsInsideEncodedText() {
    String jwt = "eyJabcdefgh.eyJabcdefgh.ABcdef_-";
    String encoded = Base64.getEncoder().encodeToString(jwt.getBytes(StandardCharsets.UTF_8));

    RedactedText redacted = redact(encoded);

    assertEquals("[REDACTED:jwt]", redacted.sanitizedText());
    assertEquals(
        List.of(new SecretFinding("jwt", SecretSeverity.CONFIRMED, "result.text[0](base64)")),
        redacted.findings());
    assertEquals(
        List.of(new SecretFinding("jwt", SecretSeverity.CONFIRMED, "arguments.{value#0}(base64)")),
        SecretScanner.scan(Map.of("value", encoded), BuiltInSecretPatterns.defaults(), "arguments")
            .findings());
  }

  @ParameterizedTest(name = "{0} -> {1}")
  @CsvSource(
      delimiter = '|',
      value = {
        "aws_secret_access_key = wJalrXUtnFEMI/K7MDENG/bPxRfiCYEXAMPLEKEY"
            + " | aws_secret_access_key = [REDACTED:aws-secret-access-key]",
        "postgresql://admin:s3cr3t@db:5432/app"
            + " | postgresql://admin:[REDACTED:connection-string-password]@db:5432/app",
        "Authorization: Bearer abcdefghij1234567890"
            + " | Authorization: Bearer [REDACTED:bearer-token]",
        "DB_PASSWORD=hunter2000 | DB_PASSWORD=[REDACTED:credential-assignment]",
      })
  void shouldKeepTheKeyWhenRedactingKeyedCredentials(String sample, String expected) {
    // given: these four patterns must match the key to find the value, but only redact the value
    // when / then
    assertEquals(expected.strip(), redact(sample.strip()).sanitizedText());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "the weather is sunny today",
        "user id 12345 logged in",
        "see https://example.com/docs for help",
        "result: 42 items found",
      })
  void shouldStayQuietWhenTextIsBenign(String benign) {
    // given / when / then
    assertTrue(redact(benign).findings().isEmpty());
  }

  @Test
  void shouldRankKeywordHeuristicAsSuspectedWhenClassifyingPatterns() {
    // given: only the generic assignment pattern is a heuristic; the rest are unmistakable
    List<String> suspected =
        BuiltInSecretPatterns.defaults().stream()
            .filter(pattern -> pattern.severity() == SecretSeverity.SUSPECTED)
            .map(SecretPattern::id)
            .toList();

    // when / then
    assertEquals(List.of("credential-assignment"), suspected);
  }

  @Test
  void shouldRedactEntirePemPrivateKeyBodyAndFooterWhenRedacting() {
    // given: a full multi-line PEM block with surrounding harmless text (H-01)
    String pem =
        """
        before
        -----BEGIN RSA PRIVATE KEY-----
        Proc-Type: 4,ENCRYPTED
        DEK-Info: AES-128-CBC,0123456789ABCDEF

        MIIEpAIBAAKCAQEAsecretBodyLineOne1234567890+/=
        secretBodyLineTwo0987654321==
        -----END RSA PRIVATE KEY-----
        after""";

    // when
    RedactedText redacted = redact(pem);

    // then: header, body and footer are gone; surrounding text survives
    assertEquals("before\n[REDACTED:private-key-block]\nafter", redacted.sanitizedText());
    assertFalse(redacted.sanitizedText().contains("secretBodyLineOne"));
    assertFalse(redacted.sanitizedText().contains("END RSA PRIVATE KEY"));
  }

  @Test
  void shouldReportIncompleteRedactionWhenPemFooterIsMissing() {
    // given: a PEM key truncated before its END footer, followed by prose
    String truncated =
        """
        -----BEGIN OPENSSH PRIVATE KEY-----
        b3BlbnNzaC1rZXktdjEAAAAABG5vbmU=
        ordinary trailing sentence""";

    // when
    RedactedText redacted = redact(truncated);

    // then
    assertFalse(redacted.complete());
    assertEquals("[REDACTED:private-key-block]", redacted.sanitizedText());
    assertFalse(redacted.sanitizedText().contains("b3BlbnNzaC1rZXktdjE"));
  }

  @Test
  void shouldSurviveHostileUnterminatedPemWithoutBacktracking() {
    // given: a large base64-like block broken by non-base64 at the end
    String hostile = "-----BEGIN PRIVATE KEY-----\n" + "A".repeat(50_000) + "!";

    // when
    RedactedText redacted = redact(hostile);

    // then: still detects the header and does not keep the unbounded body
    assertEquals(1, redacted.findings().size());
    assertFalse(redacted.complete());
    assertEquals("[REDACTED:private-key-block]", redacted.sanitizedText());
  }

  @Test
  void shouldLeaveNoTraceOfTheValueWhenRedactingAConnectionString() {
    // given / when
    String sanitized = redact("postgresql://admin:s3cr3t@db:5432/app").sanitizedText();

    // then
    assertFalse(sanitized.contains("s3cr3t"));
  }

  @Test
  void shouldKeepExistingPasswordBoundariesWhenAConnectionStringContainsPunctuation() {
    String text = "MYSQL://user@realm:a:/b😀@db;redis://u:@db MONGODB+SRV://admin:x@host";

    RedactedText redacted = redact(text);

    assertEquals(
        "MYSQL://user@realm:[REDACTED:connection-string-password]@db;redis://u:@db"
            + " MONGODB+SRV://admin:[REDACTED:connection-string-password]@host",
        redacted.sanitizedText());
    assertEquals(2, redacted.findings().size());
  }

  @Test
  void shouldFinishScanningLargeUnterminatedConnectionCandidates() {
    String text = "mysql://user:".repeat((1024 * 1024) / 13);
    List<SecretPattern> patterns = BuiltInSecretPatterns.defaults();

    assertTimeoutPreemptively(
        Duration.ofSeconds(5),
        () -> {
          SecretScanResult scan = SecretScanner.scan(Map.of(text, text), patterns, "arguments");
          assertTrue(scan.complete());
          assertTrue(scan.clean());
          assertEquals(text, redact(text).sanitizedText());
        });
  }

  @Test
  void shouldRedactEncodedConnectionPasswordAfterManyUnterminatedCandidates() {
    String decoded = "mysql://user:".repeat(3700) + " redis://u:sample@host";
    String encoded = Base64.getEncoder().encodeToString(decoded.getBytes(StandardCharsets.UTF_8));

    RedactedText result = redact("payload=" + encoded);

    assertEquals("payload=[REDACTED:connection-string-password]", result.sanitizedText());
    assertEquals(
        List.of("connection-string-password@result.text[0](base64)"),
        result.findings().stream().map(SecretFinding::describe).toList());
  }
}
