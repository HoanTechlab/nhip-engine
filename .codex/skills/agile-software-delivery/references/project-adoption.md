# Project Adoption

Use this reference when explicitly asked to apply or update the Agile workflow in a repository. Using the global skill for an ordinary software change does not itself request a project scaffold.

## Global Mode

This project keeps its own copy at the following relative path.

```text
.codex/skills/agile-software-delivery
```

The global skill remains separate. Use this project copy to keep the existing decision numbers.

## Project-Specific Mode

Project-specific mode means the repo contains its own clone:

```text
.codex/skills/agile-software-delivery/
docs/agile/
```

Use this when a project needs local task tracking, architecture notes, branch policy, or project-specific modifications to the Agile workflow.

## Adoption Trigger

When the user says something like:

- "ap dung skill Agile cho repo nay"
- "clone skill Agile vao project nay"
- "thiet lap Agile workflow rieng cho project nay"
- "quan ly task, kien truc, thay doi theo branch cho repo nay"

then inspect the repository and apply this workflow.

## Preflight

Before writing files:

1. Confirm the target path is the intended repository.
2. Inspect `git status --short` if the repo uses git.
3. Preserve existing project customization. An explicit request to update the workflow authorizes relevant edits; compare differences and merge within that scope instead of asking again for every file. Ask only when conflicting local intent cannot be inferred.
4. If the working tree is dirty, preserve user changes and avoid branch switching unless the user asks.
5. Use the existing `integration/p0.2` working directory for Nhip Engine, including workflow updates.

If git is unavailable, still create the project files and note that branch governance cannot be enforced by git.

## Recommended Command

From any shell with the global skill installed:

```bash
.codex/skills/agile-software-delivery/scripts/apply_to_project.sh <repo-path>
```

From the project root

```bash
.codex/skills/agile-software-delivery/scripts/apply_to_project.sh .
```

The script creates missing skill files and project documents, including when the skill directory already exists. Existing documents and customized skill files are preserved. Differing skill files are reported individually; extra project-local files are retained. It does not switch, create, or merge Git branches.

To inspect a repo without changing it:

```bash
.codex/skills/agile-software-delivery/scripts/apply_to_project.sh --check <repo-path>
```

Check mode returns `0` when all expected files exist and skill files match the invoked source copy, or `1` for missing/differing files. Both modes return a nonzero status on invalid paths or I/O errors; invalid command usage returns `2`. The script rejects symlink destinations and file/directory conflicts before writing. For a project reached through a symlink, pass the intended real repository directory.

For updates, invoke the project script so it compares against the global source. Run `--check`, apply to restore missing files, then inspect reported differences. When an update was requested, merge the relevant changes while preserving local rules. Differences can be intentional; report them rather than claiming the copies are identical. Updating the global skill alone does not update clones in other repos.

## Project Files Created

The project scaffold is:

```text
.codex/skills/agile-software-delivery/
docs/agile/tasks/backlog.md
docs/agile/tasks/current.md
docs/agile/architecture/overview.md
docs/agile/architecture/decisions/0078-project-agile-workflow.md
docs/agile/changes/branch-register.md
docs/agile/workflow/branch-policy.md
```

Use these files as living project memory:

- `tasks/backlog.md`: product backlog, story status, priority, acceptance criteria.
- `tasks/current.md`: current sprint or active WIP.
- `architecture/overview.md`: system context, key modules, integration points, constraints.
- `architecture/decisions/*.md`: ADR-style decisions with context, decision, consequences.
- `changes/branch-register.md`: branch-level change tracking and validation evidence.
- `workflow/branch-policy.md`: branch naming, commit expectations, review and merge rules.

## Branch Management

Follow the [project branch policy](../../../../docs/agile/workflow/branch-policy.md). Develop directly on `integration/p0.2`. Create a release branch from the approved commit only when the owner confirms the release to `main`.

For each change, record the relevant details.

- Commit identifier.
- Linked task or story.
- Scope and out-of-scope.
- Architecture impact.
- Files or modules changed.
- Tests and validation.
- Open risks.
- Merge or rollback notes.

Use separate commits for unrelated work on the shared development branch.

## Task Management

Each task should include:

```text
ID:
Title:
Role owner: PM / BA / Backend / Frontend / QC
Status: Backlog / Ready / In progress / Review / Done / Blocked
Outcome:
Scope:
Out of scope:
Acceptance criteria:
Implementation notes:
Validation:
Branch:
Risks:
```

Move a task to `current.md` only when it is ready enough to implement.

## Architecture Management

Update architecture docs when work changes:

- Module boundaries.
- API contracts.
- Database schema or migration strategy.
- Background jobs or integration behavior.
- Security, permission, tenant, or data ownership rules.
- Deployment, observability, performance, or rollback assumptions.

For meaningful decisions, create an ADR under `docs/agile/architecture/decisions/`.

## Done for Project Adoption

Project adoption is done when:

- The skill is cloned into `.codex/skills/agile-software-delivery`.
- `docs/agile` scaffold exists without overwriting user files.
- Branch policy is present.
- Backlog/current task files are present.
- Architecture overview and first decision record are present.
- The final response states whether git branch setup was done, skipped, or blocked.
- Expected skill files are present, and differing local files are reviewed or explicitly reported as preserved customization.

When maintaining the adoption helper, run `python3 -B scripts/test_apply_to_project.py` from the skill directory. Tests use temporary repositories and do not modify user projects.
