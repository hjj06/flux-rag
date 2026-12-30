"""Embedding providers: deterministic offline hash embedder & OpenAI-compatible API."""

from __future__ import annotations

import hashlib
import json
import logging
import os
import urllib.request
from abc import ABC, abstractmethod

import numpy as np

from tokenizer import char_ngrams, tokenize

logger = logging.getLogger(__name__)


class BaseEmbedder(ABC):
    @property
    @abstractmethod
    def dim(self) -> int: ...

    @abstractmethod
    def embed(self, texts: list[str]) -> np.ndarray: ...


def _stable_bucket(token: str, dim: int) -> tuple[int, float]:
    digest = hashlib.blake2b(token.encode("utf-8"), digest_size=8).digest()
    val = int.from_bytes(digest, "little", signed=False)
    bucket = val % dim
    sign = 1.0 if ((val >> 63) & 1) == 0 else -1.0
    return bucket, sign


class LocalHashEmbedder(BaseEmbedder):
    """Zero-dependency L2-normalized feature-hashing dense embedder."""

    def __init__(self, dim: int = 384) -> None:
        self._dim = dim

    @property
    def dim(self) -> int:
        return self._dim

    def embed(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self._dim), dtype=np.float32)

        matrix = np.zeros((len(texts), self._dim), dtype=np.float32)
        for row_idx, text in enumerate(texts):
            vec = matrix[row_idx]
            lex_tokens = tokenize(text, expand_aliases=False)
            expanded_tokens = tokenize(text, expand_aliases=True)
            grams = char_ngrams(text)

            for tok in lex_tokens:
                b, s = _stable_bucket(f"t:{tok}", self._dim)
                vec[b] += s * 1.5
            for tok in expanded_tokens[len(lex_tokens) :]:
                b, s = _stable_bucket(f"a:{tok}", self._dim)
                vec[b] += s * 1.2
            for gram in grams:
                b, s = _stable_bucket(f"g:{gram}", self._dim)
                vec[b] += s * 0.6

            norm = float(np.linalg.norm(vec))
            if norm > 1e-8:
                vec /= norm
        return matrix


class OpenAICompatibleEmbedder(BaseEmbedder):
    """Optional remote embedding provider using OpenAI-compatible /v1/embeddings."""

    def __init__(
        self,
        api_key: str,
        base_url: str,
        model: str = "text-embedding-3-small",
        fallback: BaseEmbedder | None = None,
    ) -> None:
        self._api_key = api_key
        self._base_url = base_url.rstrip("/")
        self._model = model
        self._fallback = fallback or LocalHashEmbedder()
        self._dim = self._fallback.dim

    @property
    def dim(self) -> int:
        return self._dim

    def embed(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self._dim), dtype=np.float32)

        endpoint = f"{self._base_url}/embeddings"
        payload = json.dumps({"model": self._model, "input": texts}).encode("utf-8")
        req = urllib.request.Request(
            endpoint,
            data=payload,
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Authorization": f"Bearer {self._api_key}",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                data = json.loads(resp.read().decode("utf-8"))
            items = sorted(data["data"], key=lambda x: x["index"])
            matrix = np.asarray([item["embedding"] for item in items], dtype=np.float32)
            norms = np.linalg.norm(matrix, axis=1, keepdims=True)
            norms = np.where(norms > 1e-8, norms, 1.0)
            matrix = matrix / norms
            self._dim = int(matrix.shape[1])
            return matrix
        except Exception as exc:
            logger.warning("Remote embedding failed (%s), falling back to local hash embedder", exc)
            return self._fallback.embed(texts)


def get_embedder() -> BaseEmbedder:
    """Select remote embedding API when configured, otherwise deterministic local hash embedder."""
    api_key = os.getenv("EMBEDDING_API_KEY", "").strip()
    base_url = os.getenv("EMBEDDING_BASE_URL", "").strip()
    if api_key and base_url:
        model = os.getenv("EMBEDDING_MODEL", "text-embedding-3-small").strip()
        return OpenAICompatibleEmbedder(api_key=api_key, base_url=base_url, model=model)
    return LocalHashEmbedder(dim=384)
