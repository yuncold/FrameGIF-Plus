// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import org.junit.Assert.*
import org.junit.Test

class LinksTest {
    @Test fun proxyRequiresExplicitOptIn() {
        assertEquals("", DownloadProxy().endpoint())
        assertEquals("", DownloadProxy(false, "bad").endpoint())
        assertEquals("http://127.0.0.1:7890", DownloadProxy(true).endpoint())
        assertEquals("http://proxy.lan:8080", DownloadProxy.parse(" http://proxy.lan:8080/ "))
        assertEquals("http://[::1]:3128", DownloadProxy.parse("[::1]:3128"))
        assertEquals("http://localhost:8080", DownloadProxy.parse("localhost:8080"))
    }

    @Test fun malformedProxyCannotFallBackToDirect() {
        listOf("", "http://", "proxy.lan", "host:0", "proxy.lan:65536", "localhost:-1", "localhost:999999999999",
            "socks5://localhost:1080", "https://host:443", "http://user@proxy:8080", "host:8080/other",
            "host:8080?foo", "host:8080#foo", "host:8080\nmore", "host%00:3128").forEach {
            assertNull(DownloadProxy.parse(it))
            assertTrue(runCatching { DownloadProxy(true, it).endpoint() }.isFailure)
        }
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
