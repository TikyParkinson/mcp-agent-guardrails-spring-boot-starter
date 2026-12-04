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
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.tikyparkinson.mcpguardrails.approval.application.port.in.ResolveApprovalUseCase;
import io.github.tikyparkinson.mcpguardrails.approval.domain.Approved;
import io.github.tikyparkinson.mcpguardrails.audit.application.port.in.RecordAuditEventUseCase;
import io.github.tikyparkinson.mcpguardrails.audit.application.port.out.AuditLogStorePort;
import io.github.tikyparkinson.mcpguardrails.audit.domain.AuditEvent;
import io.github.tikyparkinson.mcpguardrails.audit.domain.AuditEventType;
import io.github.tikyparkinson.mcpguardrails.core.application.port.out.EscalationResolver;
import io.github.tikyparkinson.mcpguardrails.core.domain.AgentId;
import io.github.tikyparkinson.mcpguardrails.core.domain.ChainVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.Escalate;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class ApprovalAuditDispatcherTest {

  private static final Instant RESOLVED_AT = Instant.parse("2026-07-27T10:00:00Z");
  private static final Clock CLOCK = Clock.fixed(RESOLVED_AT, ZoneOffset.UTC);

  @Test
  void shouldCloseTheAuditStoreAfterTheApprovalDispatcherDrains() {
    var store = new CloseableTestStore();
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                GuardrailsCoreAutoConfiguration.class,
                GuardrailsAuditAutoConfiguration.class,
                GuardrailsApprovalAutoConfiguration.class))
        .withBean(CloseableTestStore.class, () -> store)
        .withBean(Clock.class, () -> CLOCK)
        .run(
            context -> {
              var invocation =
                  new ToolInvocationContext(
                      new AgentId("agent"),
                      new ToolName("publish"),
                      RESOLVED_AT.minusSeconds(1),
                      Map.of(),
                      Map.of());
              var verdict = new ChainVerdict(new Escalate("review"), List.of());
              context
                  .getBean(EscalationResolver.class)
                  .resolveAsync(invocation, verdict)
                  .orElseThrow();
              var approvals = context.getBean(ResolveApprovalUseCase.class);
              assertTrue(
                  approvals.resolve(
                      approvals.pendingApprovals().getFirst().id(), new Approved("reviewer")));
            });
    assertTrue(store.closed);
    assertEquals(1, store.events.size());
    assertEquals(AuditEventType.APPROVAL_RESOLVED, store.events.getFirst().type());
    assertEquals(RESOLVED_AT, store.events.getFirst().occurredAt());
  }

  @Test
  void shouldSkipTheAuditDispatcherWhenAnApplicationSuppliesItsOwnResolver() {
    EscalationResolver customResolver = mock(EscalationResolver.class);
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                GuardrailsCoreAutoConfiguration.class,
                GuardrailsAuditAutoConfiguration.class,
                GuardrailsApprovalAutoConfiguration.class))
        .withBean(EscalationResolver.class, () -> customResolver)
        .run(
            context -> {
              assertSame(customResolver, context.getBean(EscalationResolver.class));
              assertTrue(context.getBeansOfType(ApprovalAuditDispatcher.class).isEmpty());
            });
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void shouldInterruptRemainingAuditWorkWhenEitherQueueMissesTheDeadline(boolean humanDrained)
      throws Exception {
    var human = mock(ExecutorService.class);
    var automatic = mock(ExecutorService.class);
    when(human.awaitTermination(5, TimeUnit.SECONDS)).thenReturn(humanDrained);
    when(automatic.awaitTermination(anyLong(), eq(TimeUnit.NANOSECONDS))).thenReturn(!humanDrained);
    var dispatcher =
        new ApprovalAuditDispatcher(mock(RecordAuditEventUseCase.class), CLOCK, human, automatic);

    dispatcher.close();

    var calls = inOrder(human, automatic);
    calls.verify(human).shutdown();
    calls.verify(automatic).shutdown();
    calls.verify(human).awaitTermination(5, TimeUnit.SECONDS);
    calls.verify(automatic).awaitTermination(anyLong(), eq(TimeUnit.NANOSECONDS));
    calls.verify(human).shutdownNow();
    calls.verify(automatic).shutdownNow();
  }

  @Test
  void shouldRestoreTheShutdownThreadInterruptWhenTheDrainIsInterrupted() throws Exception {
    var human = mock(ExecutorService.class);
    var automatic = mock(ExecutorService.class);
    when(human.awaitTermination(5, TimeUnit.SECONDS)).thenThrow(new InterruptedException());
    var dispatcher =
        new ApprovalAuditDispatcher(mock(RecordAuditEventUseCase.class), CLOCK, human, automatic);
    var interrupted = new AtomicBoolean();

    var shutdown =
        Thread.startVirtualThread(
            () -> {
              dispatcher.close();
              interrupted.set(Thread.currentThread().isInterrupted());
            });
    assertTrue(shutdown.join(Duration.ofSeconds(5)));

    var calls = inOrder(human, automatic);
    calls.verify(human).shutdown();
    calls.verify(automatic).shutdown();
    calls.verify(human).awaitTermination(5, TimeUnit.SECONDS);
    calls.verify(human).shutdownNow();
    calls.verify(automatic).shutdownNow();
    assertTrue(interrupted.get());
  }

  private static final class CloseableTestStore implements AuditLogStorePort, AutoCloseable {

    private final List<AuditEvent> events = new ArrayList<>();
    private boolean closed;

    @Override
    public void append(AuditEvent event) {
      if (closed) {
        throw new IllegalStateException("test store already closed");
      }
      events.add(event);
    }

    @Override
    public List<AuditEvent> findRecent(int limit) {
      return events.stream().limit(limit).toList();
    }

    @Override
    public void close() {
      closed = true;
    }
  }
}
