"""Document chunking strategies: naive fixed-window vs heading-aware."""

from __future__ import annotations

import hashlib
import re
from dataclasses import dataclass

_HEADING_RE = re.compile(r"^(#{1,3})\s+(.+?)\s*$")
_SENTENCE_SPLIT_RE = re.compile(r"(?<=[。！？；\n])")


@dataclass(frozen=True)
class Chunk:
    chunk_id: str
    doc_id: str
    tenant_id: str
    filename: str
    section_path: str
    chunk_index: int
    strategy: str
    content: str


def _make_chunk_id(doc_id: str, strategy: str, index: int, content: str) -> str:
    digest = hashlib.sha1(f"{doc_id}|{strategy}|{index}|{content}".encode("utf-8")).hexdigest()[:12]
    return f"{doc_id}-{strategy}-{index:03d}-{digest}"


def chunk_document(
    doc_id: str,
    tenant_id: str,
    filename: str,
    text: str,
    strategy: str = "heading",
) -> list[Chunk]:
    """Split parsed document text into chunks according to the requested strategy."""
    normalized = (text or "").replace("\r\n", "\n").strip()
    if not normalized:
        return []

    if strategy == "fixed":
        return _fixed_window_chunk(doc_id, tenant_id, filename, normalized)
    if strategy == "heading":
        return _heading_aware_chunk(doc_id, tenant_id, filename, normalized)
    raise ValueError(f"Unsupported chunk strategy '{strategy}'. Expected 'fixed' or 'heading'.")


def _fixed_window_chunk(
    doc_id: str,
    tenant_id: str,
    filename: str,
    text: str,
    window: int = 240,
    overlap: int = 40,
) -> list[Chunk]:
    compact = re.sub(r"\n{3,}", "\n\n", text).strip()
    chunks: list[Chunk] = []
    step = max(1, window - overlap)
    idx = 0
    pos = 0
    length = len(compact)
    while pos < length:
        piece = compact[pos : pos + window].strip()
        if piece:
            chunks.append(
                Chunk(
                    chunk_id=_make_chunk_id(doc_id, "fixed", idx, piece),
                    doc_id=doc_id,
                    tenant_id=tenant_id,
                    filename=filename,
                    section_path="fixed-window",
                    chunk_index=idx,
                    strategy="fixed",
                    content=piece,
                )
            )
            idx += 1
        if pos + window >= length:
            break
        pos += step
    return chunks


def _heading_aware_chunk(
    doc_id: str,
    tenant_id: str,
    filename: str,
    text: str,
    max_chars: int = 380,
    overlap_chars: int = 50,
) -> list[Chunk]:
    heading_stack: dict[int, str] = {}
    sections: list[tuple[str, str]] = []
    buffer: list[str] = []

    def current_path() -> str:
        if not heading_stack:
            return filename
        ordered = [heading_stack[lvl] for lvl in sorted(heading_stack)]
        return " > ".join(ordered)

    def flush() -> None:
        body = "\n".join(buffer).strip()
        buffer.clear()
        if body:
            sections.append((current_path(), body))

    for line in text.split("\n"):
        m = _HEADING_RE.match(line.strip())
        if m:
            flush()
            level = len(m.group(1))
            title = m.group(2).strip()
            heading_stack[level] = title
            for deeper in [k for k in heading_stack if k > level]:
                del heading_stack[deeper]
        else:
            buffer.append(line)
    flush()

    if not sections:
        sections.append((filename, text))

    chunks: list[Chunk] = []
    idx = 0
    for section_path, body in sections:
        pieces = _split_long_section(body, max_chars=max_chars, overlap_chars=overlap_chars)
        for piece in pieces:
            content = f"【{section_path}】\n{piece}".strip()
            chunks.append(
                Chunk(
                    chunk_id=_make_chunk_id(doc_id, "heading", idx, content),
                    doc_id=doc_id,
                    tenant_id=tenant_id,
                    filename=filename,
                    section_path=section_path,
                    chunk_index=idx,
                    strategy="heading",
                    content=content,
                )
            )
            idx += 1
    return chunks


def _split_long_section(body: str, max_chars: int = 380, overlap_chars: int = 50) -> list[str]:
    clean = re.sub(r"\n{3,}", "\n\n", body).strip()
    if len(clean) <= max_chars:
        return [clean]

    units = [p.strip() for p in re.split(r"\n{2,}", clean) if p.strip()]
    if len(units) == 1:
        units = [s.strip() for s in _SENTENCE_SPLIT_RE.split(clean) if s.strip()]

    pieces: list[str] = []
    current = ""
    for unit in units:
        if not current:
            current = unit
            continue
        candidate = f"{current}\n{unit}"
        if len(candidate) <= max_chars:
            current = candidate
        else:
            pieces.append(current)
            tail = current[-overlap_chars:].strip() if overlap_chars > 0 else ""
            current = f"{tail}\n{unit}".strip() if tail and len(tail) + len(unit) + 1 <= max_chars else unit
            while len(current) > max_chars:
                pieces.append(current[:max_chars].strip())
                current = current[max(1, max_chars - overlap_chars) :].strip()
    if current:
        pieces.append(current)
    return pieces
