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
package io.github.tikyparkinson.mcpguardrails.credentialleak.domain;

import java.util.List;
import java.util.Objects;

/**
 * Sanitized text and its findings. If inspection could not finish or a credential could not be
 * bounded, the input text is discarded and {@code complete} is false: the result must be blocked.
 */
public record RedactedText(String sanitizedText, List<SecretFinding> findings, boolean complete) {

  public RedactedText {
    Objects.requireNonNull(sanitizedText, "sanitizedText");
    findings = List.copyOf(Objects.requireNonNull(findings, "findings"));
  }

  public RedactedText(String sanitizedText, List<SecretFinding> findings) {
    this(sanitizedText, findings, true);
  }
}
