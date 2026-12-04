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
package io.github.tikyparkinson.mcpguardrails.audit.application.port.in;

import io.github.tikyparkinson.mcpguardrails.audit.domain.AuditEvent;
import io.github.tikyparkinson.mcpguardrails.audit.domain.NewAuditEvent;
import java.time.Instant;

/**
 * Inbound port — the audit bus. Guardrail modules call this to record their events and decisions.
 */
public interface RecordAuditEventUseCase {

  /** Completes the draft (eventId, occurredAt) and persists it. Returns the final event. */
  AuditEvent publish(NewAuditEvent draft);

  /**
   * Persists an event whose occurrence time was captured before deferred publication. Custom
   * publishers can override this method to preserve that instant. The default uses their existing
   * publication behavior.
   */
  default AuditEvent publishAt(NewAuditEvent draft, Instant occurredAt) {
    return publish(draft);
  }
}
