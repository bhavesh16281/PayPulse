# PayPulse — Low-Level Design

This document turns the [high-level design](paypulse-hld.md) into a buildable initial plan for PayPulse. It uses INR only, simulated money movement and simulated KYC. No real bank, UPI, IMPS, NEFT or identity verification integration is implied.

The sections below describe the target design unless explicitly labeled as current implementation. Implemented behavior does not automatically settle requirements marked TBD.

### Current implementation: registration

- `POST /api/v1/auth/register` is public and accepts validated email, password and full name. It rejects passwords over 72 UTF-8 bytes before BCrypt hashing, saves a user through JPA, and returns `201` with `id`, `email` and `fullName`. It checks for an existing email and returns `409` through a custom exception.
- The request DTO currently limits email to 254 characters and full name to 255 Java string-length units. The service trims and lowercases email and trims and uppercases full name using the server's default locale. Consistent locale-independent normalization and the final input policies still need review.
- Spring Security and a registration-specific CSRF exception are configured. Login, refresh and logout return placeholder responses; JWT and OAuth2 flows are not implemented.
- Centralized handlers exist for validation, unreadable requests, duplicate emails, oversized passwords and unexpected exceptions. They are incomplete: several return raw exception messages, the request IDs are not correlated with logs, and a concurrent duplicate database conflict is not mapped to `409`. These are not safe to treat as finished behavior.
- The user reports creating the `users` table manually in MySQL with `CURRENT_TIMESTAMP(6)` defaults and automatic `updated_at` updates. This differs from the `SYSDATE()` target below; confirm the intended timestamp policy and the live schema before reconciling them. No versioned SQL schema script or registration-specific test is present in the repository.

## 1. Technology and module layout

Use a mutually compatible, supported combination of Java, Spring Boot and Spring AI versions selected from their current documentation. Main dependencies: Spring Web, Validation, Security, OAuth2 Client, Data JPA, MySQL driver, Actuator, springdoc OpenAPI, Spring AI, Maven and test dependencies (JUnit, Spring Security Test and Testcontainers MySQL).

```text
com.example.wallet
  auth/          registration, JWT, refresh and OAuth
  user/          profile and simulated KYC
  wallet/        wallet lifecycle and limits
  beneficiary/   saved recipient wallets
  transaction/   money operations and idempotency
  ledger/        accounts, postings and reconciliation
  statement/     history, reports and CSV
  risk/          deterministic fraud rules and review
  audit/         append-only audit events
  ai/            Spring AI client, read-only tools and jobs
  outbox/        durable background event processing
  common/        error DTOs, security principal, time and config
```

Within each module use `controller`, `service`, `repository`, `entity` and `dto` as needed, without forcing a large abstraction hierarchy. Controllers do not contain financial logic; services own transaction boundaries. Maintain reviewed, versioned SQL scripts for schema creation and changes, and apply them manually before starting the application. Record which scripts were applied to each database; the application does not apply or track them. Hibernate schema mode is `validate`, so it checks mappings but does not create or update tables.

### 1.1 Controller and endpoint mapping

The following controller names are suggested, not required. These packages are modules in one application, not separate services. Paths are relative to `/api/v1` unless noted. See section 5 for request, response and authorization rules.

| Module | Suggested controller or handler | Endpoints |
|---|---|---|
| `auth` | `AuthController` | `POST /auth/register`, `POST /auth/login`, `POST /auth/refresh`, `POST /auth/logout` |
| `auth` | Spring Security OAuth handlers | `GET /oauth2/authorization/{provider}` and provider callback; these paths may be outside `/api/v1`. The secure callback handoff still needs design. |
| `user` | `UserController` | `GET/PATCH /users/me`, `GET /users/me/kyc` |
| `user` | `AdminUserController` | `GET /admin/users`, `PATCH /admin/users/{id}/kyc` |
| `wallet` | `WalletController` | `POST/GET /wallets`, `GET /wallets/{id}`, `GET/PATCH /wallets/{id}/limits` |
| `wallet` | `AdminWalletController` | `PATCH /admin/wallets/{id}/freeze`, `PATCH /admin/wallets/{id}/unfreeze` |
| `beneficiary` | `BeneficiaryController` | `POST/GET /beneficiaries`, `GET/PATCH/DELETE /beneficiaries/{id}` |
| `transaction` | `TransactionController` | `POST /transactions/deposit`, `POST /transactions/withdraw`, `POST /transactions/transfer`, `GET /transactions`, `GET /transactions/{reference}` |
| `statement` | `StatementController` | `GET /wallets/{id}/statement`, `GET /wallets/{id}/statement/export`, `GET /wallets/{id}/spending-summary` |
| `risk` | `AdminFraudController` | `GET /admin/fraud-flags`, `PATCH /admin/fraud-flags/{id}`, `GET /admin/fraud-flags/{id}/explanation` |
| `ai` | `AiController` | `POST /ai/chat`, `GET /ai/insights/monthly` |

`ledger` and `outbox` provide internal services and workers; no public endpoints are specified. `audit` records events and may expose authorized audit views later, but their routes are not yet defined. `common` contains shared code and needs no feature controller. Swagger/OpenAPI and Actuator endpoints are provided by framework integrations, outside the normal API prefix, and their exposure must be controlled.

Ownership checks apply independently of roles. Admin and fraud endpoints are admin-only initially; support access requires a separate explicit permission design.

## 2. Baseline decisions

| Concern | Initial decision |
|---|---|
| Currency | INR only, `DECIMAL(19,2)`; exchange values as decimal strings. |
| Time | Use MySQL `SYSDATE()` for database-generated current timestamps. Configure and verify the database server and session time zones as UTC operationally; display and daily limits use `Asia/Kolkata`. The application does not set a JDBC/session time zone. |
| Transactions | MySQL InnoDB; `READ_COMMITTED`; financial updates under pessimistic wallet locks. |
| Wallets | Multiple per customer; customer balances cannot go negative. |
| Limits | Per-transaction and daily **outgoing** amounts; defaults and maximums supplied by configuration. |
| Fraud | Post-commit flag-only checks; they do not hold or reject a transfer in the initial version. |
| Idempotency | Required for each money-moving request, scoped by user + operation + key; success stored atomically with the operation. |
| Async | MySQL outbox and a database-backed worker; Kafka is a future delivery mechanism. |
| Reversal | Not in the initial API. Design compensating transactions separately before adding an admin endpoint. |

Use `BigDecimal`, reject amounts less than or equal to zero, amounts with more than two fractional digits, or values that do not fit the database precision. Canonicalise accepted amounts to two decimal places before hashing and persistence. Use UTC `Instant` in Java; document and test the database mapping and timezone explicitly. `SYSDATE()` returns the current time in the MySQL session time zone, so UTC storage depends on the database and sessions being configured correctly outside the application.

## 3. Data model

```mermaid
erDiagram
    USERS ||--o{ OAUTH_ACCOUNTS : owns
    USERS ||--o{ REFRESH_TOKENS : owns
    USERS ||--o{ WALLETS : owns
    USERS ||--o{ BENEFICIARIES : saves
    WALLETS ||--|| LEDGER_ACCOUNTS : backed_by
    WALLETS ||--o{ BENEFICIARIES : recipient
    MONEY_TRANSACTIONS ||--|{ LEDGER_ENTRIES : contains
    LEDGER_ACCOUNTS ||--o{ LEDGER_ENTRIES : receives
    USERS ||--o{ IDEMPOTENCY_RECORDS : owns
    MONEY_TRANSACTIONS ||--o{ FRAUD_FLAGS : may_have
    MONEY_TRANSACTIONS ||--o{ OUTBOX_EVENTS : creates
```

Common columns: numeric `BIGINT` primary key, `created_at` in UTC, and `updated_at` where mutable. All foreign keys use restrictive deletion unless specified; do not cascade-delete financial records.

| Table | Important fields and constraints |
|---|---|
| `users` | `id`, unique normalised `email`, nullable `password_hash` for OAuth-only users, `full_name`, `role` (`CUSTOMER`, `SUPPORT`, `ADMIN`), `kyc_status` (`PENDING`, `VERIFIED`), `user_enabled`, timestamps. Normalisation and uniqueness must be enforced consistently. |
| `oauth_accounts` | `id`, `user_id` FK, `provider`, `provider_subject`; unique `(provider, provider_subject)`. |
| `refresh_tokens` | `id`, `user_id` FK, unique `token_hash`, `family_id`, `expires_at`, `used_at`, `revoked_at`, `created_at`. Never store raw tokens. |
| `wallets` | `id`, `user_id` FK, unique non-secret `public_ref`, `currency` fixed to `INR`, `balance DECIMAL(19,2)`, `status` (`ACTIVE`, `FROZEN`, `CLOSED`), `per_transaction_limit`, `daily_limit`, `version`, timestamps; index `(user_id, id)`. |
| `ledger_accounts` | `id`, `account_type` (`WALLET`, `CLEARING`), nullable unique `wallet_id` FK. Exactly one account per wallet; exactly one configured INR clearing account. |
| `money_transactions` | `id`, unique public `reference`, `initiator_user_id` FK, `type` (`DEPOSIT`, `WITHDRAWAL`, `TRANSFER`), `amount`, `currency`, `description`, `category` (allowlisted, initially `UNCATEGORISED`), `created_at`. Rows represent committed operations only; category is advisory metadata, not part of the ledger. |
| `ledger_entries` | `id`, `transaction_id` FK, `ledger_account_id` FK, `direction` (`DEBIT`, `CREDIT`), positive `amount`, `created_at`; unique `(transaction_id, direction)` in the initial two-entry model; index `(ledger_account_id, created_at, id)`. |
| `idempotency_records` | `id`, `user_id` FK, `operation`, `idempotency_key`, `request_hash`, nullable `response_status` and `response_json`, `created_at`; unique `(user_id, operation, idempotency_key)`. Response fields are filled before commit; incomplete claims are not visible outside their uncommitted transaction. |
| `beneficiaries` | `id`, `user_id` FK, `recipient_wallet_id` FK, `nickname`, timestamps; unique `(user_id, recipient_wallet_id)`. |
| `fraud_flags` | `id`, `transaction_id` FK, `rule_code`, `facts_json`, `status` (`OPEN`, `CLEARED`, `CONFIRMED`), nullable `reviewer_id`, `reviewed_at`, `ai_summary`; unique `(transaction_id, rule_code)`. |
| `audit_logs` | `id`, nullable `actor_user_id`, `action`, `entity_type`, `entity_id`, `details_json`, `request_id`, `created_at`; avoid sensitive data in details. |
| `outbox_events` | `id`, `event_type`, `aggregate_id`, `payload_json`, `status` (`PENDING`, `PROCESSING`, `DONE`, `FAILED`), `attempts`, `available_at`, `locked_until`, `created_at`; index `(status, available_at, id)`. |
| `ai_usage_logs` | `id`, `user_id` FK, `feature`, nullable token counts, `latency_ms`, `outcome`, `created_at`; no raw prompts or responses by default. |
| `ai_monthly_summaries` | `id`, `user_id` FK, `month`, `status` (`PENDING`, `READY`, `FAILED`), nullable `summary_text`, timestamps; unique `(user_id, month)`. Treat the text as sensitive user data and apply a retention policy. |

Add database checks where supported for positive amounts, valid statuses and non-negative customer balances. A database check cannot by itself enforce cross-row balanced entries; use the transaction service plus reconciliation. Enforce ledger append-only behaviour using separate DB permissions where feasible. Restrict write access to internal clearing accounts.

### 3.1 Ledger convention

Every transaction contains one debit and one credit for the same positive amount. For every ledger account:

```text
signed balance = sum(credits) - sum(debits)
```

A customer's wallet `balance` equals its ledger account's signed balance. The internal clearing account may have a negative signed balance; it is a simulation-only balancing account, not a real bank balance.

| Operation | Debit account | Credit account | Wallet balance change |
|---|---|---|---|
| Add ₹500 | Clearing | Customer wallet | `+500.00` |
| Withdraw ₹100 | Customer wallet | Clearing | `-100.00` |
| Transfer ₹200 | Sender wallet | Recipient wallet | `-200.00`, `+200.00` |

The clearing account has no separately updated cached balance, so unrelated deposits do not contend on one clearing balance row. Ledger entries remain the authoritative clearing history.

## 4. API conventions

Base path `/api/v1`, except Spring Security OAuth endpoints and operational endpoints. All money operations require `Idempotency-Key`, for example a UUID; reject missing, blank or oversized keys (e.g. maximum 128 characters). HTTPS is required in deployed environments.

Standard error:

```json
{
  "code": "INSUFFICIENT_FUNDS",
  "message": "Insufficient wallet balance",
  "requestId": "f5f6c3ef-3f63-4df5-bcf5-11b68cc07671",
  "fieldErrors": []
}
```

Use `400` malformed or validation errors, `401` missing/invalid authentication, `403` forbidden, `404` resource unavailable to the caller, `409` conflicting idempotency key or wallet state, `422` business-rule rejection such as insufficient funds, `429` rate limit, and `503` temporary dependency or database unavailability. Do not expose SQL errors, stack traces or secrets. Document one consistent mapping in OpenAPI.

Complete centralized exception handling for these responses, including request validation failures and duplicate registration. Initial handlers exist, but must not expose raw exception messages, passwords or other sensitive values; map confirmed concurrent email-uniqueness violations to `409` and correlate request IDs with logs.

Paginated responses include `items`, `page`, `size`, `totalElements` and `totalPages`. Default page size 20, maximum 100; allowlist sort fields. For live changing datasets, document that offset pagination can shift; use keyset pagination if stable traversal is required.

## 5. API contracts

### 5.1 Authentication and profile

| Method and path | Request / response / rules |
|---|---|
| `POST /auth/register` | Create an application user using `email`, `password`, `fullName`; returns `201` with public user details. Normalise email, validate input, hash password. Wallet creation is a separate authenticated operation; no bank registration is involved. |
| `POST /auth/login` | `email`, `password`; returns access and refresh tokens. Invalid credentials get a generic error. |
| `POST /auth/refresh` | Refresh token; atomically rotate and return new access and refresh tokens. |
| `POST /auth/logout` | Revoke refresh token/family and return `204`. Access JWT remains valid until expiry unless a separate revocation mechanism is added. |
| `GET/PATCH /users/me` | Read or update the authenticated user's allowed profile fields; roles and KYC cannot be self-edited. |
| `GET /users/me/kyc` | Return simulated KYC status. |
| `GET /oauth2/authorization/{provider}` | Initiate OAuth; callback issues the application's session credentials via a separately designed secure handoff. |

Initial API-client token response:

```json
{
  "accessToken": "<jwt>",
  "tokenType": "Bearer",
  "expiresIn": 900,
  "refreshToken": "<opaque-random-token>"
}
```

Do not place tokens in URLs or logs. For a future browser frontend, separately select an appropriate cookie/session and CSRF strategy; avoid exposing OAuth tokens in redirects.

### 5.2 Wallets and beneficiaries

| Method and path | Request / rules |
|---|---|
| `POST /wallets` | Create an INR wallet and ledger account in one transaction; return `201`. |
| `GET /wallets` | List caller's wallets. |
| `GET /wallets/{id}` | Return ID, public reference, currency, balance and status if owned. |
| `GET /wallets/{id}/limits` | Return applicable per-transaction and daily limits. |
| `PATCH /wallets/{id}/limits` | Owner changes limits within server-defined maximums; take the same wallet lock used by money operations. |
| `POST /beneficiaries` | `recipientWalletRef`, `nickname`; resolve an active recipient and save it for the caller. Return only minimal recipient information. |
| `GET /beneficiaries` and `GET /beneficiaries/{id}` | Return caller-owned beneficiaries. |
| `PATCH /beneficiaries/{id}` | Update nickname only. |
| `DELETE /beneficiaries/{id}` | Remove the caller's saved reference; never delete the recipient wallet. |

Avoid unrestricted enumeration of wallet references; use unguessable public references, rate limits and minimal lookup responses. They are identifiers, not credentials.

### 5.3 Money operations

| Method and path | Body | Meaning |
|---|---|---|
| `POST /transactions/deposit` | `walletId`, `amount`, optional `description` | Simulated Add Money to an owned active wallet. |
| `POST /transactions/withdraw` | `walletId`, `amount`, optional `description` | Simulated withdrawal from an owned active wallet. |
| `POST /transactions/transfer` | `sourceWalletId`, `beneficiaryId`, `amount`, optional `description` | Transfer from an owned wallet to a saved beneficiary's wallet. |
| `GET /transactions` | Optional `walletId`, `from`, `to`, `type`, pagination | Return transactions visible to the caller. |
| `GET /transactions/{reference}` | None | Return a transaction only if the caller owns a participating wallet. |

All three POST operations require an `Idempotency-Key`. Withdrawals and transfers count against the outgoing limits; deposits do not. In the initial version, a transfer to the same wallet is rejected. Define whether users can transfer between their own different wallets as a product policy; the default here is **allowed**.

Example:

```http
POST /api/v1/transactions/transfer
Authorization: Bearer <access-token>
Idempotency-Key: 7a2c6af2-6fbb-4e1b-83de-5b0d9164be88
Content-Type: application/json
```

```json
{
  "sourceWalletId": 101,
  "beneficiaryId": 12,
  "amount": "500.00",
  "description": "Dinner"
}
```

Success `201`:

```json
{
  "reference": "txn_01JEXAMPLE",
  "type": "TRANSFER",
  "status": "COMPLETED",
  "amount": "500.00",
  "currency": "INR",
  "createdAt": "2026-12-13T04:00:00Z"
}
```

The public reference is an opaque unique identifier; the example is illustrative. A replay returns the original status and body; a reused key with a different canonical request returns `409`.

### 5.4 Statements and AI

| Method and path | Rules |
|---|---|
| `GET /wallets/{id}/statement?from=2026-12-01&to=2026-12-31` | Owner-only; dates are inclusive IST calendar dates, converted to a UTC half-open interval. Apply pagination. |
| `GET /wallets/{id}/statement/export?from=...&to=...&format=csv` | Owner-only CSV; bound the allowed date range and row count. Escape spreadsheet formula prefixes in untrusted fields. |
| `GET /wallets/{id}/spending-summary?from=...&to=...` | Return deterministic outgoing totals grouped by category. |
| `POST /ai/chat` | `{\"message\":\"How much did I spend on food last month?\"}`; authenticated, rate-limited, read-only tool access. |
| `GET /ai/insights/monthly?month=2026-12` | Return available generated summary or an explicit pending/unavailable status. |

### 5.5 Administration and operations

| Method and path | Rules |
|---|---|
| `GET /admin/users` | Admin-only initially, with minimal returned fields. |
| `PATCH /admin/users/{id}/kyc` | Admin changes simulated KYC status; require reason and audit. |
| `PATCH /admin/wallets/{id}/freeze` and `/unfreeze` | Admin only; lock wallet, validate transition, require reason and audit in same transaction. |
| `GET /admin/fraud-flags` | List flags, filtered and paginated. |
| `PATCH /admin/fraud-flags/{id}` | Admin reviews flag; require decision and reason, with audit. |
| `GET /admin/fraud-flags/{id}/explanation` | Return advisory AI explanation if available; do not trigger money movement. |
| `/swagger-ui/index.html`, `/v3/api-docs` | OpenAPI documentation; exposure controlled by environment. |
| `/actuator/health`, `/actuator/prometheus` | Probe and metrics endpoints; restrict external access. |

### 5.6 Detailed endpoint contract working draft

This section covers each endpoint listed above. Existing decisions and the explicitly agreed policies below are requirements. **JSON shapes and success statuses labeled proposed are examples for discussion, not approved contracts.** Fields, status codes, limits, and behaviors marked TBD must be decided before implementing the affected endpoint. In particular, do not implement a proposed security behavior as an agreed policy without review.

Agreed clarifications:

- Registration of an already registered normalized email returns `409`; this exposes whether an email is registered. All three fields are required. Email must have a valid format without a provider restriction; password must be at least eight characters; full name permits only English letters (`A-Z`, `a-z`) and ordinary spaces, and cannot be blank. The current implementation also limits email to 254 characters, full name to 255 Java string-length units and passwords to 72 UTF-8 bytes; final length and password-complexity policies remain subject to review.
- Logout revokes the presented refresh-token family and returns `204` even if that token is invalid or already revoked. How the refresh token is transported for refresh and logout is TBD; do not put it in a URL or log it. Access tokens already issued remain valid until expiry.
- Admin and fraud endpoints are admin-only initially. No support permissions are granted by these contracts.

#### Common request and error rules

- Paths in the tables are relative to `/api/v1` except the explicitly marked OAuth and operational paths.
- `Public` means no access token; `User` means `Authorization: Bearer <access-token>`; `Admin` additionally requires an admin role. Resource ownership is required where stated even for authenticated callers. `Admin` is not permission to move customer funds.
- Requests with a JSON body use `Content-Type: application/json`; JSON responses use `application/json`. GET and DELETE endpoints below have no body unless explicitly specified. A `204` response has no body. CSV export uses `text/csv`.
- Money-moving POSTs also require a nonblank `Idempotency-Key`; the exact maximum length is TBD (128 characters is an example in section 4). Decimal amounts are JSON strings, positive, at most two fractional digits, and must fit `DECIMAL(19,2)`. Accepted values are canonicalized to two decimal places. Only successful operations are retained for replay; see section 6 for retry and retention semantics.
- Dates use `YYYY-MM-DD`; statement dates are inclusive IST dates. Timestamps in examples are UTC ISO-8601 strings. Page and size follow section 4; exact supported sort fields and any unspecified defaults are TBD.
- All error responses use the section 4 envelope. `400` means malformed/invalid request, `401` missing/invalid authentication or credentials, `403` insufficient role, `404` resource unavailable to the caller, `409` a conflict, `422` a business-rule rejection, `429` rate limit, and `503` temporary dependency unavailability. The tables list the *additional applicable* errors to consider; `400`, `429`, and `503` can apply wherever relevant. Authenticated endpoints can additionally return `401`; admin endpoints can additionally return `403`. Exact error codes and messages for individual cases remain TBD unless specified.
- Numeric IDs below are illustrative. Public references are opaque identifiers. Responses must never include password hashes, raw credentials other than the intended token response, or unrestricted internal ledger fields.

#### Proposed reusable JSON response examples

These are illustrative shapes, **not finalized DTOs**. They let each endpoint table point to a complete example without repeating it. Whether fields not already required in sections 4–5 are exposed is TBD.

`UserView` (proposed):

```json
{"id": 1, "email": "asha@example.com", "fullName": "Asha Sharma"}
```

`KycView` (proposed):

```json
{"status": "PENDING"}
```

`WalletView` (proposed):

```json
{"id": 101, "publicRef": "wallet_example", "currency": "INR", "balance": "500.00", "status": "ACTIVE"}
```

`LimitsView` (proposed; values are examples, not policy defaults):

```json
{"perTransactionLimit": "5000.00", "dailyLimit": "10000.00"}
```

`BeneficiaryView` (proposed):

```json
{"id": 12, "recipientWalletRef": "wallet_recipient_example", "nickname": "Rahul"}
```

`TransactionView` (proposed for reads; the money-operation success shape is already defined in section 5.3):

```json
{"reference": "txn_example", "type": "TRANSFER", "status": "COMPLETED", "amount": "500.00", "currency": "INR", "createdAt": "2026-12-13T04:00:00Z"}
```

`Page<T>` (section 4 envelope, with a proposed item example):

```json
{"items": [{"reference": "txn_example", "type": "TRANSFER", "status": "COMPLETED", "amount": "500.00", "currency": "INR", "createdAt": "2026-12-13T04:00:00Z"}], "page": 0, "size": 20, "totalElements": 1, "totalPages": 1}
```

`FlagView` (proposed):

```json
{"id": 42, "transactionReference": "txn_example", "ruleCode": "HIGH_VALUE", "status": "OPEN"}
```

#### Authentication and profile

The login/refresh token response is the example in section 5.1. Refresh-token reuse detection, concurrent refresh handling, and refresh/logout transport remain TBD; resolve them before implementing those flows.

| Method and path | Access; request example or parameters | Success example | Validation and additional errors |
|---|---|---|---|
| `POST /auth/register` | Public; `{"email":"asha@example.com","password":"<password>","fullName":"Asha Sharma"}` | `201`; `UserView` proposed | Apply the agreed registration rules above; normalize email and enforce uniqueness in DB. Current additional limits and pending policy review are noted above. Duplicate email `409`, including concurrent requests. No password or hash in response. |
| `POST /auth/login` | Public; `{"email":"asha@example.com","password":"<password>"}` | `200` proposed; token response in section 5.1 | Required credentials; invalid credentials `401` with a generic message. Exact disabled-user behavior TBD. |
| `POST /auth/refresh` | Public; a refresh token is required, **transport and body shape TBD** | `200` proposed; section 5.1 token response | Atomically rotate; invalid/expired/reused token handling and concurrent refresh policy TBD. |
| `POST /auth/logout` | Access requirement and refresh-token transport **TBD**; token family is identified by the presented refresh token | `204`, no body | Revoke family; return `204` for an invalid/already-revoked token. Whether a missing token is a validation error is TBD. |
| `GET /users/me` | User; no body | `200` proposed; `UserView` | Current principal only; exact exposed fields TBD. |
| `PATCH /users/me` | User; proposed `{"fullName":"Asha Sharma"}` | `200` proposed; `UserView` | Allowed editable fields, null/empty semantics, and bounds TBD; roles and KYC cannot be self-edited. |
| `GET /users/me/kyc` | User; no body | `200` proposed; `KycView` | Current principal only; simulated status, not real identity verification. |
| `GET /oauth2/authorization/{provider}` | Public; Spring Security path outside `/api/v1`; provider e.g. `google` or `github` when configured | Redirect to provider; redirect details and status are framework/provider-dependent | Provider allowlist/configuration required; behavior for an unavailable provider TBD. Callback path, account-linking proof, and secure token handoff are not yet designed; no callback payload is specified. |

#### Wallets and beneficiaries

| Method and path | Access; request example or parameters | Success example | Validation and additional errors |
|---|---|---|---|
| `POST /wallets` | User; body requirement TBD; proposed `{}` if a body is used | `201`; `WalletView` proposed | Create INR wallet and ledger account atomically; limit defaults configured by server. Currency selection and request fields TBD. |
| `GET /wallets` | User; no body; pagination TBD | `200` proposed; proposed `{"items":[{"id":101,"publicRef":"wallet_example","currency":"INR","balance":"500.00","status":"ACTIVE"}]}` | Return only caller-owned wallets; list envelope/pagination TBD. |
| `GET /wallets/{id}` | User; numeric wallet `id`; no body | `200` proposed; `WalletView` | Owner only; `404` if unavailable to caller. |
| `GET /wallets/{id}/limits` | User; wallet `id`; no body | `200` proposed; `LimitsView` | Owner only; `404` if unavailable. |
| `PATCH /wallets/{id}/limits` | User; proposed `{"perTransactionLimit":"5000.00","dailyLimit":"10000.00"}` | `200` proposed; `LimitsView` | Owner only; use wallet lock; limits within configured policy. Partial-update/null semantics and bounds TBD; `404` unavailable, `409` wallet-state conflict. |
| `POST /beneficiaries` | User; `{"recipientWalletRef":"wallet_recipient_example","nickname":"Rahul"}` | `201`; `BeneficiaryView` proposed | Resolve active recipient, return minimal data; nickname bounds and self-beneficiary policy TBD. `404` unavailable recipient; duplicate handling TBD. |
| `GET /beneficiaries` | User; no body; pagination TBD | `200` proposed; proposed `{"items":[{"id":12,"recipientWalletRef":"wallet_recipient_example","nickname":"Rahul"}]}` | Return caller-owned records only; list envelope/pagination TBD. |
| `GET /beneficiaries/{id}` | User; beneficiary `id`; no body | `200` proposed; `BeneficiaryView` | Owner only; `404` unavailable. |
| `PATCH /beneficiaries/{id}` | User; `{"nickname":"Rahul"}` | `200` proposed; `BeneficiaryView` | Owner only; nickname only; length/null rules TBD; `404` unavailable. |
| `DELETE /beneficiaries/{id}` | User; beneficiary `id`; no body | `204` proposed, no body | Owner only; remove reference, not recipient wallet; `404` unavailable. Repeat-delete behavior TBD. |

#### Money and history

For each money-moving request, a replay of a committed matching key returns the original status and body; reuse with a different canonical request returns `409`. The exact retention window is TBD. Requests failing validation or business rules do not retain a successful idempotency record.

| Method and path | Access; request example or parameters | Success example | Validation and additional errors |
|---|---|---|---|
| `POST /transactions/deposit` | User + `Idempotency-Key`; `{"walletId":101,"amount":"500.00","description":"Example"}` (`description` optional) | `201`; proposed section 5.3 success shape with `"type":"DEPOSIT"` | Owner, active wallet, valid amount; `404` unavailable, `409` idempotency/state conflict. Description bounds TBD. Simulated only. |
| `POST /transactions/withdraw` | User + `Idempotency-Key`; `{"walletId":101,"amount":"100.00","description":"Example"}` (`description` optional) | `201`; proposed section 5.3 success shape with `"type":"WITHDRAWAL"` | Owner, active wallet, valid amount, sufficient balance and outgoing limits; `404` unavailable, `409` idempotency/state conflict, `422` business-rule rejection. |
| `POST /transactions/transfer` | User + `Idempotency-Key`; exact request example in section 5.3 | `201`; exact success example in section 5.3 | Owner source and beneficiary, active wallets, distinct wallet IDs, balance and outgoing limits; `404` unavailable, `409` idempotency/state conflict, `422` business-rule rejection. Transfers between different wallets of the same user are allowed. |
| `GET /transactions` | User; optional `walletId`, `from`, `to`, `type`, `page`, `size`, sort; no body | `200` proposed; `Page<TransactionView>` | Only participating owned wallets; `404` if an explicitly requested wallet is unavailable. Date interpretation, optional filter combinations and sort allowlist TBD. |
| `GET /transactions/{reference}` | User; transaction reference; no body | `200` proposed; `TransactionView` | Caller must own a participating wallet; `404` if unavailable. |

#### Statements and AI

| Method and path | Access; request example or parameters | Success example | Validation and additional errors |
|---|---|---|---|
| `GET /wallets/{id}/statement` | User; required `from=2026-12-01`, `to=2026-12-31`; `page`, `size`, sort as supported; no body | `200` proposed; `Page<TransactionView>` with statement-specific fields TBD | Owner only; inclusive IST dates; validate `from <= to`; permitted range and sort TBD; `404` unavailable. |
| `GET /wallets/{id}/statement/export` | User; `from`, `to`, `format=csv`; no body | `200` proposed, `text/csv`; sample below | Owner only; inclusive IST dates, bounded range/row count (limits TBD); escape spreadsheet formulas; `404` unavailable. |
| `GET /wallets/{id}/spending-summary` | User; `from=2026-12-01`, `to=2026-12-31`; no body | `200` proposed; `{"currency":"INR","total":"500.00","categories":[{"category":"UNCATEGORISED","amount":"500.00"}]}` | Owner only; validate date range; maximum span and category representation TBD; `404` unavailable. |
| `POST /ai/chat` | User; `{"message":"How much did I spend on food last month?"}` | `200` proposed; `{"answer":"Your recorded food spending was ... "}` | Read-only user-scoped tools, bounded input/output and rate limit; exact sizes, provider-failure response and category policy TBD. AI output is advisory; no money-moving tools. |
| `GET /ai/insights/monthly` | User; `month=2026-12`; no body | `200` proposed; `{"month":"2026-12","status":"READY","summary":"Advisory summary."}` | Validate `YYYY-MM`; only own data. Pending/unavailable status codes and shapes, retention and generation behavior TBD. |

Proposed CSV shape (column names and additional columns TBD):

```csv
reference,type,amount,currency,createdAt
txn_example,TRANSFER,500.00,INR,2026-12-13T04:00:00Z
```

#### Administration and operational endpoints

All `/admin` entries require Admin access. Each mutation requires a reason and an audit record. Filter allowlists, reasons' length limits and detailed response fields remain TBD.

| Method and path | Access; request example or parameters | Success example | Validation and additional errors |
|---|---|---|---|
| `GET /admin/users` | Admin; pagination/filter parameters TBD; no body | `200` proposed; `Page<UserView>` | Minimal fields; filter/sort allowlist TBD. |
| `PATCH /admin/users/{id}/kyc` | Admin; proposed `{"status":"VERIFIED","reason":"Simulation review"}` | `200` proposed; `KycView` | Allowed statuses `PENDING`/`VERIFIED`; reason required; simulated only. `404` unavailable; transition/conflict policy TBD. |
| `PATCH /admin/wallets/{id}/freeze` | Admin; proposed `{"reason":"Review"}` | `200` proposed; `WalletView` | Lock wallet, validate transition, audit atomically; `404` unavailable, `409` invalid state. Repeat-action policy TBD. |
| `PATCH /admin/wallets/{id}/unfreeze` | Admin; proposed `{"reason":"Review complete"}` | `200` proposed; `WalletView` | Lock wallet, validate transition, audit atomically; `404` unavailable, `409` invalid state. Repeat-action policy TBD. |
| `GET /admin/fraud-flags` | Admin; filter and pagination parameters TBD; no body | `200` proposed; `Page<FlagView>` | Only minimal permitted facts; filter/sort allowlist TBD. |
| `PATCH /admin/fraud-flags/{id}` | Admin; proposed `{"status":"CLEARED","reason":"Reviewed"}` | `200` proposed; `FlagView` | Review decision and reason required; allowed transitions TBD; `404` unavailable, `409` state conflict. |
| `GET /admin/fraud-flags/{id}/explanation` | Admin; no body | `200` proposed; `{"status":"READY","explanation":"Advisory explanation."}` | Read-only advisory explanation; `404` unavailable. Pending/failure behavior and exact response TBD. |
| `GET /swagger-ui/index.html` | Outside `/api/v1`; environment-controlled access; no body | `200` HTML, framework-generated | Availability and authorization by environment TBD. |
| `GET /v3/api-docs` | Outside `/api/v1`; environment-controlled access; no body | `200` OpenAPI JSON, e.g. `{"openapi":"<version>","info":{},"paths":{}}` (illustrative, not a complete document) | Availability and authorization by environment TBD. |
| `GET /actuator/health` | Outside `/api/v1`; restricted operational access; no body | `200` proposed; `{"status":"UP"}` | Health detail exposure and authentication configuration TBD; status may reflect unhealthy dependencies. |
| `GET /actuator/prometheus` | Outside `/api/v1`; restricted operational access; no body | `200` metrics text, e.g. `# HELP ...` | Exposure, authorization and Prometheus registry dependency TBD; metrics contain no user-ID labels. |

Audit routes are not defined; do not invent them until authorized audit views have a separate contract. Framework-generated OpenAPI and Actuator response schemas vary by configuration and version.

## 6. Transfer implementation

```mermaid
sequenceDiagram
    participant C as Customer
    participant API as Transfer controller
    participant S as Money service
    participant DB as MySQL / InnoDB
    participant W as Outbox worker

    C->>API: POST transfer + JWT + idempotency key
    API->>API: Authenticate and validate request
    API->>S: transfer(principal, key, request)
    S->>DB: Begin transaction and insert idempotency claim
    S->>DB: Lock wallets in ascending ID order
    S->>DB: Check ownership, status, limits and balance
    S->>DB: Insert transaction and debit/credit entries
    S->>DB: Update wallet balances and insert audit and outbox
    S->>DB: Store successful response in idempotency row
    S->>DB: Commit
    S-->>API: Result
    API-->>C: 201 Created
    W->>DB: Claim committed outbox event
    W->>DB: Store fraud flags / categorisation result
```

### Transfer flow in plain language

Suppose **Asha sends ₹500 to Rahul**:

1. **Validate the request:** Check the amount and other fields. Convert the accepted amount to a consistent format and calculate a hash of the operation and validated request fields.
2. **Start a database transaction and claim the idempotency key:** If a successful request with the same key and matching details already exists, return its stored result. If the key was used with different details, return a conflict.
3. **Find the recipient:** Resolve Rahul's wallet through Asha's saved beneficiary.
4. **Lock both wallets:** Lock them one by one in ascending wallet ID order, so concurrent operations cannot change their balances while this transfer is being processed.
5. **Check the transfer:** Re-check the beneficiary, Asha's ownership, both wallet statuses and currency. Reject a transfer to the same wallet, insufficient funds or an exceeded outgoing limit.
6. **Record the money movement:** Create the transaction and matching ledger entries: a ₹500 **debit** for Asha and a ₹500 **credit** for Rahul.
7. **Update balances:** Subtract ₹500 from Asha's wallet and add ₹500 to Rahul's.
8. **Save supporting records:** Add an audit record and an outbox event for background work. Store the successful response against the idempotency key.
9. **Commit and respond:** Save all the changes together, then return the response. If a step fails before commit, roll back the transaction so none of its changes are saved.

After commit, a background worker can process the outbox event for fraud checks or AI categorisation. Temporary database lock failures can trigger a limited retry of the **whole** transaction.

Make the locking queries execute in actual ascending order; an `ORDER BY` alone is not proof of lock acquisition order in all query plans. Retrieve locks explicitly in that order. After locking, read current wallet and limit state, and calculate daily usage with an appropriate current read in the same transaction. Every path that changes an outgoing balance or its limits must follow the same wallet-locking protocol.

**Duplicate key handling:** the unique insert can wait for an uncommitted competing insert. If it reports a duplicate, roll back that attempt and read the committed record in a fresh transaction; compare request hashes and either replay or return `409`. If the competing transaction rolls back, the insert may succeed. Bound lock waits and return a retryable error if exhausted. Do not catch a uniqueness exception and continue using a rollback-only JPA transaction.

The initial design stores only successful idempotency results. A business-rule rejection rolls back the claim; a later retry with the same key can produce a different outcome if state changes. Document this contract to clients. Retain committed keys for a documented retry window; after cleanup, reuse can execute a new operation, so clients must generate fresh keys and never retry beyond that window without checking transaction history. For a realistic financial deployment, choose retention based on risk and legal requirements.

Idempotency canonicalisation includes the API operation and all semantically relevant validated fields with deterministic formatting. Never hash raw JSON bytes alone: property order and decimal formatting may vary. Reject reuse with different content.

### Limits

Under the source-wallet lock, sum committed outgoing withdrawals and transfers in the IST calendar day. Compute `[startOfDayIST, nextStartOfDayIST)` as UTC instants and query indexed ledger history. Check `amount <= per_transaction_limit` and `daily_outgoing + amount <= daily_limit`. Use a consistent policy for all operations; do not depend on AI or cached values. For high volume, replace the sum with a transactionally updated daily counter.

### Failures and retries

Only committed successful transactions appear in `money_transactions`. Validation or insufficient-funds failures roll back without creating a financial transaction; log a sanitised failure event separately if required. Deadlock/lock-timeout retry wraps a **new** transaction each time and uses a small bounded count with backoff. Do not retry validation errors. The response is returned only after commit; a lost response is recovered via the idempotency key.

## 7. Authentication and authorisation internals

- `AuthenticationService`: register, verify credentials, issue access and refresh tokens.
- `JwtService`: sign and verify using configured keys; validate issuer, audience, expiry and token type.
- `RefreshTokenService`: issue cryptographically random opaque tokens, store a secure hash, atomically consume/rotate a token. Define token-family revocation on reuse and concurrency handling; test both.
- `OAuth2SuccessHandler`: identify accounts by `(provider, provider_subject)`. Do not automatically link an existing account solely because the email matches; require authenticated account linking or another explicit proof-of-control process.
- Use `@PreAuthorize` for coarse permissions and service/repository ownership checks for data access. Support role privileges must be explicitly enumerated.
- Use configurable access/refresh lifetimes; for example, 15 minutes and 7 days. Rotate signing keys and protect secrets.

## 8. Fraud, audit and background processing

### Fraud rules

Initially evaluate after commit and **flag only**. Examples: outgoing transaction above a configured amount, unusually frequent transfers or a first transfer to a beneficiary above a threshold. Persist rule code and minimal facts, not an unexplained AI score. Rules must be deterministic and tested. If future requirements need blocking, implement explicit pre-commit rules with a defined hold/release workflow.

### Outbox worker

1. Insert an outbox event in the same transaction as the money operation.
2. A worker atomically claims eligible rows with a lease; use a database-supported locking/claiming approach so multiple replicas do not process the same lease simultaneously.
3. Commit the claim, process the task, then mark success; on failure, increment attempts and schedule bounded backoff.
4. Recover expired leases after crashes. Processing is **at least once**: consumers must be idempotent using the event ID or a unique business key.
5. Mark exhausted jobs `FAILED`, alert and provide an authorised retry process. Monitor backlog and oldest-event age.

For future Kafka, publish from the outbox and mark after broker acknowledgement. A crash between publishing and marking can duplicate an event; Kafka consumers must deduplicate. Do not put sensitive data into event payloads unnecessarily.

### Audit and reconciliation

Write financial and admin audit events inside their transaction where possible. Record actor, action, resource ID, time and correlation ID, without raw tokens or unnecessary PII.

Run reconciliation over a consistent database snapshot: check each transaction's total debits equal credits, each wallet's signed ledger sum equals its stored balance, and customer balances are non-negative. Alert on discrepancies; never silently repair them. Coordinate scheduled runs across replicas and make runs idempotent.

## 9. Spring AI implementation

Suggested components:

| Component | Responsibility |
|---|---|
| `InsightsController` | Authenticate, validate and rate-limit chat requests. |
| `InsightsService` | Build bounded requests to Spring AI; apply timeout and handle provider errors. |
| `SpendingTools` | Server-bound user identity; read-only category totals, recent transactions and balances. |
| `CategorisationWorker` | Classify a limited transaction description into an allowlisted category. |
| `FraudExplanationWorker` | Explain stored deterministic rule facts without making a decision. |
| `MonthlySummaryWorker` | Summarise SQL-computed aggregates; coordinate work across replicas. |

Tool arguments may contain a bounded date range or result count, but never an authoritative user ID. Obtain the user identity from a trusted server-side context and pass it explicitly into the scoped tool implementation, including in asynchronous execution where security context propagation is not automatic. Validate tool requests and authorise each query. The model has no direct database, shell or money-moving tool.

Treat descriptions as untrusted input. Send only required fields; set provider-specific retention/privacy policies where available. Validate structured responses against an allowlist and size limit. If categorisation fails, leave it `UNCATEGORISED` and record failure for retry or review; don't invent a category. An AI outage must not affect a transfer. Track outcomes and latency without logging prompts by default.

## 10. Observability and configuration

- Request ID: generate or validate a bounded incoming ID, place it in MDC, return it in error responses and clear MDC after the request.
- Structured logs: timestamp, level, service, request ID, operation and safe result code; no credentials, raw tokens or full financial/AI content.
- Metrics: request and transfer latency, success/failure counts, lock retries, outbox backlog, reconciliation errors, AI timeouts and job failures. Avoid user IDs as metric labels.
- Actuator: liveness should not depend on transient external services; readiness should reflect dependencies required to serve traffic. Restrict management endpoints.
- Configuration: database URL/credentials, signing keys, OAuth settings, model endpoint, policy limits, timeouts and job settings through environment-specific configuration and secret management. Never commit secrets.

## 11. Deployment and data lifecycle

- Local Compose: application + MySQL with persistent volume; optional Ollama. Provide sample non-secret configuration.
- Container: multi-stage build, non-root runtime, pinned and scanned base image, graceful shutdown.
- Kubernetes: at least two app replicas, Service, HTTPS Ingress, resource requests/limits, probes, ConfigMap and managed Secrets. Configure HPA only after measurement.
- Schema changes: apply reviewed SQL scripts manually before deployment, coordinate execution and record applied versions; test backwards compatibility for rolling updates.
- MySQL: a single database is not highly available. Define backup schedule, retention, restore drills and recovery objectives. Demo StatefulSet storage is not a substitute for production HA.
- Retention: define separate retention for idempotency, audit, outbox, logs and AI metadata; do not delete financial records merely because a user deletes a beneficiary.

## 12. Test plan

| Test | Expected outcome |
|---|---|
| Deposit / withdraw / transfer | Exactly one balanced pair of postings; wallet projection matches ledger. |
| Insufficient balance or invalid status | No balance, ledger, outbox or successful idempotency record committed. |
| Same key + same request concurrently | Exactly one operation; both callers receive the same successful result. |
| Same key + different request | At most one succeeds; other receives conflict after committed result is visible. |
| Failure after postings but before commit | All financial changes and the idempotency claim roll back. |
| Response lost after commit | Retry returns the stored result without another transfer. |
| Concurrent outgoing transfers | No negative balance or limit overshoot; total wallet balances conserved for internal transfers. |
| Opposite-direction transfers | Fixed locking order avoids systematic deadlock; bounded retry handles transient conflicts. |
| Concurrent freeze and transfer | Result reflects serialised wallet state; no transfer after a committed freeze. |
| Cross-user access | Wallets, beneficiary records, statements and AI tools cannot expose another user's data. |
| Refresh rotation / OAuth linking | Reuse and concurrent refresh behave according to policy; matching email alone does not link accounts. |
| Worker crash / duplicate event | Lease recovery and idempotent processing avoid lost or duplicated effects. |
| AI timeout / malformed output | Explicit fallback or error; balances and money operations unaffected. |
| Reconciliation | Detect unbalanced entries and projection mismatch on a consistent snapshot. |

Use Testcontainers with the same MySQL major version and isolation settings as deployment for locking and schema-script tests. Test setup must apply the required SQL scripts to the test database before starting the application. Mocks alone cannot validate MySQL concurrency semantics.

## 13. Implementation milestones

1. Create project, profiles, a manual SQL schema workflow, health checks and basic error handling.
2. Implement users, auth, role checks and refresh-token tests.
3. Create wallets, ledger accounts and schema constraints using SQL scripts.
4. Implement add/withdraw/transfer, wallet locking, idempotency and concurrency tests.
5. Add beneficiaries, limits, statements, audit and reconciliation.
6. Add outbox worker, fraud flags and admin controls.
7. Add Spring AI read-only insights and background categorisation with failure handling.
8. Add Docker, CI and Kubernetes; document setup and demonstrate API flows.
9. Later add React, Kafka and Redis without changing MySQL's role as financial source of truth.