"""Lightweight Chinese + English technical tokenizer with domain alias expansion."""

from __future__ import annotations

import re

DOMAIN_ALIASES: dict[str, str] = {
    "oom": "内存溢出",
    "gc": "垃圾回收",
    "mq": "消息队列",
    "dlq": "死信队列",
    "tx": "事务",
    "db": "数据库",
    "ttl": "过期时间",
    "b+tree": "b+树",
    "btree": "b+树",
    "stw": "停顿时间",
    "rc": "读已提交",
    "rr": "可重复读",
    "rset": "remembered",
    "icp": "索引下推",
    "outbox": "本地消息表",
    "rl": "限流",
}

_STOPWORDS: frozenset[str] = frozenset(
    {
        "的", "了", "是", "在", "和", "与", "或", "就", "都", "而", "及", "着",
        "也", "很", "到", "被", "对", "为", "以", "有", "没", "不", "这", "那",
        "之", "其", "中", "上", "下", "把", "让", "给", "从", "向", "用", "去",
        "来", "会", "要", "能", "可", "可以", "如何", "怎么", "什么", "为什么",
        "请问", "是否", "一个", "哪些", "怎样", "区别", "作用", "适合", "场景",
        "分别", "之间", "通过", "进行", "解决", "避免", "防止", "怎么办",
    }
)

_ASCII_TOKEN_RE = re.compile(r"[a-z0-9][a-z0-9_+#.-]*", re.IGNORECASE)
_CJK_RUN_RE = re.compile(r"[\u4e00-\u9fff]+")
_COMPACT_RE = re.compile(r"[\s`*_#>\[\]()（）【】「」：:；;，,。.？?！!、/\\|\"']+")


def tokenize(text: str, expand_aliases: bool = True) -> list[str]:
    """Tokenize mixed Chinese/English technical text into lexical terms."""
    if not text:
        return []
    lowered = text.lower()
    tokens: list[str] = []

    for match in _ASCII_TOKEN_RE.finditer(lowered):
        tok = match.group(0).strip(".-_")
        if len(tok) < 1:
            continue
        tokens.append(tok)
        if expand_aliases and tok in DOMAIN_ALIASES:
            tokens.append(DOMAIN_ALIASES[tok])

    for match in _CJK_RUN_RE.finditer(lowered):
        run = match.group(0)
        if len(run) == 1:
            if run not in _STOPWORDS:
                tokens.append(run)
            continue
        # Keep meaningful bigrams and unigrams for Chinese recall without heavy jieba dependency.
        for i in range(len(run) - 1):
            bg = run[i : i + 2]
            if bg not in _STOPWORDS:
                tokens.append(bg)
        for ch in run:
            if ch not in _STOPWORDS:
                tokens.append(ch)

    if expand_aliases:
        expanded: list[str] = []
        for alias_key, alias_val in DOMAIN_ALIASES.items():
            if alias_val in lowered and alias_key not in tokens:
                expanded.append(alias_key)
        tokens.extend(expanded)

    return tokens


def char_ngrams(text: str) -> list[str]:
    """Extract compact character 2-grams and 3-grams for dense hashed vectors."""
    if not text:
        return []
    compact = _COMPACT_RE.sub("", text.lower())
    grams: list[str] = []
    length = len(compact)
    for n in (2, 3):
        if length < n:
            continue
        for i in range(length - n + 1):
            grams.append(compact[i : i + n])
    return grams
