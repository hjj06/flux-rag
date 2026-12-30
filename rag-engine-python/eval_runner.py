"""Automated ablation benchmark evaluating chunking and retrieval strategies."""

from __future__ import annotations

import argparse
import json
import time
from pathlib import Path

from tabulate import tabulate

from chunker import chunk_document
from embedder import LocalHashEmbedder
from index_store import SQLiteIndexStore
from parser import parse_file
from retriever import retrieve

DEFAULT_CORPUS_DIR = Path(__file__).resolve().parent.parent / "sample-corpus"
BENCHMARK_TENANT = "__eval__"


def _is_gold_hit(chunk_filename: str, chunk_text: str, item: dict) -> bool:
    if chunk_filename != item["expected_doc"]:
        return False
    haystack = chunk_text.lower()
    return any(kw.lower() in haystack for kw in item.get("expected_section_keywords", []))


def run_benchmark(
    corpus_dir: str | Path | None = None,
    dataset_path: str | Path | None = None,
) -> dict:
    corpus_path = Path(corpus_dir) if corpus_dir else DEFAULT_CORPUS_DIR
    eval_path = Path(dataset_path) if dataset_path else corpus_path / "eval_dataset.json"

    md_files = sorted(p for p in corpus_path.glob("*.md") if p.is_file())
    if not md_files:
        raise FileNotFoundError(f"No markdown corpus files found in {corpus_path}")
    dataset = json.loads(eval_path.read_text(encoding="utf-8"))

    store = SQLiteIndexStore(":memory:")
    embedder = LocalHashEmbedder(dim=384)
    try:
        chunk_counts: dict[str, int] = {}
        for strategy in ("fixed", "heading"):
            total = 0
            for idx, md_file in enumerate(md_files, start=1):
                text = parse_file(str(md_file), filename=md_file.name)
                doc_id = f"eval-{strategy}-{idx:02d}"
                chunks = chunk_document(
                    doc_id=doc_id,
                    tenant_id=BENCHMARK_TENANT,
                    filename=md_file.name,
                    text=text,
                    strategy=strategy,
                )
                vecs = embedder.embed([c.content for c in chunks])
                store.replace_document_chunks(doc_id, chunks, vecs)
                total += len(chunks)
            chunk_counts[strategy] = total

        configs = [
            ("fixed", "bm25", "Fixed + BM25 (Baseline)"),
            ("heading", "bm25", "Heading + BM25"),
            ("heading", "vector", "Heading + Vector"),
            ("heading", "hybrid", "Heading + Hybrid (RRF)"),
        ]

        results: list[dict] = []
        table_rows: list[list] = []
        n = max(1, len(dataset))

        for chunk_strategy, retrieval_mode, label in configs:
            hits_at_3 = 0
            hits_at_5 = 0
            keyword_hits_at_3 = 0
            mrr_sum = 0.0
            latency_ms_sum = 0.0

            for item in dataset:
                t0 = time.perf_counter()
                retrieved = retrieve(
                    store=store,
                    embedder=embedder,
                    tenant_id=BENCHMARK_TENANT,
                    query=item["question"],
                    mode=retrieval_mode,
                    strategy=chunk_strategy,
                    top_k=5,
                )
                latency_ms_sum += (time.perf_counter() - t0) * 1000.0

                rank_hit = 0
                for rank, res in enumerate(retrieved, start=1):
                    combined = f"{res.chunk.section_path}\n{res.chunk.content}"
                    if _is_gold_hit(res.chunk.filename, combined, item):
                        rank_hit = rank
                        break

                if 0 < rank_hit <= 3:
                    hits_at_3 += 1
                if 0 < rank_hit <= 5:
                    hits_at_5 += 1
                if rank_hit > 0:
                    mrr_sum += 1.0 / rank_hit

                top3_text = "\n".join(r.chunk.content for r in retrieved[:3]).lower()
                ans_kws = item.get("expected_answer_keywords", [])
                if ans_kws:
                    matched = sum(1 for kw in ans_kws if kw.lower() in top3_text)
                    keyword_hits_at_3 += matched / len(ans_kws)

            recall_at_3 = round(hits_at_3 / n, 4)
            recall_at_5 = round(hits_at_5 / n, 4)
            mrr = round(mrr_sum / n, 4)
            kw_hit_at_3 = round(keyword_hits_at_3 / n, 4)
            avg_latency_ms = round(latency_ms_sum / n, 2)

            entry = {
                "label": label,
                "chunkStrategy": chunk_strategy,
                "retrievalMode": retrieval_mode,
                "chunkCount": chunk_counts[chunk_strategy],
                "recallAt3": recall_at_3,
                "recallAt5": recall_at_5,
                "mrr": mrr,
                "keywordHitAt3": kw_hit_at_3,
                "avgLatencyMs": avg_latency_ms,
            }
            results.append(entry)
            table_rows.append(
                [
                    label,
                    chunk_counts[chunk_strategy],
                    f"{recall_at_3:.2%}",
                    f"{recall_at_5:.2%}",
                    f"{mrr:.4f}",
                    f"{kw_hit_at_3:.2%}",
                    f"{avg_latency_ms:.2f} ms",
                ]
            )

        headers = [
            "Strategy",
            "Chunks",
            "Recall@3",
            "Recall@5",
            "MRR",
            "KeywordHit@3",
            "Avg Latency",
        ]
        markdown_table = tabulate(table_rows, headers=headers, tablefmt="github")
        return {
            "datasetSize": len(dataset),
            "corpusDocs": len(md_files),
            "results": results,
            "markdownTable": markdown_table,
        }
    finally:
        store.close()


def main() -> None:
    arg_parser = argparse.ArgumentParser(description="Run FluxRAG ablation benchmark.")
    arg_parser.add_argument("--corpus-dir", type=str, default=None)
    arg_parser.add_argument("--dataset", type=str, default=None)
    arg_parser.add_argument("--save-report", type=str, default=None)
    args = arg_parser.parse_args()

    report = run_benchmark(corpus_dir=args.corpus_dir, dataset_path=args.dataset)
    print(f"# FluxRAG Ablation Benchmark ({report['corpusDocs']} docs, {report['datasetSize']} questions)\n")
    print(report["markdownTable"])

    if args.save_report:
        out_path = Path(args.save_report)
        out_path.parent.mkdir(parents=True, exist_ok=True)
        content = "\n".join(
            [
                "# FluxRAG 检索与切块策略消融评测报告",
                "",
                f"- **语料规模**：{report['corpusDocs']} 篇后端/系统设计技术文档",
                f"- **评测题集**：{report['datasetSize']} 道带黄金出处与关键词的问答对（`sample-corpus/eval_dataset.json`）",
                "- **向量模型**：`LocalHashEmbedder (dim=384)`（离线确定性特征哈希向量，零外部 API 依赖）",
                "",
                report["markdownTable"],
                "",
                "> 说明：本报告由 `python rag-engine-python/eval_runner.py --save-report docs/eval_report.md` 自动实测生成。",
                "",
            ]
        )
        out_path.write_text(content, encoding="utf-8")
        print(f"\nSaved report to {out_path}")


if __name__ == "__main__":
    main()
