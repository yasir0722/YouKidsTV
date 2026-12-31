package com.example.youkids

import java.util.Timer
import java.util.TimerTask

import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.leanback.app.BackgroundManager
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.ClassPresenterSelector
import androidx.leanback.widget.DiffCallback
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.HorizontalGridView
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.OnItemViewClickedListener
import androidx.leanback.widget.OnItemViewSelectedListener
import androidx.leanback.widget.Presenter
import androidx.leanback.widget.Row
import androidx.leanback.widget.RowPresenter
import androidx.core.content.ContextCompat
import android.util.DisplayMetrics
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import java.io.IOException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.Executors

import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition

/**
 * Loads a grid of cards with movies to browse.
 */
class MainFragment : BrowseSupportFragment() {
    private data class CatalogueFocus(
        val movieId: Long?,
        val videoTagName: String?,
        val rowId: Long?,
    )


    private val mHandler = Handler(Looper.getMainLooper())
    private val apiExecutor = Executors.newSingleThreadExecutor()
    private val homeRefreshPolicy = HomeRefreshPolicy()
    @Volatile private var homeForeground = false
    private lateinit var mBackgroundManager: BackgroundManager
    private var mDefaultBackground: Drawable? = null
    private lateinit var mMetrics: DisplayMetrics
    private var selectedVideoTitleView: TextView? = null
    private var mBackgroundTimer: Timer? = null
    private var mBackgroundUri: String? = null
    private var catalogueMovies: List<Movie> = emptyList()
    /** Tag whose videos fill the grid under the tag row; null shows the default videos. */
    private var previewTag: String? = null
    private var homeRowsAdapter: ArrayObjectAdapter? = null
    private var pendingPreviewTag: VideoTag? = null
    private val previewTagTask = Runnable {
        pendingPreviewTag?.let(::previewVideosForTag)
        pendingPreviewTag = null
    }
    private var selectedMovieId: Long? = null
    private var selectedVideoTagName: String? = null
    private var selectedRowId: Long? = null
    private val watchHistoryStore by lazy { WatchHistoryStore(requireContext()) }
    private var watchHistory = WatchHistory()
    private var pendingCatalogueMovies: List<Movie>? = null
    private var pendingCatalogueFetch = false
    private var pendingUpdateRelease: AppReleaseInfo? = null
    private var dismissedUpdateVersionCodeThisLaunch: Long? = null
    private var updateDialog: AlertDialog? = null
    var homeVideoId: Long? = null

    private val homeMaintenanceTask = Runnable { runHomeMaintenance() }

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        Log.i(TAG, "onCreate")
        super.onActivityCreated(savedInstanceState)

        prepareBackgroundManager()

        setupUIElements()

        loadRows()

        setupEventListeners()
    }

    override fun onDestroy() {
        homeForeground = false
        mHandler.removeCallbacks(homeMaintenanceTask)
        mHandler.removeCallbacks(previewTagTask)
        updateDialog?.dismiss()
        updateDialog = null
        super.onDestroy()
        Log.d(TAG, "onDestroy: " + mBackgroundTimer?.toString())
        mBackgroundTimer?.cancel()
        apiExecutor.shutdownNow()
    }

    override fun onResume() {
        super.onResume()
        homeForeground = true
        pendingCatalogueMovies?.let { movies ->
            pendingCatalogueMovies = null
            pendingCatalogueFetch = false
            applyCatalogue(movies, currentCatalogueFocus())
        }
        if (pendingCatalogueFetch) {
            pendingCatalogueFetch = false
            loadRows(preserveFocus = true)
        }
        // Playback may have changed the history or favourites.
        updatePersonalRows()
        pendingUpdateRelease?.let { release ->
            pendingUpdateRelease = null
            showUpdatePrompt(release)
        }
        runHomeMaintenance()
    }

    override fun onPause() {
        homeForeground = false
        mHandler.removeCallbacks(homeMaintenanceTask)
        super.onPause()
    }

    private fun prepareBackgroundManager() {

        mBackgroundManager = BackgroundManager.getInstance(activity)
        mBackgroundManager.attach(activity!!.window)
        mDefaultBackground = ContextCompat.getDrawable(context!!, R.drawable.default_background)
        mMetrics = resources.displayMetrics
    }

    private fun setupUIElements() {
        title = getString(R.string.browse_title)
        selectedVideoTitleView = requireActivity().findViewById(R.id.selected_video_title)
        // over title
        headersState = BrowseSupportFragment.HEADERS_ENABLED
        isHeadersTransitionOnBackEnabled = true

        // set fastLane (or headers) background color
        brandColor = ContextCompat.getColor(context!!, R.color.fastlane_background)
        hideSearchAffordance()
    }

    private fun hideSearchAffordance() {
        getTitleViewAdapter()?.getSearchAffordanceView()?.visibility = View.GONE
    }

    private fun loadRows(preserveFocus: Boolean = false) {
        val focusToRestore = if (preserveFocus) currentCatalogueFocus() else null
        apiExecutor.execute {
            try {
                val movies = VideoLibraryRepository().fetchVideos()
                mHandler.post {
                    if (!isAdded) return@post
                    applyCatalogue(movies, focusToRestore)
                    openHomeVideo(catalogueMovies)
                }

            } catch (exception: IOException) {
                Log.e(TAG, "Unable to load the video catalogue", exception)
                mHandler.post {
                    if (isAdded) showLoadError(getString(R.string.catalogue_load_failed))
                }
            }

        }
    }

    private fun applyCatalogue(
        movies: List<Movie>,
        focusToRestore: CatalogueFocus? = null,
    ) {
        val randomizedMovies = movies.shuffled()
        catalogueMovies = randomizedMovies
        MovieList.replace(randomizedMovies)
        publishHomeScreenChannel(randomizedMovies)

        if (randomizedMovies.isEmpty()) {
            showLoadError(getString(R.string.empty_catalogue))
            return
        }

        showHomeRows(randomizedMovies, focusToRestore)
    }

    private fun publishHomeScreenChannel(movies: List<Movie>) {
        try {
            HomeScreenChannelPublisher(requireContext().applicationContext).publish(movies)
        } catch (exception: SecurityException) {
            Log.e(TAG, "YouKids is not allowed to publish a home-screen channel", exception)
        } catch (exception: IllegalArgumentException) {
            Log.e(TAG, "The home-screen channel data is invalid", exception)
        }
    }

    private fun currentCatalogueFocus(): CatalogueFocus =
        CatalogueFocus(
            movieId = selectedMovieId,
            videoTagName = selectedVideoTagName,
            rowId = selectedRowId,
        )

    private fun hasCatalogueChanged(previous: List<Movie>, latest: List<Movie>): Boolean =
        previous.size != latest.size ||
            previous.associateBy(Movie::id) != latest.associateBy(Movie::id)

    private fun runHomeMaintenance() {
        if (!homeForeground || !isAdded) return

        val now = SystemClock.elapsedRealtime()
        if (homeRefreshPolicy.tryStartUpdateCheck(now)) {
            checkForUpdatesInBackground()
        }
        if (homeRefreshPolicy.tryStartCatalogueSync(now)) {
            syncCatalogueInBackground()
        }
        scheduleHomeMaintenance()
    }

    private fun scheduleHomeMaintenance() {
        mHandler.removeCallbacks(homeMaintenanceTask)
        if (!homeForeground || !isAdded) return

        val now = SystemClock.elapsedRealtime()
        val delayMs = minOf(
            homeRefreshPolicy.updateCheckDelayMs(now),
            homeRefreshPolicy.catalogueSyncDelayMs(now),
        ).coerceAtLeast(MIN_HOME_MAINTENANCE_DELAY_MS)
        mHandler.postDelayed(homeMaintenanceTask, delayMs)
    }

    private fun checkForUpdatesInBackground() {
        val appContext = requireContext().applicationContext
        try {
            apiExecutor.execute {
                if (!homeForeground) {
                    mHandler.post {
                        homeRefreshPolicy.cancelUpdateCheck()
                        scheduleHomeMaintenance()
                    }
                    return@execute
                }

                try {
                    val release = AppUpdateRepository(appContext).latestRelease()
                    mHandler.post {
                        homeRefreshPolicy.finishUpdateCheck()
                        if (!isAdded) return@post
                        if (release != null && release.versionCode > BuildConfig.VERSION_CODE) {
                            if (homeForeground) {
                                showUpdatePrompt(release)
                            } else {
                                pendingUpdateRelease = release
                            }
                        }
                        scheduleHomeMaintenance()
                    }
                } catch (exception: IOException) {
                    Log.e(TAG, "Unable to check for app updates automatically", exception)
                    mHandler.post {
                        homeRefreshPolicy.finishUpdateCheck()
                        scheduleHomeMaintenance()
                    }
                }
            }
        } catch (exception: RejectedExecutionException) {
            homeRefreshPolicy.cancelUpdateCheck()
            Log.e(TAG, "Unable to queue the automatic app update check", exception)
        }
    }

    private fun syncCatalogueInBackground() {
        val appContext = requireContext().applicationContext
        try {
            apiExecutor.execute {
                if (!homeForeground) {
                    mHandler.post {
                        homeRefreshPolicy.cancelCatalogueSync()
                        scheduleHomeMaintenance()
                    }
                    return@execute
                }

                try {
                    val result = AppUpdateRepository(appContext).refreshCatalogue()
                    val catalogueChanged =
                        result.created > 0 || result.updated > 0 || result.deleted > 0
                    if (catalogueChanged && !homeForeground) {
                        mHandler.post {
                            homeRefreshPolicy.finishCatalogueSync()
                            if (isAdded) pendingCatalogueFetch = true
                            scheduleHomeMaintenance()
                        }
                        return@execute
                    }
                    val movies = if (catalogueChanged) {
                        VideoLibraryRepository().fetchVideos()
                    } else {
                        null
                    }
                    mHandler.post {
                        homeRefreshPolicy.finishCatalogueSync()
                        if (!isAdded) return@post
                        if (movies != null && hasCatalogueChanged(catalogueMovies, movies)) {
                            if (homeForeground) {
                                applyCatalogue(movies, currentCatalogueFocus())
                            } else {
                                pendingCatalogueMovies = movies
                            }
                        }
                        scheduleHomeMaintenance()
                    }
                } catch (exception: CatalogueRefreshRateLimitedException) {
                    Log.i(
                        TAG,
                        "Automatic catalogue sync is rate-limited for ${exception.retryAfterSeconds} seconds",
                    )
                    mHandler.post {
                        homeRefreshPolicy.finishCatalogueSync()
                        scheduleHomeMaintenance()
                    }
                } catch (exception: IOException) {
                    Log.e(TAG, "Unable to sync the video catalogue automatically", exception)
                    mHandler.post {
                        homeRefreshPolicy.finishCatalogueSync()
                        scheduleHomeMaintenance()
                    }
                }
            }
        } catch (exception: RejectedExecutionException) {
            homeRefreshPolicy.cancelCatalogueSync()
            Log.e(TAG, "Unable to queue the automatic catalogue sync", exception)
        }
    }

    private fun showUpdatePrompt(release: AppReleaseInfo) {
        if (!isAdded ||
            !homeForeground ||
            !isResumed ||
            release.versionCode <= BuildConfig.VERSION_CODE ||
            dismissedUpdateVersionCodeThisLaunch == release.versionCode ||
            updateDialog?.isShowing == true
        ) {
            return
        }

        val dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.app_update_prompt_title)
            .setMessage(getString(R.string.app_update_prompt_message, release.versionName))
            .setPositiveButton(R.string.app_update_prompt_now) { _, _ ->
                dismissedUpdateVersionCodeThisLaunch = release.versionCode
                updateDialog = null
                startActivity(
                    Intent(requireContext(), AppUpdateActivity::class.java)
                        .putExtra(AppUpdateActivity.EXTRA_AUTO_DOWNLOAD_UPDATE, true),
                )
            }
            .setNegativeButton(R.string.app_update_prompt_later) { _, _ ->
                dismissedUpdateVersionCodeThisLaunch = release.versionCode
                updateDialog = null
            }
            .setOnCancelListener {
                dismissedUpdateVersionCodeThisLaunch = release.versionCode
                updateDialog = null
            }
            .create()
        updateDialog = dialog
        dialog.setOnDismissListener {
            if (updateDialog === dialog) updateDialog = null
        }
        dialog.show()
    }

    private fun applyUpdatedCatalogue(movies: List<Movie>) {
        applyCatalogue(movies, currentCatalogueFocus())
    }

    private fun openHomeVideo(movies: List<Movie>) {
        val videoId = homeVideoId ?: return
        homeVideoId = null
        val movie = movies.firstOrNull { it.id == videoId } ?: return
        startActivity(
            Intent(requireContext(), PlaybackActivity::class.java)
                .putExtra(DetailsActivity.MOVIE, movie),
        )
    }

    private fun showHomeRows(
        movies: List<Movie>,
        focusToRestore: CatalogueFocus? = null,
    ) {
        val presenterSelector = ClassPresenterSelector().apply {
            addClassPresenter(ListRow::class.java, ListRowPresenter())
            addClassPresenter(
                YouTubeGridRow::class.java,
                YouTubeGridRowPresenter(
                    isFavourite = { watchHistory.isFavourite(it.id) },
                    onLongPress = ::toggleFavourite,
                ),
            )
        }
        val rowsAdapter = ArrayObjectAdapter(presenterSelector)
        val tags = MovieList.tagsFor(movies)
        val tagAdapter = ArrayObjectAdapter(TagCardPresenter())
        if (tags.isEmpty()) {
            tagAdapter.add(VideoTag(getString(R.string.no_video_tags), 0))
        } else {
            tagAdapter.add(VideoTag(getString(R.string.all_videos_tag), movies.size, showsAll = true))
            tags.forEach(tagAdapter::add)
        }
        rowsAdapter.add(ListRow(HeaderItem(TAG_ROW_ID, getString(R.string.videos_row)), tagAdapter))

        // Keep the previewed tag across catalogue refreshes while it still has videos.
        if (previewTag?.let { MovieList.videosForTag(movies, it).isEmpty() } == true) {
            previewTag = null
        }
        rowsAdapter.add(videoGridRow(movies, previewTag))

        val youtubeMovies = movies.filter(::isYouTubeVideo)
        val otherMovies = movies.filterNot(::isYouTubeVideo)
        // Without YouTube videos the grid already shows every video, so skip the duplicate row.
        if (youtubeMovies.isNotEmpty() && otherMovies.isNotEmpty()) {
            addMovieRow(rowsAdapter, OTHER_ROW_ID, getString(R.string.other_videos_row), otherMovies)
        }
        addAppSettingsRow(rowsAdapter)
        homeRowsAdapter = rowsAdapter
        updatePersonalRows()
        adapter = rowsAdapter
        restoreHomeFocus(focusToRestore)
    }

    /** The grid under the tag row: the previewed tag's videos, or the default videos. */
    private fun videoGridRow(movies: List<Movie>, tag: String?): YouTubeGridRow {
        if (tag != null) {
            return YouTubeGridRow(
                HeaderItem(GRID_ROW_ID, getString(R.string.tagged_videos_row, tag)),
                MovieList.videosForTag(movies, tag),
            )
        }
        val youtubeMovies = movies.filter(::isYouTubeVideo)
        return if (youtubeMovies.isNotEmpty()) {
            YouTubeGridRow(HeaderItem(GRID_ROW_ID, getString(R.string.youtube_row)), youtubeMovies)
        } else {
            YouTubeGridRow(HeaderItem(GRID_ROW_ID, getString(R.string.all_videos_row)), movies)
        }
    }

    /** Debounced so moving quickly across tags does not rebuild the grid for each one. */
    private fun schedulePreviewForTag(tag: VideoTag) {
        pendingPreviewTag = tag
        mHandler.removeCallbacks(previewTagTask)
        mHandler.postDelayed(previewTagTask, TAG_PREVIEW_DELAY_MS)
    }

    private fun previewVideosForTag(tag: VideoTag) {
        if (!isAdded || tag.videoCount == 0) return
        val newTag = if (tag.showsAll) null else tag.name
        val rowsAdapter = homeRowsAdapter ?: return
        if (newTag == previewTag) return
        previewTag = newTag
        val gridPosition = gridRowPosition()
        rowsAdapter.replace(gridPosition, videoGridRow(catalogueMovies, newTag))
        // If the user already pressed Down into the grid, rebuilding it drops that focus.
        if (selectedPosition == gridPosition) restoreGridFocus(gridPosition, 0)
    }

    /** Adds, updates or removes the rows about this TV's own viewing, above the tag row. */
    private fun updatePersonalRows() {
        val rowsAdapter = homeRowsAdapter ?: return
        val previousFavourites = watchHistory.favourites(catalogueMovies)
        watchHistory = watchHistoryStore.load()
        val favourites = watchHistory.favourites(catalogueMovies)

        var position = 0
        listOf(
            Triple(
                CONTINUE_ROW_ID,
                R.string.continue_watching_row,
                watchHistory.continueWatching(catalogueMovies),
            ),
            Triple(FAVOURITES_ROW_ID, R.string.favourites_row, favourites),
            Triple(
                WATCH_AGAIN_ROW_ID,
                R.string.watch_again_row,
                watchHistory.watchAgain(catalogueMovies),
            ),
        ).forEach { (rowId, title, movies) ->
            val current = (rowsAdapter.get(position) as? ListRow)?.takeIf { it.id == rowId }
            when {
                movies.isEmpty() -> if (current != null) rowsAdapter.removeItems(position, 1)
                current != null -> {
                    (current.adapter as ArrayObjectAdapter).setItems(movies, MOVIE_DIFF)
                    position++
                }
                else -> {
                    val rowAdapter = ArrayObjectAdapter(personalCardPresenter())
                    movies.forEach(rowAdapter::add)
                    rowsAdapter.add(
                        position,
                        ListRow(HeaderItem(rowId, getString(title)), rowAdapter),
                    )
                    position++
                }
            }
        }

        if (favourites.toSet() != previousFavourites.toSet()) refreshGridCards()
    }

    /** Redraws the hearts on the grid's cards. */
    private fun refreshGridCards() {
        val gridView = rowsSupportFragment?.getRowViewHolder(gridRowPosition())?.view
        (gridView as? HorizontalGridView)?.adapter?.let { it.notifyItemRangeChanged(0, it.itemCount) }
    }

    private fun toggleFavourite(movie: Movie) {
        val isFavourite = watchHistoryStore.toggleFavourite(movie.id)
        Toast.makeText(
            requireContext(),
            if (isFavourite) R.string.favourite_added else R.string.favourite_removed,
            Toast.LENGTH_SHORT,
        ).show()
        updatePersonalRows()
    }

    private fun movieCardPresenter() = CardPresenter(
        isFavourite = { watchHistory.isFavourite(it.id) },
        onLongPress = ::toggleFavourite,
    )

    private fun personalCardPresenter() = YouTubeGridCardPresenter(
        isFavourite = { watchHistory.isFavourite(it.id) },
        onLongPress = ::toggleFavourite,
        badge = { movie ->
            watchHistory.entry(movie.id)?.takeIf(WatchEntry::canResume)?.let {
                getString(R.string.minutes_left, it.remainingMs / MILLIS_PER_MINUTE)
            }
        },
    )

    private fun gridRowPosition(): Int {
        val rowsAdapter = homeRowsAdapter ?: return 0
        return (0 until rowsAdapter.size())
            .firstOrNull { rowsAdapter.get(it) is YouTubeGridRow }
            ?: 0
    }

    private fun restoreHomeFocus(focus: CatalogueFocus?) {
        val rowsAdapter = homeRowsAdapter ?: return
        val rows = (0 until rowsAdapter.size()).map { rowsAdapter.get(it) as Row }
        val rowPosition = rows.indexOfFirst { it.id == focus?.rowId }
        if (rowPosition < 0) {
            // Start on this TV's own rows when it has any, otherwise on the video grid.
            restoreGridFocus(if (rows.first().id == TAG_ROW_ID) gridRowPosition() else 0, 0)
            return
        }

        val items: List<Any?> = when (val row = rows[rowPosition]) {
            is YouTubeGridRow -> YouTubeGrid(row.movies).rows.flatten()
            is ListRow -> (0 until row.adapter.size()).map(row.adapter::get)
            else -> emptyList()
        }
        val itemPosition = items.indexOfFirst { item ->
            when (item) {
                is Movie -> item.id == focus?.movieId
                is VideoTag -> item.name == focus?.videoTagName
                else -> false
            }
        }
        restoreGridFocus(rowPosition, itemPosition.coerceAtLeast(0))
    }

    private fun restoreGridFocus(rowPosition: Int, itemPosition: Int) {
        mHandler.post {
            if (!isAdded || !homeForeground) return@post
            setSelectedPosition(rowPosition, false, object : Presenter.ViewHolderTask() {
                override fun run(viewHolder: Presenter.ViewHolder) {
                    val gridView = when (viewHolder) {
                        is ListRowPresenter.ViewHolder -> viewHolder.gridView
                        else -> viewHolder.view as? HorizontalGridView
                    }
                    gridView?.setSelectedPosition(itemPosition)
                }
            })
        }
    }

    private fun addMovieRow(
        rowsAdapter: ArrayObjectAdapter,
        rowId: Long,
        title: String,
        movies: List<Movie>
    ) {
        val rowAdapter = ArrayObjectAdapter(movieCardPresenter())
        movies.forEach(rowAdapter::add)
        rowsAdapter.add(ListRow(HeaderItem(rowId, title), rowAdapter))
    }

    private fun addAppSettingsRow(rowsAdapter: ArrayObjectAdapter, rowId: Long = 3) {
        val settingsAdapter = ArrayObjectAdapter(AppSettingsCardPresenter())
        settingsAdapter.add(
            AppSettingsCard(
                getString(R.string.app_update_card_title),
                getString(R.string.app_update_card_description),
            ),
        )
        rowsAdapter.add(
            ListRow(
                HeaderItem(rowId, getString(R.string.app_settings_row)),
                settingsAdapter,
            ),
        )
    }

    private fun isYouTubeVideo(movie: Movie): Boolean =
        movie.provider.equals("youtube", ignoreCase = true) ||
            movie.sourceType.equals("youtube", ignoreCase = true)

    private fun showLoadError(message: String) {
        val fragmentManager = activity?.supportFragmentManager ?: return
        if (fragmentManager.isStateSaved) {
            // Another screen covers home, so nothing can be shown; load again on return.
            pendingCatalogueFetch = true
            return
        }
        val errorFragment = ErrorFragment()
        fragmentManager.beginTransaction()
            .add(R.id.main_browse_fragment, errorFragment)
            .commitNow()
        errorFragment.setErrorContent(message)
    }

    private fun setupEventListeners() {
        onItemViewClickedListener = ItemViewClickedListener()
        onItemViewSelectedListener = ItemViewSelectedListener()
    }

    private inner class ItemViewClickedListener : OnItemViewClickedListener {
        override fun onItemClicked(
            itemViewHolder: Presenter.ViewHolder,
            item: Any,
            rowViewHolder: RowPresenter.ViewHolder,
            row: Row
        ) {

            if (item is AppSettingsCard) {
                startActivityForResult(
                    Intent(context!!, AppUpdateActivity::class.java),
                    CATALOGUE_REFRESH_REQUEST,
                )
            } else if (item is Movie) {
                Log.d(TAG, "Item: " + item.toString())
                val intent = Intent(context!!, PlaybackActivity::class.java)
                intent.putExtra(DetailsActivity.MOVIE, item)
                startActivity(intent)
            } else if (item is VideoTag) {
                if (item.videoCount > 0) {
                    // The grid already previews this tag; OK jumps straight into it.
                    mHandler.removeCallbacks(previewTagTask)
                    pendingPreviewTag = null
                    previewVideosForTag(item)
                    restoreGridFocus(gridRowPosition(), 0)
                } else {
                    Toast.makeText(context!!, R.string.no_video_tags_hint, Toast.LENGTH_SHORT).show()
                }
            } else if (item is String) {
                if (item.contains(getString(R.string.error_fragment))) {
                    val intent = Intent(context!!, BrowseErrorActivity::class.java)
                    startActivity(intent)
                } else {
                    Toast.makeText(context!!, item, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private inner class ItemViewSelectedListener : OnItemViewSelectedListener {
        override fun onItemSelected(
            itemViewHolder: Presenter.ViewHolder?, item: Any?,
            rowViewHolder: RowPresenter.ViewHolder, row: Row
        ) {
            hideSearchAffordance()
            selectedMovieId = (item as? Movie)?.id
            selectedVideoTagName = (item as? VideoTag)?.name
            selectedRowId = row.id
            if (item is VideoTag) {
                schedulePreviewForTag(item)
            } else if (pendingPreviewTag != null) {
                // Left the tag row before the delay ran out: show that tag's videos now.
                mHandler.removeCallbacks(previewTagTask)
                previewTagTask.run()
            }
            // The small cards show their own title, and a backdrop would hide the row names.
            if (item is Movie && row.id == OTHER_ROW_ID) {
                val selectedTitle = item.title?.takeIf(String::isNotBlank)
                selectedVideoTitleView?.apply {
                    text = selectedTitle.orEmpty()
                    visibility = if (selectedTitle == null) View.GONE else View.VISIBLE
                }
                mBackgroundUri = item.backgroundImageUrl
                startBackgroundTimer()
            } else {
                selectedVideoTitleView?.visibility = View.GONE
            }
        }
    }

    private fun updateBackground(uri: String?) {
        val width = mMetrics.widthPixels
        val height = mMetrics.heightPixels
        Glide.with(context!!)
            .load(uri)
            .centerCrop()
            .error(mDefaultBackground)
            .into(
                object : CustomTarget<Drawable>(width, height) {
                    override fun onResourceReady(
                        drawable: Drawable,
                        transition: Transition<in Drawable>?
                    ) {
                        mBackgroundManager.drawable = drawable
                    }

                    override fun onLoadCleared(placeholder: Drawable?) {
                        // Unused
                    }
                })
        mBackgroundTimer?.cancel()
    }

    private fun startBackgroundTimer() {
        mBackgroundTimer?.cancel()
        mBackgroundTimer = Timer()
        mBackgroundTimer?.schedule(UpdateBackgroundTask(), BACKGROUND_UPDATE_DELAY.toLong())
    }

    private inner class UpdateBackgroundTask : TimerTask() {

        override fun run() {
            mHandler.post { updateBackground(mBackgroundUri) }
        }
    }

    companion object {
        private val TAG = "MainFragment"
        private const val CATALOGUE_REFRESH_REQUEST = 4101
        private const val MIN_HOME_MAINTENANCE_DELAY_MS = 1_000L
        private const val TAG_PREVIEW_DELAY_MS = 250L
        private const val TAG_ROW_ID = 0L
        private const val GRID_ROW_ID = 1L
        private const val OTHER_ROW_ID = 2L
        private const val CONTINUE_ROW_ID = 4L
        private const val FAVOURITES_ROW_ID = 5L
        private const val WATCH_AGAIN_ROW_ID = 6L
        private const val MILLIS_PER_MINUTE = 60_000L

        /** Always redraws kept cards, since their heart or remaining time may have changed. */
        private val MOVIE_DIFF = object : DiffCallback<Movie>() {
            override fun areItemsTheSame(oldItem: Movie, newItem: Movie) =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: Movie, newItem: Movie) = false
        }

        private val BACKGROUND_UPDATE_DELAY = 300
    }

    @Deprecated("Use Activity Result APIs when this screen is modernized.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == CATALOGUE_REFRESH_REQUEST && resultCode == Activity.RESULT_OK) {
            homeRefreshPolicy.recordManualCatalogueSync(SystemClock.elapsedRealtime())
            loadRows(preserveFocus = true)
        }
    }
}