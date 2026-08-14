package com.example.musicalbum

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.media.audiofx.Equalizer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

class MusicService : Service() {

    companion object {
        const val CHANNEL_ID = "music_playback_channel"
        const val NOTIFICATION_ID = 1
        const val ACTION_PLAY = "action_play"
        const val ACTION_PAUSE = "action_pause"
        const val ACTION_STOP = "action_stop"
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_ARTIST = "extra_artist"
        private const val EQ_PREFS = "music_equalizer_prefs"
        private const val KEY_EQ_ENABLED = "eq_enabled"
        private const val KEY_EQ_PRESET = "eq_preset"
        private const val KEY_EQ_BAND_PREFIX = "eq_band_"
    }

    private var mediaPlayer: MediaPlayer? = null
    private var currentTitle = ""
    private var currentArtist = ""
    private var currentSongUri: Uri? = null
    private var equalizer: Equalizer? = null
    private val eqPrefs: SharedPreferences by lazy { getSharedPreferences(EQ_PREFS, Context.MODE_PRIVATE) }
    var onCompletionListener: (() -> Unit)? = null

    inner class MusicBinder : Binder() {
        fun getService(): MusicService = this@MusicService
    }

    private val binder = MusicBinder()

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PLAY -> {
                val uriStr = intent.getStringExtra(EXTRA_URI)
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "Đang phát"
                val artist = intent.getStringExtra(EXTRA_ARTIST) ?: "---"
                if (uriStr != null) {
                    play(Uri.parse(uriStr), title, artist)
                }
            }
            ACTION_PAUSE -> pause()
            ACTION_STOP -> {
                stopPlayback()
                stopForeground(true)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    fun play(uri: Uri, title: String, artist: String) {
        // Đưa service sang trạng thái "started" — nếu chỉ "bound" (qua bindService),
        // hệ thống sẽ hủy service ngay khi client cuối cùng unbind (vd. rời tab Nhạc
        // khi ViewPager2 hủy view của MusicFragment), khiến nhạc tắt đột ngột dù
        // thông báo vẫn hiển thị "đang phát". Gọi startService để nó chỉ dừng khi
        // nhận ACTION_STOP rõ ràng.
        startService(Intent(this, MusicService::class.java))
        currentSongUri = uri
        currentTitle = title
        currentArtist = artist
        mediaPlayer?.release()
        mediaPlayer = MediaPlayer.create(this, uri)
        mediaPlayer?.start()
        mediaPlayer?.setOnCompletionListener {
            onCompletionListener?.invoke()
        }
        setupEqualizer()
        if (canShowNotification()) {
            runCatching {
                startForeground(NOTIFICATION_ID, buildNotification(title, artist, true))
            }
        }
    }

    // MediaPlayer mới (mỗi lần play()) có audio session riêng, nên Equalizer phải
    // được tạo lại và áp dụng lại cấu hình đã lưu (preset/band level/bật-tắt) mỗi
    // lần đổi bài — không thì chỉnh equalizer chỉ có tác dụng với bài hiện tại.
    private fun setupEqualizer() {
        equalizer?.release()
        equalizer = null
        val sessionId = mediaPlayer?.audioSessionId ?: return
        equalizer = runCatching {
            Equalizer(0, sessionId).apply {
                val savedPreset = eqPrefs.getInt(KEY_EQ_PRESET, -1)
                if (savedPreset in 0 until numberOfPresets.toInt()) {
                    usePreset(savedPreset.toShort())
                } else {
                    for (band in 0 until numberOfBands) {
                        val saved = eqPrefs.getInt(KEY_EQ_BAND_PREFIX + band, Int.MIN_VALUE)
                        if (saved != Int.MIN_VALUE) {
                            setBandLevel(band.toShort(), saved.toShort())
                        }
                    }
                }
                enabled = eqPrefs.getBoolean(KEY_EQ_ENABLED, false)
            }
        }.getOrNull()
    }

    fun isEqualizerAvailable(): Boolean = equalizer != null

    fun isEqualizerEnabled(): Boolean = equalizer?.enabled == true

    fun setEqualizerEnabled(enabled: Boolean) {
        runCatching { equalizer?.enabled = enabled }
        eqPrefs.edit().putBoolean(KEY_EQ_ENABLED, enabled).apply()
    }

    fun getEqualizerNumberOfBands(): Short = equalizer?.numberOfBands ?: 0

    fun getEqualizerBandLevelRange(): ShortArray = equalizer?.bandLevelRange ?: shortArrayOf(-1500, 1500)

    fun getEqualizerBandLevel(band: Short): Short = equalizer?.getBandLevel(band) ?: 0

    fun getEqualizerCenterFreq(band: Short): Int = runCatching { equalizer?.getCenterFreq(band)?.div(1000) }.getOrNull() ?: 0

    fun setEqualizerBandLevel(band: Short, level: Short) {
        runCatching { equalizer?.setBandLevel(band, level) }
        eqPrefs.edit()
            .putInt(KEY_EQ_BAND_PREFIX + band, level.toInt())
            .putInt(KEY_EQ_PRESET, -1) // chỉnh tay tách khỏi preset đang chọn
            .apply()
    }

    fun getEqualizerPresetNames(): List<String> {
        val eq = equalizer ?: return emptyList()
        return (0 until eq.numberOfPresets).map { eq.getPresetName(it.toShort()) }
    }

    fun getCurrentEqualizerPreset(): Short = eqPrefs.getInt(KEY_EQ_PRESET, -1).toShort()

    fun useEqualizerPreset(preset: Short) {
        runCatching { equalizer?.usePreset(preset) }
        eqPrefs.edit().putInt(KEY_EQ_PRESET, preset.toInt()).apply()
    }

    fun pause() {
        mediaPlayer?.pause()
        updateNotification(false)
    }

    fun resume() {
        mediaPlayer?.start()
        updateNotification(true)
    }

    fun isPlaying(): Boolean = mediaPlayer?.isPlaying == true

    fun getCurrentPosition(): Int = mediaPlayer?.currentPosition ?: 0

    fun getDuration(): Int = mediaPlayer?.duration ?: 0

    fun seekTo(position: Int) {
        mediaPlayer?.seekTo(position)
    }

    fun getAudioSessionId(): Int {
        return mediaPlayer?.audioSessionId ?: 0
    }

    fun getCurrentSongUri(): Uri? = currentSongUri

    fun getCurrentTitle(): String = currentTitle

    fun getCurrentArtist(): String = currentArtist

    fun stopPlayback() {
        equalizer?.release()
        equalizer = null
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
    }

    private fun updateNotification(playing: Boolean) {
        if (!canShowNotification()) return
        val nm = getSystemService(NotificationManager::class.java)
        runCatching {
            nm.notify(NOTIFICATION_ID, buildNotification(currentTitle, currentArtist, playing))
        }
    }

    private fun buildNotification(title: String, artist: String, isPlaying: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingOpen = PendingIntent.getActivity(
            this, 0, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, MusicService::class.java).apply {
            action = ACTION_STOP
        }
        val pendingStop = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(title)
            .setContentText(artist)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pendingOpen)
            .setOngoing(isPlaying)
            .addAction(
                Notification.Action.Builder(
                    null, "Dừng", pendingStop
                ).build()
            )
            .build()
    }

    private fun canShowNotification(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            this,
            android.Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Phát nhạc",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Kênh thông báo phát nhạc nền"
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        equalizer?.release()
        equalizer = null
        mediaPlayer?.release()
        mediaPlayer = null
    }
}
