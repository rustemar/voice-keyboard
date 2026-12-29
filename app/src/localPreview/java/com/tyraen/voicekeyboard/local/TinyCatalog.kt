package com.tyraen.voicekeyboard.local

import com.tyraen.voicekeyboard.local.LocalModels.Asset
import com.tyraen.voicekeyboard.local.LocalModels.Model

/** One download per set of weights. Offer only the languages supported by this keyboard. */
internal object TinyCatalog {
    private const val SOURCE =
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/7a22af6ecb5b28aab96afb92be6b528b079a4d7d/models"

    private class Pack(
        name: String, size: Long, val expandedBytes: Int, sha256: String, vararg codes: String
    ) {
        val languages = codes.toList()
        private val legacy = name == "en-ru-uk"
        val model = Model(
            if (legacy) "tinyasr" else "tinyasr-$name",
            if (legacy) "Telegram TinyASR" else "Telegram TinyASR · " + languages.joinToString(" / ").uppercase(),
            SOURCE, Asset("$name.tzf.gz", size, sha256)
        )
    }

    private val packs = listOf(
        Pack("en-ru-uk", 33_400_935L, 38_257_705,
            "5215d4e6c90b9c119f1267862d83833ba5b6ea9c28c5df4ebefe4265e26f2f53", "ru", "en"),
        Pack("en-es-it-pt", 32_201_841L, 36_923_569,
            "7f2dcfcf16abd076769291aff538afa48ae08697c1ec69b90c7b9896f28b2e20", "es", "it", "pt", "en"),
        Pack("fr-de", 32_274_593L, 37_013_290,
            "bad824503ae2250abab9004e36e863746e540209e01200a2294314e185a6b226", "fr", "de"),
        Pack("pl-cs-sk", 31_813_763L, 39_697_123,
            "66ecf9a7b787e9dc77e8b1eb56357e38f309101ea8c531825b34961f8da891fd", "pl"),
        Pack("hu-fi-et", 37_774_766L, 42_240_304,
            "1a9748a89206e1dd0d34111d36e9c26e6ce81118da9258287601adcaaebca353", "fi"),
        Pack("tr-az", 31_313_496L, 37_020_527,
            "8c24de3262e4615cb0734a32be7ebf9e48eaddf60d9a9bfd4f95d16bb0691a78", "tr"),
        Pack("el", 35_845_004L, 40_113_843,
            "d3f8672c1908d2bcc34c92ee33b32ea89deea0c0e94559b923d5b4a7f3cc2361", "el"),
        Pack("be", 36_771_925L, 41_182_431,
            "550c75a2e67f7d9a8f9a294a30d174ea3d4e6823035ce7905581f034c406f744", "be"),
        Pack("hi-mr-ur", 31_845_582L, 42_916_681,
            "e3e961db0dfb0fc7508b70015280a1e7aae97d5a458840ca08b7d475e59a94ed", "hi"),
        Pack("ja", 38_764_152L, 43_302_166,
            "a45ae9ceefd835f445129186d305162ee40a2c7603b2c8bd762e4a51cbb303d7", "ja"),
        Pack("ko", 37_771_646L, 42_241_406,
            "90628502ceb88b0d06f7d47a0d01f2a2c5be7ff5df940050c8a58837396a24f0", "ko"),
        Pack("zh", 37_248_428L, 49_852_403,
            "533cd1ccf30fc6f4e0308dfa81f80f0323bacc51a927c1850a24e7a8e176bb59", "zh"),
        Pack("ar", 31_288_180L, 47_732_701,
            "ab77dcb6a17fd2b4b0d0ecf1534f6b1147ab28dbabcd6e5a4c4340bdd5eeb4e3", "ar"),
        Pack("en-fa", 30_111_631L, 34_619_127,
            "026ec5da9f9eede7619f2c18e1fe2766a389dd6368f998572d2edc7cb9e36411", "fa", "en")
    )

    val all: List<Model> = packs.map { it.model }

    fun languages(model: Model): List<String> = packs.firstOrNull { it.model == model }?.languages.orEmpty()

    class Decoder(val language: String, val expandedBytes: Int)

    /** ModelStore verifies the digest on installation and uses it as the private file name. */
    fun decoder(filename: String, bytes: Long, language: String): Decoder {
        val pack = requireNotNull(packs.firstOrNull {
            filename == it.model.storageKey + ".bin" && bytes == it.model.size
        }) { "Unknown TinyASR package" }
        // Already queued recordings keep their original language after an upgrade.
        require(language in pack.languages || (pack.model.id == "tinyasr" && language == "uk")) {
            "Unsupported language for this TinyASR package"
        }
        return Decoder(if (language == "zh") "zh-Hans" else language, pack.expandedBytes)
    }
}
