package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.LocalModels.Asset
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** The Hugging Face export embeds the encoder weights in the ONNX file. */
internal object ParakeetCatalog {
    val model = Model(
        "parakeet-v3", "NVIDIA Parakeet v3",
        "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/" +
            "1b9656b62082e659d631466eedad15e7fa75b2e0",
        Asset("encoder.int8.onnx", 653_312_901L,
            "75746d7d8c3c386eb12e4a853f97bc821c577f2635aba078777ed3466c5dfd2f"),
        Asset("decoder.int8.onnx", 11_845_274L,
            "0222a86147299d4dee90edf95b6d13827edb42ad8b7c9cf0b2582f030937c0b5"),
        Asset("joiner.int8.onnx", 6_355_277L,
            "cbd02f3696e9944970111fb439d9c3fd365a80374565f13f2b9c7007d253fc98"),
        Asset("tokens.txt", 93_939L,
            "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d")
    )
}
