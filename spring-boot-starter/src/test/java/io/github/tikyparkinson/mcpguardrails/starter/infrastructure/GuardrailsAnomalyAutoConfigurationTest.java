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
package io.github.tikyparkinson.mcpguardrails.starter.infrastructure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.tikyparkinson.mcpguardrails.anomaly.adapter.in.chain.AnomalyGuardrail;
import io.github.tikyparkinson.mcpguardrails.anomaly.application.port.in.DetectAnomalyUseCase;
import io.github.tikyparkinson.mcpguardrails.anomaly.application.port.out.InvocationHistoryPort;
import io.github.tikyparkinson.mcpguardrails.anomaly.domain.AnomalyDetected;
import io.github.tikyparkinson.mcpguardrails.anomaly.domain.AnomalyKind;
import io.github.tikyparkinson.mcpguardrails.anomaly.domain.NoAnomaly;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class GuardrailsAnomalyAutoConfigurationTest {

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(GuardrailsAnomalyAutoConfiguration.class))
          .withPropertyValues("mcp.guardrails.anomaly.repeat-threshold=3");

  @Test
  void shouldFailStartupWhenDefaultHistoryCannotRetainTheRepeatThreshold() {
    runner
        .withPropertyValues("mcp.guardrails.anomaly.max-records-per-agent=2")
        .run(
            context ->
                assertThat(context)
                    .hasFailed()
                    .getFailure()
                    .hasRootCauseMessage(
                        "mcp.guardrails.anomaly.max-records-per-agent (2) must be at least "
                            + "mcp.guardrails.anomaly.repeat-threshold (3)"));
  }

  @Test
  void shouldDetectRepetitionWhenDefaultHistoryCapEqualsTheRepeatThreshold() {
    runner
        .withPropertyValues("mcp.guardrails.anomaly.max-records-per-agent=3")
        .run(
            context -> {
              DetectAnomalyUseCase detector = context.getBean(DetectAnomalyUseCase.class);
              Instant now = Instant.EPOCH;
              assertThat(detector.inspect("agent", "search", Map.of("q", "sample"), now))
                  .isInstanceOf(NoAnomaly.class);
              assertThat(
                      detector.inspect(
                          "agent", "search", Map.of("q", "sample"), now.plusSeconds(1)))
                  .isInstanceOf(NoAnomaly.class);
              assertThat(
                      detector.inspect(
                          "agent", "search", Map.of("q", "sample"), now.plusSeconds(2)))
                  .isInstanceOfSatisfying(
                      AnomalyDetected.class,
                      verdict ->
                          assertThat(verdict.signals())
                              .singleElement()
                              .satisfies(
                                  signal ->
                                      assertThat(signal.kind())
                                          .isEqualTo(AnomalyKind.REPETITION_LOOP)));
            });
  }

  @Test
  void shouldStartWhenCustomHistoryReplacesTheDefault() {
    InvocationHistoryPort customHistory = mock(InvocationHistoryPort.class);
    runner
        .withPropertyValues("mcp.guardrails.anomaly.max-records-per-agent=2")
        .withBean(InvocationHistoryPort.class, () -> customHistory)
        .run(
            context -> {
              assertThat(context).hasSingleBean(InvocationHistoryPort.class);
              assertThat(context.getBean(InvocationHistoryPort.class)).isSameAs(customHistory);
            });
  }

  @Test
  void shouldStartWhenRepetitionDetectionIsDisabled() {
    runner
        .withPropertyValues(
            "mcp.guardrails.anomaly.max-records-per-agent=2",
            "mcp.guardrails.anomaly.enabled=false")
        .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(AnomalyGuardrail.class));
  }
}
