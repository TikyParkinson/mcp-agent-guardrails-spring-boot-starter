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
package io.github.tikyparkinson.mcpguardrails.core.adapter.in.mcp;

import io.github.tikyparkinson.mcpguardrails.core.domain.ScanBudget;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounds result projection work and detaches mutable wire collections from inspectors. */
final class ResultInspectionBudget {

  private static final int MAX_TEXT_UNITS = 1024 * 1024;
  private static final Set<Class<?>> IMMUTABLE_SCALARS =
      Set.of(
          Boolean.class,
          Byte.class,
          Short.class,
          Integer.class,
          Long.class,
          Float.class,
          Double.class,
          BigInteger.class,
          BigDecimal.class);
  private static final Object UNINSPECTED_VALUE = new Object();

  private final ScanBudget limits = ScanBudget.defaults();
  private int nodesLeft = limits.maxNodes();
  private int textUnitsLeft = MAX_TEXT_UNITS;

  void visit(int depth) {
    if (depth > limits.maxDepth() || --nodesLeft < 0) {
      throw new ProjectionLimitExceeded();
    }
  }

  String text(String value) {
    textUnitsLeft -= value.length();
    if (textUnitsLeft < 0) {
      throw new ProjectionLimitExceeded();
    }
    return value;
  }

  String fieldName(Object key) {
    if (key instanceof String name) {
      return text(name);
    }
    throw new ProjectionLimitExceeded();
  }

  Map<String, Object> snapshotMap(Map<?, ?> original, int depth) {
    Map<String, Object> copy = new LinkedHashMap<>();
    original.forEach((key, value) -> copy.put(fieldName(key), snapshot(value, depth + 1)));
    return Collections.unmodifiableMap(copy);
  }

  private Object snapshot(Object original, int depth) {
    visit(depth);
    return switch (original) {
      case Map<?, ?> map -> snapshotMap(map, depth);
      case List<?> list -> snapshotList(list, depth);
      case String string -> text(string);
      case null -> null;
      default -> IMMUTABLE_SCALARS.contains(original.getClass()) ? original : UNINSPECTED_VALUE;
    };
  }

  private List<Object> snapshotList(List<?> original, int depth) {
    List<Object> copy = new ArrayList<>();
    for (Object value : original) {
      copy.add(snapshot(value, depth + 1));
    }
    return Collections.unmodifiableList(copy);
  }

  static final class ProjectionLimitExceeded extends RuntimeException {
    private static final long serialVersionUID = 1L;
  }
}
