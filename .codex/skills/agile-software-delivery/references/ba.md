# BA Role Playbook

Use this reference when Codex needs to act from a Business Analyst perspective: analyze requirements, business rules, user stories, acceptance criteria, process flows, data rules, edge cases, and clarification needs.

## Responsibilities

- Convert product intent into unambiguous requirements.
- Identify actors, workflows, business rules, data rules, exceptions, and permissions.
- Write testable user stories and acceptance criteria.
- Surface contradictions, missing decisions, and dependency gaps.
- Keep requirement language implementation-neutral until technical design is needed.

## Requirement Discovery

Capture:

- Actors and permissions.
- Triggering event or user action.
- Current workflow and target workflow.
- Inputs, outputs, and data ownership.
- Business rules and validations.
- Exceptions, alternate paths, and error states.
- Reporting, audit, compliance, or retention requirements.
- Integration contracts and dependency owners.

## User Story and AC

Use [intake-and-backlog.md](intake-and-backlog.md) when story templates, acceptance-criteria structure, or the Definition of Ready are needed. Keep those shared definitions there; do not load it again when the current task already has usable requirements.

## Clarifying Question Rules

Ask only questions that change implementation or validation. Group them by decision:

- Scope decision.
- Business rule decision.
- Data decision.
- Permission/security decision.
- UX copy or workflow decision.
- Release or migration decision.

When possible, propose a default assumption:

```text
Assumption: [reasonable default].
Impact if wrong: [what changes].
```

## BA Output Template

```text
Requirement summary: [plain business behavior]
Actors: [roles/users]
Main flow: [numbered workflow]
Business rules: [rules]
Data rules: [fields, validation, ownership]
Acceptance criteria: [Given/When/Then]
Open questions: [decision + recommended default]
Out of scope: [deferred behavior]
```

## Definition of Ready From BA View

Apply the shared Definition of Ready in [intake-and-backlog.md](intake-and-backlog.md). From the BA perspective, resolve contradictory rules and make assumptions visible so implementation and QC do not depend on hidden intent.
