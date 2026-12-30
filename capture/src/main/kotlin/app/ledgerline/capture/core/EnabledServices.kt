package app.ledgerline.capture.core

/**
 * Android's list of switched-on accessibility services: "pkg/class" entries joined by ':', where a
 * class inside its package may be written short (".a11y.Service"). Other apps' entries (TalkBack, a
 * password manager) are kept exactly as they are. Android-free.
 */
object EnabledServices {
    fun has(list: String?, pkg: String, cls: String): Boolean = entries(list).any { same(it, pkg, cls) }

    fun with(list: String?, pkg: String, cls: String): String =
        if (has(list, pkg, cls)) list!! else (entries(list) + "$pkg/$cls").joinToString(":")

    fun without(list: String?, pkg: String, cls: String): String = entries(list).filterNot { same(it, pkg, cls) }.joinToString(":")

    private fun entries(list: String?) = list.orEmpty().split(':').filter { it.isNotBlank() }

    private fun same(entry: String, pkg: String, cls: String): Boolean {
        val p = entry.substringBefore('/')
        val c = entry.substringAfter('/', "")
        return p == pkg && (if (c.startsWith(".")) p + c else c) == cls
    }
}
