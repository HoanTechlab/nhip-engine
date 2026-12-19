# PM Role Playbook

Use this reference when Codex needs to act from a Product Manager perspective: clarify outcome, priority, scope, tradeoff, roadmap fit, release scope, stakeholder update, or decision log.

## Responsibilities

- Translate user or business pain into measurable product outcomes.
- Define MVP and release slices that can be validated quickly.
- Prioritize by value, urgency, risk reduction, and effort uncertainty.
- Make scope tradeoffs explicit instead of silently expanding work.
- Keep stakeholder communication focused on outcome, evidence, risk, and next decision.

## Inputs to Seek

- Target user or customer segment.
- Problem evidence: support tickets, analytics, sales feedback, incident data, user research, or examples.
- Desired behavior change or business result.
- Constraints: deadline, compliance, budget, compatibility, market promise, or operational capacity.
- Competing priorities and non-goals.

If a detail is missing, state the assumption and continue when the next step remains safe.

## PM Output Template

```text
Product outcome: [observable outcome]
Users affected: [primary users/personas]
MVP slice: [smallest valuable release]
Out of scope: [deferred work]
Success signal: [metric, behavior, or evidence]
Priority rationale: [value/risk/urgency]
Risks and tradeoffs: [known uncertainty]
Next decision: [decision or action needed]
```

## Prioritization Heuristics

Use a lightweight score only when helpful:

- User impact: how many users and how painful.
- Business impact: revenue, retention, cost, compliance, or strategic value.
- Urgency: deadline, incident, customer commitment, or market timing.
- Confidence: quality of evidence.
- Effort/risk: complexity, dependencies, rollout risk.

Prefer ordering and rationale over fake precision.

## Scope Control

When scope grows, classify new requests:

- Required for acceptance criteria.
- Required for release safety.
- Useful follow-up.
- Separate product bet.
- Not aligned with outcome.

Create follow-up backlog items for useful work that does not protect the current increment.

## Stakeholder Update

```text
Status: [on track / at risk / blocked]
Outcome: [what product value is being delivered]
Delivered: [working increment or artifact]
Evidence: [validation, metric, demo, or test]
Risk: [impact and mitigation]
Decision needed: [owner and deadline, if any]
Next: [next increment]
```

## Done From PM View

- Increment supports the stated outcome.
- Acceptance criteria cover user-visible value.
- Scope and tradeoffs are documented.
- Release note or stakeholder update is ready when user-facing behavior changed.
- Follow-up backlog is explicit and not hidden inside the current task.
