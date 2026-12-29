# Ledgerline hub worker

The part of Ledgerline that runs on the Mac, under the Wristline hub. It keeps a minimised,
encrypted copy of the phone's ledger and hosts the single long-lived money assistant (Claude Agent
SDK, streaming input) that answers questions from the phone and watch and writes daily insights.

Design: `docs/hub-architecture.md` §3.2, 4, 6-10. Wire interface: [`docs/worker-api.md`](docs/worker-api.md).

## What it does

- **Replica** (`src/replica/`): snapshot/delta sync from the phone with sequence numbers, on built-in
  `node:sqlite`. Every row is sealed with AES-256-GCM. Identifiers (UTR, VPA, account numbers, phone
  numbers, raw text) are dropped or redacted on the way in. Older than 18 months folds into monthly totals.
- **Assistant** (`src/agent/`): one agent identity. One long-lived streaming `query()` per *epoch*
  (rotated weekly, near compaction, after a compaction or a model change), resumed after a crash
  from an encrypted SessionStore, seeded with its notes and recent log. Locked configuration: its own
  `CLAUDE_CONFIG_DIR`, `settingSources: []`, an empty working directory, exactly WebSearch + WebFetch
  plus the worker's own `ledger` tools, `dontAsk`. The tool list in the session's init message is
  checked; anything else and it refuses to run.
- **Tools**: typed reads over the replica (spend by period and category, top merchants, transactions,
  balances, goals, wishes), the phone's plan numbers, what-if answered **by the phone's plan engine**,
  notes, the log, `respond` and `propose` (its amount must be in the ledger result it cites). WebFetch
  only reaches pages listed in the structured results of a WebSearch in the same question.
- **Answers**: `respond` takes a strict card: speech of at most 2 sentences and 35 words with rounded
  amounts and one follow-up, plus a card with exact paise, each citing the tool result that holds it.
  Every amount in speech, title or lines must be one of those cited figures or its spoken rounding,
  written as numerals in any script (₹90k, ४२०, ₹90 हज़ार; never "ninety thousand"). A figure from a
  web page can only be a price. Anything else is sent back to the model, and on the last try dropped
  and the card marked unverified.
- **Guardrails**: one turn at a time with a priority queue (voice, typed, what-if, scheduled), max 5
  waiting, same question from phone and watch answered once, cancel → interrupt, a step limit, a
  2-minute run limit, daily caps (60 asks, 4 jobs), a per-epoch budget (spent: paused until local
  midnight, then a fresh epoch), usage-limit and sign-in
  detection from error results.
- **Insights** (`src/insights/`): morning digest 08:00, weekly review Sunday 19:00, wish price watch
  Saturday 11:00, and at most two event cards a day after the phone flags an unusual category. Missed
  runs are caught up once after the Mac wakes.
- **Encrypted log and notes**: monthly JSONL files of sealed lines, 12 months kept. The phone can
  page the log and read or clear the notes.
- **Off switch**: the phone's "Turn off Mac AI" (or `ledgerline-worker wipe`) stops the assistant,
  deletes its data folder (and `~/.wristline/apps/ledgerline/` if an older build left one) and both
  Keychain items, and returns a receipt. It stays
  off until the phone turns it back on, which starts from a full resync.
- **State** (`src/state.ts`): `agent.state` for the §10 matrix, with phone and watch copy for all 19 states.

## Build and test (anyone)

```sh
cd hub-worker
npm ci
npm test          # builds, then runs 75 tests with node --test; no network, no Claude, no Deepgram
npm run typecheck
```

Node 22.13 or newer (`node:sqlite` without a flag). No native modules.

Tests use a scripted fake in place of the Agent SDK (`test/fakes/fakeRuntime.ts`) that goes through
the same gate and tools. `test/process.test.ts` starts the real entry point as the hub would and
talks JSON-RPC to it (no agent turn).

---

## Owner's setup steps (Kartik, on the MacBook)

These are **your** steps. Nothing here was run on your Mac.

### 1. Pick the Claude account for Ledgerline (Q1)

Use one of your accounts that isn't busy with coding, so the assistant never competes with your
Claude Code sessions. Coding sessions and this assistant never share a 5-hour window this way.

### 2. Make a long-lived token for that account

In a terminal, signed in to **that** account only:

```sh
claude setup-token
```

Copy the token it prints. It belongs to that one account; don't paste it anywhere else.

### 3. Build the worker and store the token in the Keychain

```sh
cd ~/code/ledgerline/hub-worker      # wherever the ledgerline repo is
node --version                       # must be v22.13 or newer
npm ci && npm run build
node dist/src/main.js set-token      # paste the token, then Ctrl-D
```

The token goes into your login Keychain as `wristline-ledgerline-claude`. macOS may ask whether
`node` may use the Keychain: choose **Always Allow** so the worker can start at login.

### 4. Enable the app in the hub

The hub's worker support is on the Wristline branch `hub/worker-interface` (not merged yet; see its
`docs/HUB-WORKER-API.md`).
Once your hub has it:

```sh
wristline apps add ledgerline ~/code/ledgerline/hub-worker/dist/src/main.js
wristline apps                       # ledgerline should show "running"
```

If the hub's own Node is older than 22.13, point it at a newer one instead:

```sh
wristline apps add ledgerline "$(which node)" ~/code/ledgerline/hub-worker/dist/src/main.js
```

Data folder: the hub's private app folder it passes as `WRISTLINE_APP_DATA` (normally
`~/.claude-watch/apps/ledgerline`; Wristline never shows sessions whose config lives under
`~/.claude-watch/apps`). Without it the worker uses that same path; `LEDGERLINE_HOME` overrides both.

Optional settings go in the app's `env` in `~/.claude-watch/apps.json`:
`LEDGERLINE_MODEL` (default `opus`), `LEDGERLINE_EFFORT` (default `low`), `LEDGERLINE_JOB_MODEL`,
`LEDGERLINE_CLAUDE_BIN` (a specific `claude` binary).

The assistant works on home Wi-Fi only. To also allow it over your own relay (Q4):
`wristline apps relay ledgerline on`.

### 5. Pair the phone

```sh
wristline pair --app ledgerline
```

Scan the QR code with the Ledgerline phone app on the same Wi-Fi.

### 6. Check FileVault

The replica, log, notes and saved conversation are encrypted with a key in your Keychain, but the
Claude CLI keeps a plaintext copy of the live conversation in `~/.claude-watch/apps/ledgerline/claude`
while a session runs (folder mode 0700; deleted when the session ends). FileVault covers that copy:

```sh
fdesetup status
```

### Day to day

| You want to | Do |
|---|---|
| See what it's doing | `node dist/src/main.js status` (local, no hub needed), or the AI log in the phone app |
| Change the token or account | `node dist/src/main.js set-token`, then `wristline apps restart ledgerline` |
| Turn it off and delete the Mac copy | Phone: Settings → Turn off Mac AI. Or on the Mac: `node dist/src/main.js wipe` |
| Turn it back on | Phone: turn Mac AI on (full resync), then `set-token` again (the off switch deletes the token too) |

### What only you can verify

- The real assistant end to end: a question from the watch, through the phone, to the Mac and back.
  The tests use a fake model; no test called Claude.
- That the token from `claude setup-token` works for this kind of long-lived session, and how much of
  the account's limits a day of questions and insights uses. Watch `usageToday` in `status`.
- That the Claude CLI's init message lists exactly the locked tools on your version. If it lists
  more, the assistant stops with "Assistant stopped on the Mac": the hub log names the extra tool.
- Voice latency with Opus at low effort (target ≤ 4 s without web search, ≤ 12 s with).
- The Keychain prompt flow on first start, and that the worker starts again after a reboot.
- That the money session never appears in the Wristline watch app's session list.
