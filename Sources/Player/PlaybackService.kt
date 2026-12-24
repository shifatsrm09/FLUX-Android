package app.flux

import android.app.*
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder

// Keep the existing VLC session alive while the activity is behind the lock screen,
// and expose Now Playing controls via Android MediaSession.
class PlaybackService : Service() {
    companion object {
        @Volatile var activePlayer: PlayerScreen? = null
        @Volatile var activeArtwork: Bitmap? = null
    }

    private var session: MediaSession? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        session =
            MediaSession(this, "FLUXPlayback").apply {
                setCallback(
                    object : MediaSession.Callback() {
                        override fun onPlay() {
                            activePlayer?.remoteToggle(true)
                        }

                        override fun onPause() {
                            activePlayer?.remoteToggle(false)
                        }

                        override fun onSkipToNext() {
                            activePlayer?.remoteJumpEpisode(1)
                        }

                        override fun onSkipToPrevious() {
                            activePlayer?.remoteJumpEpisode(-1)
                        }

                        override fun onSeekTo(pos: Long) {
                            activePlayer?.remoteSeek(pos)
                        }
                    }
                )
                isActive = true
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "flux.playback"
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(channel, "Playback", NotificationManager.IMPORTANCE_LOW)
            )
        val title = intent?.getStringExtra("title") ?: "FLUX"
        val playing = intent?.getBooleanExtra("playing", true) ?: true
        val position = intent?.getLongExtra("position", 0L) ?: 0L
        val duration = intent?.getLongExtra("duration", 0L) ?: 0L
        val rate = intent?.getFloatExtra("rate", 1f) ?: 1f
        val hasPrev = intent?.getBooleanExtra("hasPrev", false) ?: false
        val hasNext = intent?.getBooleanExtra("hasNext", false) ?: false

        var actions =
            PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_SEEK_TO
        if (hasPrev) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT

        session?.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration.coerceAtLeast(0L))
                .apply { activeArtwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
                .build()
        )
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    position.coerceAtLeast(0L),
                    if (playing) rate else 0f,
                )
                .build()
        )

        val open =
            Intent(this, FLUXApp::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        val style = Notification.MediaStyle().setMediaSession(session?.sessionToken)
        val notification =
            Notification.Builder(this, channel)
                .setSmallIcon(R.drawable.play)
                .setContentTitle(title)
                .setContentText(
                    if (playing) "Playing • Tap to return to FLUX" else "Paused • Tap to return to FLUX"
                )
                .setContentIntent(
                    PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
                )
                .setStyle(style)
                .setOnlyAlertOnce(true)
                .setOngoing(playing)
                .apply { activeArtwork?.let { setLargeIcon(it) } }
                .build()
        startForeground(1, notification)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        session?.isActive = false
        session?.release()
        session = null
        super.onDestroy()
    }
}
