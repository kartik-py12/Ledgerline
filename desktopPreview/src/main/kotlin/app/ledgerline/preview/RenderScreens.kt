package app.ledgerline.preview

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.ledgerline.ui.preview.PreviewCatalog
import app.ledgerline.ui.preview.PreviewScreen
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Phone-like density (Galaxy S23 class, ~2.625x). */
private const val DENSITY = 2.625f

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val outDir = File(args.firstOrNull() ?: "docs/screenshots").apply { mkdirs() }
    val only = args.drop(1).toSet()
    val screens = PreviewCatalog.screens.filter { only.isEmpty() || it.id in only }
    screens.forEach { screen ->
        val file = File(outDir, "${screen.id}.png")
        file.writeBytes(renderPng(screen))
        println("rendered ${file.path}")
    }
    println("Rendered ${screens.size} screen(s) to ${outDir.path}")
}

fun renderPng(screen: PreviewScreen, density: Float = DENSITY): ByteArray {
    val widthPx = (screen.widthDp * density).toInt()
    val heightPx = (screen.heightDp * density).toInt()
    val scene = ImageComposeScene(width = widthPx, height = heightPx, density = Density(density)) {
        screen.content()
    }
    try {
        // Render twice: the first frame settles layout/fonts, the second is the stable image.
        scene.render(0L)
        val image = scene.render(500_000_000L)
        return requireNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encode failed for ${screen.id}" }.bytes
    } finally {
        scene.close()
    }
}
