# Quality and Release

Use this reference for test strategy, code review, Definition of Done, or a release decision. Routine validation notes for a small change can use the main skill without loading this reference.

## Definition of Done

Adapt this checklist to the repository and risk level:

- Acceptance criteria are satisfied.
- Relevant automated tests pass.
- Manual validation is completed when automation is insufficient.
- Code follows existing patterns and ownership boundaries.
- Error states, permissions, and edge cases are handled.
- Accessibility, security, privacy, and performance concerns are addressed when relevant.
- Data migrations are reversible or have a recovery plan.
- Observability, logs, or metrics are added only where useful.
- Documentation, comments, changelog, or release notes are updated if user-facing behavior changed.
- Rollout and rollback path are known for risky changes.

Report skipped checks when they leave a material gap. Omit checklist items that do not apply to the change.

## Test Strategy

Choose the narrowest tests that provide confidence:

- Unit tests for deterministic logic and edge cases.
- Component tests for UI behavior and state transitions.
- Integration tests for API, database, queues, auth, or external contracts.
- End-to-end tests for critical user journeys.
- Manual checks for visual, exploratory, hardware, or third-party scenarios automation cannot cover.

Start with failing or focused tests when fixing a bug. Add regression coverage for bugs with meaningful recurrence risk.

For reversible copy, style, or similarly low-impact edits, use direct inspection or a relevant visual check when that is sufficient. Do not add tests that merely repeat the implementation. Once relevant checks pass, broaden or repeat them only for a new change, a failure, or an unresolved risk.

## Review Checklist

Before considering code ready for review:

- Diff is limited to the story scope.
- Naming and abstractions match local conventions.
- No unrelated refactors or formatting churn.
- Error handling is explicit and testable.
- Security-sensitive paths do not leak secrets or broaden access.
- Feature flags, migrations, and compatibility are handled when needed.
- Tests fail for the old behavior or otherwise prove the new behavior.

When reviewing someone else's code, lead with defects, risks, and missing tests. Keep style comments secondary unless they affect maintainability.

## Release Checklist

Before recommending release, confirm that critical acceptance criteria are validated, regression scope matches the changed areas, P0/P1 defects are fixed or explicitly accepted by the appropriate owner, and evidence and material limitations are recorded. Risky changes also need a rollback or mitigation path.

For releasable changes, capture:

- Version, branch, commit, or build artifact.
- Included stories or fixes.
- Configuration, flags, migrations, or environment changes.
- Validation performed and results.
- Known limitations.
- Rollout sequence.
- Rollback or mitigation plan.
- Owner for monitoring after release.

## Release Note Template

```text
Summary: [one sentence user-facing change]
Impact: [who/what changes]
Validation: [tests or checks]
Rollout: [flag, phased rollout, or immediate]
Rollback: [how to revert or mitigate]
Known risks: [residual risk or none]
```

## Final Answer Expectations for Codex

When Codex implemented code, include:

- What changed.
- Files changed with concise references.
- Tests or checks run.
- Anything not run and why.
- Residual risks or follow-up items.

Do not claim release readiness if validation did not cover the acceptance criteria.
