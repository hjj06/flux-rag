"""Thread-safe SQLite store for document chunks and dense vectors."""

from __future__ import annotations

import os
import sqlite3
import threading
import time
from pathlib import Path

import numpy as np

from chunker import Chunk


class SQLiteIndexStore:
    def __init__(self, db_path: str | None = None) -> None:
        resolved = db_path or os.getenv("RAG_INDEX_DB") or str(Path(__file__).parent / "data" / "rag_index.db")
        self._db_path = resolved
        self._lock = threading.RLock()
        if resolved != ":memory:":
            Path(resolved).parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(resolved, check_same_thread=False)
        self._conn.row_factory = sqlite3.Row
        self._init_schema()

    def _init_schema(self) -> None:
        with self._lock:
            self._conn.execute(
                """
                CREATE TABLE IF NOT EXISTS rag_chunks (
                    chunk_id TEXT PRIMARY KEY,
                    doc_id TEXT NOT NULL,
                    tenant_id TEXT NOT NULL,
                    filename TEXT NOT NULL,
                    section_path TEXT NOT NULL,
                    chunk_index INTEGER NOT NULL,
                    strategy TEXT NOT NULL,
                    content TEXT NOT NULL,
                    embedding BLOB NOT NULL,
                    created_at REAL NOT NULL
                )
                """
            )
            self._conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_chunks_tenant_strategy ON rag_chunks (tenant_id, strategy)"
            )
            self._conn.execute(
                "CREATE INDEX IF NOT EXISTS idx_chunks_doc_id ON rag_chunks (doc_id)"
            )
            self._conn.commit()

    def replace_document_chunks(
        self, doc_id: str, chunks: list[Chunk], embeddings: np.ndarray
    ) -> None:
        if len(chunks) != len(embeddings):
            raise ValueError("chunks and embeddings length mismatch")
        now = time.time()
        rows = [
            (
                chunk.chunk_id,
                chunk.doc_id,
                chunk.tenant_id,
                chunk.filename,
                chunk.section_path,
                chunk.chunk_index,
                chunk.strategy,
                chunk.content,
                np.asarray(embeddings[i], dtype=np.float32).tobytes(),
                now,
            )
            for i, chunk in enumerate(chunks)
        ]
        with self._lock:
            with self._conn:
                self._conn.execute("DELETE FROM rag_chunks WHERE doc_id = ?", (doc_id,))
                if rows:
                    self._conn.executemany(
                        """
                        INSERT INTO rag_chunks (
                            chunk_id, doc_id, tenant_id, filename, section_path,
                            chunk_index, strategy, content, embedding, created_at
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                        rows,
                    )

    def delete_document(self, doc_id: str) -> int:
        with self._lock:
            with self._conn:
                cursor = self._conn.execute("DELETE FROM rag_chunks WHERE doc_id = ?", (doc_id,))
                return int(cursor.rowcount)

    def get_chunks(self, tenant_id: str, strategy: str = "heading") -> list[tuple[Chunk, np.ndarray]]:
        with self._lock:
            rows = self._conn.execute(
                """
                SELECT chunk_id, doc_id, tenant_id, filename, section_path,
                       chunk_index, strategy, content, embedding
                FROM rag_chunks
                WHERE tenant_id = ? AND strategy = ?
                ORDER BY doc_id, chunk_index
                """,
                (tenant_id, strategy),
            ).fetchall()

        results: list[tuple[Chunk, np.ndarray]] = []
        for row in rows:
            chunk = Chunk(
                chunk_id=row["chunk_id"],
                doc_id=row["doc_id"],
                tenant_id=row["tenant_id"],
                filename=row["filename"],
                section_path=row["section_path"],
                chunk_index=int(row["chunk_index"]),
                strategy=row["strategy"],
                content=row["content"],
            )
            vec = np.frombuffer(row["embedding"], dtype=np.float32).copy()
            results.append((chunk, vec))
        return results

    def count_chunks(self) -> int:
        with self._lock:
            row = self._conn.execute("SELECT COUNT(*) AS cnt FROM rag_chunks").fetchone()
            return int(row["cnt"]) if row else 0

    def clear(self) -> None:
        with self._lock:
            with self._conn:
                self._conn.execute("DELETE FROM rag_chunks")

    def close(self) -> None:
        with self._lock:
            self._conn.close()
