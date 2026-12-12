package hyunh.artemis.sdk.internal

/** Immutable snapshot of the SDK settings. The capture path reads [SettingsStore.current] every time. */
internal data class Settings(
    val network: Boolean = true,
    val layout: Boolean = true,
    val storage: Boolean = true,
    val maxBodyBytes: Long = DEFAULT_MAX_BODY_BYTES,
    /** Header names normalized to lowercase. */
    val maskedHeaders: Set<String> = DEFAULT_MASKED_HEADERS,
) {
    fun isMasked(headerName: String): Boolean = headerName.lowercase() in maskedHeaders

    companion object {
        /**
         * Default body limit (4MiB). It equals the most a single body can hold, so typical API responses are not
         * truncated even without configuration. Larger bodies (file downloads, etc.) send only their beginning.
         */
        const val DEFAULT_MAX_BODY_BYTES: Long = 4L * 1024 * 1024

        /** Headers masked by default. Masking is not opt-in: it applies by default and the user opts out. */
        val DEFAULT_MASKED_HEADERS: Set<String> = setOf("authorization", "cookie", "set-cookie", "proxy-authorization")

        /** String sent in place of a masked header value. Always the same, so traits such as the original length do not leak. */
        const val MASKED_VALUE: String = "<masked>"
    }
}

/** Current settings. Changes are rare and reads happen on every request, so the immutable snapshot is swapped whole. */
internal class SettingsStore {
    @Volatile var current: Settings = Settings()
}
