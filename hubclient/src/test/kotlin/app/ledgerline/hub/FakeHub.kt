package app.ledgerline.hub

import app.ledgerline.hub.protocol.B64
import app.ledgerline.hub.protocol.HmacSha256
import app.ledgerline.hub.protocol.KeySchedule
import app.ledgerline.hub.protocol.P256
import app.ledgerline.hub.protocol.Revoke
import app.ledgerline.hub.protocol.SecureChannel
import app.ledgerline.hub.protocol.Wire
import app.ledgerline.hub.protocol.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A Wristline hub with a Ledgerline worker behind it, written from PROTOCOL.md 2/2a/2b/4c/4d and
 * worker-api.md, over a real WebSocket (OkHttp MockWebServer). Test code, not the real hub.
 */
class FakeHub {
    val bridgeId = "c0ffee42"
    val name = "Asha's MacBook (synthetic)"
    private val server = MockWebServer()
    private val random = SecureRandom()

    /** 22 base64url chars, as `wristline pair --app ledgerline` puts in its QR. */
    @Volatile var qrSecret: String? = "AbCdEfGhIjKlMnOpQrStUv"
    @Volatile var pairApp = "ledgerline"
    /** What hub.hello answers: null = welcome, otherwise this error code. */
    @Volatile var helloError: String? = null
    /** Treat connections as relayed (the app is LAN-only, so they get policy_lan_only). */
    @Volatile var relayed = false
    @Volatile var agentState = "connected_lan"
    /** The reply to `capture.read` (without its id); null = no answer. */
    /** The hub's Deepgram services answer (false: no key on the Mac). */
    @Volatile var voice = true
    @Volatile var ttsError: String? = null
    @Volatile var readAnswer: JsonObject? = null
    @Volatile var answerAsks = true
    @Volatile var off = false
    val replica = FakeReplica()
    val devices = ConcurrentHashMap<String, Pair<ByteArray, String>>() // id -> (secret, app)
    val received = CopyOnWriteArrayList<JsonObject>()
    val connections = CopyOnWriteArrayList<Conn>()
    val revoked = CopyOnWriteArrayList<String>()
    val whatIfResults = CopyOnWriteArrayList<JsonObject>()
    val insights = CopyOnWriteArrayList<JsonObject>()

    val host: String get() = server.hostName
    val port: Int get() = server.port
    fun qrText(exp: Long = System.currentTimeMillis() / 1000 + 300) =
        "wristline://pair?v=1&id=$bridgeId&addr=$host:$port&s=$qrSecret&exp=$exp"

    fun start() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().webSocketUpgrade(Conn().also { connections += it }).build()
        }
        server.start()
    }

    fun close() = server.close()

    fun live(): Conn? = connections.lastOrNull { it.channel != null && it.open && it.welcomed }

    fun awaitLive(timeoutMs: Long = 5_000): Conn {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            live()?.let { return it }
            Thread.sleep(10)
        }
        error("no welcomed connection within $timeoutMs ms")
    }

    fun receivedTypes() = received.map { it.str("t") }

    inner class Conn : WebSocketListener() {
        lateinit var ws: WebSocket
        @Volatile var open = false
        @Volatile var channel: SecureChannel? = null
        @Volatile var welcomed = false
        private var mode = ""
        private var devicePub = ByteArray(0)
        private var deviceNonce = ByteArray(0)
        private var deviceId: String? = null
        private val kp = P256.generateKeyPair(random)
        private val pub = P256.rawPublic(kp.public)
        private val nonce = ByteArray(16).also(random::nextBytes)
        private val lock = Any()

        override fun onOpen(webSocket: WebSocket, response: Response) { ws = webSocket; open = true }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { open = false }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { open = false; webSocket.close(1000, null) }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { open = false }

        override fun onMessage(webSocket: WebSocket, text: String) {
            ws = webSocket
            val o = Wire.parseObject(text)
            when (o.str("t")) {
                "hello" -> {
                    mode = o.str("mode")!!
                    devicePub = B64.decode(o.str("pub")!!)
                    deviceNonce = B64.decode(o.str("nonce")!!)
                    if (mode == "pair" && (qrSecret == null || relayed)) return fail("not_pairing")
                    if (mode == "auth") {
                        deviceId = o.str("deviceId")
                        if (devices[deviceId] == null) return fail("bad_device")
                    }
                    ws.send(Wire.encode(buildJsonObject {
                        put("t", "hello"); put("v", 1); put("bridgeId", bridgeId); put("name", name)
                        put("pub", B64.encode(pub)); put("nonce", B64.encode(nonce))
                    }))
                }
                "revoke" -> {
                    val id = o.str("deviceId")!!
                    val secret = devices[id]?.first
                    val ok = secret == null || HmacSha256.equalsConstantTime(Revoke.token(secret, id), B64.decode(o.str("token")!!))
                    if (!ok) return fail("bad_token")
                    devices.remove(id); revoked += id
                    ws.send(Wire.encode(buildJsonObject { put("t", "revoked"); put("deviceId", id) }))
                    ws.close(1000, "revoked")
                }
                "confirm" -> {
                    val mac = B64.decode(o.str("mac")!!)
                    if (mode == "auth") finishConfirm(devices[deviceId]!!.first, mac, "bad_device")
                    else finishConfirm(qrSecret!!.toByteArray(Charsets.US_ASCII), mac, "bad_code")
                }
            }
        }

        private fun finishConfirm(secret: ByteArray, mac: ByteArray, errorCode: String) {
            val z = P256.ecdh(kp.private, devicePub)
            val t = KeySchedule.transcript(devicePub, pub, deviceNonce, nonce)
            val keys = KeySchedule.derive(z, t, secret)
            if (!HmacSha256.equalsConstantTime(mac, KeySchedule.confirmMac(keys.confirmWatch, t))) return fail(errorCode)
            ws.send(Wire.encode(buildJsonObject { put("t", "confirm"); put("mac", B64.encode(KeySchedule.confirmMac(keys.confirmBridge, t))) }))
            channel = SecureChannel.forBridge(keys)
            if (mode == "auth" && relayed) {
                // PROTOCOL.md 4d: a relayed connection of a LAN-only app is refused right after auth.
                send(buildJsonObject { put("t", "error"); put("code", "policy_lan_only"); put("message", "Ledgerline is LAN only") })
                ws.close(1000, "lan only"); return
            }
            if (mode == "pair") {
                val id = UUID.randomUUID().toString()
                val s = ByteArray(32).also(random::nextBytes)
                devices[id] = s to pairApp
                deviceId = id
                qrSecret = null // one-time
                send(buildJsonObject { put("t", "paired"); put("deviceId", id); put("deviceSecret", B64.encode(s)); put("bridgeId", bridgeId); put("name", name) })
            }
        }

        private fun fail(code: String) {
            ws.send(Wire.encode(buildJsonObject { put("t", "error"); put("code", code); put("message", code) }))
            ws.close(1008, code)
        }

        fun send(obj: JsonObject) = synchronized(lock) { ws.send(channel!!.seal(Wire.encode(obj).toByteArray()).toByteString()) }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val o = Wire.parseObject(String(channel!!.open(bytes.toByteArray())))
            received += o
            val id = o.str("id")
            val t = o.str("t")
            when {
                t == "ping" -> send(buildJsonObject { put("t", "pong"); put("id", id) })
                t == "device.unpair" -> {
                    deviceId?.let { devices.remove(it) }
                    send(buildJsonObject { put("t", "device.unpaired"); put("id", id); put("ok", true) })
                    ws.close(1000, "unpaired")
                }
                t == "hub.hello" -> hubHello(o, id)
                !welcomed -> send(buildJsonObject { put("t", "error"); put("code", "hello_required"); put("id", id); put("message", "send hub.hello first") })
                else -> worker(o, t ?: "", id)
            }
        }

        private fun hubHello(o: JsonObject, id: String?) {
            val app = devices[deviceId]?.second ?: "wristline"
            val apps = o["apps"]!!.jsonObject
            if (app !in apps) {
                devices.remove(deviceId)
                send(buildJsonObject { put("t", "error"); put("code", "wrong_app"); put("id", id); put("message", "paired for $app") })
                ws.close(1000, "wrong app"); return
            }
            helloError?.let { code ->
                send(buildJsonObject { put("t", "error"); put("code", code); put("id", id); put("app", app); put("message", code) })
                if (code == "version_mismatch") ws.close(1000, code)
                return
            }
            welcomed = true
            send(buildJsonObject {
                put("t", "hub.welcome"); put("id", id); put("app", app); put("proto", 1)
                put("hub", buildJsonObject { put("version", 1); put("features", buildJsonArray { add(JsonPrimitive("negotiation")) }) })
                put("features", JsonArray(emptyList()))
                put("scopes", buildJsonArray { listOf("ledger.sync", "ledger.ask", "insights.read", "plan.rpc", "voice.stt", "capture.read").forEach { add(JsonPrimitive(it)) } })
                put("policy", buildJsonObject { put("routes", buildJsonArray { add(JsonPrimitive("lan")) }) })
            })
            // What the worker sends on app.connected (worker-api.md "greet").
            pushState()
            send(buildJsonObject { put("t", "ledger.sync.state"); put("haveSeq", replica.haveSeq); put("schema", 1) })
            if (insights.isNotEmpty()) send(buildJsonObject { put("t", "insights.push"); put("cards", JsonArray(insights.toList())) })
        }

        fun pushState(state: String = agentState, until: Long? = null) = send(buildJsonObject {
            put("t", "agent.state"); put("state", state); put("queue", 0); if (state == "connected_lan") { put("phone", "On home Wi-Fi"); put("watch", "•") }
            put("epoch", 1); put("asOf", System.currentTimeMillis()); if (until != null) { put("until", until); put("untilLabel", "4:30 PM") }
        })

        private fun worker(o: JsonObject, t: String, id: String?) {
            if (off && t != "ledger.forget" && !(t == "ledger.sync.begin" && o["enable"] != null)) {
                if (t == "ledger.ask") send(buildJsonObject { put("t", "ledger.ask.failed"); put("id", id); put("code", "off") })
                else send(buildJsonObject { put("t", "error"); put("code", "off"); put("type", t); put("id", id) })
                return
            }
            when (t) {
                "ledger.sync.begin" -> { if (o["enable"] != null) off = false; send(replica.handle(o).withId(id)) }
                "ledger.ops", "ledger.sync.end" -> send(replica.handle(o))
                "ledger.ask" -> ask(o, id!!)
                "ledger.ask.cancel" -> send(buildJsonObject { put("t", "ledger.ask.failed"); put("id", id); put("code", "cancelled") })
                "plan.whatIf.result" -> whatIfResults += o
                "insights.list" -> send(buildJsonObject { put("t", "insights.list.result"); put("id", id); put("cards", JsonArray(insights.toList())) })
                "insights.ack" -> Unit
                "stt.start" -> send(buildJsonObject { put("t", "ack"); put("id", id); put("ok", voice) })
                "stt.audio" -> send(buildJsonObject { put("t", "stt.result"); put("streamId", o.str("streamId")); put("text", "how much"); put("isFinal", false) })
                "stt.stop" -> {
                    send(buildJsonObject { put("t", "stt.result"); put("streamId", o.str("streamId")); put("text", "how much on food"); put("isFinal", true) })
                    send(buildJsonObject { put("t", "stt.end"); put("streamId", o.str("streamId")) })
                }
                "tts.start" -> {
                    send(buildJsonObject { put("t", "ack"); put("id", id); put("ok", voice); if (!voice) put("error", "No Deepgram key") })
                    if (voice) {
                        for (n in 1..2) send(buildJsonObject { put("t", "tts.audio"); put("streamId", o.str("streamId")); put("sampleRate", 24_000); put("data", B64.encode(ByteArray(4) { n.toByte() })) })
                        send(buildJsonObject { put("t", "tts.end"); put("streamId", o.str("streamId")); ttsError?.let { put("error", it) } })
                    }
                }
                "capture.read" -> readAnswer?.let { send(JsonObject(it + ("id" to JsonPrimitive(id)))) }
                "agent.log.page" -> send(buildJsonObject {
                    put("t", "agent.log"); put("id", id); put("next", kotlinx.serialization.json.JsonNull)
                    put("entries", buildJsonArray { add(buildJsonObject { put("ts", 1); put("kind", "ask"); put("device", "phone"); put("text", "how much on food") }) })
                })
                "ledger.forget" -> {
                    off = true; replica.wipe()
                    send(buildJsonObject { put("t", "ledger.forgotten"); put("id", id); put("files", 7); put("bytes", 40960); put("keychainItems", 2); put("at", 1766900000000) })
                }
            }
        }

        private fun ask(o: JsonObject, id: String) {
            if (!answerAsks) return
            send(buildJsonObject { put("t", "ledger.ask.queued"); put("id", id); put("position", 0); put("etaMs", 4000) })
            send(buildJsonObject { put("t", "ledger.answer.progress"); put("id", id); put("stage", "thinking") })
            val text = o.str("text") ?: ""
            if (text.contains("glasses")) {
                // The worker asks the phone's planner before answering a what-if.
                send(buildJsonObject { put("t", "plan.whatIf.request"); put("id", "wi-1"); put("amountPaise", 3_000_000) })
            }
            send(buildJsonObject {
                put("t", "ledger.answer"); put("id", id); put("speech", "You spent 2,340 rupees on food this week.")
                put("display", buildJsonObject {
                    put("title", "Food this week"); put("lines", buildJsonArray { add(JsonPrimitive("₹2,340 across 9 orders")) })
                    put("numbers", buildJsonArray { add(buildJsonObject { put("label", "Food"); put("paise", 234_000); put("source", "r1") }) })
                })
                put("followUp", "Want a weekly food budget?"); put("sources", JsonArray(emptyList())); put("proposals", JsonArray(emptyList()))
                put("unverified", false); put("durationMs", 3100); put("asOf", 1766900000000); put("basedOnSeq", replica.haveSeq)
                put("from", o.str("from")); put("mode", o.str("mode"))
            })
        }
    }

    private fun JsonObject.withId(id: String?): JsonObject = JsonObject(this + ("id" to JsonPrimitive(id)))
}
