# Phone ↔ watch contract (Wearable Data Layer)

Code: `shared/src/commonMain/kotlin/app/ledgerline/sync/` (`WatchPaths`, `WatchDtos`, `WatchCodec`,
`WatchMapper`, `PaymentNotificationContract`). Tests: `shared/src/commonTest/kotlin/app/ledgerline/sync/`.
Everything is UTF-8 JSON from `WatchCodec`; every payload carries `v` (schema version, now 1).
Money is `Long` paise, time epoch millis UTC, dates ISO `yyyy-mm-dd`.

## Compatibility rules
- Readers ignore unknown fields; an unknown enum value decodes to the field's default (`unknown`).
- Every field has a default; nullable fields default to `null` (nulls are omitted on the wire, so a
  non-null default would swallow an intended null: `CapturePauseRequest` uses `untilResumed` for that reason).
- Enums are only object properties, never list elements. Never rename or repurpose a field.
- Tested: round-trips of every DTO, an "old watch" class reading a newer payload with extra fields and
  future enum values, a new watch reading an old payload, malformed input.

## State: DataItems, phone → watch
The phone writes each as raw bytes: `PutDataRequest.create(path).setData(WatchCodec.encodeX(dto)).setUrgent()`
(urgent so a new payment shows within seconds; not a DataMap). Encoders enforce limits and trim.

| Path | DTO | Built with | Limit / trimming |
|---|---|---|---|
| `/ledgerline/today` | `TodayDto` (safeToSpend, spent, left, saveToday, savedToday, streak, smallWin, captureState, macState, daysLeft, nextIncome, needsReview, accounts, asOf, reflectedQuickAdds) | `WatchMapper.today(book.today(now), captureState, now, mac, needsReview, accounts, defaultAccountId, reflectedQuickAdds = WatchMapper.reflectedQuickAdds(book.ledger.evidence(), now))` | 100 KB; drops free text |
| `/ledgerline/recent` | `RecentDto` (last 10: id, direction, amount, counterparty, category, categoryName, account, time, status, needsReview, fromWatch) | `WatchMapper.recent(txns, now, categories, accounts, watchTxnIds, idOf)`: counterparty through `PayeeScrub`; `idOf` = an opaque (HMAC) id, never the ledger id | 10 rows; oldest dropped first |
| `/ledgerline/goals` | `GoalsDto` (goals + top 5 wishes with lane, reason, dailySetAside, readyBy; Buy now first, then Plan, Someday, cut after ordering) | `WatchMapper.goals(goals, book.wishlistPlan(now), today, now)` | wishes dropped before goals |
| `/ledgerline/insights` | `InsightsDto` (cards: id, kind, title, body, speech, createdAt, asOf, stale) | from the hub's `insights.push` | top 5, fresh first, ≤ 8 KB |

Publish `/today` on every ledger change, capture change and Mac-state change; the others when they change.
`macState.state` takes the hub's state names (hub-architecture.md §10) verbatim.

## Requests: messages, watch → phone, and replies
The watch sends to the reachable node with capability `ledgerline_phone`; the phone answers with a message
on the reply path to the sending node (`MessageEvent.sourceNodeId`).

| Request path | Payload | Reply path | Reply |
|---|---|---|---|
| `/ledgerline/quick-add` | `QuickAddRequest` (clientId, amount, direction, category, account, note, createdAt) | `/ledgerline/quick-add/reply` | `QuickAddReply` (saved / duplicate / rejected + message) |
| `/ledgerline/capture/pause` | `CapturePauseRequest` (minutes, untilResumed) | `/ledgerline/capture/reply` | `CaptureReply` (captureState) |
| `/ledgerline/capture/resume` | `CaptureResumeRequest` | `/ledgerline/capture/reply` | `CaptureReply` |
| `/ledgerline/afford` | `AffordRequest` (item, price, wishId) | `/ledgerline/afford/reply` | `AffordReply` = `WatchMapper.afford(book.canIAfford(...))` |
| `/ledgerline/ask` | `AskRequest` (text, lang, queueIfAway) | `/ledgerline/ask/reply` | `AskReply`: 0..n `progress`/`queued`, then one `answer` or `failed` |
| `/ledgerline/ask/cancel` | `AskCancel` | none | phone sends `ledger.ask.cancel` to the hub |
| `/ledgerline/refresh` | empty | none | phone republishes all four DataItems |

Quick add, phone side: `WatchMapper.validate(req, accounts, categories)`; if valid,
`book.ingest(WatchMapper.quickAddEvidence(req, now))` then `book.edit(txnId, WatchMapper.quickAddEdits(req))`.
The evidence is `(MANUAL, "watch:<clientId>")`, so a retried send is a `Duplicate` (reply `duplicate`), and the
real payment captured later from a notification attaches to it by the usual fuzzy match. Reply `saved` with
the txn id (mapped with the same `idOf` as `/recent`), then republish `/today`. The watch keeps the amount on
its ring until a `/today` lists the quick add's client id in `reflectedQuickAdds`, so the ring never jumps
back and never counts it twice: no watch time is compared with a phone time, and the list changes the bytes
even when the quick add merged into an already captured payment (totals unchanged), so the phone's
unchanged-bytes skip still republishes. A `/today` without the field (older phone) falls back to `asOf`.

Ask, phone side: map the hub's `ledger.answer` to `AskReply(status=answer, speech, title=display.title,
lines=display.lines, followUp, unverified)`; `ledger.answer.progress` to `progress` with `stage`;
`ledger.ask.queued` to `queued` with `position`; hub states to `failed` with `AskFailure`
(`mac_unreachable` → `mac_asleep`, `away_lan_only` → `away`, `usage_limited` with `until`, `revoked` → `revoked`,
...). The phone sends the final reply within `WatchPaths.ASK_PHONE_DEADLINE_MS` (180 s, the hub client's ask
timeout: on it, cancel on the Mac and reply `failed` + `timeout`). The watch waits that plus
`ASK_TRANSIT_GRACE_MS` (it shows "Still working on your Mac" after 45 s of quiet) and, if it gives up first
(phone unreachable), sends `/ledgerline/ask/cancel` itself. With
`queueIfAway` and the Mac away, keep the ask (TTL 6 h), reply `failed` + `queuedForLater=true`, and post the
answer as a notification later.

## Both apps must also
- Use the **same applicationId** (`app.ledgerline`) and the same signing key (`keystore/`): the Data Layer
  connects nothing else. The watch module's namespace stays `app.ledgerline.wear`.
- Declare capabilities in `res/values/wear.xml`: the phone `ledgerline_phone`, the watch `ledgerline_watch`.
- Phone: listen for the request paths (a `WearableListenerService` with `MESSAGE_RECEIVED`, `pathPrefix=/ledgerline`).

## New-payment notification on the watch
The phone posts it; Wear OS bridges it. Channel, actions (Category with RemoteInput choices, Split, Not mine),
title/text, vibration and grouping: `PaymentNotificationContract` (its KDoc is the checklist).
