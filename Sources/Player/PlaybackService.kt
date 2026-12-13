package app.flux

import android.app.*
import android.content.Intent
import android.os.IBinder

// Keep the existing VLC session alive while the activity is behind the lock screen.
class PlaybackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val channel = "flux.playback"
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "Playback", NotificationManager.IMPORTANCE_LOW)
        )
        val open = Intent(this, FLUXApp::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val notification = Notification.Builder(this, channel)
            .setSmallIcon(R.drawable.play)
            .setContentTitle(intent?.getStringExtra("title") ?: "FLUX")
            .setContentText("Playing • Tap to return to FLUX")
            .setContentIntent(PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .build()
        startForeground(1, notification)
        return START_NOT_STICKY
    }
}
