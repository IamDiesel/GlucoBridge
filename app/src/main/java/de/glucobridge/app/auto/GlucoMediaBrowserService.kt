package de.glucobridge.app.auto

import android.os.Bundle
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.media.MediaBrowserServiceCompat
import de.glucobridge.app.GlucoBridgeApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Optionale Media-Kachel fuer Android Auto (Coolwalk Split-Screen neben Google Maps).
 * Standardmaessig deaktiviert, damit Spotify/Podcasts nicht verdraengt werden; ueber Einstellungen schaltbar.
 */
class GlucoMediaBrowserService : MediaBrowserServiceCompat() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var session: MediaSessionCompat
    private val repo get() = (application as GlucoBridgeApp).container.glucoseRepository

    override fun onCreate() {
        super.onCreate()
        session = MediaSessionCompat(this, "GlucoBridgeAutoMedia").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = refreshNowAndPublish()
                override fun onPause() = publishCurrent()
                override fun onSkipToNext() = refreshNowAndPublish()
                override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) = refreshNowAndPublish()
            })
            isActive = true
        }
        sessionToken = session.sessionToken
        scope.launch {
            combine(repo.state, repo.settings) { _, _ -> }.collect { publishCurrent() }
        }
    }

    private fun refreshNowAndPublish() {
        publishCurrent()
        scope.launch { runCatching { repo.refreshNow() } }
    }

    private fun publishCurrent() {
        val snap = GlucoAutoRenderer.snapshot(repo.state.value, repo.settings.value)
        val bmp = GlucoAutoRenderer.renderCardBitmap(snap)
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, MEDIA_ID)
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, snap.headline)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, snap.subtitle)
                .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, "GlucoBridge CGM")
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON, bmp)
                .build()
        )
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or PlaybackStateCompat.ACTION_SKIP_TO_NEXT)
                .setState(PlaybackStateCompat.STATE_PAUSED, 0L, 1f)
                .build()
        )
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot =
        BrowserRoot(ROOT_ID, null)

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaBrowserCompat.MediaItem>>) {
        if (parentId != ROOT_ID) {
            result.sendResult(mutableListOf())
            return
        }
        val snap = GlucoAutoRenderer.snapshot(repo.state.value, repo.settings.value)
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(MEDIA_ID)
            .setTitle(snap.headline)
            .setSubtitle(snap.subtitle)
            .setIconBitmap(GlucoAutoRenderer.renderCardBitmap(snap))
            .build()
        result.sendResult(mutableListOf(MediaBrowserCompat.MediaItem(desc, MediaBrowserCompat.MediaItem.FLAG_PLAYABLE)))
    }

    override fun onDestroy() {
        scope.cancel()
        session.release()
        super.onDestroy()
    }

    private companion object {
        const val ROOT_ID = "glucobridge_auto_root"
        const val MEDIA_ID = "glucobridge_live_glucose"
    }
}
