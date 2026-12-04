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

import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolInvocationUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.out.EscalationResolver;
import io.github.tikyparkinson.mcpguardrails.core.domain.Allow;
import io.github.tikyparkinson.mcpguardrails.core.domain.ApprovedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.ChainVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.Deny;
import io.github.tikyparkinson.mcpguardrails.core.domain.Escalate;
import io.github.tikyparkinson.mcpguardrails.core.domain.EscalationOutcome;
import io.github.tikyparkinson.mcpguardrails.core.domain.RejectedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.modelcontextprotocol.server.McpAsyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

/**
 * Inbound MCP adapter for asynchronous tool specifications: evaluates the inbound guardrail chain
 * before subscribing to the real tool handler, resolves escalations fail-closed, and applies the
 * outbound result chain to every emitted {@link McpSchema.CallToolResult}.
 */
public final class GuardedAsyncToolCallHandler
    implements BiFunction<
        McpAsyncServerExchange, McpSchema.CallToolRequest, Mono<McpSchema.CallToolResult>> {

  private static final int MAX_WORKERS_PER_TOOL = 20;
  private final Scheduler legacyApprovalScheduler = directHandoff("mcp-legacy-approval-");
  private final Scheduler approvedToolScheduler;

  private static Scheduler directHandoff(String threadPrefix) {
    return Schedulers.fromExecutorService(
        new ThreadPoolExecutor(
            0,
            MAX_WORKERS_PER_TOOL,
            30,
            TimeUnit.SECONDS,
            new SynchronousQueue<>(),
            Thread.ofVirtual().name(threadPrefix, 0).factory()));
  }

  private final BiFunction<
          McpAsyncServerExchange, McpSchema.CallToolRequest, Mono<McpSchema.CallToolResult>>
      delegate;
  private final EvaluateToolInvocationUseCase useCase;
  private final EvaluateToolResultUseCase resultUseCase;
  private final AgentIdResolver agentIdResolver;
  private final Clock clock;
  private final EscalationResolver escalationResolver;

  public GuardedAsyncToolCallHandler(
      BiFunction<McpAsyncServerExchange, McpSchema.CallToolRequest, Mono<McpSchema.CallToolResult>>
          delegate,
      EvaluateToolInvocationUseCase useCase,
      EvaluateToolResultUseCase resultUseCase,
      AgentIdResolver agentIdResolver,
      Clock clock,
      EscalationResolver escalationResolver) {
    this(
        delegate,
        useCase,
        resultUseCase,
        agentIdResolver,
        clock,
        escalationResolver,
        directHandoff("mcp-approved-tool-"));
  }

  GuardedAsyncToolCallHandler(
      BiFunction<McpAsyncServerExchange, McpSchema.CallToolRequest, Mono<McpSchema.CallToolResult>>
          delegate,
      EvaluateToolInvocationUseCase useCase,
      EvaluateToolResultUseCase resultUseCase,
      AgentIdResolver agentIdResolver,
      Clock clock,
      EscalationResolver escalationResolver,
      Scheduler approvedToolScheduler) {
    this.approvedToolScheduler =
        Objects.requireNonNull(approvedToolScheduler, "approvedToolScheduler");
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.useCase = Objects.requireNonNull(useCase, "useCase");
    this.resultUseCase = Objects.requireNonNull(resultUseCase, "resultUseCase");
    this.agentIdResolver = Objects.requireNonNull(agentIdResolver, "agentIdResolver");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.escalationResolver = escalationResolver;
  }

  @Override
  public Mono<McpSchema.CallToolResult> apply(
      McpAsyncServerExchange exchange, McpSchema.CallToolRequest request) {
    return Mono.defer(
        () -> {
          ToolInvocationContext context = toContext(exchange, request);
          ChainVerdict verdict = useCase.evaluate(context);
          return switch (verdict.finalDecision()) {
            case Allow _ -> guardedDelegate(exchange, request, context);
            case Deny(String reason) ->
                Mono.just(
                    GuardedToolCallHandler.errorResult(
                        "Tool call denied by guardrails: " + reason));
            case Escalate(String reason) ->
                resolveEscalation(exchange, request, context, verdict, reason);
          };
        });
  }

  private Mono<McpSchema.CallToolResult> resolveEscalation(
      McpAsyncServerExchange exchange,
      McpSchema.CallToolRequest request,
      ToolInvocationContext context,
      ChainVerdict verdict,
      String reason) {
    if (escalationResolver == null) {
      return Mono.just(
          GuardedToolCallHandler.errorResult(
              "Tool call requires approval (escalated by guardrails): " + reason));
    }
    return Mono.defer(() -> approvalOutcome(context, verdict))
        .switchIfEmpty(Mono.just(new RejectedExecution("approval resolver returned no outcome")))
        .onErrorResume(
            Exception.class,
            failure ->
                Mono.just(
                    new RejectedExecution(
                        "approval resolver failed: " + failure.getClass().getSimpleName())))
        .flatMap(this::handoffApprovedOutcome)
        .flatMap(
            outcome ->
                switch (outcome) {
                  case ApprovedExecution _ -> guardedDelegate(exchange, request, context);
                  case RejectedExecution(String why) ->
                      Mono.just(
                          GuardedToolCallHandler.errorResult("Tool call not approved: " + why));
                });
  }

  private Mono<EscalationOutcome> handoffApprovedOutcome(EscalationOutcome outcome) {
    Mono<EscalationOutcome> signal = Mono.just(outcome);
    if (outcome instanceof ApprovedExecution) {
      // The completion stage may signal inline on the approver's thread.
      return signal
          .subscribeOn(approvedToolScheduler)
          .onErrorReturn(
              RejectedExecutionException.class,
              new RejectedExecution("approved tool executor is unavailable"));
    }
    return signal;
  }

  private Mono<EscalationOutcome> approvalOutcome(
      ToolInvocationContext context, ChainVerdict verdict) {
    return escalationResolver
        .resolveAsync(context, verdict)
        .map(pending -> Mono.fromCompletionStage(pending.result()).doOnCancel(pending.onCancel()))
        .orElseGet(
            () ->
                Mono.fromCallable(
                        () ->
                            GuardedToolCallHandler.safeResolve(
                                escalationResolver, context, verdict))
                    .subscribeOn(legacyApprovalScheduler));
  }

  private Mono<McpSchema.CallToolResult> guardedDelegate(
      McpAsyncServerExchange exchange,
      McpSchema.CallToolRequest request,
      ToolInvocationContext invocation) {
    return delegate
        .apply(exchange, request)
        .map(result -> GuardedToolCallHandler.applyOutbound(result, invocation, resultUseCase));
  }

  private ToolInvocationContext toContext(
      McpAsyncServerExchange exchange, McpSchema.CallToolRequest request) {
    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
    return new ToolInvocationContext(
        agentIdResolver.resolveAsync(exchange),
        new ToolName(request.name()),
        clock.instant(),
        arguments,
        metadataOf(exchange));
  }

  private static Map<String, Object> metadataOf(McpAsyncServerExchange exchange) {
    if (exchange == null) {
      return Map.of();
    }
    try {
      String sessionId = exchange.sessionId();
      return sessionId == null || sessionId.isBlank()
          ? Map.of()
          : Map.of(GuardedToolCallHandler.SESSION_ID, sessionId);
    } catch (RuntimeException _) {
      return Map.of();
    }
  }
}
