package io.github.alagga.gonesmart

/** Pure geometry shared by live drawing and direct artwork hit-testing. */
internal data class WrappedStoryViewport(
    val width: Float,
    val height: Float,
    val left: Float,
    val top: Float,
    val scale: Float
) {
    fun isGenreHit(x: Float, y: Float): Boolean =
        (x - left) / scale in 55f..1020f &&
            (y - top) / scale in 1600f..1795f

    companion object {
        private const val WIDTH = 1080f
        private const val HEIGHT = 1920f

        fun export() = fit(WIDTH, HEIGHT, 0f, 0f)

        fun fit(width: Float, height: Float, topInset: Float, bottomInset: Float): WrappedStoryViewport {
            require(width > 0f && height > 0f)
            // Bound chrome insets on unusually short windows.
            val safeTop = topInset.coerceIn(0f, height * .2f)
            val safeBottom = bottomInset.coerceIn(0f, height * .3f)
            val contentHeight = height - safeTop - safeBottom
            val scale = minOf(width / WIDTH, contentHeight / HEIGHT)
            return WrappedStoryViewport(
                width, height, (width - WIDTH * scale) / 2f,
                safeTop + (contentHeight - HEIGHT * scale) / 2f, scale
            )
        }
    }
}
