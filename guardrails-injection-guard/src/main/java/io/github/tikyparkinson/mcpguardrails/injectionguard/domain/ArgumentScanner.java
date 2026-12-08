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
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Pure scanner: applies every rule to every string value found in the (recursively flattened)
 * argument map. Non-string leaves (numbers, booleans, null) are not a text vector and are skipped.
 *
 * <p>The walk is bounded by a {@link ScanBudget}. Running out of it does not mean the arguments are
 * clean — it means part of them was never seen — so the result says so and the guardrail denies.
 */
public final class ArgumentScanner {

  private ArgumentScanner() {}

  /** Scans the arguments with the given rules, within the default budget. Never null. */
  public static ScanResult scan(Map<String, Object> arguments, List<InjectionRule> rules) {
    return scan(arguments, rules, ScanBudget.defaults());
  }

  /** Scans within the given budget, reporting whether the whole structure was reached. */
  public static ScanResult scan(
      Map<String, Object> arguments, List<InjectionRule> rules, ScanBudget budget) {
    Objects.requireNonNull(arguments, "arguments");
    Objects.requireNonNull(rules, "rules");
    Objects.requireNonNull(budget, "budget");
    Walk walk = new Walk(rules, budget);
    walk.scanMapEntries("", arguments, 0);
    return new ScanResult(walk.findings, walk.complete, walk.normalizationLimitExceeded);
  }

  /** Carries the budget and whether it held, so the recursion does not have to thread them. */
  private static final class Walk {
    private final List<InjectionRule> rules;
    private final ScanBudget budget;
    private final List<ScanResult.Finding> findings = new ArrayList<>();
    private int visited;
    private boolean complete = true;
    private boolean normalizationLimitExceeded;

    private Walk(List<InjectionRule> rules, ScanBudget budget) {
      this.rules = rules;
      this.budget = budget;
    }

    /** Checks whether the node budget has been reached, marking the walk incomplete when it has. */
    private boolean exhausted() {
      if (visited >= budget.maxNodes()) {
        complete = false;
        return true;
      }
      return false;
    }

    private void scanValue(String path, Object value, int depth) {
      if (depth > budget.maxDepth()) {
        complete = false;
        return;
      }
      if (exhausted()) {
        return;
      }
      switch (value) {
        case String text -> applyRules(path, text);
        case Map<?, ?> map -> scanMapEntries(path, map, depth);
        case List<?> list -> scanList(path, list, depth);
        case null, default -> {
          if (value != null && !(value instanceof Number) && !(value instanceof Boolean)) {
            complete = false;
          }
        }
      }
    }

    /**
     * Scans both map keys and map values: an injected instruction placed in a field name is still
     * attacker-controlled text. Key findings report a positional placeholder rather than the raw
     * key so injected text never leaks into decision reasons or the audit log.
     */
    private void scanMapEntries(String path, Map<?, ?> map, int depth) {
      int keyIndex = 0;
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        if (exhausted()) {
          return;
        }
        Object key = entry.getKey();
        if (key instanceof String keyText) {
          applyRules(path + "{key#" + keyIndex + "}", keyText);
        }
        String childPath = path + "{value#" + keyIndex + "}";
        scanValue(childPath, entry.getValue(), depth + 1);
        keyIndex++;
      }
    }

    private void scanList(String path, List<?> list, int depth) {
      for (int index = 0; index < list.size(); index++) {
        if (exhausted()) {
          return;
        }
        scanValue(path + "[" + index + "]", list.get(index), depth + 1);
      }
    }

    /**
     * Match the folded form so ASCII rules can recognize look-alike characters. Report only the
     * positional path to the matched text.
     */
    private void applyRules(String path, String text) {
      visited++;
      Optional<String> normalized = TextNormalizer.tryNormalize(text);
      if (normalized.isEmpty()) {
        complete = false;
        normalizationLimitExceeded = true;
        return;
      }
      for (InjectionRule rule : rules) {
        if (rule.matches(normalized.get())) {
          findings.add(new ScanResult.Finding(rule.id(), rule.severity(), path));
        }
      }
    }
  }
}
