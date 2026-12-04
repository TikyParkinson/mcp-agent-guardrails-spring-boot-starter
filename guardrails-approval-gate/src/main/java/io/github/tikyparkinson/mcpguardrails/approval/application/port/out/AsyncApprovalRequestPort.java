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
package io.github.tikyparkinson.mcpguardrails.approval.application.port.out;

import io.github.tikyparkinson.mcpguardrails.approval.domain.ApprovalDecision;
import io.github.tikyparkinson.mcpguardrails.approval.domain.ApprovalId;
import io.github.tikyparkinson.mcpguardrails.core.domain.PendingDecision;
import java.time.Duration;
import java.util.Optional;

/** Approval channel that can await an already submitted request without occupying a thread. */
public interface AsyncApprovalRequestPort extends ApprovalRequestPort {
  /**
   * Starts the deadline immediately and releases the admission when the wait ends. A cancelled wait
   * completes with a {@link java.util.concurrent.CancellationException}. An empty result represents
   * a wait that ended without a decision.
   */
  PendingDecision<Optional<ApprovalDecision>> awaitDecisionAsync(ApprovalId id, Duration timeout);
}
