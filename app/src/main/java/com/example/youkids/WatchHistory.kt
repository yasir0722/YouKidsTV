package com.example.youkids

/** What this TV remembers about one video. Timestamps of 0 mean "never". */
internal data class WatchEntry(
    val videoId: Long,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val lastWatchedAtMs: Long = 0L,
    val favouritedAtMs: Long = 0L,
) {
    val isFavourite: Boolean
        get() = favouritedAtMs > 0L

    val isWatched: Boolean
        get() = lastWatchedAtMs > 0L

    /** Only long videos resume, and only away from their very start and end. */
    val canResume: Boolean
        get() = durationMs > WatchHistory.LONG_VIDEO_MS &&
            positionMs >= WatchHistory.MIN_RESUME_POSITION_MS &&
            remainingMs > WatchHistory.END_MARGIN_MS

    val remainingMs: Long
        get() = (durationMs - positionMs).coerceAtLeast(0L)
}

/** Immutable watch history and favourites; [WatchHistoryStore] keeps it on the device. */
internal class WatchHistory(entries: Collection<WatchEntry> = emptyList()) {
    private val entriesById = entries.associateBy(WatchEntry::videoId)

    fun entry(videoId: Long): WatchEntry? = entriesById[videoId]

    fun isFavourite(videoId: Long): Boolean = entry(videoId)?.isFavourite == true

    /** Where to start [videoId], or 0 to play from the beginning. */
    fun resumePositionMs(videoId: Long): Long =
        entry(videoId)?.takeIf(WatchEntry::canResume)?.positionMs ?: 0L

    fun withProgress(videoId: Long, positionMs: Long, durationMs: Long, nowMs: Long): WatchHistory {
        val entry = entry(videoId) ?: WatchEntry(videoId)
        // A video opened by mistake and closed again has not been watched.
        if (!entry.isWatched && positionMs < MIN_WATCHED_MS) return this
        return with(
            entry.copy(
                positionMs = positionMs,
                durationMs = durationMs,
                lastWatchedAtMs = nowMs,
            ),
        )
    }

    fun withFinished(videoId: Long, nowMs: Long): WatchHistory =
        with(
            (entry(videoId) ?: WatchEntry(videoId)).copy(positionMs = 0L, lastWatchedAtMs = nowMs),
        )

    fun withFavouriteToggled(videoId: Long, nowMs: Long): WatchHistory {
        val entry = entry(videoId) ?: WatchEntry(videoId)
        return with(entry.copy(favouritedAtMs = if (entry.isFavourite) 0L else nowMs))
    }

    fun continueWatching(movies: List<Movie>): List<Movie> =
        select(movies, WatchEntry::lastWatchedAtMs, WatchEntry::canResume)

    fun favourites(movies: List<Movie>): List<Movie> =
        select(movies, WatchEntry::favouritedAtMs, WatchEntry::isFavourite)

    /** Watched videos, except those still waiting in [continueWatching]. */
    fun watchAgain(movies: List<Movie>): List<Movie> =
        select(movies, WatchEntry::lastWatchedAtMs) { it.isWatched && !it.canResume }
            .take(MAX_WATCH_AGAIN)

    fun encode(): String =
        entriesById.values.joinToString("\n") { entry ->
            listOf(
                entry.videoId,
                entry.positionMs,
                entry.durationMs,
                entry.lastWatchedAtMs,
                entry.favouritedAtMs,
            ).joinToString(",")
        }

    /** Newest first, skipping videos that are no longer in the catalogue. */
    private fun select(
        movies: List<Movie>,
        newestBy: (WatchEntry) -> Long,
        matches: (WatchEntry) -> Boolean,
    ): List<Movie> {
        val moviesById = movies.associateBy(Movie::id)
        return entriesById.values
            .filter(matches)
            .sortedByDescending(newestBy)
            .mapNotNull { moviesById[it.videoId] }
    }

    private fun with(entry: WatchEntry): WatchHistory {
        val updated = entriesById + (entry.videoId to entry)
        val (keep, others) = updated.values.partition(WatchEntry::isFavourite)
        return WatchHistory(
            keep + others
                .filter(WatchEntry::isWatched)
                .sortedByDescending(WatchEntry::lastWatchedAtMs)
                .take(MAX_REMEMBERED),
        )
    }

    companion object {
        /** Videos longer than this can be continued where they stopped. */
        const val LONG_VIDEO_MS = 20 * 60_000L
        const val MIN_RESUME_POSITION_MS = 60_000L
        const val END_MARGIN_MS = 60_000L
        const val MIN_WATCHED_MS = 30_000L
        const val MAX_WATCH_AGAIN = 20
        private const val MAX_REMEMBERED = 300
        private const val FIELD_COUNT = 5

        /** Unreadable lines are dropped rather than losing the whole history. */
        fun decode(text: String): WatchHistory =
            WatchHistory(
                text.lineSequence().mapNotNull { line ->
                    val fields = line.split(',').mapNotNull(String::toLongOrNull)
                    if (fields.size != FIELD_COUNT) return@mapNotNull null
                    WatchEntry(fields[0], fields[1], fields[2], fields[3], fields[4])
                }.toList(),
            )
    }
}

/**
 * Turns player status updates into history changes for one playback of one video.
 * Players briefly report the start of the video before a resume takes effect, so nothing
 * is recorded until playback reaches [resumeFromMs]; otherwise it would erase that position.
 */
internal class WatchProgressTracker(
    private val videoId: Long,
    private val resumeFromMs: Long,
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    private val update: ((WatchHistory) -> WatchHistory) -> Unit,
) {
    private var reachedResumePoint = resumeFromMs <= 0L
    private var latest: Pair<Long, Long>? = null
    private var lastSavedAtMs: Long? = null

    fun onProgress(positionMs: Long, durationMs: Long, elapsedMs: Long) {
        if (durationMs <= 0L || positionMs < 0L) return
        if (!reachedResumePoint) {
            if (positionMs < resumeFromMs - RESUME_TOLERANCE_MS) return
            reachedResumePoint = true
        }
        latest = positionMs to durationMs
        val lastSaved = lastSavedAtMs
        if (lastSaved == null || elapsedMs - lastSaved >= SAVE_INTERVAL_MS) {
            lastSavedAtMs = elapsedMs
            flush()
        }
    }

    fun onEnded() {
        latest = null
        update { it.withFinished(videoId, wallClockMs()) }
    }

    /** Saves the newest position now, for when playback is about to stop. */
    fun flush() {
        val (positionMs, durationMs) = latest ?: return
        update { it.withProgress(videoId, positionMs, durationMs, wallClockMs()) }
    }

    companion object {
        const val SAVE_INTERVAL_MS = 5_000L
        private const val RESUME_TOLERANCE_MS = 5_000L
    }
}
