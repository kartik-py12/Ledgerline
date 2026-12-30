# Ledgerline build spec

Personal spend tracker for one owner (Android phone Galaxy S23, Wear OS Galaxy Watch 7, Mac running Claude Code).
Architecture: docs/architecture.md (capture, ledger, matching, sharing, goals) and docs/hub-architecture.md (Wristline hub, Mac AI session).
Synthetic data only. Never real bank data, names, VPAs or account numbers. Use obviously fake ones (e.g. `chai.wala@okaxis`, `Asha Verma`, account `XX1234`).

## Repository layout (monorepo)

```
settings.gradle.kts, build.gradle.kts, gradle/libs.versions.toml, gradlew
shared/            KMP library (targets: androidTarget, jvm("desktop"))
  src/commonMain/kotlin/app/ledgerline/core/      domain: models, ledger, matcher, money, goals, splits, categories
  src/commonMain/kotlin/app/ledgerline/parse/     parsers: screen rules, notification templates, email parsers (pure Kotlin)
  src/commonMain/kotlin/app/ledgerline/sync/      DTOs for watch Data Layer, sharing server client, hub messages
  src/commonMain/resources or composeResources    parser rule JSON + fixtures
  src/commonTest/                                 unit tests (run on JVM: ./gradlew :shared:desktopTest)
ui/                KMP Compose Multiplatform library (androidTarget + desktop): all phone screens, theme, components
androidApp/        Android application: MainActivity, DI wiring, permission onboarding, data-layer sender
capture/           Android library: AccessibilityService, NotificationListenerService, TileService (pause), Gmail WorkManager sync
wear/              Wear OS application: Compose for Wear OS screens, Tile, Complication, Data Layer listener
desktopPreview/    JVM app: renders ui screens to PNG (headless ImageComposeScene) for the walkthrough guide
server/            NestJS + Postgres sharing server (TypeScript), own package.json, jest tests
hub-worker/        TypeScript Ledgerline worker for the Wristline hub (Claude Agent SDK session), own package.json, tests
docs/              architecture, guide, screenshots
.github/workflows/ CI: gradle tests + assemble APKs, server tests, hub-worker tests
```

Package root: `app.ledgerline`. Android applicationId `app.ledgerline` for both the phone and the watch app (the Wear Data Layer only connects apps with the same package name and signing key); the watch module's namespace is `app.ledgerline.wear`.

## Core domain contract (shared/commonMain, package app.ledgerline.core)

Money is always `Long` paise. Time is `Long` epoch millis UTC; display zone Asia/Kolkata by default (use kotlinx-datetime).

```kotlin
enum class Source { ACCESSIBILITY, NOTIFICATION, GMAIL, ACCOUNT_AGGREGATOR, MANUAL }
enum class Direction { DEBIT, CREDIT }
enum class TxnStatus { PENDING, CONFIRMED, FAILED, REVERSED }

data class Evidence(
  val id: String, val source: Source, val sourceRef: String,         // (source, sourceRef) is unique
  val direction: Direction, val amountPaise: Long, val currency: String = "INR",
  val accountHint: String?, val counterpartyRaw: String?, val vpa: String?, val utr: String?,
  val occurredAt: Long, val seenAt: Long, val status: TxnStatus = TxnStatus.CONFIRMED,
  val app: String? = null,                // package or app name that produced it (e.g. "slice", "phonepe")
  val rawExcerpt: String? = null, val parserVersion: String
)

data class Transaction(
  val id: String, val direction: Direction, val amountPaise: Long, val accountId: String?,
  val counterparty: String?, val vpa: String?, val categoryId: String?, val occurredAt: Long,
  val utr: String?, val status: TxnStatus, val confidence: Double, val evidenceIds: List<String>,
  val needsReview: Boolean, val splitId: String? = null, val goalId: String? = null,
  val note: String? = null, val userEditedFields: Set<String> = emptySet()
)
```

Matcher (`app.ledgerline.core.Matcher`): `fun ingest(e: Evidence): IngestResult` where IngestResult = Duplicate | Attached(txnId, locked: Boolean) | AttachedNeedsReview(txnId, score) | Created(txnId) | Split(...).
Rules: (1) drop duplicate (source, sourceRef); (2) UTR hard match locks; (3) fuzzy score: exact amount + direction required; account compatibility; time window 10 min (a11y/notification), 60 min (Gmail alert), 3 days (statement); counterparty similarity; >=0.8 attach, 0.5..0.8 attach + needsReview, <0.5 create; (4) a later UTR that conflicts with the locked UTR of the matched txn splits it back out. Confidence: 1 source 0.7, 2 sources 0.9, UTR from 2 sources 1.0. FAILED evidence never counts in totals. User-edited fields are never overwritten by re-match. The ledger must be rebuildable from evidence (`Ledger.rebuild(evidence)` gives the same result as incremental ingest, order-independent for the final set).

Money model (`app.ledgerline.core.money`): balances per account, bills/autopay schedule, next income date, goal contributions per day, safety buffer. `safeToSpendToday`, `saveToday`, `spentToday`, streak (days in a row saveToday was met), small wins (no-spend day, category under budget, goal milestone).
Goals and wishlist (`app.ledgerline.core.goals`): Goal(id, name, targetPaise, savedPaise, targetDate?, priority, reason), Wish(id, name, pricePaise, link?, wantLevel 1..5, goalId?). Planner lanes: BUY_NOW (fits this month's free cash and keeps buffer), PLAN (affordable by a date with a daily set-aside: return the amount and date), SOMEDAY (> 6 months of current savings pace). Deterministic, unit tested.
Splits (`app.ledgerline.core.split`): equal/exact/percent/shares; balances; debt simplification (min cash flow); identical algorithm to the server's (shared test vectors in `docs/vectors/splits.json`).
Categories: rules learn from user edits keyed by VPA then normalised counterparty name.

## Parsers (shared/commonMain, package app.ledgerline.parse)

Rules are data (JSON) loaded at runtime. ScreenRule: package, screen markers (texts that must appear), field selectors (by view-id suffix or regex on node text), amount format, sample fixtures (a simplified node tree as JSON). Apps: Slice, Paytm, PhonePe, Google Pay, YONO SBI, BHIM, plus a generic UPI fallback. Notification templates: per package/sender regexes for credits, autopay/mandate debits, card swipes, "received" pings. Email parsers: bank alert formats (SBI debit/credit alert, Slice, a card receipt, a UPI app receipt), extract amount, direction, account last 4, UTR/ref, counterparty, time. Every parser emits Evidence with parserVersion. Never read password fields; skip nodes flagged password.

## Sync DTOs

Watch Data Layer paths: `/ledgerline/today` (safeToSpend, spent, save, streak, captureState, asOf), `/ledgerline/recent` (last 10 txns), `/ledgerline/goals`, `/ledgerline/insights`. Messages: `/ledgerline/quick-add`, `/ledgerline/capture/pause`, `/ledgerline/capture/resume`, `/ledgerline/afford` (question -> answer), `/ledgerline/ask` (voice text -> insight). JSON via kotlinx.serialization with `v` field; unknown fields ignored.

## UI identity (from the prototype; see docs/design.md once written)

Bright, fresh, not dark. Ledger-paper feel: warm white ground, deep green-black ink, a lime highlighter for the key number, tangerine for overspend/alerts, credits in green. Display type: Bricolage Grotesque; body: Instrument Sans; numbers: JetBrains Mono (tabular). Watch uses a deep ink ground for OLED battery with the same lime accents.

## Conventions

- Every module ships its own tests.
- Synthetic data only: never real bank data, names, UPI ids or account numbers.
- No network calls in tests and no secrets in code.
