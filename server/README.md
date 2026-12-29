# Ledgerline sharing server

Splitwise-style sharing for Ledgerline: friends, groups, shared expenses, settlements and settle-up links.
NestJS + TypeScript + Postgres (Kysely over `pg`). Tests run on an in-process Postgres (PGlite, wasm), no Docker.

## What it stores, and what it never stores

It stores only what people choose to share: a profile (name, avatar, an optional UPI ID they choose to show),
friendships, groups and members, shared expenses with their shares, settlements, comments, an activity feed,
an audit log and push device tokens.

It never stores the owner's personal ledger, capture evidence, UTRs, bank or card account numbers, or raw
notification or email text. That is enforced three ways:

- There are no tables or columns for any of it (`test/e2e/privacy.e2e-spec.ts` fails if one appears).
- Requests with unknown fields are rejected (`forbidNonWhitelisted`), so a client can't send `utr` or
  `accountNumber` by mistake.
- Free text (descriptions, notes, comments, names) rejects runs of 9+ digits, which is what UTRs and account
  numbers look like (`NoLongDigitRuns`).

Balances are never stored. They are computed from live expenses and settlements on every read.
The server never moves money: settle-up returns a `upi://pay` link for the payer's own UPI app.

## Quick start

```bash
npm ci
npm test                      # unit + e2e on PGlite (about 30 s)
npm run lint                  # eslint + tsc
npm run build                 # -> dist/
DATABASE_URL=postgres://... npm run db:migrate
JWT_SECRET=... DATABASE_URL=postgres://... GOOGLE_CLIENT_IDS=... npm start
npm run openapi               # regenerates openapi.json (a test fails if it is stale)
```

Self-hosting: `cp .env.example .env`, fill it in, `docker compose up -d`. The container applies migrations,
then serves on port 3000 (bound to 127.0.0.1 in the compose file; put a TLS reverse proxy in front and set
`TRUST_PROXY=loopback, uniquelocal`; the server refuses to start in production without a `TRUST_PROXY` value).

## Environment

| Variable | Default | Notes |
|---|---|---|
| `JWT_SECRET` | none, required | At least 32 characters. Signs HS256 access tokens. |
| `DATABASE_URL` | none, required | `postgres://user:pass@host:5432/db` |
| `GOOGLE_CLIENT_IDS` | empty | Comma-separated OAuth client IDs (Android and web) accepted as ID-token audiences. Empty disables sign-in. |
| `PORT` | 3000 | |
| `JWT_ISSUER` | `ledgerline-sharing` | |
| `ACCESS_TOKEN_TTL_SECONDS` | 900 | Short-lived access JWT. |
| `REFRESH_TOKEN_TTL_DAYS` | 30 | Opaque, rotating, single use, stored only as SHA-256. Reuse revokes the whole session family. |
| `CORS_ORIGINS` | empty | Comma-separated browser origins. Empty allows none (the Android app needs no CORS). |
| `RATE_LIMIT_PER_MIN` | 120 | Per signed-in user (per IP when signed out). |
| `AUTH_RATE_LIMIT_PER_MIN` | 20 | Per IP, for sign-in, refresh, logout and invite preview/accept. |
| `INVITE_TTL_HOURS` | 168 | Default invite lifetime (max 720 per invite). |
| `INVITE_BASE_URL` | `ledgerline://invite/` | Invite links are this plus the token. |
| `FCM_SERVICE_ACCOUNT_PATH` | unset | Path to a Firebase service-account JSON (never commit it). Unset = push disabled. |
| `LOG_LEVEL` | `info` | pino level; `silent` in tests. Authorization headers and invite tokens are redacted. |
| `TRUST_PROXY` | `false`; **required** when `NODE_ENV=production` | Which proxies may set `X-Forwarded-For`: a comma list of addresses/CIDRs or `loopback`/`linklocal`/`uniquelocal`, a hop count, `true` (any; only if the port is reachable solely through the proxy) or `false` (direct clients). Rate limits are in memory, per server process. |
| `MIGRATIONS_DIR` | `./migrations` | Override only if you move the SQL files. |

## API

Full schema: `openapi.json`. All routes except `/health`, `/auth/*` and the invite preview need
`Authorization: Bearer <accessToken>`.

| Method | Path | What |
|---|---|---|
| GET | `/health` | Liveness and DB check |
| POST | `/auth/google` | `{idToken, inviteToken?}` -> user, tokens; signs up on first use; accepts the invite (claims a placeholder) |
| POST | `/auth/refresh` | Rotate refresh token |
| POST | `/auth/logout` | Revoke the session family |
| GET, PATCH | `/me` | Profile: name, avatar, `upiVpa`, `upiVisible` |
| GET | `/friends` | Friends with net balance across shared groups |
| DELETE | `/friends/{userId}` | Remove a friendship (groups stay) |
| POST, GET | `/groups` | Create (client id), list with my net |
| GET, PATCH, DELETE | `/groups/{groupId}` | Read, update (version), soft delete (owner) |
| POST | `/groups/{groupId}/members` | Add a placeholder member (client id) |
| PATCH, DELETE | `/groups/{groupId}/members/{memberId}` | Change role (owner); remove or leave (balance must be zero) |
| GET | `/groups/{groupId}/balances` | Net per member, suggested transfers (simplified or raw), raw pairwise debts |
| POST, GET | `/groups/{groupId}/expenses` | Create (client id), list (`limit`, `offset`, `includeDeleted`, `updatedSince` for sync) |
| GET, PATCH, DELETE | `/groups/{groupId}/expenses/{id}` | Read, edit (version), soft delete (optional `?version=`) |
| POST | `/groups/{groupId}/expenses/{id}/restore` | Undo a delete |
| GET | `/groups/{groupId}/expenses/{id}/history` | Audit trail with before/after |
| POST, GET | `/groups/{groupId}/expenses/{id}/comments` | Comments (client id) |
| GET | `/groups/{groupId}/settle-up?toMemberId=&amountPaise=&note=` | `upi://pay?pa=&pn=&am=&tn=&cu=INR` for what you owe |
| POST, GET | `/groups/{groupId}/settlements` | Record a payment made outside the app (client id); list |
| GET, PATCH, DELETE | `/groups/{groupId}/settlements/{id}` | Read, edit (version), soft delete |
| GET | `/groups/{groupId}/settlements/{id}/history` | Audit trail |
| POST | `/invites` | Friend or group invite (optionally for a placeholder); token shown once |
| GET | `/invites/{token}` | Public preview ("Asha invited you to Goa trip") |
| POST | `/invites/{token}/accept` | Join, claim the placeholder, or befriend |
| DELETE | `/invites/by-id/{inviteId}` | Revoke your invite |
| GET | `/activity?groupId=&before=&limit=` | Feed, newest first, cursor paging |
| POST, DELETE | `/devices` | Register / unregister an FCM token |

### Conventions

- **Money** is integer paise everywhere. Percent splits use basis points (`3333` = 33.33%).
- **Splits**: `equal`, `exact` (paise), `percent` (basis points summing to 10000), `shares` (integer weights 0..1,000,000).
  A missing value counts as 0. Remainder paise go 1 each to the first participants with a non-zero weight, in the
  order given. Totals are capped at 100,000,000,000 paise (₹100 crore), the same cap as the Kotlin core.
- **Payers**: send `payerMemberId` (one person paid the whole total) or `payers: [{memberId, paidPaise}]` (several
  people paid; must sum to the total). Responses carry `payers` always and `payerMemberId` when there is one payer.
  Changing the total of a multi-payer expense needs new `payers` (`422 payers_required`). The Kotlin core
  uses the identical rule. Shared vectors: `test/vectors/splits.json` (ours) and `docs/vectors/splits.json` (Kotlin's
  format: `allocations` and `groups`), which `test/unit/vectors.spec.ts` runs automatically when it exists in the
  monorepo checkout (or point `KOTLIN_SPLIT_VECTORS` at it).
- **Debt simplification**: greedy min cash flow (largest creditor and largest debtor first, ties by member order),
  at most n-1 transfers, net balances unchanged. Per group, `simplifyDebts` toggles it.
- **Idempotency**: every create takes a client-generated UUID `id`. Retrying with the same id and body returns the
  same record (201). The same id with a different body or from another user returns `409 idempotency_conflict`.
- **Optimistic versioning**: edits carry `version`. A stale one returns `409 version_conflict` with
  `details.currentVersion` and `details.current` (the record as it is now).
- **Soft delete with audit**: groups, expenses and settlements are soft deleted; every change writes before/after to
  `audit_log`, readable per record through `/history`.
- **Access**: a group a caller isn't in answers 404 (ids don't leak); role failures answer 403.
- **Errors**: `{ statusCode, code, message, details? }`. Split errors use the Kotlin `SplitError` names in lower
  case: `empty_members`, `duplicate_member`, `negative_total`, `negative_weight`, `zero_weights`, `percent_sum`,
  `exact_sum`, `unknown_member`, `overflow`, `bad_payers` (422). Others: `validation_failed` (400), `unauthorized`,
  `forbidden`, `not_found`, `version_conflict`, `idempotency_conflict`, `shares_required`, `payers_required`,
  `balance_not_settled`, `payee_has_no_upi`, `nothing_owed`, `same_member`, `invite_expired`, `invite_used_up`,
  `placeholder_claimed`, `own_invite`.

## Push

`NotificationsService` sends through an `FcmSender` interface: a fake in tests, `HttpV1FcmSender` (FCM HTTP v1 with
a service account) when `FCM_SERVICE_ACCOUNT_PATH` is set, otherwise a no-op. Pushes carry only shared-expense
events (who added what in which group), never personal-ledger data. Tokens FCM reports as unregistered are deleted.
The real sender is not exercised in tests.

## Tests

- `test/unit`: split engine (incl. a 2000-case property test), simplification (1000 random groups: nets preserved,
  at most n-1 transfers), UPI links, config, privacy guard, shared vectors.
- `test/e2e` (supertest on PGlite): auth with a fake Google verifier, token rotation and reuse detection, rate limits,
  security headers and CORS, group CRUD and roles, invites and placeholder claim at sign-up, every split type,
  idempotent and concurrent retries, version conflicts, soft delete/restore/history, settlements and settle-up,
  push fan-out, activity feed, non-member 404s, a privacy scan of the schema and request DTOs, an `openapi.json`
  freshness check, and seeded random operations whose balances must equal a brute-force recomputation.
- `KOTLIN_SPLIT_VECTORS=../docs/vectors/splits.json npm run test:unit` runs the Kotlin core's vectors too.
- The production `pg` path was also smoke-tested by running `db:migrate` and `npm start` against a PGlite socket server.

Jest runs with `--experimental-vm-modules` because PGlite loads its wasm with a dynamic import.
