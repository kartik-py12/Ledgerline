package app.ledgerline.capture

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * Guard rails checked against the source: the accessibility service never acts on the screen,
 * and capture never asks for SMS or contacts permissions.
 */
class NoActionsTest {
    private fun mainDir(): File {
        val candidates = listOfNotNull(System.getProperty("capture.main"), "src/main", "capture/src/main").map(::File)
        return candidates.firstOrNull { File(it, "AndroidManifest.xml").isFile } ?: run { fail("capture src/main not found"); error("") }
    }

    @Test fun accessibilityCodeNeverActs() {
        val forbidden = listOf("performAction", "dispatchGesture", "performGlobalAction", "ACTION_CLICK", "ACTION_SET_TEXT", "ACTION_PASTE")
        val hits = mainDir().walkTopDown().filter { it.extension == "kt" }.flatMap { f ->
            f.readLines().mapIndexedNotNull { i, line -> forbidden.firstOrNull { it in line && !line.trimStart().startsWith("*") && !line.trimStart().startsWith("//") }?.let { "${f.name}:${i + 1} $it" } }
        }.toList()
        assertTrue("forbidden calls: $hits", hits.isEmpty())
    }

    @Test fun configCannotPerformGestures() {
        val xml = File(mainDir(), "res/xml/accessibility_service_config.xml").readText()
        assertTrue(xml.contains("canPerformGestures=\"false\""))
        assertTrue(xml.contains("android:packageNames="))
    }

    @Test fun noSmsOrContactsPermissions() {
        val manifest = File(mainDir(), "AndroidManifest.xml").readText()
        listOf("READ_SMS", "RECEIVE_SMS", "READ_CONTACTS", "READ_CALL_LOG").forEach { assertTrue("$it requested", it !in manifest) }
    }

    @Test fun requiredPermissionsDeclared() {
        val manifest = File(mainDir(), "AndroidManifest.xml").readText()
        listOf("BIND_ACCESSIBILITY_SERVICE", "BIND_NOTIFICATION_LISTENER_SERVICE", "BIND_QUICK_SETTINGS_TILE", "android.permission.INTERNET",
            "RECEIVE_BOOT_COMPLETED", "REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "POST_NOTIFICATIONS").forEach { assertTrue("$it missing", it in manifest) }
    }

    @Test fun configPackagesCoverRuleAllowlist() {
        val xml = File(mainDir(), "res/xml/accessibility_service_config.xml").readText()
        val engine = app.ledgerline.parse.screen.RuleEngine.bundled()
        (engine.packages + app.ledgerline.capture.core.CaptureProcessor.GENERIC_SCREEN_PACKAGES).forEach { assertTrue("$it not in a11y config", it in xml) }
    }
}
