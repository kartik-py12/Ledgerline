package app.ledgerline.wear.preview

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.ledgerline.wear.face.WatchFonts
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Galaxy Watch 7 class: a 450 px round display at density 2 (225 dp across). */
private const val SIZE_PX = 450
private const val DENSITY = 2f

fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val outDir = File(args.getOrElse(0) { "docs/screenshots/watch" }).apply { mkdirs() }
    val fonts = desktopFonts(File(args.getOrElse(1) { "wear/src/main/res/font" }))
    val only = args.drop(2).toSet()
    val shots = WatchPreviewCatalog.all.filter { only.isEmpty() || it.id in only }
    val index = StringBuilder("# Watch previews\n\nRendered from the real watch faces (`wear/src/main/kotlin/app/ledgerline/wear/face`) on the desktop, ")
        .append("round 450x450 px at density 2, with synthetic sample data. They are previews: the Wear OS app wraps these faces in ")
        .append("Compose for Wear OS scaffolds (scaling lists, rotary input, curved time text), and the tile and complication images are ")
        .append("Compose mirrors of system-drawn surfaces.\n\n")
    for (s in shots) {
        val file = File(outDir, "${s.id}.png")
        file.writeBytes(render(s, fonts))
        index.append("- `${s.id}.png`: ${s.title}\n")
        println("rendered ${file.path}")
    }
    File(outDir, "README.md").writeText(index.toString())
    println("Rendered ${shots.size} watch preview(s) to ${outDir.path}")
}

private fun render(p: WatchPreview, fonts: WatchFonts): ByteArray {
    val scene = ImageComposeScene(width = SIZE_PX, height = SIZE_PX, density = Density(DENSITY)) {
        PreviewFrame(fonts) { p.content() }
    }
    try {
        scene.render(0L)
        val image = scene.render(500_000_000L)
        return requireNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encode failed for ${p.id}" }.bytes
    } finally {
        scene.close()
    }
}
