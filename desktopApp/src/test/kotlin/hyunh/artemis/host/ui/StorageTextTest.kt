package hyunh.artemis.host.ui

import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStatus
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StorageTextTest {
    private val strings = EnglishStrings

    @Test
    fun `hex text shows 16 bytes per line with offsets and says when it is only the beginning`() {
        assertEquals(
            "0000  00 01 02 03 04 05 06 07 08 09 0a 0b 0c 0d 0e 0f\n0010  10 ff",
            strings.hexText(ByteArray(18) { if (it == 17) -1 else it.toByte() }),
        )
        assertEquals(
            "0000  ab\n" + strings.truncated(byteText(2_048), byteText(1)),
            strings.hexText(byteArrayOf(0xab.toByte()), totalSize = 2_048),
        )
        assertEquals("", strings.hexText(ByteArray(0)))
    }

    @Test
    fun `FR-GUI-03 the status beside the refresh button says reading or when it was read`() {
        assertNull(strings.storageStatusText(StorageHeader()))
        assertEquals("Reading…", strings.storageStatusText(StorageHeader(StorageStatus.Reading(1), readAtMs = 0)))
        assertEquals("Read at 01:02:03", strings.storageStatusText(StorageHeader(readAtMs = 3_723_000), ZoneOffset.UTC))
        assertEquals("01:02:03에 읽음", KoreanStrings.storageStatusText(StorageHeader(readAtMs = 3_723_000), ZoneOffset.UTC))
    }
}
