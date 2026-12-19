"""Structured Markdown chunking behavior tests (no optional full-profile deps)."""

import re
import sys
import unittest
from pathlib import Path

AGENT = Path(__file__).resolve().parents[1]
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))

from chunking import MAX_CHARS, OVERLAP_CHARS, chunk_markdown  # noqa: E402


def body_after_context(chunk):
    return chunk["body"].split("\n\n", 1)[1]


class ChunkMarkdownTest(unittest.TestCase):
    def test_heading_hierarchy_sources_and_metadata(self):
        text = """# 晴湾演示条款

## 产品概述
这是产品概述段落，介绍演示产品的基本信息。

## 方案与费率
方案基础年费率为 0.0010，投保金额为 1000 至 500000 元。

### 方案与费率表
| 方案 | 费率 | 等待期 |
| --- | --- | --- |
| demo-basic | 0.0010 | 30 |

## 责任免除
1. 投保人故意行为导致的事故。
2. 等待期内因疾病产生的费用。
"""
        chunks = chunk_markdown(text, "harbor-terms.md", product="harbor")

        self.assertEqual(
            [c["source"] for c in chunks],
            [
                "harbor-terms.md#产品概述",
                "harbor-terms.md#方案与费率",
                "harbor-terms.md#方案与费率/方案与费率表",
                "harbor-terms.md#责任免除",
            ],
        )
        for chunk in chunks:
            self.assertEqual(chunk["document"], "harbor-terms.md")
            self.assertEqual(chunk["product"], "harbor")
            self.assertIn(chunk["section"], {
                "产品概述", "方案与费率", "方案与费率/方案与费率表", "责任免除"
            })
            self.assertIn("# 晴湾演示条款", chunk["body"])
        table_chunk = chunks[2]
        self.assertEqual(table_chunk["table"], "方案与费率表")
        self.assertIn("| demo-basic | 0.0010 | 30 |", table_chunk["body"])
        self.assertEqual(chunks[0]["table"], "")
        # Exclusion list items remain in the same chunk, intact.
        self.assertIn("1. 投保人故意行为导致的事故。", chunks[3]["body"])
        self.assertIn("2. 等待期内因疾病产生的费用。", chunks[3]["body"])

    def test_table_rows_are_intact_and_header_repeats_when_split(self):
        rows = [
            f"| plan-{i:02d} | 方案说明{i:02d} | {1000 + i * 100} | 30 |"
            for i in range(1, 19)
        ]
        text = (
            "# 演示条款\n\n## 方案参数表\n"
            "| 方案 | 说明 | 保额 | 等待期 |\n"
            "| --- | --- | --- | --- |\n"
            + "\n".join(rows)
            + "\n"
        )
        chunks = chunk_markdown(text, "demo.md", max_chars=220, overlap=40)

        self.assertGreater(len(chunks), 1)
        self.assertEqual(len({c["source"] for c in chunks}), len(chunks))
        self.assertEqual(chunks[0]["source"], "demo.md#方案参数表")
        self.assertEqual(chunks[1]["source"], "demo.md#方案参数表#2")
        for chunk in chunks:
            self.assertEqual(chunk["table"], "方案参数表")
            lines = [ln for ln in chunk["body"].splitlines() if ln.startswith("|")]
            self.assertIn("| 方案 | 说明 | 保额 | 等待期 |", lines)
            self.assertIn("| --- | --- | --- | --- |", lines)
            # Every table line in a chunk is a complete original table line.
            original_lines = set(rows) | {
                "| 方案 | 说明 | 保额 | 等待期 |",
                "| --- | --- | --- | --- |",
            }
            for line in lines:
                self.assertIn(line, original_lines)
            # Rows are never cut in half.
            for row in rows:
                if row in chunk["body"]:
                    self.assertIn(row, lines)
        found_rows = [row for chunk in chunks for row in rows if row in chunk["body"]]
        self.assertEqual(found_rows, rows)

    def test_exclusion_list_items_never_split(self):
        items = [
            f"{i}. 第{i}项责任免除条款：在演示情形{i}下不承担保险责任，条款完整保留。"
            for i in range(1, 13)
        ]
        text = (
            "# 演示条款\n\n## 责任免除\n"
            "下列情形不承担给付责任：\n\n"
            + "\n".join(items)
            + "\n"
        )
        chunks = chunk_markdown(text, "demo.md", max_chars=180, overlap=30)

        self.assertGreater(len(chunks), 1)
        self.assertTrue(all(c["source"].startswith("demo.md#责任免除") for c in chunks))
        for item in items:
            containing = [c for c in chunks if item in c["body"]]
            self.assertEqual(len(containing), 1, item)
            line = item
            self.assertTrue(any(line in c["body"].splitlines() for c in chunks))
        # A chunk must not contain a truncated fragment of another list item.
        item_markers = re.compile(r"^\d+\. ")
        for chunk in chunks:
            for line in chunk["body"].splitlines():
                if item_markers.match(line):
                    self.assertIn(line, items)

    def test_prose_overlap_is_bounded_and_repeated(self):
        sentences = [
            f"演示条款第{i}句说明保险责任的计算口径和适用条件。"
            for i in range(1, 15)
        ]
        text = "# 演示条款\n\n## 说明\n" + "".join(sentences) + "\n"
        chunks = chunk_markdown(text, "demo.md", max_chars=180, overlap=36)

        self.assertGreater(len(chunks), 1)
        for chunk in chunks:
            self.assertLessEqual(len(chunk["body"]), 180)
        content_chunks = [body_after_context(c) for c in chunks]
        for prev, nxt in zip(content_chunks, content_chunks[1:]):
            parts = [
                part.strip()
                for part in re.split(r"(?<=[。！？；])", prev.strip())
                if part.strip()
            ]
            last_sentence = parts[-1]
            self.assertIn(last_sentence, nxt)
            self.assertLessEqual(len(last_sentence), 36)

    def test_defaults_are_sane(self):
        self.assertTrue(300 <= MAX_CHARS <= 900)
        self.assertTrue(0 <= OVERLAP_CHARS < MAX_CHARS)


if __name__ == "__main__":
    unittest.main()
