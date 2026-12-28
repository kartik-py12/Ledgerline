package app.ledgerline.capture.gmail

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** One HTTP answer from Gmail. */
data class GmailResponse(val code: Int, val body: String)

/** The four read-only Gmail REST calls capture needs (scope gmail.readonly). */
interface GmailApi {
    suspend fun listMessages(token: String, query: String, pageToken: String?): GmailResponse
    suspend fun getMessage(token: String, id: String, metadataOnly: Boolean): GmailResponse
    suspend fun listHistory(token: String, startHistoryId: String, pageToken: String?): GmailResponse
    suspend fun getProfile(token: String): GmailResponse
}

/**
 * Plain HttpURLConnection client: no SDK, no client secret. The token comes from the app's
 * [app.ledgerline.capture.core.GmailTokenProvider] (Google sign-in with the gmail.readonly scope).
 * Every call has explicit connect/read timeouts. Must be called off the main thread.
 */
class HttpGmailApi(
    private val base: String = "https://gmail.googleapis.com/gmail/v1/users/me",
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 20_000,
) : GmailApi {
    override suspend fun listMessages(token: String, query: String, pageToken: String?) =
        get(token, "/messages", listOfNotNull("q" to query, "maxResults" to "100", pageToken?.let { "pageToken" to it }))

    override suspend fun getMessage(token: String, id: String, metadataOnly: Boolean) =
        if (metadataOnly) get(token, "/messages/${enc(id)}", listOf("format" to "metadata", "metadataHeaders" to "From", "metadataHeaders" to "Subject"))
        else get(token, "/messages/${enc(id)}", listOf("format" to "full"))

    override suspend fun listHistory(token: String, startHistoryId: String, pageToken: String?) =
        get(token, "/history", listOfNotNull("startHistoryId" to startHistoryId, "historyTypes" to "messageAdded", "maxResults" to "500", pageToken?.let { "pageToken" to it }))

    override suspend fun getProfile(token: String) = get(token, "/profile", emptyList())

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun get(token: String, path: String, params: List<Pair<String, String>>): GmailResponse {
        val qs = if (params.isEmpty()) "" else "?" + params.joinToString("&") { (k, v) -> enc(k) + "=" + enc(v) }
        val conn = URL(base + path + qs).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() } ?: ""
            return GmailResponse(code, body)
        } catch (e: IOException) {
            throw e
        } finally {
            conn.disconnect()
        }
    }
}
