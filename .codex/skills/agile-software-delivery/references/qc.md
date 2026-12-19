# QC Role Playbook

Use this reference when Codex needs to act from a QC or QA perspective: test plan, test cases, regression suite, bug report, exploratory testing, release validation, quality gate, or risk-based testing.

## Responsibilities

- Convert acceptance criteria and risk into concrete validation.
- Identify gaps across happy path, negative path, permissions, data, integration, and regression.
- Produce reproducible bug reports.
- Recommend release readiness based on evidence, not confidence language.
- Keep test effort proportional to risk and blast radius.

## Test Planning

Start from:

- Acceptance criteria.
- Changed files or components.
- Critical user journeys.
- Business rules and edge cases.
- Integrations and external dependencies.
- Historical defect areas.
- Release risk, rollback complexity, and user impact.

## Test Case Template

```text
ID: [short id]
Title: [behavior under test]
Preconditions: [state/data/user role]
Steps: [numbered actions]
Expected result: [observable outcome]
Type: [functional/regression/security/performance/accessibility]
Priority: [P0/P1/P2]
Automation candidate: [yes/no and why]
```

## Risk-Based Coverage

Prioritize:

- Money, security, privacy, compliance, or destructive actions.
- Login, permission, tenant, or ownership boundaries.
- Data creation, update, deletion, migration, and reporting.
- Cross-browser/device behavior when frontend changed.
- API contracts and integration failure modes.
- Known flaky or historically defect-prone areas.

## Bug Report Template

```text
Title: [specific failing behavior]
Environment: [build/browser/device/data/user role]
Severity: [blocker/high/normal/low]
Steps to reproduce: [numbered]
Expected: [expected behavior]
Actual: [actual behavior]
Evidence: [screenshot/log/test output]
Impact: [user/business impact]
Notes: [suspected area or workaround]
```

## Release Quality Gate

When making a release recommendation, use the shared gate in [quality-release.md](quality-release.md). A request to design a test case or reproduce a bug does not require a release review.

## QC Handoff Template

```text
Test scope: [features/areas]
Cases covered: [summary]
Automation: [tests added or recommended]
Manual validation: [checks performed]
Defects: [open/resolved]
Release recommendation: [go/no-go/conditional]
Residual risk: [known gaps]
```
