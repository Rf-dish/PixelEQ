package com.pixeleq.app

import android.animation.ValueAnimator
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.Settings
import android.transition.TransitionManager
import android.view.View
import android.view.ViewGroup
import androidx.core.app.NotificationManagerCompat
import com.pixeleq.app.databinding.MiniPlayerBinding

class MiniPlayer(
    private val context: Context,
    private val ui: MiniPlayerBinding,
    private val onTint: (Int?) -> Unit = {}
) {
    private val manager = context.getSystemService(MediaSessionManager::class.java)
    private val component = ComponentName(context, MediaListener::class.java)
    private var all = listOf<MediaController>()
    private var current: MediaController? = null

    // warna bawaan tema, dipakai jika tidak ada cover art
    private val defaultBg = ui.player.cardBackgroundColor.defaultColor
    private val defaultTitle = ui.title.textColors
    private val defaultArtist = ui.artist.textColors
    private val defaultIcon = ui.play.iconTint
    private var background = defaultBg
    private var animator: ValueAnimator? = null
    private var lastText: String? = null
    private var lastArt: Bitmap? = null
    private var artShown = false

    /** Pemutar yang sedang ditampilkan, untuk baris status. */
    var playerPackage: String? = null
        private set
    var playerName: String? = null
        private set

    private fun openPlayer() {
        val pkg = current?.packageName ?: return
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return
        runCatching { context.startActivity(intent) }
    }

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = show()
        override fun onMetadataChanged(metadata: MediaMetadata?) = show()
        override fun onSessionDestroyed() = show()
    }
    private val sessions = MediaSessionManager.OnActiveSessionsChangedListener { watch(it.orEmpty()) }

    init {
        ui.art.setOnClickListener { openPlayer() }
        ui.texts.setOnClickListener { openPlayer() }
        ui.enable.setOnClickListener { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
        ui.prev.setOnClickListener { current?.transportControls?.skipToPrevious() }
        ui.next.setOnClickListener { current?.transportControls?.skipToNext() }
        ui.play.setOnClickListener {
            val c = current ?: return@setOnClickListener
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
            else c.transportControls.play()
        }
    }

    fun start() {
        val granted = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)
        ui.enable.visibility = if (granted) View.GONE else View.VISIBLE
        ui.player.visibility = View.GONE
        if (granted) runCatching {
            manager.addOnActiveSessionsChangedListener(sessions, component)
            watch(manager.getActiveSessions(component))
        }
    }

    fun stop() {
        manager.removeOnActiveSessionsChangedListener(sessions)
        all.forEach { it.unregisterCallback(callback) }
        all = emptyList()
    }

    private fun watch(list: List<MediaController>) {
        all.forEach { it.unregisterCallback(callback) }
        all = list
        all.forEach { it.registerCallback(callback) }
        show()
    }

    private fun show() {
        val c = MediaListener.pick(all)
        current = c
        val visibility = if (c == null) View.GONE else View.VISIBLE
        if (ui.player.visibility != visibility) {
            TransitionManager.beginDelayedTransition(ui.root.parent as ViewGroup)
            ui.player.visibility = visibility
        }
        if (c == null) {
            playerPackage = null
            playerName = null
            // tidak ada media: kembali ke warna bawaan
            if (artShown) {
                artShown = false
                applyTint(null)
            }
            return
        }
        val m = c.metadata
        val pm = context.packageManager
        val app = runCatching { pm.getApplicationInfo(c.packageName, 0) }.getOrNull()
        val appIcon = app?.let { pm.getApplicationIcon(it) }
        val name = app?.let { pm.getApplicationLabel(it).toString() } ?: c.packageName
        ui.appIcon.contentDescription = name
        playerPackage = c.packageName
        playerName = name

        val title = m?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Tanpa judul"
        val artist = m?.getString(MediaMetadata.METADATA_KEY_ARTIST).orEmpty()
        val text = "$title\n$artist"
        if (text != lastText) {
            lastText = text
            fade(ui.texts) {
                ui.title.text = title
                ui.artist.text = artist
            }
        }

        val art = m?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: m?.getBitmap(MediaMetadata.METADATA_KEY_ART)
        val old = lastArt
        val sameArt = if (art == null) old == null else old != null && art.sameAs(old)
        if (!artShown || !sameArt) {
            artShown = true
            lastArt = art
            fade(ui.art) {
                // tanpa cover art: ikon aplikasi mengisi lingkaran
                if (art != null) ui.art.setImageBitmap(art) else ui.art.setImageDrawable(appIcon)
            }
            applyTint(art?.let { darkTint(it) })
        }
        ui.appIcon.setImageDrawable(appIcon)
        ui.appIcon.visibility = if (art == null) View.GONE else View.VISIBLE

        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        ui.play.setIconResource(if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
        ui.play.contentDescription = if (playing) "Pause" else "Play"
        ui.ring.update(c.playbackState, m?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
    }

    private fun fade(view: View, change: () -> Unit) {
        view.animate().alpha(0f).setDuration(120).withEndAction {
            change()
            view.animate().alpha(1f).setDuration(200)
        }
    }

    /** Rata-rata warna berbobot saturasi, lalu digelapkan agar teks putih terbaca. */
    private fun darkTint(art: Bitmap): Int? = runCatching {
        val small = Bitmap.createScaledBitmap(art.copy(Bitmap.Config.ARGB_8888, false), 24, 24, true)
        val pixels = IntArray(24 * 24)
        small.getPixels(pixels, 0, 24, 0, 0, 24, 24)
        var r = 0f
        var g = 0f
        var b = 0f
        var total = 0f
        val hsv = FloatArray(3)
        for (p in pixels) {
            Color.colorToHSV(p, hsv)
            val weight = 0.05f + hsv[1] * hsv[2]
            r += Color.red(p) * weight
            g += Color.green(p) * weight
            b += Color.blue(p) * weight
            total += weight
        }
        Color.colorToHSV(Color.rgb((r / total).toInt(), (g / total).toInt(), (b / total).toInt()), hsv)
        hsv[1] = hsv[1].coerceAtMost(0.7f)
        hsv[2] = hsv[2].coerceIn(0.16f, 0.3f)
        Color.HSVToColor(hsv)
    }.getOrNull()

    private fun applyTint(tint: Int?) {
        onTint(tint)
        animator?.cancel()
        animator = ValueAnimator.ofArgb(background, tint ?: defaultBg).apply {
            duration = 400
            addUpdateListener {
                background = it.animatedValue as Int
                ui.player.setCardBackgroundColor(background)
            }
            start()
        }
        val white = ColorStateList.valueOf(Color.WHITE)
        ui.title.setTextColor(if (tint != null) white else defaultTitle)
        ui.artist.setTextColor(if (tint != null) white.withAlpha(180) else defaultArtist)
        listOf(ui.prev, ui.play, ui.next).forEach { it.iconTint = if (tint != null) white else defaultIcon }
        ui.ring.color = if (tint != null) Color.WHITE else ui.ring.accent
    }
}