package io.github.alagga.gonesmart

/** A session capability is sent only to GMMP, never logged or returned. */
internal object TagAuditTransferPolicy {
    private val noncePattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    fun compatible(expected:String,loaded:String?)=expected.isNotBlank() && expected==loaded
    fun validNonce(value: String): Boolean = noncePattern.matches(value)
    fun matches(active: String, supplied: String?): Boolean =
        supplied != null && validNonce(supplied) && supplied == active
}
