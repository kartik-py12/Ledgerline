package app.ledgerline.wear.logic

/**
 * Watch design tokens (docs: design.md §1.2, §1.3 watch scale, §2.9). Plain ARGB longs so the
 * Compose UI, the Tile (ProtoLayout ints) and the desktop preview all read one source.
 */
object WatchTokens {
    // ---- colour (OLED) -----------------------------------------------------------------------
    const val NIGHT: Long = 0xFF0E1712
    const val NIGHT2: Long = 0xFF18241D
    const val NIGHT_RULE: Long = 0xFF26342B
    const val PAPER_TEXT: Long = 0xFFF2F0E6
    const val PAPER_TEXT2: Long = 0xFF9AA89F
    const val LIME: Long = 0xFFC8F25A
    const val CREDIT_N: Long = 0xFF5FD08F
    const val TANGERINE_N: Long = 0xFFFF8A63
    /** Ink, for text on a lime fill (14.2:1). */
    const val INK: Long = 0xFF142019

    fun argbInt(c: Long): Int = c.toInt()

    // ---- type (sp) ---------------------------------------------------------------------------
    const val W_HERO_SP: Float = 40f
    const val W_TITLE_SP: Float = 18f
    const val W_BODY_SP: Float = 15f
    const val W_LABEL_SP: Float = 12f
    const val W_NUM_SP: Float = 16f
    const val W_NUM_S_SP: Float = 12f

    // ---- size (dp) ---------------------------------------------------------------------------
    /** Ring stroke: 10px on a 384px design face. */
    fun ringStrokeDp(screenDp: Float): Float = 10f * screenDp / 384f
    const val CHIP_HEIGHT_DP: Float = 52f
    const val TARGET_MIN_DP: Float = 48f
    const val MIC_BUTTON_DP: Float = 96f
}
