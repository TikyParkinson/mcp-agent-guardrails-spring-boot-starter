# guardrails-core

Guardrails Core provides the vocabulary every guardrail speaks and the single entry point into
the hexagon: an interceptor that decorates MCP tool-call handlers so each invocation is
evaluated by the guardrail chain before the real tool runs, and its result by the outbound chain
before it reaches the agent.

This module has no runtime state and no auto-configuration — the
[spring-boot-starter](../spring-boot-starter) module wires everything.

## What it provides

* `ToolInvocationContext`, `GuardrailDecision` (`Allow` / `Deny(reason)` / `Escalate(reason)`)
  and `ChainVerdict` — the shared model, pure JDK records.
* `Guardrail` (inbound SPI): implement this to plug your own guardrail into the chain. Give it a
  unique `name()` and optionally an `order()` (lower runs earlier, ties broken by name).
* `GuardrailChain`: evaluates every registered guardrail — no short-circuit, so the verdict
  carries the full decision trace — and combines decisions with severity
  `Deny > Escalate > Allow`. A guardrail that throws is recorded as `Deny` (fail closed).
* `ToolResultContext`, `ResultDecision` (`PassThrough` / `Redact(contents, reason)` /
  `Block(reason)`) and `ResultVerdict` — the outbound model.
* `ResultGuardrail` (outbound SPI): implement this to inspect what a tool *returns*, after it ran
  and before the agent sees it. Same `name()` / `order()` contract as `Guardrail`.
* `ResultGuardrailChain`: evaluates every outbound guardrail with redactions composing in
  cascade, and combines decisions with severity `Block > Redact > PassThrough`. A guardrail that
  throws, returns null, or returns a `Redact` of the wrong size is recorded as `Block` (fail
  closed).
* `GuardrailToolDecorator` / `GuardedToolCallHandler`: wrap any MCP `SyncToolSpecification` so
  `Deny` and `Escalate` return an `isError` MCP result without executing the tool, and so the
  result is rewritten on `Redact` or replaced with an error on `Block`.
* `ScanBudget(maxNodes, maxDepth)`: how much of an argument structure a scan may walk, defaulting
  to ten thousand nodes and sixty-four levels. It lives here because more than one guardrail walks
  the same arguments in the same invocation, and two scanners giving up at different points would
  truncate the same payload in different places — a difference an operator cannot see and an
  attacker can measure. Bounding node count rather than depth is deliberate: depth is cheap, width
  is what costs.

## Configuration

| Property | Default | Description |
|---|---|---|
| `mcp.guardrails.enabled` | `true` | Global switch. When `false` the starter does not wrap tool handlers. |

## Extending

Expose any bean implementing
`io.github.tikyparkinson.mcpguardrails.core.application.port.out.Guardrail` and the starter adds
it to the inbound chain automatically. There is no default store to replace here — core is
stateless; persistence-backed guardrails document their own pluggable ports in their READMEs.

The outbound SPI is
`io.github.tikyparkinson.mcpguardrails.core.application.port.out.ResultGuardrail`, wired by the
starter the same way: expose a bean and it joins the outbound chain. To drive it yourself, build a
`ResultGuardrailChain` and pass it to `GuardrailToolDecorator.decorate(specification, useCase,
resultUseCase, agentIdResolver, clock)`, or to the six-argument overload if you also supply an
`EscalationResolver`.

With no `ResultGuardrail` registered, the outbound chain returns the same result without
building an inspection view. A custom result use case can report the same behavior through
`isNoOp()`.

Outbound guards receive redactable text from text content and textual embedded resources. They
also receive read-only structured values, metadata, and resource descriptors. Existing structured
map fields retain their names. Additional fields are grouped under `$mcp`, with a numeric suffix
if needed. Each printable blob is decoded once for inspection. Redaction uses the recorded
positions and preserves the other fields of the outgoing result.

Inspection uses an adapter-wide work budget of 10,000 nodes, 64 levels and 1,048,576 UTF-16 code
units. The budget counts work across the result, including structured values, descriptors and each
Base64 input considered for decoding. When projection cannot complete, the handler returns an
MCP tool error if any guardrail applies to the tool. A scoped guardrail can override
`ResultGuardrail.appliesTo(ToolName)` to declare tools it always passes through. If all guardrails
exclude the tool, the handler returns its original result. Nested JSON maps and lists in the
inspection view are immutable copies. The built-in guards block incomplete inspection, including
unsupported structured values and text blobs that cannot be decoded within the per-blob limit.
Binary image and audio payloads remain outside text inspection.

## Agent identity

`AgentIdResolver` turns an MCP exchange into the `AgentId` that every per-agent control keys on —
rate limits, anomaly history, approval quotas. The default reads `clientInfo.name`, falling back to
`unknown`.

**That name is chosen by the client.** An agent that changes it starts again with a clean rate-limit
window and an empty history; the guardrails have no way to tell it is the same caller. Verified, and
stated here rather than left to be discovered:

```
clientInfo.name = "agent-a"   6th call in the window → denied
clientInfo.name = "agent-b"   1st call               → allowed, counter at zero
```

Changing *session* does not reset anything, which is correct: the limits are per agent, not per
connection.

This is the boundary between the identity an agent claims and the identity a deployment can prove,
and closing it is not something a guardrail can do on its own — it needs an authentication layer.
Anything beyond a trusted-client deployment should replace the resolver with one that reads an
authenticated principal:

```java
@Bean
AgentIdResolver agentIdResolver() {
  return exchange -> new AgentId(myAuthContext.subjectOf(exchange));
}
```

The default backs off, and every per-agent control starts keying on something the agent cannot pick.

## License

Apache 2.0 — see the repository [LICENSE](../LICENSE).
