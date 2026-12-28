@file:OptIn(ExperimentalEncodingApi::class)

package app.ledgerline.parse.email

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * Decodes the JSON of Gmail's users.messages.get (format=full or metadata) into [EmailMessage],
 * and users.history.list / users.messages.list into ids. Pure Kotlin, so the Android worker only
 * moves bytes. Attachments are ignored (statement PDFs are out of scope).
 */
object GmailPayload {
    private val json = Json { ignoreUnknownKeys = true }
    private const val MAX_BODY = 64_000

    fun decodeMessage(body: String, seenAt: Long? = null): EmailMessage? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val id = root.str("id") ?: return null
        val internal = root.str("internalDate")?.toLongOrNull() ?: return null
        val payload = root["payload"] as? JsonObject
        val headers = (payload?.get("headers") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        fun header(name: String) = headers.firstOrNull { it.str("name").equals(name, ignoreCase = true) }?.str("value")
        var plain: String? = null
        var html: String? = null
        fun walk(part: JsonObject, depth: Int) {
            if (depth > 12) return
            if (part.str("filename").isNullOrEmpty()) {
                val mime = part.str("mimeType")?.lowercase()
                val data = (part["body"] as? JsonObject)?.str("data")
                if (data != null) {
                    if (mime == "text/plain" && plain == null) plain = decodeBase64Url(data)
                    if (mime == "text/html" && html == null) html = decodeBase64Url(data)
                }
            }
            (part["parts"] as? JsonArray)?.forEach { (it as? JsonObject)?.let { p -> walk(p, depth + 1) } }
        }
        payload?.let { walk(it, 0) }
        return EmailMessage(
            id = id,
            from = header("From") ?: "",
            subject = header("Subject") ?: "",
            bodyText = plain?.take(MAX_BODY),
            bodyHtml = html?.take(MAX_BODY),
            internalDate = internal,
            seenAt = seenAt ?: internal,
        )
    }

    /** Message ids from users.messages.list, plus nextPageToken. */
    fun decodeList(body: String): Pair<List<String>, String?> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList<String>() to null
        val ids = (root["messages"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("id") }
        return ids to root.str("nextPageToken")
    }

    data class HistoryPage(val addedIds: List<String>, val historyId: String?, val nextPageToken: String?)

    /** users.history.list with historyTypes=messageAdded. */
    fun decodeHistory(body: String): HistoryPage {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return HistoryPage(emptyList(), null, null)
        val ids = (root["history"] as? JsonArray).orEmpty().flatMap { h ->
            ((h as? JsonObject)?.get("messagesAdded") as? JsonArray).orEmpty().mapNotNull { ma ->
                ((ma as? JsonObject)?.get("message") as? JsonObject)?.str("id")
            }
        }.distinct()
        return HistoryPage(ids, root.str("historyId"), root.str("nextPageToken"))
    }

    /** historyId from users.getProfile or a message. */
    fun decodeHistoryId(body: String): String? =
        runCatching { json.parseToJsonElement(body).jsonObject.str("historyId") }.getOrNull()

    fun decodeBase64Url(data: String): String? = runCatching {
        val clean = data.trim().replace('+', '-').replace('/', '_').trimEnd('=')
        val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
        Base64.UrlSafe.decode(padded).decodeToString()
    }.getOrNull()

    private fun JsonObject.str(key: String): String? = (this[key] as? JsonElement)?.let { runCatching { it.jsonPrimitive.contentOrNull }.getOrNull() }
}
