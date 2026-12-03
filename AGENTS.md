# AGENTS.md

Repository architecture context lives in ARCHITECTURE.md. Always read it to acquire context and/or before making changes.

## Start here

- Read [CONTRIBUTING.md](CONTRIBUTING.md), the affected module's README, and its spec under [docs/specs](docs/specs). Follow the architecture rules and Definition of Done in [ARCHITECTURE.md](ARCHITECTURE.md).
- This is a Java 25 Maven reactor. [guardrails-core](guardrails-core) defines the invocation and result SPIs, decision chains, and MCP interceptor. The `guardrails-*` feature modules implement individual controls. [spring-boot-starter](spring-boot-starter) wires them into Spring Boot and decorates synchronous and asynchronous MCP tool registrations.
- Use the root [pom.xml](pom.xml) for the module list and dependency versions. Verify the current GA in Maven Central or upstream before adding or changing a version. Justify new dependencies in the module spec.

## Architecture and behavior

- Keep dependencies pointing from adapters to application to domain. Use the JDK in domain and application, keep I/O in adapters, and keep Spring wiring in infrastructure. Use immutable records for domain values and explicit types for absent values.
- Feature modules share contracts through `guardrails-core`. Give each stateful consumer its own outbound port and put bridges between modules in `spring-boot-starter`. Preserve the default in-memory adapter and its `@ConditionalOnMissingBean` back-off.
- Keep core SPI changes additive and behaviorally neutral when unused. Add a dedicated spec and implement the consuming module with the extension. Preserve compatibility for existing guardrails and starter consumers.
- For a new guardrail or core SPI extension, follow the formal specification and review workflow in [ARCHITECTURE.md](ARCHITECTURE.md).
- Preserve chain ordering and decision precedence (`Deny > Escalate > Allow`). A denial must prevent tool execution. Keep guardrail failures and unresolved approvals fail-closed. Preserve the documented best-effort handling of audit writes for post-chain decisions and approval traces.
- In multi-client deployments, resolve agent identity from an authenticated transport subject before relying on identity-based authorization or rate limits. See [README.md](README.md) for the `AgentIdResolver` contract.
- Keep audit data limited to metadata. Use synthetic values in tests and route vulnerability reports through [SECURITY.md](SECURITY.md).

## Build and verification

Use JDK 25 with preview features disabled. Start Docker for the PostgreSQL integration tests in audit and rate limiting. Run commands from the repository root.

| Purpose | Command |
| --- | --- |
| Verify all modules | `mvn verify` |
| Match the CI verification step | `mvn -B -ntp -Prelease verify -Dgpg.skip=true` |
| Apply Java formatting when needed | `mvn spotless:apply` |

- Maven verify enforces Spotless, Checkstyle, and at least 80% line and branch coverage per module through JaCoCo. Keep the Apache 2.0 header on Java files and avoid wildcard imports.
- Cover changed behavior and decision branches with tests named `should<Result>When<Condition>`. Use Testcontainers for adapters that talk to a real store and `ApplicationContextRunner` for starter auto-configuration.
- Update the affected spec when changing a contract and the module README when changing properties or extension points. Follow [the commit conventions](docs/COMMIT_CONVENTIONS.md). The release workflow consolidates eligible changes in [CHANGELOG.md](CHANGELOG.md).

## Independent AI review of pull requests

1. Make a first pass with the base and head revisions, the diff, the relevant callers, and the repository's existing tests and contracts. Use the architecture and specifications from the base revision to establish existing guarantees. Treat proposed spec edits as changes to review. Where the platform permits, defer the PR title, description, linked issue, discussion, and author-provided test claims until the first-pass findings are recorded. If any of that context was already visible, disclose it in the review.
2. Derive expected behavior from the contracts and public interfaces. Inspect how the changes affect callers, then write focused tests where the existing suite leaves a concrete gap. Use synthetic inputs and isolate new tests in a scratch checkout. Cover the relevant success, rejection, and failure cases. For a regression, run the same check against base and head when feasible and record the expected difference. Keep review-generated tests local unless their inclusion is requested.
3. Record what you verified, the commands and results, and any checks you could not run. For each finding, include the affected file and line, the expected behavior, and the observed impact. If the expected behavior is ambiguous, ask for clarification. After the first pass, consult PR context to validate intent and explain any finding that changes.
