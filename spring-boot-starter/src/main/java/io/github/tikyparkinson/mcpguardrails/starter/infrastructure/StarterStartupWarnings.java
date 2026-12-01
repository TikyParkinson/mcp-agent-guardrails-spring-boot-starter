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

import io.github.tikyparkinson.mcpguardrails.authz.domain.PermissionEffect;
import io.github.tikyparkinson.mcpguardrails.authz.infrastructure.GuardrailsAuthzProperties;
import io.github.tikyparkinson.mcpguardrails.core.adapter.in.mcp.AgentIdResolver;
import io.github.tikyparkinson.mcpguardrails.core.application.port.out.EscalationResolver;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * What the assembled set of guardrails cannot do with the beans it was given.
 *
 * <p>A wiring that is present but inert is indistinguishable from one that works, and an operator
 * who believes in a protection they do not have is worse off than one who knows they have none.
 * ARCHITECTURE.md §5.2 makes announcing that a requirement rather than a courtesy.
 */
public final class StarterStartupWarnings {

  private StarterStartupWarnings() {}

  /**
   * Warnings for the given wiring, empty when nothing is worth saying.
   *
   * @param escalationResolver the resolver in the context, or {@code null} when there is none
   * @param escalatingGuardrails names of guardrails that can return {@code Escalate}
   */
  public static List<String> of(
      EscalationResolver escalationResolver, List<String> escalatingGuardrails) {
    Objects.requireNonNull(escalatingGuardrails, "escalatingGuardrails");
    if (escalationResolver != null || escalatingGuardrails.isEmpty()) {
      return List.of();
    }
    return List.of(
        "%s can escalate an invocation, but no EscalationResolver is registered, so an escalation"
                .formatted(String.join(", ", escalatingGuardrails))
            + " returns an error to the agent instead of reaching a person. That is fail-closed but"
            + " indistinguishable from a failure. Add guardrails-approval-gate to the classpath, or"
            + " publish your own EscalationResolver bean.");
  }

  /**
   * Warnings for the given wiring, including escalation and permissive-authz checks.
   *
   * @param escalationResolver the resolver in the context, or {@code null} when there is none
   * @param escalatingGuardrails names of guardrails that can return {@code Escalate}
   * @param authzProperties active authz properties, or {@code null} when authz is absent
   */
  public static List<String> of(
      EscalationResolver escalationResolver,
      List<String> escalatingGuardrails,
      GuardrailsAuthzProperties authzProperties) {
    List<String> warnings = new ArrayList<>(of(escalationResolver, escalatingGuardrails));
    if (isPermissiveWithoutRules(authzProperties)) {
      warnings.add(
          "authz is enabled with default-effect=ALLOW and no rules under"
              + " mcp.guardrails.authz.rules, so every tool call is permitted. Set"
              + " default-effect=DENY with explicit allow rules for production deployments.");
    }
    return List.copyOf(warnings);
  }

  /**
   * Warnings for the given wiring, including escalation, permissive-authz and unauthenticated
   * agent-identity checks.
   *
   * @param escalationResolver the resolver in the context, or {@code null} when there is none
   * @param escalatingGuardrails names of guardrails that can return {@code Escalate}
   * @param authzProperties active authz properties, or {@code null} when authz is absent
   * @param agentIdResolver active agent identifier resolver, or {@code null} when absent
   * @param identityDependentGuardrails names of registered guardrails that rely on {@code agentId}
   */
  public static List<String> of(
      EscalationResolver escalationResolver,
      List<String> escalatingGuardrails,
      GuardrailsAuthzProperties authzProperties,
      AgentIdResolver agentIdResolver,
      List<String> identityDependentGuardrails) {
    Objects.requireNonNull(identityDependentGuardrails, "identityDependentGuardrails");
    List<String> warnings =
        new ArrayList<>(of(escalationResolver, escalatingGuardrails, authzProperties));
    if (AgentIdResolver.isClientInfoDefault(agentIdResolver)
        && !identityDependentGuardrails.isEmpty()) {
      warnings.add(
          "AgentIdResolver defaults to clientInfo.name (self-declared by the MCP client) while %s"
                  .formatted(String.join(", ", identityDependentGuardrails))
              + " depend on agent identity. Publish a custom AgentIdResolver bean (for example"
              + " AgentIdResolver.fromTransportContext(...) backed by Spring Security / OAuth2 /"
              + " mTLS) in multi-client deployments.");
    }
    return List.copyOf(warnings);
  }

  private static boolean isPermissiveWithoutRules(GuardrailsAuthzProperties authzProperties) {
    return authzProperties != null
        && authzProperties.enabled()
        && authzProperties.defaultEffect() == PermissionEffect.ALLOW
        && authzProperties.rules().isEmpty();
  }
}
