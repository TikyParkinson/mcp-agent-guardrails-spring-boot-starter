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

import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolInvocationUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.in.EvaluateToolResultUseCase;
import io.github.tikyparkinson.mcpguardrails.core.application.port.out.EscalationResolver;
import io.github.tikyparkinson.mcpguardrails.core.application.usecase.ResultGuardrailChain;
import io.github.tikyparkinson.mcpguardrails.core.domain.Allow;
import io.github.tikyparkinson.mcpguardrails.core.domain.ApprovedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.Block;
import io.github.tikyparkinson.mcpguardrails.core.domain.ChainVerdict;
import io.github.tikyparkinson.mcpguardrails.core.domain.Deny;
import io.github.tikyparkinson.mcpguardrails.core.domain.Escalate;
import io.github.tikyparkinson.mcpguardrails.core.domain.EscalationOutcome;
import io.github.tikyparkinson.mcpguardrails.core.domain.PassThrough;
import io.github.tikyparkinson.mcpguardrails.core.domain.Redact;
import io.github.tikyparkinson.mcpguardrails.core.domain.RejectedExecution;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolInvocationContext;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolName;
import io.github.tikyparkinson.mcpguardrails.core.domain.ToolResultContext;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;

/**
 * Inbound MCP adapter: decorates a tool call handler so that every invocation is evaluated by the
 * guardrail chain before the real tool runs, and its result by the outbound chain before it reaches
 * the agent.
 *
 * <p>{@code Allow} delegates to the original handler and {@code Deny} returns an error {@link
 * McpSchema.CallToolResult} without executing the tool. {@code Escalate} is handed to the {@link
 * EscalationResolver} when one is registered — which is how {@code guardrails-approval-gate} holds
 * the invocation for a human — and otherwise returns an error, the behaviour of this handler before
 * that SPI existed. On the way back, {@code PassThrough} returns the result untouched, {@code
 * Redact} rebuilds it with sanitized text, and {@code Block} replaces it with an error.
 */
public final class GuardedToolCallHandler
    implements BiFunction<
        McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> {

  /**
   * Key under which {@link ToolInvocationContext#metadata()} carries the MCP transport session,
   * when the transport provides one. Public because it is the contract: a consumer writing the
   * literal itself would turn a typo into a silent miss.
   */
  public static final String SESSION_ID = "mcp.sessionId";

  /** Ceiling on Base64 blob size decoded for printable-text inspection. */
  private static final int MAX_BLOB_DECODE_LENGTH = 64 * 1024;

  private static final String MIME_TYPE = "mimeType";

  private static final Object UNINSPECTED_TEXT_RESOURCE = new Object();

  private static final EvaluateToolResultUseCase NO_OUTBOUND_GUARDRAILS =
      new ResultGuardrailChain(List.of());

  private final BiFunction<
          McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult>
      delegate;
  private final EvaluateToolInvocationUseCase useCase;
  private final EvaluateToolResultUseCase resultUseCase;
  private final AgentIdResolver agentIdResolver;
  private final Clock clock;
  private final EscalationResolver escalationResolver;

  public GuardedToolCallHandler(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult>
          delegate,
      EvaluateToolInvocationUseCase useCase,
      AgentIdResolver agentIdResolver,
      Clock clock) {
    this(delegate, useCase, NO_OUTBOUND_GUARDRAILS, agentIdResolver, clock);
  }

  public GuardedToolCallHandler(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult>
          delegate,
      EvaluateToolInvocationUseCase useCase,
      EvaluateToolResultUseCase resultUseCase,
      AgentIdResolver agentIdResolver,
      Clock clock) {
    this(delegate, useCase, resultUseCase, agentIdResolver, clock, null);
  }

  /**
   * @param escalationResolver decides what an {@code Escalate} verdict actually does; {@code null}
   *     keeps the historical behaviour of returning an error
   */
  public GuardedToolCallHandler(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult>
          delegate,
      EvaluateToolInvocationUseCase useCase,
      EvaluateToolResultUseCase resultUseCase,
      AgentIdResolver agentIdResolver,
      Clock clock,
      EscalationResolver escalationResolver) {
    this.delegate = Objects.requireNonNull(delegate, "delegate");
    this.useCase = Objects.requireNonNull(useCase, "useCase");
    this.resultUseCase = Objects.requireNonNull(resultUseCase, "resultUseCase");
    this.agentIdResolver = Objects.requireNonNull(agentIdResolver, "agentIdResolver");
    this.clock = Objects.requireNonNull(clock, "clock");
    this.escalationResolver = escalationResolver;
  }

  @Override
  public McpSchema.CallToolResult apply(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request) {
    ToolInvocationContext context = toContext(exchange, request);
    ChainVerdict verdict = useCase.evaluate(context);
    return switch (verdict.finalDecision()) {
      case Allow _ -> guardedDelegate(exchange, request, context);
      case Deny(String reason) -> errorResult("Tool call denied by guardrails: " + reason);
      case Escalate(String reason) ->
          resolveEscalation(exchange, request, context, verdict, reason);
    };
  }

  /**
   * Asks the resolver what to do with an escalated invocation.
   *
   * <p>An approved execution goes through {@link #guardedDelegate}, not straight to the delegate:
   * approving that a tool runs is not approving that its output is seen raw, so the outbound chain
   * still applies.
   */
  private McpSchema.CallToolResult resolveEscalation(
      McpSyncServerExchange exchange,
      McpSchema.CallToolRequest request,
      ToolInvocationContext context,
      ChainVerdict verdict,
      String reason) {
    if (escalationResolver == null) {
      return errorResult("Tool call requires approval (escalated by guardrails): " + reason);
    }
    return switch (safeResolve(context, verdict)) {
      case ApprovedExecution _ -> guardedDelegate(exchange, request, context);
      case RejectedExecution(String why) -> errorResult("Tool call not approved: " + why);
    };
  }

  static EscalationOutcome safeResolve(
      EscalationResolver resolver, ToolInvocationContext context, ChainVerdict verdict) {
    try {
      EscalationOutcome outcome = resolver.resolve(context, verdict);
      return outcome == null
          ? new RejectedExecution("approval resolver returned no outcome")
          : outcome;
    } catch (RuntimeException e) {
      return new RejectedExecution("approval resolver failed: " + e.getClass().getSimpleName());
    }
  }

  private EscalationOutcome safeResolve(ToolInvocationContext context, ChainVerdict verdict) {
    return safeResolve(escalationResolver, context, verdict);
  }

  static McpSchema.CallToolResult applyOutbound(
      McpSchema.CallToolResult result,
      ToolInvocationContext invocation,
      EvaluateToolResultUseCase resultUseCase) {
    if (resultUseCase.isNoOp()) {
      return result;
    }
    ResultProjection projection;
    try {
      projection = toResultProjection(result, invocation);
    } catch (ResultInspectionBudget.ProjectionLimitExceeded _) {
      if (resultUseCase.canPassUnprojected(invocation.toolName())) {
        return result;
      }
      String reason = "Tool result exceeds outbound inspection limits";
      resultUseCase.projectionBlocked(invocation, reason);
      return errorResult(reason);
    }
    return switch (resultUseCase.evaluate(projection.context()).finalDecision()) {
      case PassThrough _ -> result;
      case Redact(List<String> sanitized, _) ->
          redacted(result, projection.redactablePositions(), sanitized);
      case Block(String reason) -> errorResult("Tool result blocked by guardrails: " + reason);
    };
  }

  private McpSchema.CallToolResult guardedDelegate(
      McpSyncServerExchange exchange,
      McpSchema.CallToolRequest request,
      ToolInvocationContext invocation) {
    return applyOutbound(delegate.apply(exchange, request), invocation, resultUseCase);
  }

  private ToolInvocationContext toContext(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request) {
    Map<String, Object> arguments = request.arguments() == null ? Map.of() : request.arguments();
    return new ToolInvocationContext(
        agentIdResolver.resolve(exchange),
        new ToolName(request.name()),
        clock.instant(),
        arguments,
        metadataOf(exchange));
  }

  /**
   * Carries the MCP transport session, when there is one, so guardrails that reason across
   * invocations can tell one connection from another. The agent identifier cannot do that job: it
   * is the client product's name, shared by everyone using it.
   *
   * <p>An absent session is a map without the key rather than a key with an empty value, so a
   * consumer that finds {@link #SESSION_ID} can trust there is a session. A transport that throws
   * is treated as one that has none: it is implemented outside this project, and no guardrail
   * should fail an invocation over an optional piece of context.
   */
  private static Map<String, Object> metadataOf(McpSyncServerExchange exchange) {
    if (exchange == null) {
      return Map.of();
    }
    try {
      String sessionId = exchange.sessionId();
      return sessionId == null || sessionId.isBlank() ? Map.of() : Map.of(SESSION_ID, sessionId);
    } catch (RuntimeException _) {
      return Map.of();
    }
  }

  private static ResultProjection toResultProjection(
      McpSchema.CallToolResult result, ToolInvocationContext invocation) {
    var budget = new ResultInspectionBudget();
    List<String> texts = new ArrayList<>();
    List<Integer> positions = new ArrayList<>();
    List<Map<String, Object>> extraFields = new ArrayList<>();
    int position = 0;
    for (McpSchema.Content content : result.content()) {
      budget.visit(0);
      Optional<String> text = redactableText(content, budget);
      if (text.isPresent()) {
        texts.add(budget.text(text.get()));
        positions.add(position);
      }
      Map<String, Object> fields = nonRedactableFields(content, text.isEmpty(), budget);
      if (!fields.isEmpty()) {
        extraFields.add(fields);
      }
      position++;
    }
    var context =
        new ToolResultContext(
            invocation.agentId(),
            invocation.toolName(),
            invocation.occurredAt(),
            texts,
            structuredContent(result, extraFields, budget),
            Boolean.TRUE.equals(result.isError()));
    return new ResultProjection(context, positions);
  }

  private static Optional<String> redactableText(
      McpSchema.Content content, ResultInspectionBudget budget) {
    return switch (content) {
      case McpSchema.TextContent text -> Optional.ofNullable(text.text());
      case McpSchema.EmbeddedResource embedded ->
          switch (embedded.resource()) {
            case McpSchema.TextResourceContents textual -> Optional.ofNullable(textual.text());
            case McpSchema.BlobResourceContents blob -> decodePrintableBlob(blob.blob(), budget);
            default -> Optional.empty();
          };
      default -> Optional.empty();
    };
  }

  private static Optional<String> decodePrintableBlob(String blob, ResultInspectionBudget budget) {
    if (blob.length() > MAX_BLOB_DECODE_LENGTH) {
      return Optional.empty();
    }
    String candidate = budget.text(blob).strip();
    if (candidate.isEmpty()) {
      return Optional.empty();
    }
    try {
      byte[] bytes = Base64.getMimeDecoder().decode(candidate);
      String decoded =
          StandardCharsets.UTF_8
              .newDecoder()
              .onMalformedInput(CodingErrorAction.REPORT)
              .onUnmappableCharacter(CodingErrorAction.REPORT)
              .decode(ByteBuffer.wrap(bytes))
              .toString();
      return !decoded.isEmpty() && isPrintable(decoded) ? Optional.of(decoded) : Optional.empty();
    } catch (IllegalArgumentException | CharacterCodingException _) {
      return Optional.empty();
    }
  }

  private static boolean isPrintable(String text) {
    return text.chars()
        .noneMatch(
            cp ->
                Character.getType(cp) == Character.CONTROL
                    && cp != '\n'
                    && cp != '\r'
                    && cp != '\t');
  }

  /** Non-redactable textual fields are included in structured inspection. */
  private static Map<String, Object> structuredContent(
      McpSchema.CallToolResult result,
      List<Map<String, Object>> contentFields,
      ResultInspectionBudget budget) {
    Map<String, Object> scannable = new LinkedHashMap<>();
    Map<String, Object> extra = new LinkedHashMap<>();
    if (result.structuredContent() instanceof Map<?, ?> structured) {
      List<String> nullValueKeys = new ArrayList<>();
      structured.forEach(
          (key, value) -> {
            budget.visit(0);
            String name = budget.fieldName(key);
            if (value == null) {
              nullValueKeys.add(name);
            } else {
              scannable.put(name, value);
            }
          });
      if (!nullValueKeys.isEmpty()) {
        extra.put("nullValueKeys", nullValueKeys);
      }
    } else {
      addPresent(extra, "structuredValue", result.structuredContent());
    }
    addMetadata(extra, "resultMeta", result.meta());
    if (!contentFields.isEmpty()) {
      extra.put("contentFields", contentFields);
    }
    if (!extra.isEmpty()) {
      scannable.put(availableInspectionKey(scannable), extra);
    }
    return budget.snapshotMap(scannable, 0);
  }

  private static Map<String, Object> nonRedactableFields(
      McpSchema.Content content, boolean withoutText, ResultInspectionBudget budget) {
    Map<String, Object> fields = new LinkedHashMap<>();
    addMetadata(fields, "meta", content.meta());
    if (content instanceof McpSchema.Annotated annotated && annotated.annotations() != null) {
      addPresent(fields, "lastModified", annotated.annotations().lastModified());
    }
    switch (content) {
      case McpSchema.EmbeddedResource embedded ->
          inspectResourceFields(fields, embedded.resource(), withoutText, budget);
      case McpSchema.ResourceLink link -> {
        addPresent(fields, "uri", link.uri());
        addPresent(fields, "name", link.name());
        addPresent(fields, "title", link.title());
        addPresent(fields, "description", link.description());
        addPresent(fields, MIME_TYPE, link.mimeType());
      }
      case McpSchema.ImageContent image -> addPresent(fields, MIME_TYPE, image.mimeType());
      case McpSchema.AudioContent audio -> addPresent(fields, MIME_TYPE, audio.mimeType());
      default -> {
        // Text body is already included in the redactable projection.
      }
    }
    return fields;
  }

  private static void inspectResourceFields(
      Map<String, Object> fields,
      McpSchema.ResourceContents resource,
      boolean withoutText,
      ResultInspectionBudget budget) {
    addPresent(fields, "uri", resource.uri());
    addPresent(fields, MIME_TYPE, resource.mimeType());
    addMetadata(fields, "resourceMeta", resource.meta());
    if (withoutText
        && resource instanceof McpSchema.BlobResourceContents blob
        && isTextMediaType(blob.mimeType(), budget)
        && exceedsDecodeLimitOrIsNotBlank(blob.blob())) {
      // The payload is text, but could not be decoded within the inspection limits.
      fields.put("uninspectedTextResource", UNINSPECTED_TEXT_RESOURCE);
    }
  }

  private static boolean exceedsDecodeLimitOrIsNotBlank(String blob) {
    return blob.length() > MAX_BLOB_DECODE_LENGTH || !blob.isBlank();
  }

  private static boolean isTextMediaType(String mimeType, ResultInspectionBudget budget) {
    if (mimeType == null) {
      return false;
    }
    String type = budget.text(mimeType).split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
    return type.startsWith("text/")
        || type.equals("application/json")
        || type.equals("application/xml")
        || type.endsWith("+json")
        || type.endsWith("+xml");
  }

  private static String availableInspectionKey(Map<String, Object> structured) {
    String key = "$mcp";
    for (int suffix = 0; structured.containsKey(key); suffix++) {
      key = "$mcp" + suffix;
    }
    return key;
  }

  private static void addMetadata(
      Map<String, Object> fields, String key, Map<String, Object> metadata) {
    if (metadata != null && !metadata.isEmpty()) {
      fields.put(key, metadata);
    }
  }

  private static void addPresent(Map<String, Object> fields, String key, Object value) {
    if (value != null) {
      fields.put(key, value);
    }
  }

  private static McpSchema.CallToolResult redacted(
      McpSchema.CallToolResult result, List<Integer> positions, List<String> sanitized) {
    if (positions.size() != sanitized.size()) {
      return errorResult("Tool result redaction does not match inspected text");
    }
    List<McpSchema.Content> contents = new ArrayList<>(result.content());
    for (int index = 0; index < positions.size(); index++) {
      int position = positions.get(index);
      contents.set(position, withText(contents.get(position), sanitized.get(index)));
    }
    return new McpSchema.CallToolResult(
        contents, result.isError(), result.structuredContent(), result.meta());
  }

  private record ResultProjection(ToolResultContext context, List<Integer> redactablePositions) {}

  /** Rebuilds a redactable content with new text, preserving everything else it carries. */
  private static McpSchema.Content withText(McpSchema.Content content, String text) {
    if (content instanceof McpSchema.TextContent original) {
      return new McpSchema.TextContent(original.annotations(), text, original.meta());
    }
    McpSchema.EmbeddedResource embedded = (McpSchema.EmbeddedResource) content;
    if (embedded.resource() instanceof McpSchema.TextResourceContents original) {
      return new McpSchema.EmbeddedResource(
          embedded.annotations(),
          new McpSchema.TextResourceContents(
              original.uri(), original.mimeType(), text, original.meta()),
          embedded.meta());
    }
    McpSchema.BlobResourceContents original = (McpSchema.BlobResourceContents) embedded.resource();
    String reencoded = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    return new McpSchema.EmbeddedResource(
        embedded.annotations(),
        new McpSchema.BlobResourceContents(
            original.uri(), original.mimeType(), reencoded, original.meta()),
        embedded.meta());
  }

  static McpSchema.CallToolResult errorResult(String message) {
    return McpSchema.CallToolResult.builder().isError(true).addTextContent(message).build();
  }
}
