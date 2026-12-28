package app.ledgerline.android.watch

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/*
 * Phone <-> watch payloads over the Wear Data Layer (docs/BUILD-SPEC.md "Sync DTOs"): JSON with a
 * `v` field, unknown fields ignored.
 *
 * SEAM: the wear builder owns the canonical DTOs in shared/src/commonMain/kotlin/app/ledgerline/sync.
 * When they land, replace the classes below with those (same paths, same field meaning) and keep
 * [WatchCodec] as the only place that encodes and decodes. Field names here follow BUILD-SPEC.
 */
object WatchPaths {
    const val TODAY = "/ledgerline/today"
    const val RECENT = "/ledgerline/recent"
    const val GOALS = "/ledgerline/goals"
    const val INSIGHTS = "/ledgerline/insights"
    /** Section 10 state for the watch ("the watch reads /ledgerline/state.hub"). */
    const val HUB = "/ledgerline/state/hub"

    const val QUICK_ADD = "/ledgerline/quick-add"
    const val PAUSE = "/ledgerline/capture/pause"
    const val RESUME = "/ledgerline/capture/resume"
    const val AFFORD = "/ledgerline/afford"
    const val ASK = "/ledgerline/ask"
    /** Replies go back to the asking node on the request path + this suffix. */
    const val RESULT_SUFFIX = "/result"
    const val PREFIX = "/ledgerline/"
}

@Serializable
data class WatchToday(
    val v: Int = 1,
    val safeToSpendPaise: Long,
    val spentPaise: Long,
    val leftPaise: Long,
    val savePaise: Long,
    val savedPaise: Long,
    val streakDays: Int,
    /** "on", "paused" or "off" */
    val captureState: String,
    val pausedUntil: Long? = null,
    val win: String? = null,
    val asOf: Long,
)

@Serializable
data class WatchTxn(
    val id: String,
    val amountPaise: Long,
    /** "debit" or "credit" */
    val direction: String,
    val merchant: String? = null,
    val category: String? = null,
    val at: Long,
    /** "confirmed", "pending", "failed", "reversed" */
    val status: String,
    val needsReview: Boolean = false,
)

@Serializable data class WatchRecent(val v: Int = 1, val txns: List<WatchTxn>, val asOf: Long)

@Serializable
data class WatchGoal(val id: String, val name: String, val targetPaise: Long, val savedPaise: Long, val dailyPaise: Long? = null, val targetDate: String? = null)

@Serializable
data class WatchWish(val id: String, val name: String, val pricePaise: Long, val lane: String, val dailyPaise: Long? = null, val readyBy: String? = null)

@Serializable data class WatchGoals(val v: Int = 1, val goals: List<WatchGoal>, val wishes: List<WatchWish>, val asOf: Long)

@Serializable data class WatchInsight(val id: String, val title: String, val body: String, val speech: String? = null)

@Serializable data class WatchInsights(val v: Int = 1, val cards: List<WatchInsight>, val asOf: Long)

@Serializable
data class WatchHub(val v: Int = 1, val state: String, val text: String? = null, val until: Long? = null, val canAsk: Boolean = false, val asOf: Long)

// ---- watch -> phone ---------------------------------------------------------------------------

@Serializable
data class QuickAdd(
    val v: Int = 1,
    /** Makes a retried message idempotent (becomes the manual evidence's sourceRef). */
    val requestId: String,
    val amountPaise: Long,
    val direction: String = "debit",
    val note: String? = null,
    val categoryId: String? = null,
    val at: Long? = null,
)

@Serializable data class PauseRequest(val v: Int = 1, val minutes: Int = 30)

@Serializable data class AffordRequest(val v: Int = 1, val requestId: String, val pricePaise: Long, val itemName: String? = null)

@Serializable
data class AffordReply(
    val v: Int = 1,
    val requestId: String,
    /** BUY_NOW, PLAN, SOMEDAY */
    val lane: String,
    val reason: String,
    val dailySetAsidePaise: Long? = null,
    val readyBy: String? = null,
    val safeToSpendAfterPaise: Long? = null,
)

@Serializable data class AskRequest(val v: Int = 1, val requestId: String, val text: String, val mode: String = "voice", val lang: String? = null)

@Serializable
data class AskReply(
    val v: Int = 1,
    val requestId: String,
    /** "queued", "progress", "answer" or "failed" */
    val status: String,
    val speech: String? = null,
    val title: String? = null,
    val lines: List<String> = emptyList(),
    val stage: String? = null,
    val code: String? = null,
    /** Words to show for a failure (same copy as the phone's state line). */
    val text: String? = null,
)

@Serializable data class QuickAddReply(val v: Int = 1, val requestId: String, val ok: Boolean, val txnId: String? = null, val error: String? = null)

object WatchCodec {
    val json = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

    fun <T> encode(ser: KSerializer<T>, value: T): ByteArray = json.encodeToString(ser, value).toByteArray(Charsets.UTF_8)

    fun <T> decode(ser: KSerializer<T>, bytes: ByteArray): T? =
        runCatching { json.decodeFromString(ser, bytes.toString(Charsets.UTF_8)) }.getOrNull()
}
