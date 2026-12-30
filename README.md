# Open Source Pulse — Backend

[![CI](https://github.com/EvanZig/open-source-pulse-be/actions/workflows/ci.yml/badge.svg)](https://github.com/EvanZig/open-source-pulse-be/actions/workflows/ci.yml)
[![Java 21](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/21/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.x-6DB33F?logo=springboot&logoColor=white)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-16-4169E1?logo=postgresql&logoColor=white)](https://www.postgresql.org/)
[![Redis](https://img.shields.io/badge/Redis-7-DC382D?logo=redis&logoColor=white)](https://redis.io/)
[![License: MIT](https://img.shields.io/badge/License-MIT-yellow.svg)](https://opensource.org/licenses/MIT)

> A Spring Boot service that collects open, unassigned GitHub issues from popular public repositories.

## How the feed is built

The first sync starts 10 seconds after startup and repeats every six hours. To run without
contacting GitHub, set `APP_SCHEDULING_ENABLED=false`.

1. Search `/search/repositories` for up to 100 public, non-archived, non-fork repositories
   with at least **1,000 stars**, ordered by stars. Refresh their metadata by GitHub ID,
   including owner, name, language and star count.
2. Search `/search/issues` in groups of ten repositories using `repo:` qualifiers. Keep
   open, unassigned issues with 1–10 comments, ordered by interactions. Labels are optional.
   The feed is a bounded snapshot: at most ten issue searches of 100 results each per run.
3. Replace stale issues after a successful snapshot. On incomplete searches, retain unseen
   issues for up to seven days; empty or failed runs do not clear the feed.

The API also enforces the star floor in PostgreSQL **before** pagination and on ID lookups.
Redis uses versioned issue caches so old, unrestricted results are not reused on upgrade.
Repository refreshes, issue upserts and pruning invalidate both caches. No manual Redis flush
or database reset is required. Allow roughly two minutes for the initial sync before checking
`GET /api/v1/issues`.

## API Endpoints

| Method | Endpoint | Description | Auth / Access |
|---|---|---|---|
| `GET` | `/api/v1/issues` | Search & filter open issues before pagination | Public |
| `GET` | `/api/v1/issues/{id}` | Fetch a single issue by internal database ID | Public |
| `GET` | `/actuator/health` | Application & PostgreSQL database health probe | Public |
| `GET` | `/swagger-ui.html` | Interactive Swagger API documentation & test console | Public |
| `GET` | `/v3/api-docs` | OpenAPI 3.0 JSON specification | Public |

`GET /api/v1/issues?language=TypeScript,Rust&repo=org/web,org/core&page=0&size=12`
returns the first 12 matches, with `totalElements` and `totalPages` for the filtered result.
`language`, `repo` (`owner/name`), `difficulty` and `type` accept comma-separated or repeated values.
An issue must match any selected value within each group and all active groups. `label` is an
exact, case-sensitive GitHub label; `search` matches the title, body snippet, `owner/name`, or a label.

Difficulty matches explicit `beginner`, `intermediate` or `advanced` labels, optionally prefixed
with `difficulty:` or `difficulty/`, ignoring case. `good first issue` and `good-first-issue`
also count as beginner. Unclassified issues appear when no difficulty filter is selected.

`type=Bug,Feature` matches either type. Types are inferred from whole GitHub labels, ignoring
case: **Bug** includes `bug`, `kind/bug` and `bug-report`; **Feature** includes `enhancement`,
`type/feature` and `feature-request`; **Docs** includes `docs` and `documentation`.
Omit `type` to include issues without a recognized type.

## Getting Started

### Prerequisites

* **JDK 21** or later
* **Docker** (for local PostgreSQL & Redis)

### 1. Start Infrastructure

```bash
# PostgreSQL
docker run -d --name oss-pulse-postgres \
  -e POSTGRES_DB=osspulse \
  -e POSTGRES_USER=postgres \
  -e POSTGRES_PASSWORD=postgres \
  -p 5432:5432 postgres:16-alpine

# Redis
docker run -d --name oss-pulse-redis \
  -p 6379:6379 redis:7-alpine
```

### 2. Configure Environment (Optional)

```bash
# Optional: Set GitHub token to increase API rate limit from 10 to 30 req/min
export GITHUB_API_TOKEN="ghp_your_token_here"

# Optional: Override CORS allowed origins for your frontend
export CORS_ALLOWED_ORIGINS="http://localhost:3000,http://localhost:5173"
```

### 3. Run Application

```bash
./mvnw spring-boot:run
```

The application will start on **`http://localhost:8080`**.
Open **`http://localhost:8080/swagger-ui.html`** to browse and test the endpoints interactively.

---

## License

This project is licensed under the MIT License — see the [LICENSE](LICENSE) file for details.

