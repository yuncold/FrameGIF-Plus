// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import java.net.URI
import java.security.MessageDigest

internal object Links {
    private val candidate = Regex("""(?i)https?://[^\s\p{Z}\p{C}\p{So}<>“”‘’「」【】《》，。；！？、（）\"'|\\]+""")
    private val allowedHost = Regex("""[a-zA-Z0-9-]+(?:\.[a-zA-Z0-9-]+)+""")

    fun first(text: CharSequence?): String? {
        if (text == null) return null
        return candidate.findAll(text.take(32768)).mapNotNull { match ->
            var url = match.value.trimEnd('.', ',', '!', '?', ';', ':', ']', '}', '#', '…')
            while (url.endsWith(')') && url.count { it == ')' } > url.count { it == '(' }) url = url.dropLast(1)
            if (url.length > 4096) return@mapNotNull null
            val uri = runCatching { URI(url) }.getOrNull() ?: return@mapNotNull null
            val host = uri.host?.lowercase() ?: return@mapNotNull null
            if (!allowedHost.matches(host) || host.endsWith(".local") || host.endsWith(".localhost") ||
                uri.rawUserInfo != null || uri.port !in listOf(-1, 80, 443) ||
                host.all { it == '.' || it.isDigit() } || uri.rawAuthority.contains('%')
            ) return@mapNotNull null
            // Keep the query byte-for-byte. Short links often rely on signed parameters.
            "https://" + host + uri.toASCIIString().substringAfter(uri.rawAuthority).substringBefore('#')
        }.firstOrNull()
    }

    fun summary(url: String): String = url.removePrefix("https://").substringBefore('?').take(105)
    fun fingerprint(url: String) = digest(url.toByteArray())
    fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes)
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
}

internal class LinkFailure(val hint: String, val retryTransfer: Boolean = false) : Exception(hint)

internal data class DownloadProxy(val enabled: Boolean = false, val address: String = DEFAULT) {
    fun endpoint(): String = if (!enabled) "" else parse(address) ?: throw LinkFailure("请在设置中检查下载代理地址")

    companion object {
        const val DEFAULT = "127.0.0.1:7890"

        fun parse(input: String): String? {
            val value = input.trim()
            if (value.length !in 3..300 || '%' in value) return null
            val uri = runCatching { URI(if ("://" in value) value else "http://$value") }.getOrNull() ?: return null
            if (!uri.scheme.equals("http", true) || uri.host.isNullOrBlank() || uri.port !in 1..65535 ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || uri.rawPath !in listOf("", "/")
            ) return null
            return "http://${uri.host}:${uri.port}"
        }
    }
}

internal object Releases {
    const val BUNDLED = "2026.12.12"
    const val REPO = "https://github.com/yt-dlp/yt-dlp/releases"
    private val version = Regex("""\d{4}\.\d{2}\.\d{2}(?:\.\d{1,6})?""")
    fun parse(location: String): String {
        val tag = location.substringAfterLast('/')
        if (location != "$REPO/tag/$tag" || !version.matches(tag)) throw LinkFailure("无法验证官方发行地址")
        return tag
    }
    fun newer(a: String, b: String): Boolean {
        if (!version.matches(a) || !version.matches(b)) return false
        return a.take(10) > b.take(10) || (a.take(10) == b.take(10) &&
            (a.drop(11).toIntOrNull() ?: 0) > (b.drop(11).toIntOrNull() ?: 0))
    }
    fun checksum(list: String): String = Regex("""(?m)^([0-9a-f]{64})  yt-dlp\r?$""").findAll(list)
        .singleOrNull()?.groupValues?.get(1) ?: throw LinkFailure("未找到唯一的官方校验值")
}
