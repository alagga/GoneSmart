package io.github.alagga.gonesmart

/** Pure policy; callerUid must originate from Binder.getCallingUid(), not extras. */
internal object WrappedTransportAuthorization {
    fun isAllowed(callerUid: Int, ownUid: Int, packages: List<String>): Boolean =
        callerUid >= 0 && (callerUid == ownUid || "gonemad.gmmp" in packages)

    fun isDataMethod(method: String): Boolean =
        method == "status" || method == "begin" || method == "append" || method == "finish"
}
