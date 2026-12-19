# Intake and Backlog Refinement

Use this reference when turning a product idea, vague request, bug report, or epic into actionable Agile backlog items.

## Intake Checklist

Capture only what changes delivery decisions:

- Problem: what pain, opportunity, or defect is being addressed.
- User or customer: who receives value or is harmed by the current state.
- Outcome: observable behavior or metric that should change.
- Current evidence: logs, support tickets, analytics, screenshots, examples, or stakeholder notes.
- Scope: what is included in this increment.
- Out-of-scope: what should not be built now.
- Constraints: deadline, compliance, performance, accessibility, compatibility, data, or operational limits.
- Dependencies: teams, APIs, migrations, designs, approvals, environments, or feature flags.
- Risks: uncertainty, blast radius, security, privacy, usability, migration, rollout, or reversibility.

If information is missing but a safe assumption exists, state the assumption and continue. Ask a blocking question only when the answer can materially change the solution.

## User Story Template

Prefer this format:

```text
As a [user/persona],
I want [capability],
so that [outcome/value].
```

For technical or operational work, use:

```text
For [system/team/user],
deliver [technical capability],
so that [operational or product outcome].
```

Good stories are vertical slices. They include UI/API/data/test work needed to create visible value, not only a backend or frontend layer.

## Acceptance Criteria

Use concrete, testable criteria. Prefer Given/When/Then for behavior:

```text
Given [initial state],
When [action/event],
Then [expected observable result].
```

Include:

- Happy path.
- Empty, invalid, boundary, and permission states.
- Error handling and recovery.
- Accessibility, security, performance, or audit requirements when relevant.
- Data persistence, migration, and compatibility expectations.
- Analytics or observability only when useful for the product decision.

Avoid criteria that only say "works correctly", "is user friendly", or "has good performance". Replace them with observable thresholds or examples.

## Splitting Strategies

When a request is too large, split by:

- User journey step.
- Persona or permission group.
- Data source or integration.
- Read-only before write path.
- Manual workflow before automation.
- Single platform before cross-platform.
- Thin happy path before edge cases.
- Feature flag rollout stage.

Avoid splitting only by technical layer unless the layer itself is independently valuable or de-risks the work.

## Definition of Ready

A backlog item is ready when:

- Outcome and user are clear.
- Acceptance criteria are testable.
- Scope and out-of-scope are explicit.
- Dependencies are identified or intentionally deferred.
- Design/API/data contract is sufficient for implementation.
- Risks and validation approach are known.
- The item can fit into a small delivery increment.

If an item is not ready, produce the smallest useful next action: ask for one missing decision, create a spike, split the story, or draft assumptions for review.

## Estimation Guidance

Use estimates only to support planning. Prefer relative sizing such as XS/S/M/L or Fibonacci points when the team uses them. State assumptions and uncertainty.

Consider:

- Complexity and unknowns.
- Touch points and integration count.
- Test burden.
- Migration or rollout risk.
- Review and coordination cost.

Do not infer exact dates from points without team historical data. Do not use estimates to judge individuals.
