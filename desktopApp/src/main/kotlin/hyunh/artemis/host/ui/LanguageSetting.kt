package hyunh.artemis.host.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.prefs.Preferences

/** Where the Host keeps its settings between runs. */
interface SettingStore {
    fun get(key: String): String?

    fun put(key: String, value: String)

    companion object {
        /** The user preferences of the OS, through java.util.prefs. */
        fun system(): SettingStore = object : SettingStore {
            private val node by lazy { Preferences.userRoot().node("io/github/hyunh/artemis") }

            override fun get(key: String): String? = node.get(key, null)

            override fun put(key: String, value: String) {
                node.put(key, value)
                node.flush()
            }
        }
    }
}

/**
 * The language of the Host's screen. English until the user picks another, and the pick is kept for the next run. If
 * the setting cannot be read or written, the Host still works: it starts in English, or the pick lasts only this run.
 */
class LanguageSetting(private val store: SettingStore) {
    private val current = MutableStateFlow(read())
    val language: StateFlow<Language> = current.asStateFlow()

    fun set(language: Language) {
        current.value = language
        runCatching { store.put(KEY, language.name) }
    }

    private fun read(): Language {
        val name = runCatching { store.get(KEY) }.getOrNull()
        return Language.entries.firstOrNull { it.name == name } ?: Language.DEFAULT
    }

    private companion object {
        const val KEY = "language"
    }
}
