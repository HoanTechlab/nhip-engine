# Sprint and Execution Workflow

Use this reference when planning or executing implementation work in a sprint, Kanban flow, or Codex coding session.

## Sprint Planning

For each selected item, produce:

- Goal: the user or business outcome for the increment.
- Slice: the smallest demonstrable change.
- Tasks: investigation, implementation, tests, docs, migration, release work.
- Validation: exact checks that prove acceptance criteria are met.
- Dependencies: owners, contracts, environments, approvals.
- Risks: what could block delivery and the mitigation.

Keep the sprint goal stable. If urgent work appears, make the tradeoff explicit: add it by removing or deferring other work.

## Codex Execution Loop

Use this loop for code work:

1. Inspect repository structure, relevant files, tests, and existing patterns.
2. Restate the target increment and assumptions.
3. Make a short implementation plan when the change has meaningful risk.
4. Edit the smallest coherent set of files.
5. Run focused tests first, then broader validation when risk warrants it.
6. Compare result against acceptance criteria and Definition of Done.
7. Report changed files, validation, and remaining risks.

If the codebase differs from the initial assumption, let the repository pattern win unless the user explicitly asks for a new architecture.

## WIP and Flow Rules

- Prefer finishing one story or task before starting another.
- Keep in-progress work visible with short status updates.
- Convert blockers into concrete next actions: inspect, reproduce, ask, spike, defer, or split.
- When a task expands, identify whether it is necessary for the current acceptance criteria. If not, create a follow-up item.
- If validation fails, fix the cause or report the exact failure and the narrowest next step.

## Daily Update Template

Use concise status when asked:

```text
Yesterday/Done: [completed increment or validation]
Today/Next: [specific next task]
Blocked/Risk: [blocker, owner, next action]
Confidence: [high/medium/low and why]
```

For Codex final answers, translate this into plain delivery notes rather than ceremony-heavy language.

## Handling Bugs During Sprint

Classify quickly:

- Blocking: prevents release or core workflow; swarm or replace planned work.
- High: affects important workflow; fix in sprint if capacity allows.
- Normal: backlog unless tied to current acceptance criteria.
- Low: backlog or close if not worth maintaining.

For each bug, capture reproduction steps, expected behavior, actual behavior, environment, suspected area, and validation after fix.

## Spike Guidance

Use a spike when uncertainty blocks estimation or design. Timebox it and define output:

- Decision made.
- Risk reduced.
- Prototype or proof of concept.
- Recommendation with tradeoffs.
- Follow-up story with acceptance criteria.

A spike is not done just because time elapsed; it needs a decision or learning artifact.
