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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.tikyparkinson.mcpguardrails.approval.adapter.in.escalation.ApprovalGate;
import io.github.tikyparkinson.mcpguardrails.approval.adapter.out.channel.InMemoryApprovalRequestAdapter;
import io.github.tikyparkinson.mcpguardrails.approval.application.port.in.RequestApprovalUseCase;
import io.github.tikyparkinson.mcpguardrails.approval.application.usecase.RequestApprovalService;
import io.github.tikyparkinson.mcpguardrails.approval.domain.ApprovalDecision;
import io.github.tikyparkinson.mcpguardrails.approval.domain.ApprovalPolicy;
import io.github.tikyparkinson.mcpguardrails.approval.domain.Approved;
import io.github.tikyparkinson.mcpguardrails.approval.domain.Rejected;
import io.github.tikyparkinson.mcpguardrails.audit.application.port.in.RecordAuditEventUseCase;
import io.github.tikyparkinson.mcpguardrails.audit.domain.AuditEvent;
import io.github.tikyparkinson.mcpguardrails.audit.domain.AuditEventType;
import io.github.tikyparkinson.mcpguardrails.audit.domain.NewAuditEvent;
import io.github.tikyparkinson.mcpguardrails.core.adapter.in.mcp.AgentIdResolver;
import io.github.tikyparkinson.mcpguardrails.core.adapter.in.mcp.GuardrailToolDecorator;
import io.github.tikyparkinson.mcpguardrails.core.domain.AgentId;
import io.github.tikyparkinson.mcpguardrails.core.domain.ApprovedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.ChainVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.Escalate;
import io.github.tikyparkinson.mcpguardrails.core.domain.PendingDecision;
import io.github.tikyparkinson.mcpguardrails.core.domain.Redact;
import io.github.tikyparkinson.mcpguardrails.core.domain.RejectedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.ResultVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/**
 * Who lifted a block and when. Until this decorator existed it was nowhere in the audit log, which
 * for a governance product is the single most audit-worthy event there is.
 */
class AuditingRequestApprovalTest {

  private static final Instant WHEN = Instant.parse("2026-07-27T10:00:00Z");
  private static final Clock RESOLUTION_CLOCK = Clock.fixed(WHEN.plusSeconds(5), ZoneOffset.UTC);
  private static final String SECRET = "AKIAIOSFODNN7EXAMPLE";

  private final RecordingBus bus = new RecordingBus();

  @Test
  void shouldNameTheApproverWhenAPersonApproves() {
    // given a person who released the invocation
    // when the decorator records the outcome
    resolveWith(new Approved("alice"));

    // then the trail says who
    assertEquals("approved by alice", bus.events.get(0).detail());
  }

  @Test
  void shouldNameTheApproverAndReasonWhenAPersonRejects() {
    // given a person who refused, with a reason
    // when the decorator records the outcome
    resolveWith(new Rejected("bob", "not on production"));

    // then both reach the trail
    assertEquals("rejected by bob: not on production", bus.events.get(0).detail());
  }

  @Test
  void shouldSayNobodyDecidedWhenTheRequestExpires() {
    // given an escalation nobody answered within the deadline
    // when the decorator records the outcome
    resolveWith(Rejected.byTimeout(Duration.ofMinutes(2)));

    // then the trail distinguishes it from a decision somebody took. An expiry is a denial nobody
    // made, and reading it as deliberate draws the wrong conclusion about whoever was on duty
    assertEquals(
        "not approved, no person involved: no approval within PT2M", bus.events.get(0).detail());
  }

  @Test
  void shouldSayNobodyDecidedWhenTheQueueIsFull() {
    // given a channel already holding as many requests as it admits
    // when the decorator records the outcome
    resolveWith(Rejected.byQuota(20));

    // then it is not labelled as an expiry: the request never reached a person at all, which is a
    // different operational problem from nobody watching. The reason tells them apart
    assertTrue(bus.events.get(0).detail().startsWith("not approved, no person involved:"));
    assertTrue(bus.events.get(0).detail().contains("too many approvals pending"));
  }

  @Test
  void shouldUseTheSameEventTypeForEveryOutcomeWhenRecording() {
    // given the four ways an escalation can end
    resolveWith(new Approved("alice"));
    resolveWith(new Rejected("bob", "no"));
    resolveWith(Rejected.byTimeout(Duration.ofMinutes(2)));
    resolveWith(Rejected.byQuota(20));

    // then all four share a type and differ in the detail: they are the same fact — the escalation
    // ended — and what changes is who decided it
    assertEquals(
        List.of(
            AuditEventType.APPROVAL_RESOLVED,
            AuditEventType.APPROVAL_RESOLVED,
            AuditEventType.APPROVAL_RESOLVED,
            AuditEventType.APPROVAL_RESOLVED),
        bus.events.stream().map(NewAuditEvent::type).toList());
  }

  @Test
  void shouldAttributeTheEventToTheApprovalGateWhenRecording() {
    // given any outcome
    resolveWith(new Approved("alice"));

    // then the event is attributed to the module that held the invocation
    assertEquals("approval-gate", bus.events.get(0).emittedBy());
  }

  @Test
  void shouldReturnTheDecisionUntouchedWhenRecording() {
    // given a decision from the underlying use case
    ApprovalDecision original = new Approved("alice");

    // when the decorator runs
    ApprovalDecision returned =
        new AuditingRequestApproval((a, t, args, r, at) -> original, bus)
            .requestApproval("agent-1", "wire_transfer", Map.of(), "needs a human", WHEN);

    // then it is the very same decision: auditing observes, it never decides
    assertSame(original, returned);
  }

  @Test
  void shouldStillReturnTheDecisionWhenTheAuditBusFails() {
    // given an audit bus that is down
    RecordAuditEventUseCase broken =
        draft -> {
          throw new IllegalStateException("audit store down");
        };
    ApprovalDecision granted = new Approved("alice");

    // when the decorator runs
    ApprovalDecision returned =
        new AuditingRequestApproval((a, t, args, r, at) -> granted, broken)
            .requestApproval("agent-1", "wire_transfer", Map.of(), "needs a human", WHEN);

    // then the person's decision is still honoured
    assertSame(granted, returned);
  }

  @Test
  void shouldNeverRecordTheArgumentsWhenRecording() {
    // given an escalated invocation carrying a secret in its arguments
    new AuditingRequestApproval((a, t, args, r, at) -> new Approved("alice"), bus)
        .requestApproval("agent-1", "store_note", Map.of("text", SECRET), "needs a human", WHEN);

    // then the secret does not reach the audit log, even though the approval channel showed it to
    // a person: the two have different retention and different readers
    assertTrue(bus.events.get(0).detail().indexOf(SECRET) < 0);
  }

  @Test
  void shouldRejectNullCollaboratorsWhenConstructed() {
    // given
    RequestApprovalUseCase delegate = (a, t, args, r, at) -> new Approved("alice");

    // when / then
    assertThrows(NullPointerException.class, () -> new AuditingRequestApproval(null, bus));
    assertThrows(NullPointerException.class, () -> new AuditingRequestApproval(delegate, null));
  }

  @Test
  void shouldAdmitImmediatelyAndKeepAuditingWhenApprovalUsesTheAsyncChannel() throws Exception {
    var channel = new InMemoryApprovalRequestAdapter(2, 1);
    var service =
        new RequestApprovalService(channel, new ApprovalPolicy(Duration.ofSeconds(5), 2, 1, false));
    var auditTasks = new ArrayDeque<Runnable>();
    var gate =
        new ApprovalGate(
            new AuditingRequestApproval(
                service, bus, auditTasks::add, auditTasks::add, RESOLUTION_CLOCK));
    var invocation =
        new ToolInvocationContext(
            new AgentId("reviewer"), new ToolName("publish"), WHEN, Map.of(), Map.of());
    var verdict = new ChainVerdict(new Escalate("review"), List.of());

    var pending = gate.resolveAsync(invocation, verdict).orElseThrow();
    var request = service.pendingApprovals().getFirst();
    var saturated = gate.resolveAsync(invocation, verdict).orElseThrow();
    assertTrue(
        assertInstanceOf(
                RejectedExecution.class,
                saturated.result().toCompletableFuture().get(5, TimeUnit.SECONDS))
            .reason()
            .contains("pending"));
    saturated.onCancel().run();

    var approved = new Approved("approver");
    assertTrue(service.resolve(request.id(), approved));
    assertEquals(
        new ApprovedExecution("approver"),
        pending.result().toCompletableFuture().get(5, TimeUnit.SECONDS));
    assertTrue(bus.events.isEmpty());
    while (!auditTasks.isEmpty()) {
      auditTasks.removeFirst().run();
    }
    assertTrue(
        bus.events.stream().anyMatch(event -> event.detail().equals("approved by approver")));

    var cancelled = gate.resolveAsync(invocation, verdict).orElseThrow();
    cancelled.onCancel().run();
    var outcome = cancelled.result().toCompletableFuture();
    var failure = assertThrows(CompletionException.class, outcome::join);
    assertInstanceOf(CancellationException.class, failure.getCause());
    assertTrue(service.pendingApprovals().isEmpty());
    assertTrue(auditTasks.isEmpty());
  }

  @Test
  void shouldPublishBeforeReturningTheDecisionWhenTheDecoratorIsConstructedDirectly() {
    var service =
        new RequestApprovalService(
            new InMemoryApprovalRequestAdapter(1, 1),
            new ApprovalPolicy(Duration.ofSeconds(5), 1, 1, false));
    var decorator = new AuditingRequestApproval(service, bus);
    var pending =
        decorator.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();

    var decision = new Approved("approver");
    assertTrue(service.resolve(service.pendingApprovals().getFirst().id(), decision));
    assertSame(decision, pending.result().toCompletableFuture().getNow(null));
    assertEquals("approved by approver", bus.events.getFirst().detail());
  }

  @Test
  void shouldHonorTheDecisionWhenTheAuditExecutorRejectsTheEvent() {
    var service =
        new RequestApprovalService(
            new InMemoryApprovalRequestAdapter(1, 1),
            new ApprovalPolicy(Duration.ofSeconds(5), 1, 1, false));
    var decorator =
        new AuditingRequestApproval(
            service,
            bus,
            task -> {
              throw new RejectedExecutionException("test executor closed");
            },
            Runnable::run,
            RESOLUTION_CLOCK);
    var pending =
        decorator.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
    var decision = new Approved("approver");
    assertTrue(service.resolve(service.pendingApprovals().getFirst().id(), decision));
    assertSame(decision, pending.result().toCompletableFuture().join());
    assertTrue(bus.events.isEmpty());
  }

  @Test
  void shouldHonorTheDecisionWhenTheAsyncAuditSinkFails() {
    var service =
        new RequestApprovalService(
            new InMemoryApprovalRequestAdapter(1, 1),
            new ApprovalPolicy(Duration.ofSeconds(5), 1, 1, false));
    RecordAuditEventUseCase broken =
        event -> {
          throw new IllegalStateException("test sink unavailable");
        };
    var decorator =
        new AuditingRequestApproval(
            service, broken, Runnable::run, Runnable::run, RESOLUTION_CLOCK);
    var pending =
        decorator.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
    var decision = new Approved("approver");
    assertTrue(service.resolve(service.pendingApprovals().getFirst().id(), decision));
    assertSame(decision, pending.result().toCompletableFuture().join());
  }

  @Test
  void shouldLeaveApprovalAdmissionToTheDelegateWhileAuditWorkIsQueued() {
    int maxPending = 64;
    var service =
        new RequestApprovalService(
            new InMemoryApprovalRequestAdapter(maxPending, maxPending),
            new ApprovalPolicy(Duration.ofMinutes(1), maxPending, maxPending, false));
    var auditTasks = new ArrayDeque<Runnable>();
    var auditor =
        new AuditingRequestApproval(
            service, bus, auditTasks::add, auditTasks::add, RESOLUTION_CLOCK);

    var first =
        auditor.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
    var decision = new Approved("reviewer");
    assertTrue(service.resolve(service.pendingApprovals().getFirst().id(), decision));
    assertSame(decision, first.result().toCompletableFuture().join());
    assertEquals(1, auditTasks.size());

    var unresolved = new ArrayList<PendingDecision<ApprovalDecision>>();
    try {
      for (int index = 0; index < maxPending; index++) {
        unresolved.add(
            auditor.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow());
      }
      assertEquals(maxPending, service.pendingApprovals().size());
      assertEquals(1, auditTasks.size());
      assertTrue(bus.events.isEmpty());
    } finally {
      unresolved.forEach(pending -> pending.onCancel().run());
    }
    assertEquals(1, auditTasks.size());
    auditTasks.removeFirst().run();
    assertEquals(1, bus.events.size());
    assertEquals("approved by reviewer", bus.events.getFirst().detail());
    assertEquals(List.of(RESOLUTION_CLOCK.instant()), bus.resolvedTimes);
  }

  @Test
  void shouldQueueHumanDecisionsWhenTheAutomaticAuditQueueIsFull() {
    var service =
        new RequestApprovalService(
            new InMemoryApprovalRequestAdapter(1, 1),
            new ApprovalPolicy(Duration.ofSeconds(5), 1, 1, false));
    var humanEvents = new ArrayDeque<Runnable>();
    var automaticEvents = new ArrayBlockingQueue<Runnable>(1);
    var auditor =
        new AuditingRequestApproval(
            service, bus, humanEvents::add, automaticEvents::add, RESOLUTION_CLOCK);

    var pending =
        auditor.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
    for (int attempt = 0; attempt < 2; attempt++) {
      var limited =
          auditor.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
      assertEquals(Rejected.byQuota(1), limited.result().toCompletableFuture().join());
    }
    assertEquals(1, automaticEvents.size());
    assertTrue(humanEvents.isEmpty());

    var decision = new Approved("reviewer");
    assertTrue(service.resolve(service.pendingApprovals().getFirst().id(), decision));
    assertSame(decision, pending.result().toCompletableFuture().join());
    humanEvents.removeFirst().run();
    assertEquals("approved by reviewer", bus.events.getFirst().detail());

    automaticEvents.remove().run();
    assertTrue(bus.events.getLast().detail().contains("too many approvals pending"));
    assertEquals(2, bus.events.size());
  }

  @Test
  void shouldReturnApprovalWhileToolAndAuditAreStillPending() throws Exception {
    var service =
        new RequestApprovalService(
            new InMemoryApprovalRequestAdapter(1, 1),
            new ApprovalPolicy(Duration.ofSeconds(5), 1, 1, false));
    var auditTasks = new LinkedBlockingQueue<Runnable>();
    var gate =
        new ApprovalGate(
            new AuditingRequestApproval(
                service, bus, auditTasks::add, auditTasks::add, RESOLUTION_CLOCK));
    var toolThread = new CompletableFuture<Thread>();
    var allowToolToReturn = new CompletableFuture<Void>();
    var tool =
        McpServerFeatures.AsyncToolSpecification.builder()
            .tool(McpSchema.Tool.builder("publish").build())
            .callHandler(
                (exchange, request) -> {
                  toolThread.complete(Thread.currentThread());
                  allowToolToReturn.orTimeout(10, TimeUnit.SECONDS).join();
                  return Mono.just(
                      McpSchema.CallToolResult.builder().addTextContent(SECRET).build());
                })
            .build();
    var decorated =
        GuardrailToolDecorator.decorateAsync(
            tool,
            context -> new ChainVerdict(new Escalate("review"), List.of()),
            context -> new ResultVerdict(new Redact(List.of("filtered"), "test"), List.of()),
            AgentIdResolver.clientInfoName(),
            Clock.fixed(WHEN, ZoneOffset.UTC),
            gate);

    var result =
        decorated
            .callHandler()
            .apply(null, new McpSchema.CallToolRequest("publish", Map.of("text", SECRET)))
            .toFuture();
    var request = service.pendingApprovals().getFirst();
    var resolution =
        new FutureTask<>(() -> service.resolve(request.id(), new Approved("approver")));
    var approverThread = Thread.startVirtualThread(resolution);
    try {
      assertTrue(resolution.get(5, TimeUnit.SECONDS));
      assertNotSame(approverThread, toolThread.get(5, TimeUnit.SECONDS));
      assertEquals(1, auditTasks.size());
      assertTrue(bus.events.isEmpty());
    } finally {
      allowToolToReturn.complete(null);
    }

    var response = result.get(5, TimeUnit.SECONDS);
    assertEquals(
        "filtered",
        assertInstanceOf(McpSchema.TextContent.class, response.content().getFirst()).text());
    auditTasks.remove().run();
    var event = bus.events.getFirst();
    assertEquals(1, bus.events.size());
    assertEquals(AuditEventType.APPROVAL_RESOLVED, event.type());
    assertEquals("approved by approver", event.detail());
  }

  @Test
  void shouldForwardCancellationWhenTheDelegateLeavesTheDecisionIncomplete() {
    var delegate = mock(RequestApprovalUseCase.class);
    var unresolvedDecision = new CompletableFuture<ApprovalDecision>();
    var lateDecision = new CompletableFuture<ApprovalDecision>();
    var cancellations = new AtomicInteger();
    when(delegate.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN))
        .thenReturn(
            Optional.of(new PendingDecision<>(unresolvedDecision, cancellations::incrementAndGet)))
        .thenReturn(
            Optional.of(new PendingDecision<>(lateDecision, cancellations::incrementAndGet)));
    var tasks = new ArrayDeque<Runnable>();
    var auditor =
        new AuditingRequestApproval(delegate, bus, tasks::add, tasks::add, RESOLUTION_CLOCK);

    var first =
        auditor.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
    var second =
        auditor.requestApprovalAsync("agent", "tool", Map.of(), "review", WHEN).orElseThrow();
    first.onCancel().run();
    second.onCancel().run();
    assertTrue(second.result().toCompletableFuture().cancel(false));
    assertEquals(2, cancellations.get());
    assertTrue(tasks.isEmpty());

    var decision = new Approved("reviewer");
    lateDecision.complete(decision);
    assertEquals(1, tasks.size());
    tasks.removeFirst().run();
    assertEquals(1, bus.events.size());
  }

  @Test
  void shouldLeaveTheLegacyApprovalFallbackAvailableWhenTheDelegateLacksAsyncSupport() {
    RequestApprovalUseCase delegate = (agent, tool, args, reason, date) -> new Approved("reviewer");
    var auditor =
        new AuditingRequestApproval(delegate, bus, Runnable::run, Runnable::run, RESOLUTION_CLOCK);
    assertTrue(auditor.requestApprovalAsync("one", "tool", Map.of(), "review", WHEN).isEmpty());
  }

  private void resolveWith(ApprovalDecision decision) {
    new AuditingRequestApproval((a, t, args, r, at) -> decision, bus)
        .requestApproval("agent-1", "wire_transfer", Map.of(), "needs a human", WHEN);
  }

  /** Captures drafts so a test can assert on what would have been persisted. */
  private static final class RecordingBus implements RecordAuditEventUseCase {
    private final List<NewAuditEvent> events = new ArrayList<>();
    private final List<Instant> resolvedTimes = new ArrayList<>();

    @Override
    public AuditEvent publishAt(NewAuditEvent draft, Instant resolvedAt) {
      resolvedTimes.add(resolvedAt);
      return publish(draft);
    }

    @Override
    public AuditEvent publish(NewAuditEvent draft) {
      events.add(draft);
      return new AuditEvent(
          UUID.randomUUID(),
          draft.agentId(),
          draft.toolName(),
          WHEN,
          draft.emittedBy(),
          draft.type(),
          draft.detail());
    }
  }
}
