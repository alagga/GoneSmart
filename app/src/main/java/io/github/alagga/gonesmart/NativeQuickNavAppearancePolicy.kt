package io.github.alagga.gonesmart

/** Select only the special hidden-root and Smart layout paths. */
internal object NativeQuickNavAppearancePolicy {
    enum class Transition { ROOT_APPEAR, ISOLATED_FORWARD, NATIVE_DIFF }

    fun select(
        retainedItems: Int,
        forward: Boolean,
        allowRootAppearance: Boolean,
        isolateForwardLayout: Boolean
    ): Transition = when {
        forward && retainedItems == 0 && allowRootAppearance -> Transition.ROOT_APPEAR
        forward && retainedItems > 0 && isolateForwardLayout -> Transition.ISOLATED_FORWARD
        else -> Transition.NATIVE_DIFF
    }
}
