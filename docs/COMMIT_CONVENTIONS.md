# Commit Conventions

This project follows [Conventional Commits 1.0.0](https://www.conventionalcommits.org/en/v1.0.0/).
Every commit message must have this shape:

```
<type>(<scope>): <short imperative summary>

[optional body: what and why, wrapped at 72 chars]

[optional footer(s): BREAKING CHANGE:, Fixes #123, Co-authored-by: ...]
```

## Types

| Type | Use for | Appears in CHANGELOG as |
|---|---|---|
| `feat` | New functionality (new guardrail, new port, new property) | Added |
| `fix` | Bug fixes | Fixed |
| `deps` | Dependency version bumps (must be verified GA — ARCHITECTURE.md §2) | Dependencies |
| `test` | Adding or improving tests only | — |
| `docs` | README, specs, javadoc, this file | — |
| `refactor` | Code change that neither fixes a bug nor adds a feature | Changed |
| `perf` | Performance improvement | Changed |
| `build` | Build system: poms, plugins, profiles | — |
| `ci` | GitHub Actions workflows | — |
| `chore` | Anything else that doesn't touch src or docs | — |

## Scopes

Use the module name without the `guardrails-` prefix, or a cross-cutting scope:

`core` · `audit` · `authz` · `injection-guard` · `ratelimit` · `starter` · `parent` · `release`

Examples:

```
feat(authz): support ESCALATE as default effect
fix(audit): map timestamptz to OffsetDateTime in JDBC adapter
deps(parent): bump Testcontainers BOM to 2.0.6 (GA verified)
test(core): cover Guardrail.order() default contract
ci(release): sign artifacts with GPG best practices
docs(ratelimit): document window-boundary burst trade-off
```

## Rules

1. **Summary in English, imperative mood, ≤ 72 chars**, no trailing period.
2. **One logical change per commit.** If the summary needs "and", split the commit.
3. **Breaking changes**: add `!` after the scope (`feat(core)!: ...`) **and** a
   `BREAKING CHANGE:` footer explaining the migration. These require a major version bump
   once we reach 1.0.0.
4. **`deps` commits** must state in the body that the version was verified as latest GA on
   Maven Central (project rule, ARCHITECTURE.md §2).
5. Reference issues in the footer (`Fixes #123`), not in the summary.
<!-- coderabbit-ai-generated:v1 -->

<!-- coderabbit-ai-generated-section:v1:324b2166f2a0cecc8d63aec46d908f3c9e49211573427c8c136f3f78d42f1f25 -->

6. [CHANGELOG.md](../CHANGELOG.md) is consolidated at release time. After PR CI finishes,
   the Changelog workflow uses the current open PR into `main`. For a release from this
   repository's `develop` branch, it adds missing `feat`/`fix`/`deps`/`refactor`/`perf`
   entries under `[Unreleased]` and keeps manual entries. Without the environment secret,
   the job fails and posts a ready-to-paste block for the maintainer to commit.

### Enable automatic changelog commits

1. If the old `CHANGELOG_BOT_TOKEN` was configured, revoke it and remove it from any
   repository or organization Actions secrets available to this repository. Review the
   token's activity if it was used by the old workflow.
2. Deploy the workflow to `develop` (the default branch) and `main`. Create the
   `release-changelog` GitHub Actions environment. Under deployment branches and tags,
   choose selected branches and tags and add only a **branch** rule for `develop`,
   the protected branch that supplies the workflow. Do this before adding any secret.
3. To enable automatic commits, add a fresh `RELEASE_CHANGELOG_TOKEN` **environment secret**
   there only. Use a credential limited to this repository's contents and authorized
   to update `develop` under its ruleset. The commit is created through GitHub's API
   as the token owner. Keep the secret unset to use the manual fallback.
4. On the next release PR, verify that the workflow runs after PR CI and that the
   expected comment or commit appears. GitHub rejects an automatic update if
   `develop` has moved past the commit inspected by the workflow.

<!-- /coderabbit-ai-generated:v1 -->

## Releases

Releases are cut by tagging `vMAJOR.MINOR.PATCH` (SemVer). The release workflow sets the Maven
version from the tag and publishes to Maven Central. Before tagging: move the `[Unreleased]`
section of the changelog to the new version with the release date.
