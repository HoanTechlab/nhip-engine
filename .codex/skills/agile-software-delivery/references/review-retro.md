# Review, Demo, and Retrospective

Use this reference when preparing sprint review notes, stakeholder updates, retrospectives, or delivery metrics.

## Sprint Review

Focus the review on delivered value and feedback, not a task list.

Demo structure:

```text
Goal: [sprint or increment goal]
User problem: [problem addressed]
Demo path: [steps to show the working increment]
Evidence: [tests, metrics, screenshots, logs, or user feedback]
Open questions: [decisions needed]
Next increment: [likely follow-up]
```

Show working software when possible. If a demo is not possible, show the closest concrete artifact: API response, test result, log, prototype, or decision record.

## Stakeholder Update

Use this concise format:

```text
Status: [on track / at risk / blocked]
Delivered: [observable increment]
Validation: [evidence]
Risk or blocker: [impact and owner]
Next: [next increment or decision]
Ask: [decision/support needed, if any]
```

Avoid hiding uncertainty. State risk early while there is still time to adjust scope.

## Retrospective

Use a lightweight format:

```text
Keep: [practice that helped]
Problem: [friction or failure mode]
Try: [small experiment for next sprint]
Owner: [person or role]
Check: [how success will be known]
```

Good retro actions are specific, small, owned, and testable within one sprint.

## Metrics Guidance

Use metrics to improve the system, not to rank people.

Useful flow metrics:

- Lead time: request to delivered.
- Cycle time: started to delivered.
- Throughput: completed items per period.
- WIP: work in progress.
- Defect escape rate: defects found after release.
- Blocker age: how long blockers stay unresolved.

Interpret metrics with context. A sudden throughput increase can mean smaller stories, reduced quality, or real improvement; inspect before concluding.

## Improvement Backlog

Create process improvements as backlog items when they need follow-up:

```text
Problem: [observed friction]
Hypothesis: [change expected to help]
Experiment: [small process change]
Measure: [signal of improvement]
Timebox: [when to review]
Owner: [responsible role/person]
```

Prefer one or two meaningful experiments per sprint over a long improvement list that never gets done.
