package com.example.youkids

import android.net.Uri
import android.media.PlaybackParams
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.leanback.app.VideoSupportFragment
import androidx.leanback.app.VideoSupportFragmentGlueHost
import androidx.leanback.media.MediaPlayerAdapter
import androidx.leanback.media.PlaybackGlue
import androidx.leanback.media.PlaybackTransportControlGlue
import androidx.leanback.widget.PlaybackControlsRow
import android.widget.Toast
import java.io.IOException

/** Handles video playback with media controls. */
class PlaybackVideoFragment : VideoSupportFragment() {

    private lateinit var mTransportControlGlue: PlaybackTransportControlGlue<MediaPlayerAdapter>
    private val playbackPreferences by lazy { PlaybackPreferences(requireContext()) }
    private var watchProgress: WatchProgressTracker? = null
    private val progressHandler = Handler(Looper.getMainLooper())
    private val recordProgressTask = object : Runnable {
        override fun run() {
            recordProgress()
            progressHandler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val movie = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            activity?.intent?.getSerializableExtra(
                DetailsActivity.MOVIE,
                Movie::class.java
            )
        } else {
            @Suppress("DEPRECATION")
            activity?.intent?.getSerializableExtra(DetailsActivity.MOVIE) as? Movie
        }

        if (movie == null) {
            showPlaybackError()
            return
        }

        val watchHistoryStore = WatchHistoryStore(requireContext())
        val resumeFromMs = watchHistoryStore.load().resumePositionMs(movie.id)
        watchProgress = WatchProgressTracker(movie.id, resumeFromMs) { change ->
            watchHistoryStore.update(change)
        }
        var resumed = false

        val title = movie.title
        val description = movie.description

        val glueHost = VideoSupportFragmentGlueHost(this@PlaybackVideoFragment)
        val playerAdapter = MediaPlayerAdapter(context)
        playerAdapter.setRepeatAction(PlaybackControlsRow.RepeatAction.INDEX_NONE)

        mTransportControlGlue = PlaybackTransportControlGlue(getActivity(), playerAdapter)
        mTransportControlGlue.host = glueHost
        mTransportControlGlue.title = title
        mTransportControlGlue.subtitle = description
        mTransportControlGlue.addPlayerCallback(object : PlaybackGlue.PlayerCallback() {
            override fun onPreparedStateChanged(glue: PlaybackGlue) {
                if (glue.isPrepared) {
                    playerAdapter.mediaPlayer.playbackParams =
                        PlaybackParams().setSpeed(playbackPreferences.playbackSpeed)
                    selectPreferredTracks(playerAdapter.mediaPlayer)
                    if (resumeFromMs > 0L && !resumed) playerAdapter.seekTo(resumeFromMs)
                    resumed = true
                }
            }

            override fun onPlayCompleted(glue: PlaybackGlue) {
                watchProgress?.onEnded()
                (activity as? PlaybackActivity)?.showVideoSuggestions()
            }
        })

        if (movie.sourceType == "telegram") {
            Thread({
                try {
                    val videoUrl = VideoLibraryRepository().playbackUrl(movie.id)
                    Handler(Looper.getMainLooper()).post {
                        if (!isAdded) return@post
                        playerAdapter.setDataSource(Uri.parse(videoUrl))
                        mTransportControlGlue.playWhenPrepared()
                    }
                } catch (exception: IOException) {
                    android.util.Log.e(TAG, "Unable to get the video playback URL", exception)
                    Handler(Looper.getMainLooper()).post { showPlaybackError() }
                }
            }, "video-playback-url").start()
        } else {
            val videoUrl = movie.videoUrl
            if (videoUrl.isNullOrBlank()) {
                showPlaybackError()
                return
            }
            playerAdapter.setDataSource(Uri.parse(videoUrl))
            mTransportControlGlue.playWhenPrepared()
        }
    }

    override fun onResume() {
        super.onResume()
        progressHandler.postDelayed(recordProgressTask, PROGRESS_INTERVAL_MS)
    }

    override fun onPause() {
        super.onPause()
        progressHandler.removeCallbacks(recordProgressTask)
        recordProgress()
        watchProgress?.flush()
        pausePlayback()
    }

    private fun recordProgress() {
        if (!::mTransportControlGlue.isInitialized || !mTransportControlGlue.isPlaying) return
        val adapter = mTransportControlGlue.playerAdapter
        watchProgress?.onProgress(
            adapter.currentPosition,
            adapter.duration,
            SystemClock.elapsedRealtime(),
        )
    }

    fun pausePlayback(): Boolean {
        if (!::mTransportControlGlue.isInitialized || !mTransportControlGlue.isPlaying) {
            return false
        }
        mTransportControlGlue.pause()
        return true
    }

    fun resumePlayback() {
        if (::mTransportControlGlue.isInitialized) {
            mTransportControlGlue.play()
        }
    }

    private fun showPlaybackError() {
        Toast.makeText(context, R.string.playback_unavailable, Toast.LENGTH_LONG).show()
        activity?.finish()
    }

    private fun selectPreferredTracks(player: MediaPlayer) {
        val tracks = player.trackInfo
        val preferredAudioLanguage = playbackPreferences.audioLanguage
        val preferredSubtitleLanguage = playbackPreferences.subtitleLanguage
        val subtitleTrackTypes = setOf(
            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT,
            MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE,
        )

        if (preferredAudioLanguage != PlaybackPreferences.LANGUAGE_ORIGINAL) {
            val audioTrack = tracks.indices.firstOrNull { index ->
                tracks[index].trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO &&
                    tracks[index].language.matchesLanguage(preferredAudioLanguage)
            }
            if (audioTrack != null) player.selectTrack(audioTrack)
        }

        tracks.indices
            .filter { tracks[it].trackType in subtitleTrackTypes }
            .forEach(player::deselectTrack)

        if (preferredSubtitleLanguage != PlaybackPreferences.LANGUAGE_OFF) {
            val subtitleTrack = tracks.indices.firstOrNull { index ->
                tracks[index].trackType in subtitleTrackTypes &&
                    tracks[index].language.matchesLanguage(preferredSubtitleLanguage)
            }
            if (subtitleTrack != null) player.selectTrack(subtitleTrack)
        }
    }

    private fun String?.matchesLanguage(language: String): Boolean =
        !this.isNullOrBlank() &&
            (equals(language, ignoreCase = true) ||
                startsWith("$language-", ignoreCase = true) ||
                startsWith("${language}_", ignoreCase = true))

    companion object {
        private const val TAG = "PlaybackVideoFragment"
        private const val PROGRESS_INTERVAL_MS = 1_000L
    }
}