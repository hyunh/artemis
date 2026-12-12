package hyunh.artemis.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Timing contract for storage requests ([DatabaseMessage], [PreferencesMessage]), shared by the SDK and the Host.
 *
 * The Host waits longer than the SDK's limit, so a reply the SDK sends in time is never thrown away by the Host.
 */
object StorageTimeouts {
    /** Maximum time the SDK spends on one request. Beyond it, the SDK replies with a failure. */
    val READ: Duration = 10.seconds

    /** How long the Host waits for a reply: the SDK's limit plus headroom to transmit the reply. */
    val RESPONSE: Duration = READ + 3.seconds
}
