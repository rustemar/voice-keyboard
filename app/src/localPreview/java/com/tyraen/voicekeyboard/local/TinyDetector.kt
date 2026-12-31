package com.tyraen.voicekeyboard.local

import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import okio.ByteString.Companion.toByteString

/** ModelStore checks the pinned archive on download or import. Check the
 * exact expanded bytes before sending weights to JNI, even after a restart. */
internal object TinyDetector {
    private const val EXPANDED = 4_443_098
    private const val SHA256 = "fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc"

    fun read(file: File): ByteArray {
        if (file.length() != TinyCatalog.detector.size) throw LocalModels.InvalidModel()
        return file.inputStream().use { expand(it, EXPANDED, SHA256) }
    }

    internal fun expand(source: InputStream, size: Int, sha256: String): ByteArray {
        val bytes = ByteArray(size)
        DataInputStream(GZIPInputStream(source.buffered())).use { input ->
            input.readFully(bytes)
            if (input.read() != -1) throw LocalModels.InvalidModel()
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        if (digest.toByteString().hex() != sha256) throw LocalModels.InvalidModel()
        return bytes
    }
}
