package io.github.alagga.gonesmart

/** Only GoneSmart's hidden-root appearance differs from native Files. */
internal object NativeQuickNavAppearancePolicy {
    enum class Transition { ROOT_APPEAR, NATIVE_DIFF }

    fun select(
        retainedItems: Int,
        forward: Boolean,
        allowRootAppearance: Boolean
    ): Transition = if (forward && retainedItems == 0 && allowRootAppearance) {
        Transition.ROOT_APPEAR
    } else Transition.NATIVE_DIFF
}
