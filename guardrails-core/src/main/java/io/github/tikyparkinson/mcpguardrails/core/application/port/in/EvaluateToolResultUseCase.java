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
package io.github.tikyparkinson.mcpguardrails.core.application.port.in;

import io.github.tikyparkinson.mcpguardrails.core.domain.ResultVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolResultContext;

/** Inbound port used by the MCP adapter to evaluate a tool result through the outbound chain. */
public interface EvaluateToolResultUseCase {

  /** Evaluates the tool result. Never returns null. */
  ResultVerdict evaluate(ToolResultContext context);

  /** Observes a block before projection, without access to the rejected result. */
  default void projectionBlocked(ToolInvocationContext invocation, String reason) {}

  /** True only when the tool is excluded from all outbound inspection. */
  default boolean canPassUnprojected(ToolName toolName) {
    return false;
  }

  /** True when the result can pass through without constructing an inspection context. */
  default boolean isNoOp() {
    return false;
  }
}
