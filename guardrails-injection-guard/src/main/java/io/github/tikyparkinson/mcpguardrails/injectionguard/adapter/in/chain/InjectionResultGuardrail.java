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

import io.github.tikyparkinson.mcpguardrails.core.application.port.out.ResultGuardrail;
import io.github.tikyparkinson.mcpguardrails.core.domain.Block;
import io.github.tikyparkinson.mcpguardrails.core.domain.PassThrough;
import io.github.tikyparkinson.mcpguardrails.core.domain.Redact;
import io.github.tikyparkinson.mcpguardrails.core.domain.ResultDecision;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolResultContext;
import io.github.tikyparkinson.mcpguardrails.injectionguard.application.port.in.ScanToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.InjectionSeverity;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.ResultScanResult;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.ScanResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Outbound guardrail against Indirect Prompt Injection (OWASP LLM01:2025): inspects tool outputs
 * before they enter the model's context.
 *
 * <p>Findings in {@code structuredContent} and scans that exhaust {@code ScanBudget} always fail
 * closed with {@link Block}. Findings in {@code textContents} either {@link Block} the result or
 * {@link Redact} the offending items into quarantine markers depending on {@link
 * ResultInjectionAction}.
 */
public final class InjectionResultGuardrail implements ResultGuardrail {

  public static final String GUARDRAIL_NAME = "injection-guard";

  private final ScanToolResultUseCase scanResult;
  private final ResultInjectionAction onResultInjection;
  private final InjectionSeverity minimumSeverity;
  private final Set<String> monitoredTools;

  public InjectionResultGuardrail(
      ScanToolResultUseCase scanResult,
      ResultInjectionAction onResultInjection,
      InjectionSeverity minimumSeverity,
      Set<String> monitoredTools) {
    this.scanResult = Objects.requireNonNull(scanResult, "scanResult");
    this.onResultInjection = Objects.requireNonNull(onResultInjection, "onResultInjection");
    this.minimumSeverity = Objects.requireNonNull(minimumSeverity, "minimumSeverity");
    this.monitoredTools = Set.copyOf(Objects.requireNonNull(monitoredTools, "monitoredTools"));
  }

  @Override
  public String name() {
    return GUARDRAIL_NAME;
  }

  @Override
  public int order() {
    return 50;
  }

  @Override
  public boolean appliesTo(ToolName toolName) {
    return monitoredTools.isEmpty() || monitoredTools.contains(toolName.value());
  }

  @Override
  public ResultDecision inspect(ToolResultContext context) {
    Objects.requireNonNull(context, "context");
    if (!appliesTo(context.toolName())) {
      return new PassThrough();
    }
    ResultScanResult outcome = scanResult.scan(context.textContents(), context.structuredContent());
    List<ScanResult.Finding> structured = filterBySeverity(outcome.structuredFindings());
    if (!structured.isEmpty()) {
      return new Block(
          "indirect prompt injection detected in structured tool result (%s)"
              .formatted(describe(structured)));
    }
    if (!outcome.complete()) {
      return new Block("tool result could not be fully scanned for indirect prompt injection");
    }

    List<String> originals = context.textContents();
    List<String> sanitized = new ArrayList<>(originals.size());
    List<ScanResult.Finding> textFindings = new ArrayList<>();
    for (int index = 0; index < originals.size(); index++) {
      List<ScanResult.Finding> matches = filterBySeverity(outcome.findingsPerText().get(index));
      if (matches.isEmpty()) {
        sanitized.add(originals.get(index));
      } else {
        textFindings.addAll(matches);
        String rules =
            matches.stream()
                .map(ScanResult.Finding::ruleId)
                .distinct()
                .collect(Collectors.joining(","));
        sanitized.add("[REDACTED:prompt-injection:" + rules + "]");
      }
    }
    if (textFindings.isEmpty()) {
      return new PassThrough();
    }
    String detail = describe(textFindings);
    return switch (onResultInjection) {
      case BLOCK ->
          new Block("indirect prompt injection detected in tool result (%s)".formatted(detail));
      case REDACT -> new Redact(sanitized, detail);
    };
  }

  private List<ScanResult.Finding> filterBySeverity(List<ScanResult.Finding> findings) {
    return findings.stream()
        .filter(finding -> finding.severity().compareTo(minimumSeverity) >= 0)
        .toList();
  }

  private static String describe(List<ScanResult.Finding> findings) {
    return findings.stream()
        .map(finding -> finding.ruleId() + "@" + finding.argumentPath())
        .collect(Collectors.joining(", "));
  }
}
