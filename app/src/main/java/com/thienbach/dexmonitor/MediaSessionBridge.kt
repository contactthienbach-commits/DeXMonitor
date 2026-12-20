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
 * Reads Android's active media sessions. It never reads notification text or content;
 * only the media session metadata and transport controls exposed by the player.
 */
class MediaSessionBridge : NotificationListenerService() {
    private var callback: MediaController.Callback? = null
    private var callbackController: MediaController? = null
    private var sessionsListener: MediaSessionManager.OnActiveSessionsChangedListener? = null

    override fun onListenerConnected() {
        super.onListenerConnected()
        refreshSessions()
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
        } catch (_: Exception) { }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        try {
            sessionsListener?.let {
                getSystemService(MediaSessionManager::class.java)
                    .removeOnActiveSessionsChangedListener(it)
            }
        } catch (_: Exception) { }
        sessionsListener = null
        activeController = null
        broadcastState()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        refreshSessions()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refreshSessions()
    }

    private fun refreshSessions() {
        try {
            val sessions = getSystemService(android.media.session.MediaSessionManager::class.java)
                .getActiveSessions(ComponentName(this, MediaSessionBridge::class.java))
            chooseController(sessions)
        } catch (_: SecurityException) {
            activeController = null
            broadcastState()
        } catch (_: Exception) {
            activeController = null
            broadcastState()
        }
    }

    private fun chooseController(controllers: List<MediaController>) {
        val selected = controllers.firstOrNull {
            it.playbackState?.state == PlaybackState.STATE_PLAYING
        } ?: controllers.firstOrNull()
        activeController = selected
        callback?.let { old -> try { callbackController?.unregisterCallback(old) } catch (_: Exception) { } }
        callbackController = selected
        callback = selected?.let {
            object : MediaController.Callback() {
                override fun onMetadataChanged(metadata: MediaMetadata?) = broadcastState()
                override fun onPlaybackStateChanged(state: PlaybackState?) = broadcastState()
                override fun onSessionDestroyed() {
                    activeController = null
                    broadcastState()
                    refreshSessions()
                }
            }.also { cb -> try { it.registerCallback(cb) } catch (_: Exception) { } }
        }
        broadcastState()
    }

    private fun broadcastState() {
        val controller = activeController
        val metadata = controller?.metadata
        val state = controller?.playbackState?.state ?: PlaybackState.STATE_NONE
        sendBroadcast(Intent(MonitorService.ACTION_MEDIA_SESSION_CHANGED).apply {
            setPackage(packageName)
            putExtra(MonitorService.EXTRA_MEDIA_TITLE, metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
            putExtra(MonitorService.EXTRA_MEDIA_ARTIST, metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
            putExtra(MonitorService.EXTRA_MEDIA_PLAYING, state == PlaybackState.STATE_PLAYING)
            putExtra(MonitorService.EXTRA_MEDIA_PACKAGE, controller?.packageName ?: "")
            putExtra(MonitorService.EXTRA_MEDIA_DURATION, metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L)
            putExtra(MonitorService.EXTRA_MEDIA_POSITION, controller?.playbackState?.position ?: 0L)
        })
    }

    companion object {
        @Volatile
        var activeController: MediaController? = null
            private set

        fun previous() {
            try { activeController?.transportControls?.skipToPrevious() } catch (_: Exception) { }
        }

        fun playPause() {
            val c = activeController ?: return
            try {
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
                else c.transportControls.play()
            } catch (_: Exception) { }
        }

        fun next() {
            try { activeController?.transportControls?.skipToNext() } catch (_: Exception) { }
        }

        fun seekTo(positionMs: Long) {
            try { activeController?.transportControls?.seekTo(positionMs.coerceAtLeast(0L)) } catch (_: Exception) { }
        }

        fun currentPosition(): Long {
            val state = activeController?.playbackState ?: return 0L
            val elapsed = (SystemClock.elapsedRealtime() - state.lastPositionUpdateTime).coerceAtLeast(0L)
            val projected = state.position + (elapsed * state.playbackSpeed).toLong()
            val duration = activeController?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: Long.MAX_VALUE
            return projected.coerceIn(0L, duration.coerceAtLeast(0L))
        }
    }
}
