package com.example.youkids

data class VideoTag(
    val name: String,
    val videoCount: Int,
    /** The "All videos" card that resets the grid to its default content. */
    val showsAll: Boolean = false,
)
