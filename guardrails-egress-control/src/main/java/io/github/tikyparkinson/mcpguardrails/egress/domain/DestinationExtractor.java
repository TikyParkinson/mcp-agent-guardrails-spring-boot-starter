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
package io.github.tikyparkinson.mcpguardrails.egress.domain;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Reads the destination host out of an argument value: a URL, an email address or a bare host.
 *
 * <p>URLs are parsed with {@link URI} rather than with a regular expression, so {@code
 * https://evil.com@good.com/x} resolves to {@code good.com}: the userinfo before the {@code @} is
 * the classic trap for a hand-rolled parser. As a side effect of the same parser, a host with
 * non-ASCII characters yields no host at all, so both the homograph {@code аpple.com} and the
 * legitimate IDN {@code josé.example.com} come back as {@link NotDeterminable} and are therefore
 * denied.
 */
public final class DestinationExtractor {

  /**
   * One domain label. Hosts are validated label by label instead of with a single expression
   * covering the whole name: nesting a repetition inside another makes the regex engine recurse
   * once per label, and an argument is attacker-controlled input, so a couple of kilobytes would be
   * enough to raise a {@code StackOverflowError} — an {@code Error} that the guardrail chain does
   * not catch.
   */
  private static final Pattern LABEL = Pattern.compile("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?");

  private static final Pattern IPV6 = Pattern.compile("[0-9a-f]*+:[0-9a-f:]++");

  private static final Set<String> ALLOWED_URI_SCHEMES = Set.of("http", "https");

  private static final String NOT_A_HOST = "not-a-host";

  private DestinationExtractor() {}

  /** Extracts the destination, modelling the failure instead of returning null. */
  public static DestinationExtraction extract(String rawValue) {
    Objects.requireNonNull(rawValue, "rawValue");
    String candidate = rawValue.strip();
    if (candidate.isEmpty()) {
      return new NotDeterminable("empty");
    }
    if (looksLikeUri(candidate)) {
      return extractFromUri(candidate);
    }
    if (candidate.indexOf('@') >= 0) {
      return extractFromEmail(candidate);
    }
    return extractFromHost(candidate);
  }

  /**
   * Anything carrying a scheme authority ({@code ://}) or protocol-relative authority ({@code //})
   * must be parsed strictly as a URI and never fall back to email extraction. Otherwise a malformed
   * URL such as {@code https://evil.com\@allowed.com} or one containing a space before
   * {@code @allowed.com} would fail {@link URI} parsing and slip through as an email to {@code
   * allowed.com}.
   */
  private static boolean looksLikeUri(String candidate) {
    return candidate.contains("://") || candidate.startsWith("//");
  }

  private static DestinationExtraction extractFromUri(String candidate) {
    return hostOfUri(candidate)
        .map(DestinationExtractor::extractFromHost)
        .orElseGet(() -> new NotDeterminable(NOT_A_HOST));
  }

  private static DestinationExtraction extractFromEmail(String candidate) {
    int at = candidate.lastIndexOf('@');
    if (at <= 0 || !isPlausibleLocalPart(candidate.substring(0, at))) {
      return new NotDeterminable(NOT_A_HOST);
    }
    return extractFromHost(candidate.substring(at + 1));
  }

  private static boolean isPlausibleLocalPart(String localPart) {
    for (int i = 0; i < localPart.length(); i++) {
      char ch = localPart.charAt(i);
      if (Character.isWhitespace(ch) || Character.isISOControl(ch) || isUriDelimiter(ch)) {
        return false;
      }
    }
    return true;
  }

  private static boolean isUriDelimiter(char ch) {
    return ch == ':' || ch == '/' || ch == '\\' || ch == '?' || ch == '#';
  }

  private static DestinationExtraction extractFromHost(String rawHost) {
    String normalized = Destination.normalize(rawHost);
    return isHost(normalized)
        ? new Extracted(new Destination(normalized))
        : new NotDeterminable(NOT_A_HOST);
  }

  /**
   * The host of the value when it is an HTTP(S) or protocol-relative URL with one.
   *
   * <p>Dangerous schemes such as {@code file://}, {@code gopher://} or {@code dict://} are rejected
   * even when their host appears on the allowlist. Empty also covers parser failures and
   * internationalized hosts where {@code getHost()} yields nothing.
   */
  private static Optional<String> hostOfUri(String candidate) {
    try {
      URI uri = new URI(candidate);
      String scheme = uri.getScheme();
      if (scheme != null && !ALLOWED_URI_SCHEMES.contains(scheme.toLowerCase(Locale.ROOT))) {
        return Optional.empty();
      }
      return Optional.ofNullable(uri.getHost());
    } catch (URISyntaxException _) {
      return Optional.empty();
    }
  }

  private static boolean isHost(String normalized) {
    if (normalized.isBlank()) {
      return false;
    }
    return isHostName(normalized) || IPV6.matcher(normalized).matches();
  }

  private static boolean isHostName(String candidate) {
    for (String label : candidate.split("\\.", -1)) {
      if (!LABEL.matcher(label).matches()) {
        return false;
      }
    }
    return true;
  }
}
