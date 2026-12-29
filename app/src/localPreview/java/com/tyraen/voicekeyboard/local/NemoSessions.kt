package com.tyraen.voicekeyboard.local

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.OrtSession.SessionOptions.OptLevel
import java.io.File
import java.security.MessageDigest

/** Parakeet v3 and Transcribe 2.0 Nano use the same 128-bin NeMo feature extractor. */
internal class NemoSessions(private val directory: File) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val sessions = mutableListOf<OrtSession>()

    fun features(): OrtSession = session { options ->
        val graph = checkNotNull(javaClass.getResourceAsStream("/parakeet_v3.onnx")).use { it.readBytes() }
        val digest = MessageDigest.getInstance("SHA-256").digest(graph)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
        check(digest == FEATURES_SHA256) { "Unexpected NeMo feature extractor" }
        env.createSession(graph, options)
    }

    fun open(file: String, encoder: Boolean = false, optimization: OptLevel = OptLevel.NO_OPT) =
        session(encoder, optimization) { env.createSession(File(directory, file).path, it) }

    private fun session(
        encoder: Boolean = false, optimization: OptLevel = OptLevel.NO_OPT,
        create: (OrtSession.SessionOptions) -> OrtSession
    ): OrtSession = OrtSession.SessionOptions().use { options ->
        options.setOptimizationLevel(optimization)
        options.setIntraOpNumThreads(if (encoder) Runtime.getRuntime().availableProcessors().coerceIn(1, 4) else 1)
        options.setInterOpNumThreads(1)
        options.setMemoryPatternOptimization(false)
        options.setCPUArenaAllocator(false)
        options.addConfigEntry("session.intra_op.allow_spinning", "0")
        // Opening large weights by path and disabling prepacking avoids a second copy.
        if (encoder) options.addConfigEntry("session.disable_prepacking", "1")
        create(options).also { sessions += it }
    }

    override fun close() {
        sessions.asReversed().forEach { runCatching { it.close() } }
        sessions.clear()
    }

    private companion object {
        const val FEATURES_SHA256 = "52a876971ab68a567d3654ae5790234601146ca2808381204e00fdc5b99a3c07"
    }
}
