package app.liverecorder.core

sealed interface Target {
    data class User(val name: String) : Target
    /** A vm.tiktok.com style link that has to be followed to find the account. */
    data class ShortLink(val url: String) : Target
}

object LinkParser {
    private val inUrl = Regex("""tiktok\.com/@([A-Za-z0-9._]{2,24})""", RegexOption.IGNORE_CASE)
    private val short = Regex("""https?://(?:(?:vm|vt)\.tiktok\.com|(?:www\.|m\.)?tiktok\.com/t)/[A-Za-z0-9_-]+/?""", RegexOption.IGNORE_CASE)
    private val plain = Regex("""@?([A-Za-z0-9._]{2,24})""")

    /** Accepts a full link, a short link, shared text containing either, or a bare username. */
    fun parse(text: String): Target? {
        val t = text.trim()
        inUrl.find(t)?.let { return user(it.groupValues[1]) }
        short.find(t)?.let { return Target.ShortLink(it.value) }
        if (t.contains("tiktok.com", ignoreCase = true)) return null
        return plain.matchEntire(t)?.let { user(it.groupValues[1]) }
    }

    private fun user(raw: String): Target.User? =
        raw.trimEnd('.').lowercase().takeIf { it.length >= 2 }?.let { Target.User(it) }
}
