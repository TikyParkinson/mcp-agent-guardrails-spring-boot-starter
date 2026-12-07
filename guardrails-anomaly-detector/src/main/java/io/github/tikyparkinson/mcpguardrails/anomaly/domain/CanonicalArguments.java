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
package io.github.tikyparkinson.mcpguardrails.anomaly.domain;

import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Renders invocation arguments into a canonical, reproducible string so two calls can be compared
 * without keeping the arguments themselves.
 *
 * <p>Map keys are sorted explicitly: the iteration order of an immutable map is not stable across
 * JVMs, and an unstable rendering would make identical calls look different.
 *
 * <p>Two limits are worth knowing, both tolerable only because an anomaly escalates rather than
 * blocks. Values differing solely below {@link #MAX_DEPTH} render alike, so deeply nested paging
 * cursors can look like a repeated call. And a value whose {@code toString()} is the inherited
 * identity form renders differently per instance, hiding a real repetition; JSON-decoded arguments
 * never hit this, arbitrary objects passed straight into the port do.
 */
public final class CanonicalArguments {

  /**
   * Maximum nesting level rendered; deeper values collapse to an ellipsis. The bound also caps the
   * recursion below, so hostile nesting cannot overflow the stack.
   */
  public static final int MAX_DEPTH = 8;

  static final int MAX_VISITS = 10_000;
  static final int MAX_CHARACTERS = 1024 * 1024;

  private CanonicalArguments() {}

  /**
   * Renders the arguments. Never returns null.
   *
   * @throws InspectionException if rendering exceeds its visit or character budget, reaches a
   *     collection already on the current path, or encounters a collection as a map key
   */
  public static String of(Map<String, Object> arguments) {
    Objects.requireNonNull(arguments, "arguments");
    Renderer renderer = new Renderer();
    renderer.renderValue(arguments, 1);
    return renderer.out.toString();
  }

  /** Canonicalization could not safely finish. No partial fingerprint is produced. */
  public static final class InspectionException extends IllegalArgumentException {

    private InspectionException(String reason) {
      super(reason);
    }
  }

  private static final class Renderer {

    private final StringBuilder out = new StringBuilder();
    private final Map<Object, Boolean> active = new IdentityHashMap<>();
    private int remainingVisits = MAX_VISITS;

    private void renderValue(Object value, int depth) {
      visit();
      if (active.containsKey(value)) {
        throw new InspectionException("Cyclic collection in canonical arguments");
      }
      if (depth > MAX_DEPTH) {
        append("T:…;");
        return;
      }
      switch (value) {
        case Map<?, ?> map -> renderMap(map, depth);
        case List<?> list -> renderList(list, depth);
        case String text -> renderText("S", text);
        case null -> append("N:null;");
        default -> renderText("V", String.valueOf(value));
      }
    }

    private void renderText(String type, String text) {
      String header = type + text.length() + ":";
      requireCharacters(MAX_CHARACTERS - out.length() - header.length() - 1, text.length());
      out.append(header).append(text).append(';');
    }

    private void renderMap(Map<?, ?> map, int depth) {
      active.put(map, Boolean.TRUE);
      Map<String, Object> sorted = sortEntries(map);
      append("M" + sorted.size() + ":{");
      sorted.forEach(
          (key, value) -> {
            renderText("S", key);
            renderValue(value, depth + 1);
          });
      append("};");
      active.remove(map);
    }

    private Map<String, Object> sortEntries(Map<?, ?> map) {
      Map<String, Object> sorted = new TreeMap<>();
      int remainingKeyCharacters = MAX_CHARACTERS - out.length();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
        visit();
        String key = renderKey(entry.getKey());
        // Bound key comparison work before inserting entries into the sorted view.
        requireCharacters(remainingKeyCharacters, key.length());
        remainingKeyCharacters -= key.length();
        sorted.put(key, entry.getValue());
      }
      return sorted;
    }

    private static String renderKey(Object key) {
      // A container key's toString can traverse the graph outside the renderer's budget.
      if (key instanceof Map<?, ?> || key instanceof Collection<?>) {
        throw new InspectionException("Collection key in canonical arguments");
      }
      return String.valueOf(key);
    }

    private void renderList(List<?> list, int depth) {
      active.put(list, Boolean.TRUE);
      append("L" + list.size() + ":[");
      for (Object element : list) {
        renderValue(element, depth + 1);
      }
      append("];");
      active.remove(list);
    }

    private void visit() {
      if (remainingVisits-- == 0) {
        throw new InspectionException("Canonical argument visit limit exceeded");
      }
    }

    private void append(String text) {
      requireCharacters(MAX_CHARACTERS - out.length(), text.length());
      out.append(text);
    }

    private static void requireCharacters(int remaining, int required) {
      if (required > remaining) {
        throw new InspectionException("Canonical argument character limit exceeded");
      }
    }
  }
}
