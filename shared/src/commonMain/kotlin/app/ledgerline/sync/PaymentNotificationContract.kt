package app.ledgerline.sync

import app.ledgerline.core.Category
import app.ledgerline.core.CategoryKind
import app.ledgerline.core.category.Categories

/**
 * What the PHONE sets on its "new payment" notification so it bridges to the watch with useful
 * actions. Wear OS bridges phone notifications by itself; the watch app adds nothing to the
 * notification. Constants live here so the phone builder and the watch docs agree.
 *
 * Phone checklist (androidApp), per new payment:
 *  1. Channel [CHANNEL_ID] (importance DEFAULT, no sound needed: the watch vibrates by default).
 *  2. `setLocalOnly(false)` (the default) so it bridges; `setOnlyAlertOnce(true)` when updating.
 *  3. Group [GROUP_KEY]; tag = the transaction's watch id (the same opaque id `WatchMapper.recent`
 *     gets as `idOf`, never the ledger id, which derives from a UTR), id = [NOTIFICATION_ID] so updates
 *     replace in place and a dismissal on one side dismisses on the other. [EXTRA_TXN_ID] rides in the
 *     PendingIntents only (they run on the phone; the watch never reads their extras).
 *  4. `NotificationCompat.WearableExtender().setBridgeTag(BRIDGE_TAG)` plus these actions added to
 *     the extender (they then show on the watch even if the phone shows different ones), in order:
 *     - "Category": PendingIntent (FLAG_MUTABLE, needed for RemoteInput) to the phone's receiver
 *       with action [ACTION_CATEGORISE] and extra [EXTRA_TXN_ID]; RemoteInput key
 *       [REMOTE_INPUT_CATEGORY] with `setChoices(categoryChoices(...).map { it.label })` and
 *       `setAllowFreeFormInput(false)`. The receiver maps the picked label back with
 *       [categoryIdForChoice] and calls LedgerBook.edit(txnId, categoryId).
 *     - "Split": action [ACTION_SPLIT] + [EXTRA_TXN_ID]; opens the phone's split sheet, so add
 *       `WearableExtender.Action...setHintLaunchesActivity(true)` (the watch shows "Open on phone").
 *     - "Not mine": action [ACTION_NOT_MINE] + [EXTRA_TXN_ID]; opens the transaction on the phone
 *       (same hint) where the owner can separate or mark it.
 *  5. Content (design.md §4.9): title [title] ("₹30 · Chai Point Corner"), text [text]
 *     ("Slice · ₹260.59 left today", or "₹62 over today" when over). Over allowance: vibration
 *     [VIBRATE_OVER] (two short buzzes), else [VIBRATE_NORMAL] (one).
 *  6. Payments within [GROUP_WINDOW_MS] of each other collapse into one summary with
 *     [groupSummary] ("3 payments · ₹180") using `setGroupSummary(true)` on a summary notification.
 *  7. A quick add made on the watch does NOT post this notification: the watch already knows.
 */
object PaymentNotificationContract {
    const val CHANNEL_ID: String = "ledgerline_payments"
    const val GROUP_KEY: String = "app.ledgerline.PAYMENTS"
    const val BRIDGE_TAG: String = "ledgerline-payment"
    const val NOTIFICATION_ID: Int = 4100

    const val ACTION_CATEGORISE: String = "app.ledgerline.action.CATEGORISE"
    const val ACTION_SPLIT: String = "app.ledgerline.action.SPLIT"
    const val ACTION_NOT_MINE: String = "app.ledgerline.action.NOT_MINE"

    /** Payments closer together than this group into one notification. */
    const val GROUP_WINDOW_MS: Long = 5 * 60 * 1000L
    val VIBRATE_NORMAL: LongArray = longArrayOf(0, 140)
    val VIBRATE_OVER: LongArray = longArrayOf(0, 120, 140, 120)

    /**
     * "₹30 · Chai Point Corner" (paise shown only when present). The title bridges to the watch, so the
     * payee goes through [PayeeScrub] like the watch's Recent rows: no UPI id, account or reference number.
     */
    fun title(amountPaise: Long, counterparty: String?): String =
        listOfNotNull(app.ledgerline.core.MoneyFormat.rupees(amountPaise), PayeeScrub.payee(counterparty)).joinToString(" · ")

    /** "Slice · ₹260.59 left today", or "₹62 over today" (with the account when known). */
    fun text(account: String?, leftTodayPaise: Long): String {
        val money = if (leftTodayPaise < 0) "${app.ledgerline.core.MoneyFormat.rupees(-leftTodayPaise)} over today"
        else "${app.ledgerline.core.MoneyFormat.rupees(leftTodayPaise)} left today"
        return listOfNotNull(account?.takeIf { it.isNotBlank() }, money).joinToString(" · ")
    }

    fun vibration(leftTodayPaise: Long): LongArray = if (leftTodayPaise < 0) VIBRATE_OVER else VIBRATE_NORMAL

    /** "3 payments · ₹180". */
    fun groupSummary(count: Int, totalPaise: Long): String =
        "$count ${if (count == 1) "payment" else "payments"} · ${app.ledgerline.core.MoneyFormat.rupees(totalPaise)}"

    /** Whether a payment at [at] joins a group whose latest payment was at [lastAt]. */
    fun joinsGroup(lastAt: Long?, at: Long): Boolean = lastAt != null && at - lastAt in 0..GROUP_WINDOW_MS
    const val EXTRA_TXN_ID: String = "app.ledgerline.extra.TXN_ID"
    const val REMOTE_INPUT_CATEGORY: String = "ledgerline_category"

    /** Most choices a watch reply list shows comfortably. */
    const val MAX_CHOICES: Int = 6

    data class Choice(val categoryId: String, val label: String, val name: String = label)

    /**
     * Spend categories for the Categorise reply: [suggested] first (e.g. the categoriser's guess and
     * the most used ones), then the defaults, without duplicates, at most [MAX_CHOICES].
     */
    fun categoryChoices(categories: List<Category> = Categories.defaults, suggested: List<String> = emptyList()): List<Choice> {
        val spend = categories.filter { it.kind == CategoryKind.SPEND }
        val byId = spend.associateBy { it.id }
        val ordered = (suggested.mapNotNull { byId[it] } + spend).distinctBy { it.id }
        return ordered.take(MAX_CHOICES).map { Choice(it.id, label(it), it.name) }
    }

    fun label(c: Category): String = listOfNotNull(c.emoji?.takeIf { it.isNotBlank() && it != "•" }, c.name).joinToString(" ")

    /** Maps a RemoteInput reply back to a category id (null if it matches no offered choice). */
    fun categoryIdForChoice(reply: CharSequence?, choices: List<Choice>): String? {
        val r = reply?.toString()?.trim() ?: return null
        return choices.firstOrNull { it.label.equals(r, ignoreCase = true) }?.categoryId
            ?: choices.firstOrNull { it.name.equals(r, ignoreCase = true) }?.categoryId
    }
}
