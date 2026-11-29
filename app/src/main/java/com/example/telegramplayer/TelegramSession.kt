package com.example.telegramplayer

import io.github.tdlibandroid.ktx.TdClient
import org.drinkless.tdlib.TdApi

/** Keeps the TDLib client alive while navigating between app screens. */
object TelegramSession {
    @Volatile var client: TdClient? = null
    @Volatile var ready: Boolean = false
    @Volatile var cachedChats: List<TdApi.Chat>? = null
}
