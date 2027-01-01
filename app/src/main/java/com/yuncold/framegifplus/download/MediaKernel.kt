// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.download

import android.content.Context
import android.os.SystemClock
import android.system.Os
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.util.zip.ZipFile
import javax.net.ssl.HttpsURLConnection

internal class WorkerDeadline(private val download: Boolean, private val now: () -> Long = SystemClock::elapsedRealtime) {
    @Volatile private var lastActivity = now()
    fun progress() {
        if (download) lastActivity = now()
    }
    fun remainingMs() = (if (download) 300_000L else 100_000L) - (now() - lastActivity)
}

internal data class KernelStatus(
    val current: String,
    val latest: String? = null,
    val busy: Boolean = false,
    val note: String = "仅在手动检查时连接 GitHub",
)

/** Each worker uses an immutable kernel snapshot. Switching versions never overwrites a running ZIP. */
internal class MediaKernel(private val app: Context, private val scope: CoroutineScope) {
    private val bin = File(app.applicationInfo.nativeLibraryDir)
    private val home = File(app.noBackupFilesDir, "online")
    private val runtime = File(home, "python-0.18.1-" + File(bin, "libpython.zip.so").length())
    private val preferences = app.getSharedPreferences("kernel", Context.MODE_PRIVATE)
    private val proxyState = MutableStateFlow(DownloadProxy(preferences.getBoolean("proxyEnabled", false),
        preferences.getString("proxyAddress", null)?.let { DownloadProxy.parse(it) ?: "" } ?: DownloadProxy.DEFAULT,
        preferences.getString("proxyLogin", null)))
    val proxy = proxyState.asStateFlow()

    suspend fun configureProxy(value: DownloadProxy, login: ProxyLogin?): Boolean = withContext(Dispatchers.IO) {
        val address = DownloadProxy.parse(value.address) ?: return@withContext false
        try {
            val encrypted = if (login != null) ProxySecrets.encrypt(address, login) else value.encryptedLogin
            if (login == null && encrypted != null && address != proxy.value.address) return@withContext false
            if (!preferences.edit().putBoolean("proxyEnabled", value.enabled).putString("proxyAddress", address)
                    .putString("proxyLogin", encrypted).commit()) return@withContext false
            proxyState.value = DownloadProxy(value.enabled, address, encrypted)
            true
        } catch (_: Exception) {
            false
        }
    }

    private val mutable = MutableStateFlow(KernelStatus(preferences.getString("version", null)
        ?.takeIf { Releases.newer(it, Releases.BUNDLED) } ?: Releases.BUNDLED))
    val status = mutable.asStateFlow()
    private val lock = Mutex()
    private var initialized = false
    private val bridge = File(home, "links.py")
    private fun zip(version: String) = File(home, "yt-$version.zip")

    private fun privateCopy(file: File, bytes: ByteArray) {
        val temp = File.createTempFile("new", ".tmp", home)
        try {
            temp.writeBytes(bytes)
            check(temp.setReadOnly())
            Os.rename(temp.path, file.path)
        } finally { temp.delete() }
    }

    private suspend fun prepare() {
        if (initialized) return
        home.mkdirs()
        if (!runtime.isDirectory) {
            val staging = File(home, "unpacking")
            staging.deleteRecursively()
            check(staging.mkdir())
            val aliases = mutableMapOf<File, String>()
            ZipFile(File(bin, "libpython.zip.so")).use { archive ->
                for (entry in archive.entries()) {
                    currentCoroutineContext().ensureActive()
                    if (entry.isDirectory) continue
                    val target = File(staging, entry.name)
                    check(entry.name.startsWith("usr/") && target.canonicalPath.startsWith(staging.canonicalPath + "/"))
                    target.parentFile!!.mkdirs()
                    archive.getInputStream(entry).use { input ->
                        // The pinned runtime stores POSIX SONAME aliases as small ZIP entries.
                        if (target.parentFile == File(staging, "usr/lib") && entry.size in 1..99) {
                            val name = input.readBytes().decodeToString()
                            check(name.matches(Regex("lib[A-Za-z0-9_.-]+")))
                            aliases[target] = name
                        } else {
                            target.outputStream().use { input.copyTo(it) }
                            check(target.setReadOnly())
                        }
                    }
                }
            }
            aliases.forEach { (file, name) -> Os.symlink(name, file.path) }
            check(aliases.keys.all { it.isFile })
            check(staging.renameTo(runtime))
        }
        privateCopy(bridge, app.assets.open("links.py").use { it.readBytes() })
        privateCopy(zip(Releases.BUNDLED), app.assets.open("yt-dlp.zip").use { it.readBytes() })
        val active = status.value.current
        if (active != Releases.BUNDLED) {
            val valid = runCatching {
                Links.digest(zip(active).readBytes()) == preferences.getString("digest", null) && test(active)
            }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
            if (!valid) activate(Releases.BUNDLED, "更新内核不可用，已恢复内置版本")
        }
        home.listFiles()?.filter { it.isFile && it.name.startsWith("yt-") &&
            it != zip(status.value.current) && it != zip(Releases.BUNDLED) }?.forEach { it.delete() }
        initialized = true
    }

    private fun activate(version: String, note: String, sha: String? = null) {
        val settings = preferences.edit().putString("version", version).putString("digest", sha)
        check(settings.commit())
        mutable.value = KernelStatus(version, note = note)
    }

    fun checkUpdate() = operation {
        val connection = connect(Releases.REPO + "/latest")
        val latest = try {
            connection.requestMethod = "HEAD"
            check(connection.responseCode in 301..308)
            Releases.parse(connection.getHeaderField("Location").orEmpty())
        } finally { connection.disconnect() }
        mutable.value = status.value.copy(latest = latest,
            note = if (Releases.newer(latest, status.value.current)) "发现稳定版 $latest" else "当前已是最新稳定版")
    }

    fun install() = operation {
        val next = status.value.latest ?: return@operation
        if (!Releases.newer(next, status.value.current)) return@operation
        val source = Releases.REPO + "/download/$next/"
        val digest = Releases.checksum(fetch(source + "SHA2-256SUMS", 256 * 1024).decodeToString())
        val payload = fetch(source + "yt-dlp", 16 * 1024 * 1024)
        if (Links.digest(payload) != digest) throw LinkFailure("SHA-256 校验失败，已保留原版本")
        privateCopy(zip(next), payload)
        if (!test(next)) throw LinkFailure("新内核不兼容，已保留原版本")
        activate(next, "校验与启动测试通过，已更新", digest)
    }

    fun restore() = operation {
        if (!test(Releases.BUNDLED)) throw LinkFailure("内置版本启动失败")
        activate(Releases.BUNDLED, "已恢复随包内置版本")
    }

    private fun operation(action: suspend () -> Unit) {
        if (status.value.busy) return
        mutable.value = status.value.copy(busy = true, note = "正在检查，请稍候…")
        scope.launch(Dispatchers.IO) {
            try {
                lock.withLock { prepare(); action() }
            } catch (e: Exception) {
                mutable.value = status.value.copy(note = (e as? LinkFailure)?.hint ?: "操作失败，已保留当前版本。请检查网络或可用空间")
            } finally { mutable.value = status.value.copy(busy = false) }
        }
    }

    private fun connect(address: String) = (URL(address).openConnection() as HttpsURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 12000
        readTimeout = 20000
        setRequestProperty("User-Agent", "FrameGIF-Plus")
    }

    private fun fetch(address: String, limit: Int): ByteArray {
        var url = address
        repeat(4) {
            val connection = connect(url)
            try {
                if (connection.responseCode == 200) {
                    val data = ByteArrayOutputStream()
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(32768)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            check(data.size() + count <= limit)
                            data.write(buffer, 0, count)
                        }
                    }
                    return data.toByteArray()
                }
                check(connection.responseCode in 301..308)
                val redirect = URL(connection.getHeaderField("Location")!!)
                check(redirect.protocol == "https" && redirect.userInfo == null && redirect.port == -1 &&
                    redirect.host in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))
                url = redirect.toString()
            } finally { connection.disconnect() }
        }
        throw LinkFailure("无法验证下载来源")
    }

    private suspend fun test(version: String): Boolean = runCatching {
        val result = process(version, "check", "", home) {}
        result.optString("version") == version
    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)

    suspend fun invoke(action: String, url: String, dir: File, progress: (JSONObject) -> Unit = {}): JSONObject {
        val version = lock.withLock { prepare(); status.value.current }
        return process(version, action, url, dir, progress = progress)
    }

    suspend fun testProxy(draft: DownloadProxy, login: ProxyLogin?): Long = withContext(Dispatchers.IO) {
        val endpoint = draft.testEndpoint(login)
        val version = lock.withLock { prepare(); status.value.current }
        val result = withTimeoutOrNull(15_000L) {
            process(version, "probe", "https://www.gstatic.com/generate_204", home, endpoint) {}
        } ?: throw LinkFailure("连接超时，请检查代理或测试站点是否可达")
        result.optLong("latencyMs").takeIf { result.optString("event") == "probe" && it > 0L }
            ?: throw LinkFailure("测试站点返回异常")
    }

    private suspend fun process(
        version: String, action: String, url: String, dir: File,
        endpoint: String = if (action == "check") "" else proxy.value.endpoint(),
        progress: (JSONObject) -> Unit,
    ): JSONObject = supervisorScope {
        val usr = File(runtime, "usr")
        val builder = ProcessBuilder(File(bin, "libpython.so").path, "-B", "-s", bridge.path,
            zip(version).path, File(bin, "libqjs.so").path, action).directory(dir)
        builder.environment().apply {
            put("PYTHONHOME", usr.path)
            put("LD_LIBRARY_PATH", File(usr, "lib").path)
            put("SSL_CERT_FILE", File(usr, "etc/tls/cert.pem").path)
            put("PYTHONUTF8", "1")
            put("HOME", dir.path)
            put("TMPDIR", dir.path)
        }
        builder.redirectError(ProcessBuilder.Redirect.to(File("/dev/null")))
        val child = builder.start()
        try {
            child.outputStream.bufferedWriter().use { it.write(url + "\n" + endpoint + "\n") }
            val deadline = WorkerDeadline(action == "download")
            val reader = async(Dispatchers.IO) {
                var result: JSONObject? = null
                child.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val data = runCatching { JSONObject(line) }.getOrNull() ?: continue
                        if (data.optString("event") == "progress") {
                            deadline.progress()
                            progress(data)
                        } else result = data
                    }
                }
                val code = child.waitFor()
                val response = result ?: throw LinkFailure("解析内核启动失败，请在设置中恢复内置版本")
                val reason = response.optString("reason")
                if (code != 0 || response.optString("event") == "error") throw LinkFailure(when (reason) {
                    "link" -> "仅支持公开的 HTTPS 链接"
                    "format" -> "未找到可用的视频或 GIF，可能暂不支持该站点"
                    "live" -> "暂不支持直播或尚未发布的视频"
                    "storage" -> "存储空间不足"
                    "interrupted" -> "文件下载不完整，请重试"
                    "restricted" -> "站点限制访问或要求登录，请换用公开链接"
                    "kernel" -> "解析内核不兼容，请恢复内置版本"
                    "proxy" -> "代理连接失败，请检查代理服务、地址和端口"
                    "proxy_auth" -> "代理拒绝连接，请检查用户名、密码和代理协议"
                    "proxy_tls" -> "HTTPS 代理证书验证失败，请检查主机名和证书"
                    "probe_response" -> "测试站点响应异常，可能需要网络登录"
                    "probe_timeout" -> "连接超时，请检查代理或测试站点是否可达"
                    "probe_tls" -> "测试站点证书验证失败，请检查代理或设备时间"
                    "network" -> if (endpoint.isEmpty()) "网络或站点暂不可用，请检查链接或尝试更新内核"
                        else "代理或站点暂不可用，请检查代理设置或链接"
                    else -> "网络或站点暂不可用，请检查链接或尝试更新内核"
                }, retryTransfer = reason in setOf("interrupted", "network", "proxy", "proxy_auth", "proxy_tls"))
                response
            }
            var remaining = deadline.remainingMs()
            while (remaining > 0) {
                withTimeoutOrNull(remaining) { reader.await() }?.let { return@supervisorScope it }
                remaining = deadline.remainingMs()
            }
            throw LinkFailure(if (endpoint.isEmpty()) "请求超时，请检查网络后重试" else "请求超时，请检查代理设置或链接",
                retryTransfer = action == "download")
        } finally {
            if (child.isAlive) child.destroyForcibly()
            withContext(NonCancellable) { child.waitFor() }
        }
    }
}
