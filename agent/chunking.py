"""结构化 Markdown / 中文语义切分。

按标题层级与 Markdown 表格、列表边界切分，表格逐行与列表条目保持完整，
仅对长段落做有界重叠，并为每个切片保留文档、产品、章节和表格元数据。
"""

import hashlib
import json
import re
from pathlib import Path

MAX_CHARS = 560
OVERLAP_CHARS = 60
OCR_MIN_TEXT = 30

DOCUMENT_PRODUCTS = {
    "harbor-terms.md": "harbor",
    "peak-terms.md": "peak",
    "grove-terms.md": "grove",
    "breeze-terms.md": "breeze",
    "tide-terms.md": "tide",
    "pine-terms.md": "pine",
    "underwriting-manual.md": "",
    "claims-guide.md": "",
    "rider-scan.pdf": "harbor",
}

HEADING_RE = re.compile(r"^(#{1,6})\s+(.+?)\s*#*\s*$")
LIST_ITEM_RE = re.compile(
    r"^\s*(?:[-*+]\s+|\d+[.、)]\s*|[（(]\d+[）)]\s*)"
)
TABLE_SEPARATOR_CELL_RE = re.compile(r"^:?-{3,}:?$")


def corpus_digest(docs):
    payload = json.dumps(
        list(docs), ensure_ascii=False, sort_keys=True, separators=(",", ":")
    )
    return hashlib.sha256(payload.encode("utf-8")).hexdigest()


def corpus_version(docs):
    return corpus_digest(docs)[:16]


def _is_table_line(line):
    return line.lstrip().startswith("|")


def _is_table_separator(line):
    stripped = line.strip().strip("|").strip()
    if not stripped:
        return False
    cells = [cell.strip() for cell in re.split(r"\|", stripped)]
    return bool(cells) and all(TABLE_SEPARATOR_CELL_RE.match(cell) for cell in cells)


def _parse_blocks(lines):
    """Parse markdown lines into ('para'|'list'|'table', payload) blocks."""
    blocks = []
    i = 0
    total = len(lines)
    while i < total:
        line = lines[i]
        if not line.strip():
            i += 1
            continue
        if HEADING_RE.match(line):
            i += 1
            continue
        if _is_table_line(line):
            table_lines = []
            while i < total and lines[i].strip() and _is_table_line(lines[i]):
                table_lines.append(lines[i].strip())
                i += 1
            blocks.append(("table", table_lines))
            continue
        if LIST_ITEM_RE.match(line):
            items = []
            current = []
            while i < total:
                current_line = lines[i]
                if not current_line.strip():
                    break
                if LIST_ITEM_RE.match(current_line):
                    if current:
                        items.append("".join(current))
                    current = [current_line.strip()]
                    i += 1
                    continue
                if current and not HEADING_RE.match(current_line) and not _is_table_line(
                    current_line
                ):
                    current.append(current_line.strip())
                    i += 1
                    continue
                break
            if current:
                items.append("".join(current))
            blocks.append(("list", items))
            continue
        paragraph = []
        while i < total:
            current_line = lines[i]
            if (
                not current_line.strip()
                or HEADING_RE.match(current_line)
                or _is_table_line(current_line)
                or LIST_ITEM_RE.match(current_line)
            ):
                break
            paragraph.append(current_line.strip())
            i += 1
        blocks.append(("para", "\n".join(paragraph)))
    return blocks


def _parse_sections(text):
    """Return (document_title, sections) where each section has a heading path and blocks."""
    doc_title = ""
    stack = []
    sections = []
    current = {"path": (), "blocks": []}
    lines = text.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    i = 0
    while i < len(lines):
        match = HEADING_RE.match(lines[i])
        if not match:
            # Consume a chunk of non-heading lines until the next heading.
            j = i
            while j < len(lines) and not HEADING_RE.match(lines[j]):
                j += 1
            blocks = _parse_blocks(lines[i:j])
            if blocks:
                if current["blocks"] and current["path"]:
                    sections.append(current)
                    current = {"path": current["path"], "blocks": []}
                current["blocks"].extend(blocks)
            i = j
            continue
        level = len(match.group(1))
        title = match.group(2).strip()
        if level == 1:
            if current["blocks"]:
                sections.append(current)
            doc_title = title
            stack = []
            current = {"path": (), "blocks": []}
        else:
            if current["blocks"]:
                sections.append(current)
            while stack and stack[-1][0] >= level:
                stack.pop()
            stack.append((level, title))
            current = {"path": tuple(part[1] for part in stack), "blocks": []}
        i += 1
    if current["blocks"]:
        sections.append(current)
    return doc_title, sections


def _split_long_text(text, budget):
    """Split prose into sentence/clause units without crossing table/list boundaries."""
    if len(text) <= budget:
        return [text]
    sentences = [
        part.strip()
        for part in re.split(r"(?<=[。！？；!?;])", text)
        if part.strip()
    ]
    if len(sentences) <= 1:
        sentences = [part.strip() for part in text.split("\n") if part.strip()]
    units = []
    for sentence in sentences:
        if len(sentence) <= budget:
            units.append(sentence)
            continue
        clauses = [
            part for part in re.split(r"(?<=[，,、])", sentence) if part.strip()
        ]
        if len(clauses) <= 1:
            for start in range(0, len(sentence), max(1, budget)):
                piece = sentence[start : start + budget].strip()
                if piece:
                    units.append(piece)
            continue
        buffer = ""
        for clause in clauses:
            if buffer and len(buffer) + len(clause) > budget:
                units.append(buffer.strip())
                buffer = clause
            else:
                buffer += clause
        if buffer.strip():
            units.append(buffer.strip())
    return units or [text]


def _table_units(table_lines, budget):
    header = table_lines[:1]
    rows = table_lines[1:]
    if len(table_lines) >= 2 and _is_table_separator(table_lines[1]):
        header = table_lines[:2]
        rows = table_lines[2:]
    header_text = "\n".join(header)
    whole = "\n".join(table_lines)
    if not rows or len(whole) <= budget:
        return [whole]
    units = []
    current_rows = []
    current_len = len(header_text)
    for row in rows:
        added = len(row) + 1
        if current_rows and current_len + added > budget:
            units.append(header_text + "\n" + "\n".join(current_rows))
            current_rows = []
            current_len = len(header_text)
        current_rows.append(row)
        current_len += added
    if current_rows:
        units.append(header_text + "\n" + "\n".join(current_rows))
    return units


def _tail_snippet(content, max_len):
    if max_len <= 0 or not content:
        return ""
    sentences = [
        part.strip()
        for part in re.split(r"(?<=[。！？；!?;])", content)
        if part.strip()
    ]
    if not sentences:
        return content[-max_len:].strip()
    tail = ""
    for sentence in reversed(sentences):
        candidate = sentence + tail
        if len(candidate) <= max_len:
            tail = candidate
        else:
            if not tail:
                tail = sentence[-max_len:].strip()
            break
    return tail


def _make_context(doc_title, section_path, document):
    parts = []
    if doc_title:
        parts.append(doc_title)
    parts.extend(section_path)
    if not parts:
        parts.append(document)
    return "# " + " > ".join(parts)


def _section_units(blocks, budget):
    """Convert blocks into atomic units tagged by kind/table for packing."""
    units = []
    for kind, payload in blocks:
        if kind == "para":
            for piece in _split_long_text(payload, budget):
                units.append({"kind": "prose", "text": piece, "table": False})
        elif kind == "list":
            for item in payload:
                units.append({"kind": "list", "text": item, "table": False})
        elif kind == "table":
            for table_text in _table_units(payload, budget):
                units.append({"kind": "table", "text": table_text, "table": True})
    return units


def _pack_section(
    doc_title,
    document,
    product,
    section_path,
    blocks,
    page,
    max_chars,
    overlap,
):
    section_key = "/".join(section_path) if section_path else "概述"
    context = _make_context(doc_title, section_path, document)
    budget = max(80, max_chars - len(context) - 2)
    units = _section_units(blocks, budget)
    if not units:
        return []

    groups = []
    current_texts = []
    current_len = 0
    current_has_table = False
    current_last_kind = None
    previous_tail = ""

    def flush():
        nonlocal current_texts, current_len, current_has_table, current_last_kind, previous_tail
        if not current_texts:
            return
        content = "\n\n".join(current_texts).strip()
        if content:
            groups.append({"content": content, "has_table": current_has_table})
            if current_last_kind == "prose" and overlap > 0:
                previous_tail = _tail_snippet(content, overlap)
            else:
                previous_tail = ""
        current_texts = []
        current_len = 0
        current_has_table = False
        current_last_kind = None

    for unit in units:
        text = unit["text"]
        kind = unit["kind"]
        is_table = unit["table"]
        if current_texts and current_len + 2 + len(text) > budget:
            flush()
        prefix = ""
        if not current_texts and kind == "prose" and previous_tail:
            if len(previous_tail) + 2 + len(text) <= budget:
                prefix = previous_tail + "\n\n"
        if not current_texts:
            piece = prefix + text
            current_texts = [piece]
            current_len = len(piece)
            current_has_table = is_table
            current_last_kind = kind
        else:
            current_texts.append(text)
            current_len += 2 + len(text)
            current_has_table = current_has_table or is_table
            current_last_kind = kind
    flush()

    base_source = f"{document}#{section_key}"
    table_name = section_path[-1] if section_path else ""
    chunks = []
    for index, group in enumerate(groups, 1):
        source = base_source if index == 1 else f"{base_source}#{index}"
        body = context + "\n\n" + group["content"]
        chunks.append(
            {
                "source": source,
                "body": body,
                "document": document,
                "product": product,
                "section": section_key,
                "table": table_name if group["has_table"] else "",
                "page": page,
            }
        )
    return chunks


def chunk_markdown(
    text,
    document,
    product="",
    page=0,
    max_chars=MAX_CHARS,
    overlap=OVERLAP_CHARS,
):
    """Chunk a Markdown document with heading hierarchy and table/list boundaries."""
    doc_title, sections = _parse_sections(text)
    chunks = []
    for section in sections:
        chunks.extend(
            _pack_section(
                doc_title,
                document,
                product,
                section["path"],
                section["blocks"],
                page,
                max_chars,
                overlap,
            )
        )
    return chunks


SIDECAR_PAGE_RE = re.compile(r"^\s*\[\[page\s+(\d+)\]\]\s*$")
PDF_SECTION_RE = re.compile(
    r"^(?:[一二三四五六七八九十]+[、.．]|[（(][一二三四五六七八九十]+[）)]|第[一二三四五六七八九十]+[节章条])\s*(.*)$"
)


def sidecar_for(pdf_path):
    return Path(pdf_path).with_suffix(".ocr.txt")


def parse_sidecar(text):
    """Parse ``[[page N]]`` separated OCR sidecar text into (page, text) pairs."""
    pages = []
    current_page = None
    current_lines = []
    for line in text.replace("\r\n", "\n").replace("\r", "\n").split("\n"):
        match = SIDECAR_PAGE_RE.match(line)
        if match:
            if current_page is not None:
                pages.append((current_page, "\n".join(current_lines).strip()))
            current_page = int(match.group(1))
            current_lines = []
        else:
            current_lines.append(line)
    if current_page is not None:
        pages.append((current_page, "\n".join(current_lines).strip()))
    if not pages:
        body = text.strip()
        if body:
            pages.append((1, body))
    return [(page, body) for page, body in pages if body]


def format_sidecar(pages):
    blocks = []
    for page, text in pages:
        blocks.append(f"[[page {page}]]\n{text.strip()}")
    return "\n\n".join(blocks).strip() + "\n"


def _ocr_text(result):
    if result is None:
        return ""
    texts = getattr(result, "txts", None)
    if texts is None and isinstance(result, (list, tuple)):
        extracted = []
        for item in result:
            if isinstance(item, (list, tuple)) and len(item) > 1:
                extracted.append(str(item[1]))
            else:
                extracted.append(str(item))
        texts = extracted
    if texts is None:
        return ""
    return "\n".join(str(text).strip() for text in texts if str(text).strip())


def _read_sidecar(pdf_path, sidecar=None):
    path = Path(sidecar) if sidecar is not None else sidecar_for(pdf_path)
    if not path.is_file():
        return []
    return parse_sidecar(path.read_text(encoding="utf-8"))


def extract_pdf_pages(
    pdf_path,
    *,
    pdf_factory=None,
    ocr_factory=None,
    sidecar=None,
    prefer_sidecar=False,
):
    """Extract per-page text; pages with fewer than 30 chars are OCR'd when available.

    When pymupdf/rapidocr are unavailable (local CI requirements), the committed
    ``<stem>.ocr.txt`` sidecar is used so local BM25 still indexes scanned clauses.
    """
    pdf_path = Path(pdf_path)
    if prefer_sidecar:
        pages = _read_sidecar(pdf_path, sidecar)
        if pages:
            return pages

    pymupdf = None
    if pdf_factory is None:
        try:
            import pymupdf as pymupdf_module
        except Exception:
            pymupdf_module = None
        pymupdf = pymupdf_module

    if pdf_factory is not None or pymupdf is not None:
        try:
            document = (
                pdf_factory()
                if pdf_factory is not None
                else pymupdf.open(pdf_path)
            )
            ocr_engine = None
            ocr_unavailable = False
            extracted = []
            try:
                for number, page in enumerate(document, 1):
                    text = page.get_text().strip()
                    if len(text) < OCR_MIN_TEXT:
                        if ocr_engine is None and not ocr_unavailable:
                            if ocr_factory is not None:
                                ocr_engine = ocr_factory()
                            else:
                                try:
                                    from rapidocr import RapidOCR

                                    ocr_engine = RapidOCR()
                                except Exception:
                                    ocr_unavailable = True
                        if ocr_engine is None:
                            side_pages = _read_sidecar(pdf_path, sidecar)
                            if side_pages:
                                return side_pages
                            text = ""
                        else:
                            image = page.get_pixmap(dpi=144).tobytes("png")
                            ocr_text = _ocr_text(ocr_engine(image)).strip()
                            if ocr_text:
                                text = ocr_text
                    extracted.append((number, text))
            finally:
                close = getattr(document, "close", None)
                if close is not None:
                    close()
            if extracted:
                if any(not text.strip() for _, text in extracted):
                    side_pages = dict(_read_sidecar(pdf_path, sidecar))
                    extracted = [
                        (number, text or side_pages.get(number, ""))
                        for number, text in extracted
                    ]
                return extracted
        except Exception:
            side_pages = _read_sidecar(pdf_path, sidecar)
            if side_pages:
                return side_pages
            raise

    side_pages = _read_sidecar(pdf_path, sidecar)
    if side_pages:
        return side_pages
    raise FileNotFoundError(f"PDF 文本提取不可用且缺少 OCR 旁路文件：{pdf_path}")


def _pdf_pages_to_markdown(pages, document):
    """Convert raw OCR/sidecar pages to per-page Markdown preserving page+section hierarchy."""
    title = ""
    cleaned = []
    for page_number, text in pages:
        lines = [line.strip() for line in text.replace("\r\n", "\n").splitlines() if line.strip()]
        if not title:
            for line in lines:
                if not PDF_SECTION_RE.match(line):
                    title = line
                    break
        cleaned.append((page_number, lines))

    chunks = []
    for page_number, lines in cleaned:
        if title and lines and lines[0] == title:
            lines = lines[1:]
        page_sections = []
        current_heading = None
        current_lines = []
        for line in lines:
            match = PDF_SECTION_RE.match(line)
            if match and match.group(1).strip():
                if current_lines or current_heading is not None:
                    page_sections.append((current_heading, current_lines))
                current_heading = match.group(1).strip()
                current_lines = []
            else:
                current_lines.append(line)
        if current_lines or current_heading is not None:
            page_sections.append((current_heading, current_lines))
        if not page_sections:
            continue
        markdown_lines = [f"# {title or document}", f"## 第{page_number}页"]
        for heading, section_lines in page_sections:
            title_text = heading or "本页条款"
            markdown_lines.append(f"### {title_text}")
            markdown_lines.extend(section_lines)
        chunks.append(
            (
                page_number,
                "\n".join(markdown_lines).strip() + "\n",
            )
        )
    return chunks


def chunk_pdf_pages(
    pages,
    document,
    product="",
    max_chars=MAX_CHARS,
    overlap=OVERLAP_CHARS,
):
    chunks = []
    for page_number, markdown_text in _pdf_pages_to_markdown(pages, document):
        chunks.extend(
            chunk_markdown(
                markdown_text,
                document,
                product=product,
                page=page_number,
                max_chars=max_chars,
                overlap=overlap,
            )
        )
    return chunks


def load_corpus(
    folder=None,
    *,
    max_chars=MAX_CHARS,
    overlap=OVERLAP_CHARS,
):
    """Load all supported knowledge documents into deterministic semantic chunks."""
    if folder is None:
        folder = Path(__file__).parent / "knowledge"
    folder = Path(folder)
    result = []
    for file in sorted(folder.iterdir()):
        if not file.is_file():
            continue
        name = file.name
        suffix = file.suffix.lower()
        if name.endswith(".ocr.txt") or name.endswith(".ocr.json"):
            continue
        product = DOCUMENT_PRODUCTS.get(name, "")
        if suffix == ".pdf":
            pages = extract_pdf_pages(file)
            result.extend(
                chunk_pdf_pages(
                    pages,
                    name,
                    product=product,
                    max_chars=max_chars,
                    overlap=overlap,
                )
            )
        elif suffix in {".md", ".txt"}:
            text = file.read_text(encoding="utf-8")
            result.extend(
                chunk_markdown(
                    text,
                    name,
                    product=product,
                    max_chars=max_chars,
                    overlap=overlap,
                )
            )
    return result
