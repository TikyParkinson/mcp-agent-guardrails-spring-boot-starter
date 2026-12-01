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
package io.github.tikyparkinson.mcpguardrails.toolintegrity.infrastructure;

import io.github.tikyparkinson.mcpguardrails.toolintegrity.adapter.in.chain.MismatchAction;
import io.github.tikyparkinson.mcpguardrails.toolintegrity.adapter.in.chain.PoisonedDefinitionAction;
import io.github.tikyparkinson.mcpguardrails.toolintegrity.adapter.in.chain.UnknownDefinitionAction;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Tool-integrity configuration, bound to the {@code mcp.guardrails.tool-integrity} prefix.
 *
 * @param enabled whether the tool-integrity guardrail is registered. Default: {@code true}.
 * @param onMismatch action when a definition drifts from its baseline. Default: {@code DENY}.
 * @param onUnknownDefinition action when the invoked tool has no registered definition. Default:
 *     {@code ALLOW}.
 * @param scanOnFirstUse whether new tool definitions are scanned for tool-poisoning indicators
 *     before accepting a TOFU baseline. Default: {@code true}.
 * @param onPoisonedDefinition action when a first-use definition matches poisoning indicators.
 *     Default: {@code DENY}.
 */
@ConfigurationProperties(prefix = "mcp.guardrails.tool-integrity")
public record GuardrailsToolIntegrityProperties(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("DENY") MismatchAction onMismatch,
    @DefaultValue("ALLOW") UnknownDefinitionAction onUnknownDefinition,
    @DefaultValue("true") boolean scanOnFirstUse,
    @DefaultValue("DENY") PoisonedDefinitionAction onPoisonedDefinition) {

  @ConstructorBinding
  public GuardrailsToolIntegrityProperties {
    onMismatch = onMismatch == null ? MismatchAction.DENY : onMismatch;
    onUnknownDefinition =
        onUnknownDefinition == null ? UnknownDefinitionAction.ALLOW : onUnknownDefinition;
    onPoisonedDefinition =
        onPoisonedDefinition == null ? PoisonedDefinitionAction.DENY : onPoisonedDefinition;
  }

  /** Default configuration: enabled, deny on mismatch/poisoning, scan on first use. */
  public GuardrailsToolIntegrityProperties() {
    this(true, MismatchAction.DENY, UnknownDefinitionAction.ALLOW);
  }

  /** Backward-compatible constructor from before pre-TOFU poisoning scanning existed. */
  public GuardrailsToolIntegrityProperties(
      boolean enabled, MismatchAction onMismatch, UnknownDefinitionAction onUnknownDefinition) {
    this(enabled, onMismatch, onUnknownDefinition, true, PoisonedDefinitionAction.DENY);
  }
}
