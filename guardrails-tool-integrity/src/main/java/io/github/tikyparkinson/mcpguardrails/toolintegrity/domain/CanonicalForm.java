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

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministic, injective canonical rendering of a {@link ToolDefinition}.
 *
 * <p>Java's immutable maps do not guarantee iteration order across processes, so map keys are
 * sorted explicitly — without this the fingerprint would not be reproducible between restarts and
 * the guardrail would trip on its own baselines. Every string and value carries a type tag and
 * explicit length prefix so embedded delimiters ({@code \n}, {@code :}, {@code ;}) and {@code null}
 * vs {@code "null"} can never collide into the same pre-hash byte sequence.
 */
public final class CanonicalForm {

  private CanonicalForm() {}

  /** Renders the definition into a canonical, unambiguous string. */
  public static String render(ToolDefinition definition) {
    StringBuilder out = new StringBuilder();
    out.append("toolName=");
    renderString(out, definition.toolName());
    out.append("title=");
    renderString(out, definition.title());
    out.append("description=");
    renderString(out, definition.description());
    out.append("inputSchema=");
    renderValue(out, definition.inputSchema());
    out.append("outputSchema=");
    renderValue(out, definition.outputSchema());
    out.append("annotations=");
    renderValue(out, definition.annotations());
    return out.toString();
  }

  private static void renderValue(StringBuilder out, Object value) {
    switch (value) {
      case Map<?, ?> map -> renderMap(out, map);
      case List<?> list -> renderList(out, list);
      case String text -> renderString(out, text);
      case null -> out.append("N:null;");
      default -> renderScalar(out, value);
    }
  }

  private static void renderString(StringBuilder out, String text) {
    out.append('S').append(text.length()).append(':').append(text).append(';');
  }

  private static void renderScalar(StringBuilder out, Object value) {
    String rendered = String.valueOf(value);
    out.append('V').append(rendered.length()).append(':').append(rendered).append(';');
  }

  private static void renderMap(StringBuilder out, Map<?, ?> map) {
    TreeMap<String, Object> sorted = new TreeMap<>();
    map.forEach((key, mapValue) -> sorted.put(String.valueOf(key), mapValue));
    out.append('M').append(sorted.size()).append(":{");
    sorted.forEach(
        (key, mapValue) -> {
          renderString(out, key);
          renderValue(out, mapValue);
        });
    out.append("};");
  }

  private static void renderList(StringBuilder out, List<?> list) {
    out.append('L').append(list.size()).append(":[");
    for (Object element : list) {
      renderValue(out, element);
    }
    out.append("];");
  }
}
