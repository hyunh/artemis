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
 * A choice among [options] that is kept for the next run in [store] under [key]. If the store cannot be read or written,
 * the Host still works: it starts with [default], or the pick lasts only this run.
 */
private class StoredChoice<T : Enum<T>>(
    private val store: SettingStore,
    private val key: String,
    private val options: List<T>,
    private val default: T,
) {
    private val current = MutableStateFlow(read())
    val value: StateFlow<T> = current.asStateFlow()

    fun set(option: T) {
        current.value = option
        runCatching { store.put(key, option.name) }
    }

    private fun read(): T {
        val name = runCatching { store.get(key) }.getOrNull()
        return options.firstOrNull { it.name == name } ?: default
    }
}

/** The language of the Host's screen. English until the user picks another. */
class LanguageSetting(store: SettingStore) {
    private val choice = StoredChoice(store, "language", Language.entries, Language.DEFAULT)
    val language: StateFlow<Language> = choice.value

    fun set(language: Language) = choice.set(language)
}

/** Whether the Host is light or dark. Follows the OS until the user picks one. */
class ThemeSetting(store: SettingStore) {
    private val choice = StoredChoice(store, "theme", Theme.entries, Theme.System)
    val theme: StateFlow<Theme> = choice.value

    fun set(theme: Theme) = choice.set(theme)
}
