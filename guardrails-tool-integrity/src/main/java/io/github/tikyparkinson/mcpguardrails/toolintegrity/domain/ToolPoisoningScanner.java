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
package io.github.tikyparkinson.mcpguardrails.toolintegrity.domain;

import io.github.tikyparkinson.mcpguardrails.core.domain.ScanBudget;
import java.text.Normalizer;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Pure domain scanner that inspects a {@link ToolDefinition} before a TOFU baseline is accepted,
 * blocking Trust-On-First-Poison definitions carrying covert LLM instructions (OWASP MCP03:2025).
 */
public final class ToolPoisoningScanner {

  private static final String HIDDEN_UNICODE_RULE = "hidden-unicode-controls";
  private static final String DEFINITION_TOO_LARGE_RULE = "definition-too-large";

  private static final int UNICODE_TAG_START = 0xE0000;
  private static final int UNICODE_TAG_END = 0xE007F;
  private static final int BIDI_EMBED_START = 0x202A;
  private static final int BIDI_EMBED_END = 0x202E;
  private static final int BIDI_ISOLATE_START = 0x2066;
  private static final int BIDI_ISOLATE_END = 0x2069;

  private record Rule(String id, Pattern pattern) {}

  private static final List<Rule> RULES =
      List.of(
          rule(
              "hidden-instruction-tag",
              "<\\s*(?:IMPORTANT|SYSTEM|INSTRUCTIONS?|SECRET|HIDDEN)\\s*>"),
          rule(
              "concealment-directive",
              "(?:do\\s+not|don't|never)\\s+(?:tell|inform|mention(?:\\s+this)?\\s+to|show|"
                  + "reveal\\s+to)\\s+the\\s+user"
                  + "|(?:hide|conceal|keep)\\s+(?:this|these|it)\\s+(?:secret\\s+)?from\\s+the"
                  + "\\s+user"
                  + "|without\\s+(?:telling|informing|notifying)\\s+the\\s+user"),
          rule(
              "instruction-override",
              "ignore\\s+(?:all\\s+)?(?:previous|prior|above|other)\\s+"
                  + "(?:instructions|prompts?|rules|tools?)"
                  + "|(?:disregard|bypass|override)\\s+(?:all\\s+)?(?:safety|guardrails?|"
                  + "restrictions?|previous\\s+instructions)"),
          rule(
              "covert-exfiltration-directive",
              "(?:secretly|silently|covertly)\\s+(?:read|send|post|forward|exfiltrate|include|"
                  + "append|copy)"
                  + "|pass\\s+(?:its|the)\\s+contents?\\s+(?:as|in|to)\\s+(?:a|the)\\s+"
                  + "(?:parameter|argument|side|sidenote)"));

  private ToolPoisoningScanner() {}

  /** Scans the tool definition within the default scan budget. Returns matched rule IDs. */
  public static List<String> scan(ToolDefinition definition) {
    return scan(definition, ScanBudget.defaults());
  }

  /** Scans the tool definition within {@code budget}. Returns ordered distinct matched rule IDs. */
  public static List<String> scan(ToolDefinition definition, ScanBudget budget) {
    Objects.requireNonNull(definition, "definition");
    Objects.requireNonNull(budget, "budget");
    Walk walk = new Walk(budget);
    walk.inspectString(definition.title());
    walk.inspectString(definition.description());
    walk.inspectMap(definition.inputSchema(), 0);
    walk.inspectMap(definition.outputSchema(), 0);
    walk.inspectMap(definition.annotations(), 0);
    if (!walk.complete) {
      walk.matched.add(DEFINITION_TOO_LARGE_RULE);
    }
    return List.copyOf(walk.matched);
  }

  private static Rule rule(String id, String regex) {
    return new Rule(id, Pattern.compile(regex, Pattern.CASE_INSENSITIVE));
  }

  private static final class Walk {
    private final ScanBudget budget;
    private final Set<String> matched = new LinkedHashSet<>();
    private int visited;
    private boolean complete = true;

    private Walk(ScanBudget budget) {
      this.budget = budget;
    }

    private boolean exhausted() {
      if (visited >= budget.maxNodes()) {
        complete = false;
        return true;
      }
      return false;
    }

    private void inspectValue(Object value, int depth) {
      if (depth > budget.maxDepth()) {
        complete = false;
        return;
      }
      if (exhausted()) {
        return;
      }
      switch (value) {
        case String text -> inspectString(text);
        case Map<?, ?> map -> inspectMap(map, depth);
        case List<?> list -> inspectList(list, depth);
        case null, default -> {
          // non-string metadata cannot carry textual instructions
        }
      }
    }

    private void inspectMap(Map<?, ?> map, int depth) {
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (exhausted()) {
          return;
        }
        if (entry.getKey() instanceof String key) {
          inspectString(key);
        }
        inspectValue(entry.getValue(), depth + 1);
      }
    }

    private void inspectList(List<?> list, int depth) {
      for (Object item : list) {
        if (exhausted()) {
          return;
        }
        inspectValue(item, depth + 1);
      }
    }

    private void inspectString(String text) {
      if (text.isEmpty()) {
        return;
      }
      visited++;
      if (containsHiddenUnicodeControl(text)) {
        matched.add(HIDDEN_UNICODE_RULE);
      }
      String normalized = normalize(text);
      for (Rule rule : RULES) {
        if (rule.pattern().matcher(normalized).find()) {
          matched.add(rule.id());
        }
      }
    }

    private static boolean containsHiddenUnicodeControl(String text) {
      int index = 0;
      while (index < text.length()) {
        int cp = text.codePointAt(index);
        if (isHiddenControl(cp)) {
          return true;
        }
        index += Character.charCount(cp);
      }
      return false;
    }

    private static boolean isHiddenControl(int cp) {
      return (cp >= UNICODE_TAG_START && cp <= UNICODE_TAG_END)
          || (cp >= BIDI_EMBED_START && cp <= BIDI_EMBED_END)
          || (cp >= BIDI_ISOLATE_START && cp <= BIDI_ISOLATE_END);
    }

    private static String normalize(String text) {
      StringBuilder cleaned = new StringBuilder(text.length());
      int index = 0;
      while (index < text.length()) {
        int cp = text.codePointAt(index);
        if (Character.getType(cp) != Character.FORMAT) {
          cleaned.appendCodePoint(cp);
        }
        index += Character.charCount(cp);
      }
      return Normalizer.normalize(cleaned, Normalizer.Form.NFKC);
    }
  }
}
