# Spec — guardrails-core async escalation SPI

`EscalationResolver.resolveAsync(context, verdict)` is an additive extension of the existing
synchronous resolver. The default method returns an empty optional to preserve custom resolvers
that implement only `resolve`. The async MCP adapter starts legacy waits on a dedicated executor
with 20 worker slots per tool and no queue. Saturation rejects the invocation before tool execution.

An asynchronous implementation returns a `PendingDecision<EscalationOutcome>`. Its completion
stage contains the decision, and its cancellation callback releases any pending admission.
Implementations admit or reject before returning the pending decision and start their timeout
when admitted, without waiting on the transport or scheduling the admission behind blocking work.
Decision mappings retain cancellation through the extension. A missing outcome or an exception
rejects the tool invocation.

The in-memory approval channel is the first consumer. The synchronous MCP adapter still calls
`resolve` and keeps the existing behavior.

After an approval, the adapter hands off the tool to a separate bounded executor with 20 slots
per tool and no queue. This keeps tool startup and synchronous result filtering off the thread
that completed the approval. Unavailable execution capacity returns an MCP error before invoking
the delegate. Rejected decisions return directly without scheduling tool work.
