package app.ledgerline.wear.platform

import android.content.Context
import android.util.AtomicFile
import app.ledgerline.wear.logic.BytesStore
import java.io.File
import java.io.IOException

/**
 * [BytesStore] on AtomicFile under filesDir/ledgerline (a crash mid-write keeps the old copy).
 * Used instead of DataStore: the cache is a handful of small JSON blobs written whole, and this keeps
 * the watch free of another dependency. Keys may contain '/', mapped to '_'.
 */
class AtomicFileBytesStore(context: Context) : BytesStore {
    private val dir = File(context.filesDir, "ledgerline").apply { mkdirs() }

    private fun file(key: String) = AtomicFile(File(dir, key.trim('/').replace('/', '_') + ".json"))

    @Synchronized
    override fun read(key: String): ByteArray? = try {
        file(key).readFully()
    } catch (e: IOException) {
        null
    }

    @Synchronized
    override fun write(key: String, bytes: ByteArray) {
        val f = file(key)
        val out = try { f.startWrite() } catch (e: IOException) { return }
        try {
            out.write(bytes)
            f.finishWrite(out)
        } catch (e: IOException) {
            f.failWrite(out)
        }
    }
}
