package com.thienbach.dexmonitor

import android.content.ComponentName
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.media.session.MediaSessionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Uses only the active MediaSession published by the player app.
 * Controls are enabled only when that session advertises the matching action.
 */
class MediaSessionBridge : NotificationListenerService() {
    private var callback: MediaController.Callback? = null
    private var callbackController: MediaController? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        try {
            val manager = getSystemService(MediaSessionManager::class.java)
            val listener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
                chooseController(controllers.orEmpty())
            }
            sessionsListener = listener
            manager.addOnActiveSessionsChangedListener(
                listener,
                ComponentName(this, MediaSessionBridge::class.java),
                Handler(Looper.getMainLooper())
            )
            refreshSessions()
        } catch (_: Exception) {
            refreshSessions()
        }
    }

    override fun onListenerDisconnected() {
        try {
            sessionsListener?.let {
                getSystemService(MediaSessionManager::class.java).removeOnActiveSessionsChangedListener(it)
            }
        } catch (_: Exception) { }
        sessionsListener = null
        unregisterActiveCallback()
        activeController = null
        broadcastState()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) = refreshSessions()
    override fun onNotificationRemoved(sbn: StatusBarNotification?) = refreshSessions()

    private fun refreshSessions() {
        try {
            val sessions = getSystemService(MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(this, MediaSessionBridge::class.java))
            chooseController(sessions)
        } catch (_: Exception) {
            chooseController(emptyList())
        }
    }

    private fun unregisterActiveCallback() {
        try { callback?.let { callbackController?.unregisterCallback(it) } } catch (_: Exception) { }
        callback = null
        callbackController = null
    }

    private fun chooseController(controllers: List<MediaController>) {
        val selected = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull {
            it.playbackState?.state != PlaybackState.STATE_NONE
        } ?: controllers.firstOrNull()

        if (callbackController?.sessionToken != selected?.sessionToken) {
            unregisterActiveCallback()
            callbackController = selected
            callback = selected?.let { controller ->
                object : MediaController.Callback() {
                    override fun onMetadataChanged(metadata: MediaMetadata?) = broadcastState()
                    override fun onPlaybackStateChanged(state: PlaybackState?) = broadcastState()
                    override fun onSessionDestroyed() {
                        if (activeController?.sessionToken == controller.sessionToken) {
                            activeController = null
                        }
                        refreshSessions()
                    }
                }.also { cb -> try { controller.registerCallback(cb, Handler(Looper.getMainLooper())) } catch (_: Exception) { } }
            }
        }
        activeController = selected
        SoundProfileController.onForegroundPackage(this, selected?.packageName)
        broadcastState()
    }

    private fun broadcastState() {
        val controller = activeController
        val metadata = controller?.metadata
        val state = controller?.playbackState
        sendBroadcast(Intent(ACTION_MEDIA_SESSION_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_MEDIA_TITLE, metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
            putExtra(EXTRA_MEDIA_ARTIST,
                metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
            putExtra(EXTRA_MEDIA_PLAYING, state?.state == PlaybackState.STATE_PLAYING)
            putExtra(EXTRA_MEDIA_PACKAGE, controller?.packageName ?: "")
            putExtra(EXTRA_MEDIA_DURATION, metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
            putExtra(EXTRA_MEDIA_POSITION, currentPosition())
            putExtra(EXTRA_MEDIA_ACTIONS, state?.actions ?: 0L)
        })
    }

    companion object {
        const val ACTION_MEDIA_SESSION_CHANGED = "com.thienbach.dexmonitor.MEDIA_SESSION_CHANGED"
        const val EXTRA_MEDIA_TITLE = "media_title"
        const val EXTRA_MEDIA_ARTIST = "media_artist"
        const val EXTRA_MEDIA_PLAYING = "media_playing"
        const val EXTRA_MEDIA_PACKAGE = "media_package"
        const val EXTRA_MEDIA_DURATION = "media_duration"
        const val EXTRA_MEDIA_POSITION = "media_position"
        const val EXTRA_MEDIA_ACTIONS = "media_actions"
        @Volatile
        var activeController: MediaController? = null
            private set

        private fun actions(): Long = activeController?.playbackState?.actions ?: 0L
        fun canPlayPause(): Boolean {
            val state = activeController?.playbackState ?: return false
            val available = state.actions
            return if (state.state == PlaybackState.STATE_PLAYING) {
                (available and (PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
            } else {
                (available and (PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PLAY_PAUSE)) != 0L
            }
        }
        fun canSkipPrevious(): Boolean = (actions() and PlaybackState.ACTION_SKIP_TO_PREVIOUS) != 0L
        fun canSkipNext(): Boolean = (actions() and PlaybackState.ACTION_SKIP_TO_NEXT) != 0L
        fun canSeek(): Boolean = (actions() and PlaybackState.ACTION_SEEK_TO) != 0L

        fun previous(): Boolean {
            val c = activeController ?: return false
            if (!canSkipPrevious()) return false
            return try { c.transportControls.skipToPrevious(); true } catch (_: Exception) { false }
        }

        fun playPause(): Boolean {
            val c = activeController ?: return false
            val state = c.playbackState
            val available = state?.actions ?: 0L
            return try {
                if (state?.state == PlaybackState.STATE_PLAYING) {
                    if ((available and PlaybackState.ACTION_PAUSE) != 0L) c.transportControls.pause()
                    else if ((available and PlaybackState.ACTION_PLAY_PAUSE) != 0L) c.transportControls.pause()
                    else return false
                } else {
                    if ((available and PlaybackState.ACTION_PLAY) != 0L) c.transportControls.play()
                    else if ((available and PlaybackState.ACTION_PLAY_PAUSE) != 0L) c.transportControls.play()
                    else return false
                }
                true
            } catch (_: Exception) { false }
        }

        fun next(): Boolean {
            val c = activeController ?: return false
            if (!canSkipNext()) return false
            return try { c.transportControls.skipToNext(); true } catch (_: Exception) { false }
        }

        fun seekTo(positionMs: Long): Boolean {
            val c = activeController ?: return false
            if (!canSeek()) return false
            return try { c.transportControls.seekTo(positionMs.coerceAtLeast(0L)); true } catch (_: Exception) { false }
        }

        fun currentPosition(): Long {
            val controller = activeController ?: return 0L
            val state = controller.playbackState ?: return 0L
            val elapsed = (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
            val projected = if (state.state == PlaybackState.STATE_PLAYING) {
                state.position + (elapsed * state.playbackSpeed).toLong()
            } else state.position
            val duration = controller.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: Long.MAX_VALUE
            return projected.coerceIn(0L, duration.coerceAtLeast(0L))
        }
    }
}
