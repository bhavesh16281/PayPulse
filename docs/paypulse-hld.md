# PayPulse — High-Level Design

## 1. Project overview

Build **PayPulse**, a modular Spring Boot backend where users can create INR wallets, simulate adding and withdrawing money, transfer funds to other users, manage beneficiaries, view statements and ask AI-assisted questions about their spending.

The application is a **portfolio simulation**, not a licensed bank or payment system. It does not connect to a real bank, UPI, IMPS or NEFT. Simulated KYC is not identity verification. Do not collect real Aadhaar or PAN numbers for the simulation.

The accompanying [low-level design](paypulse-lld.md) specifies the initial implementation in more detail. These are design documents, not a claim that the application has been implemented or audited.

Current development state: registration validates input, hashes passwords with BCrypt, saves a user through JPA, and returns public user details. Spring Security is enabled and registration is configured as public; OAuth2 and JWT support are not yet implemented. Login, refresh and logout are placeholder responses. Exception handling is partially implemented, but safe error messages, concurrent duplicate-email handling and registration tests remain outstanding. The registration flow has not yet been verified end to end against the database.

## 2. Scope and terminology

### Initial scope

- Email/password authentication, JWT access tokens and rotating refresh tokens.
- Optional Google or GitHub OAuth2 login.
- INR wallets, simulated top-ups and withdrawals, wallet-to-wallet transfers.
- Double-entry ledger, idempotency, limits, beneficiaries and statements.
- Administrative wallet controls, simulated KYC, fraud flags and audit trail.
- AI spending assistant, transaction categorisation and fraud explanation.
- OpenAPI, structured logging, metrics, automated tests, Docker and Kubernetes.

### Future scope

- React frontend, Redis, Kafka and optional support-document RAG.
- Real payment integrations, multiple currencies and real KYC are outside this design and require a separate security, regulatory and operational assessment.

Use **Add Money**, **Withdraw Money**, **Transfer to Beneficiary**, **Debit**, **Credit**, **Transaction History** and **Account Statement**. These are wallet operations, not UPI, IMPS or NEFT transactions. Store timestamps in UTC and display them in Indian Standard Time (IST). Display values such as `₹1,00,000.00`; exchange amounts as decimal strings such as `"100000.00"`.

## 3. Actors

| Actor | Capabilities |
|---|---|
| Customer | Manage own wallets and beneficiaries, transfer money, view statements and use AI insights. |
| Support | Access only explicitly authorised support views; no money movement or unrestricted customer data access. |
| Admin | Freeze/unfreeze wallets, update simulated KYC, review fraud flags and inspect authorised audit records. |
| OAuth provider | Authenticates a user; the application issues its own session tokens. |
| LLM provider | Generates descriptions or answers from minimised data; never controls balances or authorises operations. |

Roles do not replace ownership checks. An administrator is not automatically allowed to transfer customer funds.

## 4. Functional requirements

| Area | Requirements |
|---|---|
| Authentication | Application-user registration with email, password and full name; login, refresh, logout and optional OAuth login. Wallet creation is a separate authenticated operation; there is no bank registration. |
| Wallet | Create/list wallets, view balance/status and configure user limits within policy. |
| Money operations | Simulated add/withdraw and same-currency internal transfer with atomic ledger postings. |
| Beneficiaries | Save and manage recipient wallets; no real bank account or UPI address required. |
| Limits | Per-transfer and daily outgoing limits, evaluated in IST. |
| History | Paginated transaction history and date-filtered statement with CSV export. |
| Risk | Deterministic rules, flags and administrative review. AI can explain a flag, not decide it. |
| AI | User-scoped spending insights, optional categorisation and monthly summaries. |
| Administration | Wallet freeze/unfreeze, simulated KYC status and audited administrative actions. |

## 5. Quality attributes and targets

| Attribute | Design target |
|---|---|
| Financial correctness | A committed money operation, its ledger postings, wallet balances and idempotency result commit together. |
| Consistency | One MySQL/InnoDB primary and ACID transactions for money movements. |
| Availability | Stateless application replicas; the initial single MySQL primary remains a potential single point of failure. |
| Performance | A benchmark goal, not a guarantee: p95 transfer latency under 300 ms at a documented load, measured without AI on the critical path. |
| Security | TLS, least privilege, short-lived JWTs, password hashing, access checks and secret management. |
| Auditability | Append-only ledger and audit records enforced by application permissions and operational controls. |
| Observability | Structured logs, request IDs, health checks, metrics and actionable alerts. |
| Maintainability | A modular monolith, versioned SQL scripts, clear module boundaries and automated tests. |

## 6. Architecture

```mermaid
flowchart TB
    Customer["Customer / API client"]
    Admin["Admin"]
    OAuth["OAuth2 provider<br/>Google or GitHub"]
    LLM["LLM provider<br/>Ollama or hosted model"]
    Monitoring["Monitoring<br/>Prometheus / Grafana"]

    subgraph Platform["Deployment environment"]
        Ingress["HTTPS ingress"]
        Service["Application service"]
        subgraph App["Spring Boot modular monolith - multiple replicas"]
            API["REST API + OpenAPI"]
            Security["Spring Security<br/>JWT, OAuth2, RBAC"]
            Auth["Auth and users"]
            Wallet["Wallets and beneficiaries"]
            Money["Money operations<br/>limits and idempotency"]
            Ledger["Double-entry ledger"]
            Reports["History and statements"]
            Risk["Fraud rules and audit"]
            AI["Spring AI<br/>read-only tools"]
            Jobs["Durable background jobs"]
            Actuator["Actuator / metrics"]
            API --> Security
            Security --> Auth
            Security --> Wallet
            Security --> Money
            Security --> Reports
            Security --> AI
            Money --> Wallet
            Money --> Ledger
            Money --> Risk
            AI --> Reports
            Jobs --> AI
        end
        DB[("MySQL / InnoDB")]
        Redis[("Redis - future")]
        Kafka["Kafka - future"]
        Ingress --> Service --> API
        Auth --> DB
        Wallet --> DB
        Money --> DB
        Ledger --> DB
        Reports --> DB
        Risk --> DB
        Jobs --> DB
    end
    Customer -->|HTTPS| Ingress
    Admin -->|HTTPS| Ingress
    Auth <-->|OAuth2 login| OAuth
    AI -->|Minimised data| LLM
    Monitoring --> Actuator
    App -.->|Future cache / rate limits| Redis
    Jobs -.->|Future outbox publisher| Kafka
```

Controllers accept and validate requests; application services enforce authorisation and business rules; repositories use JPA to access MySQL. Keep DTOs separate from entities and avoid exposing internal ledger or security fields.

## 7. Data and ledger design

The core entities are `users`, `oauth_accounts`, `refresh_tokens`, `wallets`, `ledger_accounts`, `money_transactions`, `ledger_entries`, `idempotency_records`, `beneficiaries`, `audit_logs`, `fraud_flags` and `outbox_events`. The LLD defines fields and constraints.

All amounts are positive `BigDecimal` values with exactly two decimal places, backed by `DECIMAL(19,2)`. Reject extra fractional digits rather than silently rounding. Each operation has exactly two postings in the initial model:

| Operation | Debit | Credit |
|---|---|---|
| Add Money | Internal simulated clearing account | Customer wallet ledger account |
| Withdraw Money | Customer wallet ledger account | Internal simulated clearing account |
| Transfer | Sender wallet ledger account | Recipient wallet ledger account |

Wallet accounts use a liability-style convention: credit increases customer balance and debit decreases it. The simulated clearing account uses the same signed convention but may be negative; it is an internal balancing account, **not real money held in a bank**. For every transaction total debits equal total credits. The wallet balance is a transactional projection of its ledger account; the signed ledger sum must equal that balance. No opening balance is created without a ledger transaction.

The application must never update a wallet balance without its matching ledger entry. A reconciliation job independently checks transaction balancing and wallet projection consistency. Ledger and audit rows are never edited or deleted by normal application operations; corrections use a new compensating transaction. Administrative reversals are a future feature until their authorisation, balance and limit rules are designed.

## 8. Transfer flow

```mermaid
flowchart TD
    Start["Customer submits transfer<br/>JWT + Idempotency-Key"] --> Auth{"Authenticated and<br/>request valid?"}
    Auth -- No --> Reject["Return error"]
    Auth -- Yes --> Begin["Begin database transaction"]
    Begin --> Key["Claim user + operation + key<br/>using unique constraint"]
    Key --> Duplicate{"Previously committed key?"}
    Duplicate -- Yes --> Compare{"Same request hash?"}
    Compare -- Yes --> Replay["Return stored result"]
    Compare -- No --> Conflict["Return 409 conflict"]
    Duplicate -- No --> Lock["Lock source and destination<br/>wallet rows in ascending ID order"]
    Lock --> Check{"Ownership, status, funds<br/>and limits valid?"}
    Check -- No --> Rollback["Roll back and return error"]
    Check -- Yes --> Post["Insert transaction and<br/>debit/credit ledger entries"]
    Post --> Update["Update balances, audit,<br/>outbox and idempotency result"]
    Update --> Commit["Commit atomically"]
    Commit --> Response["Return successful result"]
    Commit --> Worker["Background worker processes outbox"]
```

Concurrent requests with the same key may wait on the unique index until the first request commits or rolls back. After a successful commit, the same request replays the original response; a different request with the same key conflicts. A rollback leaves no committed idempotency record, so a later retry can be attempted. Transient database failures are retried only as complete transactions, with bounded attempts.

## 9. API overview

Base path: `/api/v1`. Authenticated endpoints require `Authorization: Bearer <access-token>`. Money-moving POSTs require an `Idempotency-Key`.

| Feature | Endpoints |
|---|---|
| Authentication | `POST /auth/register`, `/auth/login`, `/auth/refresh`, `/auth/logout` |
| OAuth | `GET /oauth2/authorization/{provider}` and provider callback; these Spring Security paths may be outside the API prefix. |
| Profile | `GET/PATCH /users/me`, `GET /users/me/kyc` |
| Wallets | `POST/GET /wallets`, `GET /wallets/{id}`, `GET/PATCH /wallets/{id}/limits` |
| Money | `POST /transactions/deposit`, `/withdraw`, `/transfer`; `GET /transactions`, `/transactions/{reference}` |
| Beneficiaries | `POST/GET /beneficiaries`, `GET/PATCH/DELETE /beneficiaries/{id}` |
| Statements | `GET /wallets/{id}/statement`, `/statement/export`, `/spending-summary` |
| AI | `POST /ai/chat`, `GET /ai/insights/monthly` |
| Admin | Wallet freeze/unfreeze, simulated KYC updates, fraud review and audit views under `/admin`. |
| Operations | Swagger/OpenAPI and restricted Actuator health/metrics endpoints. |

The LLD specifies request/response shapes, semantics and error codes.

## 10. Security and privacy

- Hash passwords with an adaptive password hash such as BCrypt. Rate-limit login and protect registration from abuse.
- Validate JWT signature, issuer, audience and expiry. Store signing keys and provider credentials outside source control and rotate keys.
- Use opaque random refresh tokens, store hashes, rotate on use and revoke on logout. Design for concurrent refresh and token reuse detection.
- Check ownership for every wallet, transaction, beneficiary, statement and AI query. Use RBAC and explicit permissions for admin/support.
- OAuth account linking must require proof of control of the existing account; do not silently link solely by matching email.
- Use TLS, database least privilege, input validation, dependency scanning and an allowlisted CORS policy.
- For a future browser client, decide refresh-token cookie and CSRF strategy together. Do not assume JWTs make a cookie-based flow CSRF-safe.
- Never log passwords, tokens, full prompts, financial details or sensitive personal information by default.
- Application-level append-only rules are not equivalent to tamper-proof audit storage; production requires stronger separation and retention controls.

## 11. AI architecture and safeguards

Spring AI `ChatClient` can call explicitly registered, read-only tools for spending totals, recent transactions and wallet balances. The server supplies the authenticated user identity; the model cannot choose another user. Tools validate date ranges, result sizes and access, and return minimum required data. Calculate totals in SQL/Java, not in the model.

Treat transaction descriptions and retrieved documents as untrusted text. Minimise or mask personal data, restrict tool access, cap request/response size and rate-limit usage. Do not treat prompting alone as a security boundary. Set timeouts and handle provider errors explicitly; money operations must continue if the AI service fails. AI summaries are advisory and can be incorrect.

Categorisation and fraud explanation are background jobs. Deterministic fraud rules decide whether to flag or, if designed to run before commit, reject/hold. A post-commit flag cannot retroactively prevent a transfer. See the LLD for the initial **flag-only** policy.

## 12. Deployment and operations

```mermaid
flowchart LR
    Git["Git repository"] --> CI["CI: Maven build, tests,<br/>security scan"]
    CI --> Image["Build container image"]
    Image --> Registry["Container registry"]
    Registry --> K8s["Kubernetes deployment"]
    K8s --> Pods["2+ application replicas"]
    Pods --> MySQL[("MySQL primary")]
    Pods --> Metrics["Logs and metrics"]
```

- Docker: multi-stage Maven/JRE image, non-root runtime; Docker Compose for app and persistent MySQL, optional local model.
- Kubernetes: Deployment, Service, Ingress, ConfigMap, externally managed Secrets, resource requests/limits and readiness/liveness probes. HPA is optional and does not scale the database.
- MySQL: persistent volume for a demo; a managed, highly available database is preferable for real deployments. A single StatefulSet does not provide high availability.
- Apply reviewed, versioned schema-change SQL scripts manually before deployment; record which scripts have been applied and coordinate changes so they run only once. Back up the database and test restoration.
- CI builds, runs unit and MySQL integration tests, scans dependencies/images and publishes an image. Deploy only through an authorised environment.
- Monitor latency, error rates, transaction failures, database locks, outbox backlog, reconciliation failures and AI failures. Restrict Actuator endpoints.

## 13. Testing and acceptance

- Unit tests for money validation, limit calculations, authorisation and rule evaluation.
- Testcontainers MySQL integration tests for atomic transactions, rollback, schema scripts and SQL locking.
- Concurrent transfer and duplicate-key tests: no negative customer balances, no duplicate execution, balanced postings and consistent projections.
- API security tests: missing/invalid token, roles, cross-user access, refresh rotation and OAuth linking.
- AI tests with a mocked provider: user-scoped tools, invalid output, timeout and no money-moving tools.
- Deployment checks: readiness/liveness, manually applied schema changes, backup/restore and multi-replica job claiming.

## 14. Future React, Kafka and Redis

- **React:** stable versioned JSON API, documented authentication and CORS. Define browser token and CSRF strategy before implementation.
- **Kafka:** publish committed outbox events asynchronously; consumers must handle duplicate delivery idempotently. Never put the ledger commit behind Kafka availability.
- **Redis:** cache non-authoritative read data and implement shared rate limits when needed. MySQL remains authoritative for balances, limits and ledger decisions.
- **RAG:** optionally add a supported vector store for public support documentation; do not expose financial data to it without a separate privacy design.

## 15. Suggested build order

1. Foundation: project, manual SQL schema scripts, users, security and API conventions.
2. Wallet and ledger: schema, money operations, locking and idempotency.
3. Beneficiaries, history, limits, simulated KYC and admin controls.
4. Reliability: concurrency tests, reconciliation, audit, outbox and metrics.
5. Spring AI features and guardrails.
6. Docker, Kubernetes and CI; later React, Redis and Kafka.

For a portfolio README, document trade-offs, simulated scope, a transfer sequence diagram, how to run it, test commands and measured—not assumed—performance.