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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;

class SecretRedactorTest {

  private static final SecretPattern TOKEN =
      SecretPattern.of("openai", "sk-[A-Za-z0-9]{10,}", SecretSeverity.CONFIRMED);
  private static final SecretPattern ASSIGNMENT =
      SecretPattern.of("assignment", "(password=)(\\S+)", SecretSeverity.SUSPECTED, 2);

  private static String redactedText(String text, List<SecretPattern> patterns) {
    return SecretRedactor.redact(text, patterns, "result.text[0]").sanitizedText();
  }

  @Test
  void shouldReturnTextUnchangedWhenNothingMatches() {
    // given / when
    RedactedText redacted = SecretRedactor.redact("all good", List.of(TOKEN), "result.text[0]");

    // then
    assertEquals("all good", redacted.sanitizedText());
    assertTrue(redacted.findings().isEmpty());
  }

  @Test
  void shouldReplaceWholeMatchWhenPatternHasNoSecretGroup() {
    // given / when / then
    assertEquals(
        "token [REDACTED:openai] used",
        redactedText("token sk-abcdefghij123 used", List.of(TOKEN)));
  }

  @Test
  void shouldKeepTheKeyWhenPatternDeclaresASecretGroup() {
    // given: redacting the whole match would destroy the surrounding structure
    // when / then
    assertEquals(
        "password=[REDACTED:assignment]", redactedText("password=hunter2000", List.of(ASSIGNMENT)));
  }

  @Test
  void shouldLeaveNoTraceOfTheValueWhenRedacting() {
    // given
    String text = "key sk-abcdefghij123 here";

    // when
    String sanitized = redactedText(text, List.of(TOKEN));

    // then
    assertFalse(sanitized.contains("sk-abcdefghij123"));
  }

  @Test
  void shouldReplaceEveryOccurrenceWhenPatternMatchesSeveralTimes() {
    // given / when / then
    assertEquals(
        "[REDACTED:openai] and [REDACTED:openai]",
        redactedText("sk-aaaaaaaaaa11 and sk-bbbbbbbbbb22", List.of(TOKEN)));
  }

  @Test
  void shouldApplyEveryPatternWhenSeveralAreActive() {
    // given / when / then
    assertEquals(
        "[REDACTED:openai] password=[REDACTED:assignment]",
        redactedText("sk-abcdefghij123 password=hunter2000", List.of(TOKEN, ASSIGNMENT)));
  }

  @Test
  void shouldReportOneFindingPerOccurrenceWhenRedacting() {
    // given / when
    RedactedText redacted =
        SecretRedactor.redact(
            "sk-aaaaaaaaaa11 and sk-bbbbbbbbbb22", List.of(TOKEN), "result.text[3]");

    // then
    assertEquals(
        List.of("openai@result.text[3]", "openai@result.text[3]"),
        redacted.findings().stream().map(SecretFinding::describe).toList());
  }

  @Test
  void shouldFallBackToWholeMatchWhenSecretGroupDidNotParticipate() {
    // given: a custom pattern with an optional group must never leave the value in place
    SecretPattern optionalGroup =
        SecretPattern.of("optional", "secret-(x)?([a-z0-9]{6,})", SecretSeverity.CONFIRMED, 1);

    // when
    String sanitized = redactedText("value secret-abc123 end", List.of(optionalGroup));

    // then
    assertEquals("value [REDACTED:optional] end", sanitized);
  }

  @Test
  void shouldReportEveryDetectionAndUseOneMarkerWhenPatternsMatchTheSameRange() {
    SecretPattern broad = SecretPattern.of("broad", "sk-\\S+", SecretSeverity.CONFIRMED);

    RedactedText redacted =
        SecretRedactor.redact("sk-abcdefghij123", List.of(TOKEN, broad), "result.text[0]");

    assertEquals("[REDACTED:openai]", redacted.sanitizedText());
    assertEquals(
        List.of("openai@result.text[0]", "broad@result.text[0]"),
        redacted.findings().stream().map(SecretFinding::describe).toList());
  }

  @Test
  void shouldMergeChainedOverlapsAndKeepAdjacentMatchesSeparate() {
    SecretPattern first = SecretPattern.ofLiteral("first", "CD-EF", SecretSeverity.CONFIRMED);
    SecretPattern left = SecretPattern.ofLiteral("left", "AB-CD", SecretSeverity.CONFIRMED);
    SecretPattern right = SecretPattern.ofLiteral("right", "EF-GH", SecretSeverity.CONFIRMED);
    SecretPattern adjacent = SecretPattern.ofLiteral("adjacent", "IJ", SecretSeverity.CONFIRMED);

    assertEquals(
        "before [REDACTED:first][REDACTED:adjacent] after",
        redactedText("before AB-CD-EF-GHIJ after", List.of(first, left, right, adjacent)));
  }

  @Test
  void shouldMergeOverlapsWithBuiltInConnectionPasswordMatches() {
    SecretPattern connection =
        BuiltInSecretPatterns.defaults().stream()
            .filter(pattern -> pattern.id().equals("connection-string-password"))
            .findFirst()
            .orElseThrow();
    SecretPattern suffix = SecretPattern.ofLiteral("suffix", "word@db", SecretSeverity.CONFIRMED);

    RedactedText redacted =
        SecretRedactor.redact(
            "postgresql://" + "user:" + "pass" + "word@db",
            List.of(connection, suffix),
            "result.text[0]");

    assertEquals(
        "postgresql://user:[REDACTED:connection-string-password]", redacted.sanitizedText());
    assertEquals(
        List.of("connection-string-password@result.text[0]", "suffix@result.text[0]"),
        redacted.findings().stream().map(SecretFinding::describe).toList());
  }

  @Test
  void shouldMergePrivateKeyAndOverlappingSecretSpans() {
    SecretPattern suffix =
        SecretPattern.ofLiteral("suffix", "KEY-----\nafter-secret", SecretSeverity.CONFIRMED);
    String text =
        "before -----BEGIN RSA PRIVATE KEY-----\nbody\n"
            + "-----END RSA PRIVATE KEY-----\nafter-secret end";

    RedactedText redacted =
        SecretRedactor.redact(
            text, List.of(BuiltInSecretPatterns.PRIVATE_KEY, suffix), "result.text[0]");

    assertTrue(redacted.complete());
    assertEquals("before [REDACTED:private-key-block] end", redacted.sanitizedText());
  }

  @Test
  void shouldRedactWholeEncodedPayloadWhenPlainTextMatchOverlapsIt() {
    String encoded =
        Base64.getEncoder().encodeToString("key=sk-abcdefghij123".getBytes(StandardCharsets.UTF_8));
    SecretPattern prefix =
        SecretPattern.ofLiteral("prefix", encoded.substring(0, 8), SecretSeverity.CONFIRMED);

    RedactedText redacted =
        SecretRedactor.redact("blob=" + encoded + " end", List.of(prefix, TOKEN), "result.text[0]");

    assertEquals("blob=[REDACTED:prefix] end", redacted.sanitizedText());
    assertEquals(
        List.of("prefix@result.text[0]", "openai@result.text[0](base64)"),
        redacted.findings().stream().map(SecretFinding::describe).toList());
  }

  @Test
  void shouldFailClosedWhenDirectMatchesOverlapTooManyEncodedCandidates() {
    String candidate = "A".repeat(17);
    SecretPattern direct = SecretPattern.ofLiteral("direct", candidate, SecretSeverity.CONFIRMED);
    String text = (candidate + " ").repeat(257);

    RedactedText redacted = SecretRedactor.redact(text, List.of(direct), "result.text[0]");

    assertFalse(redacted.complete());
    assertEquals("", redacted.sanitizedText());
  }

  @Test
  void shouldRedactEmbeddedBase64AndBase64UrlSecretsWhileKeepingBenignBase64Intact() {
    // given: text containing harmless Base64 and a Base64-encoded secret (M-05)
    String harmless =
        Base64.getEncoder().encodeToString("just a harmless note".getBytes(StandardCharsets.UTF_8));
    String secretB64 =
        Base64.getEncoder().encodeToString("key=sk-abcdefghij123".getBytes(StandardCharsets.UTF_8));
    String text = "note=" + harmless + " data:text/plain;base64," + secretB64 + " end";

    // when
    RedactedText redacted = SecretRedactor.redact(text, List.of(TOKEN), "result.text[0]");

    // then: benign Base64 survives, encoded secret is wiped and reported with (base64) suffix
    assertEquals(
        "note=" + harmless + " data:text/plain;base64,[REDACTED:openai] end",
        redacted.sanitizedText());
    assertFalse(redacted.sanitizedText().contains(secretB64));
    assertEquals(
        List.of("openai@result.text[0](base64)"),
        redacted.findings().stream().map(SecretFinding::describe).toList());
  }

  @Test
  void shouldLeaveTextUnchangedWhenEmbeddedBase64ContainsNoSecrets() {
    // given
    String harmless =
        Base64.getEncoder().encodeToString("just a harmless note".getBytes(StandardCharsets.UTF_8));
    String text = "blob=" + harmless;

    // when
    RedactedText redacted = SecretRedactor.redact(text, List.of(TOKEN), "result.text[0]");

    // then
    assertEquals(text, redacted.sanitizedText());
    assertTrue(redacted.findings().isEmpty());
  }

  @Test
  void shouldReturnTextUnchangedWhenThereAreNoPatterns() {
    // given
    String text = "password=hunter2000";

    // when / then
    assertSame(text, redactedText(text, List.of()));
  }

  @Test
  void shouldRejectNullTextWhenRedacting() {
    // given
    List<SecretPattern> patterns = List.of(TOKEN);

    // when / then
    assertThrows(
        NullPointerException.class, () -> SecretRedactor.redact(null, patterns, "location"));
  }

  @Test
  void shouldRejectNullPatternsWhenRedacting() {
    // given / when / then
    assertThrows(NullPointerException.class, () -> SecretRedactor.redact("text", null, "location"));
  }

  @Test
  void shouldRejectNullLocationWhenRedacting() {
    // given
    List<SecretPattern> patterns = List.of(TOKEN);

    // when / then
    assertThrows(NullPointerException.class, () -> SecretRedactor.redact("text", patterns, null));
  }
}
