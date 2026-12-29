package app.ledgerline.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** Tokens from the sharing server. The app keeps them encrypted at rest (Android Keystore). */
@Serializable
data class SharingTokens(
    val accessToken: String,
    /** Epoch ms when the access JWT stops working (computed from accessTokenExpiresIn). */
    val accessExpiresAt: Long,
    /** Opaque, rotating, single use. */
    val refreshToken: String,
    val userId: String? = null,
)

interface SharingTokenStore {
    fun load(): SharingTokens?
    fun save(tokens: SharingTokens)
    fun clear()
}

class MemorySharingTokenStore(var tokens: SharingTokens? = null) : SharingTokenStore {
    override fun load() = tokens
    override fun save(tokens: SharingTokens) { this.tokens = tokens }
    override fun clear() { tokens = null }
}

/** A non-2xx answer from the server, with its stable [code] (README "Errors"). */
class SharingApiException(val status: Int, val code: String, override val message: String, val details: JsonElement? = null) : Exception(message) {
    val retryable: Boolean get() = status >= 500 || status == 429 || status == 408
}

/** No sign-in, or the session family was revoked: the user must sign in with Google again. */
class SignInRequiredException : Exception("Sign in to sharing again")

/**
 * Client for the Ledgerline sharing server (Splitwise-style groups, shared expenses, settlements,
 * settle-up links, invites). Ktor + kotlinx.serialization in common code; the app passes the engine
 * (Android: ktor-client-android; tests: MockEngine).
 *
 * Auth: a Google ID token is exchanged for a short-lived access JWT and a rotating refresh token.
 * Refresh is single-flight (one at a time) and happens shortly before expiry or after a 401; a
 * refresh that fails with 401 means the session family was revoked (refresh reuse), so the tokens
 * are dropped and [SignInRequiredException] is raised.
 */
class SharingClient(
    baseUrl: String,
    engine: HttpClientEngine,
    private val tokens: SharingTokenStore,
    private val now: () -> Long,
    private val requestTimeoutMs: Long = 20_000,
) {
    private val base = baseUrl.trimEnd('/')
    private val refreshMutex = Mutex()

    val http: HttpClient = HttpClient(engine) {
        expectSuccess = false
        install(ContentNegotiation) { json(SharingJson) }
        install(HttpTimeout) { requestTimeoutMillis = requestTimeoutMs; connectTimeoutMillis = 10_000 }
    }

    val isSignedIn: Boolean get() = tokens.load() != null

    // ---- auth --------------------------------------------------------------------------------------

    /** Exchanges a Google ID token (Credential Manager) for a session; accepts an invite token if given. */
    suspend fun signInWithGoogle(idToken: String, inviteToken: String? = null): SignInView {
        val r = send(HttpMethod.Post, "/auth/google", GoogleSignInRequest(idToken, inviteToken), GoogleSignInRequest.serializer(), auth = false)
        val view = decode(r, SignInView.serializer())
        store(view.tokens, view.user.id)
        return view
    }

    suspend fun signOut() {
        val t = tokens.load() ?: return
        tokens.clear()
        // Best effort: revoke the session family on the server too.
        runCatching { send(HttpMethod.Post, "/auth/logout", RefreshRequest(t.refreshToken), RefreshRequest.serializer(), auth = false) }
    }

    private fun store(p: TokenPairView, userId: String?) {
        tokens.save(SharingTokens(p.accessToken, now() + p.accessTokenExpiresIn * 1000, p.refreshToken, userId ?: tokens.load()?.userId))
    }

    /** Returns a usable access token, refreshing first when it expires within 30 s. */
    private suspend fun accessToken(forceRefresh: Boolean = false): String {
        val t = tokens.load() ?: throw SignInRequiredException()
        if (!forceRefresh && t.accessExpiresAt - now() > 30_000) return t.accessToken
        return refreshMutex.withLock {
            val cur = tokens.load() ?: throw SignInRequiredException()
            // Someone else refreshed while we waited.
            if (cur.refreshToken != t.refreshToken && cur.accessExpiresAt - now() > 30_000) return@withLock cur.accessToken
            val r = send(HttpMethod.Post, "/auth/refresh", RefreshRequest(cur.refreshToken), RefreshRequest.serializer(), auth = false)
            if (r.status.value == 401 || r.status.value == 403) {
                tokens.clear()
                throw SignInRequiredException()
            }
            val pair = decode(r, TokenPairView.serializer())
            store(pair, cur.userId)
            pair.accessToken
        }
    }

    // ---- profile and friends ------------------------------------------------------------------------

    suspend fun me(): MeView = get("/me", MeView.serializer())

    /** [clearUpi] sends an explicit null for upiVpa (the server keeps a field that is left out). */
    suspend fun updateMe(name: String? = null, upiVpa: String? = null, upiVisible: Boolean? = null, clearUpi: Boolean = false): MeView {
        val body = buildJsonObject {
            if (name != null) put("name", JsonPrimitive(name))
            if (clearUpi) put("upiVpa", JsonNull) else if (upiVpa != null) put("upiVpa", JsonPrimitive(upiVpa))
            if (upiVisible != null) put("upiVisible", JsonPrimitive(upiVisible))
        }
        return call(HttpMethod.Patch, "/me", body, JsonObject.serializer(), MeView.serializer())
    }

    suspend fun friends(): List<FriendView> = get("/friends", ListSerializer(FriendView.serializer()))
    suspend fun removeFriend(userId: String) = callUnit(HttpMethod.Delete, "/friends/${seg(userId)}")

    // ---- groups ------------------------------------------------------------------------------------

    suspend fun createGroup(req: CreateGroupRequest): GroupView = call(HttpMethod.Post, "/groups", req, CreateGroupRequest.serializer(), GroupView.serializer())
    suspend fun groups(): List<GroupSummaryView> = get("/groups", ListSerializer(GroupSummaryView.serializer()))
    suspend fun group(groupId: String): GroupView = get("/groups/${seg(groupId)}", GroupView.serializer())
    suspend fun updateGroup(groupId: String, req: UpdateGroupRequest): GroupView = call(HttpMethod.Patch, "/groups/${seg(groupId)}", req, UpdateGroupRequest.serializer(), GroupView.serializer())
    suspend fun deleteGroup(groupId: String) = callUnit(HttpMethod.Delete, "/groups/${seg(groupId)}")
    suspend fun addMember(groupId: String, req: AddMemberRequest): MemberView = call(HttpMethod.Post, "/groups/${seg(groupId)}/members", req, AddMemberRequest.serializer(), MemberView.serializer())
    suspend fun removeMember(groupId: String, memberId: String) = callUnit(HttpMethod.Delete, "/groups/${seg(groupId)}/members/${seg(memberId)}")
    suspend fun balances(groupId: String): BalancesView = get("/groups/${seg(groupId)}/balances", BalancesView.serializer())

    // ---- expenses ----------------------------------------------------------------------------------

    suspend fun createExpense(groupId: String, req: CreateExpenseRequest): ExpenseView {
        SharingPrivacy.check(req)
        return call(HttpMethod.Post, "/groups/${seg(groupId)}/expenses", req, CreateExpenseRequest.serializer(), ExpenseView.serializer())
    }

    suspend fun expenses(groupId: String, limit: Int? = null, offset: Int? = null, includeDeleted: Boolean = false, updatedSince: String? = null): List<ExpenseView> =
        get("/groups/${seg(groupId)}/expenses", ListSerializer(ExpenseView.serializer())) {
            limit?.let { parameter("limit", it) }
            offset?.let { parameter("offset", it) }
            if (includeDeleted) parameter("includeDeleted", true)
            updatedSince?.let { parameter("updatedSince", it) }
        }

    suspend fun expense(groupId: String, id: String): ExpenseView = get("/groups/${seg(groupId)}/expenses/${seg(id)}", ExpenseView.serializer())

    suspend fun updateExpense(groupId: String, id: String, req: UpdateExpenseRequest): ExpenseView {
        req.description?.let { SharingPrivacy.checkText(it) }
        return call(HttpMethod.Patch, "/groups/${seg(groupId)}/expenses/${seg(id)}", req, UpdateExpenseRequest.serializer(), ExpenseView.serializer())
    }

    suspend fun deleteExpense(groupId: String, id: String, version: Int? = null) =
        callUnit(HttpMethod.Delete, "/groups/${seg(groupId)}/expenses/${seg(id)}") { version?.let { parameter("version", it) } }

    suspend fun restoreExpense(groupId: String, id: String): ExpenseView =
        call(HttpMethod.Post, "/groups/${seg(groupId)}/expenses/${seg(id)}/restore", null, JsonObject.serializer(), ExpenseView.serializer())

    suspend fun expenseHistory(groupId: String, id: String): List<AuditEntryView> =
        get("/groups/${seg(groupId)}/expenses/${seg(id)}/history", ListSerializer(AuditEntryView.serializer()))

    suspend fun addComment(groupId: String, expenseId: String, req: CreateCommentRequest): CommentView {
        SharingPrivacy.checkText(req.body)
        return call(HttpMethod.Post, "/groups/${seg(groupId)}/expenses/${seg(expenseId)}/comments", req, CreateCommentRequest.serializer(), CommentView.serializer())
    }

    // ---- settling ----------------------------------------------------------------------------------

    /** The `upi://pay` link for what you owe [toMemberId]; open it with the payer's own UPI app. */
    suspend fun settleUpLink(groupId: String, toMemberId: String, amountPaise: Long? = null, note: String? = null): SettleUpLinkView =
        get("/groups/${seg(groupId)}/settle-up", SettleUpLinkView.serializer()) {
            parameter("toMemberId", toMemberId)
            amountPaise?.let { parameter("amountPaise", it) }
            note?.let { SharingPrivacy.checkText(it); parameter("note", it) }
        }

    suspend fun createSettlement(groupId: String, req: CreateSettlementRequest): SettlementView {
        req.note?.let { SharingPrivacy.checkText(it) }
        return call(HttpMethod.Post, "/groups/${seg(groupId)}/settlements", req, CreateSettlementRequest.serializer(), SettlementView.serializer())
    }

    suspend fun settlements(groupId: String): List<SettlementView> = get("/groups/${seg(groupId)}/settlements", ListSerializer(SettlementView.serializer()))

    /** One page of settlement changes after [changedAfter] (oldest change first, deleted rows included). */
    suspend fun settlementsChangedAfter(groupId: String, changedAfter: Long, limit: Int = SYNC_PAGE): List<SettlementView> =
        get("/groups/${seg(groupId)}/settlements", ListSerializer(SettlementView.serializer())) {
            parameter("changedAfter", changedAfter); parameter("limit", limit)
        }

    /** One page of expense changes after [changedAfter] (oldest change first, deleted rows included). */
    suspend fun expensesChangedAfter(groupId: String, changedAfter: Long, limit: Int = SYNC_PAGE): List<ExpenseView> =
        get("/groups/${seg(groupId)}/expenses", ListSerializer(ExpenseView.serializer())) {
            parameter("changedAfter", changedAfter); parameter("limit", limit)
        }

    /**
     * Brings [cache] up to date with the group's expenses and settlements: only the changes after its
     * cursors (the largest changeSeq seen), page by page, so a group with hundreds of rows is read in
     * full once and then only what changed. Deleted rows leave the cache.
     */
    suspend fun sync(groupId: String, cache: GroupSyncCache = GroupSyncCache()): GroupSyncCache {
        var c = cache
        while (true) {
            val page = expensesChangedAfter(groupId, c.expenseSeq)
            c = c.withExpenses(page)
            if (page.size < SYNC_PAGE) break
        }
        while (true) {
            val page = settlementsChangedAfter(groupId, c.settlementSeq)
            c = c.withSettlements(page)
            if (page.size < SYNC_PAGE) break
        }
        return c
    }
    suspend fun deleteSettlement(groupId: String, id: String, version: Int? = null) =
        callUnit(HttpMethod.Delete, "/groups/${seg(groupId)}/settlements/${seg(id)}") { version?.let { parameter("version", it) } }

    // ---- invites, activity, devices ----------------------------------------------------------------

    suspend fun createInvite(req: CreateInviteRequest): InviteCreatedView = call(HttpMethod.Post, "/invites", req, CreateInviteRequest.serializer(), InviteCreatedView.serializer())
    suspend fun previewInvite(token: String): InvitePreviewView = decode(send(HttpMethod.Get, "/invites/${seg(token)}", null, JsonObject.serializer(), auth = false), InvitePreviewView.serializer())
    suspend fun acceptInvite(token: String): InviteAcceptedView = call(HttpMethod.Post, "/invites/${seg(token)}/accept", null, JsonObject.serializer(), InviteAcceptedView.serializer())
    suspend fun revokeInvite(inviteId: String) = callUnit(HttpMethod.Delete, "/invites/by-id/${seg(inviteId)}")

    suspend fun activity(groupId: String? = null, before: Long? = null, limit: Int? = null): List<ActivityItemView> =
        get("/activity", ListSerializer(ActivityItemView.serializer())) {
            groupId?.let { parameter("groupId", it) }
            before?.let { parameter("before", it) }
            limit?.let { parameter("limit", it) }
        }

    suspend fun registerDevice(token: String, platform: String = "android") =
        callUnit(HttpMethod.Post, "/devices", RegisterDeviceRequest(token, platform), RegisterDeviceRequest.serializer())

    // ---- plumbing ----------------------------------------------------------------------------------

    private suspend fun <R> get(path: String, out: KSerializer<R>, block: HttpRequestBuilder.() -> Unit = {}): R =
        call(HttpMethod.Get, path, null, JsonObject.serializer(), out, block)

    private suspend fun <B, R> call(method: HttpMethod, path: String, body: B?, bodySer: KSerializer<B>, out: KSerializer<R>, block: HttpRequestBuilder.() -> Unit = {}): R =
        decode(authed(method, path, body, bodySer, block), out)

    private suspend fun callUnit(method: HttpMethod, path: String, block: HttpRequestBuilder.() -> Unit = {}) {
        ensureOk(authed(method, path, null, JsonObject.serializer(), block))
    }

    private suspend fun <B> callUnit(method: HttpMethod, path: String, body: B, bodySer: KSerializer<B>) {
        ensureOk(authed(method, path, body, bodySer))
    }

    /** Raw authorised call for the outbox: returns the response, refreshing once on 401. */
    internal suspend fun raw(method: HttpMethod, path: String, body: JsonElement?): HttpResponse =
        authed(method, path, body, JsonElement.serializer())

    private suspend fun <B> authed(method: HttpMethod, path: String, body: B?, bodySer: KSerializer<B>, block: HttpRequestBuilder.() -> Unit = {}): HttpResponse {
        val first = send(method, path, body, bodySer, auth = true, token = accessToken(), block = block)
        if (first.status.value != 401) return first
        return send(method, path, body, bodySer, auth = true, token = accessToken(forceRefresh = true), block = block)
    }

    private suspend fun <B> send(
        method: HttpMethod,
        path: String,
        body: B?,
        bodySer: KSerializer<B>,
        auth: Boolean,
        token: String? = null,
        block: HttpRequestBuilder.() -> Unit = {},
    ): HttpResponse = http.request(base + path) {
        this.method = method
        if (auth && token != null) header(HttpHeaders.Authorization, "Bearer $token")
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(SharingJson.encodeToString(bodySer, body))
        }
        block()
    }

    private suspend fun <R> decode(r: HttpResponse, out: KSerializer<R>): R {
        ensureOk(r)
        return SharingJson.decodeFromString(out, r.bodyAsText())
    }

    private suspend fun ensureOk(r: HttpResponse) {
        if (r.status.isSuccess()) return
        if (r.status.value == 401) {
            // A 401 that survived a refresh: the session is gone.
            tokens.clear()
            throw SignInRequiredException()
        }
        throw apiError(r)
    }

    companion object {
        /** Rows per sync page (the server's maximum). */
        const val SYNC_PAGE = 200

        val SharingJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true; isLenient = false }

        internal suspend fun apiError(r: HttpResponse): SharingApiException {
            val text = try { r.bodyAsText() } catch (e: CancellationException) { throw e } catch (e: Exception) { "" }
            val body = runCatching { SharingJson.decodeFromString(ApiErrorBody.serializer(), text) }.getOrNull()
            return SharingApiException(r.status.value, body?.code ?: "http_${r.status.value}", body?.message ?: r.status.description, body?.details)
        }

        private fun seg(s: String) = s.encodeURLPathPart()
    }
}

/** A group's live expenses and settlements as the phone last synced them, with the two cursors. */
data class GroupSyncCache(
    val expenses: Map<String, ExpenseView> = emptyMap(),
    val settlements: Map<String, SettlementView> = emptyMap(),
    val expenseSeq: Long = 0,
    val settlementSeq: Long = 0,
) {
    fun withExpenses(changes: List<ExpenseView>): GroupSyncCache {
        if (changes.isEmpty()) return this
        val m = expenses.toMutableMap()
        for (e in changes) if (e.deletedAt != null) m.remove(e.id) else m[e.id] = e
        return copy(expenses = m, expenseSeq = maxOf(expenseSeq, changes.maxOf { it.changeSeq }))
    }

    fun withSettlements(changes: List<SettlementView>): GroupSyncCache {
        if (changes.isEmpty()) return this
        val m = settlements.toMutableMap()
        for (s in changes) if (s.deletedAt != null) m.remove(s.id) else m[s.id] = s
        return copy(settlements = m, settlementSeq = maxOf(settlementSeq, changes.maxOf { it.changeSeq }))
    }
}
