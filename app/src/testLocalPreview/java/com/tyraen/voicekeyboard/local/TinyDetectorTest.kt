package com.tyraen.voicekeyboard.local

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random

class TinyDetectorTest {
    @get:Rule val folder = TemporaryFolder()
    private val detector = TinyCatalog.detector
    private val weights = ByteArray(8193) { (it % 239).toByte() }
    private val digest = weights.toByteString().sha256().hex()

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun expand(archive: ByteArray) = TinyDetector.expand(archive.inputStream(), weights.size, digest)

    @Test fun cataloguePinsTheOriginalCompressedDetector() {
        val asset = detector.files.single()
        assertEquals("tinylid", detector.id)
        assertEquals("TinyLID", detector.name)
        assertEquals("tinylid.bin.gz", detector.filename)
        assertEquals("https://huggingface.co/TelegramMessenger/TinyASR/resolve/" +
            "7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models/tinylid.bin.gz", detector.url(asset))
        assertEquals(3_877_996L, detector.size)
        assertEquals("40237963d6012b31ac8a62a3efe887f0a1a1a07ed6dd99bf0b3e48b739029876", asset.sha256)
    }

    @Test fun detectorCannotServeAsASpeechPack() {
        assertTrue(LocalModels.all.none { it.id == detector.id || it.storageKey == detector.storageKey })
        assertTrue(TinyCatalog.all.none { it.id == detector.id })
        assertTrue(TinyCatalog.languages(detector).isEmpty())
        assertTrue(LanguagePlan.codes.all { code -> LanguagePlan.choices(code).none { it.id == detector.id } })
        assertThrows(IllegalArgumentException::class.java) {
            TinyCatalog.decoder(ModelStore(folder.root, detector).ready.name, detector.size, "en")
        }
    }

    @Test fun expandedWeightsMustMatchTheDigestEvenWithAValidGzipChecksum() {
        assertArrayEquals(weights, expand(gzip(weights)))
        val replacement = weights.copyOf().apply { this[0] = 1 }
        assertThrows(LocalModels.InvalidModel::class.java) { expand(gzip(replacement)) }
    }

    @Test fun truncatedWeightsAndMissingGzipTrailerAreRejected() {
        val archive = gzip(weights)
        assertThrows(IOException::class.java) { expand(archive.copyOf(archive.size - 1)) }
        assertThrows(IOException::class.java) { expand(gzip(weights.copyOf(weights.size - 1))) }
    }

    @Test fun evenOneMoreExpandedByteBeyondTheVerifiedPrefixIsRejected() {
        assertThrows(LocalModels.InvalidModel::class.java) { expand(gzip(weights + 0.toByte())) }
        assertThrows(LocalModels.InvalidModel::class.java) { expand(gzip(weights) + gzip(byteArrayOf(1))) }
    }

    @Test fun expansionStopsAtTheLimitWithoutReadingTheRestOfAnOversizedArchive() {
        val source = gzip(weights + Random(42).nextBytes(131_072)).inputStream()
        assertThrows(LocalModels.InvalidModel::class.java) { TinyDetector.expand(source, weights.size, digest) }
        assertTrue(source.available() > 0)
    }

    @Test fun anExistingFileWithTheRightLengthStillNeedsVerifiedWeights() {
        val store = ModelStore(folder.root, detector)
        store.ready.writeBytes(gzip(ByteArray(4_443_098)).copyOf(detector.size.toInt()))
        assertTrue(store.installed())
        assertThrows(LocalModels.InvalidModel::class.java) { TinyDetector.read(store.ready) }
        store.delete()
        assertThrows(LocalModels.InvalidModel::class.java) { TinyDetector.read(store.ready) }
    }

    @Test fun importPinsTheArchiveEvenWhenAnotherGzipContainsIdenticalWeights() {
        val archive = gzip(weights)
        val asset = LocalModels.Asset(detector.filename, archive.size.toLong(), archive.toByteString().sha256().hex())
        val source = detector.url(detector.files.single()).substringBeforeLast('/')
        val model = LocalModels.Model(detector.id, detector.name, source, asset)
        val store = ModelStore(folder.root, model)
        // Change just the gzip modification time. The unpacked bytes and CRC are identical.
        val repacked = archive.copyOf().apply { this[4] = (this[4].toInt() xor 1).toByte() }
        assertArrayEquals(weights, expand(repacked))
        assertThrows(LocalModels.InvalidModel::class.java) {
            store.importFrom(repacked.inputStream(), EmptyCoroutineContext) { }
        }
        assertFalse(store.installed())
        store.importFrom(archive.inputStream(), EmptyCoroutineContext) { }
        val offline = OkHttpClient.Builder().followRedirects(false)
            .addInterceptor { throw AssertionError("A verified import must work offline") }.build()
        runBlocking { store.download(offline) { } }
        assertArrayEquals(weights, expand(store.ready.readBytes()))
    }
}
