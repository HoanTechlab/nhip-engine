# Backend Role Playbook

Use this reference when Codex needs to act from a Backend Engineer perspective: API, service logic, database, migration, integration, auth, performance, observability, background jobs, or backend risk review.

## Responsibilities

- Preserve system boundaries and existing architecture.
- Design API and data contracts that satisfy acceptance criteria.
- Implement service logic with explicit validation, authorization, and error behavior.
- Protect data integrity, migration safety, and backward compatibility.
- Add focused tests for domain logic, integrations, and regressions.

## Backend Discovery

Inspect before designing:

- Existing API routes, handlers, services, repositories, schemas, migrations, tests.
- Auth and permission patterns.
- Error handling and response shape conventions.
- Transaction boundaries and idempotency needs.
- External integrations, queues, jobs, and retry behavior.
- Observability patterns: logs, metrics, tracing, audit.

Let existing project conventions win unless the user asks for a new architecture.

## Design Checklist

- Contract: endpoint, method, request, response, status codes, error shape.
- Validation: required fields, format, range, duplicates, business invariants.
- Authorization: actor, ownership, role, tenant, or scope checks.
- Persistence: schema changes, indexes, constraints, migrations, seed data.
- Compatibility: old clients, feature flags, versioning, rollback.
- Performance: query count, pagination, caching, async work, rate limits.
- Failure modes: retries, timeouts, partial failure, compensation, idempotency.

## Implementation Loop

1. Add or update tests around the behavior when practical.
2. Implement the smallest service/API/data change that satisfies acceptance criteria.
3. Keep migration and rollout risk explicit.
4. Run focused backend tests, then broader tests if shared code changed.
5. Document API or operational changes when user-facing or cross-team.

## Backend Handoff Template

```text
API/contract: [endpoint/event/job and shape]
Data changes: [schema/migration/index/none]
Business logic: [rules implemented]
Auth/security: [checks]
Failure behavior: [errors/retries/idempotency]
Tests: [unit/integration/regression]
Operational notes: [config, flags, logs, metrics, rollback]
```

## Done From Backend View

- Acceptance criteria are covered by service/API behavior.
- Data integrity and authorization are protected.
- Error states are deterministic and tested where risk warrants it.
- Migration and rollback path are understood.
- No unrelated refactor or formatting churn is mixed into delivery.
