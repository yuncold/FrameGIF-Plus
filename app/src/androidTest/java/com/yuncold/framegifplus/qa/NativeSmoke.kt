// Copyright © 2026 yuncold
// SPDX-License-Identifier: GPL-3.0-only

package com.yuncold.framegifplus.qa

import android.app.Activity
import android.app.Instrumentation
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Bundle
import com.yuncold.framegifplus.download.DownloadProxy
import com.yuncold.framegifplus.download.LinkFailure
import com.yuncold.framegifplus.download.MediaKernel
import com.yuncold.framegifplus.download.ProxyLogin
import com.yuncold.framegifplus.download.ProxySecrets
import com.yuncold.framegifplus.engine.Direction
import com.yuncold.framegifplus.engine.GifCommands
import com.yuncold.framegifplus.engine.NativeVideo
import com.yuncold.framegifplus.engine.GifEngine
import com.yuncold.framegifplus.engine.GifSettings
import com.yuncold.framegifplus.engine.Palette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.Base64
import java.util.UUID

/** Exercise the packaged JNI bridge, including auto-rotation and the PNG palette pass. */
class NativeSmoke : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = runCatching {
            val dir = Files.createTempDirectory(targetContext.cacheDir.toPath(), "native-smoke-").toFile()
            val assets = context.assets
            try {
                runBlocking {
                    fun fixture(name: String) = File(dir, "合成 $name").also { file ->
                        assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
                    }
                    val video = fixture("rotated.mp4")
                    val audio = fixture("camera.mp4")
                    for ((name, separate) in listOf("split" to true, "transport" to false)) {
                        val source = if (separate) video else fixture("stream.ts")
                        val mp4 = File(dir, "$name.mp4")
                        NativeVideo.encode(listOf("-hide_banner", "-v", "error", "-nostdin") +
                            GifCommands.localOptions + listOf("-i", source.path) +
                            (if (separate) GifCommands.localOptions + listOf("-i", audio.path) else emptyList()) +
                            listOf("-map", "0:V:0", "-map", if (separate) "1:a:0" else "0:a:0?",
                                "-c", "copy", "-movflags", "+faststart", mp4.path))
                        val tracks = MediaExtractor()
                        try {
                            tracks.setDataSource(mp4.path)
                            val types = (0 until tracks.trackCount).map {
                                tracks.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                            }
                            check(types == listOf("video/avc", "audio/mp4a-latm")) { "$name $types" }
                        } finally { tracks.release() }
                        val gif = File(dir, "$name.gif")
                        GifEngine.convert(mp4, gif, GifSettings(width = 96, fps = 10))
                        check(GifEngine.probe(gif).width == 96)
                    }
                    // Test the Android runtime and Keystore without contacting an external proxy or website.
                    ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                        server.soTimeout = 45000
                        val secret = UUID.randomUUID().toString()
                        val expected = Base64.getEncoder().encodeToString("test:$secret".toByteArray())
                        val endpoint = "http://127.0.0.1:${server.localPort}"
                        val cipher = ProxySecrets.encrypt(endpoint, ProxyLogin("test", secret))
                        val proxy = DownloadProxy(false, endpoint, cipher)
                        val request = async(Dispatchers.IO) {
                            server.accept().use { client ->
                                client.soTimeout = 5000
                                val reader = client.getInputStream().bufferedReader()
                                check(reader.readLine().startsWith("CONNECT www.gstatic.com:443 "))
                                val headers = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
                                check(headers.any { it == "Proxy-Authorization: Basic $expected" })
                                client.getOutputStream().write("HTTP/1.1 407 Proxy Authentication Required\r\n\r\n".toByteArray())
                            }
                        }
                        val kernel = MediaKernel(targetContext, this)
                        val error = runCatching { kernel.testProxy(proxy, null) }.exceptionOrNull()
                        check(error is LinkFailure && error.hint.contains("代理拒绝")) { "Unexpected proxy result: $error" }
                        request.await()
                        check(!kernel.proxy.value.enabled && kernel.proxy.value.encryptedLogin == null)
                    }
                    val info = GifEngine.probe(video)
                    check(info.codec == "h264" && info.width == 108 && info.height == 192) { info }
                    val first = File(dir, "first.gif")
                    val settings = GifSettings(width = 108, fps = 10, direction = Direction.PING_PONG)
                    GifEngine.convert(video, first, settings)
                    val bounce = GifEngine.probe(first)
                    check(bounce.width == 108 && bounce.height == 192 && bounce.durationMs == 4000L) { bounce }

                    val blue = BitmapFactory.decodeFile(first.path).getPixel(18, 32)
                    check(Color.blue(blue) > 140 && Color.red(blue) < 100) { "Wrong video orientation" }

                    val second = File(dir, "edit.gif")
                    GifEngine.convert(first, second, GifSettings(startMs = 500, endMs = 1500, width = 54,
                        fps = 10, direction = Direction.REVERSE, palette = Palette.SINGLE))
                    val edit = GifEngine.probe(second)
                    check(edit.width == 54 && edit.height == 96 && edit.durationMs == 1000L) { edit }

                    // 40 BGRA frames at 405 × 720 exceed the 36 MiB one-pass budget.
                    val third = File(dir, "two-pass.gif")
                    GifEngine.convert(video, third, GifSettings(width = 405, fps = 20, palette = Palette.FULL))
                    val full = GifEngine.probe(third)
                    check(full.width == 405 && full.height == 720 && full.durationMs == 2000L) { full }

                    // Phone recording with an AAC track, VP9 WebM, then transparent GIF patches.
                    for ((name, codec) in listOf("camera.mp4" to "hevc", "screen.webm" to "vp9",
                        "transparent.gif" to "gif")) {
                        val source = fixture(name)
                        val sourceInfo = GifEngine.probe(source)
                        check(sourceInfo.codec == codec) { sourceInfo }
                        val exported = File(dir, "export-$codec.gif")
                        GifEngine.convert(source, exported, GifSettings(width = 0, endMs = 1000, fps = 10))
                        val clip = GifEngine.probe(exported)
                        check(clip.width == sourceInfo.width && clip.height == sourceInfo.height &&
                            clip.durationMs == 1000L) { clip }
                        if (codec == "gif") {
                            val image = BitmapFactory.decodeFile(exported.path)
                            check(Color.alpha(image.getPixel(0, 0)) == 0) { "Lost GIF transparency" }
                        }
                    }
                }
            } finally {
                dir.deleteRecursively()
            }
        }
        val report = Bundle().apply {
            putString("stream", result.exceptionOrNull()?.stackTraceToString() ?: "FrameGIF Plus native smoke passed")
        }
        finish(if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED, report)
    }
}
