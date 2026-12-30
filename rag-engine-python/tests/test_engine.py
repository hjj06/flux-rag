"""Unit and Flask API tests for FluxRAG Python engine."""

from __future__ import annotations

import os
import sys
import tempfile
import unittest
from pathlib import Path

ENGINE_DIR = Path(__file__).resolve().parent.parent
if str(ENGINE_DIR) not in sys.path:
    sys.path.insert(0, str(ENGINE_DIR))
os.environ.setdefault("RAG_INDEX_DB", ":memory:")

from app import create_app
from chunker import chunk_document
from embedder import LocalHashEmbedder
from index_store import SQLiteIndexStore
from parser import parse_file
from retriever import retrieve
from tokenizer import tokenize


class TokenizerTests(unittest.TestCase):
    def test_mixed_chinese_english_and_alias(self) -> None:
        toks = tokenize("线上 OOM 怎么用 GC 日志排查？")
        self.assertIn("oom", toks)
        self.assertIn("内存溢出", toks)
        self.assertIn("gc", toks)
        self.assertIn("垃圾回收", toks)
        self.assertIn("排查", toks)
        self.assertNotIn("怎么", toks)


class ParserTests(unittest.TestCase):
    def test_parse_md_and_txt(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            md_path = Path(tmp) / "note.md"
            md_path.write_text("# 标题\n\n正文内容", encoding="utf-8")
            self.assertIn("# 标题", parse_file(str(md_path)))

            txt_path = Path(tmp) / "plain.txt"
            txt_path.write_text("hello world", encoding="utf-8")
            self.assertEqual(parse_file(str(txt_path)), "hello world")

    def test_parse_docx_preserves_headings_and_tables(self) -> None:
        from docx import Document

        with tempfile.TemporaryDirectory() as tmp:
            docx_path = Path(tmp) / "sample.docx"
            doc = Document()
            doc.add_heading("Redis 缓存", level=1)
            doc.add_paragraph("布隆过滤器可以拦截缓存穿透。")
            table = doc.add_table(rows=1, cols=2)
            table.rows[0].cells[0].text = "策略"
            table.rows[0].cells[1].text = "效果"
            doc.save(str(docx_path))

            parsed = parse_file(str(docx_path))
            self.assertIn("# Redis 缓存", parsed)
            self.assertIn("布隆过滤器可以拦截缓存穿透。", parsed)
            self.assertIn("策略 | 效果", parsed)

    def test_parse_pdf(self) -> None:
        import pymupdf

        with tempfile.TemporaryDirectory() as tmp:
            pdf_path = Path(tmp) / "sample.pdf"
            doc = pymupdf.open()
            page = doc.new_page()
            page.insert_text((72, 72), "InnoDB MVCC ReadView snapshot isolation.")
            doc.save(str(pdf_path))
            doc.close()

            parsed = parse_file(str(pdf_path))
            self.assertIn("MVCC ReadView", parsed)

    def test_reject_unsupported_extension(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            bad_path = Path(tmp) / "image.png"
            bad_path.write_bytes(b"png")
            with self.assertRaises(ValueError):
                parse_file(str(bad_path))


class ChunkerAndStoreTests(unittest.TestCase):
    def test_heading_vs_fixed_chunking(self) -> None:
        text = (
            "# 文档标题\n\n"
            "## 章节 A\n" + ("这是章节 A 的详细内容。" * 20) + "\n\n"
            "## 章节 B\n布隆过滤器拦截非法 ID。"
        )
        heading_chunks = chunk_document("d1", "t1", "doc.md", text, strategy="heading")
        self.assertTrue(any("文档标题 > 章节 B" in c.section_path for c in heading_chunks))
        self.assertTrue(all(c.content.startswith("【") for c in heading_chunks))

        fixed_chunks = chunk_document("d1", "t1", "doc.md", text, strategy="fixed")
        self.assertGreaterEqual(len(fixed_chunks), 2)
        self.assertTrue(all(c.section_path == "fixed-window" for c in fixed_chunks))

    def test_sqlite_persistence_and_delete(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            db_path = os.path.join(tmp, "idx.db")
            embedder = LocalHashEmbedder(dim=128)
            store = SQLiteIndexStore(db_path)
            chunks = chunk_document("doc-1", "tenant-a", "a.md", "# 缓存\nRedis 布隆过滤器", "heading")
            vecs = embedder.embed([c.content for c in chunks])
            store.replace_document_chunks("doc-1", chunks, vecs)
            store.close()

            reopened = SQLiteIndexStore(db_path)
            try:
                self.assertEqual(reopened.count_chunks(), len(chunks))
                self.assertEqual(len(reopened.get_chunks("tenant-b", "heading")), 0)
                deleted = reopened.delete_document("doc-1")
                self.assertEqual(deleted, len(chunks))
                self.assertEqual(reopened.count_chunks(), 0)
            finally:
                reopened.close()


class RetrieverAndApiTests(unittest.TestCase):
    def setUp(self) -> None:
        self.store = SQLiteIndexStore(":memory:")
        self.embedder = LocalHashEmbedder(dim=256)
        self.app = create_app(store=self.store, embedder=self.embedder)
        self.client = self.app.test_client()

    def tearDown(self) -> None:
        self.store.close()

    def test_retrieval_modes_and_tenant_isolation(self) -> None:
        docs = [
            ("doc-1", "t1", "redis.md", "# Redis\n## 缓存穿透\n布隆过滤器拦截非法 ID"),
            ("doc-2", "t2", "jvm.md", "# JVM\n## ZGC\n染色指针与读屏障降低停顿"),
        ]
        for doc_id, tenant, name, content in docs:
            chunks = chunk_document(doc_id, tenant, name, content, "heading")
            vecs = self.embedder.embed([c.content for c in chunks])
            self.store.replace_document_chunks(doc_id, chunks, vecs)

        for mode in ("bm25", "vector", "hybrid"):
            hits = retrieve(self.store, self.embedder, "t1", "布隆过滤器", mode=mode, strategy="heading")
            self.assertEqual(len(hits), 1)
            self.assertEqual(hits[0].chunk.filename, "redis.md")

    def test_flask_endpoints_end_to_end(self) -> None:
        health = self.client.get("/health")
        self.assertEqual(health.status_code, 200)
        self.assertEqual(health.get_json()["status"], "UP")

        ingest = self.client.post(
            "/internal/ingest",
            json={
                "docId": "d-100",
                "tenantId": "default",
                "filename": "mq.md",
                "content": "# MQ 治理\n## 死信队列\n超过最大重试次数进入 DEAD_LETTER 死信队列并支持重放。",
                "chunkStrategy": "heading",
            },
        )
        self.assertEqual(ingest.status_code, 200)
        self.assertGreaterEqual(ingest.get_json()["chunkCount"], 1)

        query = self.client.post(
            "/internal/query",
            json={
                "tenantId": "default",
                "question": "死信队列怎么重放？",
                "retrievalMode": "hybrid",
                "chunkStrategy": "heading",
                "topK": 3,
            },
        )
        self.assertEqual(query.status_code, 200)
        body = query.get_json()
        self.assertTrue(len(body["citations"]) >= 1)
        self.assertEqual(body["citations"][0]["filename"], "mq.md")
        self.assertIn("[1]", body["answer"])

        delete_resp = self.client.delete("/internal/documents/d-100")
        self.assertEqual(delete_resp.status_code, 200)
        self.assertGreaterEqual(delete_resp.get_json()["deletedChunks"], 1)

        eval_resp = self.client.post("/internal/eval/run")
        self.assertEqual(eval_resp.status_code, 200)
        eval_body = eval_resp.get_json()
        self.assertEqual(eval_body["datasetSize"], 18)
        self.assertEqual(len(eval_body["results"]), 4)


if __name__ == "__main__":
    unittest.main()
