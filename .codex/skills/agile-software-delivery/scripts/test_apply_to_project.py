#!/usr/bin/env python3
"""Behavioral checks for adoption; all writes stay in temporary repositories."""

import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SKILL = Path(__file__).resolve().parents[1]
SCRIPT = SKILL / "scripts/apply_to_project.sh"
CLONE = Path(".codex/skills/agile-software-delivery")
DOCS = [
    "tasks/backlog.md",
    "tasks/current.md",
    "architecture/overview.md",
    "architecture/decisions/0078-project-agile-workflow.md",
    "changes/branch-register.md",
    "workflow/branch-policy.md",
]


def snapshot(root):
    result = {}
    for path in sorted(root.rglob("*")):
        name = str(path.relative_to(root))
        if path.is_symlink():
            result[name] = ("symlink", os.readlink(path))
        elif path.is_file():
            result[name] = (
                "file", path.stat().st_mode & 0o777,
                hashlib.sha256(path.read_bytes()).hexdigest(),
            )
        else:
            result[name] = ("directory",)
    return result


class AdoptionTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="agile-adoption-test-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.repo = self.root / "repo with spaces"
        self.repo.mkdir()

    def run_script(self, *options, expected=0, target=None):
        result = subprocess.run(
            ["bash", str(SCRIPT), *options, str(target or self.repo)],
            capture_output=True, text=True, timeout=15,
        )
        self.assertEqual(result.returncode, expected, result.stdout + result.stderr)
        return result

    def test_fresh_apply_and_idempotent_rerun(self):
        self.run_script()
        for doc in DOCS:
            self.assertTrue((self.repo / "docs/agile" / doc).is_file())
        for path in SKILL.rglob("*"):
            if path.is_file() and "__pycache__" not in path.parts and path.suffix != ".pyc":
                copy = self.repo / CLONE / path.relative_to(SKILL)
                self.assertEqual(copy.read_bytes(), path.read_bytes())
        self.assertTrue(os.access(self.repo / CLONE / "scripts/apply_to_project.sh", os.X_OK))
        before = snapshot(self.repo)
        self.run_script()
        self.run_script("--check")
        self.assertEqual(snapshot(self.repo), before)

    def test_check_empty_repo_writes_nothing(self):
        before = snapshot(self.repo)
        self.run_script("--check", expected=1)
        self.assertEqual(snapshot(self.repo), before)

    def test_restore_missing_file_without_replacing_customization(self):
        self.run_script()
        missing = self.repo / CLONE / "references/frontend.md"
        missing.unlink()
        custom = self.repo / CLONE / "references/qc.md"
        custom.write_text("# Project-specific QC rules\n")
        backlog = self.repo / "docs/agile/tasks/backlog.md"
        backlog.write_text("# User backlog\nKeep this task.\n")
        extra = self.repo / CLONE / "references/local.md"
        extra.write_text("# Local conventions\n")
        before = snapshot(self.repo)
        check = self.run_script("--check", expected=1)
        self.assertIn(str(missing), check.stdout)
        self.assertIn(str(custom), check.stdout)
        self.assertEqual(snapshot(self.repo), before)
        applied = self.run_script()
        self.assertIn(str(custom), applied.stdout)
        self.assertEqual(missing.read_bytes(), (SKILL / "references/frontend.md").read_bytes())
        after = snapshot(self.repo)
        after.pop(str(missing.relative_to(self.repo)))
        self.assertEqual(after, before)
        self.run_script("--check", expected=1)

    @unittest.skipUnless(shutil.which("git"), "git is unavailable")
    def test_dirty_worktree_and_branch_are_preserved(self):
        subprocess.run(["git", "init", "--quiet", str(self.repo)], check=True)
        user_file = self.repo / "existing.txt"
        user_file.write_text("Uncommitted user work\n")
        git_before = snapshot(self.repo / ".git")
        result = self.run_script()
        self.assertEqual(snapshot(self.repo / ".git"), git_before)
        self.assertEqual(user_file.read_text(), "Uncommitted user work\n")
        self.assertIn("integration/p0.2", result.stdout)
        self.assertNotIn("chore/agile-project-setup", result.stdout)
        policy = (self.repo / "docs/agile/workflow/branch-policy.md").read_text()
        self.assertIn("`integration/p0.2`", policy)
        self.assertIn("xác nhận", policy)
        self.assertIn("`main`", policy)

    def test_path_conflicts_fail_before_writes(self):
        for conflict in [".codex", "docs", "docs/agile/tasks/backlog.md"]:
            with self.subTest(conflict=conflict):
                repo = self.root / ("conflict-" + conflict.replace("/", "-"))
                repo.mkdir()
                path = repo / conflict
                path.parent.mkdir(parents=True, exist_ok=True)
                if conflict.endswith(".md"):
                    path.mkdir()
                else:
                    path.write_text("Existing user file\n")
                before = snapshot(repo)
                self.run_script(target=repo, expected=1)
                self.assertEqual(snapshot(repo), before)

    def test_symlink_destinations_are_preserved(self):
        for dangling in [False, True]:
            with self.subTest(dangling=dangling):
                repo = self.root / ("symlink-" + str(dangling))
                repo.mkdir()
                external = self.root / ("external-" + str(dangling))
                if not dangling:
                    external.mkdir()
                (repo / ".codex").symlink_to(external, target_is_directory=True)
                before = snapshot(self.root)
                self.run_script(target=repo, expected=1)
                self.assertEqual(snapshot(self.root), before)

    def test_invalid_target_and_usage(self):
        self.run_script(target=self.root / "missing", expected=1)
        result = subprocess.run(["bash", str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)


if __name__ == "__main__":
    unittest.main(verbosity=2)
