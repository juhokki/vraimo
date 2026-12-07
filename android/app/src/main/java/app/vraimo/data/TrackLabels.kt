package app.vraimo.data

import java.util.Locale

// Port of web/src/trackLabel.ts (spec CHD-16).

// Broadcasts tag tracks with ISO 639-2 codes; Locale wants the 2-letter form where one exists.
private val ISO_639_2_TO_1 = mapOf(
    "ara" to "ar", "bul" to "bg", "cat" to "ca", "ces" to "cs", "cze" to "cs", "chi" to "zh", "zho" to "zh",
    "dan" to "da", "deu" to "de", "ger" to "de", "dut" to "nl", "nld" to "nl", "ell" to "el", "gre" to "el",
    "eng" to "en", "est" to "et", "fin" to "fi", "fra" to "fr", "fre" to "fr", "heb" to "he", "hin" to "hi",
    "hrv" to "hr", "hun" to "hu", "ice" to "is", "isl" to "is", "ita" to "it", "jpn" to "ja", "kor" to "ko",
    "lav" to "lv", "lit" to "lt", "nob" to "nb", "nno" to "nn", "nor" to "no", "pol" to "pl", "por" to "pt",
    "ron" to "ro", "rum" to "ro", "rus" to "ru", "slk" to "sk", "slo" to "sk", "slv" to "sl", "spa" to "es",
    "srp" to "sr", "swe" to "sv", "tha" to "th", "tur" to "tr", "ukr" to "uk", "vie" to "vi", "sme" to "se",
    "smi" to "se",
)

// Codes that mean "no real language": undetermined, private use, multiple, original/clean audio.
private val NON_LANGUAGES = setOf("und", "mis", "mul", "zxx", "qaa", "qad", "nar", "orj", "org")

private val FLAG_LABELS = mapOf(
    "visual impaired" to "audio description",
    "descriptions" to "audio description",
    "hearing impaired" to "hearing impaired",
    "comment" to "commentary",
    "dub" to "dubbed",
    "original" to "original",
    "clean effects" to "clean audio",
)

private fun languageName(code: String): String? {
    val tag = ISO_639_2_TO_1[code] ?: code
    val name = Locale.forLanguageTag(tag).getDisplayLanguage(Locale.getDefault())
    if (name.isBlank() || name.equals(code, ignoreCase = true) || name.equals(tag, ignoreCase = true)) return null
    return name.replaceFirstChar { it.titlecase(Locale.getDefault()) }
}

private fun layoutHint(channels: String): String? = when {
    channels.startsWith("5.1") -> "5.1"
    channels.startsWith("7.1") -> "7.1"
    channels == "mono" -> "mono"
    else -> null // stereo is the norm; don't clutter the label
}

private fun trackName(language: String?, index: Int): String =
    language?.takeIf { it !in NON_LANGUAGES }?.let(::languageName) ?: "Track ${index + 1}"

// Two tracks with the same label (e.g. two "Finnish"): number them so they can be told apart.
private fun disambiguate(labels: List<String>): List<String> = labels.mapIndexed { i, label ->
    if (labels.count { it == label } > 1) "$label (${labels.take(i + 1).count { it == label }})" else label
}

private fun join(parts: List<String?>): String = parts.filterNotNull().filter { it.isNotEmpty() }.distinct().joinToString(" · ")

/** E.g. "Swedish", "Finnish · audio description", "Track 3". */
fun audioTrackLabels(tracks: List<AudioTrack>): List<String> = disambiguate(
    tracks.map { t ->
        join(
            listOf(trackName(t.language, t.index), if (t.language == "qad") "audio description" else null) +
                t.flags.map { FLAG_LABELS[it] } +
                layoutHint(t.channels),
        )
    },
)

/** E.g. "Finnish", "Finnish · hearing impaired", "Swedish (2)". */
fun subtitleTrackLabels(tracks: List<SubtitleTrack>): List<String> = disambiguate(
    tracks.map { t -> join(listOf(trackName(t.language, t.index)) + t.flags.map { FLAG_LABELS[it] }) },
)
