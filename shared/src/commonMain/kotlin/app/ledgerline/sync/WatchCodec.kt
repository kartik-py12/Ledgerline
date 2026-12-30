package app.ledgerline.sync

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A payload that doesn't fit its Data Layer limit even after trimming. */
class PayloadTooLargeException(val path: String, val bytes: Int, val limit: Int) :
    IllegalStateException("$path payload is $bytes bytes, over the $limit byte limit")

/**
 * JSON encoding for every phone <-> watch payload.
 *
 * Forward and backward compatible by construction: unknown keys are ignored, an unknown enum value
 * falls back to the field default, missing fields take their defaults. Defaults are still encoded
 * (so `v` is always on the wire), nulls are not.
 */
object WatchCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = false
        isLenient = false
    }

    fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray =
        json.encodeToString(serializer, value).encodeToByteArray()

    fun <T> decode(serializer: KSerializer<T>, bytes: ByteArray): T =
        json.decodeFromString(serializer, bytes.decodeToString())

    /** Decodes, or returns null for malformed input (a corrupt cache file, a garbled message). */
    fun <T> decodeOrNull(serializer: KSerializer<T>, bytes: ByteArray?): T? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            decode(serializer, bytes)
        } catch (e: SerializationException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Reads only the schema version of any payload (0 when absent or unreadable). */
    fun versionOf(bytes: ByteArray): Int = decodeOrNull(VersionProbe.serializer(), bytes)?.v ?: 0

    @kotlinx.serialization.Serializable
    private data class VersionProbe(val v: Int = 0)

    /**
     * Encodes [value]; while it is over [limit] bytes, asks [shrink] for a smaller value
     * (null = can't shrink further, which throws [PayloadTooLargeException]).
     */
    fun <T> encodeWithin(
        path: String,
        serializer: KSerializer<T>,
        value: T,
        limit: Int,
        shrink: (T) -> T?,
    ): ByteArray {
        var current = value
        while (true) {
            val bytes = encode(serializer, current)
            if (bytes.size <= limit) return bytes
            current = shrink(current) ?: throw PayloadTooLargeException(path, bytes.size, limit)
        }
    }

    // ---- per-path encoders the phone uses before putDataItem -----------------------------------

    fun encodeToday(dto: TodayDto): ByteArray =
        encodeWithin(WatchPaths.TODAY, TodayDto.serializer(), dto, WatchPaths.DATA_ITEM_LIMIT_BYTES) { d ->
            // Only free text can grow; drop it before giving up.
            if (d.smallWin != null || d.nextIncome != null) d.copy(smallWin = null, nextIncome = null) else null
        }

    fun encodeRecent(dto: RecentDto): ByteArray {
        val capped = dto.copy(items = dto.items.take(WatchPaths.RECENT_MAX_ITEMS))
        return encodeWithin(WatchPaths.RECENT, RecentDto.serializer(), capped, WatchPaths.DATA_ITEM_LIMIT_BYTES) { d ->
            if (d.items.isEmpty()) null else d.copy(items = d.items.dropLast(1))
        }
    }

    fun encodeGoals(dto: GoalsDto): ByteArray {
        val capped = dto.copy(wishes = dto.wishes.take(WatchPaths.GOALS_MAX_WISHES))
        return encodeWithin(WatchPaths.GOALS, GoalsDto.serializer(), capped, WatchPaths.DATA_ITEM_LIMIT_BYTES) { d ->
            when {
                d.wishes.isNotEmpty() -> d.copy(wishes = d.wishes.dropLast(1))
                d.goals.isNotEmpty() -> d.copy(goals = d.goals.dropLast(1))
                else -> null
            }
        }
    }

    /** Top [WatchPaths.INSIGHTS_MAX_CARDS], fresh before stale, newest first, within 8 KB. */
    fun encodeInsights(dto: InsightsDto): ByteArray {
        val ordered = dto.cards.sortedWith(compareBy<InsightDto> { it.stale }.thenByDescending { it.createdAt }.thenBy { it.id })
        val capped = dto.copy(cards = ordered.take(WatchPaths.INSIGHTS_MAX_CARDS))
        return encodeWithin(WatchPaths.INSIGHTS, InsightsDto.serializer(), capped, WatchPaths.INSIGHTS_BUDGET_BYTES) { d ->
            if (d.cards.isEmpty()) null else d.copy(cards = d.cards.dropLast(1))
        }
    }

    /** Messages are small; this only guards against a runaway note or answer. */
    fun <T> encodeMessage(path: String, serializer: KSerializer<T>, value: T): ByteArray {
        val bytes = encode(serializer, value)
        if (bytes.size > WatchPaths.MESSAGE_LIMIT_BYTES) throw PayloadTooLargeException(path, bytes.size, WatchPaths.MESSAGE_LIMIT_BYTES)
        return bytes
    }
}
