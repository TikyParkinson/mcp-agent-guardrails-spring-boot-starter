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
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Replaces every detected secret with {@code [REDACTED:<patternId>]}, keeping no character of the
 * original value.
 *
 * <p>Only the {@code secretGroup} of each pattern is replaced, so the key in front of the value
 * survives: {@code DB_PASSWORD=hunter2000} becomes {@code
 * DB_PASSWORD=[REDACTED:credential-assignment]} instead of {@code DB_[REDACTED:…]}. All detectors
 * inspect the original text. Overlapping sensitive ranges are replaced together, using the earliest
 * detector's marker.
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
    List<SensitiveSpan> spans = new ArrayList<>();
    List<SecretFinding> findings = new ArrayList<>();
    int order = 0;
    for (SecretPattern pattern : patterns) {
      if (pattern.equals(BuiltInSecretPatterns.PRIVATE_KEY)) {
        if (!collectPrivateKeys(text, order, location, spans, findings)) {
          return new RedactedText(marker(pattern.id()), findings, false);
        }
      } else {
        collectMatches(text, pattern, order, location, spans, findings);
      }
      order++;
    }
    Base64Decoder.EmbeddedScan scan = Base64Decoder.scanEmbedded(text);
    if (!scan.complete()) {
      return new RedactedText("", findings, false);
    }
    collectEncodedMatches(scan.spans(), patterns, location + "(base64)", spans, findings);
    return new RedactedText(replaceSpans(text, spans), findings);
  }

  private static boolean collectPrivateKeys(
      String text,
      int order,
      String location,
      List<SensitiveSpan> spans,
      List<SecretFinding> findings) {
    Matcher boundary = PRIVATE_KEY_BOUNDARY.matcher(text);
    SecretPattern pem = BuiltInSecretPatterns.PRIVATE_KEY;
    while (boundary.find()) {
      String label = boundary.group(1);
      if (label == null) {
        continue;
      }
      int start = boundary.start();
      findings.add(new SecretFinding(pem.id(), pem.severity(), location));
      // Never cross a second opening delimiter or accept a footer for a different key type.
      if (!boundary.find() || !label.equalsIgnoreCase(boundary.group(2))) {
        return false;
      }
      spans.add(new SensitiveSpan(start, boundary.end(), order, pem.id()));
    }
    return true;
  }

  private static void collectMatches(
      String text,
      SecretPattern pattern,
      int order,
      String location,
      List<SensitiveSpan> spans,
      List<SecretFinding> findings) {
    SecretMatches matches = SecretMatches.forPattern(pattern, text);
    for (Optional<SecretMatches.Span> match = matches.next();
        match.isPresent();
        match = matches.next()) {
      SecretMatches.Span span = match.orElseThrow();
      spans.add(new SensitiveSpan(span.start(), span.end(), order, pattern.id()));
      findings.add(new SecretFinding(pattern.id(), pattern.severity(), location));
    }
  }

  private static void collectEncodedMatches(
      List<Base64Decoder.DecodedSpan> decodedSpans,
      List<SecretPattern> patterns,
      String location,
      List<SensitiveSpan> spans,
      List<SecretFinding> findings) {
    for (Base64Decoder.DecodedSpan span : decodedSpans) {
      List<SecretFinding> spanFindings = scanDecoded(span.decodedText(), patterns, location);
      if (!spanFindings.isEmpty()) {
        spans.add(
            new SensitiveSpan(
                span.start(), span.end(), patterns.size(), spanFindings.getFirst().patternId()));
        findings.addAll(spanFindings);
      }
    }
  }

  private static List<SecretFinding> scanDecoded(
      String decoded, List<SecretPattern> patterns, String location) {
    List<SecretFinding> findings = new ArrayList<>();
    for (SecretPattern pattern : patterns) {
      SecretMatches matches = SecretMatches.forPattern(pattern, decoded);
      while (matches.next().isPresent()) {
        findings.add(new SecretFinding(pattern.id(), pattern.severity(), location));
      }
    }
    return findings;
  }

  private static String replaceSpans(String text, List<SensitiveSpan> spans) {
    if (spans.isEmpty()) {
      return text;
    }
    spans.sort(Comparator.comparingInt(SensitiveSpan::start).thenComparingInt(SensitiveSpan::end));
    StringBuilder sanitized = new StringBuilder();
    int copiedUpTo = 0;
    SensitiveSpan current = spans.getFirst();
    for (int index = 1; index < spans.size(); index++) {
      SensitiveSpan next = spans.get(index);
      if (next.start() < current.end()) {
        current = current.merge(next);
      } else {
        sanitized.append(text, copiedUpTo, current.start()).append(marker(current.patternId()));
        copiedUpTo = current.end();
        current = next;
      }
    }
    sanitized.append(text, copiedUpTo, current.start()).append(marker(current.patternId()));
    return sanitized.append(text, current.end(), text.length()).toString();
  }

  private record SensitiveSpan(int start, int end, int order, String patternId) {
    SensitiveSpan merge(SensitiveSpan next) {
      SensitiveSpan preferred = order <= next.order ? this : next;
      return new SensitiveSpan(
          start, Math.max(end, next.end), preferred.order, preferred.patternId);
    }
  }

  private static String marker(String patternId) {
    return "[REDACTED:" + patternId + "]";
  }
}
