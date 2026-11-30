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
package io.github.tikyparkinson.mcpguardrails.ratelimit.adapter.out.persistence;

import io.github.tikyparkinson.mcpguardrails.ratelimit.application.port.out.RateLimitStorePort;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Default in-memory counter store. Each {@code (agentId, toolName)} pair keeps only its active
 * window and resets in O(1) when a newer window arrives (no cleanup threads — the library must not
 * manage its own lifecycle).
 *
 * <p>Bounded by {@code maxEntries} so an attacker rotating agent identifiers cannot exhaust heap
 * memory. When the cap is reached, entries from earlier windows are purged first; if all slots are
 * still active, the store fails closed rather than evicting live rate-limit counters. Intended for
 * single-instance deployments; use the JDBC adapter (or your own) for shared state.
 */
public final class InMemoryRateLimitStoreAdapter implements RateLimitStorePort {

  /** Default cap on distinct {@code (agentId, toolName)} counters held in memory. */
  public static final int DEFAULT_MAX_ENTRIES = 10_000;

  private record CounterKey(String agentId, String toolName) {}

  private record WindowCount(Instant windowStart, long count) {}

  private final int maxEntries;
  private final ConcurrentHashMap<CounterKey, WindowCount> counters = new ConcurrentHashMap<>();

  public InMemoryRateLimitStoreAdapter() {
    this(DEFAULT_MAX_ENTRIES);
  }

  /**
   * @param maxEntries maximum number of active {@code (agentId, toolName)} counters kept at once;
   *     must be at least 1
   */
  public InMemoryRateLimitStoreAdapter(int maxEntries) {
    if (maxEntries < 1) {
      throw new IllegalArgumentException("maxEntries must be at least 1, was " + maxEntries);
    }
    this.maxEntries = maxEntries;
  }

  @Override
  public long incrementAndCount(String agentId, String toolName, Instant windowStart) {
    Objects.requireNonNull(agentId, "agentId");
    Objects.requireNonNull(toolName, "toolName");
    Objects.requireNonNull(windowStart, "windowStart");
    CounterKey key = new CounterKey(agentId, toolName);
    ensureCapacity(key, windowStart);
    WindowCount updated =
        counters.compute(
            key,
            (unused, existing) -> {
              if (existing == null || existing.windowStart().isBefore(windowStart)) {
                return new WindowCount(windowStart, 1L);
              }
              return new WindowCount(existing.windowStart(), existing.count() + 1L);
            });
    return updated.count();
  }

  /** Number of {@code (agentId, toolName)} entries currently tracked. */
  public int trackedEntries() {
    return counters.size();
  }

  private void ensureCapacity(CounterKey key, Instant windowStart) {
    if (counters.containsKey(key) || counters.size() < maxEntries) {
      return;
    }
    counters.entrySet().removeIf(entry -> entry.getValue().windowStart().isBefore(windowStart));
    if (counters.size() >= maxEntries) {
      throw new IllegalStateException(
          "in-memory rate limit store capacity reached (" + maxEntries + ")");
    }
  }
}
