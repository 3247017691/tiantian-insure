#!/usr/bin/env python3
"""Generate the committed image-only scanned supplemental clause PDF and OCR sidecar.

Usage (needs the full agent environment with pymupdf + rapidocr):
    python scripts/make_scan_pdf.py

The script renders two fictional Chinese clause pages to raster images, embeds
only those images into ``agent/knowledge/rider-scan.pdf`` (so pymupdf finds no
text layer), then runs RapidOCR on the same rendered images and writes the
``[[page N]]`` sidecar ``agent/knowledge/rider-scan.ocr.txt`` used by local
CI when rapidocr/pymupdf are not installed.
"""

import argparse
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
AGENT = ROOT / "agent"
if str(AGENT) not in sys.path:
    sys.path.insert(0, str(AGENT))

from chunking import format_sidecar, sidecar_for  # noqa: E402

DEFAULT_PDF = AGENT / "knowledge" / "rider-scan.pdf"

PAGES = [
    [
        ("title", "晴湾住院医疗险特定药品补充条款"),
        ("heading", "一、特定药品费用保险金"),
        ("body", "本补充条款仅适用于晴湾住院医疗险尊享版，"),
        ("body", "基础版不包含特定药品费用责任。"),
        ("body", "保险期间内，被保险人经约定医院专科医生诊断并开具处方，"),
        ("body", "在约定药店购买特定药品的，按 80% 的给付比例报销，"),
        ("body", "年度限额与保额一致，免赔额为 0.00 元。"),
        ("body", "特定药品费用责任等待期为 30 天，与主险尊享版一致；"),
        ("body", "等待期内发生的特定药品费用不承担给付责任。"),
        ("heading", "二、特定药品清单与配送"),
        ("body", "特定药品清单包括肿瘤靶向口服药、罕见病维持用药"),
        ("body", "与免疫治疗注射剂三类。"),
        ("body", "院外购药需通过演示审核流程，配送范围仅限演示地区。"),
    ],
    [
        ("title", "晴湾住院医疗险特定药品补充条款"),
        ("heading", "三、责任免除补充"),
        ("body", "1. 未经约定医院专科医生开具处方的自行购药费用。"),
        ("body", "2. 保健品、营养品、美容用药及预防性用药费用。"),
        ("body", "3. 等待期内发生的特定药品费用。"),
        ("body", "4. 超出特定药品清单范围的药品费用。"),
        ("body", "5. 故意隐瞒既往病史或提供虚假处方导致的费用。"),
        ("heading", "四、适用与解释"),
        ("body", "本补充条款与主险条款不一致的，以本补充条款为准；"),
        ("body", "未约定事项以主险条款及尊享版方案参数为准。"),
        ("body", "尊享版基础年费率为 0.0014，等待期为 30 天，免赔额为 0.00 元。"),
        ("body", "本页为纯图片扫描件，仅用于 OCR 演示，所有内容均为虚构。"),
    ],
]


def render_pages(pdf_path):
    import pymupdf

    output = pymupdf.open()
    for page_spec in PAGES:
        source = pymupdf.open()
        page = source.new_page(width=595, height=842)
        y = 78
        for kind, text in page_spec:
            if kind == "title":
                size, step = 19, 30
            elif kind == "heading":
                size, step = 15, 28
            else:
                size, step = 12.5, 26
            if kind == "heading":
                y += 6
            page.insert_text((52, y), text, fontname="china-s", fontsize=size)
            y += step
        pixmap = page.get_pixmap(dpi=144, alpha=False)
        image = pixmap.tobytes("jpg", jpg_quality=88)
        source.close()
        target = output.new_page(width=595, height=842)
        target.insert_image(target.rect, stream=image)
    pdf_path.parent.mkdir(parents=True, exist_ok=True)
    output.save(pdf_path)
    output.close()


def generate_sidecar(pdf_path):
    import pymupdf
    from rapidocr import RapidOCR

    engine = RapidOCR()
    pages = []
    with pymupdf.open(pdf_path) as pdf:
        for number, page in enumerate(pdf, 1):
            if page.get_text().strip():
                raise SystemExit("生成的扫描 PDF 不应包含文本层")
            image = page.get_pixmap(dpi=144, alpha=False).tobytes("png")
            result = engine(image)
            texts = getattr(result, "txts", None) or []
            pages.append((number, "\n".join(str(text).strip() for text in texts if str(text).strip())))
    sidecar = sidecar_for(pdf_path)
    sidecar.write_text(format_sidecar(pages), encoding="utf-8", newline="\n")
    return sidecar


def verify(pdf_path):
    import pymupdf

    sidecar = sidecar_for(pdf_path)
    with pymupdf.open(pdf_path) as pdf:
        if len(pdf) < 1:
            raise SystemExit("扫描 PDF 为空")
        for page in pdf:
            if page.get_text().strip():
                raise SystemExit("扫描 PDF 存在文本层")
            if not page.get_images():
                raise SystemExit("扫描 PDF 页面缺少图片")
    if not sidecar.is_file():
        raise SystemExit("缺少 OCR sidecar")
    if "[[page 1]]" not in sidecar.read_text(encoding="utf-8"):
        raise SystemExit("OCR sidecar 格式无效")
    print(pdf_path)
    print(sidecar)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--output", type=Path, default=DEFAULT_PDF)
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    if args.verify:
        verify(args.output)
        return
    render_pages(args.output)
    generate_sidecar(args.output)
    verify(args.output)


if __name__ == "__main__":
    main()
