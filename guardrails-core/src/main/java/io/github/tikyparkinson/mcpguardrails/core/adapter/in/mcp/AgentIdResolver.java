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

import io.github.tikyparkinson.mcpguardrails.core.domain.AgentId;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpSyncServerExchange;

/**
 * Resolves the identity of the calling agent from the MCP server exchange.
 *
 * <p>The default {@link #clientInfoName()} reads the client-declared {@code implementation.name}
 * from the MCP handshake, which is suitable for local/single-client setups but can be spoofed by an
 * untrusted client. Production multi-client deployments should publish a custom bean — for example
 * {@link #fromTransportContext(String)} populated from Spring Security / OAuth2 / mTLS.
 */
@FunctionalInterface
public interface AgentIdResolver {

  /** Fallback identifier used when the exchange provides no usable identity. */
  String UNKNOWN_AGENT = "unknown";

  AgentId resolve(McpSyncServerExchange exchange);

  /**
   * Resolves the calling agent from an asynchronous MCP exchange.
   *
   * <p>Wraps the async exchange in {@link McpSyncServerExchange} and delegates to {@link
   * #resolve(McpSyncServerExchange)} so custom lambdas (for example reading an authenticated
   * principal from {@link McpTransportContext}) are never silently bypassed on async tools.
   */
  default AgentId resolveAsync(McpAsyncServerExchange exchange) {
    return resolve(exchange == null ? null : new McpSyncServerExchange(exchange));
  }

  /**
   * Default resolution: the MCP client implementation name, or {@code "unknown"} when the exchange
   * carries no client info.
   */
  static AgentIdResolver clientInfoName() {
    return AgentIdResolvers.CLIENT_INFO;
  }

  /**
   * True when the given resolver is the unauthenticated {@link #clientInfoName()} default. Used by
   * start-up diagnostics to warn operators running identity-dependent guardrails without an
   * authenticated principal binding.
   */
  static boolean isClientInfoDefault(AgentIdResolver resolver) {
    return resolver == AgentIdResolvers.CLIENT_INFO;
  }

  /**
   * Resolves an authenticated agent identifier stored under {@code contextKey} inside the exchange
   * {@link McpTransportContext} (for example, populated by an HTTP / Spring Security / mTLS
   * filter), falling back to {@code "unknown"} when absent or blank.
   */
  static AgentIdResolver fromTransportContext(String contextKey) {
    return AgentIdResolvers.fromTransportContext(contextKey);
  }
}
