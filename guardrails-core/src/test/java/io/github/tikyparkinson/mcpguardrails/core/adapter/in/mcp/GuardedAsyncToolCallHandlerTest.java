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
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolInvocationUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.out.EscalationResolver;
import io.github.tikyparkinson.mcpguardrails.core.domain.Allow;
import io.github.tikyparkinson.mcpguardrails.core.domain.ApprovedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.Block;
import io.github.tikyparkinson.mcpguardrails.core.domain.ChainVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.Deny;
import io.github.tikyparkinson.mcpguardrails.core.domain.Escalate;
import io.github.tikyparkinson.mcpguardrails.core.domain.EscalationOutcome;
import io.github.tikyparkinson.mcpguardrails.core.domain.PassThrough;
import io.github.tikyparkinson.mcpguardrails.core.domain.PendingDecision;
import io.github.tikyparkinson.mcpguardrails.core.domain.Redact;
import io.github.tikyparkinson.mcpguardrails.core.domain.RejectedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.ResultVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Covers async MCP tool specification decoration and invocation handling (H-04). */
class GuardedAsyncToolCallHandlerTest {

  private static final Instant NOW = Instant.parse("2026-07-26T10:00:00Z");
  private static final Clock FIXED_CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
  private static final EvaluateToolResultUseCase PASS_THROUGH =
      ctx -> new ResultVerdict(new PassThrough(), List.of());

  private static String firstText(McpSchema.CallToolResult result) {
    return ((McpSchema.TextContent) result.content().getFirst()).text();
  }

  private static McpSchema.CallToolResult okResult(String text) {
    return McpSchema.CallToolResult.builder().addTextContent(text).build();
  }

  @Test
  void shouldAllowAndApplyOutboundRedactionOnAsyncSpecification() {
    // given
    McpAsyncServerExchange exchange = mock(McpAsyncServerExchange.class);
    when(exchange.getClientInfo()).thenReturn(new McpSchema.Implementation("copilot", "1.0"));
    when(exchange.sessionId()).thenReturn("sess-async-1");
    AtomicReference<ToolInvocationContext> captured = new AtomicReference<>();

    McpServerFeatures.AsyncToolSpecification spec =
        McpServerFeatures.AsyncToolSpecification.builder()
            .tool(McpSchema.Tool.builder("read_file").build())
            .callHandler((ex, req) -> Mono.just(okResult("secret-value")))
            .build();

    McpServerFeatures.AsyncToolSpecification decorated =
        GuardrailToolDecorator.decorateAsync(
            spec,
            ctx -> {
              captured.set(ctx);
              return new ChainVerdict(new Allow(), List.of());
            },
            ctx -> new ResultVerdict(new Redact(List.of("[REDACTED]"), "secret"), List.of()),
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            null);

    // when
    McpSchema.CallToolResult result =
        decorated
            .callHandler()
            .apply(exchange, new McpSchema.CallToolRequest("read_file", null))
            .block();

    // then
    assertNotSame(spec, decorated);
    assertEquals("[REDACTED]", firstText(result));
    assertEquals("copilot", captured.get().agentId().value());
    assertEquals("sess-async-1", captured.get().metadata().get(GuardedToolCallHandler.SESSION_ID));
  }

  @Test
  void shouldDenyWithoutInvokingAsyncDelegate() {
    // given
    @SuppressWarnings("unchecked")
    BiFunction<McpAsyncServerExchange, McpSchema.CallToolRequest, Mono<McpSchema.CallToolResult>>
        delegate = mock(BiFunction.class);
    GuardedAsyncToolCallHandler handler =
        new GuardedAsyncToolCallHandler(
            delegate,
            ctx -> new ChainVerdict(new Deny("forbidden"), List.of()),
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            null);

    // when
    McpSchema.CallToolResult result =
        handler.apply(null, new McpSchema.CallToolRequest("drop_db", Map.of())).block();

    // then
    assertTrue(result.isError());
    assertEquals("Tool call denied by guardrails: forbidden", firstText(result));
    verifyNoInteractions(delegate);
  }

  @Test
  void shouldHandleEscalationPathsAndOutboundBlocking() {
    // given: no resolver fails closed
    GuardedAsyncToolCallHandler noResolver =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> Mono.just(okResult("ok")),
            ctx -> new ChainVerdict(new Escalate("sensitive"), List.of()),
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            null);
    McpSchema.CallToolResult noResolverResult =
        noResolver.apply(null, new McpSchema.CallToolRequest("send", Map.of())).block();
    assertTrue(noResolverResult.isError());
    assertTrue(firstText(noResolverResult).contains("requires approval"));

    // given: approved escalation still runs outbound chain (and blocks if outbound blocks)
    EscalationResolver approve = (ctx, v) -> new ApprovedExecution("alice");
    GuardedAsyncToolCallHandler approvedThenBlocked =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> Mono.just(okResult("leaked")),
            ctx -> new ChainVerdict(new Escalate("sensitive"), List.of()),
            ctx -> new ResultVerdict(new Block("secret leak"), List.of()),
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            approve);
    McpSchema.CallToolResult blockedResult =
        approvedThenBlocked.apply(null, new McpSchema.CallToolRequest("send", Map.of())).block();
    assertTrue(blockedResult.isError());
    assertEquals("Tool result blocked by guardrails: secret leak", firstText(blockedResult));

    // given: rejected escalation does not invoke delegate
    EscalationResolver reject = (ctx, v) -> new RejectedExecution("denied by alice");
    GuardedAsyncToolCallHandler rejected =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> Mono.just(okResult("should not run")),
            ctx -> new ChainVerdict(new Escalate("sensitive"), List.of()),
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            reject);
    McpSchema.CallToolResult rejectedResult =
        rejected.apply(null, new McpSchema.CallToolRequest("send", Map.of())).block();
    assertTrue(rejectedResult.isError());
    assertEquals("Tool call not approved: denied by alice", firstText(rejectedResult));
  }

  @Test
  void shouldRunApprovalOutsideTheTransportScheduler() {
    GuardedAsyncToolCallHandler handler =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> Mono.just(okResult("approved")),
            ctx -> {
              assertTrue(Schedulers.isInNonBlockingThread());
              return new ChainVerdict(new Escalate("review"), List.of());
            },
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            (ctx, verdict) -> {
              assertFalse(Schedulers.isInNonBlockingThread());
              return new ApprovedExecution("reviewer");
            });

    var transportScheduler = Schedulers.newSingle("mcp-transport-test");
    try {
      McpSchema.CallToolResult result =
          handler
              .apply(null, new McpSchema.CallToolRequest("send", Map.of()))
              .subscribeOn(transportScheduler)
              .block(java.time.Duration.ofSeconds(5));
      assertEquals("approved", firstText(result));
    } finally {
      transportScheduler.dispose();
    }
  }

  @Test
  void shouldRejectWhenLegacyApprovalWorkersAreBusy() throws Exception {
    int workerLimit = 20;
    var entered = new CountDownLatch(workerLimit);
    var finish = new CountDownLatch(1);
    var delegateCalls = new AtomicInteger();
    var handler =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> {
              delegateCalls.incrementAndGet();
              return Mono.just(okResult("should not run"));
            },
            ctx -> new ChainVerdict(new Escalate("review"), List.of()),
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            (ctx, verdict) -> {
              entered.countDown();
              try {
                finish.await(10, TimeUnit.SECONDS);
              } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
              }
              return new RejectedExecution("test decision");
            });
    var request = new McpSchema.CallToolRequest("send", Map.of());
    var pending = new ArrayList<CompletableFuture<McpSchema.CallToolResult>>();
    try {
      for (int worker = 0; worker < workerLimit; worker++) {
        pending.add(handler.apply(null, request).toFuture());
      }
      assertTrue(entered.await(5, TimeUnit.SECONDS));
      var rejected = handler.apply(null, request).block(java.time.Duration.ofSeconds(2));
      assertTrue(rejected.isError());
      assertTrue(firstText(rejected).contains("Tool call not approved"));
      assertEquals(0, delegateCalls.get());
    } finally {
      finish.countDown();
      for (var call : pending) {
        call.get(5, TimeUnit.SECONDS);
      }
    }
    assertEquals(0, delegateCalls.get());
  }

  @Test
  void shouldAcknowledgeApprovalBeforeTheToolFinishes() throws Exception {
    var decision = new CompletableFuture<EscalationOutcome>();
    var delegateThread = new CompletableFuture<Thread>();
    var finish = new CompletableFuture<Void>();
    var acknowledged = new CountDownLatch(1);
    var handler =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> {
              delegateThread.complete(Thread.currentThread());
              finish.join();
              return Mono.just(okResult("original"));
            },
            ctx -> new ChainVerdict(new Escalate("review"), List.of()),
            ctx -> new ResultVerdict(new Redact(List.of("filtered"), "test"), List.of()),
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            asyncResolver(decision));
    var request = new McpSchema.CallToolRequest("send", Map.of());
    var result = handler.apply(null, request).toFuture();
    var approver =
        Thread.ofVirtual()
            .start(
                () -> {
                  decision.complete(new ApprovedExecution("reviewer"));
                  acknowledged.countDown();
                });
    try {
      assertTrue(acknowledged.await(5, TimeUnit.SECONDS));
      assertNotSame(approver, delegateThread.get(5, TimeUnit.SECONDS));
      assertFalse(result.isDone());
    } finally {
      finish.complete(null);
    }
    assertEquals("filtered", firstText(result.get(5, TimeUnit.SECONDS)));
  }

  @Test
  void shouldRejectWithoutInvokingToolWhenApprovalHandoffIsUnavailable() {
    var scheduler = Schedulers.newSingle("closed-approved-tool-test");
    scheduler.dispose();
    var delegateCalls = new AtomicInteger();
    var decision =
        CompletableFuture.<EscalationOutcome>completedFuture(new ApprovedExecution("reviewer"));
    var handler = approvedHandoffHandler(delegateCalls, decision, scheduler);
    var result = handler.apply(null, new McpSchema.CallToolRequest("send", Map.of())).block();
    assertTrue(result.isError());
    assertTrue(firstText(result).contains("approved tool executor is unavailable"));
    assertEquals(0, delegateCalls.get());
  }

  @Test
  void shouldCancelAnApprovalHandoffBeforeTheToolStarts() {
    var tasks = new java.util.ArrayDeque<Runnable>();
    var scheduler = Schedulers.fromExecutor(tasks::add);
    var decision = new CompletableFuture<EscalationOutcome>();
    var delegateCalls = new AtomicInteger();
    var handler = approvedHandoffHandler(delegateCalls, decision, scheduler);
    var subscription =
        handler.apply(null, new McpSchema.CallToolRequest("send", Map.of())).subscribe();
    decision.complete(new ApprovedExecution("reviewer"));
    subscription.dispose();
    tasks.removeFirst().run();
    assertEquals(0, delegateCalls.get());
  }

  private static GuardedAsyncToolCallHandler approvedHandoffHandler(
      AtomicInteger delegateCalls,
      CompletableFuture<EscalationOutcome> decision,
      reactor.core.scheduler.Scheduler scheduler) {
    return new GuardedAsyncToolCallHandler(
        (ex, req) -> {
          delegateCalls.incrementAndGet();
          return Mono.just(okResult("approved"));
        },
        ctx -> new ChainVerdict(new Escalate("review"), List.of()),
        PASS_THROUGH,
        AgentIdResolver.clientInfoName(),
        FIXED_CLOCK,
        asyncResolver(decision),
        scheduler);
  }

  private static EscalationResolver asyncResolver(CompletableFuture<EscalationOutcome> decision) {
    var resolver = mock(EscalationResolver.class);
    when(resolver.resolveAsync(any(), any()))
        .thenReturn(Optional.of(new PendingDecision<>(decision, () -> {})));
    return resolver;
  }

  @Test
  void shouldStartAsyncApprovalImmediatelyAndCancelWhenTheCallIsDisposed() {
    var admission = new AtomicBoolean();
    var cancelled = new AtomicBoolean();
    var decision = new CompletableFuture<EscalationOutcome>();
    var resolver = mock(EscalationResolver.class);
    when(resolver.resolveAsync(any(), any()))
        .thenAnswer(
            invocation -> {
              admission.set(true);
              return Optional.of(
                  new PendingDecision<>(decision, () -> cancelled.set(true))
                      .map(outcome -> outcome));
            });
    var subscription = waitingFor(resolver).subscribe();
    assertTrue(admission.get());
    assertFalse(cancelled.get());
    subscription.dispose();
    assertTrue(cancelled.get());
  }

  @Test
  void shouldRejectWhenAsyncResolverFailsOrHasNoDecision() {
    var resolver = mock(EscalationResolver.class);
    var delegateCalls = new AtomicInteger();
    when(resolver.resolveAsync(any(), any()))
        .thenReturn(
            Optional.of(
                new PendingDecision<>(
                    CompletableFuture.failedFuture(new IllegalStateException()), () -> {})));
    assertEquals(
        "Tool call not approved: approval resolver failed: IllegalStateException",
        firstText(waitingFor(resolver, delegateCalls).block()));
    assertEquals(0, delegateCalls.get());
    when(resolver.resolveAsync(any(), any()))
        .thenReturn(
            Optional.of(new PendingDecision<>(CompletableFuture.completedFuture(null), () -> {})));
    assertEquals(
        "Tool call not approved: approval resolver returned no outcome",
        firstText(waitingFor(resolver, delegateCalls).block()));
    assertEquals(0, delegateCalls.get());
  }

  @Test
  void shouldRejectWhenAsyncResolverFailsWithACheckedException() {
    var resolver = mock(EscalationResolver.class);
    var delegateCalls = new AtomicInteger();
    when(resolver.resolveAsync(any(), any()))
        .thenReturn(
            Optional.of(
                new PendingDecision<>(
                    CompletableFuture.failedFuture(new TimeoutException()), () -> {})));
    assertEquals(
        "Tool call not approved: approval resolver failed: TimeoutException",
        firstText(waitingFor(resolver, delegateCalls).block()));
    when(resolver.resolveAsync(any(), any()))
        .thenReturn(
            Optional.of(
                new PendingDecision<>(
                    CompletableFuture.failedFuture(new IOException()), () -> {})));
    assertEquals(
        "Tool call not approved: approval resolver failed: IOException",
        firstText(waitingFor(resolver, delegateCalls).block()));
    assertEquals(0, delegateCalls.get());
  }

  private static Mono<McpSchema.CallToolResult> waitingFor(EscalationResolver resolver) {
    return waitingFor(resolver, new AtomicInteger());
  }

  private static Mono<McpSchema.CallToolResult> waitingFor(
      EscalationResolver resolver, AtomicInteger delegateCalls) {
    var handler =
        new GuardedAsyncToolCallHandler(
            (exchange, request) -> {
              delegateCalls.incrementAndGet();
              return Mono.just(okResult("approved"));
            },
            context -> new ChainVerdict(new Escalate("review"), List.of()),
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            resolver);
    return handler.apply(null, new McpSchema.CallToolRequest("send", Map.of()));
  }

  @Test
  void shouldHandleMissingBlankAndThrowingSessionIdsGracefully() {
    // given
    AtomicReference<Map<String, Object>> capturedMeta = new AtomicReference<>();
    GuardedAsyncToolCallHandler handler =
        new GuardedAsyncToolCallHandler(
            (ex, req) -> Mono.just(okResult("ok")),
            ctx -> {
              capturedMeta.set(ctx.metadata());
              return new ChainVerdict(new Allow(), List.of());
            },
            PASS_THROUGH,
            AgentIdResolver.clientInfoName(),
            FIXED_CLOCK,
            null);

    McpAsyncServerExchange nullSession = mock(McpAsyncServerExchange.class);
    when(nullSession.sessionId()).thenReturn(null);
    handler.apply(nullSession, new McpSchema.CallToolRequest("t", Map.of())).block();
    assertTrue(capturedMeta.get().isEmpty());

    McpAsyncServerExchange blankSession = mock(McpAsyncServerExchange.class);
    when(blankSession.sessionId()).thenReturn("  ");
    handler.apply(blankSession, new McpSchema.CallToolRequest("t", Map.of())).block();
    assertTrue(capturedMeta.get().isEmpty());

    McpAsyncServerExchange throwingSession = mock(McpAsyncServerExchange.class);
    when(throwingSession.sessionId()).thenThrow(new IllegalStateException("no transport"));
    McpSchema.CallToolResult res =
        handler.apply(throwingSession, new McpSchema.CallToolRequest("t", Map.of())).block();
    assertFalse(res.isError());
    assertTrue(capturedMeta.get().isEmpty());
  }

  @Test
  void shouldRejectNullSpecificationWhenDecoratingAsync() {
    EvaluateToolInvocationUseCase allow = ctx -> new ChainVerdict(new Allow(), List.of());
    AgentIdResolver resolver = AgentIdResolver.clientInfoName();
    assertThrows(
        NullPointerException.class,
        () ->
            GuardrailToolDecorator.decorateAsync(
                null, allow, PASS_THROUGH, resolver, FIXED_CLOCK, null));
  }
}
