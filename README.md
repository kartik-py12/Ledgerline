<div align="center">

<img src="docs/images/icon.svg" width="104" alt="">

# Ledgerline

**A spend tracker for UPI that notices your payments by itself, and tells you one number each morning: what is safe to spend today.**

[![CI](https://github.com/kartik-py12/Ledgerline/actions/workflows/ci.yml/badge.svg)](https://github.com/kartik-py12/Ledgerline/actions/workflows/ci.yml)
[![License: MIT](https://img.shields.io/badge/license-MIT-C6F25C.svg)](LICENSE)
![Android](https://img.shields.io/badge/phone-Android%208%2B-16201B.svg)
![Wear OS](https://img.shields.io/badge/watch-Wear%20OS%203%2B-16201B.svg)
![Kotlin Multiplatform](https://img.shields.io/badge/Kotlin-Multiplatform-16201B.svg)

<img src="docs/images/phone-today.png" width="215" alt="Today: 381 rupees safe to spend, what is spent and what to save">
<img src="docs/images/phone-timeline.png" width="215" alt="Timeline: every payment, with a question about a possible duplicate">
<img src="docs/images/phone-ask.png" width="215" alt="Ask: can I buy the smart glasses, answered with a daily saving plan">

<br><br>

<img src="docs/images/watch-today.png" width="150" alt="Watch: 187 rupees left today">
<img src="docs/images/watch-tile.png" width="150" alt="Watch tile with Add and Ask">
<img src="docs/images/watch-quickadd.png" width="150" alt="Watch: quick add with the bezel">
<img src="docs/images/watch-afford.png" width="150" alt="Watch: can I afford it, answered with a plan">

<sub>Rendered from the app's own screens with made-up data. No real bank data, names or accounts are in this repository.</sub>

</div>

## Why I built this

UPI made paying effortless and tracking impossible. My money moves through several apps and more than one bank account, and no single place sees all of it: UPI apps often don't notify for payments made inside them, some banks barely send SMS, and autopay happens while no app is open.

So Ledgerline never trusts one source. A payment screen, a notification and a bank email are each just **evidence**, and the app folds them into one payment. Adding a source adds coverage, not duplicates. I built it for my own phone, watch and Mac.

## Features

- **Safe to spend today.** One number, after bills, your buffer and today's savings, with what you have spent against it.
- **Notices payments by itself.** From payment screens in the apps you allow, bank and UPI notifications, and read-only Gmail alerts. You can also add one by hand.
- **One ledger, with proof.** Every payment shows how it was seen and how sure the app is. When two sightings might be the same payment, it asks: "Maybe the same?"
- **Own transfers don't count.** Moving money between your accounts or paying your card bill is not spending.
- **Goals and a wishlist.** "Can I afford this?" gets a real answer: buy it now, set aside so much a day until a date, or someday.
- **Ask your money anything.** Speak or type a question. Claude answers it on your own Mac, and every number in the answer comes from the phone's own maths.
- **Shared costs.** Groups, exact splits down to the paisa, and settling up through your own UPI app. Ledgerline never moves money.
- **On your wrist.** A tile, recent payments, quick add with the bezel, goals, Ask and a pause button.
- **Pause in one tap.** From Quick Settings or the watch, for 30 minutes, an hour or until you resume.

<details>
<summary>More screens</summary>
<br>

| Payment detail | Goals and wishlist | Insights | Shared | Capture |
|:---:|:---:|:---:|:---:|:---:|
| <img src="docs/images/phone-detail.png" width="165" alt="A payment and the three ways it was seen"> | <img src="docs/images/phone-goals.png" width="165" alt="Goals with daily amounts, and a wishlist"> | <img src="docs/images/phone-insights.png" width="165" alt="The month by category"> | <img src="docs/images/phone-shared.png" width="165" alt="Groups and who owes whom"> | <img src="docs/images/phone-capture.png" width="165" alt="Capture sources and pause"> |

Every state of every screen: [phone](docs/screenshots/phone), [watch](docs/screenshots/watch). A walkthrough is in [docs/GUIDE.md](docs/GUIDE.md).

</details>

## How it works

```mermaid
flowchart LR
  A["Payment screen<br/>(allowed apps only)"] --> E[("Evidence")]
  N["Bank or UPI<br/>notification"] --> E
  G["Bank email<br/>(Gmail, read-only)"] --> E
  M["Quick add<br/>phone or watch"] --> E
  E --> X{"Matcher"}
  X -->|"same payment"| T["One transaction,<br/>with its proof"]
  X -->|"not sure"| R["Maybe the same?<br/>you decide"]
  X -->|"new"| T
  R --> T
  T --> P["Money model<br/>safe to spend, goals"]
  P --> W["Watch app and tile"]
  P <-->|"reduced copy,<br/>home Wi-Fi, encrypted"| H["Your Mac<br/>Wristline hub + Claude"]
```

- **The phone** holds the ledger and does all the maths. It works fully without the Mac or a server.
- **The matcher** joins sightings by the bank's reference number first, then by amount, time and payee. Close calls go to you.
- **The watch** gets a small summary from the phone.
- **The Mac** is optional. Ledgerline runs as a worker on the [Wristline](https://github.com/kartik-py12/wristline) hub and answers questions with your own Claude Code login.
- **The sharing server** is optional too. It holds your profile (name, the email Google has verified, an optional photo link and, only if you add it, a UPI ID for settling up) and the groups, splits and settlements you share. Your personal ledger never goes there.

## Security

In plain words:

- **The ledger stays on the phone**, in an encrypted database (SQLCipher). Its key is protected by the Android Keystore.
- **Screen reading is limited to a list of payment apps.** It never reads password or PIN fields, never taps or types, and doesn't keep the screen after reading it.
- **The Mac gets a reduced copy**: no bank references, UPI ids or account numbers, and friends appear under made-up names. Turning the Mac off deletes that copy.
- **The link to the Mac is encrypted** and paired once with a QR code. It works on your home Wi-Fi only unless you allow a relay.
- **The sharing server refuses** bank references, account numbers and long digit runs.

What is **not** protected:

- **An unlocked phone.** The app lock in Settings doesn't work yet, so anyone holding the unlocked phone can open Ledgerline.
- **Questions you ask** go to Claude (Anthropic) from your Mac, with the ledger figures needed to answer them.
- **Backups.** There are none yet. Uninstalling the app deletes the ledger.
- **The APKs are debug-signed** with a key that is in this repository. Install only builds you made or downloaded from this repository.
- **Some bank apps refuse to open** while any accessibility service is on. Pausing capture doesn't change that; the service has to be turned off in Android's settings.

## Quick start

You need JDK 17 and the Android SDK (platform 37).

```bash
git clone https://github.com/kartik-py12/Ledgerline.git
cd Ledgerline
./gradlew :androidApp:assembleDebug :wear:assembleDebug
adb install -r androidApp/build/outputs/apk/debug/androidApp-debug.apk         # phone
adb -s <watch-ip>:<port> install -r wear/build/outputs/apk/debug/wear-debug.apk  # watch, over wireless debugging
```

Ready-made APKs are attached to each [CI run](https://github.com/kartik-py12/Ledgerline/actions/workflows/ci.yml).

1. **Allow restricted settings.** On Android 13 or later, open App info for Ledgerline, tap ⋮, then **Allow restricted settings**. Without this, Android won't let you turn on screen reading.
2. **Follow the setup** in the app: income, accounts, screen reading, notifications and battery.
3. **On Samsung**, add Ledgerline to **Never sleeping apps** in Battery settings.
4. **Optional, the Mac.** Set up the Wristline hub and the worker with [hub-worker/README.md](hub-worker/README.md), then scan the QR code from `wristline pair --app ledgerline`.
5. **Optional, Gmail.** It needs your own Google sign-in client: see [docs/BUILD.md](docs/BUILD.md).

## Requirements

| | |
|---|---|
| Phone | Android 8 or later. Developed on a Galaxy S23. |
| Watch | Wear OS 3 or later. Developed for a Galaxy Watch7. |
| Mac (optional) | macOS, Node.js 22, [Claude Code](https://code.claude.com/docs/en/setup) and the [Wristline](https://github.com/kartik-py12/wristline) hub (its worker support is still in open pull requests) |
| Sharing server (optional) | Node.js 22 and Postgres |

## Project structure

```
Ledgerline/
├── shared/          the ledger, matcher, money model, goals, splits and parsers (Kotlin Multiplatform)
├── ui/              every phone screen (Compose Multiplatform)
├── androidApp/      the Android app: encrypted storage, setup, watch link, notifications
├── capture/         screen reading, notifications, Gmail, the pause tile
├── wear/            the Wear OS app, tile and complication
├── hubclient/       the phone's encrypted link to the Mac
├── hub-worker/      the Mac assistant (TypeScript, Claude Agent SDK)
├── server/          the sharing server (NestJS, Postgres)
├── desktopPreview/  renders every phone screen to an image
└── docs/            guide, design, architecture and screenshots
```

More detail: [design](docs/design.md), [hub and assistant](docs/hub-architecture.md), [build notes](docs/BUILD.md), [phone and watch contract](wear/CONTRACT.md).

## Tests

```bash
./gradlew testDebugUnitTest :shared:desktopTest :ui:desktopTest :hubclient:test
(cd hub-worker && npm ci && npm test)
(cd server && npm ci && npm test)
```

CI runs these on every pull request and builds both APKs.

## Status

Early, and in daily testing on one phone.

| Area | State |
|---|---|
| Ledger, money model, goals, splits | Working |
| Watch app and tile | Working; the newest screens are still to be tried on a real watch |
| Pairing with the Mac, Ask | Working on a real phone |
| Payment screens that show their text to Android | Rules written against made-up samples; real apps are being checked one by one |
| Payment screens that hide their text (Slice) | In testing: read from a picture on the phone, then understood by Claude on your Mac |
| Listening without a time limit, and a natural Indian voice for answers | In testing |

## License

[MIT](LICENSE) © 2026 Kartik Sharma

<sub>Not affiliated with any bank, UPI app, Google, Samsung or Anthropic.</sub>
