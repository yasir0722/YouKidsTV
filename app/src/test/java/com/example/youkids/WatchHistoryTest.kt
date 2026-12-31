package com.example.youkids

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchHistoryTest {
    private val minute = 60_000L
    private val movies = (1L..3L).map { Movie(id = it) }

    private fun ids(movies: List<Movie>) = movies.map(Movie::id)

    @Test
    fun onlyVideosLongerThanTwentyMinutesResume() {
        val history = WatchHistory()
            .withProgress(1L, 5 * minute, 20 * minute, nowMs = 1L)
            .withProgress(2L, 5 * minute, 20 * minute + 1, nowMs = 2L)

        assertEquals(0L, history.resumePositionMs(1L))
        assertEquals(5 * minute, history.resumePositionMs(2L))
        assertEquals(listOf(2L), ids(history.continueWatching(movies)))
        assertEquals(listOf(1L), ids(history.watchAgain(movies)))
    }

    @Test
    fun longVideoRestartsNearItsStartOrEndAndAfterFinishing() {
        val history = WatchHistory()

        assertEquals(0L, history.withProgress(1L, minute - 1, 60 * minute, 1L).resumePositionMs(1L))
        assertEquals(0L, history.withProgress(1L, 59 * minute, 60 * minute, 1L).resumePositionMs(1L))

        val finished = history
            .withProgress(1L, 30 * minute, 60 * minute, 1L)
            .withFinished(1L, 2L)
        assertEquals(0L, finished.resumePositionMs(1L))
        assertEquals(listOf(1L), ids(finished.watchAgain(movies)))
    }

    @Test
    fun brieflyOpenedVideoIsNotWatched() {
        val history = WatchHistory().withProgress(1L, 29_999L, 5 * minute, 1L)

        assertTrue(history.watchAgain(movies).isEmpty())
    }

    @Test
    fun rowsAreNewestFirstAndSkipVideosThatLeftTheCatalogue() {
        val history = WatchHistory()
            .withProgress(1L, minute, 5 * minute, 1L)
            .withProgress(99L, minute, 5 * minute, 2L)
            .withProgress(3L, minute, 5 * minute, 3L)

        assertEquals(listOf(3L, 1L), ids(history.watchAgain(movies)))
    }

    @Test
    fun favouriteTogglesWithoutLosingProgress() {
        val watched = WatchHistory().withProgress(1L, 30 * minute, 60 * minute, 1L)
        val favourite = watched.withFavouriteToggled(1L, 2L)

        assertEquals(listOf(1L), ids(favourite.favourites(movies)))
        val removed = favourite.withFavouriteToggled(1L, 3L)
        assertFalse(removed.isFavourite(1L))
        assertEquals(30 * minute, removed.resumePositionMs(1L))
    }

    @Test
    fun favouritesSurviveWhenOldHistoryIsTrimmed() {
        var history = WatchHistory().withFavouriteToggled(1L, 1L)
        (1_000L..1_400L).forEach { history = history.withProgress(it, minute, 5 * minute, it) }

        assertTrue(history.isFavourite(1L))
        assertEquals(null, history.entry(1_000L))
        assertTrue(history.entry(1_400L) != null)
    }

    @Test
    fun savedHistoryIsReadBackAndDamagedLinesAreIgnored() {
        val history = WatchHistory()
            .withProgress(1L, 30 * minute, 60 * minute, 5L)
            .withFavouriteToggled(2L, 6L)

        val restored = WatchHistory.decode(history.encode() + "\nbroken,1\n")

        assertEquals(history.entry(1L), restored.entry(1L))
        assertEquals(history.entry(2L), restored.entry(2L))
        assertTrue(WatchHistory.decode("").watchAgain(movies).isEmpty())
    }

    @Test
    fun trackerKeepsSavedPositionUntilPlaybackReachesIt() {
        var history = WatchHistory().withProgress(1L, 30 * minute, 60 * minute, 1L)
        val tracker = WatchProgressTracker(1L, 30 * minute, { 2L }) { history = it(history) }

        tracker.onProgress(0L, 60 * minute, 0L)
        tracker.flush()
        assertEquals(30 * minute, history.resumePositionMs(1L))

        tracker.onProgress(30 * minute, 60 * minute, 1_000L)
        tracker.onProgress(31 * minute, 60 * minute, 2_000L)
        assertEquals(30 * minute, history.resumePositionMs(1L))
        tracker.flush()
        assertEquals(31 * minute, history.resumePositionMs(1L))
    }

    @Test
    fun trackerDoesNotRestoreAPositionAfterTheVideoEnds() {
        var history = WatchHistory()
        val tracker = WatchProgressTracker(1L, 0L, { 1L }) { history = it(history) }

        tracker.onProgress(30 * minute, 60 * minute, 0L)
        tracker.onEnded()
        tracker.flush()

        assertEquals(0L, history.resumePositionMs(1L))
    }
}
