package hyunh.artemis.storage

import android.app.Activity
import android.os.Bundle

/**
 * Runs a database scenario command sent from the PC, so device checks can drive the sample app without tapping:
 *
 * ```
 * adb shell am start -n hyunh.artemis/.storage.StorageCommandActivity --es command write-start
 * ```
 *
 * It shows nothing and finishes at once; the screen under it stays in front.
 */
class StorageCommandActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        intent.getStringExtra("command")?.let { DatabaseScenarios.run(this, it) }
        finish()
    }
}
