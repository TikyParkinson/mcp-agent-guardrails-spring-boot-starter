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

import io.github.tikyparkinson.mcpguardrails.approval.application.port.in.RequestApprovalUseCase;
import io.github.tikyparkinson.mcpguardrails.audit.application.port.in.RecordAuditEventUseCase;
import java.time.Clock;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Owns the approval audit queue and drains it before the Starter releases the audit sink. */
final class ApprovalAuditDispatcher implements AutoCloseable {

  private static final Logger LOG = LoggerFactory.getLogger(ApprovalAuditDispatcher.class);
  private static final int AUDIT_WORKERS = 20;
  private static final int AUDIT_QUEUE_CAPACITY = 40;

  private final RecordAuditEventUseCase auditBus;
  private final Clock clock;
  private final ExecutorService executor;

  ApprovalAuditDispatcher(RecordAuditEventUseCase auditBus, Clock clock, ExecutorService executor) {
    this.auditBus = auditBus;
    this.clock = clock;
    this.executor = executor;
  }

  RequestApprovalUseCase decorate(RequestApprovalUseCase useCase) {
    return new AuditingRequestApproval(useCase, auditBus, executor, clock);
  }

  static ExecutorService newExecutor() {
    var pool =
        new ThreadPoolExecutor(
            AUDIT_WORKERS,
            AUDIT_WORKERS,
            30,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(AUDIT_QUEUE_CAPACITY),
            Thread.ofVirtual().name("mcp-approval-audit-", 0).factory());
    pool.allowCoreThreadTimeOut(true);
    return pool;
  }

  @Override
  public void close() {
    executor.shutdown();
    try {
      if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
        cancelOutstanding();
      }
    } catch (InterruptedException _) {
      cancelOutstanding();
      Thread.currentThread().interrupt();
    }
  }

  private void cancelOutstanding() {
    int dropped = executor.shutdownNow().size();
    LOG.warn(
        "approval audit shutdown interrupted active work and discarded {} queued tasks", dropped);
  }
}
