"""OCR trigger, sidecar fallback, and scanned-PDF source marker tests."""

import sys
import tempfile
import unittest
from pathlib import Path

AGENT = Path(__file__).resolve().parents[1]
ROOT = AGENT.parent
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))

from chunking import (  # noqa: E402
    chunk_pdf_pages,
    extract_pdf_pages,
    format_sidecar,
    load_corpus,
    parse_sidecar,
)

KNOWLEDGE = AGENT / "knowledge"
PDF = KNOWLEDGE / "rider-scan.pdf"
SIDECAR = KNOWLEDGE / "rider-scan.ocr.txt"


class FakePixmap:
    def tobytes(self, fmt="png"):
        return b"fake-image-" + fmt.encode()


class FakePage:
    def __init__(self, text):
        self._text = text
        self.pixmap_calls = 0

    def get_text(self):
        return self._text

    def get_pixmap(self, dpi=144):
        self.pixmap_calls += 1
        return FakePixmap()


class FakeDocument:
    def __init__(self, pages):
        self.pages = [FakePage(text) for text in pages]
        self.closed = False

    def __iter__(self):
        return iter(self.pages)

    def close(self):
        self.closed = True


class FakeOCR:
    def __init__(self, outputs):
        self.outputs = list(outputs)
        self.calls = 0
        self.images = []

    def __call__(self, image):
        self.images.append(image)
        index = min(self.calls, len(self.outputs) - 1)
        self.calls += 1

        class Result:
            txts = self.outputs[index]

        return Result()


class OCRPipelineTest(unittest.TestCase):
    def test_short_page_triggers_ocr_and_keeps_source_markers(self):
        long_text = (
            "晴湾住院医疗险特定药品补充条款\n"
            "一、长期有效条款\n"
            "这里是超过三十个字符的普通文本内容，用于验证已有文本层页面不会触发 OCR 识别流程。\n"
        )
        short_text = "   "
        ocr_output = (
            "晴湾住院医疗险特定药品补充条款",
            "二、特定药品费用",
            "特定药品费用按 80% 比例报销，等待期 30 天。",
        )
        fake_ocr = FakeOCR([ocr_output])
        document = FakeDocument([long_text, short_text])
        with tempfile.TemporaryDirectory() as tmp:
            sidecar = Path(tmp) / "rider-scan.ocr.txt"
            pages = extract_pdf_pages(
                Path(tmp) / "rider-scan.pdf",
                pdf_factory=lambda: document,
                ocr_factory=lambda: fake_ocr,
                sidecar=sidecar,
            )
            self.assertTrue(document.closed)
        self.assertEqual(fake_ocr.calls, 1)
        self.assertEqual(fake_ocr.images, [b"fake-image-png"])
        self.assertEqual(pages[0][0], 1)
        self.assertIn("这里", pages[0][1])
        self.assertEqual(pages[1][0], 2)
        self.assertIn("特定药品费用按 80% 比例报销", pages[1][1])

        chunks = chunk_pdf_pages(pages, "rider-scan.pdf", product="harbor")
        sources = [c["source"] for c in chunks]
        self.assertIn("rider-scan.pdf#第1页/长期有效条款", sources)
        self.assertIn("rider-scan.pdf#第2页/特定药品费用", sources)
        page2 = [c for c in chunks if c["source"] == "rider-scan.pdf#第2页/特定药品费用"][0]
        self.assertEqual(page2["page"], 2)
        self.assertEqual(page2["document"], "rider-scan.pdf")
        self.assertEqual(page2["product"], "harbor")
        self.assertIn("特定药品费用按 80% 比例报销，等待期 30 天。", page2["body"])
        self.assertIn("# 晴湾住院医疗险特定药品补充条款", page2["body"])

    def test_missing_ocr_falls_back_to_sidecar(self):
        sidecar_text = format_sidecar(
            [
                (1, "晴湾住院医疗险特定药品补充条款\n一、特定药品费用\n按 80% 报销。"),
                (2, "晴湾住院医疗险特定药品补充条款\n二、责任免除补充\n1. 等待期内费用不承担。"),
            ]
        )
        self.assertEqual(parse_sidecar(sidecar_text)[0][0], 1)
        with tempfile.TemporaryDirectory() as tmp:
            sidecar = Path(tmp) / "rider-scan.ocr.txt"
            sidecar.write_text(sidecar_text, encoding="utf-8")
            document = FakeDocument(["", ""])

            def unavailable():
                return None

            # ocr_factory returning None is treated as unavailable; sidecar must be used.
            pages = extract_pdf_pages(
                Path(tmp) / "rider-scan.pdf",
                pdf_factory=lambda: document,
                ocr_factory=unavailable,
                sidecar=sidecar,
            )
        self.assertEqual([p[0] for p in pages], [1, 2])
        self.assertIn("按 80% 报销", pages[0][1])
        chunks = chunk_pdf_pages(pages, "rider-scan.pdf", product="harbor")
        self.assertIn("rider-scan.pdf#第1页/特定药品费用", [c["source"] for c in chunks])
        self.assertIn("rider-scan.pdf#第2页/责任免除补充", [c["source"] for c in chunks])

    def test_sidecar_roundtrip_and_committed_scanned_pdf(self):
        self.assertTrue(PDF.is_file(), "generated scanned PDF missing")
        self.assertTrue(SIDECAR.is_file(), "committed OCR sidecar missing")
        sidecar_pages = parse_sidecar(SIDECAR.read_text(encoding="utf-8"))
        self.assertGreaterEqual(len(sidecar_pages), 2)
        self.assertIn("特定药品", SIDECAR.read_text(encoding="utf-8"))
        chunks = [c for c in load_corpus(KNOWLEDGE) if c["document"] == "rider-scan.pdf"]
        sources = [c["source"] for c in chunks]
        self.assertIn("rider-scan.pdf#第1页/特定药品费用保险金", sources)
        self.assertIn("rider-scan.pdf#第2页/责任免除补充", sources)
        self.assertTrue(all(c["document"] == "rider-scan.pdf" for c in chunks))
        self.assertTrue(all(c["product"] == "harbor" for c in chunks))
        self.assertTrue(all(c["page"] in (1, 2) for c in chunks))

    def test_pdf_without_full_dependencies_uses_sidecar(self):
        from unittest import mock

        with mock.patch.dict(sys.modules, {"pymupdf": None, "rapidocr": None}):
            pages = extract_pdf_pages(PDF)
        self.assertGreaterEqual(len(pages), 2)
        self.assertIn("特定药品", pages[0][1])
        self.assertIn("责任免除补充", pages[1][1])

    def test_real_rapidocr_extracts_committed_pdf(self):
        try:
            import pymupdf  # noqa: F401
            import rapidocr  # noqa: F401
        except Exception as exc:
            self.skipTest(f"full OCR dependencies unavailable: {exc}")
        if not PDF.is_file():
            self.skipTest("scanned PDF not generated yet")

        import pymupdf

        with pymupdf.open(PDF) as pdf:
            self.assertGreaterEqual(len(pdf), 2)
            for page in pdf:
                self.assertEqual(page.get_text().strip(), "")
                self.assertTrue(page.get_images())

        real_pages = extract_pdf_pages(PDF)
        real_chunks = chunk_pdf_pages(real_pages, "rider-scan.pdf", product="harbor")
        sidecar_pages = parse_sidecar(SIDECAR.read_text(encoding="utf-8"))
        sidecar_chunks = chunk_pdf_pages(sidecar_pages, "rider-scan.pdf", product="harbor")
        self.assertEqual(
            [c["source"] for c in real_chunks],
            [c["source"] for c in sidecar_chunks],
        )
        combined = "\n".join(c["body"] for c in real_chunks)
        for keyword in ("特定药品", "80%", "30 天", "0.00", "责任免除"):
            self.assertIn(keyword, combined)


if __name__ == "__main__":
    unittest.main()
