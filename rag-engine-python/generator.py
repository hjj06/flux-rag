"""Grounded answer generator with OpenAI/DeepSeek compatibility and offline extractive fallback."""

from __future__ import annotations

import json
import logging
import os
import re
import urllib.request

from retriever import RetrievedChunk
from tokenizer import tokenize

logger = logging.getLogger(__name__)

_SENTENCE_RE = re.compile(r"[^\n。！？；]+[。！？；]?")
_MIN_OFFLINE_SCORE = 0.005


def _build_citations(retrieved: list[RetrievedChunk]) -> list[dict]:
    citations: list[dict] = []
    for idx, item in enumerate(retrieved, start=1):
        snippet = item.chunk.content.strip()
        if len(snippet) > 220:
            snippet = snippet[:220].rstrip() + "..."
        citations.append(
            {
                "index": idx,
                "chunkId": item.chunk.chunk_id,
                "docId": item.chunk.doc_id,
                "filename": item.chunk.filename,
                "sectionPath": item.chunk.section_path,
                "score": round(float(item.score), 4),
                "bm25Score": round(float(item.bm25_score), 4),
                "vectorScore": round(float(item.vector_score), 4),
                "snippet": snippet,
            }
        )
    return citations


def _offline_extractive_answer(question: str, retrieved: list[RetrievedChunk]) -> str:
    if not retrieved or retrieved[0].score < _MIN_OFFLINE_SCORE:
        return "知识库中未检索到与该问题足够相关的内容，请尝试补充相关文档或换个问法。"

    q_terms = set(tokenize(question))
    bullets: list[str] = []
    for idx, item in enumerate(retrieved[:3], start=1):
        body = re.sub(r"^【[^】]+】\s*", "", item.chunk.content.strip())
        sentences = [s.strip(" -#*\t") for s in _SENTENCE_RE.findall(body) if len(s.strip(" -#*\t")) >= 8]
        if not sentences:
            picked = body[:140].strip()
        else:
            scored_sents: list[tuple[float, str]] = []
            for sent in sentences:
                s_terms = set(tokenize(sent))
                overlap = len(q_terms & s_terms)
                # Slightly favor informative medium-length sentences.
                bonus = 0.2 if 20 <= len(sent) <= 140 else 0.0
                scored_sents.append((overlap + bonus, sent))
            scored_sents.sort(key=lambda pair: pair[0], reverse=True)
            picked = scored_sents[0][1]
            if len(picked) > 160:
                picked = picked[:160].rstrip() + "..."
        bullets.append(f"- {picked} [{idx}]")

    header = "基于当前知识库检索到的证据片段（离线引证抽取模式），核心要点如下："
    return "\n".join([header, *bullets])


def _call_openai_compatible_llm(question: str, retrieved: list[RetrievedChunk]) -> str:
    api_key = os.getenv("LLM_API_KEY", "").strip()
    base_url = os.getenv("LLM_BASE_URL", "https://api.deepseek.com/v1").strip().rstrip("/")
    model = os.getenv("LLM_MODEL", "deepseek-chat").strip()

    context_blocks = [
        f"[{idx}] 来源: {item.chunk.filename} | 章节: {item.chunk.section_path}\n{item.chunk.content}"
        for idx, item in enumerate(retrieved[:5], start=1)
    ]
    context_text = "\n\n".join(context_blocks)
    system_prompt = (
        "你是一个严谨的企业级技术知识库助手。"
        "你必须严格依据提供的参考片段回答问题，禁止编造未提及的事实；"
        "在关键结论后使用 [1]、[2] 这样的引用编号标明出处；"
        "若参考片段不足以回答，请直接说明。"
    )
    user_prompt = f"参考片段：\n{context_text}\n\n问题：{question}"

    payload = json.dumps(
        {
            "model": model,
            "temperature": 0.1,
            "messages": [
                {"role": "system", "content": system_prompt},
                {"role": "user", "content": user_prompt},
            ],
        }
    ).encode("utf-8")

    req = urllib.request.Request(
        f"{base_url}/chat/completions",
        data=payload,
        method="POST",
        headers={
            "Content-Type": "application/json",
            "Authorization": f"Bearer {api_key}",
        },
    )
    with urllib.request.urlopen(req, timeout=30) as resp:
        data = json.loads(resp.read().decode("utf-8"))
    return str(data["choices"][0]["message"]["content"]).strip()


def generate_answer(question: str, retrieved_chunks: list[RetrievedChunk]) -> dict:
    """Generate a grounded answer with numbered citations."""
    citations = _build_citations(retrieved_chunks)
    if not retrieved_chunks:
        return {
            "answer": "知识库暂无可用文档，请先上传文档或一键导入示例知识库。",
            "mode": "offline-extractive",
            "citations": [],
        }

    api_key = os.getenv("LLM_API_KEY", "").strip()
    if api_key:
        try:
            answer = _call_openai_compatible_llm(question, retrieved_chunks)
            return {"answer": answer, "mode": "llm-grounded", "citations": citations}
        except Exception as exc:
            logger.warning("LLM generation failed (%s); falling back to offline extractive mode", exc)
            return {
                "answer": _offline_extractive_answer(question, retrieved_chunks),
                "mode": "offline-extractive-fallback",
                "citations": citations,
            }

    return {
        "answer": _offline_extractive_answer(question, retrieved_chunks),
        "mode": "offline-extractive",
        "citations": citations,
    }
