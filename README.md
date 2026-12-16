<div align="center">

<img src="docs/images/banner.svg" alt="Project EKA — Enterprise Knowledge Assistant" width="900"/>

# Project EKA — Enterprise Knowledge Assistant

*An enterprise Retrieval-Augmented Generation (RAG) platform built with Hexagonal Architecture, Spring Boot 3.5, Spring AI, and on-premises models — with multi-tenancy, classification-based access control, and zero external LLM API dependencies.*

[![CI](https://img.shields.io/github/actions/workflow/status/Abhishek-Sirugudu/EKA/build.yml?branch=main&style=flat-square&logo=githubactions&logoColor=white&label=CI)](https://github.com/Abhishek-Sirugudu/EKA/actions/workflows/build.yml)
[![Java](https://img.shields.io/badge/Java-21-ED8B00?style=flat-square&logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-3.5.16-6DB33F?style=flat-square&logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![Tests](https://img.shields.io/badge/unit_tests-833_passing-22c55e?style=flat-square)](.github/workflows/build.yml)
[![ArchUnit](https://img.shields.io/badge/ArchUnit-11_rules-16a34a?style=flat-square)](src/test/java/com/mudassirshahzad/eka/architecture/HexagonalArchitectureTest.java)
[![License](https://img.shields.io/badge/license-Apache_2.0-64748b?style=flat-square)](LICENSE)

</div>

---

## Implemented Features

- **Hexagonal Architecture (Ports & Adapters)** — pure Java `domain/` layer with zero Spring/JPA/AI imports, enforced at build time by 11 ArchUnit rules.
- **Asynchronous Document Ingestion** — `POST /api/v1/documents` validates MIME types via Apache Tika 4.3.0 content sniffing, stores files under generated IDs, returns `202 Accepted`, and processes `PENDING → PROCESSING → INDEXED | FAILED` on `ingestionExecutor`.
- **Recoverable Deletion & Reconciliation** — document deletion marks `DELETING`, removes Weaviate vectors, raw files, and DB rows; scheduled reconciliation uses a PostgreSQL advisory lock, grace period, and capped retries.
- **Hybrid Retrieval (`ts_rank` + Vector ANN + RRF)** — PostgreSQL full-text search (`ts_rank` with GIN index) combined with Weaviate `DocumentChunk` vector search (`nomic-embed-text`) via configurable Reciprocal Rank Fusion (`app.retrieval.rrf-k`). Tenant and classification filters are pushed into both stores before top-K selection.
- **Grounded Generation & Guardrails** — optional query rewriting, optional HyDE, optional LLM reranking, token-budgeted context assembly, input/output guardrails, `<think>` reasoning stripping, and citation marker validation against retrieved chunks.
- **Bounded Conversation Memory & Paginated Lists** — turns load only the configured last `N` messages (`app.conversation.memory-window-size`) and append new messages without loading the full aggregate; `GET /api/v1/conversations` returns paginated summaries (`id`, `title`, `createdAt`, `updatedAt`, `messageCount`).
- **Authentication, Sessions & Audit Logging** — HS256 JWT access tokens + persisted refresh tokens with revocation, immediate token rejection on user deactivation, BCrypt password hashing (configurable strength `>= 12`), password policy validation, normalized case-insensitive unique emails, trusted-proxy-aware login rate limiting, and persisted security audit logs.
- **Observability & Operations** — Actuator health/readiness probes (`db`, `ollama`, `weaviate`), Micrometer/Prometheus metrics (`eka.llm.latency`, `eka.llm.failures`, `eka.ingestion.duration`, `eka.ingestion.failures`, `eka.reconciliation.seconds_since_last_success`), correlation IDs, ECS JSON console logs, HikariCP pool tuning, and graceful shutdown.
- **Schema & Library Packaging** — 22 Flyway migrations (`V001`–`V022`) and dual-artifact publishing (plain library JAR + `-boot` executable JAR).

---

## Architecture Overview

```
api (controllers, security filters, DTOs, OpenAPI)
  └── application (use cases, orchestration, async ingestion, reconciliation)
        └── domain (aggregates, value objects, domain policies, port interfaces — pure Java)
              ▲
infrastructure (Postgres/JPA, Weaviate, Ollama, Tika, local file storage, Actuator/Micrometer)
```

- [Architecture Overview](docs/architecture/overview.md)
- [Logical Architecture](docs/architecture/logical.md)
- [Component Architecture](docs/architecture/components.md)
- [Consuming EKA as a Library](docs/platform/consuming-eka.md)

---

## Quick Start with Docker

`docker-compose.yml` runs PostgreSQL 16, Weaviate 1.25.0, Ollama, and the `eka-app` container (multi-stage build, non-root `app` user, healthchecks):

```bash
# 1. Start infrastructure and application
docker compose up -d --build

# 2. Pull the required local Ollama models (first run only)
docker exec eka-ollama ollama pull nomic-embed-text
docker exec eka-ollama ollama pull qwen3

# 3. Verify readiness (app is exposed on host port 8081 by default; Weaviate uses 8080)
curl -fsS http://localhost:8081/actuator/health/readiness
```

> **Note:** `APP_HOST_PORT` defaults to `8081` on the host (mapped to container port `8080`) because Weaviate binds host port `8080`.

---

## API Summary & OpenAPI

Interactive OpenAPI / Swagger UI is enabled via `springdoc-openapi-starter-webmvc-ui` (`2.10.2`):

- **Swagger UI**: `GET /swagger-ui.html`
- **OpenAPI JSON**: `GET /v3/api-docs`

Core endpoints:
- **Bootstrap & Admin**: `POST /api/v1/admin/bootstrap`, `POST /api/v1/admin/users`, `GET /api/v1/admin/users/{userId}`, `POST /api/v1/admin/users/{userId}/deactivate`
- **Auth**: `POST /api/v1/auth/login`, `POST /api/v1/auth/refresh`, `POST /api/v1/auth/logout`
- **Documents**: `POST /api/v1/documents` (`202 Accepted`), `GET /api/v1/documents`, `GET /api/v1/documents/{documentId}`, `DELETE /api/v1/documents/{documentId}`
- **Conversations & RAG**: `GET /api/v1/conversations`, `GET /api/v1/conversations/{conversationId}`, `POST /api/v1/conversations/{conversationId}/messages`, `DELETE /api/v1/conversations/{conversationId}`
- **Operations**: `GET /actuator/health`, `GET /actuator/health/readiness`, `GET /actuator/info`, `GET /actuator/metrics` (JWT-protected), `GET /actuator/prometheus` (JWT-protected)

---

## Configuration Reference

All settings live in [application.yml](src/main/resources/application.yml) and can be overridden via environment variables:

| Environment Variable / Property | Default | Purpose |
|---|---|---|
| `SERVER_PORT` | `8080` | HTTP server port inside container / local run |
| `SHUTDOWN_TIMEOUT` | `30s` | Graceful shutdown phase timeout (`server.shutdown: graceful`) |
| `DB_URL` | `jdbc:postgresql://localhost:5432/project_eka` | PostgreSQL JDBC URL |
| `DB_USERNAME` | `ka_user` | PostgreSQL username |
| `DB_PASSWORD` | *(required)* | PostgreSQL password (required outside `dev`/`test`) |
| `HIKARI_MAX_POOL_SIZE` | `20` | HikariCP maximum pool size |
| `HIKARI_MIN_IDLE` | `5` | HikariCP minimum idle connections |
| `JWT_SECRET_KEY` | *(required)* | HS256 signing secret (>= 32 bytes; required outside `dev`/`test`) |
| `JWT_ACCESS_EXPIRY_MS` | `900000` | Access token TTL (15 min) |
| `JWT_REFRESH_EXPIRY_MS` | `604800000` | Refresh token TTL (7 days; must exceed access TTL) |
| `BCRYPT_STRENGTH` | `12` | BCrypt cost factor (`12`–`31`) |
| `LOGIN_RATE_LIMIT_PER_MINUTE` | `10` | Per-IP login attempts per minute |
| `TRUSTED_PROXIES` | *(empty)* | Comma-separated proxy IPs trusted for `X-Forwarded-For` |
| `MAX_REQUEST_BODY_BYTES` | `1048576` | Max non-upload request body size (1 MiB) |
| `MAX_UPLOAD_FILE_BYTES` | `104857600` | Max document upload size (100 MiB) |
| `DOCUMENT_STORAGE_ROOT` | `/data/documents` | Local filesystem root for stored uploads |
| `OLLAMA_URL` | `http://localhost:11434` | Ollama base URL |
| `OLLAMA_CHAT_MODEL` | `qwen3` | Chat generation model |
| `OLLAMA_EMBEDDING_MODEL` | `nomic-embed-text` | Embedding model |
| `app.ollama.connect-timeout-ms` | `5000` | Ollama HTTP connect timeout |
| `app.ollama.read-timeout-ms` | `60000` | Ollama HTTP read timeout |
| `app.ollama.overall-timeout-ms` | `120000` | Overall wall-clock timeout across Ollama retries |
| `WEAVIATE_SCHEME` | `http` | Weaviate URL scheme |
| `WEAVIATE_HOST` | `localhost:8080` | Weaviate `host:port` |
| `WEAVIATE_API_KEY` | *(empty)* | Optional Weaviate API key |
| `WEAVIATE_CONNECT_TIMEOUT_SECONDS` | `5` | Weaviate client connect timeout (seconds) |
| `WEAVIATE_CONNECTION_REQUEST_TIMEOUT_SECONDS` | `5` | Weaviate pool request timeout (seconds) |
| `WEAVIATE_READ_TIMEOUT_SECONDS` | `20` | Weaviate client read timeout (seconds) |
| `RETRIEVAL_RRF_K` | `60` | Reciprocal Rank Fusion smoothing constant |
| `RERANK_ENABLED` | `false` | Enable LLM reranking stage |
| `RERANK_MAX_CANDIDATES` | `20` | Max candidates passed to reranker |
| `HYDE_ENABLED` | `false` | Enable hypothetical document embedding |
| `app.context.max-chunks` | `10` | Max retrieved chunks in prompt context |
| `app.context.token-budget` | `4096` | Max token budget for assembled context |
| `app.conversation.memory-window-size` | `10` | Recent messages loaded per turn |
| `RECONCILIATION_BATCH_SIZE` | `100` | Max chunks reconciled per pass |
| `RECONCILIATION_INITIAL_DELAY_MS` | `300000` | Initial delay before reconciliation job starts |
| `RECONCILIATION_INTERVAL_MS` | `900000` | Interval between reconciliation passes |
| `RECONCILIATION_GRACE_PERIOD_SECONDS` | `60` | Minimum document age before reconciliation |
| `RECONCILIATION_MAX_RETRIES` | `3` | Max reconciliation retries before `FAILED` |
| `SESSION_PURGE_INITIAL_DELAY_MS` | `3600000` | Initial delay before expired-session purge |
| `SESSION_PURGE_INTERVAL_MS` | `3600000` | Interval between expired-session purges |
| `MAX_INPUT_LENGTH` | `10000` | Max prompt input length enforced by guardrails |
| `MANAGEMENT_PORT` | `${server.port}` | Optional separate port for `/actuator/*` |

---

## Building, Testing, and Coverage

```bash
# Unit + ArchUnit tests + JaCoCo coverage report & verification (minimum 68% line coverage)
gradle test --tests="*Test" jacocoTestReport jacocoTestCoverageVerification

# Full build including Testcontainers integration tests (*IT, requires Docker)
gradle clean build jacocoTestReport jacocoTestCoverageVerification
```

---

## Known Limitations

- **Docker-dependent integration & smoke checks**: `*IT` Testcontainers suites (`RagEndToEndIT`, `ChunkReconciliationQueryIT`, `ConversationRepositoryAdapterIT`, `WeaviateGrpcStackIT`) and `docker compose up` require a running Docker daemon.
- **Retrieval quality evaluation**: retrieval accuracy is verified with unit tests and a fixed-corpus evaluation test, not yet benchmarked against a large external evaluation dataset.
- **Library packaging**: EKA currently publishes a single library JAR whose POM declares transitive dependencies in `runtime` scope; splitting into `eka-core`/`eka-llm`/`eka-rag`/`eka-app` remains future work.
- **Major dependency upgrades**: Spring Boot `4.x`, Spring AI `2.x`, and `springdoc` `3.x` are major-version migrations deferred intentionally (see [docs/analysis/dependency-roadmap.md](docs/analysis/dependency-roadmap.md)).

---

## License

[Apache License 2.0](LICENSE)
