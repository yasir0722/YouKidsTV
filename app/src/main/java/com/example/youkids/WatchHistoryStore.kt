package com.example.youkids

import android.content.Context

/** Keeps the watch history and favourites on this TV only; nothing is sent to Afterlight. */
internal class WatchHistoryStore(context: Context) {
    private val preferences =
        context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    fun load(): WatchHistory =
        WatchHistory.decode(preferences.getString(KEY_HISTORY, null).orEmpty())

    /** Call on the main thread: this reads, changes and writes the whole history. */
    fun update(change: (WatchHistory) -> WatchHistory): WatchHistory {
        val updated = change(load())
        preferences.edit().putString(KEY_HISTORY, updated.encode()).apply()
        return updated
    }

    /** Returns true when the video is a favourite afterwards. */
    fun toggleFavourite(videoId: Long): Boolean =
        update { it.withFavouriteToggled(videoId, System.currentTimeMillis()) }
            .isFavourite(videoId)

    private companion object {
        const val PREFERENCES_NAME = "watch_history"
        const val KEY_HISTORY = "history"
    }
}
