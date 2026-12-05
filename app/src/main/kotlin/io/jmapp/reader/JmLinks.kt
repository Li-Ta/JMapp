package io.jmapp.reader

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class JmLink(val id: String, val isChapter: Boolean)

private val webLink = Regex("""https?://[^\s<>"'「」【】。，]+""", RegexOption.IGNORE_CASE)
private val jmHost = Regex("""(?:18comic|jmcomic[0-9]{0,3}|jm365)\.[a-z]{2,12}""")

internal fun looksLikeWebLink(text: String): Boolean = webLink.containsMatchIn(text.take(8192))

internal fun parseJmLink(text: String): JmLink? {
    // Only the numeric ID enters app navigation. The shared URL is never opened or fetched.
    if (text.length > 8192) return null
    for (match in webLink.findAll(text)) {
        val url = match.value.trimEnd('.', ',', ')', '）', ']', '}', ';', '！', '。').toHttpUrlOrNull() ?: continue
        if (url.username.isNotEmpty() || url.password.isNotEmpty()) continue
        val defaultPort = if (url.isHttps) 443 else 80
        if (url.port != defaultPort) continue
        val host = url.host.removePrefix("www.").removePrefix("m.")
        if (!jmHost.matches(host)) continue
        val section = url.pathSegments.firstOrNull()
        if (section != "album" && section != "photo") continue
        val id = url.pathSegments.getOrNull(1) ?: continue
        if (id.length in 1..32 && id.all { it in '0'..'9' } && id.any { it != '0' }) return JmLink(id, section == "photo")
    }
    return null
}
