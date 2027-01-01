// SPDX-License-Identifier: GPL-3.0-only
package com.yuncold.framegifplus.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yuncold.framegifplus.download.Download
import com.yuncold.framegifplus.download.DownloadProxy
import com.yuncold.framegifplus.download.Downloads
import com.yuncold.framegifplus.download.Links
import com.yuncold.framegifplus.download.LinkFailure
import com.yuncold.framegifplus.download.MediaKernel
import com.yuncold.framegifplus.download.Phase
import com.yuncold.framegifplus.download.ProxyLogin
import com.yuncold.framegifplus.download.Releases
import com.yuncold.framegifplus.download.SavedDownload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal val DownloadIcon = ImageVector.Builder("Download", 24.dp, 24.dp, 24f, 24f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(10f, 3f); lineTo(14f, 3f); lineTo(14f, 10f); lineTo(19f, 10f)
        lineTo(12f, 17f); lineTo(5f, 10f); lineTo(10f, 10f); close()
        moveTo(4f, 19f); lineTo(20f, 19f); lineTo(20f, 21f); lineTo(4f, 21f); close()
    }
}.build()

internal fun clipboardLink(context: Context): String? = runCatching {
    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return null
    (0 until minOf(clip.itemCount, 4)).firstNotNullOfOrNull { Links.first(clip.getItemAt(it).text) }
}.getOrNull()

@Composable
internal fun ConfirmLink(url: String, shared: Boolean, onIgnore: () -> Unit, onParse: () -> Unit) {
    AlertDialog(onDismissRequest = onIgnore,
        icon = { Icon(DownloadIcon, null) },
        title = { Text(if (shared) "收到分享链接" else "发现剪贴板链接") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Links.summary(url), style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text("确认后才会访问链接并加载封面。请仅下载你有权使用的公开素材。")
            }
        },
        dismissButton = { TextButton(onIgnore) { Text("忽略") } },
        confirmButton = { Button(onParse) { Text("解析链接") } },
    )
}

@Composable
internal fun DownloadsScreen(
    rows: List<Download>, manager: Downloads, settings: SettingsTrigger,
    parse: (String) -> Unit, originals: List<SavedDownload>, selectedId: String?,
    preview: (SavedDownload, ResultOrigin) -> Unit,
    start: (String, Boolean, Boolean) -> Unit, edit: (String) -> Unit, canEdit: Boolean,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val top = rows.firstOrNull()?.id
    LaunchedEffect(top) { if (top != null && rows.firstOrNull()?.phase == Phase.PARSING) list.scrollToItem(0) }
    LazyColumn(
        Modifier.fillMaxSize().imePadding(), state = list,
        contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("heading") { PageHeading("下载", settings) }
        item("links") {
            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.primaryContainer) {
                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("视频和 GIF 链接", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(value = text, onValueChange = { text = it.take(8192); error = null },
                        modifier = Modifier.fillMaxWidth(), maxLines = 3, minLines = 2,
                        shape = MaterialTheme.shapes.large,
                        placeholder = { Text("粘贴网址或含链接的分享文案") },
                        isError = error != null,
                        trailingIcon = if (text.isEmpty()) null else ({
                            IconButton({ text = ""; error = null }) { Icon(Icons.Default.Close, "清空输入") }
                        }),
                    )
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        FilledTonalButton(onClick = {
                            val link = clipboardLink(context)
                            error = if (link == null) "剪贴板中没有公开链接" else null
                            if (link != null) text = link
                        }, modifier = Modifier.weight(1f).heightIn(min = 50.dp)) { Text("粘贴") }
                        ActionButton(onClick = {
                            val url = Links.first(text)
                            if (url == null) error = "请输入有效的公开网页或媒体直链"
                            else {
                                focus.clearFocus()
                                parse(url)
                                text = ""
                                error = null
                            }
                        }, modifier = Modifier.weight(1.5f).heightIn(min = 50.dp)) { Text("解析链接") }
                    }
                }
            }
        }
        if (rows.isEmpty() && originals.isEmpty()) item("hint") {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
                Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("也可以从其他应用分享", style = MaterialTheme.typography.titleMedium)
                    Text("在分享菜单中选择 FrameGIF Plus。确认解析后，可保存原文件，或下载后直接制作 GIF。",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("仅支持无需登录的公开素材。请确保你拥有使用权限。",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (rows.isNotEmpty()) item("tasks") { SectionTitle("下载任务 · " + rows.size) }
        items(rows, key = { it.id }) { row ->
            DownloadCard(row, Modifier.animateItem(),
                cancel = { manager.cancel(row.id) }, remove = { manager.remove(row.id) },
                retry = { manager.retry(row.id) },
                start = { wantsEdit, save -> start(row.id, wantsEdit, save) },
                edit = { edit(row.id) }, canEdit = canEdit,
            )
        }
        if (originals.isNotEmpty()) item("saved") { SectionTitle("已下载 · " + originals.size) }
        items(originals, key = { it.id }) { item ->
            ResultRow(item.mediaResult(), onOpen = { preview(item, it) }, modifier = Modifier.animateItem(),
                hidden = item.id == selectedId)
        }
    }
}

@Composable
private fun DownloadCard(
    row: Download, modifier: Modifier, cancel: () -> Unit, remove: () -> Unit,
    retry: () -> Unit, start: (Boolean, Boolean) -> Unit, edit: () -> Unit, canEdit: Boolean,
) {
    var keep by rememberSaveable(row.id) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                row.cover?.let { Image(it.asImageBitmap(), null, Modifier.size(80.dp).clip(MaterialTheme.shapes.medium),
                    contentScale = ContentScale.Crop) }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (row.details.isNotBlank()) Text(row.details, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (!row.active && row.phase != Phase.AVAILABLE) IconButton(remove) { Icon(Icons.Default.Close, "移除记录") }
            }
            if (row.note.isNotEmpty()) {
                val progress = row.progress?.let { " · " + (it * 100).toInt() + "%" } ?: ""
                val bytes = if (row.bytes > 0 && (row.phase == Phase.RUNNING || row.phase == Phase.PAUSED))
                    " · %.1f MB".format(row.bytes / 1048576.0) else ""
                Text(row.note + progress + bytes, color = if (row.phase == Phase.ERROR) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
            when (row.phase) {
                Phase.PREVIEW -> {
                    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).toggleable(keep, role = Role.Checkbox) { keep = it },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Checkbox(keep, null)
                        Text("下载并编辑时，同时保存原文件", style = MaterialTheme.typography.bodyMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton({ start(false, true) }, Modifier.weight(1f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp)) { Text("直接下载") }
                        Button({ start(true, keep) }, Modifier.weight(1.35f).heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 6.dp)) { Text("下载并编辑") }
                    }
                }
                Phase.AVAILABLE -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(remove) { Text("放弃编辑") }
                    Button(edit, enabled = canEdit) { Icon(Icons.Default.Edit, null); Spacer(Modifier.width(6.dp)); Text("打开编辑器") }
                }
                Phase.PAUSED -> {
                    Text("支持续传时会从断点继续，否则从头下载。重新解析或应用被系统关闭后，断点会丢失。",
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(retry) { Text("重新解析") }
                        Button({ start(row.edit, row.save) }) { Text("继续下载") }
                    }
                }
                Phase.ERROR, Phase.CANCELLED -> FilledTonalButton(retry) { Text("重新解析") }
                Phase.SAVED -> Unit
                else -> {
                    if (row.progress == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LinearProgressIndicator(progress = { row.progress }, modifier = Modifier.fillMaxWidth())
                    if (row.phase != Phase.IMPORTING) TextButton(cancel) { Text("取消") }
                }
            }
        }
    }
}

@Composable
internal fun DownloadSettings(autoLinks: Boolean, setAutoLinks: (Boolean) -> Unit) {
    val kernel = Downloads.get(LocalContext.current).kernel
    val state by kernel.status.collectAsStateWithLifecycle()
    val proxy by kernel.proxy.collectAsStateWithLifecycle()
    val latest = state.latest
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth().toggleable(autoLinks, role = Role.Switch, onValueChange = setAutoLinks),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("自动识别剪贴板链接", style = MaterialTheme.typography.titleMedium)
                    Text("仅在返回应用时读取，确认解析才会联网", style = MaterialTheme.typography.bodyMedium)
                }
                Switch(autoLinks, null)
            }
            HorizontalDivider()
            ProxySettings(proxy, kernel)
            HorizontalDivider()
            Text("yt-dlp · " + state.current + if (state.current == Releases.BUNDLED) "（内置）" else "",
                style = MaterialTheme.typography.titleMedium)
            Text(state.note, style = MaterialTheme.typography.bodyMedium)
            if (state.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilledTonalButton(onClick = { kernel.checkUpdate() }, enabled = !state.busy) { Text("检查更新") }
                if (latest != null && Releases.newer(latest, state.current)) {
                    Button(onClick = { kernel.install() }, enabled = !state.busy) { Text("更新内核") }
                }
            }
            TextButton(onClick = { kernel.restore() }, enabled = !state.busy) { Text("恢复内置版本 " + Releases.BUNDLED) }
        }
    }
}

@Composable
private fun ProxySettings(proxy: DownloadProxy, kernel: MediaKernel) {
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun submit(next: DownloadProxy, credentials: ProxyLogin?) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                failed = !kernel.configureProxy(next, credentials)
                if (!failed) editing = false
            } finally { busy = false }
        }
    }
    Row(Modifier.fillMaxWidth().toggleable(proxy.enabled, enabled = !busy, role = Role.Switch) {
        submit(proxy.copy(enabled = it), null)
    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("使用下载代理", style = MaterialTheme.typography.titleMedium)
            Text(if (proxy.enabled) "解析、封面和下载通过代理连接" else "默认关闭，支持 HTTP、HTTPS 和 SOCKS",
                style = MaterialTheme.typography.bodyMedium)
        }
        Switch(proxy.enabled, null, enabled = !busy)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(proxy.address + if (proxy.encryptedLogin != null) " · 已保存认证" else "",
            Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        TextButton({ failed = false; editing = true }, enabled = !busy) { Text("配置代理") }
    }
    if (proxy.enabled) Text("仅对新请求生效。代理不可用时不会自动直连。", style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (failed && !editing) Text("保存失败，原设置未更改", color = MaterialTheme.colorScheme.error)
    if (editing) ProxyDialog(proxy, kernel, busy, failed, { editing = false; failed = false }, ::submit)
    else if (proxy.enabled) key(proxy) { ProxyCheck(kernel, proxy, null, !busy) }
}

@Composable
private fun ProxyCheck(kernel: MediaKernel, draft: DownloadProxy?, login: ProxyLogin?, enabled: Boolean) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var task by remember { mutableStateOf<Job?>(null) }
    var latency by remember { mutableStateOf<Long?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    val running = task != null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedButton(onClick = {
            if (running) {
                task?.cancel()
            } else if (draft != null) {
                focus.clearFocus()
                latency = null
                failure = null
                task = scope.launch {
                    try {
                        latency = kernel.testProxy(draft, login)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        failure = (e as? LinkFailure)?.hint ?: "测试失败，请检查代理和网络"
                    } finally {
                        task = null
                    }
                }
            }
        }, enabled = enabled && draft != null) {
            if (running) {
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
            }
            Text(if (running) "取消测试" else "测试连接")
        }
        Text(when {
            running -> "正在连接…"
            failure != null -> failure.orEmpty()
            latency != null -> "连接成功 · $latency ms"
            else -> "通过代理访问 www.gstatic.com"
        }, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            color = when {
                failure != null -> MaterialTheme.colorScheme.error
                latency != null -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            })
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProxyDialog(
    proxy: DownloadProxy, kernel: MediaKernel, busy: Boolean, failed: Boolean, dismiss: () -> Unit,
    save: (DownloadProxy, ProxyLogin?) -> Unit,
) {
    var scheme by remember { mutableStateOf(proxy.address.substringBefore(':').ifBlank { "http" }) }
    var input by remember { mutableStateOf(proxy.address.substringAfter("://")) }
    var auth by remember { mutableStateOf(proxy.encryptedLogin != null) }
    var replace by remember { mutableStateOf(false) }
    // Keep secrets out of saved instance state, including when the dialog is rotated.
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val server = DownloadProxy.parse("$scheme://${input.trim()}")
    val keep = auth && !replace && proxy.encryptedLogin != null && server == proxy.address
    val socks4 = scheme.startsWith("socks4")
    val login = if (auth && !keep) ProxyLogin(username, password) else null
    val error = login?.error(scheme)
    val draft = server?.takeIf { error == null }?.let {
        proxy.copy(address = it, encryptedLogin = if (keep) proxy.encryptedLogin else null)
    }
    val close = { if (!busy) dismiss() }
    AlertDialog(
        onDismissRequest = close, title = { Text("下载代理") },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    DownloadProxy.schemes.forEach { protocol ->
                        FilterChip(selected = protocol == scheme, onClick = {
                            if (scheme != protocol) {
                                scheme = protocol
                                username = ""
                                password = ""
                            }
                        }, label = { Text(protocol.uppercase()) }, enabled = !busy)
                    }
                }
                OutlinedTextField(input, { text ->
                    val pasted = DownloadProxy.split(text, scheme)
                    val address = pasted?.first
                    val supplied = pasted?.second
                    if (address != null && ("://" in text || supplied != null)) {
                        scheme = address.substringBefore(':')
                        input = address.substringAfter("://")
                    } else input = text
                    username = supplied?.username.orEmpty()
                    password = supplied?.password.orEmpty()
                    if (supplied != null) { auth = true; replace = true }
                }, Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, isError = server == null,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                    visualTransformation = if ('@' in input) PasswordVisualTransformation() else VisualTransformation.None,
                    label = { Text("主机与端口") }, placeholder = { Text("127.0.0.1:7890") },
                    supportingText = { Text(when {
                        server == null -> "请输入主机:端口，或粘贴完整代理地址"
                        scheme in setOf("socks5", "socks4") -> "由设备解析目标域名"
                        scheme == "https" -> "加密连接到代理，并验证代理证书"
                        else -> "由代理解析目标域名"
                    }) })
                Row(Modifier.fillMaxWidth().toggleable(auth, enabled = !busy, role = Role.Switch) {
                    auth = it
                    if (!it) { username = ""; password = ""; replace = false }
                }, verticalAlignment = Alignment.CenterVertically) {
                    Text(if (socks4) "使用用户 ID" else "用户名和密码", Modifier.weight(1f))
                    Switch(auth, null, enabled = !busy)
                }
                if (keep) {
                    TextButton({ replace = true }, enabled = !busy) { Text("已保存认证信息 · 重新输入") }
                } else if (auth) {
                    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
                    OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), enabled = !busy,
                        singleLine = true, keyboardOptions = keyboard,
                        label = { Text(if (socks4) "用户 ID" else "用户名") })
                    if (!socks4 || password.isNotEmpty()) {
                        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), enabled = !busy,
                            singleLine = true, keyboardOptions = keyboard, visualTransformation = PasswordVisualTransformation(),
                            label = { Text("密码") })
                    }
                    if (error != null) Text(error, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error)
                }
                Text(when {
                    !auth && proxy.encryptedLogin != null -> "保存后将清除本机保存的认证信息。"
                    auth && scheme != "https" -> "凭据在本机加密保存。此协议不加密代理认证，请仅使用可信网络。"
                    auth -> "凭据在本机加密保存，仅用于当前代理。"
                    else -> "可粘贴完整代理地址。免认证端口无需填写账号。"
                }, style = MaterialTheme.typography.bodySmall)
                // Editing any field cancels the old probe and discards its result.
                key(scheme, input, auth, replace, username, password) {
                    ProxyCheck(kernel, draft, login, !busy)
                }
                if (failed) Text("无法安全保存，请检查设置后重试", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(close, enabled = !busy) { Text("取消") } },
        confirmButton = {
            Button({
                if (draft != null) save(draft, login)
            }, enabled = draft != null && !busy) { Text(if (busy) "保存中…" else "保存") }
        },
    )
}
