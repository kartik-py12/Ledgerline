package app.ledgerline.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every manifest and XML resource in the Android modules must be well-formed XML. AGP's manifest merger
 * and resource compiler reject what a text editor accepts (a "--" inside a comment broke the first CI
 * build), and those only run on the Android CI job, so this catches it on the JVM build too.
 */
class XmlResourcesWellFormedTest {
    private val root: File = generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
        .first { File(it, "settings.gradle.kts").isFile }

    @Test
    fun androidXmlParses() {
        val files = listOf("androidApp", "wear", "capture", "shared", "ui")
            .map { File(root, "$it/src") }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walkTopDown().filter { it.isFile && it.extension == "xml" && "/build/" !in it.path }.toList() }
        assertTrue(files.any { it.name == "AndroidManifest.xml" }, "found no manifests under $root")
        val bad = files.mapNotNull { f ->
            runCatching { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f) }
                .exceptionOrNull()?.let { "${f.relativeTo(root)}: ${it.message}" }
        }
        if (bad.isNotEmpty()) fail(bad.joinToString("\n"))
    }
}
