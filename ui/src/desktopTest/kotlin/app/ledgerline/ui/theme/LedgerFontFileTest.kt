package app.ledgerline.ui.theme

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class LedgerFontFileTest {
    @Test
    fun everyFontIsOnTheDesktopClasspath() {
        for (f in LedgerFontFile.entries) {
            assertNotNull(javaClass.classLoader.getResource("font/${f.fileName}.ttf"), "missing font/${f.fileName}.ttf")
        }
    }

    @Test
    fun enumAndFontFolderListTheSameFiles() {
        // The Android side maps each entry to R.font.<fileName>, so a file without an entry (or the
        // reverse) would either ship unused or fail the Android compile.
        val dir = File("fonts/res/font")
        val onDisk = dir.listFiles()!!.map { it.nameWithoutExtension }.sorted()
        assertEquals(onDisk, LedgerFontFile.entries.map { it.fileName }.sorted())
    }
}
