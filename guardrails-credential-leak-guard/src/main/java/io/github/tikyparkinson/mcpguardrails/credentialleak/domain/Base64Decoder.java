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

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Recovers printable UTF-8 text hidden inside Base64 or Base64URL payloads — either as a standalone
 * value or embedded within larger text — so secret patterns can inspect it.
 *
 * <p>Only one level is decoded. Unbounded recursive decoding would turn crafted nested payloads
 * into a decompression bomb.
 */
public final class Base64Decoder {

  /** A decoded Base64 / Base64URL token located at {@code [start, end)} in the input string. */
  public record DecodedSpan(int start, int end, String decodedText) {}

  /** Decoded spans and whether every embedded candidate was inspected. */
  record EmbeddedScan(List<DecodedSpan> spans, boolean complete) {
    EmbeddedScan {
      spans = List.copyOf(spans);
    }
  }

  /** Standard Base64 (including MIME line breaks) of at least 16 alphabet characters. */
  private static final Pattern STANDARD_BASE64 =
      Pattern.compile("^[A-Za-z0-9+/\\r\\n]{16,}+={0,2}+$");

  /** Base64URL ({@code -}, {@code _}, optional padding) of at least 16 alphabet characters. */
  private static final Pattern URL_BASE64 = Pattern.compile("^[A-Za-z0-9_-]{16,}+={0,2}+$");

  /**
   * Embedded Base64 / Base64URL candidate inside larger text. Allows a preceding {@code =} (such as
   * {@code payload=<b64>}) while forbidding adjacent Base64 alphabet characters on either side.
   */
  private static final Pattern EMBEDDED_CANDIDATE =
      Pattern.compile("(?<![A-Za-z0-9+/_-])([A-Za-z0-9+/_-]{16,}+={0,2}+)(?![A-Za-z0-9+/_=-])");

  /** Ceiling on encoded payload size to keep memory bounded per invocation. */
  private static final int MAX_ENCODED_LENGTH = 64 * 1024;

  /** Ceiling on embedded candidate tokens inspected per string to bound CPU work. */
  static final int MAX_EMBEDDED_CANDIDATES = 256;

  private static final byte[] EMPTY_BYTES = new byte[0];

  private Base64Decoder() {}

  /**
   * Returns the decoded printable UTF-8 text when the entire value is standard Base64 or Base64URL,
   * or empty otherwise. Never throws for malformed input.
   */
  public static Optional<String> decode(String value) {
    Objects.requireNonNull(value, "value");
    String candidate = value.strip();
    if (candidate.length() > MAX_ENCODED_LENGTH) {
      return Optional.empty();
    }
    try {
      byte[] bytes = decodeBytes(candidate);
      if (bytes.length == 0) {
        return Optional.empty();
      }
      String decoded = decodeStrictUtf8(bytes);
      return isPrintable(decoded) ? Optional.of(decoded) : Optional.empty();
    } catch (IllegalArgumentException | CharacterCodingException _) {
      return Optional.empty();
    }
  }

  /**
   * Finds printable Base64 / Base64URL spans in {@code text}. When the entire string decodes as a
   * single payload (including multiline MIME Base64), returns that single span; otherwise extracts
   * up to {@link #MAX_EMBEDDED_CANDIDATES} embedded Base64 / Base64URL tokens in order. This list
   * may be partial; use {@link #scanEmbedded(String)} for credential inspection.
   */
  public static List<DecodedSpan> findEmbedded(String text) {
    return scanEmbedded(text).spans();
  }

  static EmbeddedScan scanEmbedded(String text) {
    Objects.requireNonNull(text, "text");
    Optional<String> whole = decode(text);
    if (whole.isPresent()) {
      String stripped = text.strip();
      int start = text.indexOf(stripped);
      return new EmbeddedScan(
          List.of(new DecodedSpan(start, start + stripped.length(), whole.get())), true);
    }
    List<DecodedSpan> spans = new ArrayList<>();
    Matcher matcher = EMBEDDED_CANDIDATE.matcher(text);
    int inspected = 0;
    while (inspected < MAX_EMBEDDED_CANDIDATES && matcher.find()) {
      inspected++;
      Optional<String> decoded = decode(matcher.group(1));
      if (decoded.isPresent()) {
        spans.add(new DecodedSpan(matcher.start(1), matcher.end(1), decoded.get()));
      }
    }
    return new EmbeddedScan(spans, inspected < MAX_EMBEDDED_CANDIDATES || !matcher.find());
  }

  private static byte[] decodeBytes(String candidate) {
    if (STANDARD_BASE64.matcher(candidate).matches()) {
      return Base64.getMimeDecoder().decode(candidate);
    }
    if (URL_BASE64.matcher(candidate).matches()) {
      return Base64.getUrlDecoder().decode(candidate);
    }
    return EMPTY_BYTES;
  }

  private static String decodeStrictUtf8(byte[] bytes) throws CharacterCodingException {
    return StandardCharsets.UTF_8
        .newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes))
        .toString();
  }

  private static boolean isPrintable(String decoded) {
    return decoded.chars().noneMatch(Base64Decoder::isControlOther);
  }

  private static boolean isControlOther(int codePoint) {
    return Character.getType(codePoint) == Character.CONTROL
        && codePoint != '\n'
        && codePoint != '\r'
        && codePoint != '\t';
  }
}
