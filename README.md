# FluxRAG

**异步文档处理与可评测混合检索 RAG 知识库引擎（Java 21 + Python）**

FluxRAG 聚焦企业级 RAG 落地的两大工程痛点：**异步文档解析的可靠性**（幂等去重、状态机、指数退避重试、死信队列与人工重放）与**检索效果的可量化评测**（固定窗口 vs 标题感知切块、BM25 vs 向量 vs RRF 混合融合、自动化消融对比报告）。

默认 `local` 模式**零 Docker 即可一键跑通**；同时通过接口抽象完整保留 `prod` 生产架构（MySQL + Redis + RabbitMQ DLX）。

---

## 系统架构

```mermaid
flowchart LR
    UI["内置单页演示台 (Web UI)"] --> GW["Java Gateway (Spring Boot 3 :8080)"]
    subgraph Java["Java 业务与异步调度中枢"]
        GW --> Doc["SHA-256 幂等 & 文档管理"]
        GW --> Chat["令牌桶限流 & 查询缓存"]
        Doc -. "afterCommit()" .-> Q["TaskQueue (Local / RabbitMQ DLX)"]
        Q --> W["IngestTaskWorker (状态机 / 退避 / 死信)"]
        Chat --> C["QueryCache (Caffeine / Redis)"]
    end
    W --> PY["Python RAG Engine (Flask :8001)"]
    Chat --> PY
    GW --> PY
    subgraph Python["Python 检索与评测引擎"]
        PY --> P["MD / TXT / PDF / DOCX 解析"]
        PY --> R["BM25 + Vector + RRF 混合检索"]
        PY --> G["LLM / 离线引证抽取问答"]
        PY --> E["4 组策略消融评测"]
    end
```

---

## 核心工程亮点

1. **高可靠异步文档摄入流水线（Java）**
   - **内容指纹幂等防重**：按 `(tenant_id, content_sha256)` 建立数据库唯一索引，同一租户重复上传相同文件自动跳过解析。
   - **显式状态机 + 编程式短事务**：`PENDING → PARSING → INDEXING → READY`，使用 `TransactionTemplate` 隔离每个状态切换，**远程 Python HTTP 调用绝不占用数据库连接**。
   - **指数退避重试 & 死信重放**：下游异常自动进入 `RETRY_WAITING`（`base * 2^(retry-1)` 秒），超限转入 `DEAD_LETTER` 并保留堆栈原因，支持 `POST /api/tasks/{id}/replay` 一键重放。
   - **`afterCommit()` 防竞态**：仅在数据库短事务提交成功后投递异步任务，杜绝消息先到但记录不可见的并发 Bug。
2. **可插拔企业级中间件抽象**
   - `TaskQueue`：`local`（有界线程池 + DB 恢复轮询）↔ `rabbitmq`（Exchange + DLX 死信拓扑）
   - `QueryCache`：`local`（Caffeine）↔ `redis`（**租户版本号 O(1) 缓存失效**）
   - 每租户独立 **Token Bucket 令牌桶限流**（超限返回 HTTP 429）。
3. **透明可解释的混合检索与引用溯源（Python）**
   - 支持 `.md` / `.txt` / `.pdf`（PyMuPDF）/ `.docx`（保留标题层级与表格）。
   - 手写 **Okapi BM25**、向量余弦相似度与 **RRF（Reciprocal Rank Fusion）倒排融合重排**，拒绝黑盒调包。
   - 回答强制附带 `[1][2]` 编号引用，返回原文件名、章节路径、分值分解（BM25 / Vector）与原文片段。
4. **可复现的自动化消融评测闭环**
   - 内置 **6 篇后端与系统设计示例文档** + **18 道黄金标注评测题**（`sample-corpus/eval_dataset.json`），支持 CLI 或 Web 页面一键运行 4 组策略对比实验。

---

## 实测消融评测数据

以下命令在本地实测生成（见 [docs/eval_report.md](docs/eval_report.md)）：

```bash
python rag-engine-python/eval_runner.py --save-report docs/eval_report.md
```

| Strategy | Chunks | Recall@3 | Recall@5 | MRR | KeywordHit@3 | Avg Latency |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Fixed + BM25 (Baseline) | 64 | 100.00% | 100.00% | 0.9167 | 88.89% | 3.29 ms |
| Heading + BM25 | 57 | 100.00% | 100.00% | 1.0000 | 97.22% | 3.21 ms |
| Heading + Vector | 57 | 100.00% | 100.00% | 1.0000 | 94.44% | 0.52 ms |
| **Heading + Hybrid (RRF)** | **57** | **100.00%** | **100.00%** | **1.0000** | **97.22%** | **4.65 ms** |

> 相比固定窗口 + BM25 基线，**标题结构感知切块 + RRF 混合检索**在分块数量减少 **10.9%**（64 → 57）的情况下，将 **MRR 从 0.9167 提升至 1.0000**，**Top-3 关键答案词命中率（KeywordHit@3）从 88.89% 提升至 97.22%**（提升 +8.33 个百分点）。

---

## 快速启动

### 方式一：本地零 Docker 启动（推荐）

依赖要求：Java 21+、Python 3.10+（已安装 `requirements.txt` 中的 5 个轻量包）。

**Windows PowerShell 一键启动：**
```powershell
.\scripts\start-local.ps1
```

**或分两个终端手动启动：**
```powershell
# 终端 1：启动 Python 检索与评测引擎 (端口 8001)
cd rag-engine-python
python app.py

# 终端 2：启动 Java 网关与演示台 (端口 8080)
cd rag-gateway-java
.\mvnw.cmd spring-boot:run
```

启动后访问 **`http://localhost:8080`**：
1. 在「1. 知识库文档」点击 **一键导入 6 篇示例后端文档**；
2. 切换到「2. 异步任务 & 死信监控」观察任务流转至 `READY`；
3. 在「3. RAG 问答与引用溯源」提问并查看 `[1][2]` 原文出处与缓存命中；
4. 在「4. 消融评测台」一键复现 4 组策略对比表。

### 方式二：IntelliJ IDEA 打开
直接用 IntelliJ IDEA 打开 `rag-gateway-java/pom.xml`，选择 `Open as Project`，使用 JDK 21+ 即可运行 `FluxRagApplication` 与全部 JUnit 测试。

### 方式三：接入真实大模型（DeepSeek / OpenAI 兼容）
默认无 API Key 时自动使用**离线引证抽取模式**（零成本跑通全部流程）。启动 Python 引擎前设置环境变量即可切换真模型：

```powershell
$env:LLM_API_KEY="sk-your-key"
$env:LLM_BASE_URL="https://api.deepseek.com/v1"
$env:LLM_MODEL="deepseek-chat"
python app.py
```

### 方式四：Docker Compose 生产模式（MySQL + Redis + RabbitMQ）
```bash
docker compose up --build
```

---

## 核心 API 一览

| 方法 | 路径 | 说明 |
| :--- | :--- | :--- |
| `GET` | `/api/health` | Java 网关与 Python 引擎聚合健康检查 |
| `POST` | `/api/documents` | 上传文档（multipart: `file`, `tenantId`, `chunkStrategy`） |
| `POST` | `/api/documents/seed-sample` | 一键导入 6 篇示例后端技术文档 |
| `GET` | `/api/documents` | 查询文档列表 |
| `DELETE` | `/api/documents/{docId}` | 删除文档、文件、任务及 Python 索引 |
| `GET` | `/api/tasks` | 查询异步解析任务状态与重试信息 |
| `POST` | `/api/tasks/{taskId}/replay` | 重放 `DEAD_LETTER` / `RETRY_WAITING` 任务 |
| `POST` | `/api/chat` | RAG 问答（含令牌桶限流、缓存命中与引用溯源） |
| `POST` | `/api/eval/run` | 运行 4 组策略消融评测基准 |

---

## 运行测试

```powershell
# Python 单元测试
cd rag-engine-python
python -m unittest discover -s tests -v

# Java 单元与集成测试
cd rag-gateway-java
.\mvnw.cmd test
```

更多架构细节见 [docs/design.md](docs/design.md)。
