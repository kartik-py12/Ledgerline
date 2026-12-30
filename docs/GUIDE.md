# Ledgerline walkthrough

Every screen below is rendered from the app's real Compose code with the built-in sample month (21 Nov to 20 Dec 2026), on a desktop, at phone size. They are not photos of a running phone. Watch images are previews of the watch's own drawing code; on the watch, the system draws the real tile and complication.

The sample owner has two accounts (Slice and SBI), a monthly stipend, rent and autopay bills, three goals and five wishes. All names, UPI ids and numbers are made up.

## 1. First run

Setup asks for the facts the daily number needs, then for the permissions capture needs. Nothing is read until you turn a source on, and each step says plainly what it reads.

<p><img src="screenshots/phone/onboarding-1-welcome.png" width="260" alt="Welcome"> <img src="screenshots/phone/onboarding-2-income.png" width="260" alt="Income"> <img src="screenshots/phone/onboarding-3-accounts-added.png" width="260" alt="Accounts"> <img src="screenshots/phone/onboarding-4-accessibility.png" width="260" alt="Accessibility"></p>
<p><img src="screenshots/phone/onboarding-5-notifications-denied.png" width="260" alt="Notifications"> <img src="screenshots/phone/onboarding-6-battery.png" width="260" alt="Battery"> <img src="screenshots/phone/onboarding-7-gmail.png" width="260" alt="Gmail"> <img src="screenshots/phone/onboarding-8-pair.png" width="260" alt="Pair with Mac"></p>

## 2. Today

One number leads: what you can spend today with bills, your buffer and today's savings already set aside. The tape shows spent against plan, the tally counts your saving streak, and the notes are small, specific wins. A new payment slides in with a lime wash; going over turns the line tangerine and tells you what tomorrow looks like.

<p><img src="screenshots/phone/today-content.png" width="260" alt="Today"> <img src="screenshots/phone/today-new-payment.png" width="260" alt="New payment"> <img src="screenshots/phone/today-over.png" width="260" alt="Over today"> <img src="screenshots/phone/today-how-we-got.png" width="260" alt="How we got the number"></p>
<p><img src="screenshots/phone/today-paused.png" width="260" alt="Capture paused"> <img src="screenshots/phone/today-pending-check.png" width="260" alt="Did this go through?"> <img src="screenshots/phone/today-empty.png" width="260" alt="Fresh install"> <img src="screenshots/phone/today-error.png" width="260" alt="Error"></p>

## 3. Timeline and a payment's evidence

Every payment shows its sources as stamps (S screen, N notification, E email, M manual) and a four-tick confidence meter. When two sightings might be one payment, a review card asks once. A payment's detail lists how it was seen, when, and the UTR that locked it.

<p><img src="screenshots/phone/timeline-content.png" width="260" alt="Timeline"> <img src="screenshots/phone/timeline-needs-review.png" width="260" alt="Needs review"> <img src="screenshots/phone/detail-content.png" width="260" alt="Detail"> <img src="screenshots/phone/detail-split-sheet.png" width="260" alt="Split this"></p>
<p><img src="screenshots/phone/detail-declined.png" width="260" alt="Declined"> <img src="screenshots/phone/detail-reversed.png" width="260" alt="Reversed"> <img src="screenshots/phone/detail-category-sheet.png" width="260" alt="Category"> <img src="screenshots/phone/detail-pending-check.png" width="260" alt="Pending"></p>

## 4. Goals and wishlist

Goals carry a reason and a date. Wishes are sorted from real free cash into Buy now, Plan for it (a daily amount and a date) and Someday. Ask "Can I afford this?" and get the trade-off against today's number.

<p><img src="screenshots/phone/goals-content.png" width="260" alt="Goals"> <img src="screenshots/phone/goals-plan-lane.png" width="260" alt="Plan for it"> <img src="screenshots/phone/goals-afford-answer.png" width="260" alt="Can I afford this?"> <img src="screenshots/phone/form-goal-filled.png" width="260" alt="New goal"></p>

## 5. Insights

Where the month went, against last period, with top merchants. When your Mac is paired, insight cards from the assistant appear with an "as of" time.

<p><img src="screenshots/phone/insights-month.png" width="260" alt="Month"> <img src="screenshots/phone/insights-week.png" width="260" alt="Week"> <img src="screenshots/phone/insights-mac-asleep.png" width="260" alt="Mac asleep"> <img src="screenshots/phone/insights-empty.png" width="260" alt="Empty"></p>

## 6. Shared

Groups with exact paise splits and simplified debts. Settle up opens your own UPI app with the amount filled in; Ledgerline notices the payment and offers to mark it settled.

<p><img src="screenshots/phone/shared-content.png" width="260" alt="Groups"> <img src="screenshots/phone/group-flat.png" width="260" alt="Group"> <img src="screenshots/phone/group-settle-pay.png" width="260" alt="Settle up"> <img src="screenshots/phone/group-settle-seen.png" width="260" alt="Payment seen"></p>

## 7. Accounts, bills and capture

Balances per account with the sources that cover each one. Capture shows each source's health, the quiet list for apps that should never be read, and the Quick Settings pause tile.

<p><img src="screenshots/phone/accounts-content.png" width="260" alt="Accounts"> <img src="screenshots/phone/bills-content.png" width="260" alt="Bills and autopay"> <img src="screenshots/phone/capture-on.png" width="260" alt="Capture"> <img src="screenshots/phone/capture-paused.png" width="260" alt="Paused"></p>

**Nightly balance check.** At 11 PM (Settings, "Nightly balance check", to change the time or turn it off) Ledgerline reminds you to look at your balances. Tapping it opens Slice; you open the balance pages and type your PIN yourself. For ten minutes the notification shows which accounts were read and which are left. If they were all read already that day there is no reminder. If a balance doesn't match the payments Ledgerline saw, Accounts says something may be missing. The notification never shows an amount.

**Bank mode.** Some bank apps, YONO SBI among them, don't open while an app can read the screen. The Bank mode tile (or the button on the Capture screen) turns Ledgerline's screen reading completely off; tap it again afterwards. Android lets an app turn its own screen reading off, but not on, so the second tap opens Accessibility settings. To make both a single tap, allow it once from a computer:

```
adb shell pm grant app.ledgerline android.permission.WRITE_SECURE_SETTINGS
```

Ledgerline uses this permission for its own accessibility switch only. It survives updates; uninstalling removes it. The bank app decides by itself what else it checks, for example developer options.

## 8. Ask your Mac

Hold the mic, ask in plain words. The question goes to one long-running Claude Code session on your Mac; the answer comes back as a card with a verdict, the key figure and the words it will speak. Every number is checked against the phone's own maths. When the Mac is asleep or away, the screen says so first and offers what still works on the phone.

<p><img src="screenshots/phone/ask-listening.png" width="260" alt="Listening"> <img src="screenshots/phone/ask-thinking.png" width="260" alt="Thinking"> <img src="screenshots/phone/ask-answer.png" width="260" alt="Answer"> <img src="screenshots/phone/ask-hub-mac-unreachable.png" width="260" alt="Mac unreachable"></p>
<p><img src="screenshots/phone/ask-hub-usage-limited.png" width="260" alt="Usage limit"> <img src="screenshots/phone/ask-hub-not-set-up.png" width="260" alt="Not set up"> <img src="screenshots/phone/ask-away-queued.png" width="260" alt="Queued"> <img src="screenshots/phone/ask-local-answer.png" width="260" alt="Answered on the phone"></p>

## 9. Settings and your data

Turning off the Mac assistant deletes the Mac's copy and shows a receipt; if the phone is away from home, the delete waits and runs first on the next connection.

<p><img src="screenshots/phone/settings-content.png" width="260" alt="Settings"> <img src="screenshots/phone/settings-turn-off-mac.png" width="260" alt="Turn off Mac AI"> <img src="screenshots/phone/settings-receipt.png" width="260" alt="Deletion receipt"> <img src="screenshots/phone/data-cant-open.png" width="260" alt="Can't open your data"></p>

## 10. On the watch

The ring shows how much of today's room is left; over budget it becomes an empty track with a tangerine arc. Quick add dials the amount with the bezel and works offline until the phone confirms. Ask is push-to-talk and the answer is spoken on the watch.

<p><img src="screenshots/watch/watch-01-today-preview.png" width="200" alt="Today ring"> <img src="screenshots/watch/watch-02-today-over-preview.png" width="200" alt="Over"> <img src="screenshots/watch/watch-08-quickadd-preview.png" width="200" alt="Quick add"> <img src="screenshots/watch/watch-06-recent-preview.png" width="200" alt="Recent"></p>
<p><img src="screenshots/watch/watch-11-goals-preview.png" width="200" alt="Goals"> <img src="screenshots/watch/watch-13-afford-preview.png" width="200" alt="Can I buy it?"> <img src="screenshots/watch/watch-16-ask-answer-preview.png" width="200" alt="Ask answer"> <img src="screenshots/watch/watch-19-capture-preview.png" width="200" alt="Capture"></p>
<p><img src="screenshots/watch/watch-22-tile-preview.png" width="200" alt="Tile"> <img src="screenshots/watch/watch-23-complication-preview.png" width="200" alt="Complication"> <img src="screenshots/watch/watch-17-ask-asleep-preview.png" width="200" alt="Mac asleep"> <img src="screenshots/watch/watch-09-quickadd-offline-preview.png" width="200" alt="Offline"></p>

## 11. Install on your devices

1. Take the phone and watch APKs from the latest CI run (Actions › the run › Artifacts), or build them with `./gradlew :androidApp:assembleDebug :wear:assembleDebug`.
2. Phone: install the APK. Before turning on Accessibility, open App info › ⋮ › **Allow restricted settings** (Android 13+ asks this for sideloaded apps).
3. Watch: turn on Wi-Fi debugging in Developer options, then `adb connect <watch-ip>:<port>` and `adb install` the watch APK.
4. Open Ledgerline on the phone and follow setup (section 1). On Samsung, also add Ledgerline to **Battery › Background usage limits › Never sleeping apps**.
5. Optional, the Mac assistant: install the Wristline hub, then follow [hub-worker/README.md](../hub-worker/README.md) and run `wristline pair --app ledgerline`.

## What still needs a real phone

- Real payment screens from Slice, Paytm, PhonePe, Google Pay and BHIM: the parsers are tested on recorded-style fixtures, and real layouts vary by app version.
- Your banks' real SMS and email formats.
- Watch pairing, the bezel's sensitivity, the tile and complication as the system draws them.
- The link to your Mac and voice on both devices.

Every phone screen and state is in [screenshots/phone](screenshots/phone), with contact sheets per screen.
