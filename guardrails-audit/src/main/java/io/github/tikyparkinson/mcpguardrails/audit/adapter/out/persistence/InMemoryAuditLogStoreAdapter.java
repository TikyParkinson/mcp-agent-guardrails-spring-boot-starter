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
package io.github.tikyparkinson.mcpguardrails.audit.adapter.out.persistence;

import io.github.tikyparkinson.mcpguardrails.audit.application.port.out.AuditLogStorePort;
import io.github.tikyparkinson.mcpguardrails.audit.domain.AuditEvent;
import java.util.Comparator;
import java.util.List;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Default in-memory audit log store: a bounded, thread-safe buffer that evicts the oldest event by
 * occurrence time once {@code maxEvents} is exceeded. Intended for development and as the
 * zero-configuration default; replace it by exposing your own {@link AuditLogStorePort} bean.
 */
public final class InMemoryAuditLogStoreAdapter implements AuditLogStorePort {

  private final NavigableSet<StoredEvent> events =
      new TreeSet<>(
          Comparator.comparing((StoredEvent entry) -> entry.event().occurredAt())
              .thenComparingLong(StoredEvent::sequence));
  private final int maxEvents;
  private long nextSequence;

  public InMemoryAuditLogStoreAdapter(int maxEvents) {
    if (maxEvents < 1) {
      throw new IllegalArgumentException("maxEvents must be >= 1, got " + maxEvents);
    }
    this.maxEvents = maxEvents;
  }

  @Override
  public synchronized void append(AuditEvent event) {
    events.add(new StoredEvent(Objects.requireNonNull(event, "event"), nextSequence++));
    if (events.size() > maxEvents) {
      events.pollFirst();
    }
  }

  @Override
  public synchronized List<AuditEvent> findRecent(int limit) {
    requirePositive(limit);
    return events.descendingSet().stream().limit(limit).map(StoredEvent::event).toList();
  }

  private record StoredEvent(AuditEvent event, long sequence) {}

  private static void requirePositive(int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be >= 1, got " + limit);
    }
  }
}
