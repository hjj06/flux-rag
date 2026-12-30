# FluxRAG 系统架构设计文档

## 1. 设计目标与技术选型

FluxRAG 是一个面向后端技术文档与企业知识库的**异步文档处理与可评测混合检索 RAG 引擎**。采用 **Java + Python 双服务轻内核架构**：

- **Java（Spring Boot 3.4 / Java 21 目标）**：负责业务 API、多租户隔离、SHA-256 文档指纹幂等、异步解析状态机（重试 / 退避 / 死信 / 人工重放）、令牌桶限流与问答缓存。
- **Python（Flask + numpy + pymupdf + python-docx）**：负责多格式文档解析（`.md/.txt/.pdf/.docx`）、两种切块策略（`fixed` vs `heading`）、自研 BM25 + 向量相似度 + RRF 融合检索、引用溯源生成与自动化消融评测。

### 为什么支持 `local` / `prod` 双模式

| 抽象接口 | `local`（默认 · 零 Docker） | `prod`（`docker-compose.yml`） |
| :--- | :--- | :--- |
| 数据库 | H2 文件库（MySQL 兼容模式） | MySQL 8.0 |
| `TaskQueue` | `LocalTaskQueue`（有界线程池 + DB 轮询恢复） | `RabbitMqTaskQueue`（Exchange + DLX 死信队列） |
| `QueryCache` | `CaffeineQueryCache`（进程内 LRU + TTL） | `RedisQueryCache`（租户版本号 O(1) 失效） |
| 向量检索 | `LocalHashEmbedder`（384 维特征哈希，零依赖） | 可配置 OpenAI 兼容 Embedding API |
| 答案生成 | 离线引证抽取模式（无 API Key 可跑通） | 配置 `LLM_API_KEY` 即切 DeepSeek / OpenAI |

## 2. 系统架构图

```mermaid
flowchart LR
    UI["内置单页演示台 (index.html)"] --> GW["Java Gateway (Spring Boot 3 :8080)"]
    subgraph JavaCore["Java 业务与异步调度中枢"]
        GW --> DocSvc["DocumentService (SHA-256 幂等)"]
        GW --> ChatSvc["ChatService (令牌桶 + 缓存)"]
        DocSvc --> DB[("H2 / MySQL")]
        DocSvc -. "afterCommit()" .-> Q["TaskQueue (Local / RabbitMQ)"]
        Q --> Worker["IngestTaskWorker (状态机 + 退避重试)"]
        Worker --> DB
        ChatSvc --> Cache["QueryCache (Caffeine / Redis)"]
    end
    Worker -- "HTTP POST /internal/ingest" --> Py["Python RAG Engine (Flask :8001)"]
    ChatSvc -- "HTTP POST /internal/query" --> Py
    GW -- "HTTP POST /internal/eval/run" --> Py
    subgraph PyCore["Python 检索与评测引擎"]
        Py --> Parse["Parser (MD/TXT/PDF/DOCX)"]
        Parse --> Chunk["Chunker (Fixed vs Heading)"]
        Chunk --> Store[("SQLite 分块与向量索引")]
        Py --> Ret["Retriever (BM25 + Vector + RRF)"]
        Py --> Gen["Generator (LLM / 离线引证抽取)"]
        Py --> Eval["EvalRunner (4 组消融对比)"]
    end
```

## 3. 异步解析任务状态机

```mermaid
stateDiagram-v2
    [*] --> PENDING : 文档上传 & 事务提交
    PENDING --> PARSING : Worker 认领任务
    PARSING --> INDEXING : 提交 Python 解析与向量化
    INDEXING --> READY : 索引完成 + 失效租户缓存
    PARSING --> RETRY_WAITING : 下游异常且 retryCount < maxRetries
    INDEXING --> RETRY_WAITING : 下游超时/报错
    RETRY_WAITING --> PARSING : 到达指数退避 nextRetryAt
    RETRY_WAITING --> DEAD_LETTER : retryCount >= maxRetries
    DEAD_LETTER --> PENDING : POST /api/tasks/{id}/replay
    READY --> [*]
```

## 4. 核心工程决策与权衡

1. **为什么使用 `TransactionTemplate` 而非同类 `@Transactional`**：
   - 在 `IngestTaskWorker` 中，状态流转（`PENDING → PARSING → INDEXING → READY`）不能包裹远程 HTTP 调用，否则会长时间占用数据库连接池；同时同类内部方法调用会绕过 Spring AOP 代理。使用显式 `TransactionTemplate` 保证每次状态切换是独立短事务，HTTP 调用完全在事务外执行。
2. **为什么在 `afterCommit()` 中投递异步任务**：
   - 防止主事务尚未提交时异步 Worker 已经开始查询 `ingest_task` / `rag_document` 记录导致查不到数据（经典事务-消息竞态问题）。
3. **为什么采用 RRF 融合而非直接加权 BM25 与 Cosine 分数**：
   - BM25 分数无界（典型 1~20+），而余弦相似度位于 `[-1, 1]`，直接线性相加容易被单一量纲主导；RRF（Reciprocal Rank Fusion）仅依赖名次倒数融合，鲁棒且无需繁琐归一化调参。
4. **为什么 Redis 缓存采用租户版本号失效**：
   - 当某租户新增/删除/更新文档时，传统 `KEYS pattern` 或 `SCAN` 删缓存开销大且易阻塞 Redis；通过维护 `fluxrag:qcache:ver:{tenantId}` 递增版本号即可实现 **O(1)** 逻辑失效，旧键交由 TTL 自动淘汰。
5. **为什么禁用 Lombok**：
   - 使用 Java 21 `record` 作为 DTO、手写精简 Entity getter/setter，彻底避开高版本 JDK（如 JDK 25）下的编译期注解处理器兼容问题。

## 5. 核心数据库表设计

- `rag_document`：`id`, `tenant_id`, `filename`, `content_sha256`, `file_path`, `file_size`, `chunk_strategy`, `chunk_count`, `status`, `created_at`, `updated_at`（唯一约束 `uk_doc_tenant_sha256 (tenant_id, content_sha256)`）
- `ingest_task`：`id`, `doc_id`, `tenant_id`, `filename`, `status`, `retry_count`, `max_retries`, `next_retry_at`, `error_message`, `parse_ms`, `index_ms`, `created_at`, `updated_at`（索引 `idx_task_status_retry (status, next_retry_at)`）
- `chat_log`：`id`, `tenant_id`, `question`, `answer`, `retrieval_mode`, `chunk_strategy`, `answer_mode`, `cache_hit`, `latency_ms`, `citations_json`, `created_at`
