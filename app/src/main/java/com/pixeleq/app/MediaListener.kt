package com.pixeleq.app

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.service.notification.NotificationListenerService

/** Hanya sebagai kunci akses MediaSession; isi notifikasi tidak dibaca. */
class MediaListener : NotificationListenerService() {
    companion object {
        const val METROLIST = "com.metrolist.music"

        // Harus berdiri sendiri: "8D" cocok, "A8D3" atau "3600" tidak
        private val SPATIAL = Regex(
            "(?<![\\p{L}\\p{N}])(8d|16d|360|surround|spatial|reverb(ed)?|slowed|dolby)(?![\\p{L}\\p{N}])",
            RegexOption.IGNORE_CASE
        )

        fun isSpatial(text: String) = SPATIAL.containsMatchIn(text)

        fun trackText(m: MediaMetadata?): String = listOfNotNull(
            m?.getString(MediaMetadata.METADATA_KEY_TITLE),
            m?.getString(MediaMetadata.METADATA_KEY_ARTIST)
        ).joinToString(" | ")

        /**
         * Metrolist yang PLAYING, lalu pemutar lain yang PLAYING, lalu sesi jeda/buffering
         * pertama (daftar dari sistem sudah diurutkan menurut prioritas).
         */
        fun pick(sessions: List<MediaController>): MediaController? {
            val playing = sessions.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            return playing.firstOrNull { it.packageName == METROLIST }
                ?: playing.firstOrNull()
                ?: sessions.firstOrNull {
                    val state = it.playbackState?.state
                    it.metadata != null && (state == PlaybackState.STATE_PAUSED ||
                        state == PlaybackState.STATE_BUFFERING)
                }
        }
    }
}