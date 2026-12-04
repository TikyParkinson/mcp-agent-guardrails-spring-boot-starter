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
package io.github.tikyparkinson.mcpguardrails.core.adapter.in.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolInvocationUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.usecase.ResultGuardrailChain;
import io.github.tikyparkinson.mcpguardrails.core.domain.AgentId;
import io.github.tikyparkinson.mcpguardrails.core.domain.Allow;
import io.github.tikyparkinson.mcpguardrails.core.domain.Block;
import io.github.tikyparkinson.mcpguardrails.core.domain.ChainVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.Deny;
import io.github.tikyparkinson.mcpguardrails.core.domain.PassThrough;
import io.github.tikyparkinson.mcpguardrails.core.domain.Redact;
import io.github.tikyparkinson.mcpguardrails.core.domain.ResultDecision;
import io.github.tikyparkinson.mcpguardrails.core.domain.ResultVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolResultContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Covers the outbound half of the handler: what happens to the result after the tool ran. */
class GuardedToolCallHandlerOutboundTest {

  private static final Instant FIXED_NOW = Instant.parse("2026-07-26T10:00:00Z");
  private static final Clock FIXED_CLOCK = Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
  private static final McpSchema.CallToolRequest REQUEST =
      new McpSchema.CallToolRequest("read_file", Map.of("path", "/etc/env"));

  private final McpSyncServerExchange exchange = mock(McpSyncServerExchange.class);

  private GuardedToolCallHandler handler(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult>
          delegate,
      EvaluateToolResultUseCase outbound) {
    EvaluateToolInvocationUseCase allow = context -> new ChainVerdict(new Allow(), List.of());
    return new GuardedToolCallHandler(
        delegate, allow, outbound, ex -> new AgentId("copilot"), FIXED_CLOCK);
  }

  private static EvaluateToolResultUseCase deciding(ResultDecision decision) {
    return context -> new ResultVerdict(decision, List.of());
  }

  private static String textAt(McpSchema.CallToolResult result, int index) {
    return ((McpSchema.TextContent) result.content().get(index)).text();
  }

  @Test
  void shouldReturnTheSameResultInstanceWhenOutboundChainPassesThrough() {
    // given: the majority case must not rebuild the result
    McpSchema.CallToolResult original =
        McpSchema.CallToolResult.builder().addTextContent("harmless").build();
    GuardedToolCallHandler handler = handler((ex, req) -> original, deciding(new PassThrough()));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertSame(original, result);
  }

  @Test
  void shouldReplaceTextContentsWhenOutboundChainRedacts() {
    // given
    McpSchema.CallToolResult original =
        McpSchema.CallToolResult.builder()
            .addTextContent("key=sk-live-1")
            .addTextContent("nothing here")
            .build();
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            deciding(new Redact(List.of("key=sk-****", "nothing here"), "api key")));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertEquals("key=sk-****", textAt(result, 0));
    assertEquals("nothing here", textAt(result, 1));
  }

  @Test
  void shouldPreserveErrorFlagAndStructuredContentWhenRedacting() {
    // given: redaction must not silently drop the rest of the result
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(new McpSchema.TextContent("key=sk-live-1")),
            Boolean.TRUE,
            Map.of("status", "failed"),
            Map.of("trace", "abc"));
    GuardedToolCallHandler handler =
        handler((ex, req) -> original, deciding(new Redact(List.of("key=****"), "api key")));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertTrue(result.isError());
    assertEquals(Map.of("status", "failed"), result.structuredContent());
    assertEquals(Map.of("trace", "abc"), result.meta());
  }

  @Test
  void shouldKeepNonTextualContentsUntouchedWhenRedacting() {
    // given: only text is redactable; anything else is passed through verbatim
    McpSchema.Content image = new McpSchema.ImageContent(null, "base64data", "image/png");
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(image, new McpSchema.TextContent("key=sk-live-1")), false, null, null);
    GuardedToolCallHandler handler =
        handler((ex, req) -> original, deciding(new Redact(List.of("key=****"), "api key")));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertSame(image, result.content().get(0));
    assertEquals("key=****", textAt(result, 1));
  }

  @Test
  void shouldReturnErrorWhenOutboundChainBlocks() {
    // given
    McpSchema.CallToolResult original =
        McpSchema.CallToolResult.builder().addTextContent("password=hunter2").build();
    GuardedToolCallHandler handler =
        handler((ex, req) -> original, deciding(new Block("credential detected")));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertTrue(result.isError());
    assertEquals("Tool result blocked by guardrails: credential detected", textAt(result, 0));
  }

  @Test
  void shouldNotInspectResultWhenInboundChainDenies() {
    // given: the tool never ran, so there is no result to inspect
    EvaluateToolResultUseCase outbound = mock(EvaluateToolResultUseCase.class);
    @SuppressWarnings("unchecked")
    BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult>
        delegate = mock(BiFunction.class);
    GuardedToolCallHandler handler =
        new GuardedToolCallHandler(
            delegate,
            context -> new ChainVerdict(new Deny("not allowed"), List.of()),
            outbound,
            ex -> new AgentId("copilot"),
            FIXED_CLOCK);

    // when
    handler.apply(exchange, REQUEST);

    // then
    verifyNoInteractions(outbound, delegate);
  }

  @Test
  void shouldBuildResultContextFromResultAndInvocationWhenInspecting() {
    // given
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(new McpSchema.TextContent("body")),
            Boolean.TRUE,
            Map.of("token", "sk-live-1"),
            null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    // when
    handler.apply(exchange, REQUEST);

    // then
    ToolResultContext context = seen.get();
    assertEquals("copilot", context.agentId().value());
    assertEquals("read_file", context.toolName().value());
    assertEquals(FIXED_NOW, context.occurredAt());
    assertEquals(List.of("body"), context.textContents());
    assertEquals(Map.of("token", "sk-live-1"), context.structuredContent());
    assertTrue(context.error());
  }

  @Test
  void shouldExposeNonMapStructuredContentAndMetadataForInspection() {
    // given: structuredContent is optional and may be of any type
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(new McpSchema.TextContent(null, "body", Map.of("trace", "entry"))),
            null,
            List.of("item"),
            Map.of("trace", "result"));
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    // when
    handler.apply(exchange, REQUEST);

    // then
    assertEquals(
        Map.of(
            "$mcp",
            Map.of(
                "structuredValue", List.of("item"),
                "resultMeta", Map.of("trace", "result"),
                "contentFields", List.of(Map.of("meta", Map.of("trace", "entry"))))),
        seen.get().structuredContent());
    assertFalse(seen.get().error());
  }

  @Test
  void shouldKeepStructuredFieldsWhenAddingMetadataToTheInspection() {
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(),
            false,
            Map.of("$mcp", "original", "$mcp0", "also original"),
            Map.of("trace", "marker"));
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    assertSame(original, handler.apply(exchange, REQUEST));
    assertEquals(
        Map.of(
            "$mcp", "original",
            "$mcp0", "also original",
            "$mcp1", Map.of("resultMeta", Map.of("trace", "marker"))),
        seen.get().structuredContent());
  }

  @Test
  void shouldPreserveNamesOfStructuredFieldsWithNullValuesForInspection() {
    // A null value cannot be copied into the map, but its field name still needs inspection.
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    Map<String, Object> structured = new java.util.HashMap<>();
    structured.put("present", "value");
    structured.put("absent", null);
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(List.of(), false, structured, null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    // when
    handler.apply(exchange, REQUEST);

    // then
    assertEquals(
        Map.of("present", "value", "$mcp", Map.of("nullValueKeys", List.of("absent"))),
        seen.get().structuredContent());
  }

  @Test
  void shouldExposeResourceLinkAndAudioDescriptorsForInspection() {
    var annotations = new McpSchema.Annotations(List.of(), null, "2026-07-26T10:00:00Z");
    var link =
        new McpSchema.ResourceLink(
            "guide",
            "Guide",
            "file:///guide.txt",
            "Documentation",
            "text/plain",
            null,
            annotations,
            Map.of("source", "example"));
    var audio = new McpSchema.AudioContent(null, "AA==", "audio/wav");
    McpSchema.Content extension = () -> Map.of("trace", "extension");

    ToolResultContext context = inspectContents(List.of(link, audio, extension));

    assertEquals(List.of(), context.textContents());
    assertEquals(
        Map.of(
            "$mcp",
            Map.of(
                "contentFields",
                List.of(
                    Map.of(
                        "meta", Map.of("source", "example"),
                        "lastModified", "2026-07-26T10:00:00Z",
                        "uri", "file:///guide.txt",
                        "name", "guide",
                        "title", "Guide",
                        "description", "Documentation",
                        "mimeType", "text/plain"),
                    Map.of("mimeType", "audio/wav"),
                    Map.of("meta", Map.of("trace", "extension"))))),
        context.structuredContent());
  }

  @ParameterizedTest
  @MethodSource("blobInspectionCases")
  void shouldDistinguishIncompleteTextInspectionFromOrdinaryResources(
      String mimeType, String blob, List<String> expectedText, boolean incomplete) {
    var resource =
        new McpSchema.EmbeddedResource(
            null, new McpSchema.BlobResourceContents("file:///example", mimeType, blob));

    ToolResultContext context = inspectContents(List.of(resource));

    assertEquals(expectedText, context.textContents());
    var supplemental = assertInstanceOf(Map.class, context.structuredContent().get("$mcp"));
    var contentFields = assertInstanceOf(List.class, supplemental.get("contentFields"));
    var fields = assertInstanceOf(Map.class, contentFields.getFirst());
    assertEquals(incomplete, fields.containsKey("uninspectedTextResource"));
  }

  private static Stream<Arguments> blobInspectionCases() {
    return Stream.of(
        Arguments.of("Text/Plain; charset=utf-8", "AA==", List.of(), true),
        Arguments.of("application/json", "AA==", List.of(), true),
        Arguments.of("application/xml", "AA==", List.of(), true),
        Arguments.of("application/problem+json", "AA==", List.of(), true),
        Arguments.of("application/atom+xml", "AA==", List.of(), true),
        Arguments.of("image/png", "AA==", List.of(), false),
        Arguments.of(null, "AA==", List.of(), false),
        Arguments.of("text/plain", "a".repeat(65 * 1024), List.of(), true),
        Arguments.of("text/plain", " ", List.of(), false),
        Arguments.of("text/plain", "SGVsbG8=", List.of("Hello"), false));
  }

  private ToolResultContext inspectContents(List<McpSchema.Content> contents) {
    var observed = new AtomicReference<ToolResultContext>();
    var original = new McpSchema.CallToolResult(contents, false, null, null);
    var tool =
        handler(
            (serverExchange, request) -> original,
            context -> {
              observed.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });
    assertSame(original, tool.apply(exchange, REQUEST));
    return observed.get();
  }

  @Test
  void shouldExposeEmbeddedResourceTextWhenBuildingContext() {
    // given: a tool returning a file as an embedded resource is a leak channel too
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(
                new McpSchema.TextContent("plain"),
                new McpSchema.EmbeddedResource(
                    null,
                    new McpSchema.TextResourceContents(
                        "file:///app/.env", "text/plain", "API_KEY=sk-live-1"))),
            false,
            null,
            null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    // when
    handler.apply(exchange, REQUEST);

    // then
    assertEquals(List.of("plain", "API_KEY=sk-live-1"), seen.get().textContents());
  }

  @Test
  void shouldRedactEmbeddedResourceTextKeepingItsMetadata() {
    // given
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(
                new McpSchema.EmbeddedResource(
                    null,
                    new McpSchema.TextResourceContents(
                        "file:///app/.env", "text/plain", "API_KEY=sk-live-1"))),
            false,
            null,
            null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            deciding(new Redact(List.of("API_KEY=[REDACTED:openai-api-key]"), "api key")));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    McpSchema.TextResourceContents redacted =
        (McpSchema.TextResourceContents)
            ((McpSchema.EmbeddedResource) result.content().get(0)).resource();
    assertEquals("API_KEY=[REDACTED:openai-api-key]", redacted.text());
    assertEquals("file:///app/.env", redacted.uri());
    assertEquals("text/plain", redacted.mimeType());
  }

  @Test
  void shouldInspectAndRedactPrintableBlobResourceContentsWhenReencoding() {
    // given: a tool returns a .env file encoded as a BlobResourceContents (M-05)
    String envPayload = "API_KEY=sk-live-1\t\r\nOK=true\n";
    String encoded =
        Base64.getEncoder().encodeToString(envPayload.getBytes(StandardCharsets.UTF_8));
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(
                new McpSchema.EmbeddedResource(
                    null,
                    new McpSchema.BlobResourceContents(
                        "file:///app/.env", "application/octet-stream", encoded, Map.of("k", "v")),
                    Map.of("m", "1"))),
            false,
            null,
            null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(
                  new Redact(List.of("API_KEY=[REDACTED:openai-api-key]\t\r\nOK=true\n"), "key"),
                  List.of());
            });

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then: outbound chain received decoded UTF-8 text and rebuilt blob re-encodes sanitized text
    assertEquals(List.of(envPayload), seen.get().textContents());
    McpSchema.BlobResourceContents redacted =
        (McpSchema.BlobResourceContents)
            ((McpSchema.EmbeddedResource) result.content().get(0)).resource();
    String decodedBack =
        new String(Base64.getDecoder().decode(redacted.blob()), StandardCharsets.UTF_8);
    assertEquals("API_KEY=[REDACTED:openai-api-key]\t\r\nOK=true\n", decodedBack);
    assertEquals("file:///app/.env", redacted.uri());
    assertEquals("application/octet-stream", redacted.mimeType());
    assertEquals(Map.of("k", "v"), redacted.meta());
  }

  @Test
  void shouldSkipUninspectableBinaryOversizedAndMalformedBlobs() {
    // given: various non-printable / invalid / oversized BlobResourceContents + null resource
    String binaryPng =
        Base64.getEncoder().encodeToString(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 1, 2});
    String controlBytes = Base64.getEncoder().encodeToString(new byte[] {0, 1, 2, 3});
    String hugeBlob = "A".repeat(70 * 1024);
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///1", "image/png", binaryPng)),
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///2", "app/bin", controlBytes)),
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///3", "app/bin", hugeBlob)),
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///5", "app/bin", "   ")),
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///6", "app/bin", "====")),
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///6b", "app/bin", "!!!!")),
                new McpSchema.EmbeddedResource(
                    null, new McpSchema.BlobResourceContents("file:///7", "app/bin", "A")),
                new McpSchema.EmbeddedResource(null, mock(McpSchema.ResourceContents.class)),
                new McpSchema.TextContent("plain")),
            false,
            null,
            null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    // when
    handler.apply(exchange, REQUEST);

    // then: none of the non-printable/malformed/oversized blobs are treated as text
    assertEquals(List.of("plain"), seen.get().textContents());
  }

  @Test
  void shouldIgnoreEmbeddedResourceWhenItsContentsAreNotTextual() {
    // given: a blob resource carries no scannable text and must pass through untouched
    AtomicReference<ToolResultContext> seen = new AtomicReference<>();
    McpSchema.Content blob =
        new McpSchema.EmbeddedResource(
            null,
            new McpSchema.BlobResourceContents("file:///app/logo.png", "image/png", "base64data"));
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(blob, new McpSchema.TextContent("key=sk-live-1")), false, null, null);
    GuardedToolCallHandler handler =
        handler(
            (ex, req) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    // when
    handler.apply(exchange, REQUEST);

    // then
    assertEquals(List.of("key=sk-live-1"), seen.get().textContents());
  }

  @Test
  void shouldKeepNonRedactableContentsByIdentityWhenRedacting() {
    // given: positional replacement must skip whatever is not redactable
    McpSchema.Content blob =
        new McpSchema.EmbeddedResource(
            null,
            new McpSchema.BlobResourceContents("file:///app/logo.png", "image/png", "base64data"));
    McpSchema.CallToolResult original =
        new McpSchema.CallToolResult(
            List.of(blob, new McpSchema.TextContent("key=sk-live-1")), false, null, null);
    GuardedToolCallHandler handler =
        handler((ex, req) -> original, deciding(new Redact(List.of("key=****"), "api key")));

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertSame(blob, result.content().get(0));
    assertEquals("key=****", textAt(result, 1));
  }

  @Test
  void shouldInspectResultsWithNoOutboundGuardrailsWhenUsingLegacyConstructor() {
    // given: the pre-existing 4-arg constructor must keep working and stay neutral
    McpSchema.CallToolResult original =
        McpSchema.CallToolResult.builder().addTextContent("untouched").build();
    GuardedToolCallHandler handler =
        new GuardedToolCallHandler(
            (ex, req) -> original,
            context -> new ChainVerdict(new Allow(), List.of()),
            ex -> new AgentId("copilot"),
            FIXED_CLOCK);

    // when
    McpSchema.CallToolResult result = handler.apply(exchange, REQUEST);

    // then
    assertSame(original, result);
  }

  @Test
  void shouldAllowInvocationArgumentsWithNullValuesWhenEvaluating() {
    // given: JSON-RPC requests may include explicit null argument values (M-03)
    Map<String, Object> args = new java.util.HashMap<>();
    args.put("path", "/tmp/report.txt");
    args.put("optionalFilter", null);
    McpSchema.CallToolRequest requestWithNull = new McpSchema.CallToolRequest("read_file", args);
    McpSchema.CallToolResult expected =
        McpSchema.CallToolResult.builder().addTextContent("ok").build();
    GuardedToolCallHandler handler = handler((ex, req) -> expected, deciding(new PassThrough()));

    // when / then
    assertSame(expected, handler.apply(exchange, requestWithNull));
  }

  @Test
  void shouldSkipProjectionWhenOutboundChainIsEmpty() {
    var original = McpSchema.CallToolResult.builder().addTextContent("a".repeat(1_048_577)).build();
    var handler =
        handler((serverExchange, request) -> original, new ResultGuardrailChain(List.of()));
    assertSame(original, handler.apply(exchange, REQUEST));
  }

  @Test
  void shouldBlockAnOversizedResultWithTheDefaultProjectionObserver() {
    var original = McpSchema.CallToolResult.builder().addTextContent("a".repeat(1_048_577)).build();
    var handler = handler((serverExchange, request) -> original, deciding(new PassThrough()));

    assertTrue(handler.apply(exchange, REQUEST).isError());
  }

  @Test
  void shouldReturnAnOversizedResultWhenTheEvaluatorExcludesTheTool() {
    var original = McpSchema.CallToolResult.builder().addTextContent("a".repeat(1_048_577)).build();
    var inspect = mock(EvaluateToolResultUseCase.class);
    var toolName = new ToolName(REQUEST.name());
    when(inspect.canPassUnprojected(toolName)).thenReturn(true);
    var handler = handler((serverExchange, request) -> original, inspect);

    assertSame(original, handler.apply(exchange, REQUEST));
    verify(inspect).isNoOp();
    verify(inspect).canPassUnprojected(toolName);
    verifyNoMoreInteractions(inspect);
  }

  @Test
  void shouldReturnAnErrorWhenAnInspectionBudgetIsExceeded() {
    List<McpSchema.Content> tooMany = Collections.nCopies(10_001, new McpSchema.TextContent("a"));
    Object deep = "leaf";
    for (int level = 0; level < 65; level++) {
      deep = List.of(deep);
    }
    List<McpSchema.CallToolResult> originals =
        List.of(
            McpSchema.CallToolResult.builder().addTextContent("a".repeat(1_048_577)).build(),
            new McpSchema.CallToolResult(tooMany, false, null, null),
            new McpSchema.CallToolResult(List.of(), false, deep, null),
            new McpSchema.CallToolResult(List.of(), false, Map.of(1, "field"), null));
    for (var original : originals) {
      var inspect = mock(EvaluateToolResultUseCase.class);
      var handler = handler((serverExchange, request) -> original, inspect);
      var outcome = handler.apply(exchange, REQUEST);
      assertTrue(outcome.isError());
      assertEquals("Tool result exceeds outbound inspection limits", textAt(outcome, 0));
      verify(inspect).isNoOp();
      verify(inspect).canPassUnprojected(new ToolName(REQUEST.name()));
      verify(inspect)
          .projectionBlocked(any(), eq("Tool result exceeds outbound inspection limits"));
      verifyNoMoreInteractions(inspect);
    }
  }

  @Test
  void shouldKeepNestedMetadataDetachedAndReadOnlyWhenInspecting() {
    var originalFields = new java.util.LinkedHashMap<String, Object>();
    originalFields.put("number", 7);
    originalFields.put("optional", null);
    var originalValues = new java.util.ArrayList<>(List.of(originalFields));
    var original =
        new McpSchema.CallToolResult(
            List.of(),
            false,
            Map.of("structured", originalValues),
            Map.of("nested", originalValues));
    var seen = new AtomicReference<ToolResultContext>();
    var handler =
        handler(
            (serverExchange, request) -> original,
            context -> {
              seen.set(context);
              return new ResultVerdict(new PassThrough(), List.of());
            });

    assertSame(original, handler.apply(exchange, REQUEST));
    var structured = seen.get().structuredContent();
    var values = assertInstanceOf(List.class, structured.get("structured"));
    var fields = assertInstanceOf(Map.class, values.getFirst());
    var supplemental = assertInstanceOf(Map.class, structured.get("$mcp"));
    var metadata = assertInstanceOf(Map.class, supplemental.get("resultMeta"));
    assertThrows(UnsupportedOperationException.class, supplemental::clear);
    assertThrows(UnsupportedOperationException.class, metadata::clear);
    assertThrows(UnsupportedOperationException.class, values::clear);
    assertThrows(UnsupportedOperationException.class, fields::clear);
    assertTrue(fields.containsKey("optional"));
    originalFields.put("number", 8);
    originalValues.clear();
    assertEquals(7, fields.get("number"));
    assertEquals(List.of(fields), metadata.get("nested"));
  }

  @Test
  void shouldReturnAnErrorWhenACustomRedactionHasTheWrongSize() {
    var original = McpSchema.CallToolResult.builder().addTextContent("marker").build();
    var handler =
        handler(
            (serverExchange, request) -> original,
            deciding(new Redact(List.of("first", "second"), "test")));

    var outcome = handler.apply(exchange, REQUEST);

    assertTrue(outcome.isError());
    assertEquals("Tool result redaction does not match inspected text", textAt(outcome, 0));
  }

  @Test
  void shouldRejectNullOutboundUseCaseWhenConstructed() {
    // given
    EvaluateToolInvocationUseCase allow = context -> new ChainVerdict(new Allow(), List.of());
    AgentIdResolver resolver = ex -> new AgentId("copilot");

    // when / then
    assertNotNull(
        org.junit.jupiter.api.Assertions.assertThrows(
            NullPointerException.class,
            () ->
                new GuardedToolCallHandler((ex, req) -> null, allow, null, resolver, FIXED_CLOCK)));
  }
}
