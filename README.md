<img src="docs/images/icon.svg" width="88" alt="">

# Ledgerline

**A spend tracker that notices every rupee, without ever touching your bank.**

Ledgerline reads the payment screens and notifications your own phone already shows you, folds every sighting of a payment into one ledger with evidence and a confidence score, and turns it into one number each morning: what you can safely spend today. It splits shared costs with friends, plans a wishlist against real free cash, and lives on your wrist as a Wear OS app and tile.

![Ledgerline on the phone and the watch](docs/images/hero.png)

> Built for an Android phone (developed against a Galaxy S23) and a Wear OS watch (Galaxy Watch 7). Kotlin Multiplatform with Compose; a NestJS server for sharing; an optional assistant that runs on your own Mac.

---

## Why

UPI made paying effortless and tracking impossible. A day's money moves through four or five apps (Slice, Paytm, PhonePe, Google Pay, YONO), two bank accounts and a card, and no single source sees all of it:

- UPI apps often don't notify for payments made inside them.
- Some banks barely send SMS.
- Credits, autopay and QR debits happen while no app is open.

So Ledgerline never trusts one source. Every source produces **evidence**; a matcher folds evidence into **transactions**. Adding a source adds coverage, never duplicates.

## What it does

| | |
|---|---|
| **Today** | Safe to spend today, spent against plan, what to save today, a streak and small, specific wins ("No spending yesterday"). |
| **Capture** | Payment success screens (Accessibility, allow-listed apps only), bank and UPI notifications, read-only Gmail alerts, manual quick add. Pause everything from a Quick Settings tile. |
| **One ledger** | Three layers of idempotency: per-source ids, UTR locks, fuzzy matching with a review band ("Maybe the same?"). Every transaction shows how it was seen and how sure the app is. |
| **Own transfers** | Moving money between your own accounts or paying your card bill is never counted as spending. |
| **Goals and wishlist** | Goals with a reason and a date. Wishes sorted into **Buy now**, **Plan for it** (a daily set-aside and a date) and **Someday**, from real free cash. "Can I afford this?" answers with the trade-off. |
| **Shared** | Splitwise-style groups, exact paise splits, debt simplification, settle up through your own UPI app. Ledgerline never moves money. |
| **Watch** | A ring tile, recent payments, quick add with the rotating bezel, goals, "Can I buy it?", push-to-talk Ask, and a pause button. |
| **Ask (optional)** | Questions answered by one long-running Claude Code session on your own Mac, reached over the [Wristline](https://github.com/kartik-py12/wristline) hub. It gets your full payment history, sorts new payments into categories, keeps its own notes and points things out by itself. Every number it says is checked against the ledger or worked out by code. |

![More screens](docs/images/screens-2.png)

![Setup, over-budget day, forms, settings and the watch tile](docs/images/screens-3.png)

A screen-by-screen walkthrough is in **[docs/GUIDE.md](docs/GUIDE.md)**.

## How capture works

```mermaid
flowchart LR
  A[Payment screen in a UPI app] -->|Accessibility, allow-listed apps| E[(Evidence)]
  N[Bank / UPI notification] -->|Notification listener| E
  G[Bank alert email] -->|Gmail, read-only| E
  M[Quick add: phone or watch] --> E
  E --> X{Matcher}
  X -->|same source ref| D[Duplicate: dropped]
  X -->|same UTR| L[Attached, locked]
  X -->|close match| R[Attached, flagged for review]
  X -->|no match| T[New transaction]
  L & R & T --> P[Money model: safe to spend, goals, wishlist]
  P --> W[Watch tile and app]
  P --> Q[Optional: encrypted copy on your Mac]
```

What the Accessibility service **never** does: read password or PIN fields, read apps outside the allow-list, perform taps or gestures, or keep the raw screen after parsing. Bank apps that object to accessibility services can be put on a quiet list, or capture can be paused in one tap.

## Privacy

- The personal ledger lives only on the phone, in SQLite encrypted with SQLCipher; the key is wrapped by the Android Keystore.
- The sharing server stores only what you share: groups, splits and settlements. It rejects UTRs, account numbers and long digit runs outright.
- The watch receives scrubbed payee names and opaque ids.
- The Mac assistant is off by default, home Wi-Fi only by default, and keeps an encrypted copy of the ledger: every payment with its payee, UPI ID, bank reference and notes, plus the last four digits of accounts. What it reads to answer you goes to Claude under your own account. PINs, passwords, one-time codes and the raw text of messages are not part of that copy. Turning it off deletes the Mac's copy, even if the phone is away from home at that moment.

## Architecture

```
shared/        Kotlin Multiplatform: ledger, matcher, money model, goals, splits, parsers, sync contracts, sharing client
ui/            Compose Multiplatform: every phone screen, theme and components
androidApp/    Android app: wiring, encrypted store, onboarding, watch link, notifications
capture/       Accessibility service, notification listener, Quick Settings pause tile, Gmail sync worker
wear/          Wear OS app (Compose for Wear OS), tile, complication, Data Layer listener
hubclient/     Phone side of the Wristline hub link (pairing, negotiation, replica sync, Ask)
server/        NestJS + Postgres sharing server (Kysely, PGlite in tests)
hub-worker/    TypeScript worker for the Wristline hub that hosts the Mac assistant (Claude Agent SDK)
desktopPreview/  Renders every phone screen to PNG for docs and review
docs/          Architecture, design spec, build notes, screenshots
```

Deeper reading: [design spec](docs/design.md), [hub and assistant architecture](docs/hub-architecture.md), [build notes](docs/BUILD.md), [contract between phone and watch](wear/CONTRACT.md).

**Why Kotlin Multiplatform:** the most important parts (Accessibility service, notification listener, Quick Settings tile, Wear OS app and tile) must be native Kotlin on Android anyway. KMP keeps them in the same language and build as the ledger and the UI, with iOS and desktop possible from the shared code later.

## Build

Requirements: JDK 17+ and the Android SDK (compileSdk 37). Node 22 for the server and the worker.

```bash
./gradlew :androidApp:assembleDebug :wear:assembleDebug      # phone and watch APKs
./gradlew :shared:desktopTest :ui:desktopTest :hubclient:test  # JVM tests
./gradlew :desktopPreview:renderScreens                       # re-render docs/screenshots/phone

cd server && npm ci && npm test        # sharing server
cd hub-worker && npm ci && npm test    # Mac assistant worker
```

CI (`.github/workflows/ci.yml`) runs all of the above and uploads both APKs as build artifacts.

## Install

1. Download the phone and watch APKs from the latest CI run (or build them).
2. Install the phone APK on your phone. On Android 13+, sideloaded apps need **Allow restricted settings** (App info › ⋮) before Accessibility can be turned on.
3. Install the watch APK with `adb` over Wi-Fi debugging. Both apps share the package name and signing key, which the Wear Data Layer requires.
4. Open Ledgerline and follow setup: income, accounts, Accessibility, notification access, battery exemption, and (optionally) Gmail and pairing with your Mac.
5. On Samsung phones, add Ledgerline to **Never sleeping apps** in Battery settings.

The Mac assistant needs the Wristline hub ([PRs #14–#18](https://github.com/kartik-py12/wristline/pulls)) and the steps in [hub-worker/README.md](hub-worker/README.md).

## Status

| Area | State |
|---|---|
| Ledger, matcher, money model, goals, splits | Done, 450+ tests |
| Parsers (screens, notifications, email) | Done against synthetic fixtures; real app layouts still to be recorded |
| Phone UI | 11 screens, every state rendered ([screenshots](docs/screenshots/phone)) |
| Watch app, tile, complication | Done; bezel sensitivity to tune on a real watch |
| Sharing server | Done, 170+ tests |
| Mac assistant worker | Done, 90+ tests, injection-tested with a fake model |
| On real devices | Next: record real payment screens, pair the watch, connect the Mac |

All data in this repository is made up. No real bank data, names or accounts.

## License

MIT © Kartik Sharma
