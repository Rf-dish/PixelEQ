package com.pixeleq.app

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import java.util.concurrent.Executors
import kotlin.math.abs

private const val PAUSED_MS = 100L // cukup sering agar resume/seek cepat terasa
private const val IDLE_MS = 250L
private const val LEAD_MS = 120L // kompensasi waktu animasi dan reaksi mata
private const val SNAP_MS = 600L // selisih di atas ini dianggap seek, langsung lompat
private const val BLEND_MS = 250f // selisih kecil diluruhkan selama kira-kira ini

private class Row(val start: Long, val text: String, val times: LongArray, val chars: IntArray)

private const val MIN_SING_MS = 1200L
private const val MAX_SING_MS = 5000L

/** Bobot nyanyi: spasi/tanda baca diabaikan; satu huruf CJK/kana/hangul kira-kira satu suku kata. */
private fun singingUnits(text: String): Int = text.sumOf { c ->
    val weight: Int = when {
        !c.isLetterOrDigit() -> 0
        c.code in 0x3040..0x30FF || c.code in 0x3400..0x9FFF || c.code in 0xAC00..0xD7AF -> 3
        else -> 1
    }
    weight
}

/**
 * Perkiraan lama baris dinyanyikan. [gap] = jarak ke baris berikutnya (null = baris terakhir).
 * Bila gap hanya sedikit lebih panjang dari perkiraan, vokal dianggap bersambung dan
 * sapuan mengisi gap; bila jauh lebih panjang, sisanya adalah jeda nafas/instrumen.
 */
private fun singingMs(text: String, gap: Long?): Long {
    val guess = (700L + singingUnits(text) * 95L).coerceIn(MIN_SING_MS, MAX_SING_MS)
    if (gap == null) return guess
    val room = gap * 9 / 10
    return if (gap <= guess * 4 / 3) minOf(room, MAX_SING_MS) else minOf(guess, room)
}

private val KEYWORD = Regex(
    "(?<!\\p{L})(?:(do+r+|ba+ng+|po+w+|gunshot|shoot)|(bo+m+|ledak(?:an)?))(?!\\p{L})" +
        "|\\b(cupid|arrow|hearts?|panah)\\b",
    RegexOption.IGNORE_CASE
)

private val ARROW_KEYWORD = Regex(
    "\\b(?:(up|rise|rising|naik)|(down|fall|falling|drop|turun))\\b",
    RegexOption.IGNORE_CASE
)

private val AUTUMN_TITLE = Regex(
    "\\b(autumn|fall|warm|warmth|sunset|golden|november|october|miss you|unspoken|secret|confess|suka|rindu|pendam|senja|hangat|gugur|lesung pipi|aki|koi|suki|omoi|ga-eul|gaeul)\\b|秋|恋|好き|想い|가을|보고",
    RegexOption.IGNORE_CASE
)

private val AUTUMN_LYRIC = Regex(
    "\\b(warm|warmth|hold you|miss you|hide|silent|unsaid|secretly|never told|adore|stay with me|hangat|memendam|rindu|diam-diam|sayang|suka|menatap|senja|suki|aitai|bogo sip)\\b|好き|会いたい|想い|보고 싶",
    RegexOption.IGNORE_CASE
)

private fun isWarmAutumnSong(title: String, lyrics: Lyrics?): Boolean {
    // Tahap 1: Cek judul terlebih dahulu (utama)
    if (AUTUMN_TITLE.containsMatchIn(title)) return true
    // Tahap 2: Jika judul ragu/tidak cocok, cek isi lirik (sekali saat dimuat)
    val lines = lyrics?.lines ?: return false
    var hits = 0
    for (line in lines) {
        hits += AUTUMN_LYRIC.findAll(line.text).count()
        if (hits >= 3) return true
    }
    return false
}

/** Easter egg: efek Cupid hanya untuk lagu "Cupid" (semua versi) dari FIFTY FIFTY. */
private fun isCupidSong(title: String, artist: String): Boolean =
    title.contains("cupid", ignoreCase = true) &&
        (artist.contains("fifty fifty", ignoreCase = true) || artist.contains("fiftyfifty", ignoreCase = true))

/**
 * Waktu kata kunci mengikuti titik sapuan: tepat bila ada tag per kata, perkiraan bila per baris.
 * [allowCupid] false = kata Cupid diabaikan seluruhnya, seakan tidak ada di daftar.
 */
private fun kineticCue(row: Row, allowCupid: Boolean): KineticCue? {
    // pistol/ledakan/cupid adalah efek utama (kata pertama menang); UP/DOWN hanya bila ketiganya tak ada
    // disaring sebelum menentukan prioritas agar kata cupid tidak mengalahkan efek lain di lagu biasa
    var found = KEYWORD.findAll(row.text).filter { allowCupid || it.groups[3] == null }.toList()
    val boom = found.firstOrNull()?.groups?.get(2) != null
    var arrow = Arrow.NONE
    val cupid = found.firstOrNull()?.groups?.get(3) != null
    // cupid: satu panah untuk kata pertama; pistol/ledakan tidak menembak pada kata cupid
    found = if (cupid) found.take(1) else found.filter { it.groups[3] == null }
    if (found.isEmpty()) {
        val moves = ARROW_KEYWORD.findAll(row.text).toList()
        // arah hanya aktif bila muncul 2x atau lebih dalam satu baris, agar "get down" dll. diabaikan.
        // Urutan grup mengikuti kemunculan pertama: bila dua arah sama-sama memenuhi, yang lebih dulu menang.
        found = moves.groupBy { it.groups[1] != null }.values.firstOrNull { it.size >= 2 } ?: return null
        arrow = if (found[0].groups[1] != null) Arrow.UP else Arrow.DOWN
    }
    val shots = LongArray(found.size) { n ->
        val at = found[n].range.first
        val i = row.chars.indexOfLast { it <= at }.coerceAtLeast(0)
        if (i >= row.times.lastIndex) row.times[i] else {
            val span = (row.chars[i + 1] - row.chars[i]).coerceAtLeast(1)
            row.times[i] + (row.times[i + 1] - row.times[i]) * (at - row.chars[i]).coerceAtLeast(0) / span
        }
    }
    return KineticCue(row.start, shots, boom, arrow, cupid)
}

private val WORD_TAG = Regex("<(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?>")

/** Menghubungkan pemutar aktif, repository, dan tampilan. Hanya berjalan antara start() dan stop(). */
class LyricsController(
    context: Context,
    private val view: LyricsView,
    private val onAutumnMood: (Boolean) -> Unit = {},
    private val source: () -> MediaController?
) {
    companion object {
        /** True selama lirik tampil dan lagu berjalan; dibaca StuntDirector. */
        var lyricsActive = false
            private set

        /** Lagu yang sedang diputar, dibaca langsung dari pemutar; dipakai dialog penyedia. */
        var currentSong: (() -> Song?)? = null
            private set

        /** Penyedia asal lirik yang sedang dipakai, beserta lagunya. */
        var activeProvider: LyricsProvider? = null
            private set
        var activeSong: Song? = null
            private set

        /** Dipanggil di main thread saat [activeProvider] berubah, sehingga dialog tak perlu polling. */
        var onActiveChanged: (() -> Unit)? = null

        private fun publish(song: Song?, provider: LyricsProvider?) {
            activeSong = song
            activeProvider = provider
            onActiveChanged?.invoke()
        }
    }

    private val prefs = Prefs(context.applicationContext)
    private var metaAt = 0L
    private var cachedMeta: MediaMetadata? = null
    private var shown: LyricFrame? = null
    private val repository = LyricsRepository(context.applicationContext)
    private val executor = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private var key: String? = null
    private var lyrics: Lyrics? = null
    private var loading = false
    @Volatile private var generation = 0
    private var rows = emptyList<Row>()
    private var cues = emptyList<KineticCue>()
    private var playing = false
    private var loadedDuration = 0L

    // jam lirik yang dihaluskan
    private var clockPos = 0.0
    private var clockAt = 0L
    private var clockValid = false

    private val songReader: () -> Song? = { readSong(source()?.metadata) }

    init {
        currentSong = songReader
    }

    private val choreographer = Choreographer.getInstance()
    private val ticker = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            update()
            // tiap frame layar hanya saat lirik sedang berjalan; status dibaca sekali di update()
            val delay = when {
                lyrics == null -> IDLE_MS
                playing -> 0L
                else -> PAUSED_MS
            }
            choreographer.postFrameCallbackDelayed(this, delay)
        }
    }

    fun start() {
        choreographer.removeFrameCallback(ticker)
        cachedMeta = null
        clockValid = false
        ticker.doFrame(System.nanoTime())
    }

    fun stop() {
        choreographer.removeFrameCallback(ticker)
        // fetch yang belum selesai dibatalkan dan diulang saat start() berikutnya
        if (lyrics == null) reset()
        lyricsActive = false
        view.hide()
    }

    fun release() {
        choreographer.removeFrameCallback(ticker)
        reset()
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        // jangan hapus milik controller baru bila activity dibuat ulang
        if (currentSong === songReader) currentSong = null
    }

    private fun readSong(meta: MediaMetadata?): Song? {
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
        if (meta == null || title.isNullOrBlank()) return null
        return Song(
            title,
            meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty(),
            meta.getString(MediaMetadata.METADATA_KEY_ALBUM).orEmpty(),
            meta.getLong(MediaMetadata.METADATA_KEY_DURATION)
        )
    }

    /** Posisi lagu: diekstrapolasi dari pemutar, koreksi kecil diluruhkan agar tidak tersendat. */
    private fun songPosition(state: PlaybackState, speed: Float, duration: Long): Long {
        val now = SystemClock.elapsedRealtime()
        var raw = state.position.coerceAtLeast(0)
        if (speed > 0f && state.lastPositionUpdateTime > 0) {
            raw += ((now - state.lastPositionUpdateTime) * speed).toLong()
        }
        if (duration > 0) raw = raw.coerceAtMost(duration)
        val elapsed = (now - clockAt).coerceAtLeast(0)
        val predicted = clockPos + elapsed * speed
        val diff = raw - predicted
        clockPos = if (!clockValid || speed == 0f || abs(diff) > SNAP_MS) {
            raw.toDouble()
        } else {
            val next = predicted + diff * (elapsed / BLEND_MS).coerceAtMost(1f)
            maxOf(next, clockPos) // koreksi kecil tidak boleh membuat sapuan mundur
        }
        clockAt = now
        clockValid = true
        return clockPos.toLong()
    }

    private fun reset() {
        lyricsActive = false
        generation++
        key = null
        lyrics = null
        loading = false
        shown = null
        clockValid = false
        publish(null, null)
    }

    private fun update() {
        val controller = source()
        // metadata bisa membawa cover art besar, jadi cukup dibaca ~4x per detik
        val now = SystemClock.elapsedRealtime()
        if (cachedMeta == null || lyrics == null || now - metaAt >= IDLE_MS) {
            cachedMeta = controller?.metadata
            metaAt = now
        }
        val meta = if (controller == null) null else cachedMeta
        val state = controller?.playbackState
        playing = state?.state == PlaybackState.STATE_PLAYING
        val title = meta?.getString(MediaMetadata.METADATA_KEY_TITLE)
        if (meta == null || title.isNullOrBlank() || state == null || state.state == PlaybackState.STATE_STOPPED ||
            state.state == PlaybackState.STATE_NONE) {
            if (loading) reset()
            onAutumnMood(false)
            lyricsActive = false
            view.hide()
            return
        }
        val artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION)
        // epoch berubah saat cache dihapus, sehingga lagu ini dimuat ulang
        val track = "$artist|$title|${prefs.lyricsEpoch}"
        // sebagian pemutar mengirim durasi belakangan: cocokkan ulang bila berubah jauh
        val durationChanged = duration > 0 && abs(duration - loadedDuration) > DURATION_TOLERANCE_MS
        if (track != key || durationChanged) {
            reset()
            key = track
            loadedDuration = duration
            loading = true
            val id = generation
            view.showSearching()
            val song = readSong(meta) ?: return
            executor.execute {
                val result = runCatching {
                    repository.find(song) { id != generation }
                }.getOrNull()
                main.post {
                    if (id != generation) return@post
                    loading = false
                    lyrics = result
                    publish(song, result?.provider)
                    result?.let {
                        rows = prepare(it)
                        val allowCupid = isCupidSong(title, artist)
                        cues = if (it.synced) rows.mapNotNull { row -> kineticCue(row, allowCupid) } else emptyList()
                    }
                    onAutumnMood(if (prefs.autumnMood) isWarmAutumnSong(title, result) else false)
                    if (result == null) view.showError()
                }
            }
            return
        }
        val found = lyrics
        if (found == null) {
            if (loading) view.showSearching()
            return
        }

        // sebagian pemutar melapor PLAYING dengan speed 0: anggap 1x agar posisi tidak membeku
        val speed = if (state.state != PlaybackState.STATE_PLAYING) 0f
            else state.playbackSpeed.takeIf { it > 0f } ?: 1f
        val position = songPosition(state, speed, duration)
        // offset positif = lirik dimajukan
        val effectivePos = position + prefs.lyricsOffset + LEAD_MS
        val index = if (found.synced) {
            rows.indexOfLast { it.start <= effectivePos }
        } else {
            // tanpa timestamp: posisi hanya perkiraan dari durasi, ditandai "≈"
            (if (duration > 0) (effectivePos * rows.size / duration).toInt() else 0)
                .coerceIn(0, rows.lastIndex)
        }
        if (found.synced && index != shown?.id) {
            // satu log per pergantian baris: adb logcat -s PixelEQ.sync
            Log.d("PixelEQ.sync", "baris=$index mulai=${rows.getOrNull(index)?.start} efektif=$effectivePos " +
                "posisiPemutar=${state.position} umurState=${SystemClock.elapsedRealtime() - state.lastPositionUpdateTime} " +
                "speed=${state.playbackSpeed} offset=${prefs.lyricsOffset}")
        }
        val frame = shown?.takeIf { it.id == index } ?: buildFrame(found, index).also { shown = it }
        view.showLyrics(frame, effectivePos, speed)
        lyricsActive = playing && prefs.lyricsVisible && view.isShown
        // yang sedang menembak didahulukan, baru pre-cue berikutnya
        view.showKinetic(if (!prefs.kineticEffects || cues.isEmpty()) null else activeCue(effectivePos))
    }

    private fun activeCue(at: Long): KineticCue? =
        cues.lastOrNull { it.live(at) } ?: cues.firstOrNull { it.preparing(at) }

    private fun buildFrame(found: Lyrics, index: Int): LyricFrame {
        val row = rows.getOrNull(index)?.takeIf { it.text.isNotEmpty() }
        val before = rows.take(index.coerceAtLeast(0)).map { it.text }.filter { it.isNotEmpty() }.takeLast(6)
        val after = rows.drop(index + 1).map { it.text }.filter { it.isNotEmpty() }.take(3)
        val current = row?.text ?: "♪" // intro atau interlude
        val sweeping = found.synced && row != null
        return LyricFrame(
            index, before,
            if (found.synced) current else "≈ $current", after,
            if (sweeping) row?.times else null, if (sweeping) row?.chars else null
        )
    }

    /** Menyiapkan titik sapuan: per kata bila ada tag <mm:ss.xx>, selain itu per baris. */
    private fun prepare(found: Lyrics): List<Row> = found.lines.mapIndexed { i, line ->
        val clean = StringBuilder()
        val times = mutableListOf<Long>()
        val chars = mutableListOf<Int>()
        var last = 0
        for (tag in WORD_TAG.findAll(line.text)) {
            clean.append(line.text.substring(last, tag.range.first))
            if (clean.isBlank()) clean.clear()
            val (m, s, f) = tag.destructured
            times.add(m.toLong() * 60_000 + s.toLong() * 1000 + f.padEnd(3, '0').toLong() - found.shiftMs)
            chars.add(clean.length)
            last = tag.range.last + 1
        }
        clean.append(line.text.substring(last))
        val text = clean.toString().trim()
        // baris berulang ([t1][t2]teks) membawa tag kata milik kemunculan pertama: abaikan tag itu
        if (times.isNotEmpty() && times.first() < line.timeMs - 1000) {
            times.clear()
            chars.clear()
        }
        val next = found.lines.getOrNull(i + 1)?.timeMs
        if (times.isEmpty()) {
            times.add(line.timeMs)
            chars.add(0)
        }
        // tag penutup di akhir baris sudah menandai selesai
        if (chars.last() < text.length) {
            // tanpa tag kata: durasi nyanyi dari awal baris; dengan tag: hanya sisa setelah tag terakhir
            var end = if (chars.last() == 0) {
                line.timeMs + singingMs(text, next?.let { it - line.timeMs })
            } else {
                val rest = times.last() + 300L + singingUnits(text.substring(chars.last())) * 95L
                if (next == null) rest else minOf(rest, next)
            }
            end = maxOf(end, times.last() + 1)
            times.add(end)
            chars.add(text.length)
        }
        Row(line.timeMs, text, times.toLongArray(), IntArray(chars.size) { minOf(chars[it], text.length) })
    }
}