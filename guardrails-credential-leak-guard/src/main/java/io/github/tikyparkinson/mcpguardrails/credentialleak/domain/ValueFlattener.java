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

import io.github.tikyparkinson.mcpguardrails.core.domain.ScanBudget;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Flattens an arbitrary structure into (path, text) pairs so every string can be scanned, wherever
 * it is nested.
 *
 * <p>The walk is bounded by a {@link ScanBudget}. Running out of it does not mean the arguments are
 * clean — it means part of them was never seen — so the result says so and the guardrail denies.
 * The root map is the entry point; each key, value (including containers and non-string leaves),
 * and decoded span uses one node. Non-string leaves emit no text.
 *
 * <p>Map keys are scanned as well as map values: a credential used as a field name is still a
 * credential sitting in the arguments. Text that turns out to be Base64 is emitted twice, once as
 * it arrived and once decoded, so a {@code .env} serialized into an argument does not sail past
 * every pattern.
 */
public final class ValueFlattener {

  private ValueFlattener() {}

  /** Flattens the given map within the default budget. Never returns null. */
  public static FlattenedArguments flatten(Map<String, Object> values) {
    return flatten(values, ScanBudget.defaults());
  }

  /** Flattens the given map, stopping when the budget runs out. Never returns null. */
  public static FlattenedArguments flatten(Map<String, Object> values, ScanBudget budget) {
    Objects.requireNonNull(values, "values");
    Objects.requireNonNull(budget, "budget");
    Walk walk = new Walk(budget);
    walk.collectMap("", values, 0);
    return new FlattenedArguments(walk.sink, walk.complete, walk.embeddedBudgetExceeded);
  }

  /** Carries the budget and whether it held, so the recursion does not have to thread them. */
  private static final class Walk {
    private final ScanBudget budget;
    private final List<FlattenedValue> sink = new ArrayList<>();
    private int visited;
    private boolean complete = true;
    private boolean embeddedBudgetExceeded;

    private Walk(ScanBudget budget) {
      this.budget = budget;
    }

    private boolean tryVisit() {
      if (visited == budget.maxNodes()) {
        complete = false;
        return false;
      }
      visited++;
      return true;
    }

    private void collect(String path, Object value, int depth) {
      if (depth > budget.maxDepth()) {
        complete = false;
        return;
      }
      switch (value) {
        case String text -> collectText(path, text);
        case Map<?, ?> map -> collectMap(path, map, depth);
        case List<?> list -> collectList(path, list, depth);
        case null, default -> {
          if (value != null && !(value instanceof Number) && !(value instanceof Boolean)) {
            complete = false;
          }
        }
      }
    }

    /**
     * Emits the text itself and, when it turns out to be Base64, whatever it was hiding. The {@code
     * (base64)} suffix is the only trace that decoding happened — the decoded text is scanned and
     * discarded, never recorded, exactly like the original.
     */
    private void collectText(String path, String text) {
      sink.add(new FlattenedValue(path, text));
      Base64Decoder.EmbeddedScan scan = Base64Decoder.scanEmbedded(text);
      embeddedBudgetExceeded |= !scan.complete();
      for (Base64Decoder.DecodedSpan span : scan.spans()) {
        if (!tryVisit()) {
          return;
        }
        sink.add(new FlattenedValue(path + "(base64)", span.decodedText()));
      }
    }

    /**
     * Walks a map by value and by key. A credential used as a field name is still a credential in
     * the arguments, and until F-5 only the value side was looked at. The braces tell an
     * investigator that the secret was the name of the field rather than its contents, while the
     * positional index keeps the literal secret out of finding locations, error messages and audit
     * logs.
     */
    private void collectMap(String path, Map<?, ?> map, int depth) {
      int keyIndex = 0;
      Iterator<? extends Map.Entry<?, ?>> entries = map.entrySet().iterator();
      while (entries.hasNext()) {
        if (!tryVisit()) {
          return;
        }
        Map.Entry<?, ?> entry = entries.next();
        if (entry.getKey() instanceof String text) {
          collectText(path + "{key#" + keyIndex + "}", text);
        }
        if (!tryVisit()) {
          return;
        }
        collect(path + "{value#" + keyIndex + "}", entry.getValue(), depth + 1);
        keyIndex++;
      }
    }

    private void collectList(String path, List<?> list, int depth) {
      int index = 0;
      Iterator<?> elements = list.iterator();
      while (elements.hasNext()) {
        if (!tryVisit()) {
          return;
        }
        collect(path + "[" + index + "]", elements.next(), depth + 1);
        index++;
      }
    }
  }
}
