package hyunh.artemis.core

/**
 * A feature the Host asks the SDK for. The SDK lists the ones it has in [AppInfo.features], so a newer Host can tell
 * that an older SDK lacks a feature instead of waiting for a reply that never comes.
 *
 * Add an entry together with the SDK's implementation of the feature, in the same release.
 *
 * @property wireName the name sent in [AppInfo.features]. Never changed or reused
 * @property since the first SDK release that has the feature, shown to the user when the app's SDK is older
 */
enum class SdkFeature(val wireName: String, val since: String) {
    LayoutCapture("layout.capture", FIRST_RELEASE),
    AutoRefresh("layout.auto_refresh", FIRST_RELEASE),
    CompositionTree("layout.composition_tree", FIRST_RELEASE),
    Database("storage.database", FIRST_RELEASE),
    Preferences("storage.preferences", FIRST_RELEASE),
    DeviceSettings("layout.device_settings", "1.0.0-alpha04"),
    ;

    companion object {
        /** The names of every feature this side knows. The SDK sends these. */
        val allWireNames: Set<String> get() = entries.mapTo(LinkedHashSet()) { it.wireName }
    }
}

/** The first published release. Its SDK sends no feature list and has exactly the features marked with it. */
private const val FIRST_RELEASE = "1.0.0-alpha01"

/**
 * Whether the app's SDK has [feature]. An SDK that sends no list predates the list, so it has the first release's
 * features.
 */
fun AppInfo.supports(feature: SdkFeature): Boolean =
    if (features.isEmpty()) feature.since == FIRST_RELEASE else feature.wireName in features
