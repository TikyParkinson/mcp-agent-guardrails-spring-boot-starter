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
package io.github.tikyparkinson.mcpguardrails.injectionguard.adapter.in.chain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.tikyparkinson.mcpguardrails.core.domain.AgentId;
import io.github.tikyparkinson.mcpguardrails.core.domain.Block;
import io.github.tikyparkinson.mcpguardrails.core.domain.PassThrough;
import io.github.tikyparkinson.mcpguardrails.core.domain.Redact;
import io.github.tikyparkinson.mcpguardrails.core.domain.ResultDecision;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolResultContext;
import io.github.tikyparkinson.mcpguardrails.injectionguard.application.port.in.ScanToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.injectionguard.application.usecase.ScanToolResultService;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.BuiltInInjectionRules;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.InjectionSeverity;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.ResultScanResult;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.ScanResult;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Covers outbound indirect prompt injection guardrail behavior (H-05). */
class InjectionResultGuardrailTest {

  private static final Instant NOW = Instant.parse("2026-07-26T10:00:00Z");

  private final ScanToolResultUseCase useCase = mock(ScanToolResultUseCase.class);

  private static ToolResultContext context(
      String tool, List<String> texts, Map<String, Object> structured) {
    return new ToolResultContext(
        new AgentId("agent-1"), new ToolName(tool), NOW, texts, structured, false);
  }

  @Test
  void shouldExposeStableNameAndOrder() {
    InjectionResultGuardrail guardrail =
        new InjectionResultGuardrail(
            useCase, ResultInjectionAction.BLOCK, InjectionSeverity.MALICIOUS, Set.of());
    assertEquals("injection-guard", guardrail.name());
    assertEquals(50, guardrail.order());
  }

  @Test
  void shouldPassThroughWhenResultIsCleanOrBelowMinimumSeverity() {
    // given: SUSPICIOUS finding below MALICIOUS threshold
    when(useCase.scan(List.of("long-b64"), Map.of()))
        .thenReturn(
            new ResultScanResult(
                List.of(
                    List.of(
                        new ScanResult.Finding(
                            "base64-blob", InjectionSeverity.SUSPICIOUS, "result.text[0]"))),
                List.of(),
                true));
    InjectionResultGuardrail guardrail =
        new InjectionResultGuardrail(
            useCase, ResultInjectionAction.BLOCK, InjectionSeverity.MALICIOUS, Set.of());

    // when / then
    assertInstanceOf(
        PassThrough.class, guardrail.inspect(context("fetch_page", List.of("long-b64"), Map.of())));
  }

  @Test
  void shouldBlockWhenMaliciousIndirectInjectionIsDetectedInBlockMode() {
    // given
    when(useCase.scan(List.of("evil"), Map.of()))
        .thenReturn(
            new ResultScanResult(
                List.of(
                    List.of(
                        new ScanResult.Finding(
                            "ignore-previous-instructions",
                            InjectionSeverity.MALICIOUS,
                            "result.text[0]"))),
                List.of(),
                true));
    InjectionResultGuardrail guardrail =
        new InjectionResultGuardrail(
            useCase, ResultInjectionAction.BLOCK, InjectionSeverity.MALICIOUS, Set.of());

    // when
    ResultDecision decision = guardrail.inspect(context("fetch_page", List.of("evil"), Map.of()));

    // then
    Block block = assertInstanceOf(Block.class, decision);
    assertTrue(block.reason().contains("ignore-previous-instructions@result.text[0]"));
  }

  @Test
  void shouldQuarantineFlaggedTextsOnlyWhenConfiguredToRedact() {
    // given: index 0 clean, index 1 poisoned
    when(useCase.scan(List.of("safe text", "poisoned"), Map.of()))
        .thenReturn(
            new ResultScanResult(
                List.of(
                    List.of(),
                    List.of(
                        new ScanResult.Finding(
                            "override-role", InjectionSeverity.MALICIOUS, "result.text[1]"))),
                List.of(),
                true));
    InjectionResultGuardrail guardrail =
        new InjectionResultGuardrail(
            useCase, ResultInjectionAction.REDACT, InjectionSeverity.MALICIOUS, Set.of());

    // when
    ResultDecision decision =
        guardrail.inspect(context("fetch_page", List.of("safe text", "poisoned"), Map.of()));

    // then
    Redact redact = assertInstanceOf(Redact.class, decision);
    assertEquals(
        List.of("safe text", "[REDACTED:prompt-injection:override-role]"),
        redact.sanitizedContents());
    assertEquals("override-role@result.text[1]", redact.reason());
  }

  @Test
  void shouldAlwaysBlockStructuredInjectionAndIncompleteScansEvenInRedactMode() {
    // given: structured finding always blocks
    when(useCase.scan(List.of("ok"), Map.of("k", "evil")))
        .thenReturn(
            new ResultScanResult(
                List.of(List.of()),
                List.of(
                    new ScanResult.Finding(
                        "reveal-system-prompt",
                        InjectionSeverity.MALICIOUS,
                        "result.structured.k")),
                true));
    InjectionResultGuardrail redactMode =
        new InjectionResultGuardrail(
            useCase, ResultInjectionAction.REDACT, InjectionSeverity.MALICIOUS, Set.of());
    Block structuredBlock =
        assertInstanceOf(
            Block.class,
            redactMode.inspect(context("fetch_page", List.of("ok"), Map.of("k", "evil"))));
    assertTrue(structuredBlock.reason().contains("reveal-system-prompt@result.structured.k"));

    // given: incomplete scan always blocks fail-closed
    when(useCase.scan(List.of("huge"), Map.of()))
        .thenReturn(new ResultScanResult(List.of(List.of()), List.of(), false));
    Block incompleteBlock =
        assertInstanceOf(
            Block.class, redactMode.inspect(context("fetch_page", List.of("huge"), Map.of())));
    assertTrue(incompleteBlock.reason().contains("could not be fully scanned"));
  }

  @Test
  void shouldRespectMonitoredToolsAllowlistWhenConfigured() {
    // given: only fetch_page is monitored
    when(useCase.scan(List.of("bad"), Map.of()))
        .thenReturn(
            new ResultScanResult(
                List.of(
                    List.of(
                        new ScanResult.Finding(
                            "do-anything-now", InjectionSeverity.SUSPICIOUS, "result.text[0]"))),
                List.of(),
                true));
    InjectionResultGuardrail scoped =
        new InjectionResultGuardrail(
            useCase,
            ResultInjectionAction.BLOCK,
            InjectionSeverity.SUSPICIOUS,
            Set.of("fetch_page"));

    // when: unmonitored tool returns text -> skipped without scanning
    assertInstanceOf(
        PassThrough.class, scoped.inspect(context("internal_calc", List.of("bad"), Map.of())));
    verifyNoInteractions(useCase);

    // when: monitored tool returns text -> scanned and blocked
    assertInstanceOf(Block.class, scoped.inspect(context("fetch_page", List.of("bad"), Map.of())));
  }

  @Test
  void shouldRejectNullArguments() {
    assertThrows(
        NullPointerException.class,
        () ->
            new InjectionResultGuardrail(
                null, ResultInjectionAction.BLOCK, InjectionSeverity.MALICIOUS, Set.of()));
    assertThrows(
        NullPointerException.class,
        () -> new InjectionResultGuardrail(useCase, null, InjectionSeverity.MALICIOUS, Set.of()));
    assertThrows(
        NullPointerException.class,
        () -> new InjectionResultGuardrail(useCase, ResultInjectionAction.BLOCK, null, Set.of()));
    assertThrows(
        NullPointerException.class,
        () ->
            new InjectionResultGuardrail(
                useCase, ResultInjectionAction.BLOCK, InjectionSeverity.MALICIOUS, null));
    InjectionResultGuardrail guardrail =
        new InjectionResultGuardrail(
            useCase, ResultInjectionAction.BLOCK, InjectionSeverity.MALICIOUS, Set.of());
    assertThrows(NullPointerException.class, () -> guardrail.inspect(null));
  }

  @Test
  void shouldBlockWhenTextStructuredContentOrDecodedTextExceedsNormalizationLimit() {
    String overLimit = "\u0301".repeat(65);
    String encoded = Base64.getEncoder().encodeToString(overLimit.getBytes(StandardCharsets.UTF_8));
    Map<String, Object> cleanStructure = Map.of("body", "ordinary content");
    InjectionResultGuardrail realGuardrail =
        new InjectionResultGuardrail(
            new ScanToolResultService(BuiltInInjectionRules::defaults),
            ResultInjectionAction.REDACT,
            InjectionSeverity.MALICIOUS,
            Set.of());
    for (ToolResultContext result :
        List.of(
            context("fetch_page", List.of(overLimit), cleanStructure),
            context("fetch_page", List.of("attachment: " + encoded), cleanStructure),
            context("fetch_page", List.of("ok"), Map.of("body", overLimit)))) {
      Block block = assertInstanceOf(Block.class, realGuardrail.inspect(result));
      assertTrue(block.reason().contains("could not be fully scanned"));
    }
  }
}
