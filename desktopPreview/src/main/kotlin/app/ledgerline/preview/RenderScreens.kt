package app.ledgerline.preview

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.ledgerline.ui.preview.PreviewCatalog
import app.ledgerline.ui.preview.PreviewScreen
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Font
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.FontStyle
import org.jetbrains.skia.Image
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface
import java.io.File

/** Galaxy S23 class: 1080 x 2340 px at density 2.625 (about 411 x 891 dp). */
private const val DENSITY = 2.625f

/**
 * Renders every [PreviewCatalog] entry headlessly to `<out>/phone/<id>.png` and a contact sheet
 * `<out>/phone/contact-sheet.png`. Optional extra args filter by id prefix.
 */
fun main(args: Array<String>) {
    System.setProperty("java.awt.headless", "true")
    val outDir = File(File(args.firstOrNull() ?: "docs/screenshots"), "phone").apply { mkdirs() }
    val only = args.drop(1)
    val screens = PreviewCatalog.screens.filter { s -> only.isEmpty() || only.any { s.id.startsWith(it) } }
    val rendered = ArrayList<Pair<PreviewScreen, ByteArray>>()
    screens.forEach { screen ->
        val png = renderPng(screen)
        File(outDir, "${screen.id}.png").writeBytes(png)
        rendered += screen to png
        println("rendered ${screen.id}")
    }
    if (only.isEmpty()) {
        File(outDir, "contact-sheet.png").writeBytes(contactSheet(rendered))
        // One sheet per screen too, easier to review than the full grid.
        rendered.groupBy { it.first.screen }.forEach { (screen, items) ->
            File(outDir, "contact-$screen.png").writeBytes(contactSheet(items, "Ledgerline · $screen"))
        }
        println("contact sheet: ${rendered.size} screens")
    }
    println("Rendered ${screens.size} screen(s) to ${outDir.path}")
}

fun renderPng(screen: PreviewScreen, density: Float = DENSITY): ByteArray {
    val widthPx = (screen.widthDp * density).toInt().coerceAtMost(1080)
    val heightPx = (screen.heightDp * density).toInt().coerceAtMost(2340)
    val scene = ImageComposeScene(width = widthPx, height = heightPx, density = Density(density)) { screen.content() }
    try {
        // Advance the frame clock in steps so draw-ins, rolls and sheet animations settle.
        var t = 0L
        scene.render(t)
        repeat(30) { t += 100_000_000L; scene.render(t) }
        val image = scene.render(t + 16_000_000L)
        return requireNotNull(image.encodeToData(EncodedImageFormat.PNG)) { "PNG encode failed for ${screen.id}" }.bytes
    } finally {
        scene.close()
    }
}

private fun loadFont(name: String): Typeface? {
    val cl = Thread.currentThread().contextClassLoader
    val paths = listOf("composeResources/app.ledgerline.ui.generated.resources/font/$name", "font/$name")
    val bytes = paths.firstNotNullOfOrNull { cl.getResourceAsStream(it)?.readBytes() } ?: return null
    return FontMgr.default.makeFromData(org.jetbrains.skia.Data.makeFromBytes(bytes))
}

/** A grid of thumbnails with captions, grouped in catalog order. */
fun contactSheet(items: List<Pair<PreviewScreen, ByteArray>>, heading: String = "Ledgerline · phone screens (${items.size})"): ByteArray {
    val cols = minOf(6, items.size)
    val thumbW = 270
    val thumbH = 585
    val pad = 28
    val captionH = 56
    val rows = (items.size + cols - 1) / cols
    val w = cols * thumbW + (cols + 1) * pad
    val h = rows * (thumbH + captionH) + (rows + 1) * pad + 90
    val surface = Surface.makeRasterN32Premul(w, h)
    val canvas: Canvas = surface.canvas
    canvas.clear(0xFFF7F7F2.toInt())
    val typeface = loadFont("instrument_sans_500.ttf") ?: FontMgr.default.matchFamilyStyle(null, FontStyle.NORMAL)
    val title = Font(typeface, 40f)
    val cap = Font(typeface, 20f)
    val ink = Paint().apply { color = 0xFF142019.toInt() }
    val ink2 = Paint().apply { color = 0xFF5C6B62.toInt() }
    val rule = Paint().apply { color = 0xFFCDD1C4.toInt(); mode = org.jetbrains.skia.PaintMode.STROKE; strokeWidth = 2f }
    canvas.drawString(heading, pad.toFloat(), 60f, title, ink)
    items.forEachIndexed { i, (screen, png) ->
        val col = i % cols
        val row = i / cols
        val x = pad + col * (thumbW + pad)
        val y = 90 + pad + row * (thumbH + captionH + pad)
        val img = Image.makeFromEncoded(png)
        canvas.drawImageRect(img, Rect.makeXYWH(x.toFloat(), y.toFloat(), thumbW.toFloat(), thumbH.toFloat()))
        canvas.drawRect(Rect.makeXYWH(x.toFloat(), y.toFloat(), thumbW.toFloat(), thumbH.toFloat()), rule)
        canvas.drawString(screen.screen, x.toFloat(), (y + thumbH + 24).toFloat(), cap, ink)
        canvas.drawString(screen.caption, x.toFloat(), (y + thumbH + 48).toFloat(), cap, ink2)
    }
    val data = surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!
    return data.bytes
}
