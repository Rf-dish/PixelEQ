package com.pixeleq.app

import java.text.Normalizer
import kotlin.math.abs

/** Toleransi beda durasi agar kandidat masih dianggap rekaman yang sama. */
const val DURATION_TOLERANCE_MS = 3000L

/** Pembersihan metadata dan penilaian kecocokan kandidat lirik. */
object LyricsMatcher {
    private val noise = Regex(
        "(?i)\\s*[(\\[【（][^)\\]】）]*\\b(official|video|audio|lyrics?|visualizer|mv|m/v)\\b[^)\\]】）]*[)\\]】）]"
    )
    private val featBracket = Regex("(?i)\\s*[(\\[【（]\\s*(feat|ft|featuring|with)\\b[^)\\]】）]*[)\\]】）]")
    private val featTail = Regex("(?i)\\s+(feat\\.|ft\\.|featuring)\\s.*$")
    private val pipeTail = Regex("\\s*\\|.*$")
    private val bracket = Regex("[(\\[【（]([^)\\]】）]*)[)\\]】）]")
    private val dash = Regex("\\s+[-–—]\\s+")

    /** Akhiran setelah tanda hubung yang bukan bagian judul. */
    private val extra = Regex("(?i)\\b(remaster(ed)?|version|ver|edit|from|official|single|mono|stereo)\\b")

    /** Penanda rekaman yang berbeda; harus sama persis antara lagu dan kandidat. */
    private val versions = listOf(
        "live" to "\\blive\\b|现场",
        "remix" to "\\bremix\\b",
        "acoustic" to "\\b(acoustic|unplugged)\\b",
        "instrumental" to "\\b(instrumental|inst|karaoke|off vocal)\\b|伴奏",
        "sped" to "\\b(sped[ -]?up|nightcore)\\b",
        "slowed" to "\\b(slowed|reverb)\\b",
        "cover" to "\\bcover\\b",
        "demo" to "\\bdemo\\b",
        "piano" to "\\bpiano\\b",
        "orchestral" to "\\borchestra(l)?\\b",
        "english" to "\\benglish\\b",
        "japanese" to "\\bjapanese\\b",
        "korean" to "\\bkorean\\b",
        "chinese" to "\\bchinese\\b"
    ).map { it.first to Regex(it.second, RegexOption.IGNORE_CASE) }

    private val artistSplit = Regex(
        "(?i)\\s*(?:,|;|&|/|、|，|\\bfeat\\b\\.?|\\bft\\b\\.?|\\bx\\b|\\band\\b)\\s*|[()（）\\[\\]]"
    )
    private val accents = Regex("[\\u0300-\\u036f]")

    fun cleanArtist(raw: String): String =
        raw.removeSuffix(" - Topic").removeSuffix("VEVO").trim()

    /** Judul untuk dikirim ke penyedia: tanpa embel-embel video, penanda versi tetap ada. */
    fun cleanTitle(raw: String, artist: String): String {
        var title = raw.replace(noise, "").replace(featBracket, "")
            .replace(featTail, "").replace(pipeTail, "").trim()
        // "Artis - Judul" (umum pada video): ambil judulnya saja
        val parts = title.split(dash, 2)
        if (parts.size == 2 && artist.isNotEmpty() && compact(parts[0]) == compact(artist)) {
            title = parts[1].trim()
        }
        return title.ifEmpty { raw.trim() }
    }

    /** Huruf dan angka saja, huruf kecil, tanpa aksen Latin. */
    fun compact(value: String): String {
        val wide = Normalizer.normalize(value, Normalizer.Form.NFKC)
        val split = Normalizer.normalize(wide, Normalizer.Form.NFD).replace(accents, "")
        return Normalizer.normalize(split, Normalizer.Form.NFC).lowercase().filter { it.isLetterOrDigit() }
    }

    /** Inti judul, tanpa isi kurung dan akhiran versi. */
    private fun base(title: String): String {
        val parts = title.replace(bracket, " ").split(dash)
        val kept = parts.filterIndexed { i, part -> i == 0 || (!extra.containsMatchIn(part) && tags(part).isEmpty()) }
        return compact(kept.joinToString(" ")).ifEmpty { compact(title) }
    }

    private fun tags(value: String): Set<String> =
        versions.filter { it.second.containsMatchIn(value) }.map { it.first }.toSet()

    /** Penanda versi hanya dicari di kurung dan akhiran, agar "Live and Let Die" tidak dianggap live. */
    private fun versionOf(title: String): Set<String> {
        val inBrackets = bracket.findAll(title).joinToString(" ") { it.groupValues[1] }
        val suffix = title.replace(bracket, " ").split(dash).drop(1).joinToString(" ")
        return tags("$inBrackets $suffix")
    }

    private fun names(artist: String): List<String> =
        artist.split(artistSplit).map(::compact).filter { it.isNotEmpty() }

    private fun sameArtist(a: String, b: String): Boolean {
        val others = names(b)
        return names(a).any { x ->
            others.any { y -> x == y || (minOf(x.length, y.length) >= 4 && (x in y || y in x)) }
        }
    }

    private fun latin(value: String) = compact(value).any { it in 'a'..'z' }

    /** Nilai kandidat: makin kecil makin cocok, null = ditolak. */
    fun score(
        title: String, artist: String, durationMs: Long,
        foundTitle: String, foundArtist: String, foundMs: Long
    ): Long? {
        if (base(title) != base(foundTitle)) return null
        if (versionOf(title) != versionOf(foundTitle)) return null
        var diff: Long? = null
        if (durationMs > 0) {
            if (foundMs <= 0) return null
            val d = abs(foundMs - durationMs)
            if (d > DURATION_TOLERANCE_MS) return null
            diff = d
        }
        if (artist.isNotEmpty() && sameArtist(artist, foundArtist)) return diff ?: 0L
        // artis tidak cocok: hanya diterima bila durasi sangat dekat dan namanya memang tak bisa
        // dibandingkan (pemutar tanpa artis, atau beda aksara seperti "Jay Chou" vs "周杰伦")
        val close = diff ?: return null
        val incomparable = artist.isEmpty() || latin(artist) != latin(foundArtist)
        return if (incomparable && close <= 1500) close + 2000 else null
    }
}
