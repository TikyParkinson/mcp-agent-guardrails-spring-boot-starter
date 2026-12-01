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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.tikyparkinson.mcpguardrails.core.domain.AgentId;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AgentIdResolverTest {

  @Test
  void shouldResolveClientNameWhenClientInfoPresent() {
    // given
    McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
    when(exchange.getClientInfo()).thenReturn(new McpSchema.Implementation("my-agent", "2.1"));

    // when / then
    assertEquals("my-agent", AgentIdResolver.clientInfoName().resolve(exchange).value());
  }

  @Test
  void shouldResolveUnknownWhenClientInfoMissing() {
    // given
    McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
    when(exchange.getClientInfo()).thenReturn(null);

    // when / then
    assertEquals("unknown", AgentIdResolver.clientInfoName().resolve(exchange).value());
  }

  @Test
  void shouldResolveUnknownWhenClientNameBlank() {
    // given
    McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
    when(exchange.getClientInfo()).thenReturn(new McpSchema.Implementation("  ", "2.1"));

    // when / then
    assertEquals("unknown", AgentIdResolver.clientInfoName().resolve(exchange).value());
  }

  @Test
  void shouldResolveUnknownWhenClientNameIsNull() {
    // given: the SDK forbids null names, but the resolver defends against contract violations
    McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);
    McpSchema.Implementation clientInfo = mock(McpSchema.Implementation.class);
    when(clientInfo.name()).thenReturn(null);
    when(exchange.getClientInfo()).thenReturn(clientInfo);

    // when / then
    assertEquals("unknown", AgentIdResolver.clientInfoName().resolve(exchange).value());
  }

  @Test
  void shouldResolveUnknownWhenExchangeIsNull() {
    // given / when / then
    assertEquals("unknown", AgentIdResolver.clientInfoName().resolve(null).value());
  }

  @Test
  void shouldDelegateAsyncResolutionToCustomLambdaWithoutFallingBackToClientInfo() {
    // given: a custom lambda resolver reading an authenticated principal (H-03 + H-04)
    AgentIdResolver custom =
        ex -> new AgentId(ex == null ? "anon" : String.valueOf(ex.transportContext().get("sub")));
    McpAsyncServerExchange asyncExchange = mock(McpAsyncServerExchange.class);
    when(asyncExchange.getClientInfo()).thenReturn(new McpSchema.Implementation("spoofed", "1"));
    when(asyncExchange.transportContext())
        .thenReturn(McpTransportContext.create(Map.of("sub", "real-principal")));

    // when / then: async call invokes the custom lambda, never spoofable clientInfo.name
    assertEquals("real-principal", custom.resolveAsync(asyncExchange).value());
    assertEquals("anon", custom.resolveAsync(null).value());
  }

  @Test
  void shouldResolveAsyncClientInfoByDefault() {
    // given
    McpAsyncServerExchange asyncExchange = mock(McpAsyncServerExchange.class);
    when(asyncExchange.getClientInfo()).thenReturn(new McpSchema.Implementation("async-bot", "1"));

    // when / then
    assertEquals("async-bot", AgentIdResolver.clientInfoName().resolveAsync(asyncExchange).value());
    assertEquals("unknown", AgentIdResolver.clientInfoName().resolveAsync(null).value());
  }

  @Test
  void shouldDistinguishClientInfoDefaultFromCustomResolvers() {
    // given / when / then
    assertTrue(AgentIdResolver.isClientInfoDefault(AgentIdResolver.clientInfoName()));
    assertFalse(AgentIdResolver.isClientInfoDefault(AgentIdResolver.fromTransportContext("sub")));
    assertFalse(AgentIdResolver.isClientInfoDefault(null));
  }

  @Test
  void shouldResolveAuthenticatedPrincipalFromTransportContextForSyncAndAsync() {
    // given: transport context populated by an authenticated filter (H-03)
    AgentIdResolver resolver = AgentIdResolver.fromTransportContext("auth.subject");
    McpTransportContext context = McpTransportContext.create(Map.of("auth.subject", " svc-agent "));

    McpSyncServerExchange syncExchange = mock(McpSyncServerExchange.class);
    when(syncExchange.transportContext()).thenReturn(context);
    McpAsyncServerExchange asyncExchange = mock(McpAsyncServerExchange.class);
    when(asyncExchange.transportContext()).thenReturn(context);

    // when / then
    assertEquals("svc-agent", resolver.resolve(syncExchange).value());
    assertEquals("svc-agent", resolver.resolveAsync(asyncExchange).value());
  }

  @Test
  void shouldFallBackToUnknownWhenTransportContextPrincipalIsMissingOrInvalid() {
    // given
    AgentIdResolver resolver = AgentIdResolver.fromTransportContext("auth.subject");
    McpSyncServerExchange noCtx = mock(McpSyncServerExchange.class);
    when(noCtx.transportContext()).thenReturn(null);
    McpSyncServerExchange blankValue = mock(McpSyncServerExchange.class);
    when(blankValue.transportContext())
        .thenReturn(McpTransportContext.create(Map.of("auth.subject", "   ")));
    McpSyncServerExchange nonString = mock(McpSyncServerExchange.class);
    when(nonString.transportContext())
        .thenReturn(McpTransportContext.create(Map.of("auth.subject", 42)));

    // when / then
    assertEquals("unknown", resolver.resolve(null).value());
    assertEquals("unknown", resolver.resolveAsync(null).value());
    assertEquals("unknown", resolver.resolve(noCtx).value());
    assertEquals("unknown", resolver.resolve(blankValue).value());
    assertEquals("unknown", resolver.resolve(nonString).value());
  }

  @Test
  void shouldRejectNullOrBlankTransportContextKey() {
    // given / when / then
    assertThrows(NullPointerException.class, () -> AgentIdResolver.fromTransportContext(null));
    assertThrows(IllegalArgumentException.class, () -> AgentIdResolver.fromTransportContext("  "));
  }
}
