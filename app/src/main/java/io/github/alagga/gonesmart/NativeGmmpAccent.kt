package io.github.alagga.gonesmart

import android.graphics.Color
import android.os.Looper
import android.view.View
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/**
 * Shared read-only bridge to GMMP/Aesthetic's real live color stream.
 *
 * GMMP 4.2.1 APK: AestheticFab.onAttachedToWindow resolves colorValue by
 * qy0.i(com.afollestad.aesthetic.a, String, de3), then subscribes.
 * The former oy0 lookup was from a different obfuscated build; it cannot
 * resolve the dynamic stream on the installed 4.2.1 and fell back to stale
 * colorAccent (#ff8e0e00).
 *
 * Folder Move chrome and reused native MaterialDialogs must use the same live
 * host palette instead of Android's static colorAccent fallback, which can
 * retain an unrelated/red theme value on the tested GMMP skin.
 */
internal object NativeGmmpAccent {
    @Volatile
    private var lastObservedLiveColor: Int? = null

    /**
     * Last value actually emitted by GMMP's !mainColorAccent stream.
     *
     * Unlike the Aesthetic attr getter below, this is safe for dynamic
     * playlist-selection/dialog chrome on the tested GMMP skin: the attr
     * getter can still expose the stale red static colorAccent.
     */
    fun lastObserved(): Int? = lastObservedLiveColor

    /**
     * Legacy synchronous read of Aesthetic's colorAccent attribute.
     * Do not use this for dynamic GMMP selection/dialog chrome: on the
     * tested skin it can return the stale red static accent while
     * !mainColorAccent already has a different live value.
     */
    fun current(view: View): Int? =
        currentAttribute(view, "colorAccent")

    /**
     * GMMP's contextual bars/selection chrome follows its live primary
     * palette on the tested 4.2.1 skin. This is deliberately separate from
     * colorAccent, whose Aesthetic fallback is the stale red value seen in
     * the r13 device log.
     */
    fun currentPrimary(view: View): Int? =
        currentAttribute(view, "colorPrimary")

    private fun currentAttribute(view: View, name: String): Int? =
        runCatching {
            val (_, theme) = theme(view)
            val attr = view.resources.getIdentifier(
                name, "attr", view.context.packageName
            )
            require(attr != 0) { "GMMP $name attr unavailable" }
            val getter = theme.javaClass.declaredMethods.firstOrNull {
                it.name == "e" &&
                    it.parameterCount == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    it.returnType == Int::class.javaPrimitiveType
            }?.apply { isAccessible = true }
                ?: error("GMMP current palette getter unavailable")
            (getter.invoke(theme, attr) as? Number)
                ?.toInt()
                ?.takeIf(::isUsableColor)
        }.getOrNull()

    internal class Subscription(
        @Suppress("unused")
        private val observer: Any,
        private val disposables: MutableList<Any>
    ) {
        fun dispose() {
            disposables.toList().forEach { disposable ->
                runCatching {
                    disposable.javaClass.getMethod("b").invoke(disposable)
                }
            }
            disposables.clear()
        }
    }

    fun observe(
        view: View,
        onColor: (Int) -> Unit,
        onError: (Throwable?) -> Unit = {}
    ): Subscription? = observeAttribute(
        view = view,
        attributeName = "colorAccent",
        dynamicName = "!mainColorAccent",
        rememberVerifiedDynamic = true,
        onColor = onColor,
        onError = onError
    )

    /**
     * Structural 4.2.1 fallback for selection/dialog chrome. Unlike
     * [observe], this never labels the ordinary colorAccent observable as
     * !mainColorAccent. It follows Aesthetic's live colorPrimary stream.
     */
    fun observePrimary(
        view: View,
        onColor: (Int) -> Unit,
        onError: (Throwable?) -> Unit = {}
    ): Subscription? = observeAttribute(
        view = view,
        attributeName = "colorPrimary",
        dynamicName = null,
        rememberVerifiedDynamic = false,
        onColor = onColor,
        onError = onError
    )

    /** Strict, native-proven dynamic accent: no stale static fallback. */
    fun observeVerifiedDynamicAccent(
        view: View,
        onColor: (Int) -> Unit,
        onError: (Throwable?) -> Unit = {}
    ): Subscription? = observeAttribute(
        view = view,
        attributeName = "colorAccent",
        dynamicName = "!mainColorAccent",
        rememberVerifiedDynamic = true,
        requireVerifiedDynamic = true,
        onColor = onColor,
        onError = onError
    )

    /** The live widget's own verified gmDynamicColor name, not a guessed slot. */
    fun observeVerifiedNamedAccent(
        view: View,
        dynamicName: String,
        onColor: (Int) -> Unit,
        onError: (Throwable?) -> Unit = {}
    ): Subscription? = observeAttribute(
        view = view,
        attributeName = "colorAccent",
        dynamicName = dynamicName,
        rememberVerifiedDynamic = dynamicName == "!mainColorAccent",
        requireVerifiedDynamic = true,
        onColor = onColor,
        onError = onError
    )

    private fun dynamicResolver(
        loader: ClassLoader,
        themeType: Class<*>,
        fallbackType: Class<*>
    ): java.lang.reflect.Method? {
        // Exact APK-proven 4.2.1 owner, with unique typed contract.
        // Do not promote unrelated R8 aliases on an unknown runtime.
        val methods = loader.loadClass("qy0").declaredMethods.filter { candidate ->
            val p = candidate.parameterTypes
            Modifier.isStatic(candidate.modifiers) &&
                p.size == 3 &&
                p[0].isAssignableFrom(themeType) &&
                p[1] == String::class.java &&
                p[2].isAssignableFrom(fallbackType) &&
                p[2].isAssignableFrom(candidate.returnType)
        }
        return methods.singleOrNull()?.takeIf { it.name == "i" }
            ?.apply { isAccessible = true }
    }

    /** Same shape as the real binding; no theme invocation during self-test. */
    fun hasVerifiedDynamicResolver(loader: ClassLoader): Boolean =
        runCatching {
            dynamicResolver(loader, loader.loadClass("com.afollestad.aesthetic.a"),
                loader.loadClass("de3")) != null
        }.getOrDefault(false)

    private fun observeAttribute(
        view: View,
        attributeName: String,
        dynamicName: String?,
        rememberVerifiedDynamic: Boolean,
        requireVerifiedDynamic: Boolean = false,
        onColor: (Int) -> Unit,
        onError: (Throwable?) -> Unit
    ): Subscription? = runCatching {
        val (loader, theme) = theme(view)
        val attr = view.resources.getIdentifier(
            attributeName, "attr", view.context.packageName
        )
        require(attr != 0) { "GMMP $attributeName attr unavailable" }
        val fallback = theme.javaClass.getDeclaredMethod(
            "b", Int::class.javaPrimitiveType
        ).apply { isAccessible = true }
            .invoke(theme, attr)
            ?: error("GMMP $attributeName observable missing")

        val resolver = if (dynamicName == null) {
            null
        } else {
            val resolverMethod = dynamicResolver(
                loader, theme.javaClass, fallback.javaClass
            ) ?: error("GMMP Aesthetic dynamic resolver not uniquely verified")
            resolverMethod to resolverMethod.invoke(
                null, theme, dynamicName, fallback
            )
        }

        val observable = resolver?.second ?: fallback
        val verifiedDynamic = dynamicName != null && resolver != null
        if (requireVerifiedDynamic) {
            require(verifiedDynamic && resolver?.second != null) {
                "Unverified GMMP dynamic palette; stale theme fallback blocked"
            }
        }

        val subscribeCandidates = observable.javaClass.methods.filter {
            it.parameterCount == 1 &&
                it.parameterTypes[0].isInterface
        }
        val subscribe = subscribeCandidates.singleOrNull { it.name == "b" }
            ?: subscribeCandidates.singleOrNull()
            ?: error(
                "GMMP live palette subscribe boundary is not unique: " +
                    subscribeCandidates.joinToString(",") {
                        it.name + "(" + it.parameterTypes[0].name + ")"
                    }
            )
        val observerType = subscribe.parameterTypes.single()
        val disposables = arrayListOf<Any>()
        val listener = Proxy.newProxyInstance(
            observerType.classLoader, arrayOf(observerType)
        ) { _, callback, args ->
            val value = args?.firstOrNull()
            when {
                value is Number -> {
                    val color = value.toInt()
                    if (!isUsableColor(color)) {
                        return@newProxyInstance null
                    }
                    if (rememberVerifiedDynamic && verifiedDynamic) {
                        lastObservedLiveColor = color
                    }
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        onColor(color)
                    } else {
                        view.post { onColor(color) }
                    }
                }
                value is Throwable -> onError(value)
                value != null && callback.parameterCount == 1 -> {
                    val disposable = value.javaClass.methods.any {
                        it.parameterCount == 0 &&
                            it.returnType == java.lang.Void.TYPE
                    }
                    if (disposable) disposables.add(value)
                }
            }
            null
        }
        Subscription(listener, disposables).also {
            subscribe.isAccessible = true
            subscribe.invoke(observable, listener)
        }
    }.onFailure(onError).getOrNull()

    private fun theme(view: View): Pair<ClassLoader, Any> {
        val loader = view.context.classLoader
            ?: view.javaClass.classLoader
            ?: error("GMMP classloader missing")
        val theme = runCatching {
            loader.loadClass("com.afollestad.aesthetic.a\$a")
                .getDeclaredMethod("c")
                .apply { isAccessible = true }
                .invoke(null)
        }.getOrElse {
            loader.loadClass("com.afollestad.aesthetic.Aesthetic")
                .getDeclaredMethod("get")
                .apply { isAccessible = true }
                .invoke(null)
        } ?: error("GMMP Aesthetic not initialized")
        return loader to theme
    }

    private fun isUsableColor(color: Int): Boolean =
        color != Color.TRANSPARENT && Color.alpha(color) >= 200

}