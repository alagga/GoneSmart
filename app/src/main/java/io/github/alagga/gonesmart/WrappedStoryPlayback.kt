package io.github.alagga.gonesmart

/** Viewer-local state; neither navigation nor animation writes any GMMP state. */
internal class WrappedStoryPlayback(startAtSummary: Boolean) {
    private var introPending = !startAtSummary
    var controlsVisible = false
        private set

    /** The hint is shown once when entering a story, never when revisiting a card. */
    fun startPage(index: Int): Boolean {
        controlsVisible = false
        val showIntro = introPending && index == 0
        introPending = false
        return showIntro
    }

    /** Completion only unlocks controls; the current card remains on screen. */
    fun finishReveal() {
        controlsVisible = true
    }

    fun canToggleGenre(page: Int): Boolean =
        controlsVisible && page == WrappedStoryRenderer.SUMMARY_PAGE

    fun showGenreHint(page: Int, genreVisible: Boolean): Boolean =
        canToggleGenre(page) && !genreVisible

    companion object {
        const val PREVIEW_PAGE = 0

        /** Finger movement to the right advances, matching the first-card hint. */
        fun swipeOffset(deltaX: Float): Int = when {
            deltaX > 0f -> 1
            deltaX < 0f -> -1
            else -> 0
        }
    }
}
