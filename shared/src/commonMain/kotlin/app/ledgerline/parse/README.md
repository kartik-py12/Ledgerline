# Ledgerline parsers (`app.ledgerline.parse`)

Pure Kotlin (commonMain). Three channels turn what the phone sees into `app.ledgerline.core.Evidence`:

| Channel | Input | Engine | Rules | `source` | `sourceRef` |
|---|---|---|---|---|---|
| Screen | flattened accessibility tree (`ScreenNode`) | `screen.RuleEngine` | `screen/rules/*Rule.kt` (JSON) | ACCESSIBILITY | fingerprint, see below |
| Notification | `NotificationText` (package, title, text, bigText, postTime, `whenMillis` = Notification.when) | `notification.NotificationParser` → `text.TextTemplateEngine` | `notification/NotificationTemplates.kt` (JSON) | NOTIFICATION | `n_` + fingerprint(sms-or-package, sender, text, the app's `when`; the posted minute only when `when` is unknown) |
| Email | `EmailMessage` (Gmail id, From, Subject, text/html) | `email.EmailParser` → `text.TextTemplateEngine` | `email/EmailTemplates.kt` (JSON) | GMAIL | Gmail message id (`id#n` for statement rows) |

Every Evidence carries `parserVersion` = `a11y/<ruleId>@<v>`, `notif/<templateId>@<v>` or `gmail/<templateId>@<v>`.
`ParsedEvidence` wraps it with the parser's confidence (app rules 0.85-0.9, generic fallbacks 0.55-0.6).

## Rules are data

Rules are JSON strings decoded at runtime (kotlinx.serialization). They are bundled as Kotlin
string constants so every KMP target can load them without resource plumbing.
`RuleEngine.withOverrides(json)` adds or replaces screen rules by id; on the phone the capture
module reads overrides from `filesDir/capture-rules/*.json`, so a layout change can be fixed
without a new build. Each rule carries its own fixtures; `selfTest()` runs them (unit tests do).

### Screen rule (`ScreenRule`)

```json
{
  "id": "phonepe.payment_result", "app": "phonepe", "version": 1, "confidence": 0.9,
  "packages": ["com.phonepe.app"],                 // ["*"] = generic fallback
  "successMarkers": ["Transaction Successful"],     // regexes, case-insensitive, multiline, on the screen text
  "failureMarkers": ["Transaction Failed", "\\bdeclined\\b"],
  "pendingMarkers": ["Transaction Pending"],
  "creditMarkers": ["^Received from"],              // any → CREDIT, else "direction" (default DEBIT)
  "excludeMarkers": ["^Enter amount", "is requesting"],   // any → not a result screen
  "requireAll": [],                                  // every one must match too
  "accountDefault": null,                            // e.g. "Slice" when the app shows no account
  "identityFields": ["payee", "utr", "vpa"],        // CONFIRMED/PENDING need amount + one of these
  "fields": {
    "amount":  [{"viewId": "tv_amount"}, {"regex": "(₹\\s*[0-9][0-9,]*(?:\\.[0-9]{1,2})?)"}],
    "payee":   [{"afterLabel": "^Paid to$"}],        // the line after the label (offset 1), or the rest of the label line
    "vpa":     [{"regex": "..."}],
    "utr":     [{"regex": "UTR[:\\s]*([0-9]{12})"}],
    "account": [{"regex": "..."}],
    "time":    [{}]                                  // {} = search the whole screen for a date/time
  },
  "fixtures": [{"name": "success", "root": {"ch": [{"t": "…"}]}, "expect": {"outcome": "MATCH", "amountPaise": 200000}}]
}
```

Order: password node or PIN/OTP entry screen → ignored before any rule. Then exclude → failure →
pending → success. Extractors per field are tried in order; first valid value wins. A rule whose
markers match but whose fields cannot be read returns `ExtractionFailed` (the health monitor's
"layout changed?" signal). If the app's own rule misses, the generic rule may still read it; the
result is marked `rescuedFrom = <app rule>`.

Screen `sourceRef` = fingerprint(package, amount, UTR-or-payee, status, direction) and, when the
screen shows no UTR, the minute of `occurredAt`. With a UTR the minute is left out on purpose:
when the screen shows no time, `occurredAt` falls back to `seenAt`, and re-opening the same
receipt a minute later must not create a second piece of evidence.

Fixture node JSON may use short names: `t` text, `id` viewIdResourceName, `d` contentDescription,
`c` className, `pw` isPassword, `ch` children. Fixture `occurredAt` is IST `YYYY-MM-DDTHH:MM` or
`SEEN` (the screen had no time; seenAt used). All fixtures use seenAt 2026-12-28T10:45 IST.

### Text template (`TextTemplate`, notifications and email)

```json
{
  "id": "sms.sbi.upi", "app": "sbi", "version": 1, "channel": "NOTIFICATION", "confidence": 0.9,
  "packages": ["@sms"],            // notification only; "@sms" = Samsung Messages + Google Messages
  "senders": ["SBI"],              // regex on SMS sender / notification title / email From
  "subjects": [],                  // email only
  "patterns": ["A/C\\s*(?<account>…)\\s+(?<dir>debited|credited)\\s+by\\s+…(?<amount>…)…(?<utr>[0-9]{12})"],
  "direction": "DEBIT", "creditWords": "credit|credited|received|cr\\b",
  "rejectIf": [], "accountDefault": null, "multi": false, "identityFields": [],
  "fixtures": [{"name": "…", "input": {"sender": "AD-SBIUPI", "body": "…"}, "expect": {"outcome": "MATCH"}}]
}
```

Named groups: `amount` (required), `payee`, `vpa`, `utr`, `account`, `time`, `dir`, `desc`
(a statement narration from which payee/UTR/VPA are derived). `multi` templates (statements)
emit one Evidence per matching line.

Global negatives run before any template, and a rejection carries no text:
1. **OTP**: a 4-8 digit code next to OTP / one-time password / verification code ("482913 is your
   OTP", "OTP: 4829", "OTP for txn of Rs 500 is 482913"). A plain "never share your OTP" footer is
   not an OTP; that sentence is cut from `rawExcerpt`.
2. **REQUEST**: collect / money requests ("has requested", "is requesting", "collect request").
3. **UPCOMING**: future debits and dues ("will be debited", "is due", "pre-debit"), unless money
   also moved in the same text ("debited … next debit scheduled on …").
4. **PROMO**: offers, cashback-up-to, pre-approved loans, unless the text says money moved.

Any template's text containing failed / declined / unsuccessful gives status FAILED, unless the
template fixes a `status` itself: `sms.upi.reversal` emits DEBIT + REVERSED for "Rs X reversed to
your A/c ... Ref No <UTR>", which joins the original debit by its UTR and takes it out of totals
(merchant refunds stay ordinary credits).

Notification identity: pass `whenMillis` (Notification.when) from the listener. It is the app's own
time for the message (for SMS the message timestamp), so an update, a re-post after a reboot or the
same SMS in a second SMS app keeps one `sourceRef`, while two separate identical SMS stay two. A
re-sighting that still gets a new ref (no `when`, or a re-read screen) is folded by the matcher:
see `core/MatchEngine.foldResightings`.

## rawExcerpt

`common.Redactor`: ≤200 chars; sentences mentioning OTP/PIN/password/CVV dropped; null if a
code is present; digit runs of 9-19 (accounts, cards, phones) masked to `XX1234` except a 12-digit
UTR; balances removed.

## Gmail

`email.GmailQuery` builds `from:(a OR b) newer_than:Nd -in:chats` from a sanitised allowlist and
checks From headers (exact address, or domain and its subdomains; look-alike domains rejected).
`email.GmailSyncPlanner` keeps historyId bookkeeping (full bootstrap → incremental history →
fallback to a gap-sized full search on 404), the recent-id set (1000) and failure backoff.
`email.GmailPayload` decodes users.messages.get / list / history JSON.

## Health

`health.HealthState` (serializable): per-source last seen, per-rule match rate, and
`layoutChanged`: at least two misses that are half or more of the last ten marker-bearing
attempts, or three misses in a row. Rejections and non-payment screens do not count as misses.

## Verify on the real phone

Every rule and template was written against synthetic fixtures modelled on typical layouts.
Real app view ids, wording, notification titles, SMS sender ids and alert-mail formats differ by
app version and must be checked on the owner's phone; see the capture report for the list.
