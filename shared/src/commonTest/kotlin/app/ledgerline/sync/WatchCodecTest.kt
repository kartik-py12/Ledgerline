package app.ledgerline.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WatchCodecTest {
    private val now = 1_797_000_000_000L

    private val today = TodayDto(
        date = "2026-12-20", safeToSpend = 60_000, spent = 18_000, left = 42_000, saveToday = 10_000,
        savedToday = 5_000, streak = 6, smallWin = "No spending yesterday.",
        captureState = CaptureDto(WatchCaptureMode.PAUSED, now + 3_600_000),
        macState = MacDto(HubState.USAGE_LIMITED, until = now + 7_200_000, queue = 2, lastInsightAt = now - 60_000),
        daysLeft = 12, nextIncome = "Stipend on 1 Jan", needsReview = 3, asOf = now,
    )

    private fun txn(i: Int) = TxnDto(
        id = "txn_$i", direction = if (i % 4 == 0) WatchDirection.CREDIT else WatchDirection.DEBIT, amount = 1_000L * i,
        counterparty = "Chai Wala $i", category = "cat_food", categoryName = "Food & drinks", emoji = "🍜",
        account = "Slice", time = now - i * 60_000L, status = WatchTxnStatus.CONFIRMED, needsReview = i == 2,
    )

    private val recent = RecentDto(items = (1..10).map(::txn), asOf = now)
    private val goals = GoalsDto(
        goals = listOf(GoalDto("g1", "Laptop", "💻", 80_000_00, 20_000_00, 25, "2027-05-01", 50_000, "Stop borrowing one")),
        wishes = listOf(WishDto("w1", "Earbuds", 3_499_00, 4, WatchLane.PLAN, "Set aside ₹120 a day", 12_000, "2027-01-20", "g1")),
        asOf = now,
    )
    private val insights = InsightsDto(cards = listOf(InsightDto("ins_1", "digest", "Yesterday", "₹180 under your usual", "You spent less.", now, now, false)), asOf = now)

    private inline fun <reified T> roundTrip(value: T, ser: kotlinx.serialization.KSerializer<T>) {
        val bytes = WatchCodec.encode(ser, value)
        assertEquals(value, WatchCodec.decode(ser, bytes))
    }

    @Test
    fun everyDtoRoundTrips() {
        roundTrip(today, TodayDto.serializer())
        roundTrip(recent, RecentDto.serializer())
        roundTrip(goals, GoalsDto.serializer())
        roundTrip(insights, InsightsDto.serializer())
        roundTrip(QuickAddRequest(clientId = "c1", amount = 25_000, category = "cat_food", account = "acc_slice", note = "chai", createdAt = now), QuickAddRequest.serializer())
        roundTrip(QuickAddReply(clientId = "c1", status = QuickAddStatus.SAVED, txnId = "txn_9"), QuickAddReply.serializer())
        roundTrip(CapturePauseRequest(requestId = "r1", untilResumed = true), CapturePauseRequest.serializer())
        roundTrip(CaptureResumeRequest(requestId = "r2"), CaptureResumeRequest.serializer())
        roundTrip(CaptureReply(requestId = "r1", captureState = CaptureDto(WatchCaptureMode.ON)), CaptureReply.serializer())
        roundTrip(AffordRequest(requestId = "a1", item = "Earbuds", price = 3_499_00, wishId = "w1"), AffordRequest.serializer())
        roundTrip(AffordReply(requestId = "a1", item = "Earbuds", price = 3_499_00, lane = WatchLane.BUY_NOW, reason = "Fits.", safeBefore = 600_00, safeAfter = 400_00, asOf = now), AffordReply.serializer())
        roundTrip(AskRequest(requestId = "q1", text = "how much on food this week", createdAt = now), AskRequest.serializer())
        roundTrip(AskCancel(requestId = "q1"), AskCancel.serializer())
        roundTrip(AskReply(requestId = "q1", status = AskStatus.ANSWER, speech = "About ₹1,200.", title = "Food this week", lines = listOf("₹1,200 so far")), AskReply.serializer())
        roundTrip(AskReply(requestId = "q1", status = AskStatus.FAILED, failure = AskFailure.USAGE_LIMITED, until = now), AskReply.serializer())
    }

    @Test
    fun versionIsAlwaysWrittenAndNullsAreNot() {
        val obj = WatchCodec.json.parseToJsonElement(WatchCodec.encode(TodayDto.serializer(), TodayDto(asOf = now)).decodeToString()).jsonObject
        assertEquals(WatchSchema.VERSION, obj["v"]!!.jsonPrimitive.int)
        assertFalse("smallWin" in obj, "null fields are omitted")
        assertFalse("nextIncome" in obj)
        assertEquals(1, WatchCodec.versionOf(WatchCodec.encode(RecentDto.serializer(), recent)))
    }

    @Test
    fun wireNamesMatchTheContract() {
        val obj = WatchCodec.json.parseToJsonElement(WatchCodec.encode(TodayDto.serializer(), today).decodeToString()).jsonObject
        for (k in listOf("v", "safeToSpend", "spent", "left", "saveToday", "savedToday", "streak", "smallWin", "captureState", "macState", "asOf")) {
            assertTrue(k in obj, "missing $k")
        }
        assertEquals("paused", obj["captureState"]!!.jsonObject["mode"]!!.jsonPrimitive.content)
        assertEquals("usage_limited", obj["macState"]!!.jsonObject["state"]!!.jsonPrimitive.content)
        val t = WatchCodec.json.parseToJsonElement(WatchCodec.encode(TxnDto.serializer(), txn(4)).decodeToString()).jsonObject
        assertEquals("credit", t["direction"]!!.jsonPrimitive.content)
        assertEquals("confirmed", t["status"]!!.jsonPrimitive.content)
    }

    // ---- backward and forward compatibility ----------------------------------------------------

    /** What a v1 watch built before later fields existed would have compiled in. */
    @Serializable
    private data class OldToday(val v: Int = 1, val safeToSpend: Long = 0, val spent: Long = 0, val left: Long = 0, val asOf: Long = 0)

    @Test
    fun oldWatchIgnoresNewFields() {
        val newer = WatchCodec.json.parseToJsonElement(WatchCodec.encode(TodayDto.serializer(), today).decodeToString()).jsonObject
        val withFuture = JsonObject(newer + mapOf("v" to JsonPrimitive(2), "goalsMood" to JsonPrimitive("sunny"), "macState" to JsonObject(mapOf("state" to JsonPrimitive("on_the_moon"), "relayRegion" to JsonPrimitive("in")))))
        val bytes = withFuture.toString().encodeToByteArray()
        val old = WatchCodec.decode(OldToday.serializer(), bytes)
        assertEquals(OldToday(2, 60_000, 18_000, 42_000, now), old)
        // The current watch reads the same future payload too: unknown enum value falls back to UNKNOWN.
        val cur = WatchCodec.decode(TodayDto.serializer(), bytes)
        assertEquals(HubState.UNKNOWN, cur.macState.state)
        assertEquals(42_000, cur.left)
        assertEquals(6, cur.streak)
    }

    @Test
    fun newWatchReadsOldPayloadsWithDefaults() {
        val oldBytes = WatchCodec.encode(OldToday.serializer(), OldToday(1, 500_00, 100_00, 400_00, now))
        val cur = WatchCodec.decode(TodayDto.serializer(), oldBytes)
        assertEquals(400_00, cur.left)
        assertEquals(0, cur.streak)
        assertEquals(WatchCaptureMode.UNKNOWN, cur.captureState.mode)
        assertEquals(HubState.UNKNOWN, cur.macState.state)
        assertNull(cur.smallWin)
    }

    @Test
    fun unknownEnumsInsideListsFallBackPerRow() {
        val json = """{"v":1,"items":[{"id":"a","direction":"sideways","amount":100,"status":"teleported","time":5},{"id":"b","direction":"debit","amount":200,"status":"pending","time":4}],"asOf":9}"""
        val dto = WatchCodec.decode(RecentDto.serializer(), json.encodeToByteArray())
        assertEquals(WatchDirection.UNKNOWN, dto.items[0].direction)
        assertEquals(WatchTxnStatus.UNKNOWN, dto.items[0].status)
        assertEquals(WatchTxnStatus.PENDING, dto.items[1].status)
    }

    @Test
    fun unknownAskStatusAndFailureDoNotCrash() {
        val json = """{"v":3,"requestId":"q","status":"pondering","failure":"cosmic_rays","speech":"hi","newThing":[1,2]}"""
        val r = WatchCodec.decode(AskReply.serializer(), json.encodeToByteArray())
        assertEquals(AskStatus.UNKNOWN, r.status)
        assertEquals(AskFailure.UNKNOWN, r.failure)
        assertEquals("hi", r.speech)
    }

    @Test
    fun nullForNonNullableFieldTakesDefault() {
        val r = WatchCodec.decode(QuickAddReply.serializer(), """{"clientId":"c","status":null}""".encodeToByteArray())
        assertEquals(QuickAddStatus.UNKNOWN, r.status)
    }

    @Test
    fun malformedInputDecodesToNull() {
        assertNull(WatchCodec.decodeOrNull(TodayDto.serializer(), "{not json".encodeToByteArray()))
        assertNull(WatchCodec.decodeOrNull(TodayDto.serializer(), ByteArray(0)))
        assertNull(WatchCodec.decodeOrNull(TodayDto.serializer(), null))
        assertNull(WatchCodec.decodeOrNull(TodayDto.serializer(), """{"left":"lots"}""".encodeToByteArray()))
        assertEquals(0, WatchCodec.versionOf("garbage".encodeToByteArray()))
        assertNotNull(WatchCodec.decodeOrNull(TodayDto.serializer(), "{}".encodeToByteArray()))
    }

    // ---- size limits ---------------------------------------------------------------------------

    @Test
    fun realisticPayloadsAreFarUnderTheLimits() {
        assertTrue(WatchCodec.encodeToday(today).size < 1_024)
        assertTrue(WatchCodec.encodeRecent(recent).size < 4_096)
        assertTrue(WatchCodec.encodeGoals(goals).size < 2_048)
        assertTrue(WatchCodec.encodeInsights(insights).size <= WatchPaths.INSIGHTS_BUDGET_BYTES)
    }

    @Test
    fun recentIsCappedAtTenNewestFirstKept() {
        val many = RecentDto(items = (1..40).map(::txn), asOf = now)
        val dto = WatchCodec.decode(RecentDto.serializer(), WatchCodec.encodeRecent(many))
        assertEquals(10, dto.items.size)
        assertEquals("txn_1", dto.items.first().id)
    }

    @Test
    fun hugeRecentRowsAreTrimmedUnderOneHundredKb() {
        val fat = RecentDto(items = (1..10).map { txn(it).copy(counterparty = "x".repeat(20_000)) }, asOf = now)
        val bytes = WatchCodec.encodeRecent(fat)
        assertTrue(bytes.size <= WatchPaths.DATA_ITEM_LIMIT_BYTES)
        val dto = WatchCodec.decode(RecentDto.serializer(), bytes)
        assertTrue(dto.items.size in 1..5, "kept ${dto.items.size}")
        assertEquals("txn_1", dto.items.first().id, "trims the oldest first")
    }

    @Test
    fun insightsKeepFreshNewestFiveWithinEightKb() {
        val cards = (1..12).map { i -> InsightDto("ins_$i", "tip", "Tip $i", "b".repeat(1_500), null, now + i, now, stale = i % 3 == 0) }
        val bytes = WatchCodec.encodeInsights(InsightsDto(cards = cards, asOf = now))
        assertTrue(bytes.size <= WatchPaths.INSIGHTS_BUDGET_BYTES)
        val dto = WatchCodec.decode(InsightsDto.serializer(), bytes)
        assertTrue(dto.cards.size in 1..5)
        assertTrue(dto.cards.none { it.stale }, "fresh cards win over stale ones")
        assertEquals("ins_11", dto.cards.first().id, "newest fresh first")
    }

    @Test
    fun goalsDropWishesBeforeGoals() {
        val fat = goals.copy(wishes = (1..8).map { WishDto("w$it", "Thing $it", 100, reason = "r".repeat(30_000)) })
        val dto = WatchCodec.decode(GoalsDto.serializer(), WatchCodec.encodeGoals(fat))
        assertEquals(1, dto.goals.size)
        assertTrue(dto.wishes.size <= 3)
    }

    @Test
    fun todayDropsFreeTextWhenOversized() {
        val fat = today.copy(smallWin = "w".repeat(200_000))
        val dto = WatchCodec.decode(TodayDto.serializer(), WatchCodec.encodeToday(fat))
        assertNull(dto.smallWin)
        assertEquals(42_000, dto.left)
    }

    @Test
    fun unshrinkablePayloadThrows() {
        val e = assertFailsWith<PayloadTooLargeException> {
            WatchCodec.encodeWithin("/x", AskRequest.serializer(), AskRequest(text = "a".repeat(300)), 100) { null }
        }
        assertEquals("/x", e.path)
        assertFailsWith<PayloadTooLargeException> {
            WatchCodec.encodeMessage(WatchPaths.ASK, AskRequest.serializer(), AskRequest(text = "a".repeat(WatchPaths.MESSAGE_LIMIT_BYTES)))
        }
    }

    @Test
    fun replyPaths() {
        assertEquals("/ledgerline/quick-add/reply", WatchPaths.replyPathFor(WatchPaths.QUICK_ADD))
        assertEquals(WatchPaths.CAPTURE_REPLY, WatchPaths.replyPathFor(WatchPaths.CAPTURE_PAUSE))
        assertEquals(WatchPaths.CAPTURE_REPLY, WatchPaths.replyPathFor(WatchPaths.CAPTURE_RESUME))
        assertEquals(WatchPaths.ASK_REPLY, WatchPaths.replyPathFor(WatchPaths.ASK))
        assertTrue(WatchPaths.DATA_PATHS.all { it.startsWith(WatchPaths.PREFIX + "/") })
    }
}
