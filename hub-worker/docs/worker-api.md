# Ledgerline worker ⇄ Wristline hub: the interface this worker implements

Status, 28 Dec 2026: follows the hub's `docs/HUB-WORKER-API.md` version 1 (`kartik-py12/wristline`,
branch `hub/worker-interface`, commit `e7eeaa2`) and hub-architecture.md §3.2. This page adds the
Ledgerline-specific parts: the registration, the device messages, and the open points for the hub.

## Transport

- The hub spawns the worker (`child_process.spawn`, stdio pipes) from `~/.claude-watch/apps.json`.
- JSON-RPC 2.0, one JSON object per line, on the worker's **stdin/stdout**. stderr lines go to the hub log.
- stdout carries nothing but JSON-RPC (`test/process.test.ts` fails on any other line).
- For tests and tools, the same peer also runs over Node IPC (`fork`) or in memory (`memoryPair`).

## Worker → hub

| Method | Kind | Params | Result |
|---|---|---|---|
| `hub.register` | request, within 10 s of start; refused → the worker exits 1 | `REGISTER` in `src/ipc/protocol.ts`: `app`, `version`, `proto [1,1]`, `inbound`, `outbound`, `scopes`, `routes {default:["lan"], optIn:["relay"]}`, `services ["stt","tts"]`, `features` | `{hub:{version,features}, app, relay, devices:[paired devices]}` |
| `hub.send` | request | `{deviceId, message}` (all connections of that device) | `{delivered}` |
| `hub.log` | notification | `{level: info\|warn\|error, message}` metadata only: states, counts, errors. Never amounts, merchants, questions or answers | — |

The worker registers **before** it touches the Keychain, so a first-run Keychain prompt can't make
it miss the 10 s window. Device messages that arrive while the stores open wait for them.

## Hub → worker

| Method | Kind | Params | Worker does |
|---|---|---|---|
| `app.connected` | notification | `{conn, deviceId, deviceName, scopes, proto, features, client, route}` | Tracks the connection; sends `agent.state`, `ledger.sync.state{haveSeq}` and pending `insights.push` |
| `app.disconnected` | notification | `{conn, deviceId}` | When the device has no connection left: cancels its waiting and in-flight asks (§6.8) |
| `app.message` | notification | `{conn, deviceId, message}` | Routes `message.t` (below). Unknown `conn` → dropped |
| `app.devicePaired` / `app.deviceRemoved` | notification | device info / `{deviceId}` | Removed → same as disconnected |
| `app.health` | request | `{}` | `{ok:true, state}` |
| `app.shutdown` | request | `{}` | Stops the agent, flushes stores, answers `{ok:true}`, exits |

Worker-local admin methods (`admin.status`, `admin.wipe`, `admin.reload`) exist for the
`ledgerline-worker` CLI; the hub doesn't call them today (see Open points).

## Scopes

Every inbound and outbound type is covered by one of these, and none is a core or `hub.*`/`device.*`
type (the hub refuses such a definition; `test/worker.test.ts` checks it with the hub's rules).

| Scope | Patterns |
|---|---|
| `ledger.sync` | `ledger.sync.*`, `ledger.ops`, `ledger.forget`, `ledger.forgotten`, `ledger.notes*` |
| `ledger.ask` | `ledger.ask*`, `ledger.answer*` |
| `insights.read` | `insights.*`, `agent.*` |
| `plan.rpc` | `plan.whatIf.*` |
| `capture.read` | `capture.read*` |
| `voice.stt` | `stt.*`, `tts.*` (the hub's Deepgram services handle these themselves; the worker never sees audio) |

The worker checks scope and route again on every message (defence in depth): a relayed connection
gets `policy_lan_only` unless the owner opted Ledgerline into the relay.

## Device messages (ledgerline protocol 1, §4)

Phone → worker:

| `t` | Fields | Answer |
|---|---|---|
| `ledger.sync.begin` | `id, schema (1), fromSeq, snapshot?, enable?` | `ledger.sync.state{id, ok, haveSeq}`; on mismatch `ok:false, error: seq_mismatch\|schema_unsupported, haveSeq` (resend from `haveSeq`; `haveSeq:0` after the Mac lost its copy) |
| `ledger.ops` | `ops:[{seq, op: upsert\|delete, entity, data}]` ≤ 256 KB | `ledger.sync.state{ok, haveSeq, applied, skipped, rejected[], forbiddenDropped}` |
| `ledger.sync.end` | `seq, plan?, anomalies?[{category, ratio}]` | `ledger.sync.state{ok, done:true, haveSeq, planAccepted, pruned}` |
| `ledger.ask` | `id, text ≤500, mode voice\|text, from phone\|watch, lang?, askedAt?, kind? ask\|whatif` | `ledger.ask.queued{id, position, etaMs}`, then `ledger.answer.progress{id, stage}`*, then `ledger.answer` or `ledger.ask.failed{id, code, until}` |
| `ledger.ask.cancel` | `id` | `ledger.ask.failed{id, code:"cancelled"}` |
| `plan.whatIf.result` | `id, result {amountPaise, lane, dailySetAsidePaise, byDate, freeCashAfterPaise, keepsBuffer}` or `error` | — (answers the worker's `plan.whatIf.request{id, amountPaise, byDate}`; 4 s timeout, then the plan snapshot is used) |
| `insights.list` | `id, limit?` | `insights.list.result{id, cards}` |
| `insights.ack` | `ids[], action seen\|dismiss\|accept` | — (idempotent; accept and dismiss are final) |
| `agent.log.page` | `id, before?, limit?` | `agent.log{id, entries, next}` |
| `ledger.notes.get` / `ledger.notes.clear` | `id` | `ledger.notes{id, notes, cleared?}` |
| `capture.read` | `id, kind email\|screen\|notification, app, text ≤6000, seenAt` | `capture.read.result{id, items}` or `capture.read.failed{id, code, until}` (below) |
| `ledger.forget` | `id` | `ledger.forgotten{id, files, bytes, keychainItems, at}` (the off switch, §9) |

Voice: the phone streams audio through the hub's `stt.*` service and sends the final transcript as
`ledger.ask{mode:"voice"}`. A watch ask arrives the same way with `from:"watch"`.

Worker → phone also: `agent.state` (below) and `insights.push{cards}`.

`ledger.answer`: `{id, speech, display{title, lines[], numbers[{label, paise, source}]}, followUp,
sources[{title,url}], proposals[{id, kind, payload, title, why}], unverified, durationMs, asOf, basedOnSeq}`.

`ledger.ask.failed` codes: `off, usage_limited, auth_needed, budget_paused, agent_error, queue_full,
expired, cancelled, too_many_steps, timeout, no_answer, agent_restarting, policy_lan_only`.

### The payment reader (`capture.read`)

Reads one payment email, screen or notification that no built-in template understood. It is separate
from the assistant: each text gets a fresh one-shot session with one tool (`report`), no web tools,
no ledger access and no resume. The text is treated as data. The phone redacts UPI ids, phone numbers,
long numbers and one-time codes first; the worker hides UPI ids and runs of 9+ digits again.

`items[]`: `{type: payment|transfer|balance, amount, basis, direction: out|in|null, status:
success|pending|failed|null, party, account, accountKind, toAccount, toAccountKind, time, reference, sure}`. The kinds are `main` (the
app's or bank's own account), `pot` (money set aside inside it), `linked` (another bank's account shown
there) or null. For a transfer, `direction` is seen from `account`: `out` means account → toAccount. All of `amount, basis,
party, account, toAccount, time, reference` are quotes. A quote that isn't literally in the text is
dropped, and an amount must be the whole number in the text; without its amount or basis the item goes too, and any other lost quote sets `sure:false`.
The model never computes, and the phone parses the amount itself. `items: []` means "nothing about
money moved here".

`capture.read.failed` codes: `off, auth_needed, usage_limited, budget_paused, queue_full, timeout,
no_answer, agent_error, agent_restarting, policy_lan_only`. The phone keeps the text and retries.
Sign-in and usage-limit state is shared with the assistant; the daily cap (`readsPerDay`, 150) is not.
Nothing about a text is stored or logged; only the day's count is. `LEDGERLINE_READER_MODEL` picks the
model (default `sonnet`).

### Replica entities (`ledger.ops` → `entity`)

`transaction {id, ts, amountPaise, direction, status, accountAlias, category, merchant, merchantKind,
personLabel, upiId, reference, note, goalId, seenIn, needsReview, method, tags, confidence, splitId}`, `category {name, kind}`, `goal`, `wish`, `account {alias, kind, balancePaise, last4}`,
`pocket`, `split_balance {personLabel, netPaise}`, `month_agg`. Plan block in `ledger.sync.end.plan`
(`src/replica/schema.ts` `PlanSchema`). Never sent (§9) and dropped if present: PIN, password,
one-time code, CVV, raw text, location.

### Suggested categories (`ledger.sync.categories`, worker → phone)

Categories the assistant chose for payments that have none. The phone uses them only where the owner has no
choice or rule of their own, and the next sync brings the category back, which settles the suggestion.
The exact fields are `SyncCategories` in `src/ipc/protocol.ts`.

### `agent.state`

`{t, state, until, untilLabel, queue, inFlightFrom, route, phone, watch, detail, epoch, usageToday, asOf}`.
The worker sends: `off, connected_lan, connected_relay, syncing, agent_starting, busy, usage_limited,
budget_paused, auth_needed, degraded_web, agent_error`. The phone derives `not_set_up, connecting,
away_lan_only, mac_unreachable, relay_unreachable` (it is the only side that knows the Mac is
unreachable); the hub reports `version_mismatch, revoked, degraded_voice`. `src/state.ts` has the
copy for all 19 states (`STATE_COPY`), so phone and watch use the same words.

Hub errors the phone also has to map (HUB-WORKER-API.md §7): `app_unavailable` (worker restarting
or in error) → show `agent_starting`, or `agent_error` if it persists; `unknown_app` (worker never
registered since the hub started) → `agent_error`; `policy_lan_only` → `away_lan_only`.

## Open points for the hub

1. Off switch from the Mac: §9 names `wristline apps remove ledgerline --wipe`. The hub would call
   `admin.wipe` before removing the entry (or run `ledgerline-worker wipe`).
2. Token reload: after `ledgerline-worker set-token`, `wristline apps restart ledgerline` works today;
   an `admin.reload` call would avoid the restart.
3. Worker status in `wristline apps`: the hub only shows process state. The worker logs state changes
   via `hub.log`; a `hub.status` notification would let the CLI show `usage_limited until 4:30 PM`.
4. The hub forwards `app.message` without the device's scopes; the worker uses the scopes from
   `app.connected` for its own second check. If scopes can change while connected, the hub should
   send `app.connected` again.
5. Scopes are fixed when a phone is paired. A phone paired before `capture.read` existed has to pair
   again to use the reader.
