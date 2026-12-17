package dev.homedroid

/** Address bar logic for [BrowserActivity] (homedroid5.1 port). */
object BrowserCore {
    private val SCHEME = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

    /**
     * The URL to load for what was typed in the address bar, or null if it can't be one.
     * A bare host or path gets https://; only http and https are loaded.
     */
    fun normalize(input: String): String? {
        val text = input.trim()
        if (text.isEmpty() || text.any { it.isWhitespace() }) return null
        val url = if (SCHEME.containsMatchIn(text) && !text.startsWith("localhost:")) text else "https://$text"
        val scheme = url.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        return if (host.isEmpty()) null else url
    }
}
