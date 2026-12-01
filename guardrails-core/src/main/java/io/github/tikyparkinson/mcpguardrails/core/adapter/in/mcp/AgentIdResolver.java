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
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Objects;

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
   * <p>The default reads {@code clientInfo.name} from the async exchange so lambdas written against
   * {@link #resolve(McpSyncServerExchange)} remain source-compatible; resolvers that extract an
   * authenticated principal from the transport context override both methods.
   */
  default AgentId resolveAsync(McpAsyncServerExchange exchange) {
    return fromClientInfo(exchange == null ? null : exchange.getClientInfo());
  }

  /**
   * Default resolution: the MCP client implementation name, or {@code "unknown"} when the exchange
   * carries no client info.
   */
  static AgentIdResolver clientInfoName() {
    return ClientInfoResolver.INSTANCE;
  }

  /**
   * True when the given resolver is the unauthenticated {@link #clientInfoName()} default. Used by
   * start-up diagnostics to warn operators running identity-dependent guardrails without an
   * authenticated principal binding.
   */
  static boolean isClientInfoDefault(AgentIdResolver resolver) {
    return resolver == ClientInfoResolver.INSTANCE;
  }

  /**
   * Resolves an authenticated agent identifier stored under {@code contextKey} inside the exchange
   * {@link McpTransportContext} (for example, populated by an HTTP / Spring Security / mTLS
   * filter), falling back to {@code "unknown"} when absent or blank.
   */
  static AgentIdResolver fromTransportContext(String contextKey) {
    Objects.requireNonNull(contextKey, "contextKey");
    if (contextKey.isBlank()) {
      throw new IllegalArgumentException("contextKey must not be blank");
    }
    return new TransportContextResolver(contextKey);
  }

  private static AgentId fromClientInfo(McpSchema.Implementation clientInfo) {
    if (clientInfo == null || clientInfo.name() == null || clientInfo.name().isBlank()) {
      return new AgentId(UNKNOWN_AGENT);
    }
    return new AgentId(clientInfo.name());
  }

  private static AgentId fromContext(McpTransportContext context, String key) {
    if (context == null) {
      return new AgentId(UNKNOWN_AGENT);
    }
    Object raw = context.get(key);
    if (raw instanceof String value && !value.isBlank()) {
      return new AgentId(value.strip());
    }
    return new AgentId(UNKNOWN_AGENT);
  }

  /** Named singleton so start-up checks can tell the default apart from user-provided beans. */
  enum ClientInfoResolver implements AgentIdResolver {
    INSTANCE;

    @Override
    public AgentId resolve(McpSyncServerExchange exchange) {
      return fromClientInfo(exchange == null ? null : exchange.getClientInfo());
    }
  }

  /** Reads the authenticated principal from {@link McpTransportContext} for both sync and async. */
  final class TransportContextResolver implements AgentIdResolver {

    private final String contextKey;

    private TransportContextResolver(String contextKey) {
      this.contextKey = contextKey;
    }

    @Override
    public AgentId resolve(McpSyncServerExchange exchange) {
      return fromContext(exchange == null ? null : exchange.transportContext(), contextKey);
    }

    @Override
    public AgentId resolveAsync(McpAsyncServerExchange exchange) {
      return fromContext(exchange == null ? null : exchange.transportContext(), contextKey);
    }
  }
}
