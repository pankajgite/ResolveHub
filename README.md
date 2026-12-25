# ResolveHub

**AI-powered, multi-tenant customer support platform for web applications.**

ResolveHub enables organizations to integrate AI-assisted customer support into their existing applications using a reusable Java SDK (including a Spring Boot starter) and an embeddable web widget. Customers can ask questions against organization-specific knowledge, check their own support tickets, or escalate unresolved issues to a human support agent without losing the conversation history.

> **Project status:** Planning complete for requirements; implementation not started. The SRS v1.0 is approved, and HLD v1.0 is the proposed architecture baseline. Features, interfaces, and performance goals below describe the intended application, not completed or tested functionality.

## Table of Contents

- [Project scope](#project-scope)
- [System architecture](#system-architecture)
- [Technology stack](#technology-stack)
- [End-to-end workflow](#end-to-end-workflow)
- [Core business rules](#core-business-rules)
- [Data and communication design](#data-and-communication-design)
- [Repository structure](#repository-structure)
- [Getting started](#getting-started)
- [Development roadmap](#development-roadmap)
- [Quality and acceptance criteria](#quality-and-acceptance-criteria)
- [Documentation](#documentation)

## Project scope

The goal is to build an integration-ready Java full-stack SaaS application with practical distributed-system design, secure multi-tenancy, asynchronous processing, and AI-assisted support.

### MVP features

- Organization and application registration with application-scoped keys.
- Role-based access control (RBAC), teams, and application-to-team mapping.
- Guest, email-verified, and application-verified customer sessions.
- Embeddable customer support widget and Java SDK / Spring Boot starter.
- Organization-wide and application-specific knowledge base (PDF, TXT, FAQs and articles).
- Retrieval-augmented generation (RAG), cited AI answers, streaming responses, and conversation context.
- Level 2 AI tools for authorized ResolveHub support operations, including confirmed ticket creation and ticket status lookup.
- Human handoff with a retained transcript, ticket lifecycle, category-based routing, round-robin assignment, workload limits, and manual reassignment.
- SLA timers, automatic escalation, real-time messages, notifications, customer feedback, and scoped reporting.
- Agent copilot for suggested replies, summaries, and knowledge recommendations, subject to human review.

### Explicitly out of scope for v1.0

Level 3 autonomous business agents, direct access to customer application databases or business APIs, external custom AI tools/MCP, subscription billing, custom roles, business-hours SLA calendars, WhatsApp/SMS, and separate OpsPilot functionality. Kubernetes, advanced observability, and multi-region availability are post-MVP enhancements.

## System architecture

The initial backend has **three domain microservices and one API Gateway**. Each domain service owns its data. Kafka, Redis, and MinIO are supporting infrastructure, not independent application services.

```mermaid
flowchart TB
    subgraph Client["Client organization"]
        Host["Host application backend"]
        SDK["ResolveHub Java SDK and Spring Boot starter"]
        Web["Host browser"]
        Widget["ResolveHub Widget (iframe)"]
        Host --> SDK
        Web --> Host
        Web --> Widget
    end

    Portal["ResolveHub React portal"]
    Gateway["API Gateway"]

    SDK -->|"Secure token exchange"| Gateway
    Widget -->|"JWT, REST, SSE, WebSocket"| Gateway
    Portal -->|"JWT, REST, SSE, WebSocket"| Gateway

    Gateway --> Identity["Identity Service"]
    Gateway --> Helpdesk["Helpdesk Service"]
    Gateway --> AI["AI Service"]

    Identity --> IDDB[("Identity DB")]
    Helpdesk --> HDDB[("Helpdesk DB")]
    AI --> AIDB[("AI DB + pgvector")]

    Helpdesk -->|"Current grants and routing eligibility"| Identity
    AI -->|"Current grants"| Identity
    AI -->|"Scoped history and ticket tools"| Helpdesk

    Identity <-->|"Events"| Kafka["Kafka"]
    Helpdesk <-->|"Events"| Kafka
    AI <-->|"Events"| Kafka

    Gateway --> Redis[("Redis")]
    Helpdesk --> Redis
    AI --> Redis
    Helpdesk --> MinIO[("MinIO")]
    AI --> MinIO
    AI --> LLM["Hosted LLM and embedding provider"]
```

### Service responsibilities

| Component | Responsibilities |
| --- | --- |
| API Gateway | Routing, JWT checks, CORS, rate limiting; no domain data or business rules. |
| Identity Service | Organizations, applications, keys, allowed origins, staff and customer identities, roles, permissions, team membership, authentication, token issuance, and current grants. |
| Helpdesk Service | Tickets, canonical conversation history, messages, attachments, assignment, category routing, SLA monitoring, notifications, feedback, and reports. |
| AI Service | Knowledge documents, document versioning, embeddings, indexing jobs, scoped RAG, prompt/tool orchestration, context summaries, copilot, and AI usage. |
| Java SDK / starter | Backend-only secure token exchange, typed client, configuration and error handling. |
| Widget / React portal | Customer chat and ticket history; staff and administration screens. Each request is authorized by the backend. |

Notifications and SLA monitoring are Helpdesk modules. The indexing worker belongs to AI Service. These boundaries avoid unnecessary microservices for the first release.

## Technology stack

| Layer | Planned technologies | Application |
| --- | --- | --- |
| Backend | Java 21, Spring Boot, Maven | APIs, domain services and SDK |
| API and security | Spring Cloud Gateway, Spring Security, JWT, OpenFeign/REST | Routing, service communication, identity and authorization |
| Persistence | PostgreSQL, Spring Data JPA/Hibernate, Flyway | Service-owned databases, transactions and migrations |
| AI / search | Spring AI, pgvector, configurable LLM and embedding provider | RAG, citations, ticket tools and copilot |
| Messaging | Apache Kafka | Durable domain events, retries, indexing and notifications |
| Cache | Redis | Rate limits, scoped caches and optional real-time fanout |
| Object storage | MinIO | Knowledge source files and ticket attachments |
| Frontend | React, Vite, JavaScript | Portal, support workspace and widget |
| Real-time | Server-Sent Events (SSE), WebSocket | AI streaming and agent/customer chat |
| Reliability | Resilience4j, bounded executors, DB locks, transactional outbox | Timeouts, concurrency, retries and duplicate protection |
| Testing | JUnit 5, Mockito, Testcontainers, Vitest, Playwright, k6/JMeter | Unit, integration, end-to-end and load tests |
| DevOps | Docker/Compose, GitHub Actions, Actuator, Micrometer | Reproducible deployment, CI and initial metrics |
| After MVP | Kubernetes, centralized logs, distributed tracing, Grafana/Prometheus | Advanced deployment, scaling and observability |

Specific compatible Spring Boot, Spring Cloud and Spring AI versions, provider choices, and dependency versions will be selected during project initialization and pinned in the build.

## End-to-end workflow

1. An organization registers, creates an application, and configures allowed origins, teams, categories, SLA rules, and its knowledge base.
2. ResolveHub generates a public widget key and a private backend secret key for that application.
3. The client integrates the frontend widget and backend Java SDK. The host app authenticates its own user; the SDK exchanges the verified subject for a short-lived ResolveHub token.
4. A customer opens the widget, starts a conversation, and asks a question.
5. Helpdesk persists the customer message. AI Service retrieves only authorized knowledge, constructs a grounded prompt and streams the response. Helpdesk stores the final answer and citations.
6. If the question is unresolved, the customer can request or accept human support. After verification and explicit confirmation, Helpdesk creates a ticket once, preserves the transcript, and starts the SLA.
7. A routing worker selects an eligible team and agent. The agent investigates, responds, resolves, and records the resolution. The customer accepts, reopens, or provides feedback.
8. Admins view tenant/application-scoped reports; staff can review knowledge improvements and use AI copilot suggestions.

```mermaid
flowchart TD
    A["Customer asks a question"] --> B["Verify session and persist message"]
    B --> C["Retrieve tenant and application-scoped knowledge"]
    C --> D["Generate grounded AI answer with citations"]
    D --> E{"Customer satisfied?"}
    E -->|"Yes, confirmed"| F["Record AI resolution; no ticket"]
    E -->|"No / direct human request"| G["Verify customer and prepare ticket summary"]
    G --> H{"Customer confirms?"}
    H -->|"No"| I["Continue conversation"]
    H -->|"Yes"| J["Create ticket once and preserve transcript"]
    J --> K["Assign eligible team and agent; monitor SLA"]
    K --> L["Human investigation and resolution"]
    L --> M{"Customer accepts?"}
    M -->|"Yes / auto-close"| N["Close ticket and record feedback"]
    M -->|"Reopen"| K
```

Direct human support must remain available if the LLM or retrieval system fails.

## Core business rules

### 1. Multi-tenancy, roles and integration security

- Each organization has a separate logical tenant ID; multiple applications can belong to one tenant. Tenant-owned tables use verified tenant scope rather than a separate database per tenant.
- Core roles: `SUPER_ADMIN`, `ORG_ADMIN`, `TEAM_LEAD`, `SUPPORT_AGENT`, `CUSTOMER`, `GUEST`. Predefined roles use database-driven permission mappings. A role alone never grants cross-tenant, cross-app, cross-team or other-customer access.
- Applications and support teams have many-to-many mappings. Agents must be active members of an eligible application/team, and team leads manage only their assigned scope.
- The **public widget key** identifies the application; it does not authenticate a user. The **secret API key** stays on the host backend, is hashed at rest, and can be rotated/revoked.
- Identity Service issues and validates sessions. Each receiving service validates the token, current grants, and resource ownership. Never rely on client-supplied tenant IDs or unsigned identity headers.

| Customer mode | Access |
| --- | --- |
| Guest | Anonymous session and public knowledge only. Cannot create tickets or read private history. |
| Email verified | OTP-verified customer may create and access their own authorized tickets; not proof of a host application account. |
| Application verified | Host-authenticated identity exchanged through SDK; own application-scoped tickets and permitted restricted knowledge. |

External identity is unique by `(tenant_id, application_id, external_user_id)`. Never merge identities simply because emails match. Guest-to-customer conversion requires proof of ownership of the original guest session.

### 2. Ticket lifecycle and assignment

```mermaid
stateDiagram-v2
    [*] --> OPEN
    OPEN --> ASSIGNED
    ASSIGNED --> IN_PROGRESS
    IN_PROGRESS --> WAITING_FOR_CUSTOMER
    WAITING_FOR_CUSTOMER --> IN_PROGRESS
    IN_PROGRESS --> RESOLVED
    RESOLVED --> REOPENED
    REOPENED --> ASSIGNED
    RESOLVED --> CLOSED
    CLOSED --> [*]
```

- Priority (critical, high, medium, low), assignment and escalation are independent of the ticket status.
- Route by application and validated category; use a configured eligible default team or the organization queue if no mapping exists.
- Select agents with round robin, respecting active status, application/team membership, availability and capacity. Queue when no eligible agent exists; order by priority then creation time.
- Assignment must be atomic: persist ticket, cursor, workload, history and outbox event in one local transaction. Use consistent lock order, optimistic ticket versions, and idempotency.
- Reassignment does not reset SLA. Resolved tickets can reopen; closed tickets are terminal and recurring issues become new linked tickets. Default auto-close is configurable (initially 72 hours after resolution).

### 3. SLA and escalation

The initial example policy is configurable per organization/application and priority; the timers use 24/7 UTC.

| Priority | First response | Resolution |
| --- | ---: | ---: |
| Critical | 15 min | 2 hours |
| High | 30 min | 4 hours |
| Medium | 2 hours | 24 hours |
| Low | 8 hours | 72 hours |

Both timers start at ticket creation. A meaningful human response stops the response clock; the resolution clock pauses while waiting for the customer and resumes with the remaining budget. Warn at 80% of the applicable timer and escalate on breach to the team lead (organization admin if no eligible lead). Preserve breach history. Use database-backed scheduling and deduplicated events rather than one thread per ticket.

### 4. Knowledge, RAG and AI Level 2

- Knowledge is either organization-wide or application-specific, with public or restricted visibility.
- Pipeline: upload and validate → store source in MinIO → persist job and outbox → Kafka indexing worker → extract/chunk → embed → store vectors in PostgreSQL/pgvector → mark READY.
- Initial chunk size: about 500 tokens with 100-token overlap; retrieve the top five authorized chunks and tune thresholds through evaluation.
- Retrieval must filter by tenant, application/common scope, visibility and current READY version before model access. Update/deletion immediately excludes revoked revisions; physical cleanup can follow asynchronously.
- AI must cite retrieved sources, avoid unsupported claims, and offer clarification or handoff if evidence is insufficient.
- Level 2 tools are ResolveHub-internal only: scoped knowledge search, own-ticket lookup, confirmed ticket creation, conversation summary, and human handoff. Staff can request similar-ticket recommendations and copilot drafts. Humans approve replies and reviewed knowledge publishing.
- The AI cannot access external business databases, independently decide authorization, create an unconfirmed ticket, or automatically respond after human handoff.

## Data and communication design

### Database ownership

One local PostgreSQL instance can host three separate logical databases, each with its own credentials and Flyway migrations.

| Database | Main logical entities |
| --- | --- |
| Identity | Tenants, applications, integration keys, allowed origins, users, memberships, roles/permissions, teams, team mappings, customer identities, sessions, OTP challenges, audit records |
| Helpdesk | Tickets, ticket history, conversations, messages, attachments, categories, routing rules, workload, SLA policies and timers, escalations, notifications, feedback, inbox/outbox |
| AI | Knowledge documents, revisions, chunks, embeddings, indexing jobs, context summaries, AI invocation records, tool audit, usage, inbox/outbox |

No service reads or writes another service's database. Cross-service data is accessed through authorized APIs or versioned event projections. The Helpdesk Service is the source of truth for the entire customer conversation; AI stores only its invocation state, summaries and knowledge-related data. Physical DDL, ER diagrams and constraints are the next design deliverables.

### Synchronous API families (proposed)

All public APIs are versioned under `/api/v1`. Internal services are not exposed publicly. Exact endpoints, request/response schemas and error codes will be defined during implementation.

| API family | Owner |
| --- | --- |
| `/tenants`, `/applications`, `/teams`, `/roles`, `/auth` | Identity |
| `/conversations`, `/messages`, `/tickets`, `/sla-policies`, `/notifications`, `/reports` | Helpdesk |
| `/knowledge`, `/indexing-jobs`, `/ai/chat/stream`, `/ai/copilot` | AI |
| `/ws` | Helpdesk real-time connections through Gateway |

### Asynchronous Kafka events (proposed)

| Topic | Example events | Consumers |
| --- | --- | --- |
| `rh.identity.events.v1` | Application/team/grant changes | Helpdesk, AI projections |
| `rh.ticket.events.v1` | Ticket created, assigned, resolved, reopened, closed | Assignment, notifications, reports |
| `rh.message.events.v1` | Message created | Notification and real-time fanout |
| `rh.knowledge.events.v1` | Document uploaded, revised, indexed, failed | Indexing worker, notifications |
| `rh.sla.events.v1` | SLA warning, breached | Notifications, reports |
| `rh.ai.events.v1` | AI invocation outcome, confirmed resolution, usage | Reporting projection |

Important state changes use a transactional outbox, at-least-once delivery, idempotent consumers, immutable event IDs and retry/dead-letter handling. Use aggregate versions to handle stale events. Kafka is not the source of truth for ticket status.

### Concurrency and failure handling

- Use bounded worker pools for indexing, embedding and external calls. Give interactive chat and background work separate resource limits.
- Protect concurrent ticket edits using optimistic locking; protect round-robin cursor and capacity reservations using transactions and row locks.
- Use a DB-backed scheduler for SLA deadlines and a durable outbox to survive restarts. Duplicate requests/events must not create duplicate tickets or logical notifications.
- Redis provides rate limits, scoped caching and optional fanout, not authoritative business state. On Redis failure, fail closed for security-critical decisions; degrade non-critical caching safely.
- If Kafka, embedding, email or LLM services fail, keep pending work durable, apply bounded retry/timeouts, and report controlled errors. Do not report a successful operation if persistence failed.

## Repository structure

Proposed Maven monorepo structure (directories will be created as each milestone begins):

```text
resolvehub/
├── pom.xml
├── gateway/
├── identity-service/
├── helpdesk-service/
├── ai-service/
├── resolvehub-java-sdk/
├── resolvehub-spring-boot-starter/
├── portal/
├── widget/
├── demo-client/
├── deploy/
│   └── compose.yaml
├── docs/
│   ├── ResolveHub_SRS_v1.0.docx
│   ├── ResolveHub_HLD_v1.0.docx
│   ├── architecture/
│   ├── database/
│   └── api/
├── .github/
│   └── workflows/
├── .gitignore
└── README.md
```

Each service will be organized around API/controller, application/use-case, domain, and infrastructure/repository layers. Keep shared libraries limited to general contracts/utilities; do not couple service domain models.

## Getting started

### Development prerequisites

- JDK 21 and Maven (or Maven Wrapper once added).
- Node.js and npm for the React portal and widget.
- Docker with Compose support.
- Git and an IDE of your choice.
- An LLM/embedding provider credential only when the AI milestone begins.

### First milestone: repository and Identity Service

1. Create the GitHub repository and place this README at its root.
2. Add the approved SRS and proposed HLD to `docs/` if they are suitable for public sharing.
3. Finalize the Identity Service ER diagram, constraints and role-permission matrix.
4. Bootstrap the Maven parent, Identity Service, PostgreSQL development database and Flyway migrations.
5. Implement tenant registration, application management, API key issuance/rotation, staff authentication and tenant isolation.
6. Add Gateway routing and a minimal admin UI. Test two organizations and multiple applications before building other services.

### Local run commands (planned)

After the project modules, environment template and Compose file have been committed, the intended workflow is:

```bash
# From the repository root; only after Maven Wrapper and modules exist
./mvnw verify

# After dev infrastructure and service definitions have been added
docker compose -f deploy/compose.yaml up -d --build

# After portal has been initialized
cd portal
npm ci
npm run dev
```

On Windows, use `mvnw.cmd verify` instead of `./mvnw verify`. These commands are examples of the planned developer workflow; there is no runnable implementation yet.

Keep local environment variables in a gitignored `.env` file or OS environment; publish a non-secret `.env.example` only. Never commit API keys, DB passwords, JWT signing material, model credentials, actual customer documents or production logs.

## Development roadmap

Target: a working end-to-end MVP by February 2027. The eight-week schedule is ambitious and will be adjusted based on implementation progress. Security, automated tests and event reliability start when the relevant feature is introduced rather than waiting for the final phase.

| Phase | Deliverable | Status |
| --- | --- | --- |
| Design | SRS v1.0, proposed HLD v1.0, ER design, API contracts | SRS approved; HLD proposed; detailed design pending |
| Week 1 | Identity Service, Gateway, tenant/app keys, RBAC, basic admin UI | Planned |
| Weeks 2–3 | Helpdesk lifecycle, assignments, conversations, SLA, admin/agent workspace | Planned |
| Week 4 | Knowledge upload, asynchronous indexing, pgvector and RAG with citations | Planned |
| Week 5 | Level 2 tools, confirmed handoff and reviewed copilot | Planned |
| Week 6 | SDK, starter, embeddable widget, secure token exchange and demo client | Planned |
| Weeks 7–8 | Integration, security/load tests, Compose, CI, documentation, demo | Planned |
| Post-MVP | Kubernetes, advanced observability, advanced search and OpsPilot | Deferred |

## Quality and acceptance criteria

Before calling the MVP complete:

- [ ] Two tenants and multiple apps can register; cross-tenant/app data and private knowledge leaks are blocked in tests.
- [ ] The demo application integrates SDK and widget; guest, OTP and application login work; revoked credentials are rejected.
- [ ] Concurrent ticket assignments respect agent capacity; valid lifecycle transitions, SLA pauses and warnings work without duplicate effects.
- [ ] Knowledge indexing recovers from failure; deleted/revoked revisions no longer appear in scoped RAG results.
- [ ] AI answers include reliable source citations; unsupported questions are not fabricated; unauthorized tool actions and unconfirmed ticket creation are blocked.
- [ ] A customer can escalate directly during model outage; handoff preserves the original transcript and creates a single ticket.
- [ ] Outbox, scheduler and indexing jobs recover after restart; duplicate messages/events are handled safely.
- [ ] Scoped reports, CI tests, API documentation and a runnable Docker Compose demo are available.

Initial performance targets (not measured achievements):

| Metric | Target |
| --- | --- |
| Concurrent active users | 50 |
| Standard REST API and knowledge retrieval p95 | Under 500 ms under defined test load |
| AI time to first token p95 | Under 5 seconds, provider-dependent |
| Widget initialization | Under 2 seconds |
| Real-time delivery | Under 1 second |
| SLA detection | Within 60 seconds normally |
| Core business-logic unit-test coverage | 80% target |

Benchmark with a documented test workload; initial data target is five tenants, 10,000 tickets and 100 documents per tenant. Evaluate AI against a curated set of at least 50 questions; targets are at least 85% grounded answer correctness, 90% citation correctness, and 85% category classification accuracy, with zero unauthorized tool calls, cross-tenant leaks or unconfirmed tickets in acceptance tests. Passing this set does not guarantee universal safety.

## Documentation

The project is derived from **ResolveHub SRS v1.0** (approved 25 December 2026) and **ResolveHub HLD v1.0** (proposed architecture, 25 December 2026). Copy the documents into `docs/` to maintain the design baseline, and update this README as actual implementation decisions and test results become available.

Next deliverables: Identity Service ER diagram, permission matrix, initial API contracts, architecture decision records, and environment/run instructions.

**Author:** Pankaj Gite  
**Project status:** Architecture and requirements prepared; development pending.
