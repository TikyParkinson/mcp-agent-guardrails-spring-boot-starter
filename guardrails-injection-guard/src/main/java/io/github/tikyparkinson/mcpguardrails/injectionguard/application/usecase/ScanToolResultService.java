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
package io.github.tikyparkinson.mcpguardrails.injectionguard.application.usecase;

import io.github.tikyparkinson.mcpguardrails.core.domain.ScanBudget;
import io.github.tikyparkinson.mcpguardrails.injectionguard.application.port.in.ScanToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.injectionguard.application.port.out.InjectionRuleSetPort;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.ResultScanResult;
import io.github.tikyparkinson.mcpguardrails.injectionguard.domain.ResultScanner;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Use case: inspects outbound tool results against active prompt-injection rules. */
public final class ScanToolResultService implements ScanToolResultUseCase {

  private final InjectionRuleSetPort ruleSetPort;
  private final ScanBudget budget;

  public ScanToolResultService(InjectionRuleSetPort ruleSetPort) {
    this(ruleSetPort, ScanBudget.defaults());
  }

  public ScanToolResultService(InjectionRuleSetPort ruleSetPort, ScanBudget budget) {
    this.ruleSetPort = Objects.requireNonNull(ruleSetPort, "ruleSetPort");
    this.budget = Objects.requireNonNull(budget, "budget");
  }

  @Override
  public ResultScanResult scan(List<String> textContents, Map<String, Object> structuredContent) {
    return ResultScanner.scan(textContents, structuredContent, ruleSetPort.activeRules(), budget);
  }
}
