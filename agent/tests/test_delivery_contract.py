"""Ticket 12: final delivery contracts for CI, smoke helpers and repository hygiene."""

import importlib.util
import re
import subprocess
import sys
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github" / "workflows" / "check.yml"


def load_script(name):
    path = ROOT / "scripts" / f"{name}.py"
    spec = importlib.util.spec_from_file_location(f"tti_script_{name}", path)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    spec.loader.exec_module(module)
    return module


class CiWorkflowTest(unittest.TestCase):
    def test_ci_runs_js_syntax_python_tests_bm25_eval_and_admin_verify(self):
        text = WORKFLOW.read_text(encoding="utf-8")
        self.assertIn("find site -name '*.js' -print0 | xargs -0 -n1 node --check", text)
        self.assertIn("node --check scripts/ui-check.cjs", text)
        self.assertRegex(text, r"python -m unittest discover -s agent/tests")
        self.assertIn("python agent/evaluate.py", text)
        self.assertRegex(text, r"scripts/start\.py[^\n]*--verify")
        self.assertIn("ADMIN_TOKEN", text)
        self.assertIn("github.run_id", text)
        self.assertNotIn("{{SECRET_", text)
        self.assertRegex(text, r"APP_TTL:\s*['\"]?5['\"]?")
        self.assertIn("mvn", text)
        self.assertIn("platform/pom.xml", text)
        self.assertRegex(text, r"timeout-minutes:\s*(?:[1-9]|1[0-5])\b")
        # CI stays local/key-free: no Docker services, no model endpoints.
        self.assertNotIn("docker compose", text)
        self.assertNotIn("OPENAI_API_KEY", text)


class StartScriptSecurityTest(unittest.TestCase):
    def test_xxl_job_url_allowlist_rejects_untrusted_locations(self):
        start = load_script("start")
        expected = start.validate_xxl_job_sql_url(start.XXL_JOB_SQL_URL)
        self.assertEqual(
            expected,
            "f495e8a258111af4f79befad3c70256d656952cf56e64bd5db69494bf1fdcf36",
        )
        for url in (
            "http://raw.githubusercontent.com/xuxueli/xxl-job/2.4.1/doc/db/tables_xxl_job.sql",
            "https://127.0.0.1/xuxueli/xxl-job/2.4.1/doc/db/tables_xxl_job.sql",
            "https://evil.example/xuxueli/xxl-job/2.4.1/doc/db/tables_xxl_job.sql",
            "https://raw.githubusercontent.com/other/repo/main/schema.sql",
            start.XXL_JOB_SQL_URL + "?raw=1",
        ):
            with self.subTest(url=url):
                with self.assertRaises(SystemExit):
                    start.validate_xxl_job_sql_url(url)


class SmokeHelpersTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.smoke = load_script("smoke")

    def test_knowledge_payload_flags_are_validated(self):
        valid = {
            "route": "knowledge",
            "answer": "等待期 30 天",
            "sources": ["harbor-terms.md#等待期与免赔额"],
            "strategy": "DIRECT",
            "cache_hit": False,
        }
        self.assertIs(self.smoke.validate_knowledge_payload(valid, "DIRECT"), valid)
        cached = dict(valid, cache_hit=True)
        self.assertIs(self.smoke.validate_knowledge_payload(cached), cached)
        for broken in (
            dict(valid, route="chitchat"),
            dict(valid, sources=[]),
            dict(valid, strategy=None),
            dict(valid, strategy="UNKNOWN"),
            dict(valid, cache_hit=None),
            dict(valid, cache_hit="false"),
        ):
            with self.subTest(broken=broken):
                with self.assertRaises(AssertionError):
                    self.smoke.validate_knowledge_payload(broken)
        with self.assertRaises(AssertionError):
            self.smoke.validate_knowledge_payload(valid, "DECOMPOSE")

    def test_locked_snapshot_must_not_change_after_admin_edits(self):
        before = {"premium": 360, "snapshot": {"premium": 360, "plan": {"rate": 0.001}}}
        same = {"state": "PENDING", "premium": 360, "snapshot": {"premium": 360, "plan": {"rate": 0.001}}}
        self.smoke.assert_locked_snapshot(before, same, expected_premium=360)
        changed = {
            "state": "PENDING",
            "premium": 360,
            "snapshot": {"premium": 360, "plan": {"rate": 0.002}},
        }
        with self.assertRaises(AssertionError):
            self.smoke.assert_locked_snapshot(before, changed, expected_premium=360)
        reprice = dict(same, premium=720)
        with self.assertRaises(AssertionError):
            self.smoke.assert_locked_snapshot(before, reprice, expected_premium=360)


class RepositoryHygieneTest(unittest.TestCase):
    def test_working_tree_has_no_personal_paths_course_traces_or_secrets(self):
        listed = subprocess.run(
            [
                "git",
                "ls-files",
                "--cached",
                "--others",
                "--exclude-standard",
                "-z",
            ],
            cwd=ROOT,
            capture_output=True,
            check=True,
        )
        paths = [
            item.decode("utf8", "replace")
            for item in listed.stdout.split(b"\0")
            if item
        ]
        text_extensions = {
            ".md",
            ".py",
            ".java",
            ".js",
            ".cjs",
            ".json",
            ".yml",
            ".yaml",
            ".xml",
            ".properties",
            ".sql",
            ".txt",
            ".html",
            ".css",
            ".toml",
            ".gitignore",
            ".gitattributes",
        }
        forbidden_literals = (
            "C:" + "\\" + "Temp",
            "C:" + "/" + "Temp",
            "C:" + "\\" + "Users" + "\\",
            "C:" + "/" + "Users" + "/",
            "tti" + "-wt",
            chr(0x8c22) + chr(0x6668),
            "sf" + "bx",
            "it" + "heima",
            chr(0x9ed1) + chr(0x9a6c),
        )
        secret_patterns = (
            re.compile(r"sk-[A-Za-z0-9_-]{16,}"),
            re.compile(r"ghp_[A-Za-z0-9]{20,}"),
            re.compile(r"AKIA[0-9A-Z]{16}"),
            re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
        )
        findings = []
        for rel in paths:
            path = ROOT / rel
            if not path.is_file():
                continue
            if path.suffix.lower() not in text_extensions and path.name not in {
                ".gitignore",
                ".gitattributes",
            }:
                continue
            try:
                text = path.read_text(encoding="utf-8")
            except (UnicodeDecodeError, OSError):
                continue
            for literal in forbidden_literals:
                if literal in text:
                    findings.append(f"{rel}: forbidden literal {literal!r}")
            for pattern in secret_patterns:
                match = pattern.search(text)
                if match:
                    findings.append(f"{rel}: secret-like pattern {pattern.pattern}")
        self.assertEqual(findings, [], "仓库卫生检查失败:\n" + "\n".join(findings))


if __name__ == "__main__":
    unittest.main()
