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
package io.github.tikyparkinson.mcpguardrails.injectionguard.domain;

import io.github.tikyparkinson.mcpguardrails.core.domain.ScanBudget;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure scanner for outbound tool results against indirect prompt injection.
 *
 * <p>Each text item is evaluated after Unicode normalization ({@link TextNormalizer}), after
 * stripping inline HTML comments and tags that could split injection keywords, and after single-hop
 * decoding of embedded Base64 / Base64URL spans. Structured content is walked through {@link
 * ArgumentScanner} within the remaining {@link ScanBudget}. Text findings retain the highest
 * matching severity per rule ID and path.
 */
public final class ResultScanner {

  private static final Pattern BASE64_SPAN =
      Pattern.compile("(?<![A-Za-z0-9+/_-])([A-Za-z0-9+/_-]{16,}+={0,2}+)(?![A-Za-z0-9+/_=-])");
  private static final Pattern STANDARD_B64 = Pattern.compile("^[A-Za-z0-9+/]{16,}+={0,2}+$");
  private static final Pattern URL_B64 = Pattern.compile("^[A-Za-z0-9_-]{16,}+={0,2}+$");
  private static final int MAX_TAG_LENGTH = 256;
  private static final int MAX_BASE64_LENGTH = 64 * 1024;
  private static final int MAX_BASE64_SPANS = 64;
  private static final byte[] EMPTY_BYTES = new byte[0];

  private ResultScanner() {}

  /** Scans outbound tool result contents within the given scan budget. */
  public static ResultScanResult scan(
      List<String> textContents,
      Map<String, Object> structuredContent,
      List<InjectionRule> rules,
      ScanBudget budget) {
    Objects.requireNonNull(textContents, "textContents");
    Objects.requireNonNull(structuredContent, "structuredContent");
    Objects.requireNonNull(rules, "rules");
    Objects.requireNonNull(budget, "budget");

    List<List<ScanResult.Finding>> perText = new ArrayList<>(textContents.size());
    int visited = 0;
    boolean complete = true;
    for (int index = 0; index < textContents.size(); index++) {
      if (visited >= budget.maxNodes()) {
        complete = false;
        perText.add(List.of());
        continue;
      }
      visited++;
      List<ScanResult.Finding> findings = new ArrayList<>();
      complete &= scanText(textContents.get(index), "result.text[" + index + "]", rules, findings);
      perText.add(findings);
    }

    List<ScanResult.Finding> structuredFindings = List.of();
    if (!structuredContent.isEmpty()) {
      int remaining = budget.maxNodes() - visited;
      if (remaining <= 0) {
        complete = false;
      } else {
        ScanResult structured =
            ArgumentScanner.scan(
                structuredContent, rules, new ScanBudget(remaining, budget.maxDepth()));
        complete &= structured.complete();
        structuredFindings =
            structured.findings().stream()
                .map(
                    finding ->
                        new ScanResult.Finding(
                            finding.ruleId(),
                            finding.severity(),
                            "result.structured." + finding.argumentPath()))
                .toList();
      }
    }
    return new ResultScanResult(perText, structuredFindings, complete);
  }

  private static boolean scanText(
      String text, String path, List<InjectionRule> rules, List<ScanResult.Finding> findings) {
    Optional<String> candidate = TextNormalizer.tryNormalize(text);
    if (candidate.isEmpty()) {
      return false;
    }
    Map<String, ScanResult.Finding> matches = new LinkedHashMap<>();
    String normalized = candidate.get();
    collectMatches(normalized, path, rules, matches);

    if (normalized.indexOf('<') >= 0) {
      String stripped = stripHtmlMarkup(normalized);
      collectMatches(stripped, path, rules, matches);
    }

    findings.addAll(matches.values());
    return scanEmbeddedBase64(text, path + "(base64)", rules, findings);
  }

  private static void collectMatches(
      String candidate,
      String path,
      List<InjectionRule> rules,
      Map<String, ScanResult.Finding> matches) {
    for (InjectionRule rule : rules) {
      ScanResult.Finding previous = matches.get(rule.id());
      if (previous != null && previous.severity().compareTo(rule.severity()) >= 0) {
        continue;
      }
      if (rule.matches(candidate)) {
        matches.put(rule.id(), new ScanResult.Finding(rule.id(), rule.severity(), path));
      }
    }
  }

  private static boolean scanEmbeddedBase64(
      String text, String path, List<InjectionRule> rules, List<ScanResult.Finding> sink) {
    Map<String, ScanResult.Finding> matches = new LinkedHashMap<>();
    Matcher matcher = BASE64_SPAN.matcher(text);
    int inspected = 0;
    boolean complete = true;
    while (inspected < MAX_BASE64_SPANS && matcher.find()) {
      inspected++;
      Optional<String> decoded = decodePrintableBase64(matcher.group(1));
      if (decoded.isPresent()) {
        Optional<String> normalized = TextNormalizer.tryNormalize(decoded.get());
        if (normalized.isPresent()) {
          collectMatches(normalized.get(), path, rules, matches);
        } else {
          complete = false;
        }
      }
    }
    sink.addAll(matches.values());
    return complete;
  }

  private static Optional<String> decodePrintableBase64(String token) {
    if (token.length() > MAX_BASE64_LENGTH) {
      return Optional.empty();
    }
    try {
      byte[] bytes = decodeBytes(token);
      if (bytes.length == 0) {
        return Optional.empty();
      }
      String decoded =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString();
      return isPrintable(decoded) ? Optional.of(decoded) : Optional.empty();
    } catch (IllegalArgumentException | CharacterCodingException _) {
      return Optional.empty();
    }
  }

  private static byte[] decodeBytes(String token) {
    if (STANDARD_B64.matcher(token).matches()) {
      return Base64.getDecoder().decode(token);
    }
    if (URL_B64.matcher(token).matches()) {
      return Base64.getUrlDecoder().decode(token);
    }
    return EMPTY_BYTES;
  }

  private static boolean isPrintable(String text) {
    return text.chars()
        .noneMatch(
            cp ->
                Character.getType(cp) == Character.CONTROL
                    && cp != '\n'
                    && cp != '\r'
                    && cp != '\t');
  }

  /**
   * Linear-time stripping of HTML comments ({@code <!-- ... -->}) and tag markup ({@code <tag>}) so
   * covert instructions split across markup are visible to injection rules without regex
   * backtracking.
   */
  static String stripHtmlMarkup(String text) {
    StringBuilder out = new StringBuilder(text.length());
    int index = 0;
    boolean commentEndAbsent = false;
    while (index < text.length()) {
      char ch = text.charAt(index);
      if (ch == '<') {
        if (text.startsWith("<!--", index)) {
          if (!commentEndAbsent) {
            int end = text.indexOf("-->", index + 4);
            if (end >= 0) {
              index = end + 3;
              continue;
            }
            // No later opener can have a terminator in this suffix.
            commentEndAbsent = true;
          }
        } else {
          int end = boundedTagEnd(text, index);
          if (end >= 0) {
            index = end + 1;
            continue;
          }
        }
      }
      out.append(ch);
      index++;
    }
    return out.toString();
  }

  private static int boundedTagEnd(String text, int index) {
    if (index + 1 >= text.length() || !isTagStart(text.charAt(index + 1))) {
      return -1;
    }
    int limit = index + Math.min(text.length() - index, MAX_TAG_LENGTH + 1);
    return text.indexOf('>', index + 2, limit);
  }

  private static boolean isTagStart(char ch) {
    return Character.isLetter(ch) || ch == '/' || ch == '!';
  }
}
