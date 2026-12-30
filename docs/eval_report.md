# FluxRAG 检索与切块策略消融评测报告

- **语料规模**：6 篇后端/系统设计技术文档
- **评测题集**：18 道带黄金出处与关键词的问答对（`sample-corpus/eval_dataset.json`）
- **向量模型**：`LocalHashEmbedder (dim=384)`（离线确定性特征哈希向量，零外部 API 依赖）

| Strategy                |   Chunks | Recall@3   | Recall@5   |    MRR | KeywordHit@3   | Avg Latency   |
|-------------------------|----------|------------|------------|--------|----------------|---------------|
| Fixed + BM25 (Baseline) |       64 | 100.00%    | 100.00%    | 0.9167 | 88.89%         | 3.29 ms       |
| Heading + BM25          |       57 | 100.00%    | 100.00%    | 1      | 97.22%         | 3.21 ms       |
| Heading + Vector        |       57 | 100.00%    | 100.00%    | 1      | 94.44%         | 0.52 ms       |
| Heading + Hybrid (RRF)  |       57 | 100.00%    | 100.00%    | 1      | 97.22%         | 4.65 ms       |

> 说明：本报告由 `python rag-engine-python/eval_runner.py --save-report docs/eval_report.md` 自动实测生成。
