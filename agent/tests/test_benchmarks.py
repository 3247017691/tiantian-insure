"""Ticket 12: reproducible benchmark CLI output schema and reproducibility.

The benchmark script is exercised at its outer seam (CLI -> JSON + Markdown).
Aggregation benchmarks use the real H2 helper; HTTP benchmarks are exercised
against a tiny loopback stub gateway so the test stays fast and deterministic.
"""

import json
import math
import os
import subprocess
import sys
import tempfile
import threading
import time
import unittest
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import urlparse

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts" / "benchmarks.py"

REQUIRED_ROW_KEYS = {"mode", "group", "name", "case", "metric", "value", "unit", "note"}


def run_benchmark(args, timeout=180):
    env = dict(os.environ, PYTHONUTF8="1")
    for key in ("STACK", "TT_REDIS", "TT_POSTGRES", "SPRING_PROFILES_ACTIVE"):
        env.pop(key, None)
    return subprocess.run(
        [sys.executable, str(SCRIPT), *args],
        cwd=ROOT,
        env=env,
        capture_output=True,
        text=True,
        encoding="utf-8",
        timeout=timeout,
    )


def load_json(path):
    return json.loads(Path(path).read_text(encoding="utf-8"))


def assert_schema(testcase, payload):
    testcase.assertEqual(payload["schema_version"], 1)
    testcase.assertIsInstance(payload["generated_at"], str)
    datetime.fromisoformat(payload["generated_at"].replace("Z", "+00:00"))
    testcase.assertTrue(payload["note"])
    testcase.assertTrue(payload["conditions"]["local_single_machine"])
    env = payload["environment"]
    testcase.assertIn(env["mode"], {"local", "middleware", "full"})
    testcase.assertTrue(env["date"])
    testcase.assertTrue(env["os"])
    testcase.assertTrue(env["python"])
    testcase.assertTrue(env["order_backend"])
    testcase.assertTrue(env["faq_cache_backend"])
    rows = payload["benchmarks"]
    testcase.assertIsInstance(rows, list)
    testcase.assertTrue(rows)
    for row in rows:
        testcase.assertEqual(set(row), REQUIRED_ROW_KEYS, row)
        testcase.assertEqual(row["mode"], env["mode"], row)
        testcase.assertIsInstance(row["group"], str)
        testcase.assertIsInstance(row["name"], str)
        testcase.assertIsInstance(row["case"], str)
        testcase.assertIn(row["metric"], {"P50", "P95", "平均"})
        testcase.assertIsInstance(row["value"], (int, float))
        testcase.assertTrue(math.isfinite(row["value"]))
        testcase.assertGreaterEqual(row["value"], 0)
        testcase.assertTrue(row["unit"] in {"ms", "x"})
        testcase.assertIsInstance(row["note"], str)
    for group in {row["group"] for row in rows}:
        group_rows = [row for row in rows if row["group"] == group]
        by_name = {}
        for row in group_rows:
            by_name.setdefault(row["name"], {})[row["metric"]] = row["value"]
        for name, metrics in by_name.items():
            if "P50" in metrics and "P95" in metrics:
                testcase.assertGreaterEqual(
                    metrics["P95"], metrics["P50"], f"{group}/{name} P95<P50"
                )


def assert_no_personal_paths(testcase, *texts):
    leaks = (
        "C:" + "\\" + "Users",
        "C:" + "/" + "Users",
        "C:" + "\\" + "Temp",
        "C:" + "/" + "Temp",
        "tti" + "-wt",
        chr(0x8c22) + chr(0x6668),
        "sf" + "bx",
        "it" + "heima",
    )
    for text in texts:
        for leak in leaks:
            testcase.assertNotIn(leak, text)


class StubGateway:
    """Minimal gateway stub for POST/GET /api/orders and POST /api/chat."""

    def __init__(self, *, always_cache_hit=False):
        self.always_cache_hit = always_cache_hit
        self.cache = set()
        self.orders = {}
        self.lock = threading.Lock()
        self.order_counter = 0
        gateway = self

        class Handler(BaseHTTPRequestHandler):
            protocol_version = "HTTP/1.1"

            def log_message(self, *args):
                return

            def _json(self, status, payload):
                body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def _read_json(self):
                length = int(self.headers.get("Content-Length", "0") or 0)
                raw = self.rfile.read(length) if length else b"{}"
                return json.loads(raw.decode("utf-8"))

            def do_GET(self):
                path = urlparse(self.path).path
                if path == "/api/orders":
                    visitor = self.headers.get("X-Visitor", "")
                    with gateway.lock:
                        rows = [
                            {"id": oid, "state": "PENDING" if time.monotonic() - created > 0.001 else "QUEUED"}
                            for (vid, oid), created in gateway.orders.items()
                            if vid == visitor
                        ]
                    self._json(200, list(reversed(rows)))
                    return
                self._json(404, {"message": "not found"})

            def do_POST(self):
                path = urlparse(self.path).path
                if path == "/api/orders":
                    payload = self._read_json()
                    visitor = self.headers.get("X-Visitor", "")
                    with gateway.lock:
                        gateway.order_counter += 1
                        oid = f"order-{gateway.order_counter:04d}"
                        gateway.orders[(visitor, oid)] = time.monotonic()
                    time.sleep(0.0005)
                    self._json(
                        202,
                        {"id": oid, "title": payload.get("product", ""), "state": "QUEUED"},
                    )
                    return
                if path == "/api/chat":
                    payload = self._read_json()
                    text = str(payload.get("text", ""))
                    with gateway.lock:
                        seen = text in gateway.cache
                        if not seen:
                            gateway.cache.add(text)
                    if gateway.always_cache_hit:
                        seen = True
                        hit = True
                    else:
                        hit = seen
                    if not hit:
                        time.sleep(0.002)
                    self._json(
                        200,
                        {
                            "route": "knowledge",
                            "answer": f"stub answer for {text}",
                            "sources": ["stub-terms.md#条款"],
                            "strategy": "DIRECT",
                            "cache_hit": hit,
                        },
                    )
                    return
                self._json(404, {"message": "not found"})

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)

    @property
    def url(self):
        host, port = self.server.server_address[:2]
        return f"http://{host}:{port}"

    def __enter__(self):
        self.thread.start()
        return self

    def __exit__(self, *args):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join(timeout=5)


class BenchmarkCliTest(unittest.TestCase):
    def test_cli_help_describes_reproducible_modes_and_outputs(self):
        completed = run_benchmark(["--help"])
        self.assertEqual(completed.returncode, 0, completed.stderr)
        output = completed.stdout
        for option in (
            "--full",
            "--middleware",
            "--merge-inputs",
            "--no-start",
            "--output-json",
            "--output-md",
            "--iterations",
            "--dataset",
            "--aggregate-only",
            "--http-only",
            "--faq-questions",
            "--faq-hit-repeats",
        ):
            self.assertIn(option, output)

    def test_aggregate_benchmark_cli_schema_and_reproducibility(self):
        with tempfile.TemporaryDirectory() as tmp:
            tmp = Path(tmp)
            outputs = []
            for run in (1, 2):
                json_path = tmp / f"bench-{run}.json"
                md_path = tmp / f"bench-{run}.md"
                completed = run_benchmark(
                    [
                        "--aggregate-only",
                        "--dataset",
                        "600",
                        "--aggregate-iterations",
                        "3",
                        "--aggregate-warmup",
                        "1",
                        "--output-json",
                        str(json_path),
                        "--output-md",
                        str(md_path),
                    ]
                )
                self.assertEqual(
                    completed.returncode,
                    0,
                    f"stdout={completed.stdout}\nstderr={completed.stderr}",
                )
                payload = load_json(json_path)
                assert_schema(self, payload)
                md = md_path.read_text(encoding="utf-8")
                assert_no_personal_paths(self, json_path.read_text(encoding="utf-8"), md)
                self.assertIn("P50", md)
                self.assertIn("P95", md)
                self.assertIn("600", md)
                self.assertIn("scripts/benchmarks.py", md)
                self.assertEqual(payload["conditions"]["aggregate_dataset_rows"], 600)
                self.assertEqual(payload["conditions"]["aggregate_iterations"], 3)
                groups = {row["group"] for row in payload["benchmarks"]}
                self.assertEqual(len(groups), 1)
                group = next(iter(groups))
                self.assertIn("聚合", group)
                names = {row["name"] for row in payload["benchmarks"]}
                self.assertTrue(any("实时聚合" in name for name in names))
                self.assertTrue(any("日汇总" in name for name in names))
                details = payload["details"]["aggregate"]
                self.assertEqual(details["dataset"]["rows"], 600)
                self.assertEqual(details["dataset"]["days"], 7)
                self.assertGreater(details["dataset"]["pv_day"], 0)
                self.assertGreaterEqual(details["dataset"]["uv_day"], 1)
                for key in ("detail_day_ms", "daily_day_ms", "detail_week_ms", "daily_week_ms"):
                    self.assertEqual(len(details[key]["samples"]), 3)
                    self.assertTrue(math.isfinite(details[key]["p50"]))
                outputs.append(payload)
            # Reproducibility: deterministic dataset summary and identical row schema/labels.
            self.assertEqual(
                outputs[0]["details"]["aggregate"]["dataset"],
                outputs[1]["details"]["aggregate"]["dataset"],
            )
            self.assertEqual(
                [(r["group"], r["name"], r["metric"], r["unit"]) for r in outputs[0]["benchmarks"]],
                [(r["group"], r["name"], r["metric"], r["unit"]) for r in outputs[1]["benchmarks"]],
            )
            self.assertEqual(outputs[0]["conditions"], outputs[1]["conditions"])

    def test_http_benchmarks_against_stub_gateway_emit_order_and_faq_rows(self):
        with tempfile.TemporaryDirectory() as tmp, StubGateway() as stub:
            tmp = Path(tmp)
            json_path = tmp / "http.json"
            md_path = tmp / "http.md"
            completed = run_benchmark(
                [
                    "--http-only",
                    "--no-start",
                    "--url",
                    stub.url,
                    "--iterations",
                    "4",
                    "--order-warmup",
                    "1",
                    "--faq-questions",
                    "2",
                    "--faq-hit-repeats",
                    "2",
                    "--output-json",
                    str(json_path),
                    "--output-md",
                    str(md_path),
                ]
            )
            self.assertEqual(
                completed.returncode,
                0,
                f"stdout={completed.stdout}\nstderr={completed.stderr}",
            )
            payload = load_json(json_path)
            assert_schema(self, payload)
            md = md_path.read_text(encoding="utf-8")
            assert_no_personal_paths(self, json_path.read_text(encoding="utf-8"), md)
            groups = {row["group"] for row in payload["benchmarks"]}
            self.assertEqual(len(groups), 2)
            order_group = next(group for group in groups if "投保" in group)
            faq_group = next(group for group in groups if "FAQ" in group)
            order_rows = [r for r in payload["benchmarks"] if r["group"] == order_group]
            faq_rows = [r for r in payload["benchmarks"] if r["group"] == faq_group]
            self.assertTrue(any("同步入库" in r["name"] for r in order_rows))
            self.assertTrue(any("异步受理" in r["name"] for r in order_rows))
            self.assertEqual({r["metric"] for r in order_rows}, {"P50", "P95"})
            self.assertTrue(any("未命中" in r["name"] for r in faq_rows))
            self.assertTrue(any("命中" in r["name"] for r in faq_rows))
            self.assertTrue(any(r["unit"] == "x" for r in faq_rows))
            details = payload["details"]
            self.assertEqual(details["order"]["iterations"], 4)
            self.assertEqual(len(details["order"]["submit_ms"]["samples"]), 4)
            self.assertEqual(len(details["order"]["accept_total_ms"]["samples"]), 4)
            self.assertEqual(details["faq"]["questions_count"], 2)
            self.assertEqual(details["faq"]["hit_repeats"], 2)
            self.assertEqual(len(details["faq"]["miss_ms"]["samples"]), 2)
            self.assertEqual(len(details["faq"]["hit_ms"]["samples"]), 4)
            self.assertTrue(all(sample["miss_cache_hit"] is False for sample in details["faq"]["samples"]))
            self.assertTrue(all(sample["hit_all_cache_hit"] is True for sample in details["faq"]["samples"]))
            self.assertIn("投保", md)
            self.assertIn("FAQ", md)

    def test_http_benchmark_rejects_warm_cache_for_miss_measurement(self):
        with tempfile.TemporaryDirectory() as tmp, StubGateway(always_cache_hit=True) as stub:
            tmp = Path(tmp)
            completed = run_benchmark(
                [
                    "--http-only",
                    "--no-start",
                    "--url",
                    stub.url,
                    "--iterations",
                    "1",
                    "--order-warmup",
                    "0",
                    "--faq-questions",
                    "1",
                    "--faq-hit-repeats",
                    "1",
                    "--output-json",
                    str(tmp / "out.json"),
                    "--output-md",
                    str(tmp / "out.md"),
                ]
            )
            self.assertNotEqual(completed.returncode, 0)
            combined = completed.stdout + completed.stderr
            self.assertIn("缓存", combined)
            self.assertFalse((tmp / "out.json").exists())


if __name__ == "__main__":
    unittest.main()
