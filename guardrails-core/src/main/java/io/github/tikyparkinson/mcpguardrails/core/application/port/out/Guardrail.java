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
package io.github.tikyparkinson.mcpguardrails.core.application.port.out;

import io.github.tikyparkinson.mcpguardrails.core.domain.GuardrailDecision;
import io.github.tikyparkinson.mcpguardrails.core.domain.GuardrailEvaluation;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import java.util.List;

/**
 * SPI implemented by each guardrail feature module (audit, authz, injection-guard, ratelimit).
 *
 * <p>Implementations must be side-effect safe with respect to the chain: business rejections are
 * expressed as {@code Deny}, never as thrown exceptions.
 */
public interface Guardrail {

  /** Stable, unique name of this guardrail (e.g. {@code "authz"}). Never null nor blank. */
  String name();

  /** Evaluation order: lower runs earlier. Ties are broken by {@link #name()} ascending. */
  default int order() {
    return 0;
  }

  /** Evaluates the invocation context. Never returns null. */
  GuardrailDecision evaluate(ToolInvocationContext context);

  /**
   * Evaluates the invocation with read-only visibility of decisions already made by earlier
   * guardrails in the chain.
   *
   * <p>Stateful guardrails (such as rate limiting, session correlation or anomaly history) can
   * override this method to avoid mutating quotas or session state when an earlier guardrail
   * already denied the invocation. The default delegates to {@link
   * #evaluate(ToolInvocationContext)} so existing guardrails remain source- and
   * behaviour-compatible.
   */
  default GuardrailDecision evaluate(
      ToolInvocationContext context, List<GuardrailEvaluation> priorEvaluations) {
    return evaluate(context);
  }
}
