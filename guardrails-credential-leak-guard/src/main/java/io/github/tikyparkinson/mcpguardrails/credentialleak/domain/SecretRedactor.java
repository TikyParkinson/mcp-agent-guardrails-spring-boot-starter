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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces every detected secret with {@code [REDACTED:<patternId>]}, keeping no character of the
 * original value.
 *
 * <p>Only the {@code secretGroup} of each pattern is replaced, so the key in front of the value
 * survives: {@code DB_PASSWORD=hunter2000} becomes {@code
 * DB_PASSWORD=[REDACTED:credential-assignment]} instead of {@code DB_[REDACTED:…]}. The text is
 * rewritten pattern by pattern, after redacting any built-in PEM blocks, so later patterns see what
 * the earlier ones already sanitized and cannot match a value that is already gone.
 */
public final class SecretRedactor {

  private static final Pattern PRIVATE_KEY_BOUNDARY =
      Pattern.compile(
          "-----BEGIN ("
              + BuiltInSecretPatterns.PRIVATE_KEY_LABEL
              + ")-----"
              + "|(?m:^[ \\t]*+-----END ("
              + BuiltInSecretPatterns.PRIVATE_KEY_LABEL
              + ")-----)"
              + "(?=[ \\t]*+(?:[\\r\\n]|\\z))",
          Pattern.CASE_INSENSITIVE);

  private SecretRedactor() {}

  /** Redacts the text with the given patterns, reporting every detection at {@code location}. */
  public static RedactedText redact(String text, List<SecretPattern> patterns, String location) {
    Objects.requireNonNull(text, "text");
    Objects.requireNonNull(patterns, "patterns");
    Objects.requireNonNull(location, "location");
    if (patterns.isEmpty()) {
      return new RedactedText(text, List.of());
    }
    String current = text;
    List<SecretFinding> findings = new ArrayList<>();
    // Inspect PEM boundaries before any other pattern can rewrite part of the envelope.
    if (patterns.contains(BuiltInSecretPatterns.PRIVATE_KEY)) {
      RedactedText pem = redactPrivateKeys(current, location);
      if (!pem.complete()) {
        return pem;
      }
      current = pem.sanitizedText();
      findings.addAll(pem.findings());
    }
    for (SecretPattern pattern : patterns) {
      if (pattern.equals(BuiltInSecretPatterns.PRIVATE_KEY)) {
        continue;
      }
      RedactedText step = apply(pattern, current, location);
      current = step.sanitizedText();
      findings.addAll(step.findings());
    }
    RedactedText decodedStep = redactEncodedSpans(current, patterns, location);
    findings.addAll(decodedStep.findings());
    return new RedactedText(decodedStep.sanitizedText(), findings);
  }

  private static RedactedText redactPrivateKeys(String text, String location) {
    Matcher boundary = PRIVATE_KEY_BOUNDARY.matcher(text);
    SecretPattern pem = BuiltInSecretPatterns.PRIVATE_KEY;
    StringBuilder sanitized = new StringBuilder();
    List<SecretFinding> findings = new ArrayList<>();
    int copiedUpTo = 0;
    while (boundary.find()) {
      String label = boundary.group(1);
      if (label == null) {
        continue;
      }
      sanitized.append(text, copiedUpTo, boundary.start()).append(marker(pem.id()));
      findings.add(new SecretFinding(pem.id(), pem.severity(), location));
      // Never cross a second opening delimiter or accept a footer for a different key type.
      if (!boundary.find() || !label.equalsIgnoreCase(boundary.group(2))) {
        return new RedactedText(marker(pem.id()), findings, false);
      }
      copiedUpTo = boundary.end();
    }
    sanitized.append(text, copiedUpTo, text.length());
    return new RedactedText(sanitized.toString(), findings);
  }

  private static RedactedText redactEncodedSpans(
      String text, List<SecretPattern> patterns, String location) {
    List<Base64Decoder.DecodedSpan> spans = Base64Decoder.findEmbedded(text);
    if (spans.isEmpty()) {
      return new RedactedText(text, List.of());
    }
    String encodedLocation = location + "(base64)";
    StringBuilder sanitized = new StringBuilder();
    List<SecretFinding> findings = new ArrayList<>();
    int copiedUpTo = 0;
    for (Base64Decoder.DecodedSpan span : spans) {
      List<SecretFinding> spanFindings = scanDecoded(span.decodedText(), patterns, encodedLocation);
      if (!spanFindings.isEmpty()) {
        sanitized
            .append(text, copiedUpTo, span.start())
            .append(marker(spanFindings.getFirst().patternId()));
        copiedUpTo = span.end();
        findings.addAll(spanFindings);
      }
    }
    if (findings.isEmpty()) {
      return new RedactedText(text, List.of());
    }
    sanitized.append(text, copiedUpTo, text.length());
    return new RedactedText(sanitized.toString(), findings);
  }

  private static List<SecretFinding> scanDecoded(
      String decoded, List<SecretPattern> patterns, String location) {
    List<SecretFinding> findings = new ArrayList<>();
    for (SecretPattern pattern : patterns) {
      Matcher matcher = pattern.pattern().matcher(decoded);
      while (matcher.find()) {
        findings.add(new SecretFinding(pattern.id(), pattern.severity(), location));
      }
    }
    return findings;
  }

  private static RedactedText apply(SecretPattern pattern, String text, String location) {
    Matcher matcher = pattern.pattern().matcher(text);
    StringBuilder sanitized = new StringBuilder();
    List<SecretFinding> findings = new ArrayList<>();
    int copiedUpTo = 0;
    while (matcher.find()) {
      int group = redactableGroup(matcher, pattern.secretGroup());
      sanitized.append(text, copiedUpTo, matcher.start(group)).append(marker(pattern.id()));
      copiedUpTo = matcher.end(group);
      findings.add(new SecretFinding(pattern.id(), pattern.severity(), location));
    }
    sanitized.append(text, copiedUpTo, text.length());
    return new RedactedText(sanitized.toString(), findings);
  }

  /**
   * Falls back to the whole match when the configured group did not take part in it: a custom
   * pattern with an optional group must never leave the value in place.
   */
  private static int redactableGroup(Matcher matcher, int secretGroup) {
    return matcher.start(secretGroup) < 0 ? 0 : secretGroup;
  }

  private static String marker(String patternId) {
    return "[REDACTED:" + patternId + "]";
  }
}
