"""Lexical BM25, dense cosine vector, and RRF hybrid retrieval with lightweight reranking."""

from __future__ import annotations

import math
from collections import Counter
from dataclasses import dataclass

import numpy as np

from chunker import Chunk
from embedder import BaseEmbedder
from index_store import SQLiteIndexStore
from tokenizer import tokenize


@dataclass(frozen=True)
class RetrievedChunk:
    chunk: Chunk
    score: float
    bm25_score: float = 0.0
    vector_score: float = 0.0
    rrf_score: float = 0.0


def bm25_search(
    query: str,
    chunks: list[Chunk],
    top_k: int = 10,
    k1: float = 1.5,
    b: float = 0.75,
) -> list[RetrievedChunk]:
    if not chunks or not query.strip():
        return []

    query_tokens = tokenize(query)
    if not query_tokens:
        return []
    unique_q_tokens = list(dict.fromkeys(query_tokens))

    doc_tokens_list = [tokenize(c.content) for c in chunks]
    doc_lens = [len(toks) for toks in doc_tokens_list]
    avgdl = sum(doc_lens) / max(1, len(doc_lens))
    n_docs = len(chunks)

    tf_per_doc = [Counter(toks) for toks in doc_tokens_list]
    df: dict[str, int] = {}
    for tok in unique_q_tokens:
        df[tok] = sum(1 for tf in tf_per_doc if tf.get(tok, 0) > 0)

    scored: list[RetrievedChunk] = []
    for i, chunk in enumerate(chunks):
        tf = tf_per_doc[i]
        dl = doc_lens[i]
        total = 0.0
        for tok in unique_q_tokens:
            freq = tf.get(tok, 0)
            if freq == 0:
                continue
            idf = math.log(1.0 + (n_docs - df[tok] + 0.5) / (df[tok] + 0.5))
            denom = freq + k1 * (1.0 - b + b * dl / max(1e-6, avgdl))
            total += idf * (freq * (k1 + 1.0)) / denom
        if total > 0.0:
            scored.append(
                RetrievedChunk(chunk=chunk, score=total, bm25_score=total)
            )

    scored.sort(key=lambda r: r.score, reverse=True)
    return scored[:top_k]


def vector_search(
    query: str,
    chunks_with_vecs: list[tuple[Chunk, np.ndarray]],
    embedder: BaseEmbedder,
    top_k: int = 10,
) -> list[RetrievedChunk]:
    if not chunks_with_vecs or not query.strip():
        return []

    q_vec = embedder.embed([query])[0]
    if q_vec.shape[0] == 0:
        return []

    valid_pairs = [(c, v) for c, v in chunks_with_vecs if v.shape[0] == q_vec.shape[0]]
    if not valid_pairs:
        return []

    matrix = np.vstack([v for _, v in valid_pairs])
    sims = matrix @ q_vec
    top_indices = np.argsort(-sims)[:top_k]

    results: list[RetrievedChunk] = []
    for idx in top_indices:
        sim = float(sims[int(idx)])
        results.append(
            RetrievedChunk(chunk=valid_pairs[int(idx)][0], score=sim, vector_score=sim)
        )
    return results


def hybrid_search(
    query: str,
    chunks_with_vecs: list[tuple[Chunk, np.ndarray]],
    embedder: BaseEmbedder,
    top_k: int = 5,
    rrf_k: int = 60,
) -> list[RetrievedChunk]:
    if not chunks_with_vecs or not query.strip():
        return []

    chunks = [c for c, _ in chunks_with_vecs]
    pool_size = max(top_k * 3, 15)
    bm25_hits = bm25_search(query, chunks, top_k=pool_size)
    vec_hits = vector_search(query, chunks_with_vecs, embedder, top_k=pool_size)

    bm25_map: dict[str, tuple[int, float]] = {
        h.chunk.chunk_id: (rank, h.bm25_score) for rank, h in enumerate(bm25_hits, start=1)
    }
    vec_map: dict[str, tuple[int, float]] = {
        h.chunk.chunk_id: (rank, h.vector_score) for rank, h in enumerate(vec_hits, start=1)
    }
    chunk_by_id = {c.chunk_id: c for c in chunks}

    q_terms = set(tokenize(query))
    q_denom = max(1, len(q_terms))
    candidate_ids = set(bm25_map.keys()) | set(vec_map.keys())

    fused: list[RetrievedChunk] = []
    for cid in candidate_ids:
        chunk = chunk_by_id[cid]
        b_rank, b_score = bm25_map.get(cid, (0, 0.0))
        v_rank, v_score = vec_map.get(cid, (0, 0.0))

        rrf = 0.0
        if b_rank:
            rrf += 1.0 / (rrf_k + b_rank)
        if v_rank:
            rrf += 1.0 / (rrf_k + v_rank)

        c_terms = set(tokenize(chunk.content))
        s_terms = set(tokenize(chunk.section_path))
        coverage = len(q_terms & c_terms) / q_denom
        section_overlap = len(q_terms & s_terms) / q_denom
        final_score = rrf + 0.008 * coverage + 0.005 * section_overlap

        fused.append(
            RetrievedChunk(
                chunk=chunk,
                score=final_score,
                bm25_score=b_score,
                vector_score=v_score,
                rrf_score=rrf,
            )
        )

    fused.sort(key=lambda r: r.score, reverse=True)
    return fused[:top_k]


def retrieve(
    store: SQLiteIndexStore,
    embedder: BaseEmbedder,
    tenant_id: str,
    query: str,
    mode: str = "hybrid",
    strategy: str = "heading",
    top_k: int = 5,
) -> list[RetrievedChunk]:
    chunks_with_vecs = store.get_chunks(tenant_id=tenant_id, strategy=strategy)
    if not chunks_with_vecs:
        return []

    if mode == "bm25":
        return bm25_search(query, [c for c, _ in chunks_with_vecs], top_k=top_k)
    if mode == "vector":
        return vector_search(query, chunks_with_vecs, embedder, top_k=top_k)
    if mode == "hybrid":
        return hybrid_search(query, chunks_with_vecs, embedder, top_k=top_k)
    raise ValueError(f"Unsupported retrieval mode '{mode}'. Expected 'bm25', 'vector', or 'hybrid'.")
