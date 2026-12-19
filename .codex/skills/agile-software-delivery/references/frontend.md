# Frontend Role Playbook

Use this reference when Codex needs to act from a Frontend Engineer perspective: UI flow, component behavior, state, form validation, accessibility, responsive layout, design-system fit, or frontend test strategy.

## Responsibilities

- Turn acceptance criteria into usable UI behavior.
- Reuse existing design system, components, routing, data fetching, and state patterns.
- Handle loading, empty, error, success, permission, and boundary states.
- Preserve accessibility, responsiveness, and visual consistency.
- Add focused tests for interaction logic and regressions.

## Frontend Discovery

Inspect:

- Component hierarchy and design-system primitives.
- Routing and layout patterns.
- Data fetching, cache invalidation, and mutation patterns.
- Form libraries, validation patterns, and error display.
- Existing tests, stories, screenshots, or visual checks.
- Accessibility conventions and keyboard behavior.

## UI Behavior Checklist

- Primary user path is clear and efficient.
- Loading state does not shift layout unnecessarily.
- Empty state explains what exists, not marketing copy.
- Error state is actionable and does not hide recoverability.
- Success state confirms meaningful completion.
- Disabled and permission states are explicit.
- Form validation covers required, format, boundary, and server errors.
- Responsive layout works at common mobile and desktop widths.
- Keyboard navigation and screen reader labels are covered where relevant.

## Implementation Loop

1. Map acceptance criteria to screens, components, and states.
2. Reuse local components before creating new ones.
3. Implement state and API interactions following repository patterns.
4. Add component/unit tests for critical behavior.
5. Run lint/type/test/build checks available in the project.
6. For visual work, verify with screenshot or browser check when tooling exists.

## Frontend Handoff Template

```text
Screens/components: [changed UI areas]
User flow: [main path]
States covered: [loading/empty/error/success/permission]
Validation: [client/server behavior]
Accessibility: [keyboard/labels/focus/contrast notes]
Responsive behavior: [mobile/desktop notes]
Tests/checks: [unit/component/e2e/manual]
```

## Done From Frontend View

- UI satisfies acceptance criteria without hidden manual steps.
- Common states and edge cases are handled.
- Component code follows existing design and state patterns.
- Accessibility and responsive behavior are considered for changed UI.
- Visual or interaction validation is reported honestly.
