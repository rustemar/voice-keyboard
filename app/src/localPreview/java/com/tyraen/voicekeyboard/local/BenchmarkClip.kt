package com.tyraen.voicekeyboard.local

import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.tyraen.voicekeyboard.feature.audio.PcmCaptureFile
import com.tyraen.voicekeyboard.feature.audio.PcmUploadSource
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Prepare a bundled recording before starting the timer. No user audio or network access. */
internal object BenchmarkClip {
    suspend fun write(assets: AssetManager, code: String, file: File) {
        if (code == "ru") {
            GZIPInputStream(assets.open("benchmark/fleurs-ru.pcmz")).use { source ->
                file.outputStream().use { source.copyTo(it) }
            }
            return
        }
        check(code in LanguagePlan.codes)
        val extractor = MediaExtractor()
        try {
            assets.openFd("benchmark/$code.m4a").use {
                extractor.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            extractor.selectTrack(0)
            val format = extractor.getTrackFormat(0)
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                codec.configure(format, null, null, 0)
                codec.start()
                RandomAccessFile(file, "rw").use { out ->
                    out.setLength(0)
                    out.seek(PcmUploadSource.HEADER_BYTES.toLong())
                    decode(extractor, codec, out)
                    val bytes = out.length() - PcmUploadSource.HEADER_BYTES
                    check(bytes in 32_000L..384_000L && bytes % 2 == 0L)
                    out.seek(0)
                    out.write(PcmCaptureFile.header(bytes, PcmUploadSource.SAMPLE_RATE))
                }
            } finally {
                codec.release()
            }
        } finally {
            extractor.release()
        }
    }

    private suspend fun decode(extractor: MediaExtractor, codec: MediaCodec, out: RandomAccessFile) {
        val info = MediaCodec.BufferInfo()
        var ended = false
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!ended) {
                val slot = codec.dequeueInputBuffer(5_000)
                if (slot >= 0) {
                    val count = extractor.readSampleData(checkNotNull(codec.getInputBuffer(slot)), 0)
                    if (count < 0) {
                        codec.queueInputBuffer(slot, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        ended = true
                    } else {
                        codec.queueInputBuffer(slot, 0, count, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val slot = codec.dequeueOutputBuffer(info, 5_000)
            if (slot < 0) continue
            try {
                if (info.size > 0) {
                    val format = codec.getOutputFormat(slot)
                    check(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) == PcmUploadSource.SAMPLE_RATE)
                    check(format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) == 1)
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        check(format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_16BIT)
                    }
                    val buffer = checkNotNull(codec.getOutputBuffer(slot))
                    buffer.position(info.offset)
                    buffer.limit(info.offset + info.size)
                    while (buffer.hasRemaining()) out.channel.write(buffer)
                }
            } finally {
                codec.releaseOutputBuffer(slot, false)
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }
}
