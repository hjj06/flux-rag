"""FluxRAG Python retrieval, parsing, and evaluation microservice (Flask)."""

from __future__ import annotations

import logging
import os
import time

from flask import Flask, jsonify, request

from chunker import chunk_document
from embedder import BaseEmbedder, get_embedder
from eval_runner import run_benchmark
from generator import generate_answer
from index_store import SQLiteIndexStore
from parser import parse_file
from retriever import retrieve

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] %(name)s - %(message)s",
)
logger = logging.getLogger(__name__)


def create_app(
    store: SQLiteIndexStore | None = None,
    embedder: BaseEmbedder | None = None,
) -> Flask:
    app = Flask(__name__)
    index_store = store or SQLiteIndexStore()
    active_embedder = embedder or get_embedder()

    @app.get("/health")
    def health():
        return jsonify(
            {
                "status": "UP",
                "service": "rag-engine-python",
                "chunks": index_store.count_chunks(),
                "embeddingDim": active_embedder.dim,
                "llmConfigured": bool(os.getenv("LLM_API_KEY", "").strip()),
            }
        )

    @app.post("/internal/ingest")
    def ingest():
        payload = request.get_json(silent=True) or {}
        doc_id = str(payload.get("docId", "")).strip()
        tenant_id = str(payload.get("tenantId", "default")).strip() or "default"
        filename = str(payload.get("filename", "")).strip()
        file_path = payload.get("filePath")
        raw_content = payload.get("content")
        strategy = str(payload.get("chunkStrategy", "heading")).strip() or "heading"

        if not doc_id or not filename:
            return jsonify({"error": "docId and filename are required"}), 400

        t_parse_start = time.perf_counter()
        try:
            if raw_content is not None and str(raw_content).strip():
                text = str(raw_content)
            elif file_path:
                text = parse_file(str(file_path), filename=filename)
            else:
                return jsonify({"error": "Either filePath or content must be provided"}), 400
        except FileNotFoundError as exc:
            return jsonify({"error": str(exc)}), 404
        except ValueError as exc:
            return jsonify({"error": str(exc)}), 400
        except Exception as exc:
            logger.exception("Failed to parse document %s", doc_id)
            return jsonify({"error": f"Parse error: {exc}"}), 500
        parse_ms = int((time.perf_counter() - t_parse_start) * 1000)

        t_index_start = time.perf_counter()
        try:
            chunks = chunk_document(
                doc_id=doc_id,
                tenant_id=tenant_id,
                filename=filename,
                text=text,
                strategy=strategy,
            )
            embeddings = active_embedder.embed([c.content for c in chunks])
            index_store.replace_document_chunks(doc_id, chunks, embeddings)
        except ValueError as exc:
            return jsonify({"error": str(exc)}), 400
        except Exception as exc:
            logger.exception("Failed to index document %s", doc_id)
            return jsonify({"error": f"Index error: {exc}"}), 500
        index_ms = int((time.perf_counter() - t_index_start) * 1000)

        return jsonify(
            {
                "docId": doc_id,
                "tenantId": tenant_id,
                "chunkCount": len(chunks),
                "strategy": strategy,
                "parseMs": parse_ms,
                "indexMs": index_ms,
            }
        )

    @app.delete("/internal/documents/<doc_id>")
    def delete_document(doc_id: str):
        deleted = index_store.delete_document(doc_id)
        return jsonify({"docId": doc_id, "deletedChunks": deleted})

    @app.post("/internal/query")
    def query():
        payload = request.get_json(silent=True) or {}
        tenant_id = str(payload.get("tenantId", "default")).strip() or "default"
        question = str(payload.get("question", "")).strip()
        retrieval_mode = str(payload.get("retrievalMode", "hybrid")).strip() or "hybrid"
        chunk_strategy = str(payload.get("chunkStrategy", "heading")).strip() or "heading"
        top_k = max(1, min(int(payload.get("topK", 5)), 20))

        if not question:
            return jsonify({"error": "question is required"}), 400

        t_ret = time.perf_counter()
        try:
            hits = retrieve(
                store=index_store,
                embedder=active_embedder,
                tenant_id=tenant_id,
                query=question,
                mode=retrieval_mode,
                strategy=chunk_strategy,
                top_k=top_k,
            )
        except ValueError as exc:
            return jsonify({"error": str(exc)}), 400
        retrieval_ms = int((time.perf_counter() - t_ret) * 1000)

        t_gen = time.perf_counter()
        gen = generate_answer(question, hits)
        generation_ms = int((time.perf_counter() - t_gen) * 1000)

        return jsonify(
            {
                "answer": gen["answer"],
                "mode": gen["mode"],
                "retrievalMode": retrieval_mode,
                "chunkStrategy": chunk_strategy,
                "retrievalMs": retrieval_ms,
                "generationMs": generation_ms,
                "citations": gen["citations"],
            }
        )

    @app.post("/internal/eval/run")
    def eval_run():
        try:
            report = run_benchmark()
            return jsonify(report)
        except Exception as exc:
            logger.exception("Evaluation benchmark failed")
            return jsonify({"error": f"Eval error: {exc}"}), 500

    return app


app = create_app()


if __name__ == "__main__":
    port = int(os.getenv("RAG_ENGINE_PORT", "8001"))
    logger.info("Starting FluxRAG Python engine on port %d", port)
    app.run(host="0.0.0.0", port=port, debug=False, threaded=True)
