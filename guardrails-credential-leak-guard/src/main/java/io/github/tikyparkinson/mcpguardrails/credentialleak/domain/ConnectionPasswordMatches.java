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
import java.util.regex.Pattern;

/** Matches the built-in connection credential without revisiting overlapping password suffixes. */
final class ConnectionPasswordMatches implements SecretMatches {

  private static final Pattern PASSWORD_DELIMITER = Pattern.compile("[@\\s]");

  private final String text;
  private final Matcher prefix;
  private final Matcher delimiter;
  private int delimiterIndex = -1;
  private int matchedThrough;

  ConnectionPasswordMatches(Matcher prefix, String text) {
    this.prefix = prefix;
    this.text = text;
    delimiter = PASSWORD_DELIMITER.matcher(text);
  }

  @Override
  public Optional<Span> next() {
    // Each scheme contains a colon, so username probes cannot scan past the next scheme's colon.
    prefix.region(matchedThrough, text.length());
    while (prefix.find()) {
      int start = prefix.end(1);
      int end = delimiterFrom(start);
      if (end > start && end < text.length() && text.charAt(end) == '@') {
        matchedThrough = end;
        return Optional.of(new Span(start, end));
      }
    }
    matchedThrough = text.length();
    return Optional.empty();
  }

  private int delimiterFrom(int start) {
    // Password starts advance with the prefixes. Scan each character at most once here.
    if (delimiterIndex < start) {
      delimiterIndex = delimiter.find(start) ? delimiter.start() : text.length();
    }
    return delimiterIndex;
  }
}
