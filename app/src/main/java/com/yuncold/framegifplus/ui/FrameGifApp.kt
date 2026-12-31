// Copyright © 2026 yuncold
// SPDX-License-Identifier: GPL-3.0-only

package com.yuncold.framegifplus.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.AddCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.core.content.edit
import com.yuncold.framegifplus.download.Downloads
import com.yuncold.framegifplus.download.Links
import com.yuncold.framegifplus.download.Phase
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import com.yuncold.framegifplus.editor.EditorScreen
import com.yuncold.framegifplus.engine.GifEngine
import com.yuncold.framegifplus.queue.ConversionQueue
import com.yuncold.framegifplus.queue.ConversionTask
import com.yuncold.framegifplus.queue.ImportedVideo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal enum class Page(val title: String, val icon: ImageVector) {
    Studio("创作", Icons.Filled.AddCircle), Downloads("下载", DownloadIcon),
    Tasks("队列", Icons.AutoMirrored.Filled.List),
    History("作品", Icons.Filled.Favorite),
}

private enum class Screen { Main, Editor }

@Composable
private fun ScreenTransition(target: Screen, content: @Composable (Screen) -> Unit) {
    AnimatedContent(
        target, Modifier.fillMaxSize(), label = "页面层级",
        transitionSpec = {
            if (targetState == Screen.Editor) {
                val lift = slideInVertically(tween(340, easing = Settle)) { it / 9 }
                val retreat = scaleOut(tween(200), targetScale = .955f)
                ((lift + fadeIn(tween(180))) togetherWith (retreat + fadeOut(tween(145)))).using(null)
            } else {
                // Release the live TextureView immediately when going back or submitting.
                val enter = scaleIn(tween(260, easing = Settle), initialScale = .965f)
                ((enter + fadeIn(tween(145))) togetherWith ExitTransition.None).using(null)
            }
        },
    ) { screen ->
        Box(Modifier.fillMaxSize().activeDuringTransition(screen == target)) { content(screen) }
    }
}

@Composable
private fun TabIcon(tab: Page, selected: Boolean, count: Int) {
    val selection = animateFloatAsState(
        if (selected) 1f else 0f, spring(dampingRatio = .57f, stiffness = 470f), label = "导航图标",
    )
    BadgedBox(badge = {
        if (tab == Page.Tasks || tab == Page.Downloads) {
            AnimatedVisibility(
                visible = count > 0,
                enter = scaleIn(spring(dampingRatio = .58f, stiffness = 540f)) + fadeIn(tween(120)),
                exit = scaleOut(tween(130)) + fadeOut(tween(105)),
            ) {
                Badge { Text(if (count > 99) "99+" else count.coerceAtLeast(1).toString()) }
            }
        }
    }) {
        Icon(tab.icon, null, Modifier.graphicsLayer {
            val t = selection.value
            scaleX = .96f + .14f * t
            scaleY = scaleX
            translationY = -1.dp.toPx() * t
            if (tab == Page.Studio) rotationZ = (t - 1f) * 90f
        })
    }
}

private class LocalMedia : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

@Composable
internal fun FrameGifApp(window: Window, destinations: Flow<Page>, shares: Flow<String>) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    var appearance by remember {
        val saved = prefs.getString("mode", null)
        mutableStateOf(Appearance.entries.firstOrNull { it.name == saved } ?: Appearance.System)
    }
    var dynamic by remember { mutableStateOf(prefs.getBoolean("dynamic", true)) }
    val queue = remember(context) { ConversionQueue.get(context.applicationContext) }
    val state by queue.state.collectAsStateWithLifecycle()
    val downloads = remember(context) { Downloads.get(context) }
    val rows by downloads.state.collectAsStateWithLifecycle()
    val originals by downloads.originals.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val focused = LocalWindowInfo.current.isWindowFocused
    var autoLinks by remember { mutableStateOf(prefs.getBoolean("autoLinks", true)) }
    var detected by remember { mutableStateOf<String?>(null) }
    var shared by remember { mutableStateOf(false) }
    var autoEdit by rememberSaveable { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var page by rememberSaveable { mutableStateOf(Page.Studio) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var openAfterImport by rememberSaveable { mutableStateOf(false) }
    var reeditFrom by rememberSaveable { mutableStateOf<Int?>(null) }
    var editingWork by rememberSaveable { mutableStateOf<String?>(null) }
    var previewId by remember { mutableStateOf<String?>(null) }
    var previewOrigin by remember { mutableStateOf<ResultOrigin?>(null) }
    var contentPosition by remember { mutableStateOf(Offset.Zero) }
    fun dismissPreview() {
        previewId = null
        previewOrigin = null
    }
    val pageState = rememberSaveableStateHolder()

    fun message(text: String) {
        scope.launch {
            snackbars.currentSnackbarData?.dismiss()
            snackbars.showSnackbar(text)
        }
    }

    val pick = rememberLauncherForActivityResult(remember { LocalMedia() }) { videos ->
        if (videos.isNotEmpty()) {
            page = Page.Studio
            reeditFrom = null
            queue.importVideos(videos.distinct())
            openAfterImport = true
        }
    }
    val notify = rememberLauncherForActivityResult(remember { ActivityResultContracts.RequestPermission() }) { granted ->
        if (!granted) message("通知未开启，仍可在下载或队列页查看进度")
    }
    fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED && !prefs.getBoolean("notified", false)
        ) {
            prefs.edit { putBoolean("notified", true) }
            runCatching { notify.launch(Manifest.permission.POST_NOTIFICATIONS) }
                .onFailure { message("可在应用内查看进度") }
        }
    }
    fun parseLink(url: String) {
        prefs.edit { putString("lastLink", Links.fingerprint(url)) }
        downloads.preview(url)
        if (editing || state.importing || openAfterImport) {
            message("已开始解析，请稍后在下载页查看")
        } else {
            settings = false
            dismissPreview()
            page = Page.Downloads
        }
    }
    fun launchEditor(id: String) {
        if (opening || editing || queue.state.value.importing) return
        autoEdit = null
        opening = true
        scope.launch {
            try {
                val videoId = downloads.openEditor(id, queue)
                if (videoId != null && !editing && !settings && page == Page.Downloads && !openAfterImport && previewId == null) {
                    editingWork = videoId
                    editing = true
                }
            } finally { opening = false }
        }
    }
    LaunchedEffect(shares) {
        shares.collect { link ->
            if (link.isBlank()) message("分享内容中没有可用的公开链接")
            else { shared = true; detected = link }
        }
    }
    LaunchedEffect(lifecycle, focused, autoLinks, editing, settings, previewId) {
        if (lifecycle == Lifecycle.State.RESUMED && focused && autoLinks && !editing && !settings &&
            previewId == null && detected == null && !state.importing && !openAfterImport && !opening
        ) {
            val url = clipboardLink(context) ?: return@LaunchedEffect
            if (prefs.getString("lastLink", null) != Links.fingerprint(url)) {
                shared = false
                detected = url
            }
        }
    }
    val next = rows.firstOrNull { it.id == autoEdit }
    LaunchedEffect(autoEdit, next?.phase, page, editing, lifecycle, settings, focused, state.importing, previewId) {
        if (next != null && next.phase == Phase.AVAILABLE && !editing && !settings && !state.importing &&
            page == Page.Downloads && focused && lifecycle == Lifecycle.State.RESUMED && detected == null && previewId == null
        ) launchEditor(next.id)
    }
    val selectVideos: () -> Unit = {
        runCatching {
            pick.launch(arrayOf("video/*", "image/gif", "application/x-matroska", "application/mp4"))
        }.onFailure { message("无法打开系统文件选择器，请检查文件管理应用") }
    }
    val selectResult: (ConversionTask, ResultOrigin) -> Unit = { task, origin ->
        previewOrigin = origin
        previewId = task.id
    }
    val settingsTriggers = remember {
        Page.entries.associateWith {
            SettingsTrigger { settings = true }
        }
    }
    LaunchedEffect(queue) { queue.messages.collect { message(it) } }
    LaunchedEffect(destinations) {
        destinations.collect { target ->
            // A notification must not discard edits that haven't been submitted yet.
            if (editing) {
                message("请先退出编辑，再查看${target.title}")
            } else {
                settings = false
                dismissPreview()
                openAfterImport = false
                page = target
            }
        }
    }
    LaunchedEffect(openAfterImport) {
        if (openAfterImport) {
            // Read the authoritative value even if the picker paused lifecycle-aware collection.
            val batch = queue.state.first { !it.importing }
            openAfterImport = false
            val work = reeditFrom
            reeditFrom = null
            if (batch.videos.size > (work ?: 0) && page == Page.Studio && !settings && previewId == null) {
                editingWork = if (work == null) null else batch.videos.last().id
                editing = true
            }
        }
    }
    LaunchedEffect(editing, state.videos.isEmpty()) {
        if (editing && queue.state.value.videos.isEmpty() && !queue.state.value.importing) {
            editing = false
            message("素材已失效，请重新选择文件")
        }
    }

    val selected = state.history.firstOrNull { it.id == previewId }?.mediaResult()
        ?: originals.firstOrNull { it.id == previewId }?.mediaResult()
    LaunchedEffect(previewId, selected) {
        if (previewId != null && selected == null) dismissPreview()
    }
    BackHandler(!editing && !settings && selected == null && page != Page.Studio) {
        dismissPreview()
        page = Page.Studio
    }
    FrameTheme(window, appearance, dynamic) { bars ->
        detected?.let { url ->
            ConfirmLink(url, shared, onIgnore = {
                prefs.edit { putString("lastLink", Links.fingerprint(url)) }
                detected = null
            }, onParse = { detected = null; parseLink(url) })
        }
        Surface(Modifier.fillMaxSize().onGloballyPositioned { contentPosition = it.positionInRoot() }) {
            val screen = if (editing && state.videos.isNotEmpty()) Screen.Editor else Screen.Main
            ScreenTransition(screen) { destination ->
                when (destination) {
                    Screen.Editor -> if (editing) Box {
                        // A work opened from History must never export other pending selections.
                        val batch = state.videos.filter { editingWork == null || it.id == editingWork }
                        EditorScreen(batch, {
                            if (page == Page.Downloads) editingWork?.let(queue::removeVideo)
                            editing = false
                            editingWork = null
                        }, { requests ->
                            if (editing && requests.isNotEmpty()) {
                                editing = false
                                pageState.removeState(Page.Tasks.name)
                                page = Page.Tasks
                                queue.enqueue(requests)
                                val single = editingWork
                                editingWork = null
                                if (single != null) queue.removeVideo(single) else queue.clearVideos()
                                requestNotifications()
                            }
                        })
                        SnackbarHost(snackbars, Modifier.align(Alignment.TopCenter).safeDrawingPadding())
                    }
                    Screen.Main -> Scaffold(
                        modifier = Modifier.activeDuringTransition(!settings && previewId == null),
                        contentWindowInsets = WindowInsets.safeDrawing,
                        snackbarHost = { SnackbarHost(snackbars) },
                        bottomBar = {
                            NavigationBar {
                                Page.entries.forEach { tab ->
                                    NavigationBarItem(
                                        selected = tab == page,
                                        onClick = { page = tab },
                                        icon = {
                                            val count = when (tab) {
                                                Page.Tasks -> state.tasks.count { it.active }
                                                Page.Downloads -> rows.count { it.active || it.phase == Phase.AVAILABLE || it.phase == Phase.PAUSED }
                                                else -> 0
                                            }
                                            TabIcon(tab, tab == page, count)
                                        },
                                        label = { Text(tab.title) },
                                    )
                                }
                            }
                        },
                    ) { insets ->
                        Box(
                            Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            AnimatedContent(
                                page,
                                Modifier.widthIn(max = 720.dp).fillMaxSize().clipToBounds(),
                                transitionSpec = { pageSlide() },
                                label = "main pages",
                            ) { tab ->
                                Box(Modifier.fillMaxSize().activeDuringTransition(tab == page)) {
                                    pageState.SaveableStateProvider(tab.name) {
                                        val trigger = settingsTriggers.getValue(tab)
                                        when (tab) {
                                            Page.Studio -> StudioScreen(
                                                state, selectVideos, trigger,
                                                edit = { editing = true },
                                                remove = queue::removeVideo,
                                                cancelImport = {
                                                    openAfterImport = false
                                                    queue.cancelImport()
                                                },
                                                showTasks = { page = Page.Tasks },
                                                showDownloads = { page = Page.Downloads },
                                                showHistory = { page = Page.History },
                                                preview = selectResult,
                                                selectedId = selected?.id,
                                            )
                                            Page.Downloads -> DownloadsScreen(
                                                rows, downloads, trigger, ::parseLink, originals, selected?.id,
                                                preview = { item, origin ->
                                                    if (!opening) {
                                                        autoEdit = null
                                                        previewOrigin = origin
                                                        previewId = item.id
                                                    }
                                                },
                                                start = { id, edit, save ->
                                                    if (edit) autoEdit = id
                                                    downloads.start(id, edit, save)
                                                    requestNotifications()
                                                },
                                                edit = ::launchEditor, canEdit = !state.importing && !opening,
                                            )
                                            Page.Tasks -> TasksScreen(
                                                state, queue, trigger, selectResult,
                                                selectedId = selected?.id,
                                                create = { page = Page.Studio },
                                            )
                                            Page.History -> HistoryScreen(
                                                state.history, queue, trigger, selectResult,
                                                create = { page = Page.Studio },
                                                selectedId = selected?.id,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            SettingsLayer(settings, settingsTriggers.getValue(page)) { revealed ->
                SettingsScreen(
                    appearance, dynamic, bars, active = settings,
                    autoLinks = autoLinks, setAutoLinks = {
                        autoLinks = it
                        prefs.edit { putBoolean("autoLinks", it) }
                    },
                    onAppearance = {
                        appearance = it
                        prefs.edit().putString("mode", it.name).apply()
                    },
                    onDynamic = {
                        dynamic = it
                        prefs.edit().putBoolean("dynamic", it).apply()
                    },
                    onBack = {
                        settings = false
                    },
                )
            }
            val origin = previewOrigin
            if (selected != null && origin != null) {
                val original = selected.download
                val editPreview: suspend () -> Unit = edit@{
                    val uri = selected.outputUri ?: return@edit
                    if (original != null) {
                        val info = GifEngine.probe(context, uri)
                        if (previewId != original.id || editing || queue.state.value.importing) return@edit
                        editingWork = queue.addSavedOriginal(ImportedVideo(original.id, uri, original.filename, info))
                        dismissPreview()
                        editing = true
                    } else {
                        dismissPreview()
                        page = Page.Studio
                        reeditFrom = state.videos.size
                        queue.importVideos(listOf(uri))
                        openAfterImport = true
                    }
                }
                ResultPreview(selected, queue, origin, contentPosition,
                    edit = if (state.importing || opening || openAfterImport) null else editPreview,
                    forget = { if (original == null) queue.removeTask(selected.id) else downloads.forget(original) },
                    close = ::dismissPreview,
                )
            }
        }
    }
}
