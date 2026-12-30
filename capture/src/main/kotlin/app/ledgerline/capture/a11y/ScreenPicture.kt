package app.ledgerline.capture.a11y

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.RequiresApi
import app.ledgerline.capture.core.PictureLine
import app.ledgerline.capture.core.PictureText
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import java.util.concurrent.Executor

/**
 * Reads the text of one window from a picture of it, on the phone. The picture exists only in
 * memory, is recycled as soon as the text is out, and is never written, logged or sent. Text
 * recognition is ML Kit's bundled model, which works offline. The rupee sign may still come out as
 * nothing or as another character; ReaderInterpreter calls every amount without it unsure.
 *
 * Only the window itself is captured (Android 14+), never the whole display: a display picture
 * would also hold the status bar and another app's pop-up notification. A window the app marked
 * secure can't be captured; Android refuses and nothing is read.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class ScreenPicture(private val service: AccessibilityService, private val executor: Executor) {
    private val recognizer: TextRecognizer by lazy { TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().setExecutor(executor).build()) }

    /**
     * [stillAllowed] is asked again after the picture was taken and before it is read, because the
     * screen may have moved on to a PIN page meanwhile. [done] gets the text, or null.
     */
    fun read(windowId: Int, stillAllowed: () -> Boolean, done: (String?) -> Unit) {
        service.takeScreenshotOfWindow(windowId, executor, object : TakeScreenshotCallback {
            override fun onSuccess(screenshot: ScreenshotResult) {
                val picture = screenshot.hardwareBuffer.use { buffer ->
                    if (!stillAllowed()) return@use null
                    val onGpu = Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace) ?: return@use null
                    onGpu.copy(Bitmap.Config.ARGB_8888, false).also { onGpu.recycle() }
                }
                if (picture == null) return done(null)
                try {
                    recognizer.process(InputImage.fromBitmap(picture, 0)).addOnCompleteListener(executor) { task ->
                        picture.recycle()
                        done(if (task.isSuccessful) PictureText.join(lines(task.result)) else null)
                    }
                } catch (e: RuntimeException) {
                    picture.recycle()
                    done(null)
                }
            }

            override fun onFailure(errorCode: Int) = done(null)
        })
    }

    fun close() { runCatching { recognizer.close() } }

    private fun lines(t: com.google.mlkit.vision.text.Text): List<PictureLine> = t.textBlocks.flatMap { it.lines }.mapNotNull { l ->
        l.boundingBox?.let { PictureLine(l.text, it.left, it.top, it.right, it.bottom) }
    }
}
