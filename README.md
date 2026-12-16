# Project EKA — Enterprise Knowledge Assistant

A multi-tenant, on-premises Retrieval-Augmented Generation (RAG) backend built with Spring Boot 3.5, Spring AI, and Hexagonal Architecture. It ingests enterprise documents asynchronously, indexes them across PostgreSQL full-text search and Weaviate vector search, and serves grounded, citation-validated answers using local Ollama models with zero external LLM API dependencies.

---

## Key Features

- **Hexagonal Architecture (Ports & Adapters):** Pure Java `domain` layer with zero Spring, JPA, or AI framework dependencies, enforced at build time by 11 ArchUnit rules.
- **Asynchronous Document Ingestion:** Multipart uploads (`POST /api/v1/documents`) sniff MIME types via Apache Tika, store files under generated IDs, return `202 Accepted`, and process `PENDING -> PROCESSING -> INDEXED | FAILED` on `ingestionExecutor`.
- **Recoverable Deletion & Drift Reconciliation:** Document deletion marks `DELETING`, removes Weaviate vectors, raw files, and database rows; a scheduled reconciliation job uses a PostgreSQL advisory lock, grace period, and capped retries.
- **Hybrid Retrieval (`ts_rank` + Vector ANN + RRF):** Combines PostgreSQL full-text search (`ts_rank` with GIN index) and Weaviate `DocumentChunk` vector search (`nomic-embed-text`) via configurable Reciprocal Rank Fusion (`app.retrieval.rrf-k`), with tenant and classification filters pushed down before top-K selection.
- **Grounded Generation & Guardrails:** Supports optional query rewriting, HyDE, and LLM reranking; enforces context token budgets, input/output guardrails, `<think>` reasoning stripping, and citation marker validation against retrieved chunks.
- **Bounded Conversation Memory:** Loads only the configured last `N` messages (`app.conversation.memory-window-size`) per turn and returns paginated conversation summaries (`GET /api/v1/conversations`).
- **Security & Audit Logging:** HS256 JWT access tokens, persisted refresh tokens with revocation, immediate token rejection on deactivated users, BCrypt (`>= 12`) password hashing, normalized case-insensitive unique emails, trusted-proxy-aware login rate limiting, and persisted security audit logs.
- **Observability & Operations:** Actuator health/readiness probes (`db`, `ollama`, `weaviate`), Prometheus/Micrometer metrics (`eka.llm.*`, `eka.ingestion.*`, `eka.reconciliation.*`), correlation IDs (`X-Correlation-Id`), ECS JSON console logging, HikariCP tuning, and graceful shutdown.

---

## System Architecture & End-to-End Flow

### High-Level Architecture

```mermaid
flowchart TD
    Client["API Client / Swagger UI"] --> API["API Layer (Controllers, JWT & Rate-Limit Filters)"]
    API --> App["Application Layer (Use Cases, RAG Orchestration, Async Ingestion)"]
    App --> Domain["Domain Layer (Aggregates, Policies, Port Interfaces - Pure Java)"]
    App --> Infra["Infrastructure Layer (Adapters)"]
    Infra --> PG[("PostgreSQL 16 + Flyway (Metadata, ts_rank FTS, Audit, Sessions)")]
    Infra --> WV[("Weaviate 1.25 (DocumentChunk Vector Store)")]
    Infra --> OL["Ollama (nomic-embed-text & qwen3)"]
    Infra --> FS["Local File Storage (/data/documents)"]
```

### Core Ingestion & RAG Query Flow

```mermaid
sequenceDiagram
    participant U as Client
    participant API as Document / Conversation API
    participant W as Ingestion Worker
    participant PG as PostgreSQL
    participant WV as Weaviate
    participant OL as Ollama

    U->>API: POST /api/v1/documents (multipart file)
    API->>PG: Persist PENDING document & audit log
    API-->>U: 202 Accepted (documentId)
    W->>OL: Generate chunk embeddings (nomic-embed-text)
    W->>WV: Upsert DocumentChunk vectors
    W->>PG: Save chunks (tsvector) & mark INDEXED

    U->>API: POST /api/v1/conversations/{id}/messages
    API->>PG: Load last N messages & run ts_rank FTS (INDEXED only)
    API->>WV: Run vector ANN search (tenant + classification filter)
    API->>API: RRF fusion + token-budgeted context assembly
    API->>OL: Generate answer (qwen3)
    API->>API: Strip reasoning, validate citations & guardrails
    API->>PG: Append user + assistant messages
    API-->>U: 200 OK (cited answer)
```

---

## Tech Stack

| Layer | Technologies |
|---|---|
| **Backend** | Java 21, Spring Boot 3.5.16, Spring Web, Spring Data JPA, Spring Security, Spring Validation, Springdoc OpenAPI 2.10.2 |
| **Database & Search** | PostgreSQL 16 (`ts_rank` full-text search + GIN index), Flyway (`V001`–`V022`), HikariCP, Weaviate 1.25.0 (gRPC 1.75.0) |
| **AI & Document Processing** | Spring AI 1.1.8, Ollama (`qwen3` chat, `nomic-embed-text` embeddings), Apache Tika 4.3.0 |
| **Security & Observability** | JJWT 0.13.0 (HS256), BCrypt, Spring Boot Actuator, Micrometer + Prometheus, ECS structured logging |
| **Build, Quality & DevOps** | Gradle 8.13, JUnit 5, ArchUnit 1.5.1, Testcontainers, JaCoCo 0.8.12, Docker & Docker Compose, GitHub Actions |

---

## Project Structure

```text
.
├── .github/
│   ├── workflows/build.yml        # CI pipeline: tests, JaCoCo, Docker, consumer smoke
│   └── dependabot.yml             # Automated Gradle & Actions dependency updates
├── docs/                          # Architecture, dependency roadmap, and release docs
├── platform-smoke/                # External consumer project verifying library JAR
├── src/main/
│   ├── java/com/mudassirshahzad/eka/
│   │   ├── api/                   # REST controllers, DTOs, security filters, OpenAPI
│   │   ├── application/           # Use cases, RAG orchestration, ingestion, reconciliation
│   │   ├── domain/                # Pure Java aggregates, value objects, ports
│   │   └── infrastructure/        # Postgres, Weaviate, Ollama, Tika, storage adapters
│   └── resources/
│       ├── application.yml        # Base, dev, and test Spring configuration
│       ├── db/migration/          # Flyway SQL migrations (V001–V022)
│       └── prompts/               # System prompt templates
├── src/test/java/                 # Unit, ArchUnit, and Testcontainers (*IT) suites
├── build.gradle                   # Dependencies, JaCoCo gate, dual-JAR publishing
├── Dockerfile                     # Multi-stage, non-root runtime image with healthcheck
└── docker-compose.yml             # Postgres, Weaviate, Ollama, and app stack
```

---

## Getting Started (Local Setup)

### Prerequisites

- **Java 21** (Temurin or OpenJDK 21)
- **Gradle 8.13** (for local builds without Docker)
- **Docker & Docker Compose** (required for running the full stack and `*IT` Testcontainers suites)

### 1. Clone and Start with Docker Compose

```bash
git clone https://github.com/Abhishek-Sirugudu/EKA.git
cd EKA

# Start PostgreSQL, Weaviate, Ollama, and the EKA app
docker compose up -d --build

# Pull required Ollama models (first run only)
docker exec eka-ollama ollama pull nomic-embed-text
docker exec eka-ollama ollama pull qwen3

# Verify application readiness (exposed on host port 8081; Weaviate uses 8080)
curl -fsS http://localhost:8081/actuator/health/readiness
```

### 2. Run Locally with Gradle (`dev` profile)

Ensure PostgreSQL, Weaviate, and Ollama are running (for example via `docker compose up -d postgres weaviate ollama`), then start the application:

```bash
gradle bootRun --args='--spring.profiles.active=dev'
```

### 3. Run Tests and Coverage Verification

```bash
# Unit & ArchUnit tests + JaCoCo coverage report & verification (>= 68% line coverage)
gradle test --tests="*Test" jacocoTestReport jacocoTestCoverageVerification

# Full build including Testcontainers integration tests (*IT, requires Docker)
gradle clean build jacocoTestReport jacocoTestCoverageVerification
```

### Environment Variables

All environment variables map to `src/main/resources/application.yml`:

| Variable | Description | Required? | Example |
|---|---|---|---|
| `SERVER_PORT` | HTTP port inside container / local run | No | `8080` |
| `SHUTDOWN_TIMEOUT` | Graceful shutdown phase timeout | No | `30s` |
| `DB_URL` | PostgreSQL JDBC connection URL | No | `jdbc:postgresql://localhost:5432/project_eka` |
| `DB_USERNAME` | PostgreSQL username | No | `ka_user` |
| `DB_PASSWORD` | PostgreSQL password | Yes (outside `dev`/`test`) | `change-me-strong-password` |
| `HIKARI_MAX_POOL_SIZE` | HikariCP maximum connection pool size | No | `20` |
| `HIKARI_MIN_IDLE` | HikariCP minimum idle connections | No | `5` |
| `JWT_SECRET_KEY` | HS256 signing secret (>= 32 bytes) | Yes (outside `dev`/`test`) | `replace-with-at-least-32-byte-secret-key` |
| `JWT_ACCESS_EXPIRY_MS` | Access token TTL in milliseconds | No | `900000` |
| `JWT_REFRESH_EXPIRY_MS` | Refresh token TTL in milliseconds | No | `604800000` |
| `BCRYPT_STRENGTH` | BCrypt hashing cost (`12`–`31`) | No | `12` |
| `LOGIN_RATE_LIMIT_PER_MINUTE` | Max login attempts per IP per minute | No | `10` |
| `TRUSTED_PROXIES` | Comma-separated proxy IPs for `X-Forwarded-For` | No | `10.0.0.1,10.0.0.2` |
| `MAX_REQUEST_BODY_BYTES` | Max non-upload request body bytes | No | `1048576` |
| `MAX_UPLOAD_FILE_BYTES` | Max uploaded document size in bytes | No | `104857600` |
| `DOCUMENT_STORAGE_ROOT` | Filesystem directory for uploaded documents | No | `/data/documents` |
| `OLLAMA_URL` | Ollama server base URL | No | `http://localhost:11434` |
| `OLLAMA_CHAT_MODEL` | Ollama chat generation model | No | `qwen3` |
| `OLLAMA_EMBEDDING_MODEL` | Ollama embedding model | No | `nomic-embed-text` |
| `WEAVIATE_SCHEME` | Weaviate URL scheme (`http` or `https`) | No | `http` |
| `WEAVIATE_HOST` | Weaviate host and port | No | `localhost:8080` |
| `WEAVIATE_API_KEY` | Optional Weaviate API key | No | `weaviate-api-key` |
| `WEAVIATE_CONNECT_TIMEOUT_SECONDS` | Weaviate client connect timeout (seconds) | No | `5` |
| `WEAVIATE_CONNECTION_REQUEST_TIMEOUT_SECONDS` | Weaviate pool request timeout (seconds) | No | `5` |
| `WEAVIATE_READ_TIMEOUT_SECONDS` | Weaviate client read timeout (seconds) | No | `20` |
| `RETRIEVAL_RRF_K` | Reciprocal Rank Fusion smoothing constant | No | `60` |
| `RERANK_ENABLED` | Enable LLM reranking stage (`true`/`false`) | No | `false` |
| `RERANK_MAX_CANDIDATES` | Max candidates passed to reranker | No | `20` |
| `HYDE_ENABLED` | Enable HyDE query expansion (`true`/`false`) | No | `false` |
| `RECONCILIATION_BATCH_SIZE` | Max chunks reconciled per pass | No | `100` |
| `RECONCILIATION_INITIAL_DELAY_MS` | Initial delay before reconciliation job starts | No | `300000` |
| `RECONCILIATION_INTERVAL_MS` | Interval between reconciliation passes | No | `900000` |
| `RECONCILIATION_GRACE_PERIOD_SECONDS` | Min document age before reconciliation | No | `60` |
| `RECONCILIATION_MAX_RETRIES` | Max reconciliation retries before `FAILED` | No | `3` |
| `SESSION_PURGE_INITIAL_DELAY_MS` | Initial delay before expired-session purge | No | `3600000` |
| `SESSION_PURGE_INTERVAL_MS` | Interval between expired-session purges | No | `3600000` |
| `MAX_INPUT_LENGTH` | Max prompt query length (guardrails) | No | `10000` |
| `MANAGEMENT_PORT` | Optional separate port for Actuator endpoints | No | `8081` |

---

## API Endpoints

Interactive API docs are available via Springdoc OpenAPI at `GET /swagger-ui.html` and `GET /v3/api-docs`.

| Method | Route | Purpose |
|---|---|---|
| `POST` | `/api/v1/admin/bootstrap` | Bootstrap initial tenant admin user |
| `POST` | `/api/v1/admin/users` | Create a user within the admin's tenant (`ADMIN`) |
| `GET` | `/api/v1/admin/users/{userId}` | Get user details within tenant (`ADMIN`) |
| `POST` | `/api/v1/admin/users/{userId}/deactivate` | Deactivate user and revoke active sessions (`ADMIN`) |
| `POST` | `/api/v1/auth/login` | Authenticate and issue JWT access + refresh tokens |
| `POST` | `/api/v1/auth/refresh` | Rotate refresh token and issue new access token |
| `POST` | `/api/v1/auth/logout` | Revoke active refresh session |
| `POST` | `/api/v1/documents` | Upload document asynchronously (`202 Accepted`) |
| `GET` | `/api/v1/documents` | List tenant documents (paginated) |
| `GET` | `/api/v1/documents/{documentId}` | Get document metadata and ingestion status |
| `DELETE` | `/api/v1/documents/{documentId}` | Delete document, vectors, and stored file |
| `POST` | `/api/v1/conversations` | Create a new conversation |
| `GET` | `/api/v1/conversations` | List current user's conversations (paginated summaries) |
| `GET` | `/api/v1/conversations/{conversationId}` | Get conversation details |
| `POST` | `/api/v1/conversations/{conversationId}/messages` | Send question and receive cited RAG answer |
| `DELETE` | `/api/v1/conversations/{conversationId}` | Delete conversation |
| `GET` | `/actuator/health/readiness` | Readiness probe (`db`, `ollama`, `weaviate`) |
| `GET` | `/actuator/prometheus` | Prometheus metrics scrape endpoint (JWT-protected) |
