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
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Objects;

/** Built-in {@link AgentIdResolver} implementations kept out of the public interface body. */
final class AgentIdResolvers {

  static final AgentIdResolver CLIENT_INFO = new ClientInfoResolver();

  private AgentIdResolvers() {}

  static AgentIdResolver fromTransportContext(String contextKey) {
    Objects.requireNonNull(contextKey, "contextKey");
    if (contextKey.isBlank()) {
      throw new IllegalArgumentException("contextKey must not be blank");
    }
    return new TransportContextResolver(contextKey);
  }

  private static final class ClientInfoResolver implements AgentIdResolver {

    @Override
    public AgentId resolve(McpSyncServerExchange exchange) {
      McpSchema.Implementation clientInfo = exchange == null ? null : exchange.getClientInfo();
      if (clientInfo == null || clientInfo.name() == null || clientInfo.name().isBlank()) {
        return new AgentId(UNKNOWN_AGENT);
      }
      return new AgentId(clientInfo.name());
    }
  }

  private static final class TransportContextResolver implements AgentIdResolver {

    private final String contextKey;

    private TransportContextResolver(String contextKey) {
      this.contextKey = contextKey;
    }

    @Override
    public AgentId resolve(McpSyncServerExchange exchange) {
      McpTransportContext context = exchange == null ? null : exchange.transportContext();
      if (context == null) {
        return new AgentId(UNKNOWN_AGENT);
      }
      Object raw = context.get(contextKey);
      if (raw instanceof String value && !value.isBlank()) {
        return new AgentId(value.strip());
      }
      return new AgentId(UNKNOWN_AGENT);
    }
  }
}
