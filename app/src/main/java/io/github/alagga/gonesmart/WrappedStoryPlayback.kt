package io.github.alagga.gonesmart

/** Viewer-local state; neither navigation nor animation writes any GMMP state. */
internal class WrappedStoryPlayback(startAtSummary: Boolean) {
    private var introPending = !startAtSummary
    var awaitingIntro = false
        private set
    var controlsVisible = false
        private set

    fun startPage(index: Int): Boolean {
        controlsVisible = false
        awaitingIntro = introPending && index == 0
        introPending = false
        return awaitingIntro
    }

    /** The intro is a tap-to-start gate, not a timer. */
    fun acknowledgeIntro(): Boolean {
        if (!awaitingIntro) return false
        awaitingIntro = false
        return true
    }

    fun finishReveal() {
        if (!awaitingIntro) controlsVisible = true
    }

    fun canToggleGenre(page: Int): Boolean =
        controlsVisible && page == WrappedStoryRenderer.SUMMARY_PAGE

    fun genreHintText(genreVisible: Boolean): String =
        if (genreVisible) "Tap to hide genre" else "Tap to show genre"

    companion object {
        const val PREVIEW_PAGE = 0

        /** Finger movement from right to left advances the story. */
        fun swipeOffset(deltaX: Float): Int = when {
            deltaX < 0f -> 1
            deltaX > 0f -> -1
            else -> 0
        }

        /** Onboarding accepts a stationary tap, not a drag in any direction. */
        fun isIntroTap(dx: Float, dy: Float, touchSlop: Float): Boolean =
            dx * dx + dy * dy <= touchSlop * touchSlop

        /** Taps and mostly vertical gestures never navigate. */
        fun navigationOffset(dx: Float, dy: Float, threshold: Float): Int =
            if (kotlin.math.abs(dx) > threshold &&
                kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f
            ) swipeOffset(dx) else 0
    }
}
