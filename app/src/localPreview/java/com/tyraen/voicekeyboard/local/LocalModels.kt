package com.tyraen.voicekeyboard.local

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import com.tyraen.voicekeyboard.feature.ime.ParkedRecording
import com.tyraen.voicekeyboard.feature.transcription.OnDeviceSpeech
import com.tyraen.voicekeyboard.local.LocalModels.Asset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.ByteString.Companion.toByteString
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import kotlin.coroutines.CoroutineContext

/** On-device model catalogue. Selection never starts a download or changes a speech profile. */
object LocalModels {
    class InvalidModel : IOException()
    class NoSpace : IOException()

    internal class Asset(val filename: String, val size: Long, val sha256: String)

    class Model internal constructor(
        val id: String, val name: String, private val source: String, vararg assets: Asset
    ) {
        internal val files = assets.toList()
        val isBundle = files.size > 1
        val size = files.sumOf { it.size }
        val filename = if (isBundle) "$id.zip" else files.single().filename
        internal fun url(asset: Asset) = "$source/${asset.filename}"

        // A ZIP has no canonical digest. Pin each extracted file and isolate the bundle by revision.
        // Single files keep the original digest-based filenames, including paused downloads.
        internal val storageKey = if (isBundle) "$id-${source.substringAfter("/resolve/").substringBefore('/')}" else files.single().sha256
    }

    // Pinned Hugging Face revisions. Use LFS SHA-256 or, for vocab.txt, the raw file's SHA-256.
    private const val WHISPER =
        "https://huggingface.co/ggerganov/whisper.cpp/resolve/5359861c739e955e79d9a303bcbc70fb988958b1"
    val all: List<Model> by lazy {
        TinyCatalog.all + listOf(
            ParakeetCatalog.model,
            Model("cohere-transcribe-2.0-nano", "Transcribe 2.0 Nano",
                "https://huggingface.co/istupakov/cohere-transcribe-2.0-nano-onnx/resolve/6ce832f4e483165db459b89e41fddb5fa764778f",
                Asset("config.json", 503L, "eb91ef4310ed2d7d7e3ec712c4c36c8cd5ac4abe832db1d67e0c8b2f3529402e"),
                Asset("vocab.txt", 207_432L, "21ab6cd6f8e45f78021764f2e904e66434ff3a82508463a7f0a218eada320899"),
                Asset("decoder-model.int8.onnx", 93_081_543L, "294c0e8cbedd6e4a1dca5b35fb9a01e76ece91e398ca434f2ac2cbeef1a88598"),
                Asset("encoder-model.int8.onnx", 395_566_171L, "6dbf416a67c1fd426b4b14af46351da7ab04d6068db56160cd56c5e515dd9534")),
            Model("gigaam-multi-v2", "GigaAM Multilingual v2",
                "https://huggingface.co/DimQ1/gigaam-multilingual-v2-onnx/resolve/d19885baab1ae0bfcbc7a1b6f2772767c29579ef/int4-v2",
                Asset("nemo128.onnx", 458_462L, "8f0270087db16a0adb69ea09af561e3e2cf3b609ac3f08b1e1f23be8240df99f"),
                Asset("encoder-model.onnx", 3_184_605L, "f0f718adab3cf30336b133254d366be3bba1c259eea4109511da35bf5627684e"),
                Asset("encoder-model.onnx.data", 485_717_248L, "74818bc532ee61fc17038e389388802f600bafe3854568cb70b50b8246214700"),
                Asset("decoder_joint-model.onnx", 14_030_575L, "c2c8906ada20df56ba48b64b0239eb6a43f8da653555aaaea0d24f3ec3ec5c5a"),
                Asset("vocab.txt", 40_401L, "0d6873073f5ba056dcd2ecd57654f27ff84c2474c7b399b6d39a9dfecdf533f1")),
            Model("gigaam-v4", "GigaAM v4",
                "https://huggingface.co/Valeriy-P/gigaam-v4-onnx/resolve/dcdb6754e76dfc3b108110e6e404dae1a56e1e74",
                Asset("encoder.int8.onnx", 246_693_030L,
                    "7d9a91d04c996e65f18faeaf3e8d9290b0a9e0fe1a75585b3741c3bdb687eed9"),
                Asset("decoder.onnx", 4_604_445L,
                    "355dea20c6a65a3348d5cacbc178d4d30cb844fba76f3005868557a6dc4c0d36"),
                Asset("joint.onnx", 2_714_634L,
                    "f9016c52b86a12477ede87689217d1825b4f6989b6127af685b6454d793e12b9"),
                Asset("vocab.txt", 9_982L,
                    "4af4f59269ff664ea6a55838b12fa0cb5e07bd5e019202b4d38b3fbc9275e923")),
            Model("base", "Base", WHISPER,
                Asset("ggml-base-q5_1.bin", 59_707_625L,
                    "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898")),
            Model("small", "Small", WHISPER,
                Asset("ggml-small-q5_1.bin", 190_085_487L,
                    "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb")),
            Model("large-v3-turbo", "Large v3 Turbo", WHISPER,
                Asset("ggml-large-v3-turbo-q5_0.bin", 574_041_195L,
                    "394221709cd5ad1f40c46e6031ca61bce88931e6e088c188294c6d5a55ffa7e2"))
        )
    }

    // Separate from the app's provider clients, credentials, cookies and diagnostics.
    private val http by lazy {
        OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .readTimeout(45, TimeUnit.SECONDS).build()
    }
    private val lock = Mutex()
    private fun directory(context: Context) = File(context.noBackupFilesDir, "whisper")

    private fun store(context: Context, model: Model): ModelStore {
        require(model === TinyCatalog.detector || model in all)
        return ModelStore(directory(context), model)
    }

    // Restoring weights for a queued recording should leave the active dictation route alone.
    internal fun pendingModels(recordings: List<ParkedRecording>): List<Model> {
        val needed = mutableSetOf<String>()
        for (recording in recordings) {
            if (recording.endpoint != OnDeviceSpeech.ENDPOINT || recording.state == ParkedRecording.State.CANCELLED) continue
            needed += recording.model
            // A bilingual WAV requires every pinned phrase pack, even if the first is still
            // installed. Unselected candidates are not dependencies of a resolved recording.
            for (segment in recording.segments) needed += segment.choice.model
        }
        return all.filter { it.id in needed }
    }

    internal fun needsDetector(recordings: List<ParkedRecording>) = recordings.any {
        it.endpoint == OnDeviceSpeech.ENDPOINT && it.state != ParkedRecording.State.CANCELLED &&
            !it.languageResolved && TinyLanguages.valid(it.candidates)
    }

    /** A bad archive can still have the expected file size. Recheck under the writer
     * lock so a concurrent, successful reinstall can never be discarded. */
    internal suspend fun discardBrokenDetector(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock {
            val detector = store(context, TinyCatalog.detector)
            if (!detector.ready.exists()) return@withLock
            try {
                detector.verify(detector.ready, currentCoroutineContext())
            } catch (_: InvalidModel) {
                if (!detector.ready.delete() && detector.ready.exists()) throw IOException("Cannot remove detector")
            }
        }
    }

    internal suspend fun cleanInterruptedImports(context: Context) = withContext(Dispatchers.IO) {
        lock.withLock { ModelStore.cleanInterruptedImports(directory(context)) }
    }

    private fun preferences(context: Context) =
        context.getSharedPreferences("local_models", Context.MODE_PRIVATE)

    fun selected(context: Context): Model? {
        val id = preferences(context).getString("selected", null)
        return all.find { it.id == id }
    }

    @Synchronized
    fun select(context: Context, model: Model?): Boolean {
        if (model === TinyCatalog.detector) return false
        if (model != null && !installed(context, model)) return false
        preferences(context).edit().putString("selected", model?.id).apply()
        return true
    }

    fun file(context: Context, model: Model): File = store(context, model).ready
    fun installed(context: Context, model: Model): Boolean = store(context, model).installed()

    fun partialBytes(context: Context, model: Model): Long = store(context, model).partialBytes()

    // Keep ownership through stream closure so a quick pause/resume never races another writer.
    suspend fun download(context: Context, model: Model, onProgress: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            lock.withLock { store(context, model).download(http, onProgress) }
        }

    suspend fun importModel(context: Context, model: Model, uri: Uri, onProgress: (Int) -> Unit) =
        withContext(Dispatchers.IO) {
            if (uri.scheme != "content") throw InvalidModel()
            val store = store(context, model)
            lock.withLock {
                val owner = currentCoroutineContext()
                suspendCancellableCoroutine<Unit> { continuation ->
                    val signal = CancellationSignal()
                    val stream = AtomicReference<InputStream?>()
                    continuation.invokeOnCancellation {
                        signal.cancel()
                        runCatching { stream.get()?.close() }
                    }
                    continuation.resumeWith(runCatching {
                        val descriptor = context.contentResolver.openAssetFileDescriptor(uri, "r", signal)
                            ?: throw IOException("Cannot open model")
                        descriptor.use {
                            if (!model.isBundle && it.length >= 0 && it.length != model.size) throw InvalidModel()
                            it.createInputStream().use { input ->
                                stream.set(input)
                                store.importFrom(input, owner, onProgress)
                            }
                        }
                    })
                }
            }
        }

    suspend fun delete(context: Context, model: Model) = withContext(Dispatchers.IO) {
        lock.withLock {
            synchronized(this@LocalModels) {
                store(context, model).delete()
                if (model === TinyCatalog.detector) return@synchronized
                SpeechBenchmark.save(context, model, null)
                if (selected(context) == model) select(context, null)
            }
        }
    }
}

/** A bundle stays in a private staging directory until every expected file passes verification. */
internal class ModelStore(private val directory: File, private val model: LocalModels.Model) {
    val ready = File(directory, model.storageKey + if (model.isBundle) ".model" else ".bin")
    val part = File(directory, model.storageKey + ".part")
    private val importing = File(directory, model.storageKey + ".import")

    private fun File.member(asset: Asset) = if (model.isBundle) File(this, asset.filename) else this

    fun installed(): Boolean = model.files.all { asset ->
        ready.member(asset).let { it.isFile && it.length() == asset.size }
    }

    fun partialBytes(): Long = model.files.sumOf { asset ->
        part.member(asset).length().takeIf { it <= asset.size } ?: 0L
    }

    fun delete() {
        for (file in listOf(part, importing, ready)) file.removeIfPresent()
    }

    companion object {
        /** Resume needs room only for the remaining bytes. Keep 16 MiB free after writing. */
        fun hasSpace(usableBytes: Long, bytesNeeded: Long): Boolean =
            bytesNeeded <= 0 || usableBytes >= bytesNeeded + 16L * 1024 * 1024

        // A killed process cannot run importFrom's finally block. The writer lock guarantees
        // that no .import is live here. Paused downloads use .part and remain resumable.
        fun cleanInterruptedImports(directory: File) {
            for (file in directory.listFiles().orEmpty()) {
                if (!file.name.endsWith(".import")) continue
                try {
                    file.removeIfPresent()
                } catch (_: IOException) {
                    // Retry next time. A failure for one model should not block the rest.
                }
            }
        }

        private fun File.removeIfPresent() {
            if (isDirectory) {
                for (file in listFiles().orEmpty()) {
                    if (!file.delete()) throw IOException("Cannot remove model component")
                }
            }
            if (exists() && !delete()) throw IOException("Cannot remove model file")
        }
    }

    private fun prepare(target: File, bytesNeeded: Long) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Model directory unavailable")
        importing.removeIfPresent()
        if (!hasSpace(directory.usableSpace, bytesNeeded)) throw LocalModels.NoSpace()
        if (model.isBundle && !target.isDirectory && !target.mkdir()) throw IOException("Cannot stage model")
    }

    private fun progress(onProgress: (Int) -> Unit): (Long) -> Unit {
        var last = -1
        return { total ->
            val value = (total * 100 / model.size).toInt().coerceAtMost(99)
            if (value > last) {
                last = value
                onProgress(value)
            }
        }
    }

    fun importFrom(input: InputStream, owner: CoroutineContext, onProgress: (Int) -> Unit) {
        owner.ensureActive()
        // A bad file picked in the document chooser must not destroy a paused download.
        prepare(importing, model.size)
        try {
            val report = progress(onProgress)
            if (model.isBundle) extract(input, owner, report)
            else copy(input, importing, model.files.single(), 0, owner, report)
            verify(importing, owner)
            publish(importing, owner)
            part.removeIfPresent()
            onProgress(100)
        } finally {
            importing.removeIfPresent()
        }
    }

    private fun extract(input: InputStream, owner: CoroutineContext, report: (Long) -> Unit) {
        val remaining = model.files.associateBy { it.filename }.toMutableMap()
        var completed = 0L
        // Bound both the compressed source (including metadata) and each uncompressed entry.
        val bounded = object : FilterInputStream(input) {
            private var left = model.size + 1024L * 1024
            override fun read(): Int {
                if (--left < 0) throw LocalModels.InvalidModel()
                return super.read()
            }
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                owner.ensureActive()
                val count = super.read(b, off, len)
                if (count > 0) left -= count
                if (left < 0) throw LocalModels.InvalidModel()
                return count
            }
        }
        try {
            ZipInputStream(bounded.buffered(64 * 1024)).use { zip ->
                while (true) {
                    owner.ensureActive()
                    val entry = zip.nextEntry ?: break
                    // Never resolve an archive path. Only catalogue names can reach the filesystem.
                    val asset = remaining.remove(entry.name) ?: throw LocalModels.InvalidModel()
                    if (entry.size >= 0 && entry.size != asset.size) throw LocalModels.InvalidModel()
                    val target = importing.member(asset)
                    copy(zip, target, asset, 0, owner) { report(completed + it) }
                    if (target.length() != asset.size) throw LocalModels.InvalidModel()
                    completed += asset.size
                }
            }
        } catch (_: ZipException) {
            throw LocalModels.InvalidModel()
        } catch (_: EOFException) {
            throw LocalModels.InvalidModel()
        } catch (_: IllegalArgumentException) {
            throw LocalModels.InvalidModel()
        }
        if (remaining.isNotEmpty()) throw LocalModels.InvalidModel()
    }

    suspend fun download(http: OkHttpClient, onProgress: (Int) -> Unit) {
        require(!http.followRedirects)
        val owner = currentCoroutineContext()
        owner.ensureActive()
        if (ready.exists()) {
            try {
                verify(ready, owner)
                onProgress(100)
                return
            } catch (_: LocalModels.InvalidModel) {
                ready.removeIfPresent()
            }
        }
        prepare(part, model.size - partialBytes())
        val report = progress(onProgress)
        var completed = 0L
        for (asset in model.files) {
            owner.ensureActive()
            val target = part.member(asset)
            if (target.length() > asset.size) target.removeIfPresent()
            val offset = target.length()
            try {
                if (offset < asset.size) {
                    fetch(http, asset, target, offset, owner) { report(completed + it) }
                }
                // Recheck even completed files on disk after pause or process death.
                verifyAsset(target, asset, owner)
            } catch (invalid: LocalModels.InvalidModel) {
                target.removeIfPresent()
                throw invalid
            }
            completed += asset.size
            report(completed)
        }
        publish(part, owner)
        onProgress(100)
    }

    private suspend fun fetch(
        http: OkHttpClient, asset: Asset, target: File, offset: Long,
        owner: CoroutineContext, report: (Long) -> Unit
    ) {
        var url = model.url(asset).toHttpUrl()
        repeat(5) {
            owner.ensureActive()
            if (!url.isModelHost()) throw LocalModels.InvalidModel()
            val request = Request.Builder().url(url).header("Accept-Encoding", "identity")
                .apply { if (offset > 0) header("Range", "bytes=$offset-") }.build()
            url = suspendCancellableCoroutine<HttpUrl?> { continuation ->
                val call = http.newCall(request)
                continuation.invokeOnCancellation { call.cancel() }
                continuation.resumeWith(runCatching {
                    call.execute().use { response ->
                        if (response.isRedirect) {
                            val location = response.header("Location") ?: throw LocalModels.InvalidModel()
                            url.resolve(location) ?: throw LocalModels.InvalidModel()
                        } else {
                            receive(response, asset, target, offset, owner, report)
                            null
                        }
                    }
                })
            } ?: return
        }
        throw LocalModels.InvalidModel()
    }

    private fun HttpUrl.isModelHost() = isHttps && port == 443 &&
        username.isEmpty() && password.isEmpty() && fragment == null && host in setOf(
            "huggingface.co", "us.aws.cdn.hf.co", "eu.aws.cdn.hf.co", "cas-bridge.xethub.hf.co",
            "cdn-lfs.huggingface.co", "cdn-lfs.hf.co", "cdn-lfs-us-1.hf.co", "cdn-lfs-eu-1.hf.co"
        )

    private fun receive(
        response: Response, asset: Asset, target: File, offset: Long,
        owner: CoroutineContext, report: (Long) -> Unit
    ) {
        val start = when (response.code) {
            200 -> 0L // An ignored Range requires truncation before consuming the entire response.
            206 -> {
                if (offset == 0L || response.headers("Content-Range") !=
                    listOf("bytes $offset-${asset.size - 1}/${asset.size}")) throw LocalModels.InvalidModel()
                offset
            }
            416 -> throw LocalModels.InvalidModel()
            else -> throw IOException("Model download failed (${response.code})")
        }
        val body = response.body ?: throw LocalModels.InvalidModel()
        if (response.header("Content-Encoding", "identity") != "identity" ||
            (response.code == 200 && response.header("Content-Range") != null) ||
            (body.contentLength() != -1L && body.contentLength() != asset.size - start)
        ) throw LocalModels.InvalidModel()
        copy(body.byteStream(), target, asset, start, owner, report)
        if (target.length() < asset.size) throw IOException("Incomplete transfer")
    }

    private fun copy(
        input: InputStream, target: File, asset: Asset, start: Long,
        owner: CoroutineContext, report: (Long) -> Unit
    ) {
        owner.ensureActive()
        FileOutputStream(target, start > 0).use { output ->
            val buffer = ByteArray(128 * 1024)
            var total = start
            while (true) {
                report(total)
                owner.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                if (n == 0 || total + n > asset.size) throw LocalModels.InvalidModel()
                output.write(buffer, 0, n)
                total += n
            }
        }
    }

    private fun publish(candidate: File, owner: CoroutineContext) {
        owner.ensureActive()
        if (model.isBundle && ready.exists()) {
            // A second valid ZIP represents the same immutable directory. Keep the existing copy.
            try {
                verify(ready, owner)
                return
            } catch (_: LocalModels.InvalidModel) {
                ready.removeIfPresent()
            }
        }
        if (!candidate.renameTo(ready)) throw IOException("Cannot install model")
    }

    fun verify(candidate: File, owner: CoroutineContext) {
        for (asset in model.files) verifyAsset(candidate.member(asset), asset, owner)
    }

    private fun verifyAsset(candidate: File, asset: Asset, owner: CoroutineContext) {
        if (!candidate.isFile || candidate.length() != asset.size) throw LocalModels.InvalidModel()
        val digest = MessageDigest.getInstance("SHA-256")
        candidate.inputStream().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                owner.ensureActive()
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        if (digest.digest().toByteString().hex() != asset.sha256) throw LocalModels.InvalidModel()
    }
}
