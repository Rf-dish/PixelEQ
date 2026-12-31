package com.pixeleq.app

import android.content.Context
import android.net.Uri
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.InflaterInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

data class LyricLine(val timeMs: Long, val text: String)
data class Lyrics(
    val lines: List<LyricLine>,
    val synced: Boolean,
    val shiftMs: Long = 0,
    val provider: LyricsProvider? = null
)

/** Lagu seperti dilaporkan pemutar. */
data class Song(val title: String, val artist: String, val album: String, val durationMs: Long)

enum class LyricsKind { WORD, LINE, PLAIN }

/** Hasil pengecekan satu penyedia. [kind] null dan [failed] false = tidak ditemukan. */
data class Probe(val kind: LyricsKind?, val failed: Boolean = false)

/** Urutan deklarasi = urutan default. Nama enum disimpan di Prefs, jangan diganti. */
enum class LyricsProvider(val title: String, val description: Int) {
    LRCLIB("LRCLIB", R.string.provider_lrclib),
    KUGOU("KuGou", R.string.provider_kugou),
    BETTERLYRICS("BetterLyrics", R.string.provider_betterlyrics),
    NETEASE("NetEase", R.string.provider_netease),
    OVH("Lyrics.ovh", R.string.provider_ovh)
}

private val KRC_KEY = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)

/**
 * Pilihan per lagu -> cache -> penyedia aktif sesuai urutan di Prefs.
 * [find] dan [probe] memblokir: panggil di background thread.
 */
class LyricsRepository(context: Context) {
    private val prefs = Prefs(context)
    private val dir = File(context.cacheDir, "lyrics")
    // disimpan terpisah dari cache, sehingga "Hapus cache lirik" tidak menghapus pilihan
    private val choices = context.getSharedPreferences("lyrics_choice", Context.MODE_PRIVATE)
    private val tag = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    private val credit = Regex("^(作词|作曲|编曲|制作人|纯音乐|[词曲]\\s*[:：]).*")
    private val wordTag = Regex("<\\d+:\\d+(?:[.:]\\d+)?>")
    private val metaTag = Regex("^\\[[a-zA-Z]+:.*]$")

    /** Metadata yang sudah dibersihkan beserta kunci cache-nya. */
    private class Query(val title: String, val artist: String, val album: String, val durationMs: Long) {
        val id: String = MessageDigest.getInstance("SHA-1")
            .digest("v2|${title.lowercase()}|${artist.lowercase()}".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun query(song: Song): Query {
        val artist = LyricsMatcher.cleanArtist(song.artist)
        return Query(LyricsMatcher.cleanTitle(song.title, artist), artist, song.album, song.durationMs)
    }

    fun choice(song: Song): LyricsProvider? {
        val name = choices.getString(query(song).id, null)
        return LyricsProvider.values().find { it.name == name }
    }

    /** [provider] null = kembali otomatis. */
    fun choose(song: Song, provider: LyricsProvider?) {
        val id = query(song).id
        val edit = choices.edit()
        if (provider == null) edit.remove(id) else edit.putString(id, provider.name)
        edit.apply()
    }

    fun find(song: Song, cancelled: () -> Boolean): Lyrics? {
        val q = query(song)
        fun attempt(provider: LyricsProvider): Lyrics? =
            runCatching { load(provider, q)?.let { decode(it, q.durationMs, provider) } }.getOrNull()

        // pilihan pengguna untuk lagu ini; bila gagal, jatuh ke otomatis tanpa menghapus pilihan
        choice(song)?.let { chosen -> attempt(chosen)?.let { return it } }

        val auto = File(dir, "${q.id}.auto")
        runCatching {
            val saved = LyricsProvider.values().find { it.name == auto.readText() } ?: return@runCatching null
            cached(saved, q)?.let { decode(it, q.durationMs, saved) }
        }.getOrNull()?.let { return it }

        // lirik tersinkron selalu menang; lirik polos pertama disimpan sebagai cadangan
        var fallback: Lyrics? = null
        for ((provider, enabled) in prefs.lyricsProviders) {
            if (cancelled()) return null
            if (!enabled) continue
            val found = attempt(provider) ?: continue
            if (cancelled()) return null
            if (found.synced) {
                Log.d("PixelEQ.sync", "sumber=${provider.name} offsetLrc=${found.shiftMs}")
                save(auto, provider.name)
                return found
            }
            if (fallback == null) fallback = found
        }
        if (cancelled()) return null
        fallback?.provider?.let { save(auto, it.name) }
        return fallback
    }

    /** Cek apa yang dimiliki satu penyedia untuk [song]; hasilnya ikut masuk cache. */
    fun probe(song: Song, provider: LyricsProvider): Probe {
        val q = query(song)
        return try {
            Probe(load(provider, q)?.let { kindOf(it, q.durationMs) })
        } catch (e: Exception) {
            Log.d("PixelEQ.sync", "gagal ${provider.name}: $e")
            Probe(null, failed = true)
        }
    }

    fun clearCache() {
        dir.listFiles()?.forEach { it.delete() }
    }

    /** Baris pertama berkas = durasi lagu saat disimpan, agar versi lain tidak memakai cache ini. */
    private fun cached(provider: LyricsProvider, q: Query): String? {
        val file = File(dir, "${q.id}.${provider.name}")
        if (!file.exists()) return null
        val text = runCatching { file.readText() }.getOrNull() ?: return null
        val saved = text.substringBefore('\n').toLongOrNull() ?: return null
        if (saved > 0 && q.durationMs > 0 && abs(saved - q.durationMs) > DURATION_TOLERANCE_MS) return null
        return text.substringAfter('\n')
    }

    private fun load(provider: LyricsProvider, q: Query): String? {
        cached(provider, q)?.let { return it }
        val raw = when (provider) {
            LyricsProvider.LRCLIB -> lrclib(q)
            LyricsProvider.KUGOU -> kugou(q)
            LyricsProvider.BETTERLYRICS -> betterLyrics(q)
            LyricsProvider.NETEASE -> netEase(q)
            LyricsProvider.OVH -> get("https://api.lyrics.ovh/v1/${Uri.encode(q.artist)}/${Uri.encode(q.title)}")
                ?.let { JSONObject(it).string("lyrics") }
        } ?: return null
        if (kindOf(raw, q.durationMs) == null) return null
        save(File(dir, "${q.id}.${provider.name}"), "${q.durationMs}\n$raw")
        return raw
    }

    private fun decode(raw: String, durationMs: Long, provider: LyricsProvider): Lyrics? {
        val synced = parse(raw)
        if (synced != null) {
            // baris yang mulai setelah lagu selesai menandakan versi yang salah
            val last = synced.lines.last { it.text.isNotEmpty() }.timeMs
            if (durationMs > 0 && last > durationMs + DURATION_TOLERANCE_MS) return null
            return synced.copy(provider = provider)
        }
        return plain(raw)?.copy(provider = provider)
    }

    private fun kindOf(raw: String, durationMs: Long): LyricsKind? {
        val found = decode(raw, durationMs, LyricsProvider.LRCLIB) ?: return null
        return when {
            !found.synced -> LyricsKind.PLAIN
            wordTag.containsMatchIn(raw) -> LyricsKind.WORD
            else -> LyricsKind.LINE
        }
    }

    private fun score(q: Query, title: String, artist: String, durationMs: Long) =
        LyricsMatcher.score(q.title, q.artist, q.durationMs, title, artist, durationMs)

    private fun kugou(q: Query): String? {
        val body = get("https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&hash=" +
            "&keyword=${Uri.encode("${q.artist} - ${q.title}")}&duration=${q.durationMs.coerceAtLeast(0)}")
            ?: return null
        val list = JSONObject(body).optJSONArray("candidates") ?: return null
        val ranked = (0 until list.length()).map { list.getJSONObject(it) }.mapNotNull { o ->
            score(q, o.optString("song"), o.optString("singer"), o.optLong("duration"))?.let { it to o }
        }.sortedBy { it.first }.take(3)
        for ((_, o) in ranked) {
            val url = "https://lyrics.kugou.com/download?ver=1&client=pc&charset=utf8" +
                "&id=${o.optString("id")}&accesskey=${o.optString("accesskey")}&fmt="
            fun download(format: String): ByteArray? = get(url + format)
                ?.let { JSONObject(it).string("content") }?.let { Base64.decode(it, Base64.DEFAULT) }
            // KRC memberi timing per kata; bila gagal, pakai LRC per baris
            runCatching { download("krc")?.let(::decodeKrc) }.getOrNull()?.let { return it }
            download("lrc")?.let { return String(it) }
        }
        return null
    }

    /** "krc1" + zlib yang di-XOR; baris "[mulai,lama]<offset,lama,0>kata" -> Enhanced LRC. */
    private fun decodeKrc(data: ByteArray): String? {
        if (data.size <= 4 || String(data, 0, 4) != "krc1") return null
        val packed = ByteArray(data.size - 4) { (data[it + 4].toInt() xor KRC_KEY[it % 16]).toByte() }
        val krc = InflaterInputStream(packed.inputStream()).bufferedReader().use { it.readText() }
        val row = Regex("^\\[(\\d+),(\\d+)](.*)")
        val word = Regex("<(\\d+),(\\d+),\\d+>([^<]*)")
        val out = StringBuilder()
        // tag offset bawaan KRC ikut dibawa agar diterapkan oleh parse()
        val offset = Regex("\\[offset:\\s*[+-]?\\d+\\s*]").find(krc)?.value.orEmpty()
        for (line in krc.lines()) {
            val (start, length, rest) = row.find(line.trim())?.destructured ?: continue
            out.append('[').append(stamp(start.toLong())).append(']')
            for (m in word.findAll(rest)) {
                out.append('<').append(stamp(start.toLong() + m.groupValues[1].toLong())).append('>')
                out.append(m.groupValues[3])
            }
            out.append('<').append(stamp(start.toLong() + length.toLong())).append(">\n")
        }
        return if (out.isEmpty()) null else "$offset\n$out"
    }

    /** Tanpa API key hanya lagu yang sudah ada di cache server yang dijawab; selain itu 401. */
    private fun betterLyrics(q: Query): String? {
        val body = get("https://lyrics-api.boidu.dev/getLyrics?s=${Uri.encode(q.title)}&a=${Uri.encode(q.artist)}" +
            "&al=${Uri.encode(q.album)}&d=${q.durationMs.coerceAtLeast(0) / 1000}") ?: return null
        val ttml = JSONObject(body).string("ttml") ?: return null
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ttml.byteInputStream())
        val paragraphs = doc.getElementsByTagName("p")
        val out = StringBuilder()
        for (i in 0 until paragraphs.length) {
            val p = paragraphs.item(i) as Element
            val start = millis(p.getAttribute("begin")) ?: continue
            out.append('[').append(stamp(start)).append(']')
            var end: Long? = null
            val children = p.childNodes
            for (j in 0 until children.length) {
                val node = children.item(j)
                if (node.nodeType == Node.TEXT_NODE) {
                    out.append(node.textContent.replace(Regex("\\s+"), " "))
                } else if (node is Element && node.getAttribute("ttm:role").isEmpty()) {
                    // span berperan (terjemahan, vokal latar) dilewati
                    millis(node.getAttribute("begin"))?.let { out.append('<').append(stamp(it)).append('>') }
                    millis(node.getAttribute("end"))?.let { end = it }
                    out.append(node.textContent)
                }
            }
            end?.let { out.append('<').append(stamp(it)).append('>') }
            out.append('\n')
        }
        return out.toString().ifEmpty { null }
    }

    /** Waktu TTML: "12.3", "1:02.345", atau "1:00:02.3". */
    private fun millis(value: String): Long? {
        if (value.isEmpty()) return null
        var seconds = 0.0
        for (part in value.removeSuffix("s").split(':')) {
            seconds = seconds * 60 + (part.toDoubleOrNull() ?: return null)
        }
        return (seconds * 1000).toLong()
    }

    private fun stamp(ms: Long) =
        String.format(Locale.US, "%02d:%02d.%03d", ms / 60_000, ms / 1000 % 60, ms % 1000)

    private fun save(file: File, text: String) {
        runCatching { dir.mkdirs(); file.writeText(text) }
    }

    private fun lrclib(q: Query): String? {
        val params = "track_name=${Uri.encode(q.title)}&artist_name=${Uri.encode(q.artist)}"
        val seconds = q.durationMs / 1000
        var plainText: String? = null
        fun read(o: JSONObject): String? {
            if (score(q, o.optString("trackName"), o.optString("artistName"),
                    (o.optDouble("duration", 0.0) * 1000).toLong()) == null) return null
            if (plainText == null) plainText = o.string("plainLyrics")
            return o.string("syncedLyrics")
        }
        if (seconds > 0) {
            get("https://lrclib.net/api/get?$params&duration=$seconds")
                ?.let { read(JSONObject(it)) }?.let { return it }
        }
        fun search(url: String): String? {
            val list = JSONArray(get(url) ?: return null)
            val ranked = (0 until list.length()).map { list.getJSONObject(it) }.sortedBy { o ->
                score(q, o.optString("trackName"), o.optString("artistName"),
                    (o.optDouble("duration", 0.0) * 1000).toLong()) ?: Long.MAX_VALUE
            }
            for (o in ranked) read(o)?.let { return it }
            return null
        }
        search("https://lrclib.net/api/search?$params")?.let { return it }
        // pencarian bebas menangkap penulisan artis yang berbeda; tetap disaring oleh score()
        search("https://lrclib.net/api/search?q=${Uri.encode("${q.title} ${q.artist}")}")?.let { return it }
        return plainText
    }

    private fun netEase(q: Query): String? {
        val body = get("https://music.163.com/api/search/get?type=1&limit=10&s=" +
            Uri.encode("${q.title} ${q.artist}")) ?: return null
        val songs = JSONObject(body).optJSONObject("result")?.optJSONArray("songs") ?: return null
        val ranked = (0 until songs.length()).map { songs.getJSONObject(it) }.mapNotNull { song ->
            val artists = song.optJSONArray("artists")
            val names = if (artists == null) "" else
                (0 until artists.length()).joinToString(", ") { artists.getJSONObject(it).optString("name") }
            score(q, song.optString("name"), names, song.optLong("duration"))?.let { it to song }
        }.sortedBy { it.first }.take(3)
        for ((_, song) in ranked) {
            val lyric = get("https://music.163.com/api/song/lyric?lv=1&id=${song.getLong("id")}") ?: continue
            JSONObject(lyric).optJSONObject("lrc")?.string("lyric")?.let { return it }
        }
        return null
    }

    private fun parse(raw: String): Lyrics? {
        // [offset:+n] pada .lrc: nilai positif berarti lirik tampil lebih cepat
        val shift = Regex("(?i)\\[offset:\\s*([+-]?\\d+)\\s*]").find(raw)
            ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val lines = raw.lineSequence().flatMap { line ->
            val text = line.replace(tag, "").trim()
            if (credit.matches(text.replace(wordTag, ""))) return@flatMap emptySequence<LyricLine>()
            tag.findAll(line).map {
                val (m, s, f) = it.destructured
                val time = m.toLong() * 60_000 + s.toLong() * 1000 + f.padEnd(3, '0').toLong()
                LyricLine((time - shift).coerceAtLeast(0), text)
            }
        }.sortedBy { it.timeMs }.toList()
        return if (lines.any { it.text.isNotEmpty() }) Lyrics(lines, true, shift) else null
    }

    private fun plain(raw: String): Lyrics? {
        val lines = raw.lines()
            .map { it.trim() }
            .filter { !metaTag.matches(it) }
            .map { it.replace(tag, "").replace(wordTag, "").trim() }
            .filter { it.isNotEmpty() && !credit.matches(it) && !it.startsWith("Paroles de la chanson") }
        return if (lines.isEmpty()) null else Lyrics(lines.map { LyricLine(0, it) }, false)
    }

    private fun JSONObject.string(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

    /** null = server menjawab tidak ada; gangguan jaringan atau server dilempar sebagai exception. */
    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 5000
            c.readTimeout = 7000
            c.setRequestProperty("User-Agent", "PixelEQ (Android)")
            if ("163.com" in url) c.setRequestProperty("Referer", "https://music.163.com")
            val code = c.responseCode
            if (code >= 500 || code == 429) throw java.io.IOException("HTTP $code")
            if (code == 200) c.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            c.disconnect()
        }
    }
}
