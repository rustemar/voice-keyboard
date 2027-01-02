package com.tyraen.voicekeyboard.local

import java.text.Normalizer
import java.util.Locale

/** Exact regional names point to an existing language or script. They never select a model. */
internal object RegionalLanguageNames {
    // Drop Latin accents only. Bengali vowel signs and other non-Latin marks carry meaning.
    private val latinAccents = Regex("([a-z])\\p{Mn}+")
    private val spaces = Regex("\\s+")

    private fun key(text: String): String = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        .replace(latinAccents, "$1")
        .replace('_', '-').replace('\u2010', '-').replace('\u2011', '-')
        .replace('\u00a0', ' ').replace('\u202f', ' ')
        .replace("(", "").replace(")", "").trim().replace(spaces, " ")

    // CLDR locale labels and common names. A country alone or a related language
    // (e.g. Schweizerdeutsch, Dari or West-Vlaams) does not identify a supported route.
    private val codes = buildMap<String, String> {
        fun names(code: String, vararg forms: String) {
            for (name in forms) put(key(name), code)
        }

        names("ar", "ar-001", "العربية الفصحى الحديثة", "Modern Standard Arabic",
            "современный литературный арабский")
        names("bn", "bn-BD", "বাংলা (বাংলাদেশ)", "Bangla (Bangladesh)", "Бенгальский (Бангладеш)", "bn-IN",
            "বাংলা (ভারত)", "Bangla (India)", "Бенгальский (Индия)", "Bengali (Bangladesh)", "Bengali (India)")
        names("ckb", "سۆرانی", "Sorani Kurdish", "центральнокурдский", "Сорани", "Central Kurdish")
        names("cs", "cs-CZ", "Čeština (Česko)", "Czech (Czechia)", "Чешский (Чехия)")
        names("de", "de-AT", "Deutsch (Österreich)", "Österreichisches Deutsch", "German (Austria)",
            "Austrian German", "Немецкий (Австрия)", "австрийский немецкий", "de-CH", "Deutsch (Schweiz)",
            "Schweizer Hochdeutsch", "German (Switzerland)", "Swiss High German", "Немецкий (Швейцария)",
            "литературный швейцарский немецкий", "Swiss Standard German", "швейцарский стандартный немецкий",
            "de-DE", "Deutsch (Deutschland)", "German (Germany)", "Немецкий (Германия)",
            "Deutsch aus Deutschland")
        names("en", "en-AU", "English (Australia)", "Australian English", "Английский (Австралия)",
            "австралийский английский", "en-GB", "English (United Kingdom)", "British English", "UK English",
            "Английский (Великобритания)", "британский английский", "English UK", "английский Великобритании",
            "en-IN", "English (India)", "Английский (Индия)", "Indian English", "индийский английский", "en-US",
            "English (United States)", "American English", "US English", "Английский (Соединенные Штаты)",
            "американский английский", "United States English", "English US", "английский США", "en-CA",
            "Canadian English", "канадский английский")
        names("es", "es-MX", "español de México", "Mexican Spanish", "мексиканский испанский",
            "Rioplatense Spanish", "риоплатский испанский", "аргентинский испанский")
        names("fa", "fa-IR", "فارسی (ایران)", "Persian (Iran)", "Персидский (Иран)", "Iranian Persian",
            "иранский персидский", "Farsi", "фарси")
        names("fr", "fr-CA", "Français (Canada)", "français canadien", "French (Canada)", "Canadian French",
            "Французский (Канада)", "канадский французский", "français du Canada", "французский Канады", "fr-FR",
            "Français (France)", "French (France)", "Французский (Франция)", "français de France",
            "French of France", "французский Франции", "français québécois", "français du Québec",
            "Quebec French", "квебекский французский", "fr-CH", "français suisse", "Swiss French",
            "швейцарский французский")
        names("ku", "Northern Kurdish", "курманджи", "севернокурдский", "Kurdî (Kurmancî)")
        names("nb", "Norsk bokmål", "Norwegian Bokmål", "букмол")
        names("nl", "nl-BE", "Belgisch Nederlands", "Nederlands (België)", "Dutch (Belgium)",
            "Нидерландский (Бельгия)", "nl-NL", "Nederlands (Nederland)", "Dutch (Netherlands)",
            "Нидерландский (Нидерланды)")
        names("nn", "Norsk nynorsk", "Norwegian Nynorsk", "Нюнорск")
        names("pt", "pt-BR", "Português (Brasil)", "Portuguese (Brazil)", "Brazilian Portuguese",
            "Португальский (Бразилия)", "бразильский португальский", "português do Brasil",
            "português brasileiro", "португальский Бразилии", "pt-PT", "Português (Portugal)",
            "Portuguese (Portugal)", "European Portuguese", "Португальский (Португалия)",
            "европейский португальский", "português europeu", "português de Portugal", "португальский Португалии")
        names("ru", "ru-RU", "Русский (Россия)", "Russian (Russia)")
        names("sr", "српски ћирилица", "srpski ćirilica", "Serbian Cyrillic", "сербский кириллица")
        names("sr-Latn", "srpski latinica", "српски латиница", "Serbian Latin", "сербский латиница")
        names("uz", "Oʻzbekcha lotin", "o‘zbekcha lotin", "o’zbekcha lotin", "o'zbekcha lotin", "ozbekcha lotin",
            "Uzbek Latin", "узбекский латиница")
        names("uz-Cyrl", "Ўзбекча кирилл", "Uzbek Cyrillic", "узбекский кириллица")
        names("yue", "yue-HK", "Cantonese", "廣東話", "广东话", "粵語", "粤语", "Yue Chinese", "кантонский китайский")
        names("zh", "zh-Hans-CN", "zh-CN", "简体中文 (中国)", "Chinese (Simplified, China)",
            "китайский (упрощённый, Китай)", "zh-Hans", "简体中文", "簡體中文", "中文简体", "Simplified Chinese",
            "китайский упрощённый", "китайский упрощенный", "упрощённый китайский", "упрощенный китайский")
        names("zh-Hant", "zh-Hant-TW", "zh-TW", "繁體中文 (台灣)", "Chinese (Traditional, Taiwan)",
            "китайский (традиционный, Тайвань)", "zh-Hant", "繁體中文", "繁体中文", "中文繁體", "Traditional Chinese",
            "китайский традиционный", "традиционный китайский")
    }

    fun find(query: String): String? = codes[key(query)]
}
