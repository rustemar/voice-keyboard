package com.tyraen.voicekeyboard.feature.setup

import com.tyraen.voicekeyboard.core.config.SettingsTransfer
import com.tyraen.voicekeyboard.core.config.SettingsTransferCodec
import com.tyraen.voicekeyboard.core.config.TransferDictionary
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

class SettingsTransferModelTest {
    @Test fun `selecting all does not manufacture sections missing in a dictionary file`() {
        val file = SettingsTransfer(dictionary = TransferDictionary("A", "B", emptyList()))
        assertEquals(file, TransferSelection().select(file))
        assertEquals(SettingsTransfer(), TransferSelection(dictionary = false).select(file))
        assertFalse(TransferSelection(false, false, false).any)
    }

    @Test fun `stream size is checked even when the provider reports no available data`() {
        val bytes = ByteArray(SettingsTransferCodec.MAX_BYTES) { it.toByte() }
        val stream = object : ByteArrayInputStream(bytes) {
            override fun available() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 115))
        }
        assertArrayEquals(bytes, stream.readTransferFile())
        assertThrows(IllegalArgumentException::class.java) {
            ByteArrayInputStream(bytes + 0).readTransferFile()
        }
    }

    @Test fun `provider failure cannot produce a partial preview`() {
        val broken = object : InputStream() {
            var first = true
            override fun read(): Int {
                if (!first) throw IOException()
                first = false
                return '{'.code
            }
        }
        assertThrows(IOException::class.java) { broken.readTransferFile() }
    }
}
