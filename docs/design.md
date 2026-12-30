# Ledgerline design spec (v1)

Phone (Galaxy S23, Android, Compose Multiplatform `ui/`) and watch (Galaxy Watch 7, Compose for Wear OS `wear/`).
Clickable prototype: https://claude.ai/artifact/YTcETK8jBkLUZ9FGtxUyqS (canvas; every screen and state below is on it).

Every number in this spec is the real output of `SampleData.month()` at `NOW` = Sun 20 Dec 2026, 19:30 IST
(`book.today(now)`, `book.wishlistPlan(now)`, `Splits.settleUp`). If the model changes, the screen shows the model,
not this doc. All names, shops and UPI IDs are synthetic.

---

## 0. The idea in one paragraph

Ledgerline looks like a well-kept paper ledger that is on your side. Warm paper, ink, thin ruled lines, numbers set in
a mono face on a right-aligned column, and one stroke of lime highlighter on the single number that matters on each
screen, as if you had marked it yourself. Nothing glows, nothing floats on a gradient, nothing is a stack of rounded
cards. Encouragement is written in the margin, plainly ("Saved ₹421.57 today: 9 days in a row"). Wristline is a dark
console; Ledgerline is daylight and paper. The watch is the same ledger at night: ink ground, paper text, the same
lime stroke.

Three signature elements that make it ours (use them, don't dilute them):
1. **Highlighter number**: the lime marker stroke behind the key figure (one per screen, never two).
2. **Tape**: spent-vs-plan drawn as a measuring tape with ruled ticks, not a rounded progress pill.
3. **Tally**: the save streak drawn as ledger tally marks (four strokes and a cross-stroke per five), not a flame.

Banned: gradient fills, glassmorphism, drop-shadow cards, left-border accent cards, emoji anywhere in UI (the
category/goal emoji in the domain model are not rendered; use monograms), Material icon set, stock illustrations,
confetti, "Great job!" copy, exclamation marks in body copy.

---

## 1. Tokens

### 1.1 Colour (light, phone)

| Token | Hex | Use | Contrast on `paper` |
|---|---|---|---|
| `paper` | `#F7F7F2` | App ground | — |
| `paper2` | `#EFF0E8` | Pressed rows, input wells, sheet handle zone, tape track | 1.08 (surface, not text) |
| `sheet` | `#FFFFFF` | Bottom sheets and dialogs only | — |
| `ink` | `#142019` | Primary text, numbers, primary button fill | 15.6:1 |
| `ink2` | `#5C6B62` | Secondary text, labels, timestamps | 5.2:1 (passes 4.5) |
| `ink3` | `#7F8C84` | Disabled text, placeholder, tick labels ≥ 14sp bold only | 3.3:1 (large/bold or non-text only) |
| `rule` | `#E3E5DC` | Hairline rules (1dp), dividers, table lines | non-text |
| `rule2` | `#CDD1C4` | Tape ticks, input outlines, chip outlines | non-text (3:1 vs paper for UI parts: 1.5, so never the only cue) |
| `lime` | `#C8F25A` | Highlighter stroke, active tab underline, ring progress, positive fill | ink on lime 13.0:1 |
| `limeInk` | `#3F5A00` | Text that must read as "positive" on paper (e.g. "+ ₹600 settled") when green would mean credit | 7.9:1 |
| `credit` | `#157F4A` | Money in: credit amounts, "received" | 4.7:1 |
| `tangerine` | `#FF6A3D` | Overspend fill, alert dots, review badge fill, error stroke | 2.65:1, **never text on paper**; ink on tangerine 5.9:1 |
| `tangerineInk` | `#B8461C` | Overspend/alert **text** on paper ("₹30 over") | 5.0:1 |
| `focus` | `#142019` | 2dp focus ring, offset 2dp | — |

Rules: lime is never text on paper. Tangerine as text uses `tangerineInk`. Credits are `credit` with a leading "+".
Debits are `ink`, no minus sign (the column header says Out). Failed/reversed amounts are `ink3` with a strikethrough.

### 1.2 Colour (watch, OLED)

| Token | Hex | Use | Contrast on `night` |
|---|---|---|---|
| `night` | `#0E1712` | Ground (true OLED-friendly, not pure black so the paper text doesn't halate) | — |
| `night2` | `#18241D` | Chips, pressed, ring track | — |
| `nightRule` | `#26342B` | Hairlines | — |
| `paperText` | `#F2F0E6` | Primary text | 16.0:1 |
| `paperText2` | `#9AA89F` | Secondary text | 7.4:1 |
| `lime` | `#C8F25A` | Ring, highlighter, primary chip fill (ink text on it) | 14.2:1 |
| `creditN` | `#5FD08F` | Credits | 9.5:1 |
| `tangerineN` | `#FF8A63` | Over/alert text and ring segment | 7.9:1 |

Watch ambient mode: everything `paperText2` outline only, ring drawn as 2dp outline, no lime fills, no highlighter.

### 1.3 Type

Fonts (bundle as resources; Google Fonts, OFL): **Bricolage Grotesque** (display; use opsz 48–96 at large sizes),
**Instrument Sans** (body, UI), **JetBrains Mono** (every amount, time, UTR, count; `tnum` is native).

| Token | Font | Size / line | Weight | Tracking | Use |
|---|---|---|---|---|---|
| `hero` | Bricolage | 64 / 64 sp | 700 | -2% | Safe to spend today (Today), amount on Txn detail |
| `display` | Bricolage | 36 / 40 | 700 | -1.5% | Screen titles ("Timeline"), Insights month total |
| `title` | Bricolage | 22 / 28 | 600 | -0.5% | Section heads, sheet titles |
| `subtitle` | Instrument Sans | 17 / 24 | 600 | 0 | Row primary text (payee), button text |
| `body` | Instrument Sans | 15 / 22 | 400 | 0 | Copy, margin notes, answers |
| `label` | Instrument Sans | 13 / 18 | 500 | +1% | Secondary row text, chip text |
| `caps` | Instrument Sans | 11 / 14 | 600 | +8%, UPPERCASE | Column heads ("OUT", "IN"), section kickers |
| `numL` | JetBrains Mono | 28 / 32 | 600 | -2% | Secondary key numbers (spent, save today) |
| `num` | JetBrains Mono | 17 / 24 | 500 | 0 | Row amounts |
| `numS` | JetBrains Mono | 13 / 18 | 500 | 0 | Times, UTR, tick labels, badges |

Watch scale: `wHero` Bricolage 40/40 700, `wTitle` Bricolage 18/22 600, `wBody` Instrument Sans 15/19 500,
`wLabel` Instrument Sans 12/15 600, `wNum` JetBrains Mono 16/20 600, `wNumS` JetBrains Mono 12/15 500.

Money format: Indian grouping, `₹` prefix, no space: `₹1,10,000`, `₹12,680`. Paise shown only where the model has them
and the number is the hero or a daily figure (`₹484.59`, `₹126.57`); list amounts whole when paise = 0 (`₹118`).
The paise part of a hero renders at 50% size, baseline-aligned, `ink2` (`₹484` `.59`). Use `MoneyFormat` helpers.

### 1.4 Space, size, radius

- Grid: 4dp. Spacing tokens: `s1`4 `s2`8 `s3`12 `s4`16 `s5`20 `s6`24 `s8`32 `s10`40 `s12`48.
- Phone screen side margin: 20dp. Content column width 350dp on 390dp.
- Ledger row: min height 60dp; 16dp vertical padding; amount column right-aligned at the margin; 1dp `rule` hairline
  between rows inset 20dp both sides (rule spans the content column, not edge to edge).
- Touch targets ≥ 48dp. Watch targets ≥ 48dp, chips 52dp tall.
- Radius: `r0` 0 (rows, tape, rules), `r1` 6dp (badges, stamps), `r2` 12dp (chips, inputs, buttons), `r3` 20dp
  (sheets' top corners), `rFull` (Ask button, toggles, watch chips). Cards are not a pattern here; sections are
  separated by space and rules.

### 1.5 Elevation

Prefer rules over shadows. Only three things lift:
- Bottom sheet: `sheet` white on a 32% `ink` scrim; 1dp `rule` top edge; no shadow.
- Toast: `ink` fill, `paper` text; shadow `0 6dp 16dp rgba(20,32,25,0.18)` (the only shadow in the app).
- Ask button: `ink` fill circle, no shadow; 1dp `paper` ring when over content.

### 1.6 Motion

| Token | Duration | Easing | Use |
|---|---|---|---|
| `tap` | 90 ms | linear | Press state fill to `paper2` |
| `quick` | 160 ms | `cubic(0.2,0,0,1)` | Chip select, toggle, tab underline slide |
| `standard` | 240 ms | `cubic(0.2,0,0,1)` | Screen enter (fade + 12dp rise), sheet content |
| `emphasis` | 420 ms | `cubic(0.05,0.7,0.1,1)` | Highlighter draw, hero number roll, sheet open |
| `exit` | 180 ms | `cubic(0.3,0,1,1)` | Anything leaving |
| `settle` | 1200 ms | linear | Lime wash fade on a newly arrived row |
| `breathe` | 1600 ms loop | sine | Listening/thinking indicators only |

Signature motions:
- **Highlighter draw**: the stroke grows left→right (`scaleX` 0→1, origin left) over `emphasis` after the number
  has rendered; 60 ms delay. On value change it redraws: collapse right→left 120 ms, number rolls, redraw 420 ms.
- **Number roll**: each changed digit slides vertically (old up and out, new up and in), 40 ms stagger right→left,
  `emphasis`. Unchanged digits stay still. Mono digits make this jitter-free.
- **Tape fill**: the spent segment extends from its old length to the new over `emphasis`.
- **Tally**: on the day the streak increments, the new stroke draws (path trim 0→1, 300 ms) after the screen settles.
- **New payment arrives**: see Today §3.1 state "new payment".
- **Screen transitions**: tab switch = cross-fade 160 ms, no slide. Push (row → detail) = shared-element: the
  amount text and payee stamp move to their detail positions (`emphasis`), the rest fades in (`standard`). Back
  reverses with `exit`.

**Reduced motion** (Android "Remove animations" or animator scale 0): no rolls, no draws, no slides. Numbers swap
instantly, the highlighter appears fully drawn, transitions become 120 ms cross-fades, `breathe` loops become a static
"…" and the lime wash on a new row is a static `paper2` fill for 3 s. Never convey state only by motion.

### 1.7 Haptics (phone and watch)

- Tick (`CLOCK_TICK`): chip select, bezel step on watch quick add.
- Confirm (`CONFIRM`): mark settled, save quick add, goal set-aside done.
- Reject (`REJECT`): over today's room after a new payment (once per day), error.
- Watch new payment: one short buzz; over-allowance payment: two short buzzes.

---

## 2. Components

All components take plain data; no component reads the store. Names match Compose functions to build in `ui/`.

### 2.1 `HighlightNumber(text, size = hero, stroke = lime)`
- Renders the amount (paise part at 50%) in the given type token, `ink`.
- Behind it: the **stroke**, a lime shape covering the glyph box from 8% below the baseline up to 55% of cap height,
  extending 6dp past the text on the left and 10dp on the right, rotated −1.5°, with a ragged end: draw it as a path
  whose top and bottom edges have a 1–2dp wobble (fixed seed, so it's the same every frame) and a right end cut at
  80°. It sits under the lower half of the digits (the way a real marker is drawn along the baseline), never the
  full height.
- On watch: the stroke runs under the lower 40% of the digits only and digits stay `paperText` (paper text on lime is
  1.1:1, so the stroke must stay below the x-height and never sit behind the full glyph).
- Overspent variant: stroke `tangerine`, digits `ink`, a leading "−" and the copy below says "over".
- Accessibility: `contentDescription` = "Safe to spend today, 484 rupees 59 paise".

### 2.2 `LedgerRow` (amount row)
Layout, left→right, 60dp min height:
- **Stamp** 36×36dp, `r1`, `paper2` fill, payee initials (2 letters, Bricolage 15sp 600, `ink`). People get a
  circle stamp instead of a square. Card/bank/own transfer get a stamp with a mono glyph: `⇄` own transfer,
  `↺` refund, `!` failed.
- 12dp gap, then the text stack: `subtitle` payee (display name, title-cased: "Campus Canteen", never the raw caps),
  below it `label` `ink2`: `9:43 AM · Food & drinks · Slice` (time · category · account). Unknown category →
  "Needs a category" in `tangerineInk`.
- Right: amount in `num`. Debit `ink`; credit `credit` with "+"; failed/reversed `ink3` strikethrough with a `caps`
  tag under it ("DECLINED" / "REVERSED"). Under the amount: the **source stamps** (§2.3) right-aligned, and the
  confidence meter (§2.4) at their left.
- Optional tag line (below the text stack, `label`): "Bill · counted in today's plan", "Split 4 ways · your share ₹600",
  "Maybe the same as 17 Dec, 5:08 PM".
- Press: `paper2` fill (`tap`), ripple disabled. Long-press: quick actions sheet (Category, Split, Add to goal, Note).
- Swipe: none (avoid accidental edits).

### 2.3 `SourceStamp(source)`
A 16×16dp box, `r1` 4dp, 1dp `rule2` outline, one mono letter 10sp 600 `ink2`:
`S` screen read (ACCESSIBILITY), `N` notification, `E` email (Gmail), `B` bank statement (ACCOUNT_AGGREGATOR),
`M` manual. Stamps sit in a row with 2dp gaps, ordered by when they were seen. Long-press a stamp row or open detail
for the words. In Transaction detail use the long form: `Screen` `Notification` `Email` `Bank statement` `Manual`.

### 2.4 `ConfidenceMeter(confidence, locked)`
Four 3×10dp vertical ticks, 2dp apart, bottom-aligned (reads like a tally, not wifi):
0.7 → 2 filled, 0.9 → 3, 1.0 → 4. Filled `ink`, empty `rule2`. `needsReview` → all filled ticks `tangerine` and a
6dp tangerine dot after. `locked` (UTR matched from 2 sources) adds nothing here; the detail screen says "Locked by UTR".
Content description: "Seen by 3 sources, high confidence".

### 2.5 `Chip(label, selected, count?)`
40dp tall, `r2`, 14dp horizontal padding, `label` text. Unselected: 1dp `rule2` outline, `ink` text. Selected: `ink`
fill, `paper` text. Optional count in `numS` after the label ("Needs review 1"). Select animates fill in `quick`.

### 2.6 `SegmentedFilter(options, selected)`
A row of text segments on a 1dp `rule` baseline; selected segment text `ink` 600 with a 3dp lime underline that
slides between segments (`quick`); unselected `ink2` 500. Used for: All / Out / In / Needs review (Timeline),
Week / Month (Insights), Buy now / Plan for it / Someday (Wishlist).

### 2.7 `Tape(spent, plan, ticksEvery)`
The spent-vs-plan bar. Full content width, 28dp tall:
- Track: `paper2`, square ends (`r0`).
- Ticks: 1dp `rule2` lines at every `ticksEvery` (₹50 for daily, ₹1,000 for monthly), 6dp tall from the top;
  every 4th tick 12dp tall with a `numS` `ink2` label above ("₹200", "₹400").
- Spent segment: `ink` fill from the left. When spent > plan the part beyond plan is `tangerine` and the bar keeps
  plan at 100% of width minus 24dp (overflow drawn into the reserved 24dp, then clipped with a torn edge).
- Plan marker: a 2dp `ink` vertical line 36dp tall at the plan, with `numS` "₹484.59" under it.
- Labels under the tape, left `label` "Spent ₹194", right `label` "₹290.59 left" (`tangerineInk` + "over" when over).

### 2.8 `Tally(days)`
Ink strokes 2dp wide, 16dp tall, 5dp apart, slight random lean (±4°, fixed seed). Every fifth is a diagonal
cross-stroke across the previous four. Beyond 30 days show "30+ ·" then the last five strokes. Under it `label`:
"9 days in a row".

### 2.9 `Ring(fraction, overFraction)` (watch, and phone widget preview)
Stroke 10dp on a 384px face (scale with screen), track `night2`, progress `lime` clockwise from 12 o'clock, end cap
square. Over: progress is empty and a `tangerineN` segment runs from 12 o'clock for the overspent fraction.
Small 2dp tick marks at 25/50/75% on the track.

### 2.10 `ProgressBar(fraction)` (goals)
6dp tall, square, `paper2` track, `ink` fill; milestone ticks at 25/50/75% (`rule2`, 10dp tall). Passing a
milestone today draws a lime stroke under the fill (the goal's "win").

### 2.11 `Sheet`
Bottom sheet: `sheet` fill, `r3` top corners, 4×36dp `rule2` handle 8dp from top, `title` at 24dp, content 20dp
margins, primary action pinned bottom (56dp `ink` button full width, `r2`, `subtitle` `paper` text). Opens with
`emphasis` (slide + scrim fade to 32%), closes with `exit`. Drag to dismiss.

### 2.12 `Toast`
Bottom, 16dp above the tab bar, `ink` fill, `r2`, `label` `paper` text, optional action in lime `label` 600 ("Undo").
4 s, or 8 s with an action. Enter: rise 8dp + fade (`standard`).

### 2.13 `EmptyState(title, body, action?)`
No illustration. A ruled block: three faint `rule` lines (like empty ledger lines), then `title` (`title` token)
and `body` `ink2`, then an outline button. Copy examples per screen below.

### 2.14 `MarginNote(text)`
The encouragement voice. `body` `ink`, preceded by a 10×10dp lime square tick (a small filled box, not an icon). Max two
lines. Used for small wins and nudges.

### 2.15 `StatusChip` (capture + Mac)
32dp tall pill, 1dp `rule2` outline, 8dp dot + `label`:
- Capture on: dot `credit`, "Capturing · 3 sources"
- Paused: dot `tangerine`, "Paused until 8:30 PM" (tap → resume sheet)
- Degraded: dot `tangerine` outline ring, "Notifications off"
- Mac: dot `credit` "On home Wi-Fi", dot `ink2` "Via your relay", hollow dot "Mac asleep · last insight 7:12 PM".

### 2.16 `AskButton`
56dp `ink` circle, bottom-right, 20dp from the edge and 16dp above the tab bar. Glyph: drawn mic (a 10×16dp rounded
rect outline 2dp `paper` + a 2dp stem and base), not an icon font. A small dot top-right shows hub state (`lime`
connected, hollow when away). Tap → Ask sheet; long-press → start listening immediately (push to talk, release sends).

### 2.17 Tab bar
64dp, `paper`, 1dp `rule` top. Text tabs, no icons: **Today · Timeline · Insights · Goals · Shared**, `label` 600.
Active tab `ink` with a 3dp lime highlighter underline (skewed −1.5°, ragged end, same path as the hero stroke),
inactive `ink2`. Badge: a 6dp tangerine dot after "Timeline" when anything needs review.

---

## 3. Phone screens

Frame: 390×844dp logical (S23 is 360×780dp at default scale; layouts must also fit 360dp: everything below is
fluid; at 360dp the hero drops to 56sp). Status bar 24dp, gesture bar 16dp.

Global header pattern: 56dp row, side margins 20dp. Left: screen title in `display` (Today shows the date instead).
Right: up to two 48dp text buttons.

### 3.1 Today (start destination)

Top to bottom:
1. **Header**: left `caps` `ink2` "SUNDAY 20 DECEMBER"; right a 40dp circle `paper2` monogram "K" (opens the
   profile sheet: Accounts, Capture status, Settings, Mac AI). Under it, left, the `StatusChip`
   "Capturing · 3 sources" and, if set up, the Mac chip "On home Wi-Fi".
2. **Hero** (32dp below): `caps` `ink2` "SAFE TO SPEND TODAY". Then `HighlightNumber` "₹484.59" in `hero`.
   Under it `body` `ink2`: "Bills, your ₹2,000 buffer and today's savings are already set aside. 12 days to the
   stipend."
   (Copy rule: "N days to {nextIncome.name lowercase}" with `daysLeft`; when no income known: "until month end".)
3. **Tape** (24dp below): spent ₹194 of plan ₹484.59, ticks every ₹50. Labels "Spent ₹194" / "₹290.59 left".
4. **Save today** row (32dp below, ruled top and bottom, 72dp):
   left `caps` "SAVE TODAY" and under it `numL` "₹421.57" with a small `credit` "Done" tag when `saveMet`;
   right the `Tally(9)` with "9 days in a row". Tap → sheet "Where today's ₹421.57 goes":
   "Laptop fund ₹295 · Goa trip ₹126.57", each row with "Set aside" status ("Done 9:00 PM" style; for the sample:
   "Done").
   Not met yet: amount `ink`, tag outline "Not yet", and a primary button in the sheet "Set aside ₹421.57 now".
5. **Margin notes** (24dp below), max two, from `wins` in this priority: GOAL_MILESTONE, NO_SPEND_DAY,
   CATEGORY_UNDER_BUDGET:
   - "Goa trip passed 50%: ₹8,039 of ₹15,000."
   - "No spending yesterday."
   When saveMet, the first note becomes the streak line: "Saved ₹421.57 today: 9 days in a row." (replaces nothing,
   just goes first; still max two lines total).
6. **Today's payments** (32dp below): `caps` "TODAY" left, `label` "See all" right (→ Timeline filtered to today).
   Rows (`LedgerRow`):
   - Campus Canteen · 9:43 AM · Food & drinks · Slice · ₹118 · stamps S N B · 3 ticks
   - Campus Canteen · 8:14 AM · Food & drinks · Slice · ₹76 · stamps S N · 3 ticks
   - Reliance Jio · 7:30 AM · Bills & recharges · SBI · ₹349 · stamps N E · 3 ticks · tag "Autopay bill · already
     in today's plan, not counted as spent"
7. **This month** strip (24dp below, ruled): `caps` "DECEMBER SO FAR", `numL` "₹16,525 out", `label` `ink2`
   "Rent ₹8,000 is in there." Right: `label` "Insights →". Tap → Insights.
8. Bottom padding 96dp (Ask button clearance). `AskButton` floats.

Interactions: pull to refresh (re-reads capture health and asks the hub for new insights; the tape and hero never move
on refresh because the allowance is computed from start of day). Tap hero → sheet "How we got ₹484.59":
a ruled table, mono right column:
```
Spendable now (Slice + SBI)      ₹12,680.00
At start of today                ₹13,223.00
− Bills before 1 Jan (Jio)          ₹349.00
− Safety buffer                   ₹2,000.00
− Savings set-asides to 1 Jan     ₹5,058.84   (₹421.57 × 12)
= Free until 1 Jan                ₹5,815.16
÷ 12 days                           ₹484.59
```
(the set-aside line is `balanceAtDayStart − bills − buffer − freeCash`; render whatever the model gives.)

States:
- **Loading** (first open after install, ledger rebuilding): hero shows "₹—" in `hero` `ink3` with the stroke drawn at
  30% opacity and a shimmer-free slow pulse of the stroke opacity 30→60% (`breathe`); tape track only; rows are three
  empty ruled lines 60dp tall. Copy under hero: "Reading this month's payments…". Never a spinner.
- **Empty** (set up, no payments yet, no income set): hero "₹0" not shown. Instead: `title` "Tell me when money comes
  in", `body` "Add your stipend or salary date and I'll work out what's safe to spend each day.", buttons
  "Add income" (primary) and "Add a payment by hand" (outline). Payments section: EmptyState "Nothing yet today.
  Payments you make in Slice, SBI or any UPI app show up here within seconds."
- **New payment arrives** (capture ingests a debit while Today is visible; prototype example: Chai Point Corner ₹30
  at 7:31 PM, Slice):
  1. 0 ms: a toast-free inline arrival. The new row inserts at the top of Today's list: height animates 0→60dp
     (`standard`), content fades in, the row has a `lime` 40% wash that fades out over `settle`.
  2. 120 ms: the tape spent segment extends ₹194→₹224 (`emphasis`), label rolls to "₹260.59 left".
  3. The hero does **not** change (it's the day's allowance). Under the tape a margin note appears for 6 s:
     "₹30 at Chai Point Corner. Still ₹260.59 for today."
  4. If the payment's source is a single screen read (0.7), the row shows 2 ticks and, 6 s later when the
     notification arrives, a third tick fills and the N stamp pops in (scale 0.6→1, `quick`).
- **Over today's room** (spent > safe; prototype example: Swiggy ₹350 at 7:31 PM → spent ₹544): tape overflows in
  tangerine, right label `tangerineInk` "₹59.41 over". Hero stroke stays lime (the allowance is still the allowance),
  and the margin note becomes: "₹59.41 over today. Tomorrow's room is ₹479.20 instead of ₹484.60 to make up for it."
  (tomorrow = (freeCash − spentToday) ÷ (daysLeft − 1); render what the model returns; never scold.) One reject haptic.
- **Capture paused**: status chip "Paused until 8:30 PM" with tangerine dot; a ruled banner under the header:
  `body` "Capture is paused. Payments you make now won't be seen until you resume." Button "Resume" (text, `ink`
  600). The hero stays.
- **Capture degraded** (notification access revoked, a11y off): chip "Notifications off" + banner "I can't see bank
  notifications, so some payments may be missed. Turn it back on" → Settings permission screen.
- **Error** (DB failed to open): full-screen EmptyState "Couldn't open your ledger", body "Your data is safe on this
  phone. Try again, and if it keeps happening, export a backup from Settings.", "Try again".
- **Save not met at 9 PM**: Save row amount `ink`, tag "₹421.57 to go", margin note "₹421.57 to set aside before
  midnight keeps your 9-day run going."
- **Streak broken yesterday**: Tally shows no strokes, `label` "New run starts today"; never "you lost".
- **Mac states**: only the Mac chip changes (see §3.10 table). Nothing else on Today depends on the Mac.

### 3.2 Timeline

1. Header: `display` "Timeline"; right: "Search" text button (opens a search field that filters by payee, amount,
   UPI ID, note).
2. `SegmentedFilter`: **All · Out · In · Needs review 1**.
3. Optional row of account chips under it: "All accounts", "Slice", "SBI" (single select).
4. **Review card** (only in All and Needs review, pinned on top while any exist): a ruled block with a tangerine 2dp
   top rule (not a left border), `caps` `tangerineInk` "MAYBE THE SAME?" then:
   `body` "A screen read and a bank ping, 8 minutes apart, same ₹150."
   Two mini rows:
   - "Stationery Mart · 17 Dec, 5:00 PM · Google Pay · screen read" `num` ₹150
   - "No payee · 17 Dec, 5:08 PM · SBI · notification" `num` ₹150
   Buttons: **"Same payment"** (primary, ink, keeps one ₹150) and **"Two payments"** (outline, splits into two).
   Tertiary text button "Decide later".
   On "Same payment" (`LedgerBook.confirm`): the card collapses (`exit` + height to 0), a toast "Kept as one ₹150
   payment · Undo", and the Stationery Mart row's ticks turn from tangerine to ink (confidence is whatever the model
   returns after confirm; animate the change in `quick`).
   On "Two payments": toast "Split into two payments · Undo"; a second row animates in below.
5. **Day groups**: sticky day header 36dp, `caps` `ink2` "TODAY", "YESTERDAY · NO SPEND", "FRI 18 DEC", with the
   day's out total right-aligned in `numS` ("₹194"). A no-spend day still gets a header with a lime tick and
   "No spend" instead of a total. Rows as §2.2.
   Sample (top of list):
   - TODAY ₹194: Campus Canteen ₹118 (9:43 AM), Campus Canteen ₹76 (8:14 AM), Reliance Jio ₹349 (7:30 AM, bill)
   - SAT 19 DEC · NO SPEND
   - FRI 18 DEC ₹1,430: Flipkart ₹1,299 (8:12 PM, Shopping, SBI, N E B, 4 ticks), Flipkart ₹1,299 struck,
     "DECLINED" (8:10 PM, note "Card declined, retried"), Uber ₹131 (8:50 AM)
   - THU 17 DEC ₹272: Stationery Mart ₹150 (5:00 PM, "Needs a category", tangerine ticks), Ola ₹122 (9:07 AM)
   - WED 16 DEC ₹332 out · ₹899 in: Campus Canteen ₹42, Amazon refund +₹899 (Refunds), Campus Canteen ₹50, Uber ₹240
   - TUE 15 DEC: Blinkit ₹129, Netflix ₹199 (autopay)
   - MON 14 DEC: Asha Verma +₹600 ("Settled up: Flat 3B dinners"), Chai Point Corner ₹23, Zomato ₹287
   - SUN 13 DEC: Spice Route Restaurant ₹2,400 (tag "Split 4 ways · your share ₹600"), Chai Point Corner ₹24
   - … WED 9 DEC: Zepto ₹450 struck, "REVERSED" ("Money came back 12 Dec")
6. Infinite scroll by month; month boundary shows a `title` "November" divider with month total.

States: **Loading**: three ruled skeleton day groups (lines only). **Empty (filter)**: "Nothing in Needs review.
Every payment this month has a home." (lime tick). **Empty (all)**: "No payments yet. Turn on capture and they'll
appear here." + "Check capture". **New payment** while open: same insert animation as Today at the top of TODAY.
**Paused**: a ruled line inside TODAY at the pause time: `label` `ink2` "Capture paused 7:31 PM – 8:30 PM".

### 3.3 Transaction detail (push from any row)

1. Top bar: back "←" text button left, right "Edit".
2. Stamp 56dp + payee `title` "Campus Canteen", under it `label` `ink2` "campus.canteen@okicici".
3. Amount `HighlightNumber` "₹118" in `hero` (paise hidden when zero). Credits: `credit` digits, stroke lime.
   Failed: `ink3` strikethrough, no stroke, `caps` tangerineInk "DECLINED · NOT COUNTED".
4. Facts table (ruled, label left `label` `ink2`, value right `body` `ink`, numbers mono):
   - When: "Sun 20 Dec, 9:43 AM"
   - Category: "Food & drinks" → tap opens category sheet (list of categories as text rows with a 10dp colour
     square each; "Always use this for campus.canteen@okicici" checkbox, default on)
   - Account: "Slice · XX1234"
   - UTR: `numS` "634500000048" with "Copy"
   - Status: "Confirmed"
   - Confidence: meter + "Seen 3 ways · high"
5. **Evidence** section, `caps` "HOW WE KNOW". One line per evidence, time-ordered, mono times:
   ```
   9:43:00 AM   Screen      Slice payment screen      read on phone
   9:43:06 AM   Notification  Slice · ₹118 to CAMPUS…  
   Mon 9:00 AM  Bank statement  UPI/634500000048/…     UTR match
   ```
   Each line: `numS` time, source word in `label` 600, excerpt `label` `ink2` (never raw notification text beyond
   the parsed payee/amount), right `numS` "+6 s" deltas. Tap a line → "Separate this" action (calls `separate`) with
   explanation "Use this if it's really a different payment."
6. Actions row (three outline buttons, equal width): **Split this** · **Add to goal** · **Note**.
   - Split this → sheet: group picker ("Flat 3B dinners"), method segmented (Equal / Exact / % / Shares), members with
     amounts, "Save split".
   - Add to goal → sheet listing goals with progress; choosing one tags the txn (`goalId`).
7. Bottom: `label` `ink2` "Found by Ledgerline. Edits you make are never overwritten."

Edit mode: fields become inputs (payee, amount only for MANUAL, category, account, note). Save = `ink` button pinned.
States: **Needs review**: a tangerine-topped block above the facts "This may be the same as another ₹150 payment"
with the same two buttons as the Timeline card. **Reversed**: "Money came back on 12 Dec (same UTR)." **Split**:
facts gain "Split: Flat 3B dinners · your share ₹600 · 3 others owe ₹1,800".

### 3.4 Insights

1. Header `display` "Insights", right Mac chip (state).
2. `SegmentedFilter` Week · **Month**.
3. Month total: `caps` "DECEMBER SO FAR · 20 DAYS", `HighlightNumber` "₹16,525" in `display`, under it `label`
   "₹8,525 without rent".
4. **Halves** comparison (instead of an unreliable "vs last month" — the sample starts 21 Nov): two mono columns
   "1–10 Dec ₹2,737" / "11–20 Dec ₹5,788" (rent and own transfers excluded), each with a horizontal bar (`ink` fill
   on `paper2`, square). When a full previous month exists, this block becomes "vs November, same days".
5. **Categories** (ruled table, mono right column; bar under each name scaled to the largest; budget marker where a
   budget exists):
   - Rent ₹8,000
   - Split dinner (Spice Route, uncategorised) ₹2,400 · "your share ₹600"
   - Food & drinks ₹2,312 of ₹6,000 budget · `limeInk` "under pace"
   - Shopping ₹1,299
   - Groceries ₹1,103 of ₹3,000 · under pace
   - Getting around ₹660 of ₹2,000 · under pace
   - Bills & recharges ₹349 · Subscriptions ₹199 · Learning ₹53
   - Needs a category ₹150 (tangerineInk, tap → the review)
   Tap a category → Timeline filtered to it.
6. **Top places** `caps`: Campus Canteen 9 visits ₹824 · Sharma Kirana Store 3 · ₹752 · Zomato 2 · ₹619 ·
   Chai Point Corner 7 visits. (Exclude rent and the landlord.)
7. **From your Mac** `caps` + `label` `ink2` "as of 7:12 PM". AI cards (ruled blocks, not cards with shadows):
   `title`, `body`, cited numbers as mono chips, footer `numS` "as of 7:12 PM · based on 62 payments".
   - "Second half cost twice the first" / "₹5,788 in 11–20 Dec vs ₹2,737 in 1–10 Dec. The Spice Route dinner and the
     Flipkart order are ₹3,699 of it; without them you're steady." / chips ₹5,788 ₹2,737 ₹3,699
   - "Canteen is your most frequent stop" / "9 visits this month, ₹92 on average. Packing lunch twice a week would
     free about ₹700 by 1 Jan." / chips 9 ₹92 ₹700
   - "Goa trip is ahead of pace" / "₹8,039 of ₹15,000 with 56 days left. At ₹126.57 a day you'll hit it on 14 Feb." 
   Each card: "Ask about this" text button (opens Ask prefilled).
   Stale card (ledger changed in its refs, or TTL passed): text `ink3`, footer "as of 9:40 AM · out of date".

States: **Mac not set up**: in place of AI cards, a ruled block "Connect your Mac for written insights. Everything
else here works without it." + "Set up" (outline). **Mac asleep**: chip "Mac asleep · last insight 7:12 PM", cards
shown as-is with their as-of. **Usage limit**: chip "AI resting until 4:30 PM". **Loading month**: rows as ruled
skeleton lines; totals "₹—". **Empty month** (first days): "Only 2 payments so far this month. Check back in a few
days for patterns."

### 3.5 Goals and wishlist (tab "Goals")

1. Header `display` "Goals", right "+ Add" text button (sheet: Goal or Wish).
2. **Today's set-aside line** (ruled): `label` "Today: ₹421.57 set aside · Laptop ₹295 · Goa ₹126.57" with a
   `credit` "Done".
3. **Goals** `caps`. Each goal is a ruled section 112dp:
   - Row 1: `subtitle` "Laptop fund" left; `num` "₹33,655 / ₹90,000" right.
   - Row 2: `ProgressBar` 37%.
   - Row 3: `label` `ink2` "By 30 Jun 2027 · ₹295 a day · 'A laptop of my own for projects'".
   Goa trip: "₹8,039 / ₹15,000", 54%, a lime stroke under the bar at the 50% tick (milestone passed today), `label`
   "By 14 Feb · ₹126.57 a day · passed 50% today". Emergency fund: "₹12,000 / ₹50,000", 24%, "No date · adds when
   there's room".
   Tap → Goal sheet: history of set-asides (mono list), "Set aside now" (amount input prefilled with daily need),
   edit target/date, archive.
4. **Wishlist** `caps` + `SegmentedFilter` **Buy now 1 · Plan for it 1 · Someday 3**:
   - Buy now: "Noise-cancelling earbuds" `num` ₹12,999, `label` "From your Goa trip savings. After it you'd still have
     ₹55 a day until 1 Jan, with bills and your ₹2,000 buffer covered." Buttons "Mark bought" · "Not now".
   - Plan for it: "Smart glasses" ₹44,300, a mono line "₹260 a day → yours by 18 May", `label` "Today's room would
     go from ₹468 to ₹209." Button "Start setting aside" (creates a goal with that daily amount and date).
   - Someday: "Mechanical keyboard ₹6,500", "Running shoes ₹3,999", "Electric scooter ₹1,10,000", each `label`
     from the model's reason; when months > 60 show "Years away at today's pace" instead of the raw month count.
   Want level shown as 1–5 small filled squares (ink) after the name, not stars.
5. **Can I afford this?** pinned block at the bottom of the tab (ruled, `paper2` fill): `title` "Can I afford
   this?", an input "What is it?" and an amount input `₹`, button "Check". Result inline (no navigation):
   lane word as a `caps` stamp (BUY NOW in lime fill / PLAN FOR IT outline / SOMEDAY outline `ink2`), then the
   model's reason as `body`, then "Add to wishlist". For Smart glasses ₹44,300: "PLAN FOR IT · Set aside ₹260 a day
   and it's yours by 18 May. Today's spending room would be ₹209."

States: **Empty goals**: "What's the money for? Add a goal (a trip, a laptop, a cushion for bad months) and I'll
work out a small daily amount." + "Add a goal". **Empty wishlist**: "Keep a list of things you want. I'll tell you
which ones fit now and which need a plan." **Goal reached**: bar full, lime stroke along the whole bar, label
"Reached on 12 Feb. ₹15,000 ready." + "Mark spent" / "Keep saving". **Behind**: label tangerineInk "₹420 behind
pace · ₹310 a day to catch up".

### 3.6 Accounts (from profile sheet "K")

1. Back + `display` "Accounts".
2. Total: `caps` "SPENDABLE NOW", `HighlightNumber` "₹12,680" (`display`).
3. Account rows (ruled, 76dp): stamp (bank initials "SL", "SB") · `subtitle` name + `label` "XX1234 · Slice app,
   notifications, email" · `num` balance right:
   - Slice · XX1234 · ₹2,036
   - SBI Savings · XX5678 · ₹10,644
   - Cash · "Not tracked yet" · "Add" text button (empty-state row)
4. **Source coverage** `caps`: a small table per account, columns S N E B, cells filled squares when that source
   has seen this account in the last 7 days, outline when never: Slice ■ ■ ■ □ ("No statement link"), SBI ■ ■ ■ ■.
   Footer `label` `ink2` "Balances are worked out from opening balance + every payment seen. Last checked against a
   statement: SBI 19 Dec."
5. "Fix a balance" text button → sheet with an amount input ("Your SBI app says…") that writes an adjustment.

States: loading (ruled skeleton), empty ("Add the accounts you pay from. I only need a name and the last 4 digits to
match payments."), balance mismatch (tangerine-topped block "SBI looks ₹450 off from your last statement. Check").

### 3.7 Shared (tab)

1. Header `display` "Shared", right "+ Group".
2. Net: `caps` "OVERALL", `HighlightNumber` "₹1,080" + `label` "owed to you".
3. Group rows (ruled): "Flat 3B dinners" · `label` "4 people · ₹2,760 spent" · right `num` `credit` "+₹1,080"
   ("you're owed"). Negative nets in `ink` with "you owe".
4. Empty: "Split dinners, cabs and rent with flatmates. Ledgerline keeps the balance and settles through UPI."

### 3.8 Group detail + Settle up

1. Back, `display` "Flat 3B dinners", right "Add expense".
2. Members ledger (ruled): Asha Verma "settled" `ink2`; Ravi Nair "owes you ₹360"; Neha Joshi "owes you ₹720";
   You `credit` "+₹1,080".
3. **Simplest way to settle** `caps` (from `transfers`): "Neha → you ₹720", "Ravi → you ₹360", each with
   "Remind" (opens share sheet with text "Hey, ₹720 for the Flat 3B dinners. My UPI: kartik.demo@okaxis") and
   "Mark settled".
   When you owe someone: the row reads "You → Ravi ₹360" with primary **"Pay with UPI"**.
4. Expenses list: "Dinner at Spice Route · 13 Dec · you paid ₹2,400 · split 4 ways"; "Cab back · 13 Dec · Ravi paid
   ₹360 · split 3 ways".

**Settle up sheet** (tap a transfer): `title` "Settle with Ravi", amount input prefilled ₹360 (editable), method
row "UPI app (your choice)". Primary "Pay ₹360 with UPI" → fires `upi://pay?pa=ravi.nair@okaxis&pn=Ravi%20Nair&am=360.00&cu=INR&tn=Flat%203B`
via the system chooser (Android handles app choice; Ledgerline never handles the payment). On return to the app:
state **"Did it go through?"**: two buttons "Yes, mark settled" / "No, it didn't". Meanwhile, if capture sees a ₹360
debit to that UPI ID within 10 min, the sheet auto-updates: "Seen: ₹360 to Ravi Nair, 7:44 PM. Marked settled."
(confirm haptic, toast "Ravi is settled · Undo"). Mark settled without a payment (cash): "Mark settled (cash)".

### 3.9 Capture status (profile sheet → Capture, or tap status chip)

1. Back, `display` "Capture".
2. Big state line: `HighlightNumber`-style but text: "Capturing" with lime stroke (or "Paused" with tangerine
   stroke). Under it `label` "3 of 4 sources healthy · last payment seen 9:43 AM".
3. **Pause** block: three chips "30 min", "1 hour", "Until I resume"; primary "Pause capture" (when paused: "Resume
   now" primary + "Paused until 8:30 PM"). Explanation `label`: "While paused, nothing on screen or in notifications is
   read. Bank emails catch up later."
4. **Sources** (ruled rows, dot + name + detail + right status):
   - Screen reading (accessibility) · "Slice, PhonePe, Google Pay, YONO, Paytm, BHIM" · "On"
   - Notifications · "Bank and UPI app pings" · "On"
   - Gmail · "Bank alert emails · checked 7:10 PM" · "On"
   - Bank statements · "Not connected" · "Set up" (outline)
   Degraded row: tangerine dot, "Off: Android turned it off after an update" + "Fix".
5. **Quiet apps** (never read): list with "com.example.notes · Notes" and "+ Add app"; footer "Ledgerline never reads
   password fields or apps on this list."
6. **Quick Settings tile** preview: a 2×1 tile mock (paper2, `r2`): label "Ledgerline", state "Capturing"/"Paused",
   with the line "Add it to Quick Settings to pause in one tap." + "Add tile" (requests `StatusBarManager
   .requestAddTileService`).

### 3.10 Ask (sheet from Ask button; full height)

Layout: sheet at 92% height. Top: `title` "Ask" + Mac chip right. Middle: the conversation (latest at bottom).
Bottom: input bar 64dp: text field "Ask about your money" + 56dp mic button (ink circle).
Suggestion chips above the input when empty: "Can I buy the smart glasses?", "How's food this month?",
"What can I cut before 1 Jan?".

Flow (prototype question: "Can I buy the smart glasses right now?"):
1. **Listening** (hold mic or tap): the sheet's lower half turns into a listening panel: a row of 24 vertical bars
   (2dp wide, ink) driven by mic level, `body` live transcript in `ink`, partial words `ink2`. Label "Listening ·
   Deepgram on your Mac" (or "Listening · on this phone" when degraded_voice). Release / tap "Done" to send. Cancel
   by sliding left (label "Slide to cancel").
2. **Sent**: the question appears as a right-aligned `body` line with `numS` time, no bubble: a 1dp `rule2` underline
   only.
3. **Thinking on Mac**: left-aligned line "Thinking on your Mac" with three 4dp ink squares pulsing in sequence
   (`breathe`); after 1.5 s, if the hub reports a tool stage, the line changes to "Checking prices" / "Reading your
   ledger". Timer `numS` "4 s" right.
4. **Answer card**: a ruled block (2dp ink top rule), `body`:
   "Not today. If you set aside ₹260 a day, the smart glasses are yours by 18 May, and today's room drops to ₹209."
   Below, cited numbers as mono chips with labels: "₹44,300 price" "₹260/day" "18 May" "₹209 today". Footer:
   speaker button "Play" (it auto-plays the spoken text once via TTS; the spoken version is shown under a
   "Spoken" disclosure: "Not yet. Put aside about two sixty a day and they're yours by mid May."), "as of 7:31 PM ·
   from your Mac", and actions "Start setting aside" / "Add to wishlist".
   Speaking indicator: the Play button shows a 3-bar level meter while TTS speaks; tap to stop.
5. Follow-up: input returns.

Hub states (from hub-architecture §10). Each shows in the Mac chip and, when it blocks asking, replaces the input
area with a ruled block:

| State | Chip | Ask area |
|---|---|---|
| `not_set_up` | none | Block: "Connect your Mac to ask questions out loud. Your Mac runs the assistant; nothing leaves your network unless you turn on the relay." Buttons "Set up" / "Not now". Quick add by voice still works: "Say '250 chai from Slice' to add a payment." |
| `connecting` | hollow dot "Connecting…" (dot pulses) | Input enabled; sending queues |
| `connected_lan` | `credit` dot "On home Wi-Fi" | Normal |
| `connected_relay` | `ink2` dot "Via your relay" | Normal |
| `away_lan_only` | hollow "Home Wi-Fi only" | Input enabled; on send: "I'll ask when you're home" line + toggle "Queue it (until 1:31 AM)" |
| `mac_unreachable` | hollow "Mac asleep · last insight 7:12 PM" | Block: "Your Mac is asleep or off. I can ask as soon as it's back and send the answer as a notification." "Ask when it's back" (primary) |
| `agent_starting` | dot pulse "Waking the assistant" | Line "One sec, waking up" in the thinking slot |
| `busy` | dot "Busy" | Line "Answering your watch's question first · you're next" |
| `usage_limited` | hollow "AI resting until 4:30 PM" | Block: "The assistant hit its usage limit and is back at 4:30 PM. Local answers still work:" + local chips ("Today's room", "Goals") |
| `budget_paused` | hollow "Daily AI limit reached" | Same pattern, "back tomorrow" |
| `auth_needed` | tangerine dot "Fix on Mac" | Block: "Your Mac needs a Claude sign-in. On the Mac run:" mono line `wristline ledger account` + "Copy" |
| `version_mismatch` | tangerine dot "Update needed" | Mono line `wristline apps update ledgerline` + "Copy" |
| `revoked` | none | "This Mac forgot this phone. Pair again" button |
| `agent_error` | tangerine dot "Assistant stopped" | "The assistant stopped on your Mac. The hub log has details: `wristline logs ledgerline`" |
| `degraded_voice` | normal chip | Listening label "on this phone" |
| `degraded_web` | normal chip | Answer footer note "Couldn't check prices online; used your wishlist price." |
| `syncing` | dot "Syncing 42 changes" | Thinking line "Syncing first, then answering" |
| `off` | none | "Mac AI is off. Your copy on the Mac was deleted on 18 Dec (12 files, 3.1 MB)." + "Turn on" |

### 3.11 Settings and permission onboarding

**Onboarding** (first run, 6 steps, one per screen, progress as 6 short ink/rule segments at the top, "Skip" right):
1. Welcome: `display` "Know what's safe to spend, every day." `body` "Ledgerline reads your payments on this phone
   and works out today's number. Nothing leaves the phone unless you connect your Mac." Button "Start".
2. Income: "When does money come in?" amount + day-of-month ("₹25,000 on the 1st"), "Add".
3. Accessibility: `title` "Let me read payment screens", body "When a UPI or bank app shows a payment, I read the
   amount and payee from the screen. Never passwords, never other apps." List of apps it reads. Primary "Open
   accessibility settings"; returning with it on shows a lime-stroke "On" and auto-advances after 600 ms.
4. Notifications: "Let me see bank pings" → "Open notification access". Same pattern.
5. Battery: "Keep me awake" body "Samsung puts apps to sleep. Add Ledgerline to Never sleeping apps so no payment is
   missed." Steps as a numbered mono list (1. Settings › Battery › Background usage limits, 2. Never sleeping apps,
   3. Add Ledgerline). Button "Open battery settings"; also requests ignore-battery-optimisation.
6. Gmail (optional): "Catch up from bank emails" "Connect Gmail" / "Not now". Pair with Mac (optional): "Pair with
   your Mac" shows a 6-digit code in `numL` and "Waiting for your Mac…" / "Paired with Kartik's MacBook Air".
Final: "You're set. Make a payment and watch it land here." → Today.
Denied state on any step: a tangerine-topped line "Still off. Ledgerline works with fewer sources, but may miss
payments." + "Try again" / "Continue anyway".

**Settings** (ruled list, grouped with `caps` heads):
- MONEY: Income (₹25,000 on the 1st), Safety buffer (₹2,000), Bills (3), Category budgets.
- CAPTURE: Capture status ›, Quiet apps ›, Gmail (Connected).
- MAC AI: Status (On home Wi-Fi), Relay (Off), Voice (Deepgram on Mac), "Turn off Mac AI" (tangerineInk; confirm
  sheet: "This deletes Ledgerline's copy on your Mac (ledger, notes, transcripts). Your phone keeps everything." →
  receipt "Deleted 12 files, 3.1 MB from your Mac at 7:40 PM").
- WATCH: "Galaxy Watch7 · connected · synced 7:30 PM".
- DATA: Export backup, Rebuild ledger from evidence, About.

---

## 4. Watch screens (Galaxy Watch 7, 432×432 px round, ~ 384px design face; Compose for Wear OS)

All screens: `night` ground, round-safe insets (content within the inscribed square plus curved text at top/bottom).
Rotary bezel/crown scrolls every list (`rotaryScrollable`), with haptic ticks. Swipe right = back.

### 4.1 Today ring (app home)
- `Ring` around the edge: fraction = left / safe = 290.59 / 484.59 = 60% remaining (the ring shows what's LEFT,
  draining counter-clockwise as you spend).
- Curved top text `wLabel` `paperText2`: "SAFE TODAY".
- Centre: `wHero` "₹290" with lime stroke under the lower 40%, and `wNumS` `paperText2` ".59 left" next line:
  "of ₹484.59".
- Below centre: `wLabel` "Saved ₹421.57 · 9 days" with a tiny 5-stroke tally glyph.
- Curved bottom text: capture state "Capturing" (or tangerineN "Paused").
- Tap centre → Recent. Swipe up → app list: Recent, Quick add, Goals, Ask, Capture.
States: **Over**: lime gone, a tangerine segment for the overspent fraction, centre "−₹59" `tangerineN` "over today". **Stale** (phone not
reachable > 30 min): `wNumS` "as of 7:30 PM" under the hero, ring 50% opacity. **Loading** (no data yet): ring track
only, centre "Open Ledgerline on your phone". **New payment**: the ring drains to the new value over 600 ms and the
centre number rolls.

### 4.2 Recent
`ScalingLazyColumn`, header "Today · ₹194". Rows (52dp chips, `night2`, `rFull`): payee `wBody` + time `wNumS`
left, amount `wNum` right: "Campus Canteen 9:43 ₹118", "Campus Canteen 8:14 ₹76", "Reliance Jio 7:30 ₹349 (bill)",
then "Yesterday · no spend", "Flipkart Fri ₹1,299". Tap → detail: amount large, payee, category, account, sources
as letter stamps, "Change category" chip (list) and "Needs review" chip when flagged (opens on phone).
Empty: "No payments today."

### 4.3 Quick add (bezel)
- Amount picker: big `wHero` "₹30" centre; bezel turns adjust: ₹1 steps below ₹100, ₹5 to ₹500, ₹10 above;
  each detent a tick haptic; holding the crown accelerates. Lime stroke under the amount.
- Below: chip row (swipe) for payee/category quick picks from history: "Chai", "Canteen", "Cab", "Groceries".
- Account chip: "Slice" / "SBI" / "Cash" (tap cycles).
- Primary round button (lime fill, ink "✓" drawn as a 2-stroke check) "Add".
- Alternative: "Say it" chip → system voice input ("250 chai from Slice") parsed locally.
- Confirm screen: "Added ₹30 · Chai · Slice", "Undo" chip for 5 s, then returns to ring (ring drains).
- Phone not reachable: "Saved on watch · will sync when your phone is near" (paperText2).

### 4.4 Goals / "Can I buy it?"
- List: each goal a chip with a mini 270° arc (progress) left: "Laptop fund 37%", "Goa trip 54%", "Emergency 24%".
- "Can I buy it?" chip → wishlist list: "Earbuds ₹12,999 · Buy now" (lime label), "Smart glasses ₹44,300 · Plan",
  "Keyboard ₹6,500 · Someday".
- Tap a wish → answer screen: lane stamp, the short line "₹260 a day → yours by 18 May", "Today's room → ₹209".
  Chip "Start setting aside" (sends to phone; phone confirms).
- Free question: "Ask about something else" → Ask.

### 4.5 Ask (push to talk)
- Big round mic button centre (lime ring 4dp, ink fill, paper mic glyph). Hold to talk (or tap for system voice
  input). Curved top "ASK"; under the button the Mac state `wLabel` ("Home Wi-Fi").
- Listening: ring around the button pulses with mic level, text "Listening…".
- Thinking: three dots in sequence + "Thinking on your Mac" (or "Checking prices").
- Answer: scrolling card: `wBody` short display text, cited numbers as `wNum` lines, the watch speaks the spoken
  text (local TTS) unless silent mode (then a buzz). "Ask again" chip.
- States: Mac asleep "Mac asleep · ask later?" chip "Ask when it's back"; usage limit "AI resting until 4:30 PM";
  not set up: Ask isn't in the app list; away: "At home only".

### 4.6 Capture pause
- One screen: state word centre ("Capturing" lime stroke / "Paused" tangerine stroke), sub "until 8:30 PM".
- Chips: "Pause 30 min", "Pause 1 hour", "Until I resume" / when paused: "Resume now" (lime fill).
- Sends `/ledgerline/capture/pause` | `resume`; shows "Sending to phone…" until the phone acks, then the new state.

### 4.7 Tile ("Ledgerline today")
Tile layout (ProtoLayout): arc progress (lime, same as ring) around; centre `₹290` large + "left today"; bottom
row two compact chips: "+ Add" (opens Quick add) and "Ask" (opens Ask, hidden when not set up). Paused: bottom text
"Paused · tap to resume" in tangerineN. Refresh on `/ledgerline/today` change.

### 4.8 Complication
- RANGED_VALUE: value = left today (290.59), min 0, max safe (484.59), text "₹290", title "left". Colour lime.
- SHORT_TEXT: "₹290" + title "left". When over: "−₹59" with tangerineN (where the watch face allows colour).
- Tap opens Today ring.

### 4.9 New-payment notification (watch)
Bridged from phone as a custom notification (not the bank's): title "₹30 · Chai Point Corner", text "Slice · ₹260.59
left today". Actions: "Category" (list), "Not mine" (opens on phone), "OK". Over allowance: title "₹30 · Chai Point
Corner", text "₹59 over today" in tangerineN, two buzzes. Group repeat payments within 5 min into one ("3 payments ·
₹180").

---

## 5. Copy rules (voice)

- Plain, warm, specific, short. Numbers first. Second person. No exclamation marks, no "Great job", no "Oops".
- Praise only facts: "Saved ₹421.57 today: 9 days in a row." "No spending yesterday." "Food is ₹2,312 of ₹6,000
  with 11 days to go."
- Overspend is information plus a way forward, never blame: "₹59.41 over today. Tomorrow's room is ₹479.20."
- Times in 12-hour with AM/PM (owner's locale en-IN), dates "20 Dec", weekday names short ("Sun").
- "Mac" not "server"; "assistant" not "AI agent"; "capture" for reading payments.

## 6. Accessibility

- All text ≥ 4.5:1 except `ink3` (used for disabled and ≥ 14sp bold tick labels only).
- Every chart (tape, bars, ring, tally) has a text equivalent in its content description and visible labels.
- Respect font scale up to 200%: hero wraps the paise to the next line rather than shrinking below 40sp; rows grow.
- TalkBack order on Today: date, status, hero, tape summary, save row, notes, payments, month, Ask.
- Reduced motion rule in §1.6.

## 7. Assumptions and gaps (for the coordinator)

- Cash account: the sample has none; Accounts shows a "Not tracked yet · Add" row.
- "vs last month": the sample starts 21 Nov, so Insights compares the two halves of December until a full month
  exists.
- Wishlist: `wishlistPlan` allocates in want order, so earbuds are Buy now (the linked Goa savings ₹8,039 count),
  the smart-glasses plan then takes ~₹260 of the ~₹261/day savings pace, and the Someday reasons read "At ₹2 a day left
  over … about 20 / 73 / 2367 months away". Correct but odd to read: the UI says "after the smart glasses plan" and caps
  > 60 months to "Years away at today's pace". Worth a look in the planner copy.
- "Can I afford this?" in the prototype approximates the planner for typed prices (free now ₹5,621.16 over 12 days,
  pace ₹261/day, Someday past 180 days); the presets show the planner's real answers.
- Spice Route dinner has no category in the sample (shows as "Split dinner" in Insights).
- AI insight cards in the prototype are written from real sample figures but are illustrative; the hub produces the
  real ones.
- My UPI ID in the reminder text (`kartik.demo@okaxis`) is a placeholder.
