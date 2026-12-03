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
package io.github.tikyparkinson.mcpguardrails.core.domain;

import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** An asynchronous decision and the operation that releases its admission on cancellation. */
public record PendingDecision<T>(CompletionStage<T> result, Runnable onCancel) {
  public PendingDecision {
    Objects.requireNonNull(result, "result");
    Objects.requireNonNull(onCancel, "onCancel");
  }

  /** Carries cancellation through a domain or SPI conversion. */
  public <R> PendingDecision<R> map(Function<? super T, ? extends R> conversion) {
    return new PendingDecision<>(result.thenApply(conversion), onCancel);
  }
}
