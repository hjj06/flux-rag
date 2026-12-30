"""Multi-format document parser supporting Markdown, TXT, PDF, and DOCX."""

from __future__ import annotations

from pathlib import Path

SUPPORTED_EXTENSIONS: frozenset[str] = frozenset({".md", ".txt", ".pdf", ".docx"})


def parse_file(file_path: str, filename: str | None = None) -> str:
    """Parse a document into clean Markdown-friendly UTF-8 text."""
    path = Path(file_path)
    if not path.is_file():
        raise FileNotFoundError(f"Document file not found: {file_path}")

    effective_name = filename or path.name
    ext = Path(effective_name).suffix.lower() or path.suffix.lower()
    if ext not in SUPPORTED_EXTENSIONS:
        raise ValueError(
            f"Unsupported file type '{ext}'. Allowed: {sorted(SUPPORTED_EXTENSIONS)}"
        )

    if ext in {".md", ".txt"}:
        return _parse_text(path)
    if ext == ".pdf":
        return _parse_pdf(path)
    return _parse_docx(path)


def _parse_text(path: Path) -> str:
    for encoding in ("utf-8-sig", "utf-8", "gbk"):
        try:
            return path.read_text(encoding=encoding)
        except UnicodeDecodeError:
            continue
    return path.read_text(encoding="utf-8", errors="replace")


def _parse_pdf(path: Path) -> str:
    import pymupdf

    pages: list[str] = []
    with pymupdf.open(str(path)) as doc:
        for idx, page in enumerate(doc, start=1):
            page_text = (page.get_text("text") or "").strip()
            if not page_text:
                continue
            if any(line.lstrip().startswith("#") for line in page_text.splitlines()):
                pages.append(page_text)
            else:
                pages.append(f"## Page {idx}\n\n{page_text}")
    return "\n\n".join(pages).strip()


def _parse_docx(path: Path) -> str:
    from docx import Document

    doc = Document(str(path))
    blocks: list[str] = []

    for para in doc.paragraphs:
        text = (para.text or "").strip()
        if not text:
            continue
        style_name = (para.style.name or "").lower() if para.style else ""
        if style_name.startswith("heading"):
            level_str = style_name.replace("heading", "").strip()
            level = int(level_str) if level_str.isdigit() else 2
            level = max(1, min(level, 3))
            blocks.append(f"{'#' * level} {text}")
        else:
            blocks.append(text)

    for table in doc.tables:
        for row in table.rows:
            cells = [c.text.strip().replace("\n", " ") for c in row.cells]
            if any(cells):
                blocks.append(" | ".join(cells))

    return "\n\n".join(blocks).strip()
