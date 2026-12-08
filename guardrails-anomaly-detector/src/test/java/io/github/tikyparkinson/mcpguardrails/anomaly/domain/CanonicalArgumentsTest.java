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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class CanonicalArgumentsTest {

  @Test
  void shouldRenderTheSameStringWhenKeysArriveInADifferentOrder() {
    // given two maps with the same entries inserted in opposite order
    Map<String, Object> first = new LinkedHashMap<>();
    first.put("alpha", 1);
    first.put("beta", 2);
    Map<String, Object> second = new LinkedHashMap<>();
    second.put("beta", 2);
    second.put("alpha", 1);

    // when rendered
    // then the rendering is identical: map iteration order is not stable across JVMs, and an
    // unstable rendering would stop the repetition heuristic from ever matching
    assertEquals(CanonicalArguments.of(first), CanonicalArguments.of(second));
  }

  @Test
  void shouldRenderDifferentStringsWhenValuesDiffer() {
    // given two maps differing in one value
    // when rendered
    // then the renderings differ
    assertNotEquals(
        CanonicalArguments.of(Map.of("query", "a")), CanonicalArguments.of(Map.of("query", "b")));
  }

  @Test
  void shouldRenderNestedMapsAndListsInOrder() {
    // given nested structures
    Map<String, Object> arguments =
        Map.of("outer", Map.of("inner", "value"), "items", List.of(1, 2));

    // when rendered
    String rendered = CanonicalArguments.of(arguments);

    // then both the nested map and the list appear with unambiguous type and length prefixes
    assertEquals("M2:{S5:items;L2:[V1:1;V1:2;];S5:outer;M1:{S5:inner;S5:value;};};", rendered);
  }

  @Test
  void shouldRenderNullValuesExplicitly() {
    // given a map holding a null value
    Map<String, Object> arguments = new LinkedHashMap<>();
    arguments.put("maybe", null);

    // when rendered
    // then the absence is rendered rather than skipped, and distinguished from the string "null"
    assertEquals("M1:{S5:maybe;N:null;};", CanonicalArguments.of(arguments));
    assertNotEquals(
        CanonicalArguments.of(arguments), CanonicalArguments.of(Map.of("maybe", "null")));
  }

  @Test
  void shouldNotCollideWhenValuesContainDelimitersOrDifferInType() {
    // given: distinct argument structures that would collide without length prefixing (M-04)
    assertNotEquals(
        CanonicalArguments.of(Map.of("a", "1;b:2")),
        CanonicalArguments.of(Map.of("a", "1", "b", "2")));
    assertNotEquals(CanonicalArguments.of(Map.of("n", 1)), CanonicalArguments.of(Map.of("n", "1")));
  }

  @Test
  void shouldRenderEmptyArgumentsAsAnEmptyMap() {
    // given no arguments
    // when rendered
    // then the result is still a valid canonical form
    assertEquals("M0:{};", CanonicalArguments.of(Map.of()));
  }

  private static final String COLLAPSED_DEEP_RENDERING =
      "M1:{S4:root;M1:{S1:k;M1:{S1:k;M1:{S1:k;M1:{S1:k;"
          + "M1:{S1:k;M1:{S1:k;M1:{S1:k;T:…;};};};};};};};};";

  @Test
  void shouldCollapseValuesDeeperThanTheMaximumDepth() {
    // given a value nested past MAX_DEPTH
    Map<String, Object> arguments = nest(CanonicalArguments.MAX_DEPTH + 2, "leaf");

    // when rendered
    String rendered = CanonicalArguments.of(arguments);

    // then it collapses to a depth-truncation marker instead of being rendered in full
    assertTrue(rendered.contains("T:…;"), rendered);
    assertEquals(COLLAPSED_DEEP_RENDERING, rendered);
  }

  @Test
  void shouldNotOverflowTheStackWhenNestingIsHostile() {
    // given arguments nested one hundred thousand levels deep, as an attacker could send
    Object value = "leaf";
    for (int level = 0; level < 100_000; level++) {
      value = Map.of("k", value);
    }
    Map<String, Object> arguments = Map.of("root", value);

    // when rendered
    // then the depth bound cuts the recursion: a StackOverflowError is an Error, which the chain's
    // safeEvaluate does not catch, so it would take the whole invocation down
    assertEquals(COLLAPSED_DEEP_RENDERING, CanonicalArguments.of(arguments));
  }

  @Test
  void shouldRejectNullArguments() {
    // given no map at all
    // when rendered
    // then it fails rather than rendering something that looks like empty arguments
    assertThrows(NullPointerException.class, () -> CanonicalArguments.of(null));
  }

  @Test
  void shouldPreserveRenderingWhenACollectionIsSharedWithinTheBudget() {
    List<Integer> shared = List.of(1);
    Map<String, Object> sharedArguments = Map.of("first", shared, "second", shared);
    Map<String, Object> copiedArguments = Map.of("first", List.of(1), "second", List.of(1));
    assertEquals(CanonicalArguments.of(copiedArguments), CanonicalArguments.of(sharedArguments));
  }

  @Test
  void shouldRejectWhenACollectionRefersToAnAncestor() {
    List<Object> items = new ArrayList<>();
    Map<String, Object> arguments = Map.of("items", items);
    items.add(arguments);
    assertThrows(
        CanonicalArguments.InspectionException.class, () -> CanonicalArguments.of(arguments));
  }

  @Test
  void shouldRejectWhenSharedCollectionsExceedTheVisitBudgetTogether() {
    List<Integer> shared = Collections.nCopies(CanonicalArguments.MAX_VISITS / 2, 1);
    assertTrue(CanonicalArguments.of(Map.of("items", shared)).startsWith("M1:"));
    Map<String, Object> arguments = Map.of("first", shared, "second", shared);
    CanonicalArguments.InspectionException failure =
        assertThrows(
            CanonicalArguments.InspectionException.class, () -> CanonicalArguments.of(arguments));
    assertEquals("Canonical argument visit limit exceeded", failure.getMessage());
  }

  @Test
  void shouldRejectWhenMapEntriesExceedTheVisitBudgetBeforeRenderingValues() {
    Map<String, Object> arguments =
        IntStream.range(0, CanonicalArguments.MAX_VISITS)
            .boxed()
            .collect(Collectors.toMap(String::valueOf, ignored -> (Object) 1));
    CanonicalArguments.InspectionException failure =
        assertThrows(
            CanonicalArguments.InspectionException.class, () -> CanonicalArguments.of(arguments));
    assertEquals("Canonical argument visit limit exceeded", failure.getMessage());
  }

  @Test
  void shouldRejectWhenANestedMapUsesACollectionAsAKey() {
    Map<String, Object> arguments = Map.of("nested", Map.of(List.of(1), "value"));
    CanonicalArguments.InspectionException failure =
        assertThrows(
            CanonicalArguments.InspectionException.class, () -> CanonicalArguments.of(arguments));
    assertEquals("Collection key in canonical arguments", failure.getMessage());
  }

  @Test
  void shouldRejectWhenTextExceedsTheCharacterBudgetTogether() {
    String text = "x".repeat(CanonicalArguments.MAX_CHARACTERS / 2);
    assertTrue(CanonicalArguments.of(Map.of("first", text)).endsWith(";};"));
    Map<String, Object> arguments = Map.of("first", text, "second", text);
    CanonicalArguments.InspectionException failure =
        assertThrows(
            CanonicalArguments.InspectionException.class, () -> CanonicalArguments.of(arguments));
    assertEquals("Canonical argument character limit exceeded", failure.getMessage());
  }

  private static Map<String, Object> nest(int depth, Object leaf) {
    Object value = leaf;
    for (int level = 0; level < depth; level++) {
      value = Map.of("k", value);
    }
    return Map.of("root", value);
  }
}
