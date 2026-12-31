package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.feature.ime.ParkedRecording
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.local.LocalModels.Asset
import com.tyraen.voicekeyboard.local.LocalModels.Model
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okio.Buffer
import okio.ByteString.Companion.toByteString
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.ArrayDeque
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.EmptyCoroutineContext

class LocalModelsTest {
    @get:Rule val folder = TemporaryFolder()
    private val bytes = ByteArray(300_001) { (it % 239).toByte() }
    private val source = "https://huggingface.co/example/models/resolve/fixture"
    private fun asset(filename: String, data: ByteArray) =
        Asset(filename, data.size.toLong(), data.toByteString().sha256().hex())
    private val model = Model("fixture", "Fixture", source, asset("fixture.bin", bytes))
    private val url = model.url(model.files.single())
    private val store get() = ModelStore(folder.root, model)
    private val vocab = "a\nb\nc\n".encodeToByteArray()
    private val bundle = Model("bundle", "Bundle", source, asset("encoder.onnx", bytes), asset("vocab.txt", vocab))
    private val bundleStore get() = ModelStore(folder.root, bundle)
    private val requests = mutableListOf<Request>()

    private fun response(code: Int = 200, data: ByteArray = bytes, length: Long = data.size.toLong()) =
        Response.Builder().protocol(Protocol.HTTP_1_1).message("fixture").code(code)
            .body(Buffer().write(data).asResponseBody(contentLength = length))

    private fun redirect(target: String) = response(302, byteArrayOf()).header("Location", target)

    private fun client(vararg responses: Response.Builder): OkHttpClient {
        val script = ArrayDeque(responses.toList())
        return OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val next = script.pollFirst() ?: throw AssertionError("Unexpected request")
            next.request(request).build()
        }.build()
    }

    private suspend fun reject(block: suspend () -> Unit) {
        try {
            block()
            fail("Invalid model accepted")
        } catch (_: LocalModels.InvalidModel) {
            assertFalse(store.ready.exists())
            assertFalse(store.part.exists())
        }
    }

    @Test fun cataloguePinsEveryModelAndPreservesLegacyPaths() {
        val catalogue = LocalModels.all
        assertEquals(45, catalogue.size)
        assertEquals(catalogue.size, catalogue.map { it.storageKey }.distinct().size)
        assertEquals(catalogue.size, catalogue.map { it.id }.distinct().size)
        val all = catalogue.filter { it.id in setOf("tinyasr", "gigaam-v4", "base", "small", "large-v3-turbo") }
        assertEquals(listOf("tinyasr", "gigaam-v4", "base", "small", "large-v3-turbo"), all.map { it.id })
        assertEquals(listOf(33_400_935L, 254_022_091L, 59_707_625L, 190_085_487L, 574_041_195L), all.map { it.size })
        val tiny = all.first()
        assertEquals("https://huggingface.co/TelegramMessenger/TinyASR/resolve/" +
            "7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models/en-ru-uk.tzf.gz", tiny.url(tiny.files.single()))
        val giga = all.single { it.isBundle }
        assertEquals("gigaam-v4.zip", giga.filename)
        assertEquals(listOf("encoder.int8.onnx", "decoder.onnx", "joint.onnx", "vocab.txt"),
            giga.files.map { it.filename })
        for (file in giga.files) {
            assertEquals("https://huggingface.co/Valeriy-P/gigaam-v4-onnx/resolve/" +
                "dcdb6754e76dfc3b108110e6e404dae1a56e1e74/" + file.filename, giga.url(file))
        }
        val hashes = catalogue.flatMap { it.files }.map { it.sha256 }
        assertEquals(hashes.size, hashes.distinct().size)
        assertTrue(hashes.all { it.matches(Regex("[a-f0-9]{64}")) })
        val whisper = all.drop(2)
        assertEquals(listOf("ggml-base-q5_1.bin", "ggml-small-q5_1.bin", "ggml-large-v3-turbo-q5_0.bin"),
            whisper.map { it.filename })
        for (entry in whisper) {
            val file = entry.files.single()
            val existing = ModelStore(folder.root, entry)
            assertEquals(file.sha256 + ".bin", existing.ready.name)
            assertEquals(file.sha256 + ".part", existing.part.name)
            assertEquals("https://huggingface.co/ggerganov/whisper.cpp/resolve/" +
                "5359861c739e955e79d9a303bcbc70fb988958b1/" + entry.filename, entry.url(file))
        }
    }

    private fun parked() = ParkedRecording(
        id = "1", audioPath = "1.wav", state = ParkedRecording.State.NEEDS_ATTENTION,
        attemptCount = 1, addTrailingSpace = false, singleWordStripPunctuation = false,
        vocabulary = "", endpoint = OnDeviceSpeech.ENDPOINT, model = "small", language = "en",
        prompt = "", recordingDurationMs = 1000L, pp = null,
        flags = ParkedRecording.Flags(false, false, false, false, false, false)
    )

    @Test fun onlyLocalRecordingsCanRequestTheExactModelOnce() {
        val recording = parked()
        val unrelated = listOf(
            recording.copy(model = "base", endpoint = "https://example.com"),
            recording.copy(model = "large-v3-turbo", state = ParkedRecording.State.CANCELLED),
            recording.copy(model = "tinyasr", endpoint = "https://example.com"), recording.copy(model = "unknown")
        )
        assertTrue(LocalModels.pendingModels(unrelated).isEmpty())
        val pending = unrelated + recording + recording.copy(id = "2", state = ParkedRecording.State.WAITING_NETWORK) +
            recording.copy(id = "3", model = "tinyasr-ar", language = "ar", languageResolved = true)
        val needed = LocalModels.pendingModels(pending)
        assertEquals(listOf("tinyasr-ar", "small"), needed.map { it.id })
        assertEquals(needed.last(), LanguagePlan.choices("en").single { it.id == "small" })
        val unresolved = recording.copy(model = "tinyasr", candidates = listOf(
            OnDeviceSpeech.Language("tinyasr", "en"), OnDeviceSpeech.Language("tinyasr-ar", "ar")
        ))
        assertTrue(LocalModels.needsDetector(listOf(unresolved)))
        assertFalse(LocalModels.needsDetector(pending + listOf(
            unresolved.copy(languageResolved = true),
            unresolved.copy(endpoint = "https://example.com"),
            unresolved.copy(state = ParkedRecording.State.CANCELLED)
        )))
    }

    @Test fun allLocalEnginesCanRestoreAQueuedRecordingWithoutChangingTheCurrentRoute() {
        for (model in LocalModels.all) {
            val recording = parked().copy(model = model.id, language = LanguagePlan.languages(model).first())
            assertEquals(listOf(model), LocalModels.pendingModels(listOf(recording)))
        }
    }

    @Test fun aRestoredBilingualRecordingNeedsEachPinnedPackButNoDetector() {
        val en = OnDeviceSpeech.Language("tinyasr-en-fa", "en")
        val ar = OnDeviceSpeech.Language("tinyasr-ar", "ar")
        val mixed = parked().copy(
            model = en.model, candidates = listOf(en, ar), languageResolved = true,
            segments = listOf(OnDeviceSpeech.Segment(5000, en), OnDeviceSpeech.Segment(10000, ar),
                OnDeviceSpeech.Segment(16000, en))
        )
        val restored = checkNotNull(ParkedRecording.fromJson(mixed.toJson()))
        assertEquals(setOf(en.model, ar.model), LocalModels.pendingModels(listOf(restored)).map { it.id }.toSet())
        assertFalse(LocalModels.needsDetector(listOf(restored)))
        assertEquals(listOf(en.model), LocalModels.pendingModels(listOf(restored.copy(segments = emptyList()))).map { it.id })
        assertTrue(LocalModels.pendingModels(listOf(
            restored.copy(endpoint = "https://example.com"),
            restored.copy(state = ParkedRecording.State.CANCELLED)
        )).isEmpty())
    }

    @Test fun recoverInterruptedImportsAcrossModelsAndPreservePausedAndInstalledFiles() {
        val single = folder.newFile(model.storageKey + ".import")
        val archive = folder.newFolder(bundle.storageKey + ".import")
        File(archive, "encoder.onnx").writeBytes(bytes)
        store.ready.writeBytes(bytes)
        assertTrue(bundleStore.part.mkdir())
        val paused = File(bundleStore.part, "vocab.txt")
        paused.writeBytes(vocab)

        repeat(2) { ModelStore.cleanInterruptedImports(folder.root) }

        assertFalse(single.exists())
        assertFalse(archive.exists())
        assertArrayEquals(bytes, store.ready.readBytes())
        assertArrayEquals(vocab, paused.readBytes())
    }

    @Test fun pauseAndResumeWithFreshRedirectAndNoCredentials() = runBlocking {
        val job = launch {
            val owner = coroutineContext.job
            store.download(client(response())) { if (it > 0) owner.cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        val offset = store.part.length().toInt()
        assertTrue(offset in 1 until bytes.size)
        assertFalse(store.ready.exists())
        assertArrayEquals(bytes.copyOf(offset), store.part.readBytes())

        val progress = mutableListOf<Int>()
        val cdn = "https://us.aws.cdn.hf.co/xet-bridge-us/file?signature=temporary"
        val range = response(206, bytes.copyOfRange(offset, bytes.size))
            .header("Content-Range", "bytes $offset-${bytes.lastIndex}/${bytes.size}")
        store.download(client(redirect(cdn), range)) {
            if (it == 100) assertTrue(store.ready.exists())
            progress += it
        }
        assertEquals(listOf(url, url, cdn), requests.map { it.url.toString() })
        for (request in requests.drop(1)) {
            assertEquals("bytes=$offset-", request.header("Range"))
            assertEquals("identity", request.header("Accept-Encoding"))
            assertNull(request.header("Authorization"))
        }
        assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
        assertEquals(100, progress.last())
        assertFalse(store.part.exists())
        assertArrayEquals(bytes, store.ready.readBytes())
        store.download(client()) { assertEquals(100, it) }
    }

    @Test fun interruptedBodyStaysResumableAndIgnoredRangeRestarts() = runBlocking {
        val prefix = bytes.copyOf(199)
        try {
            store.download(client(response(data = prefix, length = -1))) { }
            fail("Short transfer accepted")
        } catch (error: IOException) {
            assertFalse(error is LocalModels.InvalidModel)
        }
        assertArrayEquals(prefix, store.part.readBytes())
        assertFalse(store.ready.exists())
        store.download(client(response())) { }
        assertEquals("bytes=199-", requests.last().header("Range"))
        assertArrayEquals(bytes, store.ready.readBytes())
    }

    @Test fun invalidRangesEncodingsSizesAndHashesNeverInstall() = runBlocking {
        for (reply in listOf(
            response(206), response(416), response().header("Content-Encoding", "gzip"),
            response().header("Content-Range", "bytes 0-1/2"),
            response(length = model.size + 1), response(data = bytes + 0.toByte(), length = -1),
            response(data = ByteArray(bytes.size))
        )) {
            reject { store.download(client(reply)) { assertTrue(it < 100) } }
        }
        store.part.writeBytes(bytes.copyOf(9))
        val shifted = response(206, bytes.copyOfRange(9, bytes.size))
            .header("Content-Range", "bytes 8-${bytes.lastIndex}/${bytes.size}")
        reject { store.download(client(shifted)) { } }
        store.part.writeBytes(ByteArray(bytes.size))
        reject { store.download(client()) { } }
    }

    @Test fun redirectsAreCheckedBeforeConnecting() = runBlocking {
        for (target in listOf(
            "http://us.aws.cdn.hf.co/file", "https://us.aws.cdn.hf.co.example.org/file",
            "https://example.org@huggingface.co/file", "https://huggingface.co:8443/file",
            "https://huggingface.co/file#fragment", "https://unrelated.hf.co/file"
        )) {
            reject { store.download(client(redirect(target))) { } }
        }
        assertTrue(requests.all { it.url.toString() == url })
        reject { store.download(client(*Array(5) { redirect("/loop") })) { } }
    }

    @Test fun importIsBoundedAndPreservesEarlierFilesOnFailure() {
        val owner = EmptyCoroutineContext
        val prefix = bytes.copyOf(20)
        store.part.writeBytes(prefix)
        for (bad in listOf(bytes.copyOf(42), bytes + 1.toByte(), ByteArray(bytes.size))) {
            assertThrows(LocalModels.InvalidModel::class.java) {
                store.importFrom(bad.inputStream(), owner) { assertTrue(it < 100) }
            }
            assertFalse(store.ready.exists())
            assertArrayEquals(prefix, store.part.readBytes())
            assertEquals(listOf(store.part), folder.root.listFiles()!!.toList())
        }
        store.importFrom(bytes.inputStream(), owner) { }
        assertFalse(store.part.exists())
        assertArrayEquals(bytes, store.ready.readBytes())
        assertThrows(LocalModels.InvalidModel::class.java) {
            store.importFrom(ByteArray(bytes.size).inputStream(), owner) { }
        }
        store.verify(store.ready, owner)
        store.part.writeBytes(prefix)
        File(folder.root, model.storageKey + ".import").writeBytes(prefix)
        store.delete()
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun lowSpaceFailsBeforeOpeningNetwork() {
        val full = object : File(folder.root.absolutePath) {
            override fun getUsableSpace() = 0L
        }
        assertThrows(LocalModels.NoSpace::class.java) {
            runBlocking { ModelStore(full, model).download(client()) { } }
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun bundleResumesOnlyTheInterruptedMemberAndPublishesAtomically() = runBlocking {
        val interrupted = response(data = vocab.copyOf(2), length = -1)
        try {
            bundleStore.download(client(response(), interrupted)) { assertTrue(it < 100) }
            fail("Incomplete bundle accepted")
        } catch (error: IOException) {
            assertFalse(error is LocalModels.InvalidModel)
        }
        assertEquals(bytes.size + 2L, bundleStore.partialBytes())
        assertFalse(bundleStore.installed())
        assertFalse(bundleStore.ready.exists())
        val suffix = response(206, vocab.copyOfRange(2, vocab.size))
            .header("Content-Range", "bytes 2-${vocab.lastIndex}/${vocab.size}")
        val progress = mutableListOf<Int>()
        bundleStore.download(client(redirect("/api/resolve-cache/vocab.txt"), suffix)) {
            assertEquals(it == 100, bundleStore.ready.exists())
            progress += it
        }
        assertEquals(listOf("$source/encoder.onnx", "$source/vocab.txt", "$source/vocab.txt",
            "https://huggingface.co/api/resolve-cache/vocab.txt"), requests.map { it.url.toString() })
        assertEquals(listOf(null, null, "bytes=2-", "bytes=2-"), requests.map { it.header("Range") })
        assertEquals(listOf(99, 100), progress)
        assertTrue(bundleStore.installed())
        assertFalse(bundleStore.part.exists())
        assertEquals(0L, bundleStore.partialBytes())
        assertArrayEquals(bytes, File(bundleStore.ready, "encoder.onnx").readBytes())
        assertArrayEquals(vocab, File(bundleStore.ready, "vocab.txt").readBytes())
        bundleStore.download(client()) { assertEquals(100, it) }
        File(bundleStore.ready, "vocab.txt").delete()
        assertFalse(bundleStore.installed())
        bundleStore.delete()
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }

    @Test fun corruptMemberFailsWithoutDiscardingUnrelatedCompletedFiles() = runBlocking {
        try {
            bundleStore.download(client(response(), response(data = ByteArray(vocab.size)))) { }
            fail("Incorrect checksum accepted")
        } catch (_: LocalModels.InvalidModel) {
            assertFalse(bundleStore.ready.exists())
        }
        assertEquals(bytes.size.toLong(), bundleStore.partialBytes())
        bundleStore.download(client(response(data = vocab))) { }
        assertTrue(bundleStore.installed())
        assertEquals(3, requests.size)
        assertEquals("$source/vocab.txt", requests.last().url.toString())
        assertNull(requests.last().header("Range"))
    }

    @Test fun completedFilesAreRecheckedOnResumeEvenWithoutNetwork() {
        assertTrue(bundleStore.part.mkdir())
        File(bundleStore.part, "encoder.onnx").writeBytes(ByteArray(bytes.size))
        File(bundleStore.part, "vocab.txt").writeBytes(vocab)
        assertThrows(LocalModels.InvalidModel::class.java) {
            runBlocking { bundleStore.download(client()) { } }
        }
        assertEquals(vocab.size.toLong(), bundleStore.partialBytes())
        assertFalse(bundleStore.installed())
        assertTrue(requests.isEmpty())
        bundleStore.delete()
        assertFalse(bundleStore.part.exists())
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { archive ->
            for ((name, data) in entries) {
                archive.putNextEntry(ZipEntry(name))
                archive.write(data)
                archive.closeEntry()
            }
        }
        return output.toByteArray()
    }

    @Test fun zipImportOnlyAcceptsExactNamesSizesAndDigestsAndPreservesEarlierData() {
        val owner = EmptyCoroutineContext
        val encoder = "encoder.onnx" to bytes
        val tokens = "vocab.txt" to vocab
        val valid = zip(tokens, encoder)
        val duplicate = zip(encoder, tokens, "vocab.tx2" to vocab)
        val needle = "vocab.tx2".encodeToByteArray()
        val index = (0..duplicate.size - needle.size).first { pos ->
            needle.indices.all { i -> needle[i] == duplicate[pos + i] }
        }
        duplicate[index + needle.lastIndex] = 't'.code.toByte()
        assertTrue(bundleStore.part.mkdir())
        File(bundleStore.part, "vocab.txt").writeBytes(vocab)
        for (invalid in listOf(
            byteArrayOf(), valid.copyOf(valid.size / 2), zip(tokens), duplicate,
            zip("../encoder.onnx" to bytes, tokens), zip("subfolder/encoder.onnx" to bytes, tokens),
            zip(encoder, tokens, ".DS_Store" to byteArrayOf()), zip(encoder, "vocab.txt" to ByteArray(100_000)),
            zip(encoder, "vocab.txt" to ByteArray(vocab.size)), zip(tokens, "encoder.onnx" to bytes.copyOf(8))
        )) {
            assertThrows(LocalModels.InvalidModel::class.java) {
                bundleStore.importFrom(invalid.inputStream(), owner) { assertTrue(it < 100) }
            }
            assertFalse(bundleStore.installed())
            assertEquals(listOf(bundleStore.part), folder.root.listFiles()!!.toList())
            assertEquals(vocab.size.toLong(), bundleStore.partialBytes())
        }
        val progress = mutableListOf<Int>()
        bundleStore.importFrom(valid.inputStream(), owner) { progress += it }
        assertEquals(100, progress.last())
        assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
        assertTrue(bundleStore.installed())
        assertFalse(bundleStore.part.exists())
        bundleStore.importFrom(valid.inputStream(), owner) { }
        assertThrows(LocalModels.InvalidModel::class.java) {
            bundleStore.importFrom(zip(tokens).inputStream(), owner) { }
        }
        bundleStore.verify(bundleStore.ready, owner)
        assertEquals(listOf(bundleStore.ready), folder.root.listFiles()!!.toList())
    }

    @Test fun cancelledZipImportLeavesNoVisibleOrStagedBundle() = runBlocking {
        val archive = zip("encoder.onnx" to bytes, "vocab.txt" to vocab)
        val job = launch {
            val owner = coroutineContext
            bundleStore.importFrom(archive.inputStream(), owner) { if (it > 0) owner.job.cancel() }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertFalse(bundleStore.installed())
        assertTrue(folder.root.listFiles()!!.isEmpty())
    }
}
