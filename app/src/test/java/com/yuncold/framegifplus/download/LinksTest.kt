// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import org.junit.Assert.*
import org.junit.Test

class LinksTest {
    @Test fun activeTransferHasNoSixHourPerFileLimit() {
        var time = 0L
        val download = WorkerDeadline(true) { time }
        val preview = WorkerDeadline(false) { time }
        repeat(7 * 60) {
            time += 60_000L
            assertTrue(download.remainingMs() > 0)
            download.progress()
            preview.progress()
        }
        assertTrue(preview.remainingMs() <= 0)
        time += 300_000L
        assertEquals(0L, download.remainingMs())
    }

    @Test fun timeoutRetainsJobAndOriginalChoiceUntilUserResumes() {
        for (edit in listOf(true, false)) for (save in listOf(true, false)) {
            val waiting = Download("task", "素材", phase = Phase.PREVIEW).queued(edit, save)!!
            val running = waiting.copy(phase = Phase.RUNNING, progress = 0.4f, bytes = 512)
            for (row in listOf(waiting, running)) {
                assertNull(row.queued(edit, save))
                val paused = row.interrupted("系统后台下载时长已用完")
                assertFalse(paused.active)
                assertEquals(Phase.PAUSED, paused.phase)
                assertEquals(row.bytes, paused.bytes)
                val resumed = paused.queued(!edit, !save)!!
                assertEquals(Phase.WAITING, resumed.phase)
                assertEquals(row.id, resumed.id)
                assertEquals(edit, resumed.edit)
                assertEquals(!edit || save, resumed.save)
                assertNull(resumed.progress)
            }
        }
    }

    @Test fun proxyRequiresExplicitOptIn() {
        assertEquals("", DownloadProxy().endpoint())
        assertEquals("", DownloadProxy(false, "bad").endpoint())
        assertEquals("http://127.0.0.1:7890", DownloadProxy(true).endpoint())
        assertEquals("http://proxy.lan:8080", DownloadProxy.parse(" http://proxy.lan:8080/ "))
        assertEquals("http://[::1]:3128", DownloadProxy.parse("[::1]:3128"))
        assertEquals("http://localhost:8080", DownloadProxy.parse("localhost:8080"))
    }

    @Test fun malformedProxyCannotFallBackToDirect() {
        val withLogin = java.net.URI("http", "demo:example", "proxy.invalid", 8080, null, null, null)
        listOf("", "http://", "proxy.lan", "host:0", "proxy.lan:65536", "localhost:-1", "localhost:999999999999",
            "socks6://localhost:1080", "ftp://host:443", "http://user@proxy:8080", "host:8080/other",
            withLogin.toString(), withLogin.rawAuthority, "http://@proxy:8080",
            "host:8080?foo", "host:8080#foo", "host:8080\nmore", "host%00:3128").forEach {
            assertNull(DownloadProxy.parse(it))
            assertTrue(runCatching { DownloadProxy(true, it).endpoint() }.isFailure)
        }
    }

    @Test fun proxyProtocolsRoundTripWithoutLeakingAuthentication() {
        for (scheme in listOf("http", "https", "socks4", "socks4a", "socks5", "socks5h")) {
            val server = "$scheme://[::1]:1080"
            val idOnly = scheme.startsWith("socks4")
            val login = ProxyLogin("测试+user", if (idOnly) "" else "p@ss :/%#")
            val encoded = login.encoded(scheme)
            val endpoint = server.replace("://", "://$encoded@")
            val (parsed, decoded) = DownloadProxy.split(endpoint, "http")!!
            assertEquals(server, parsed)
            assertEquals(login.username, decoded!!.username)
            assertEquals(login.password, decoded.password)
            assertFalse(decoded.toString().contains(login.username))
            val proxy = DownloadProxy(true, server, "opaque")
            assertFalse(proxy.toString().contains("opaque"))
            assertEquals(endpoint, proxy.endpoint { host, data ->
                assertEquals(server, host)
                assertEquals("opaque", data)
                encoded
            })
            assertEquals("", proxy.copy(enabled = false).endpoint { _, _ -> error("must not decrypt") })
            assertTrue(runCatching { proxy.endpoint { _, _ -> error("locked") } }.exceptionOrNull() is LinkFailure)
        }
    }

    @Test fun pastedProxySeparatesUserInfoFromDisplayAddress() {
        val (server, login) = DownloadProxy.split("SOCKS5H://u+1:p%40ss%2F%3A%20@Proxy.LAN:8080/", "http")!!
        assertEquals("socks5h://proxy.lan:8080", server)
        assertEquals("u+1", login!!.username)
        assertEquals("p@ss/: ", login.password)
        assertEquals("socks5://host:8080", DownloadProxy.split("host:8080", "socks5")!!.first)
        for (bad in listOf("https://host:80/path", "socks5://u:%zz@host:80", "u:%FF@host:80",
            "socks4://user@host:0", "http://a@b@host:80", "host:80#x", "host:8080\nmore")) {
            assertNull(DownloadProxy.split(bad, "https"))
        }
    }

    @Test fun testUsesUnsavedCredentialsEvenWhenDisabledAndNeverMutatesSettings() {
        val disabled = DownloadProxy(false, "socks5h://proxy.example:1080", "old-ciphertext")
        val login = ProxyLogin("demo", "p+#")
        val result = disabled.testEndpoint(login)
        assertEquals("socks5h://" + login.encoded("socks5h") + "@proxy.example:1080", result)
        assertEquals("", disabled.endpoint())
        assertEquals("old-ciphertext", disabled.encryptedLogin)
        assertEquals("http://127.0.0.1:7890", DownloadProxy().testEndpoint(null))
        assertTrue(runCatching { DownloadProxy(false, "bad").testEndpoint(null) }.exceptionOrNull() is LinkFailure)
        assertTrue(runCatching { disabled.testEndpoint(ProxyLogin("demo", "")) }.exceptionOrNull() is LinkFailure)
    }

    @Test fun rejectsUnsupportedOrIncompleteAuthentication() {
        assertNotNull(ProxyLogin("user", "pass").error("socks4a"))
        assertNotNull(ProxyLogin("u:ser", "pass").error("https"))
        assertNotNull(ProxyLogin("user", "").error("socks5h"))
        assertNotNull(ProxyLogin("", "pass").error("http"))
        assertNotNull(ProxyLogin("user", "好".repeat(86)).error("socks5"))
        assertNotNull(ProxyLogin("user", "a\nb").error("socks5"))
        assertNull(ProxyLogin("user", "好".repeat(85)).error("socks5"))
    }

    @Test fun recognizeOriginalsFromOlderBuild() {
        assertEquals("夜景_01", originalTitle("夜景_01_43aa7d80-897.mp4", "video/mp4"))
        assertEquals("截取", originalTitle("截取_d2f927fa-916.gif", "image/gif"))
        assertNull(originalTitle("other.mp4", "video/mp4"))
        assertNull(originalTitle("image_43aa7d80-897.png", "image/png"))
        assertNull(originalTitle("image_43aa7d80-897.gif.tmp", "image/gif"))
    }

    @Test fun shareTextAndEmoji() {
        assertEquals("https://v.douyin.com/AbC_1/", Links.first("8.12 复制打开抖音🔥https://v.douyin.com/AbC_1/🔥看看"))
        assertEquals("https://b23.tv/Ab-C", Links.first("【分享】（https://b23.tv/Ab-C），点这里"))
        assertEquals("https://x.com/u/status/42?s=20", Links.first("https://X.com/u/status/42?s=20。"))
    }
    @Test fun punctuationAndQuery() {
        assertEquals("https://media.example.org/a_(b)?q=%2B&v=A", Links.first("(https://media.example.org/a_(b)?q=%2B&v=A)"))
        assertEquals("https://example.org/a_(b)", Links.first("https://example.org/a_(b)"))
        assertEquals("https://example.org/abc", Links.first("http://EXAMPLE.ORG/abc#top"))
        assertEquals("https://a.com/one", Links.first("https://a.com/one https://b.org/two"))
    }
    @Test fun rejectPrivateAndMalformedInput() {
        listOf(null, "without link", "file:///sdcard/a.mp4", "https://localhost/a", "https://127.0.0.1/",
            "https://device.local/a", "https://name@site.example/a", "https://site.example:8080/",
            "https://x.com/" + "a".repeat(4097), "https://[::1]/").forEach { assertNull(Links.first(it)) }
    }
    @Test fun summariesHideQueryAndDeduplicate() {
        val url = "https://example.com/watch?id=123"
        assertEquals("example.com/watch", Links.summary(url))
        assertEquals(64, Links.fingerprint(url).length)
        assertEquals(Links.fingerprint(url), Links.fingerprint(Links.first("复制 $url 后打开")!!))
        assertNotEquals(Links.fingerprint(url), Links.fingerprint(url + "4"))
    }
    @Test fun strictlyCheckOfficialVersionLocation() {
        assertEquals("2026.12.12", Releases.parse(Releases.REPO + "/tag/2026.12.12"))
        for (invalid in listOf("https://example.com/tag/2026.12.12", Releases.REPO + "/tag/../2026.12.12",
            Releases.REPO + "/tag/2026.12.12-rc1", Releases.REPO + "/tag/2026.12.12?next=abc")) {
            assertTrue(runCatching { Releases.parse(invalid) }.isFailure)
        }
    }
    @Test fun compareStableRevisions() {
        assertTrue(Releases.newer("2027.01.01", "2026.12.12"))
        assertTrue(Releases.newer("2026.12.12.10", "2026.12.12.2"))
        assertFalse(Releases.newer("2026.12.12", "2026.12.12"))
        assertFalse(Releases.newer("2025.11.12", "2026.12.12"))
    }
    @Test fun rejectAmbiguousDigests() {
        val hash = "a".repeat(64)
        val correct = hash + "  yt-dlp" + 10.toChar()
        assertEquals(hash, Releases.checksum(correct + hash + "  yt-dlp.exe"))
        for (bad in listOf(correct + correct, hash + "  yt-dlp.exe", "bad  yt-dlp", "")) {
            assertTrue(runCatching { Releases.checksum(bad) }.isFailure)
        }
    }
}
