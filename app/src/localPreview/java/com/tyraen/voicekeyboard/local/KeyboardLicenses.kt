package com.tyraen.voicekeyboard.local

import android.app.Activity
import androidx.appcompat.app.AlertDialog
import com.tyraen.voicekeyboard.BuildConfig
import com.tyraen.voicekeyboard.R

internal fun Activity.showLicenses() {
    val entries = listOf(
        "Voice Keyboard ${BuildConfig.VERSION_NAME} · GPLv3" to "third_party/preview.txt",
        "GNU GPLv3" to "third_party/tinyasr-LICENSE.txt",
        "Voice Keyboard · MIT (source)" to "third_party/voice-keyboard-MIT.txt",
        "Android · Kotlin · JNI" to "third_party/dependencies.txt",
        getString(R.string.local_words) to "glide/NOTICE.txt",
        "CC BY-SA 4.0" to "glide/CC-BY-SA-4.0.txt",
        "Shiberu · हिन्दी" to "glide/Shiberu.txt",
        "AOSP PinyinIME · Apache 2.0" to "glide/zh-NOTICE.txt",
        "Google FLEURS · CC BY 4.0" to "third_party/fleurs.txt",
        "Cohere Transcribe 2.0 Nano · Apache 2.0" to "third_party/cohere-nano.txt",
        "NVIDIA Parakeet v3" to "third_party/parakeet.txt",
        "GigaAM Multilingual v2" to "third_party/gigaam-multi.txt",
        "GigaAM v4" to "third_party/gigaam.txt",
        "TinyASR · TinyLID · GPLv3+" to "third_party/tinyasr-NOTICE.txt",
        "Whisper" to "third_party/whisper-LICENSE.txt",
        "whisper.cpp" to "third_party/whisper.cpp-LICENSE.txt",
        "Silero VAD" to "third_party/silero-LICENSE.txt",
        "ONNX Runtime" to "third_party/onnxruntime-LICENSE.txt",
        "Silero VAD · ONNX Runtime" to "third_party/NOTICE.txt"
    ) + assets.list("third_party").orEmpty().filter { it.endsWith("ThirdPartyNotices.txt") }
        .map { "ONNX Runtime · ThirdPartyNotices" to "third_party/$it" }
    val list = AlertDialog.Builder(this).setTitle(R.string.local_license)
        .setItems(entries.map { it.first }.toTypedArray(), null)
        .setNegativeButton(android.R.string.cancel, null).show()
    // Keep the list and its scroll position under the individual license.
    list.listView.setOnItemClickListener { _, _, index, _ ->
        val (name, path) = entries[index]
        val content = assets.open(path).bufferedReader().use { it.readText() }
        AlertDialog.Builder(this).setTitle(name).setMessage(content)
            .setPositiveButton(android.R.string.ok, null).show()
    }
}
