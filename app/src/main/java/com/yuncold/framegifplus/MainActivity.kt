// Copyright © 2026 yuncold
// SPDX-License-Identifier: GPL-3.0-only

package com.yuncold.framegifplus

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.yuncold.framegifplus.ui.FrameGifApp
import com.yuncold.framegifplus.ui.Page
import com.yuncold.framegifplus.download.Links
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow

class MainActivity : ComponentActivity() {
    private val navigation = Channel<Page>(Channel.CONFLATED)
    private val destinations = navigation.receiveAsFlow()
    private val sharedLinks = Channel<String>(Channel.CONFLATED)
    private val shares = sharedLinks.receiveAsFlow()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        if (savedInstanceState == null) handleNotification(intent)
        setContent { FrameGifApp(window, destinations, shares) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotification(intent)
    }

    private fun handleNotification(intent: Intent) {
        if (intent.action == Intent.ACTION_SEND) {
            val value = runCatching { Links.first(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)) }.getOrNull()
            sharedLinks.trySend(value.orEmpty())
            setIntent(Intent(this, MainActivity::class.java))
            return
        }
        when (intent.getStringExtra("com.yuncold.framegifplus.OPEN_TAB")) {
            "downloads" -> navigation.trySend(Page.Downloads)
            "queue" -> navigation.trySend(Page.Tasks)
            "history" -> navigation.trySend(Page.History)
        }
    }
}
