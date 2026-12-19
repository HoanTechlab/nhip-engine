#!/usr/bin/env bash
set -euo pipefail

usage() {
  printf 'Usage: %s [--check] <repo-path>\n' "$0"
  printf 'Apply: create missing files and report differing skill files without replacing them.\n'
  printf 'Check: read only; exit 1 when files are missing or skill files differ.\n'
}

check_only=false
case "${1:-}" in
  -h|--help) usage; exit 0 ;;
  --check) check_only=true; shift ;;
esac
if [ "${1:-}" = -- ]; then shift; fi

if [ "$#" -ne 1 ]; then
  usage >&2
  exit 2
fi

target=$1
if [ ! -d "$target" ]; then
  printf 'Target directory not found: %s\n' "$target" >&2
  exit 1
fi

script_dir=$(CDPATH= cd -P -- "$(dirname -- "$0")" && pwd)
skill_dir=$(CDPATH= cd -P -- "$script_dir/.." && pwd)
skill_name=$(basename "$skill_dir")

target_abs=$(CDPATH= cd -P -- "$target" && pwd)
project_skill_dir="$target_abs/.codex/skills/$skill_name"
agile_dir="$target_abs/docs/agile"

created=0
missing=0
different=0

# Check every destination before writing, including dangling symlinks and
# directories where a regular file is expected.
check_destination() {
  local destination=$1 relative component current
  local -a components
  relative=${destination#"$target_abs"/}
  current=$target_abs
  IFS=/ read -r -a components <<< "$relative"
  for component in "${components[@]}"; do
    current="$current/$component"
    if [ -L "$current" ]; then
      printf 'Refusing symlink destination; choose a regular project path: %s\n' "$current" >&2
      exit 1
    fi
    if [ "$current" != "$destination" ] && [ -e "$current" ] && [ ! -d "$current" ]; then
      printf 'Expected a directory: %s\n' "$current" >&2
      exit 1
    fi
  done
  if [ -e "$destination" ] && [ ! -f "$destination" ]; then
    printf 'Expected a regular file: %s\n' "$destination" >&2
    exit 1
  fi
}

if [ ! -f "$skill_dir/SKILL.md" ]; then
  printf 'Source skill is missing SKILL.md: %s\n' "$skill_dir" >&2
  exit 1
fi

mapfile -d '' -t skill_files < <(find "$skill_dir" -type f ! -name '*.pyc' ! -path '*/__pycache__/*' -print0)
for source_file in "${skill_files[@]}"; do
  check_destination "$project_skill_dir/${source_file#"$skill_dir"/}"
done
for relative_doc in tasks/backlog.md tasks/current.md architecture/overview.md architecture/decisions/0078-project-agile-workflow.md changes/branch-register.md workflow/branch-policy.md; do
  check_destination "$agile_dir/$relative_doc"
done

for source_file in "${skill_files[@]}"; do
  destination="$project_skill_dir/${source_file#"$skill_dir"/}"
  if [ -f "$destination" ]; then
    if ! cmp -s -- "$source_file" "$destination"; then
      printf 'Skill differs (preserved): %s\n' "$destination"
      different=$((different + 1))
    fi
  elif "$check_only"; then
    printf 'Missing skill file: %s\n' "$destination"
    missing=$((missing + 1))
  else
    mkdir -p -- "$(dirname -- "$destination")"
    cp -pn -- "$source_file" "$destination"
    printf 'Added skill file: %s\n' "$destination"
    created=$((created + 1))
  fi
done

create_file() {
  local file=$1 content=$2
  if [ -f "$file" ]; then
    return
  fi
  if "$check_only"; then
    printf 'Missing project document: %s\n' "$file"
    missing=$((missing + 1))
    return
  fi
  mkdir -p -- "$(dirname -- "$file")"
  (set -o noclobber; printf '%s\n' "$content" > "$file")
  printf 'Created: %s\n' "$file"
  created=$((created + 1))
}

create_file "$agile_dir/tasks/backlog.md" '# Backlog

| ID | Title | Role owner | Priority | Status | Branch | Notes |
| --- | --- | --- | --- | --- | --- | --- |

## Task Template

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
```'

create_file "$agile_dir/tasks/current.md" '# Current Work

Use this file for the active sprint or current WIP.

## Active Items

| ID | Title | Owner role | Branch | Status | Validation |
| --- | --- | --- | --- | --- | --- |

## Blockers

| Item | Blocker | Owner | Next action |
| --- | --- | --- | --- |'

create_file "$agile_dir/architecture/overview.md" '# Architecture Overview

## System Context

- Purpose:
- Primary users:
- Main entry points:

## Key Modules

| Module | Responsibility | Owner/Notes |
| --- | --- | --- |

## Data and Integrations

- Data stores:
- External services:
- Background jobs:

## Constraints

- Security:
- Performance:
- Compatibility:
- Deployment:

## Current Risks

-'

create_file "$agile_dir/architecture/decisions/0078-project-agile-workflow.md" '# ADR 0078 · Project Agile Workflow

## Status

Accepted

## Context

This repository uses a project-local Agile workflow so task intent, architecture decisions, and branch-level changes remain versioned with the code.

## Decision

Maintain task tracking under `docs/agile/tasks`, architecture notes under `docs/agile/architecture`, and branch change records under `docs/agile/changes`.

## Consequences

- Work should be linked to a task and branch.
- Architecture-impacting changes should update the architecture notes or add an ADR.
- Release and review notes should include validation evidence.'

create_file "$agile_dir/changes/branch-register.md" '# Branch Register

| Branch | Task | Scope | Architecture impact | Validation | Status |
| --- | --- | --- | --- | --- | --- |

## Branch Entry Template

```text
Branch:
Task:
Scope:
Out of scope:
Architecture impact:
Files/modules changed:
Validation:
Risks:
Merge notes:
Rollback notes:
```'

create_file "$agile_dir/workflow/branch-policy.md" '# Branch Policy

## Naming

Use:

```text
feature/<task-id>-short-name
fix/<task-id>-short-name
chore/<task-id>-short-name
spike/<task-id>-short-name
```

## Rules

- Keep one coherent task or story per branch.
- Link every branch to a task in `docs/agile/tasks`.
- Record branch scope and validation in `docs/agile/changes/branch-register.md`.
- Update architecture docs when module boundaries, contracts, data, deployment, or operational assumptions change.
- Do not merge without acceptance criteria and validation evidence.
- Split follow-up work instead of expanding branch scope silently.'

if "$check_only"; then
  printf 'Check complete: %s missing files, %s differing skill files. No files written.\n' "$missing" "$different"
  if [ "$missing" -ne 0 ] || [ "$different" -ne 0 ]; then exit 1; fi
  exit 0
fi

printf 'Project Agile scaffold ready at: %s\n' "$agile_dir"
printf 'Added %s files; preserved %s differing skill files.\n' "$created" "$different"
if [ "$different" -ne 0 ]; then
  printf 'Review the reported skill differences against %s before claiming the project copy is synchronized.\n' "$skill_dir"
fi

if git -C "$target_abs" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
  branch=$(git -C "$target_abs" branch --show-current 2>/dev/null || true)
  printf 'Git repository detected. Current branch: %s\n' "${branch:-unknown}"
  printf 'Recommended setup branch: chore/agile-project-setup\n'
else
  printf 'No git repository detected. Branch policy files were created, but git branch governance was not applied.\n'
fi
