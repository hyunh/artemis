package hyunh.artemis.host.ui

/**
 * The texts of the preferences screen, in each language. Kept apart from [Strings] so the screen's texts live with the
 * screen; [Strings] includes them, so a text missing in one language still fails to compile.
 */
interface PreferencesStrings {
    val noPreferenceFiles: String
    val selectPreferenceFile: String
    val noKeySelected: String
}

object EnglishPreferencesStrings : PreferencesStrings {
    override val noPreferenceFiles = "No DataStore or SharedPreferences files."
    override val selectPreferenceFile = "Select a file on the left to see its keys and values."
    override val noKeySelected = "Select a key to see its value."
}

object KoreanPreferencesStrings : PreferencesStrings {
    override val noPreferenceFiles = "DataStore와 SharedPreferences 파일이 없습니다."
    override val selectPreferenceFile = "왼쪽에서 파일을 고르면 키와 값이 보입니다."
    override val noKeySelected = "키를 고르면 값이 보입니다."
}
