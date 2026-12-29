package com.quickdrop.protocol

/**
 * Curated list of 115+ BCP-47 language tags supported by Android platforms
 * for QuickDrop's per-app language selector (empty string "" = System default).
 */
object SupportedLanguages {
    const val SYSTEM_TAG = ""

    val ALL_TAGS: List<String> = listOf(
        "af",      // Afrikaans
        "sq",      // Albanian
        "am",      // Amharic
        "ar",      // Arabic
        "hy",      // Armenian
        "as",      // Assamese
        "az",      // Azerbaijani
        "eu",      // Basque
        "be",      // Belarusian
        "bn",      // Bengali
        "bs",      // Bosnian
        "bg",      // Bulgarian
        "my",      // Burmese
        "ca",      // Catalan
        "ceb",     // Cebuano
        "zh-CN",   // Chinese (Simplified)
        "zh-TW",   // Chinese (Traditional)
        "zh-HK",   // Chinese (Hong Kong)
        "co",      // Corsican
        "hr",      // Croatian
        "cs",      // Czech
        "da",      // Danish
        "nl",      // Dutch
        "en",      // English
        "en-US",   // English (United States)
        "en-GB",   // English (United Kingdom)
        "en-AU",   // English (Australia)
        "en-CA",   // English (Canada)
        "en-IN",   // English (India)
        "eo",      // Esperanto
        "et",      // Estonian
        "fil",     // Filipino
        "fi",      // Finnish
        "fr",      // French
        "fr-CA",   // French (Canada)
        "fr-CH",   // French (Switzerland)
        "fy",      // Frisian
        "gl",      // Galician
        "ka",      // Georgian
        "de",      // German
        "de-AT",   // German (Austria)
        "de-CH",   // German (Switzerland)
        "el",      // Greek
        "gu",      // Gujarati
        "ht",      // Haitian Creole
        "ha",      // Hausa
        "haw",     // Hawaiian
        "he",      // Hebrew
        "hi",      // Hindi
        "hmn",     // Hmong
        "hu",      // Hungarian
        "is",      // Icelandic
        "ig",      // Igbo
        "id",      // Indonesian
        "ga",      // Irish
        "it",      // Italian
        "it-CH",   // Italian (Switzerland)
        "ja",      // Japanese
        "jv",      // Javanese
        "kn",      // Kannada
        "kk",      // Kazakh
        "km",      // Khmer
        "rw",      // Kinyarwanda
        "ko",      // Korean
        "ku",      // Kurdish
        "ky",      // Kyrgyz
        "lo",      // Lao
        "la",      // Latin
        "lv",      // Latvian
        "lt",      // Lithuanian
        "lb",      // Luxembourgish
        "mk",      // Macedonian
        "mg",      // Malagasy
        "ms",      // Malay
        "ml",      // Malayalam
        "mt",      // Maltese
        "mi",      // Maori
        "mr",      // Marathi
        "mn",      // Mongolian
        "ne",      // Nepali
        "no",      // Norwegian
        "nb",      // Norwegian Bokmål
        "nn",      // Norwegian Nynorsk
        "or",      // Odia (Oriya)
        "ps",      // Pashto
        "fa",      // Persian
        "pl",      // Polish
        "pt",      // Portuguese
        "pt-BR",   // Portuguese (Brazil)
        "pt-PT",   // Portuguese (Portugal)
        "pa",      // Punjabi
        "ro",      // Romanian
        "ru",      // Russian
        "sm",      // Samoan
        "gd",      // Scots Gaelic
        "sr",      // Serbian
        "st",      // Sesotho
        "sn",      // Shona
        "sd",      // Sindhi
        "si",      // Sinhala
        "sk",      // Slovak
        "sl",      // Slovenian
        "so",      // Somali
        "es",      // Spanish
        "es-ES",   // Spanish (Spain)
        "es-MX",   // Spanish (Mexico)
        "es-US",   // Spanish (United States)
        "su",      // Sundanese
        "sw",      // Swahili
        "sv",      // Swedish
        "tg",      // Tajik
        "ta",      // Tamil
        "tt",      // Tatar
        "te",      // Telugu
        "th",      // Thai
        "ti",      // Tigrinya
        "tr",      // Turkish
        "tk",      // Turkmen
        "uk",      // Ukrainian
        "ur",      // Urdu
        "ug",      // Uyghur
        "uz",      // Uzbek
        "vi",      // Vietnamese
        "cy",      // Welsh
        "xh",      // Xhosa
        "yi",      // Yiddish
        "yo",      // Yoruba
        "zu",      // Zulu
    )
}
