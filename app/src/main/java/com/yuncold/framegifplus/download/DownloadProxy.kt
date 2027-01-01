// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

internal data class DownloadProxy(
    val enabled: Boolean = false,
    val address: String = DEFAULT,
    val encryptedLogin: String? = null,
) {
    override fun toString() = "DownloadProxy(enabled=$enabled, authenticated=${encryptedLogin != null})"

    // A manual test always uses the selected server, even before the switch is turned on.
    fun testEndpoint(login: ProxyLogin?): String {
        if (login == null) return copy(enabled = true).endpoint()
        val server = parse(address) ?: throw LinkFailure("请检查代理地址")
        val scheme = server.substringBefore(':')
        login.error(scheme)?.let { throw LinkFailure(it) }
        return server.replaceFirst("://", "://${login.encoded(scheme)}@")
    }

    fun endpoint(unlock: (String, String) -> String = ProxySecrets::decrypt): String {
        if (!enabled) return ""
        val server = parse(address) ?: throw LinkFailure("请在设置中检查下载代理地址")
        val login = encryptedLogin ?: return server
        val credentials = try {
            unlock(server, login)
        } catch (_: Exception) {
            throw LinkFailure("无法读取代理凭据，请在设置中重新输入", retryTransfer = true)
        }
        return server.replaceFirst("://", "://$credentials@")
    }

    companion object {
        const val DEFAULT = "http://127.0.0.1:7890"
        val schemes = listOf("http", "https", "socks5", "socks5h", "socks4", "socks4a")

        // The stored/displayed endpoint never includes user info. Legacy host:port means HTTP.
        fun parse(input: String): String? {
            val value = input.trim()
            if (value.length !in 3..300 || '%' in value) return null
            val uri = runCatching { URI(if ("://" in value) value else "http://$value") }.getOrNull() ?: return null
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme !in schemes || uri.host.isNullOrBlank() || uri.port !in 1..65535 ||
                uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null || uri.rawPath !in listOf("", "/")
            ) return null
            return "$scheme://${uri.host.lowercase()}:${uri.port}"
        }

        // Split a pasted URL immediately. A literal '+' in user info is not a form-encoded space.
        fun split(input: String, fallback: String): Pair<String, ProxyLogin?>? {
            val text = input.trim()
            if (text.length > 2048 || text.any { it.isISOControl() }) return null
            val uri = runCatching { URI(if ("://" in text) text else "$fallback://$text") }.getOrNull() ?: return null
            val info = uri.rawUserInfo ?: return parse(uri.toString())?.let { it to null }
            val server = parse(uri.toString().replaceFirst("://$info@", "://")) ?: return null
            fun decode(s: String) = URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")
            val login = ProxyLogin(decode(info.substringBefore(':')), decode(info.substringAfter(':', "")))
            if ('\uFFFD' in login.username || '\uFFFD' in login.password) return null
            return server to login
        }
    }
}

internal class ProxyLogin(val username: String, val password: String) {
    override fun toString() = "ProxyLogin(redacted)"

    fun error(scheme: String): String? = when {
        username.isBlank() -> "请输入用户名"
        scheme.startsWith("socks4") && password.isNotEmpty() -> "SOCKS4 / 4a 仅支持用户 ID"
        !scheme.startsWith("socks4") && password.isEmpty() -> "请输入密码"
        scheme.startsWith("http") && ':' in username -> "HTTP 代理的用户名不能包含冒号"
        listOf(username, password).any { part -> part.any { it.isISOControl() } } -> "凭据不能包含控制字符"
        listOf(username, password).any { it.toByteArray().size > 255 } -> "每项最多 255 个 UTF-8 字节"
        else -> null
    }

    fun encoded(scheme: String): String {
        require(error(scheme) == null)
        fun encode(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        return encode(username) + if (scheme.startsWith("socks4")) "" else ":" + encode(password)
    }
}
