package com.example.ytplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.content.ContextCompat

/**
 * Servizio in primo piano: tiene vivo il processo (e quindi l'audio della WebView)
 * e mostra la notifica con i controlli play/pausa.
 */
class PlaybackService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var session: MediaSession? = null
    private var playing = true
    private var title: String? = null

    // Stato (play/pausa) comunicato dalla MainActivity.
    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) {
            playing = i?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
            i?.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() }?.let { title = it }
            update()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        session = MediaSession(this, "ytplayer").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = sendCommand(CMD_PLAY)
                override fun onPause() = sendCommand(CMD_PAUSE)
                override fun onCustomAction(action: String, extras: android.os.Bundle?) {
                    when (action) {
                        CMD_BACK -> sendCommand(CMD_BACK)
                        CMD_FWD -> sendCommand(CMD_FWD)
                    }
                }
                override fun onFastForward() = sendCommand(CMD_FWD)
                override fun onRewind() = sendCommand(CMD_BACK)
                override fun onSkipToNext() = sendCommand(CMD_NEXT)
                override fun onSkipToPrevious() = sendCommand(CMD_PREV)
            })
            isActive = true
        }
        ContextCompat.registerReceiver(
            this, stateReceiver, IntentFilter(ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                sendBroadcast(Intent(ACTION_STOP).setPackage(packageName))
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE -> sendCommand(if (playing) CMD_PAUSE else CMD_PLAY)
            ACTION_FWD -> sendCommand(CMD_FWD)
            ACTION_BACK -> sendCommand(CMD_BACK)
            ACTION_NEXT -> sendCommand(CMD_NEXT)
            ACTION_PREV -> sendCommand(CMD_PREV)
        }
        startForegroundCompat()
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ytplayer:playback").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        return START_NOT_STICKY
    }

    private fun sendCommand(cmd: String) {
        sendBroadcast(Intent(ACTION_COMMAND).setPackage(packageName).putExtra(EXTRA_CMD, cmd))
    }

    private fun update() {
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                .addCustomAction(PlaybackState.CustomAction.Builder(
                    CMD_BACK, getString(R.string.previous), android.R.drawable.ic_media_rew).build())
                .addCustomAction(PlaybackState.CustomAction.Builder(
                    CMD_FWD, getString(R.string.next), android.R.drawable.ic_media_ff).build())
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f
                ).build()
        )
        session?.setMetadata(
            android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, title ?: getString(R.string.notif_title))
                .build()
        )
        getSystemService(NotificationManager::class.java).notify(1, buildNotification())
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_IMMUTABLE
        )
        val toggle = PendingIntent.getService(
            this, 2, Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE
        )
        val next = PendingIntent.getService(
            this, 3, Intent(this, PlaybackService::class.java).setAction(ACTION_NEXT),
            PendingIntent.FLAG_IMMUTABLE
        )
        val prev = PendingIntent.getService(
            this, 4, Intent(this, PlaybackService::class.java).setAction(ACTION_PREV),
            PendingIntent.FLAG_IMMUTABLE
        )
        val fwd = PendingIntent.getService(
            this, 5, Intent(this, PlaybackService::class.java).setAction(ACTION_FWD),
            PendingIntent.FLAG_IMMUTABLE
        )
        val back = PendingIntent.getService(
            this, 6, Intent(this, PlaybackService::class.java).setAction(ACTION_BACK),
            PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, PlaybackService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE
        )
        val toggleIcon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggleLabel = getString(if (playing) R.string.pause else R.string.play)
        fun act(icon: Int, label: String, pi: PendingIntent) = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), label, pi).build()
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title ?: getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(open)
            // In pausa la notifica si puo' scorrere via per chiudere l'app.
            .setOngoing(playing)
            .setDeleteIntent(stop)
            .addAction(act(android.R.drawable.ic_media_previous, getString(R.string.prev_track), prev))
            .addAction(act(android.R.drawable.ic_media_rew, getString(R.string.previous), back))
            .addAction(act(toggleIcon, toggleLabel, toggle))
            .addAction(act(android.R.drawable.ic_media_ff, getString(R.string.next), fwd))
            .addAction(act(android.R.drawable.ic_media_next, getString(R.string.next_track), next))
            .setStyle(Notification.MediaStyle()
                .setMediaSession(session?.sessionToken)
                .setShowActionsInCompactView(0, 2, 4))
            .build()
    }

    private fun startForegroundCompat() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Riproduzione", NotificationManager.IMPORTANCE_LOW)
        )
        update()
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(1, n)
        }
    }

    override fun onDestroy() {
        unregisterReceiver(stateReceiver)
        session?.release()
        wakeLock?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "com.example.ytplayer.STOP"
        const val ACTION_TOGGLE = "com.example.ytplayer.TOGGLE"
        const val ACTION_FWD = "com.example.ytplayer.FWD"
        const val ACTION_BACK = "com.example.ytplayer.BACK"
        const val ACTION_NEXT = "com.example.ytplayer.NEXT"
        const val ACTION_PREV = "com.example.ytplayer.PREV"
        const val ACTION_STATE = "com.example.ytplayer.STATE"
        const val ACTION_COMMAND = "com.example.ytplayer.COMMAND"
        const val EXTRA_PLAYING = "playing"
        const val EXTRA_TITLE = "title"
        const val EXTRA_CMD = "cmd"
        const val CMD_PLAY = "play"
        const val CMD_PAUSE = "pause"
        const val CMD_FWD = "fwd"
        const val CMD_BACK = "back"
        const val CMD_NEXT = "next"
        const val CMD_PREV = "prev"
        private const val CHANNEL_ID = "playback"
    }
}
