package hyunh.artemis.core

/**
 * Name of the abstract socket the SDK opens on the device: `artemis_<package name>_<user ID>`.
 *
 * Abstract socket names are device-wide. The package name and user ID are included so that names do not collide when
 * the same app runs in several user spaces (dual messenger, work profile) or when several instrumented apps run. The
 * Host enumerates sockets starting with this prefix to build the target list, and reads the package name and user ID
 * from the name to display them. Multiple processes of the same app share the name, so only the one that opened it
 * first becomes a target.
 *
 * @property packageName The package name. Only its leading part if the name was truncated for length
 * @property userId Android user ID. The primary user is 0
 */
data class SocketName(val packageName: String, val userId: Int) {
    /** The socket name. If it exceeds the length limit, the package name is trimmed from the end to fit. */
    val value: String
        get() {
            val suffix = "_$userId"
            val room = MAX_LENGTH - PREFIX.length - suffix.length
            return PREFIX + packageName.take(room.coerceAtLeast(0)) + suffix
        }

    companion object {
        /** Prefix of Artemis socket names. */
        const val PREFIX: String = "artemis_"

        /**
         * Maximum name length: the Unix socket address (108 bytes) minus the one NUL byte before an abstract name,
         * with some headroom. Package names are ASCII, so the character count equals the byte count.
         */
        const val MAX_LENGTH: Int = 100

        /** The unit Android uses to derive a user ID from a UID (`UserHandle.PER_USER_RANGE`). */
        const val PER_USER_RANGE: Int = 100_000

        /** Builds this app's socket name from its UID. */
        fun forUid(packageName: String, uid: Int): SocketName = SocketName(packageName, uid / PER_USER_RANGE)

        /**
         * Reads the package name and user ID from an Artemis socket name, or `null` otherwise. The package name may
         * contain `_`.
         */
        fun parse(name: String): SocketName? {
            if (!name.startsWith(PREFIX)) return null
            val rest = name.removePrefix(PREFIX)
            val separator = rest.lastIndexOf('_')
            if (separator <= 0) return null
            val userId = rest.substring(separator + 1).takeIf { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()
                ?: return null
            return SocketName(rest.substring(0, separator), userId)
        }
    }
}
