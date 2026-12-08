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

import java.util.Optional;
import java.util.regex.Matcher;

/** A cursor over the sensitive span of each nonoverlapping match. */
interface SecretMatches {

  record Span(int start, int end) {}

  Optional<Span> next();

  static SecretMatches forPattern(SecretPattern pattern, String text) {
    return BuiltInSecretPatterns.connectionMatches(pattern, text)
        .orElseGet(() -> regexMatches(pattern, text));
  }

  private static SecretMatches regexMatches(SecretPattern pattern, String text) {
    Matcher matcher = pattern.pattern().matcher(text);
    return () -> {
      if (!matcher.find()) {
        return Optional.empty();
      }
      int group = pattern.secretGroup();
      if (matcher.start(group) < 0) {
        // An optional group that did not participate must not leave the match in place.
        group = 0;
      }
      return Optional.of(new Span(matcher.start(group), matcher.end(group)));
    };
  }
}
