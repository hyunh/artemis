package hyunh.artemis.host.ui

import hyunh.artemis.host.layout.OutlinedWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

class SettingsTest {
    private class MemoryStore(val values: MutableMap<String, String> = mutableMapOf()) : SettingStore {
        override fun get(key: String) = values[key]

        override fun put(key: String, value: String) {
            values[key] = value
        }
    }

    private object BrokenStore : SettingStore {
        override fun get(key: String): String = error("no preferences")

        override fun put(key: String, value: String) = error("no preferences")
    }

    @Test
    fun `FR-GUI-03 the screen is in English until the user picks another language`() {
        assertEquals(Language.English, LanguageSetting(MemoryStore()).language.value)
        assertEquals(Language.English, Language.DEFAULT)
    }

    @Test
    fun `FR-GUI-03 the picked language is kept for the next run`() {
        val store = MemoryStore()
        LanguageSetting(store).set(Language.Korean)
        assertEquals(Language.Korean, LanguageSetting(store).language.value)
    }

    @Test
    fun `FR-GUI-03 a picked language applies right away`() {
        val setting = LanguageSetting(MemoryStore())
        setting.set(Language.Korean)
        assertEquals(Language.Korean, setting.language.value)
    }

    @Test
    fun `FR-GUI-03 NFR-REL-05 an unknown or unreadable setting falls back to English and a failing store does not break picking`() {
        assertEquals(Language.English, LanguageSetting(MemoryStore(mutableMapOf("language" to "Klingon"))).language.value)
        val broken = LanguageSetting(BrokenStore)
        assertEquals(Language.English, broken.language.value)
        broken.set(Language.Korean)
        assertEquals(Language.Korean, broken.language.value)
    }

    @Test
    fun `the theme follows the system until one is picked, and the pick is kept for the next run beside the language`() {
        val store = MemoryStore()
        assertEquals(Theme.System, ThemeSetting(store).theme.value)
        LanguageSetting(store).set(Language.Korean)
        ThemeSetting(store).set(Theme.Dark)
        assertEquals(Theme.Dark, ThemeSetting(store).theme.value)
        assertEquals(Language.Korean, LanguageSetting(store).language.value)
    }

    @Test
    fun `an unknown or unreadable theme falls back to the system's and a failing store does not break picking`() {
        assertEquals(Theme.System, ThemeSetting(MemoryStore(mutableMapOf("theme" to "Sepia"))).theme.value)
        val broken = ThemeSetting(BrokenStore)
        broken.set(Theme.Light)
        assertEquals(Theme.Light, broken.theme.value)
    }

    @Test
    fun `FR-GUI-03 each language words the screen in its own language`() {
        val en = Language.English.strings
        val ko = Language.Korean.strings
        assertEquals("Capture", en.capture)
        assertEquals("캡처", ko.capture)
        assertEquals("Network", en.feature(Feature.Network))
        assertEquals("네트워크", ko.feature(Feature.Network))
        assertNotEquals(en.selectionLost, ko.selectionLost)
        assertEquals("Window 'Dialog' has no screenshot, so only its outline is drawn.", en.outlined(OutlinedWindow("Dialog", undecodable = false)))
        assertEquals("'Dialog' 창의 스크린샷을 해석하지 못해 테두리만 그립니다.", ko.outlined(OutlinedWindow("Dialog", undecodable = true)))
    }
}
