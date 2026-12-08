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

import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;

/** Iterates over matches while bounding the work of the built-in JWT search. */
final class SecretMatcher {

  private final Matcher matcher;
  private final BooleanSupplier next;

  SecretMatcher(SecretPattern pattern, String text) {
    matcher = pattern.pattern().matcher(text);
    if (pattern.pattern() == BuiltInSecretPatterns.JWT.pattern()) {
      Matcher candidates = BuiltInSecretPatterns.JWT_CANDIDATE.matcher(text);
      next = () -> findJwt(candidates, text.length());
    } else {
      next = matcher::find;
    }
  }

  boolean find() {
    return next.getAsBoolean();
  }

  int start(int group) {
    return matcher.start(group);
  }

  int end(int group) {
    return matcher.end(group);
  }

  private boolean findJwt(Matcher candidates, int length) {
    // A later prefix in the same run only shortens the first segment; it cannot make
    // a failed match valid. Each attempt checks at most three neighboring runs.
    while (candidates.find()) {
      if (matcher.region(candidates.start(), length).lookingAt()) {
        candidates.region(matcher.end(), length);
        return true;
      }
    }
    return false;
  }
}
