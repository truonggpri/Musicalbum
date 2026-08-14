package com.example.musicalbum

import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.MediaStore
import android.util.LruCache
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.Animation
import android.view.animation.AnimationUtils
import android.view.animation.LinearInterpolator
import android.view.animation.RotateAnimation
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.json.JSONArray
import org.json.JSONObject
import java.io.Serializable
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

class MusicPlayerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_SONG_URI = "song_uri"
        const val EXTRA_SONG_TITLE = "song_title"
        const val EXTRA_SONG_ARTIST = "song_artist"
        const val EXTRA_PLAYLIST = "playlist"
        const val EXTRA_CURRENT_INDEX = "current_index"
        const val EXTRA_RESUME_ONLY = "resume_only"
    }

    private lateinit var imgAlbumArt: ImageView
    private lateinit var imgVinylDisc: ImageView
    private lateinit var imgBlurBackground: ImageView
    private lateinit var tvSongTitle: TextView
    private lateinit var tvArtistName: TextView
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var btnPlayPause: ImageButton
    private lateinit var btnPrevious: ImageButton
    private lateinit var btnNext: ImageButton
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var btnFavorite: ImageButton
    private lateinit var btnSyncCover: ImageButton
    private var isSyncingCover = false

    private var musicService: MusicService? = null
    private var serviceBound = false
    private var isPlaying = false
    private var isShuffle = false
    private var repeatMode = 0 // 0=off, 1=all, 2=one

    // Mỗi ImageView cần Animation RIÊNG — Animation lưu mStartTime của lần startAnimation()
    // gần nhất trong chính nó, nên dùng chung 1 instance cho 2 View khiến vòng quay
    // của đĩa than và ảnh bìa lệch pha / giật mỗi khi 1 trong 2 view bị vẽ lại.
    private var vinylRotateAnimation: RotateAnimation? = null
    private var albumArtRotateAnimation: RotateAnimation? = null
    private lateinit var visualizer: AudioVisualizerView

    // Cache bìa album đã giải mã — bấm next/prev qua lại các bài vừa xem sẽ hiện
    // ảnh ngay lập tức thay vì phải giải mã lại từ đầu mỗi lần.
    private val albumArtCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private var currentSongUri: Uri? = null
    private var pendingTrashUri: Uri? = null
    private val lyricsPrefs by lazy { getSharedPreferences("music_lyrics_prefs", Context.MODE_PRIVATE) }

    // Panel lời bài hát vuốt-để-mở — chỉ khả dụng khi bài đang phát đã có lyrics lưu sẵn.
    private lateinit var lyricsPanel: View
    private lateinit var imgSwipeLyricsHint: View
    private lateinit var imgLyricsBlurBackground: ImageView
    private lateinit var tvLyricsPanelTitle: TextView
    private lateinit var tvLyricsPanelArtist: TextView
    private lateinit var tvLyricsPanelContent: TextView
    private var hasLyricsForCurrentSong = false
    private var isLyricsPanelOpen = false
    private lateinit var swipeGestureDetector: GestureDetector
    private val lyricsBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            hideLyricsPanel()
        }
    }

    private val trashLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            pendingTrashUri?.let { uri ->
                TrashManager.trash(this, listOf(uri), TrashManager.Kind.MUSIC)
                removeSongFromPlaylist(uri)
            }
            Toast.makeText(this, "Đã chuyển vào thùng rác", Toast.LENGTH_SHORT).show()
            playAfterRemoval()
        }
    }
    private var sleepTimerMinutes = 0
    private var sleepTimerHandler: Handler? = null

    private val playlist = mutableListOf<SongInfo>()
    private var currentIndex = 0
    private var pendingPlayIndex: Int = -1 // Store song to play when service connects

    data class SongInfo(
        val uriString: String,
        val title: String,
        val artist: String
    ) : Serializable {
        val uri: Uri
            get() = Uri.parse(uriString)
    }


    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            musicService = (binder as MusicService.MusicBinder).getService()
            serviceBound = true
            musicService?.onCompletionListener = {
                runOnUiThread {
                    when (repeatMode) {
                        2 -> playSong(currentIndex)
                        else -> playNext()
                    }
                }
            }
            // Setup visualizer when service is connected
            try {
                val audioSessionId = musicService?.getAudioSessionId() ?: 0
                if (audioSessionId != 0) {
                    visualizer.setPlayer(audioSessionId)
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            // Play pending song if exists
            if (pendingPlayIndex >= 0) {
                val index = pendingPlayIndex
                pendingPlayIndex = -1
                playSongInternal(index)
            } else {
                updatePlaybackState()
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
            serviceBound = false
        }
    }

    private val seekHandler = Handler(Looper.getMainLooper())
    private val seekRunnable = object : Runnable {
        override fun run() {
            if (serviceBound && musicService != null) {
                val pos = musicService!!.getCurrentPosition()
                seekBar.progress = pos
                tvCurrentTime.text = formatDuration(pos.toLong())
            }
            seekHandler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(R.anim.slide_up, R.anim.fade_out)
        setContentView(R.layout.activity_music_player)

        initViews()
        setupListeners()
        onBackPressedDispatcher.addCallback(this, lyricsBackCallback)
        loadSongFromIntent()
        bindMusicService()
        animateEntrance()
    }

    private fun initViews() {
        imgAlbumArt = findViewById(R.id.imgAlbumArt)
        imgVinylDisc = findViewById(R.id.imgVinylDisc)
        imgBlurBackground = findViewById(R.id.imgBlurBackground)
        tvSongTitle = findViewById(R.id.tvSongTitle)
        tvArtistName = findViewById(R.id.tvArtistName)
        tvCurrentTime = findViewById(R.id.tvCurrentTime)
        tvTotalTime = findViewById(R.id.tvTotalTime)
        seekBar = findViewById(R.id.seekBar)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnPrevious = findViewById(R.id.btnPrevious)
        btnNext = findViewById(R.id.btnNext)
        btnShuffle = findViewById(R.id.btnShuffle)
        btnRepeat = findViewById(R.id.btnRepeat)
        btnFavorite = findViewById(R.id.btnFavorite)
        btnSyncCover = findViewById(R.id.btnSyncCover)

        visualizer = findViewById(R.id.visualizer)

        lyricsPanel = findViewById(R.id.lyricsPanel)
        imgSwipeLyricsHint = findViewById(R.id.imgSwipeLyricsHint)
        imgLyricsBlurBackground = findViewById(R.id.imgLyricsBlurBackground)
        tvLyricsPanelTitle = findViewById(R.id.tvLyricsPanelTitle)
        tvLyricsPanelArtist = findViewById(R.id.tvLyricsPanelArtist)
        tvLyricsPanelContent = findViewById(R.id.tvLyricsPanelContent)
        findViewById<ImageButton>(R.id.btnLyricsClose).setOnClickListener { hideLyricsPanel() }
        setupLyricsSwipeGesture()

        // Setup rotating vinyl disc
        setupRotatingDisc()
    }

    private fun setupListeners() {
        findViewById<ImageButton>(R.id.btnBack).setOnClickListener { finish() }

        btnPlayPause.setOnClickListener {
            val anim = AnimationUtils.loadAnimation(this, R.anim.scale_press)
            btnPlayPause.startAnimation(anim)
            togglePlayPause()
        }
        btnPrevious.setOnClickListener {
            val anim = AnimationUtils.loadAnimation(this, R.anim.scale_press)
            btnPrevious.startAnimation(anim)
            playPrevious()
        }
        btnNext.setOnClickListener {
            val anim = AnimationUtils.loadAnimation(this, R.anim.scale_press)
            btnNext.startAnimation(anim)
            playNext()
        }

        btnShuffle.setOnClickListener {
            isShuffle = !isShuffle
            updateShuffleButton()
            Toast.makeText(this, if (isShuffle) "Phát ngẫu nhiên: BẬT" else "Phát ngẫu nhiên: TẮT", Toast.LENGTH_SHORT).show()
        }

        btnRepeat.setOnClickListener {
            repeatMode = (repeatMode + 1) % 3
            updateRepeatButton()
        }

        btnFavorite.setOnClickListener {
            currentSongUri?.let { uri ->
                val added = FavoritesManager.toggleMusic(this, uri)
                updateFavoriteButton()
                val pulseAnim = AnimationUtils.loadAnimation(this, R.anim.pulse)
                btnFavorite.startAnimation(pulseAnim)
                Toast.makeText(this, if (added) "Đã thêm vào yêu thích ❤️" else "Đã bỏ khỏi yêu thích", Toast.LENGTH_SHORT).show()
            }
        }

        btnSyncCover.setOnClickListener { syncCoverFromInternet() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    musicService?.seekTo(progress)
                    tvCurrentTime.text = formatDuration(progress.toLong())
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        // Lyrics button
        findViewById<ImageButton>(R.id.btnLyrics).setOnClickListener {
            showLyricsDialog()
        }

        // Equalizer button
        findViewById<ImageButton>(R.id.btnEqualizer).setOnClickListener {
            showEqualizerDialog()
        }

        // Sleep timer button
        findViewById<ImageButton>(R.id.btnSleepTimer).setOnClickListener {
            showSleepTimerDialog()
        }

        // Queue button
        findViewById<ImageButton>(R.id.btnQueue).setOnClickListener {
            showQueueDialog()
        }

        // Menu button
        findViewById<ImageButton>(R.id.btnMenu).setOnClickListener {
            showMenuDialog()
        }
    }

    private fun loadSongFromIntent() {
        val uri = intent.getStringExtra(EXTRA_SONG_URI)?.let { Uri.parse(it) }
        val title = intent.getStringExtra(EXTRA_SONG_TITLE) ?: "Unknown"
        val artist = intent.getStringExtra(EXTRA_SONG_ARTIST) ?: "Unknown Artist"
        val indexFromIntent = intent.getIntExtra(EXTRA_CURRENT_INDEX, 0)
        val resumeOnly = intent.getBooleanExtra(EXTRA_RESUME_ONLY, false)
        
        // Try to get playlist from intent first
        @Suppress("UNCHECKED_CAST")
        val playlistFromIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getSerializableExtra(EXTRA_PLAYLIST, ArrayList::class.java) as? ArrayList<SongInfo>
        } else {
            @Suppress("DEPRECATION")
            intent.getSerializableExtra(EXTRA_PLAYLIST) as? ArrayList<SongInfo>
        }
        
        playlist.clear()
        if (playlistFromIntent != null && playlistFromIntent.isNotEmpty()) {
            playlist.addAll(playlistFromIntent)
        } else {
            // Fallback to loading from MediaStore
            playlist.addAll(loadPlaylistFromMediaStore())
        }

        if (uri != null) {
            currentSongUri = uri
            currentIndex = playlist.indexOfFirst { it.uri == uri }
            if (currentIndex == -1) {
                currentIndex = indexFromIntent.coerceIn(0, (playlist.size - 1).coerceAtLeast(0))
            }
            displaySongInfo(uri, title, artist)
            // Mở từ mini-player: bài này đã đang phát trong MusicService rồi, chỉ cần
            // đồng bộ UI (onServiceConnected sẽ gọi updatePlaybackState()) thay vì gọi
            // playSong() — nếu không sẽ tạo MediaPlayer mới và phát lại từ đầu.
            if (!resumeOnly) {
                playSong(currentIndex)
            }
        }
    }

    private fun loadPlaylistFromMediaStore(): List<SongInfo> {
        val result = mutableListOf<SongInfo>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        contentResolver.query(
            collection,
            projection,
            selection,
            null,
            "${MediaStore.Audio.Media.TITLE} ASC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            while (cursor.moveToNext()) {
                val songUri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                val songTitle = cursor.getString(titleCol) ?: "Unknown"
                val songArtist = cursor.getString(artistCol) ?: "Unknown Artist"
                result.add(SongInfo(songUri.toString(), songTitle, songArtist))
            }
        }
        return result
    }

    private fun bindMusicService() {
        val intent = Intent(this, MusicService::class.java)
        bindService(intent, serviceConnection, Context.BIND_AUTO_CREATE)
    }

    private fun displaySongInfo(uri: Uri, title: String, artist: String) {
        currentSongUri = uri

        // Set text NGAY LẬP TỨC, không đặt trong withEndAction của animation —
        // animateEntrance() (chạy ngay sau đó khi mở màn hình lần đầu, vd. từ
        // mini-player) sẽ gọi .animate() một lần nữa trên chính 2 view này để
        // trượt vào, khiến animation crossfade cũ bị hủy và callback set text
        // không bao giờ chạy → tên bài/ca sĩ hiển thị sai hoặc giữ giá trị cũ.
        tvSongTitle.text = title
        tvSongTitle.isSelected = true
        tvArtistName.text = artist

        // Hiệu ứng nhấp nháy nhẹ khi đổi bài (next/prev) — chỉ để đẹp mắt,
        // không ảnh hưởng dữ liệu vì text đã được set đúng ở trên rồi.
        tvSongTitle.animate().cancel()
        tvSongTitle.alpha = 0.3f
        tvSongTitle.animate().alpha(1f).setDuration(250).start()
        tvArtistName.animate().cancel()
        tvArtistName.alpha = 0.3f
        tvArtistName.animate().alpha(1f).setDuration(250).start()

        // Crossfade album art
        imgAlbumArt.animate().alpha(0.3f).setDuration(200).withEndAction {
            loadAlbumArt(uri)
            imgAlbumArt.animate().alpha(1f).setDuration(400).start()
        }.start()

        updateFavoriteButton()
        updateLyricsAvailability(uri)
        if (isLyricsPanelOpen) hideLyricsPanel(animate = false)
    }

    private fun loadAlbumArt(uri: Uri) {
        val cacheKey = uri.toString()
        // Quay lại bài vừa nghe (bấm prev/next qua lại) → hiện ảnh ngay, không giật.
        albumArtCache.get(cacheKey)?.let { cached ->
            imgAlbumArt.setImageBitmap(cached)
            imgVinylDisc.setImageBitmap(createVinylBitmap(cached))
            setBlurBackground(cached)
            return
        }
        Thread {
            try {
                val customCoverUri = MusicCoverStore.getCoverUri(this, uri)
                if (customCoverUri != null) {
                    val customBitmap = MusicCoverStore.decodeBitmapFromUri(this, customCoverUri)
                    if (customBitmap != null) {
                        albumArtCache.put(cacheKey, customBitmap)
                        runOnUiThread {
                            imgAlbumArt.setImageBitmap(customBitmap)
                            fadeInBitmap(imgVinylDisc, createVinylBitmap(customBitmap))
                            setBlurBackground(customBitmap)
                        }
                        return@Thread
                    }
                }
                val retriever = MediaMetadataRetriever()
                retriever.setDataSource(this, uri)
                val art = retriever.embeddedPicture
                val bitmap = if (art != null) {
                    BitmapFactory.decodeByteArray(art, 0, art.size)
                } else {
                    null
                }
                retriever.release()

                if (bitmap != null) {
                    albumArtCache.put(cacheKey, bitmap)
                }

                runOnUiThread {
                    if (bitmap != null) {
                        imgAlbumArt.setImageBitmap(bitmap)
                        fadeInBitmap(imgVinylDisc, createVinylBitmap(bitmap))
                        setBlurBackground(bitmap)
                    } else {
                        imgAlbumArt.setImageResource(android.R.drawable.ic_menu_gallery)
                        imgVinylDisc.setImageResource(android.R.drawable.ic_menu_gallery)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                runOnUiThread {
                    imgAlbumArt.setImageResource(android.R.drawable.ic_menu_gallery)
                    imgVinylDisc.setImageResource(android.R.drawable.ic_menu_gallery)
                }
            }
        }.start()
    }

    private fun setBlurBackground(source: Bitmap) {
        Thread {
            try {
                // Simple fast blur by scaling down and back up
                val smallWidth = 50
                val smallHeight = (smallWidth * source.height.toFloat() / source.width).toInt().coerceAtLeast(1)
                val small = Bitmap.createScaledBitmap(source, smallWidth, smallHeight, true)
                val blurred = Bitmap.createScaledBitmap(small, source.width / 4, source.height / 4, true)
                runOnUiThread {
                    imgBlurBackground.setImageBitmap(blurred)
                    imgBlurBackground.alpha = 0f
                    imgBlurBackground.animate().alpha(0.35f).setDuration(600).start()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }.start()
    }

    private fun createVinylBitmap(source: Bitmap): Bitmap {
        val size = minOf(source.width, source.height)
        val output = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = Rect(0, 0, size, size)
        val radius = size / 2f

        val xOffset = (source.width - size) / 2
        val yOffset = (source.height - size) / 2
        val srcRect = Rect(xOffset, yOffset, xOffset + size, yOffset + size)

        canvas.drawCircle(radius, radius, radius, paint)
        paint.xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, srcRect, rect, paint)

        return output
    }

    private fun animateEntrance() {
        val albumContainer = findViewById<View>(R.id.albumArtContainer)
        val controlsLayout = findViewById<View>(R.id.controlsLayout)

        // Album art: scale bounce from center
        albumContainer.alpha = 0f
        albumContainer.scaleX = 0.6f
        albumContainer.scaleY = 0.6f
        albumContainer.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(500)
            .setStartDelay(200)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.2f))
            .start()

        // Lưu ý: tvSongTitle/tvArtistName KHÔNG animate ở đây nữa — displaySongInfo()
        // đã tự lo hiệu ứng fade cho chúng (gọi trước animateEntrance() trong onCreate()).
        // Animate lại lần nữa trên cùng 2 view này từng khiến animation kia bị hủy giữa
        // chừng, làm callback set text không chạy → tên bài/ca sĩ hiển thị sai.

        // Controls: slide up from bottom
        controlsLayout.alpha = 0f
        controlsLayout.translationY = 150f
        controlsLayout.animate()
            .alpha(1f).translationY(0f)
            .setDuration(450)
            .setStartDelay(550)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        // SeekBar: fade in
        seekBar.alpha = 0f
        seekBar.animate()
            .alpha(1f)
            .setDuration(400)
            .setStartDelay(600)
            .start()

        // Favorite button: pop in
        btnFavorite.alpha = 0f
        btnFavorite.scaleX = 0f
        btnFavorite.scaleY = 0f
        btnFavorite.animate()
            .alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(350)
            .setStartDelay(650)
            .setInterpolator(android.view.animation.OvershootInterpolator())
            .start()

        // Visualizer: fade in
        visualizer.alpha = 0f
        visualizer.animate()
            .alpha(1f)
            .setDuration(500)
            .setStartDelay(700)
            .start()
    }

    private fun setupRotatingDisc() {
        vinylRotateAnimation = createDiscRotateAnimation()
        albumArtRotateAnimation = createDiscRotateAnimation()
    }

    private fun createDiscRotateAnimation(): RotateAnimation = RotateAnimation(
        0f, 360f,
        Animation.RELATIVE_TO_SELF, 0.5f,
        Animation.RELATIVE_TO_SELF, 0.5f
    ).apply {
        duration = 10000
        repeatCount = Animation.INFINITE
        interpolator = LinearInterpolator()
    }

    private fun startRotating() {
        imgVinylDisc.startAnimation(vinylRotateAnimation)
        imgAlbumArt.startAnimation(albumArtRotateAnimation)
        visualizer.startAnimation()
    }

    private fun stopRotating() {
        imgVinylDisc.clearAnimation()
        imgAlbumArt.clearAnimation()
        visualizer.stopAnimation()
    }

    private fun togglePlayPause() {
        if (!serviceBound || musicService == null) return
        
        if (musicService!!.isPlaying()) {
            musicService!!.pause()
            isPlaying = false
        } else {
            musicService!!.resume()
            isPlaying = true
        }
        updatePlayPauseButton()
        updatePlaybackState()
    }

    private fun playSong(index: Int) {
        if (index < 0 || index >= playlist.size) return
        
        if (!serviceBound || musicService == null) {
            // Store for later when service connects
            pendingPlayIndex = index
            return
        }
        
        playSongInternal(index)
    }
    
    private fun playSongInternal(index: Int) {
        if (index < 0 || index >= playlist.size) return
        currentIndex = index
        val song = playlist[currentIndex]
        displaySongInfo(song.uri, song.title, song.artist)
        musicService?.play(song.uri, song.title, song.artist)
        isPlaying = true
        updatePlaybackState()
        
        // Re-setup visualizer
        try {
            val audioSessionId = musicService?.getAudioSessionId() ?: 0
            if (audioSessionId != 0) {
                visualizer.setPlayer(audioSessionId)
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun playNext() {
        if (playlist.isEmpty()) return
        if (isShuffle) {
            playSong((0 until playlist.size).random())
        } else {
            val nextIndex = if (currentIndex < playlist.size - 1) currentIndex + 1
            else if (repeatMode == 1) 0 else currentIndex
            playSong(nextIndex)
        }
    }

    private fun playPrevious() {
        if (playlist.isEmpty()) return
        val prevIndex = if (currentIndex - 1 < 0) playlist.size - 1 else currentIndex - 1
        playSong(prevIndex)
    }

    // Gỡ bài đã chuyển vào thùng rác khỏi playlist đang giữ trong bộ nhớ — nếu không,
    // bài đó vẫn nằm trong hàng đợi và bấm lại vào nó (từ dialog Queue) sẽ chỉ im lặng
    // không phát được gì vì file đã bị xóa.
    private fun removeSongFromPlaylist(uri: Uri) {
        val index = playlist.indexOfFirst { it.uri == uri }
        if (index == -1) return
        playlist.removeAt(index)
        if (index < currentIndex) {
            currentIndex -= 1
        } else if (index == currentIndex && currentIndex >= playlist.size) {
            currentIndex = (playlist.size - 1).coerceAtLeast(0)
        }
    }

    // Phát bài kế tiếp sau khi vừa gỡ bài hiện tại khỏi playlist — currentIndex lúc
    // này đã trỏ đúng vào bài "kế tiếp" cũ (mảng đã dịch trái), nên không dùng playNext()
    // vì nó sẽ cộng thêm 1 lần nữa và bỏ sót một bài.
    private fun playAfterRemoval() {
        if (playlist.isEmpty()) {
            currentSongUri = null
            musicService?.stopPlayback()
            finish()
            return
        }
        if (isShuffle) {
            playSong((0 until playlist.size).random())
        } else {
            val index = if (currentIndex >= playlist.size) {
                if (repeatMode == 1) 0 else playlist.size - 1
            } else currentIndex
            playSong(index)
        }
    }

    private fun updatePlayPauseButton() {
        btnPlayPause.setImageResource(if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play)
    }

    private fun updateShuffleButton() {
        btnShuffle.alpha = if (isShuffle) 1.0f else 0.5f
    }

    private fun updateRepeatButton() {
        when (repeatMode) {
            0 -> {
                btnRepeat.setImageResource(android.R.drawable.ic_menu_revert)
                btnRepeat.alpha = 0.5f
                Toast.makeText(this, "Lặp lại: TẮT", Toast.LENGTH_SHORT).show()
            }
            1 -> {
                btnRepeat.setImageResource(android.R.drawable.ic_menu_revert)
                btnRepeat.alpha = 1.0f
                Toast.makeText(this, "Lặp lại: TẤT CẢ", Toast.LENGTH_SHORT).show()
            }
            2 -> {
                btnRepeat.setImageResource(android.R.drawable.ic_menu_revert)
                btnRepeat.alpha = 1.0f
                Toast.makeText(this, "Lặp lại: MỘT BÀI", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun updateFavoriteButton() {
        currentSongUri?.let { uri ->
            val isFav = FavoritesManager.isMusicFavorite(this, uri)
            btnFavorite.setImageResource(if (isFav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off)
        }
    }

    private fun updatePlaybackState() {
        if (serviceBound && musicService != null) {
            isPlaying = musicService!!.isPlaying()
            updatePlayPauseButton()
            
            val duration = musicService!!.getDuration()
            if (duration > 0) {
                seekBar.max = duration
                tvTotalTime.text = formatDuration(duration.toLong())
            }
            
            if (isPlaying) {
                startRotating()
                seekHandler.post(seekRunnable)
            } else {
                stopRotating()
                seekHandler.removeCallbacks(seekRunnable)
            }
        }
    }

    private fun formatDuration(ms: Long): String {
        val seconds = (ms / 1000) % 60
        val minutes = (ms / (1000 * 60)) % 60
        return String.format("%02d:%02d", minutes, seconds)
    }

    // Dialog methods...
    private fun showLyricsDialog() {
        val uri = currentSongUri
        if (uri == null) {
            Toast.makeText(this, "Chưa có bài hát nào đang phát", Toast.LENGTH_SHORT).show()
            return
        }
        val song = playlist.getOrNull(currentIndex)
        val title = song?.title ?: tvSongTitle.text.toString()
        val artist = song?.artist ?: tvArtistName.text.toString()
        val cacheKey = uri.toString()

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_lyrics, null)
        val etLyrics = view.findViewById<EditText>(R.id.etLyricsContent)
        val tvStatus = view.findViewById<TextView>(R.id.tvLyricsStatus)
        val progress = view.findViewById<View>(R.id.progressLyrics)

        fun fetchAndFill() {
            progress.visibility = View.VISIBLE
            tvStatus.visibility = View.VISIBLE
            tvStatus.text = "Đang tìm lời bài hát trên mạng..."
            Thread {
                val lyrics = fetchLyricsOnline(title, artist)
                runOnUiThread {
                    progress.visibility = View.GONE
                    if (lyrics != null) {
                        etLyrics.setText(lyrics)
                        tvStatus.text = "Đã tìm thấy trên mạng — bấm Lưu để giữ lại"
                        lyricsPrefs.edit().putString(cacheKey, lyrics).apply()
                    } else {
                        tvStatus.text = "Không tìm thấy trên mạng — bạn có thể nhập tay rồi bấm Lưu"
                    }
                }
            }.start()
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Lời bài hát")
            .setView(view)
            .setPositiveButton("Lưu", null)
            .setNeutralButton("Tìm trên mạng", null)
            .setNegativeButton("Đóng", null)
            .create()

        dialog.setOnShowListener {
            // Ưu tiên lời đã lưu trên máy (kể cả người dùng từng sửa tay) —
            // chỉ tự động tra mạng khi chưa có gì được lưu cho bài này.
            val saved = lyricsPrefs.getString(cacheKey, null)
            if (!saved.isNullOrBlank()) {
                etLyrics.setText(saved)
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = "Đã lưu trên máy"
            } else {
                fetchAndFill()
            }

            // Ghi đè listener mặc định của 2 nút này để chúng không tự đóng dialog
            // (Lưu cần đọc nội dung EditText trước khi đóng; Tìm trên mạng cần giữ
            // dialog mở để hiện kết quả tra cứu mới).
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = etLyrics.text.toString()
                if (text.isBlank()) {
                    lyricsPrefs.edit().remove(cacheKey).apply()
                } else {
                    lyricsPrefs.edit().putString(cacheKey, text).apply()
                }
                Toast.makeText(this, "Đã lưu lời bài hát", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                fetchAndFill()
            }
        }
        // Cập nhật lại khả năng vuốt xem lyrics dù đóng dialog bằng cách nào
        // (Lưu, Đóng, hay bấm ra ngoài) — vì lyrics vừa lưu/xóa có thể đã đổi.
        dialog.setOnDismissListener { updateLyricsAvailability(uri) }

        dialog.show()
    }

    private fun updateLyricsAvailability(uri: Uri) {
        hasLyricsForCurrentSong = !lyricsPrefs.getString(uri.toString(), null).isNullOrBlank()
        imgSwipeLyricsHint.visibility = if (hasLyricsForCurrentSong && !isLyricsPanelOpen) View.VISIBLE else View.GONE
    }

    private fun setupLyricsSwipeGesture() {
        swipeGestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val deltaX = e2.x - e1.x
                val deltaY = e2.y - e1.y
                if (kotlin.math.abs(deltaX) <= kotlin.math.abs(deltaY)) return false
                if (kotlin.math.abs(deltaX) < 90 || kotlin.math.abs(velocityX) < 200) return false
                // Bỏ qua cử chỉ bắt đầu từ vùng seekbar trở xuống — tránh xung đột với
                // thao tác kéo seekbar hoặc bấm các nút điều khiển play/prev/next.
                if (!isLyricsPanelOpen) {
                    val loc = IntArray(2)
                    seekBar.getLocationOnScreen(loc)
                    if (e1.y >= loc[1] - 40) return false
                }
                if (deltaX > 0) {
                    // Vuốt sang phải → mở lyrics (chỉ khi bài đang phát có sẵn lời).
                    if (!isLyricsPanelOpen && hasLyricsForCurrentSong) showLyricsPanel()
                } else {
                    // Vuốt sang trái → đóng lyrics nếu đang mở.
                    if (isLyricsPanelOpen) hideLyricsPanel()
                }
                return true
            }
        })
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::swipeGestureDetector.isInitialized) swipeGestureDetector.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    private fun showLyricsPanel() {
        val uri = currentSongUri ?: return
        val lyrics = lyricsPrefs.getString(uri.toString(), null)
        if (lyrics.isNullOrBlank()) return

        val song = playlist.getOrNull(currentIndex)
        tvLyricsPanelTitle.text = song?.title ?: tvSongTitle.text.toString()
        tvLyricsPanelArtist.text = song?.artist ?: tvArtistName.text.toString()
        tvLyricsPanelContent.text = lyrics
        imgLyricsBlurBackground.setImageDrawable(imgBlurBackground.drawable)
        findViewById<View>(R.id.scrollLyricsPanel).scrollTo(0, 0)

        isLyricsPanelOpen = true
        lyricsBackCallback.isEnabled = true
        imgSwipeLyricsHint.visibility = View.GONE
        lyricsPanel.translationX = lyricsPanel.width.takeIf { it > 0 }?.let { -it.toFloat() }
            ?: -resources.displayMetrics.widthPixels.toFloat()
        lyricsPanel.alpha = 1f
        lyricsPanel.visibility = View.VISIBLE
        lyricsPanel.animate()
            .translationX(0f)
            .setDuration(320)
            .setInterpolator(AnimationUtils.loadInterpolator(this, R.interpolator.emphasized_decelerate))
            .start()
    }

    private fun hideLyricsPanel(animate: Boolean = true) {
        if (!isLyricsPanelOpen && lyricsPanel.visibility != View.VISIBLE) return
        isLyricsPanelOpen = false
        lyricsBackCallback.isEnabled = false
        if (hasLyricsForCurrentSong) imgSwipeLyricsHint.visibility = View.VISIBLE
        if (!animate) {
            lyricsPanel.visibility = View.GONE
            return
        }
        lyricsPanel.animate()
            .translationX(-lyricsPanel.width.toFloat())
            .setDuration(260)
            .setInterpolator(AnimationUtils.loadInterpolator(this, R.interpolator.emphasized_accelerate))
            .withEndAction { lyricsPanel.visibility = View.GONE }
            .start()
    }

    // Thử lrclib.net trước (mã nguồn mở, không cần API key, có kho lời bài hát lớn),
    // nếu không tìm thấy thì thử lyrics.ovh làm phương án dự phòng.
    private fun fetchLyricsOnline(title: String, artist: String): String? {
        return fetchFromLrclib(title, artist) ?: fetchFromLyricsOvh(title, artist)
    }

    private fun fetchFromLrclib(title: String, artist: String): String? {
        return try {
            val url = "https://lrclib.net/api/search?track_name=${URLEncoder.encode(title, "UTF-8")}" +
                "&artist_name=${URLEncoder.encode(artist, "UTF-8")}"
            val body = httpGet(url) ?: return null
            val arr = JSONArray(body)
            for (i in 0 until arr.length()) {
                val lyrics = arr.getJSONObject(i).optString("plainLyrics", "")
                if (lyrics.isNotBlank()) return lyrics
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchFromLyricsOvh(title: String, artist: String): String? {
        return try {
            val url = "https://api.lyrics.ovh/v1/${URLEncoder.encode(artist, "UTF-8")}/${URLEncoder.encode(title, "UTF-8")}"
            val body = httpGet(url) ?: return null
            val lyrics = JSONObject(body).optString("lyrics", "")
            if (lyrics.isNotBlank()) lyrics.replace("\r\n", "\n") else null
        } catch (_: Exception) {
            null
        }
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Musicalbum-Android")
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    // Tự tìm và gắn ảnh bìa từ mạng cho bài đang phát — dùng iTunes Search API (không
    // cần API key, ảnh chất lượng cao) trước, Deezer làm phương án dự phòng nếu không
    // tìm thấy. Ảnh tải về được lưu qua MusicCoverStore giống như ảnh bìa chọn thủ công,
    // nên hiện đúng ở mọi nơi (danh sách, mini-player, màn phát nhạc).
    private fun syncCoverFromInternet() {
        if (isSyncingCover) return
        val uri = currentSongUri
        if (uri == null) {
            Toast.makeText(this, "Chưa có bài hát nào đang phát", Toast.LENGTH_SHORT).show()
            return
        }
        val song = playlist.getOrNull(currentIndex)
        val title = song?.title ?: tvSongTitle.text.toString()
        val artist = song?.artist ?: tvArtistName.text.toString()

        isSyncingCover = true
        btnSyncCover.animate().rotationBy(360f).setDuration(700).start()
        Toast.makeText(this, "Đang tìm ảnh bìa trên mạng...", Toast.LENGTH_SHORT).show()

        Thread {
            val imageUrl = fetchCoverArtUrl(title, artist)
            val bitmap = imageUrl?.let { downloadBitmap(it) }
            runOnUiThread {
                isSyncingCover = false
                if (bitmap != null && MusicCoverStore.saveCoverBitmap(this, uri, bitmap)) {
                    albumArtCache.remove(uri.toString())
                    loadAlbumArt(uri)
                    Toast.makeText(this, "Đã cập nhật ảnh bìa", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "Không tìm thấy ảnh bìa phù hợp cho bài này", Toast.LENGTH_SHORT).show()
                }
            }
        }.start()
    }

    private fun fetchCoverArtUrl(title: String, artist: String): String? {
        return fetchCoverFromItunes(title, artist) ?: fetchCoverFromDeezer(title, artist)
    }

    private fun fetchCoverFromItunes(title: String, artist: String): String? {
        return try {
            val term = URLEncoder.encode("$artist $title", "UTF-8")
            val url = "https://itunes.apple.com/search?term=$term&media=music&entity=song&limit=1"
            val body = httpGet(url) ?: return null
            val results = JSONObject(body).optJSONArray("results") ?: return null
            if (results.length() == 0) return null
            val artwork = results.getJSONObject(0).optString("artworkUrl100", "")
            if (artwork.isBlank()) return null
            // Ảnh mặc định chỉ 100x100 — đổi sang bản độ phân giải cao hơn.
            artwork.replace("100x100bb", "600x600bb")
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchCoverFromDeezer(title: String, artist: String): String? {
        return try {
            val query = URLEncoder.encode("$artist $title", "UTF-8")
            val url = "https://api.deezer.com/search?q=$query"
            val body = httpGet(url) ?: return null
            val results = JSONObject(body).optJSONArray("data") ?: return null
            if (results.length() == 0) return null
            val album = results.getJSONObject(0).optJSONObject("album") ?: return null
            val cover = album.optString("cover_big", album.optString("cover_medium", ""))
            cover.ifBlank { null }
        } catch (_: Exception) {
            null
        }
    }

    private fun downloadBitmap(urlStr: String): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Musicalbum-Android")
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun showEqualizerDialog() {
        val svc = musicService
        if (svc == null || !svc.isEqualizerAvailable()) {
            Toast.makeText(this, "Equalizer chưa sẵn sàng, vui lòng thử lại", Toast.LENGTH_SHORT).show()
            return
        }

        val view = LayoutInflater.from(this).inflate(R.layout.dialog_equalizer, null)
        val switchEnabled = view.findViewById<Switch>(R.id.switchEqEnabled)
        val spinnerPreset = view.findViewById<Spinner>(R.id.spinnerEqPreset)
        val llBands = view.findViewById<LinearLayout>(R.id.llEqBands)

        val presetNames = listOf("Tùy chỉnh") + svc.getEqualizerPresetNames()
        val presetAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, presetNames)
        presetAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        spinnerPreset.adapter = presetAdapter

        val range = svc.getEqualizerBandLevelRange()
        val minLevel = range[0]
        val maxLevel = range[1]
        val bandCount = svc.getEqualizerNumberOfBands()
        val density = resources.displayMetrics.density
        val sliderLength = (140 * density).toInt()
        val sliderThickness = (36 * density).toInt()

        // Mỗi band một cột: nhãn dB ở trên, seekbar dọc ở giữa (xoay 270° từ SeekBar
        // ngang mặc định), tần số trung tâm ở dưới. Danh sách band lấy trực tiếp từ
        // thiết bị (thường 5) nên phải build cột động thay vì hard-code trong XML.
        val bandLevelLabels = mutableListOf<TextView>()
        val bandSeekBars = mutableListOf<SeekBar>()
        for (band in 0 until bandCount) {
            val bandIndex = band.toShort()
            val column = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams((64 * density).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
            }

            val tvLevel = TextView(this).apply {
                text = "${svc.getEqualizerBandLevel(bandIndex) / 100}dB"
                textSize = 11f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@MusicPlayerActivity, R.color.text_secondary))
            }

            val sliderContainer = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(sliderThickness, sliderLength).apply {
                    topMargin = (4 * density).toInt()
                    bottomMargin = (4 * density).toInt()
                }
            }
            val seekBar = SeekBar(this).apply {
                max = (maxLevel - minLevel).toInt()
                progress = (svc.getEqualizerBandLevel(bandIndex) - minLevel).toInt()
                rotation = 270f
                layoutParams = FrameLayout.LayoutParams(sliderLength, sliderThickness, Gravity.CENTER)
            }
            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val level = (progress + minLevel).toShort()
                    svc.setEqualizerBandLevel(bandIndex, level)
                    tvLevel.text = "${level / 100}dB"
                    if (spinnerPreset.selectedItemPosition != 0) spinnerPreset.setSelection(0, false)
                }
                override fun onStartTrackingTouch(sb: SeekBar) {}
                override fun onStopTrackingTouch(sb: SeekBar) {}
            })
            sliderContainer.addView(seekBar)
            bandSeekBars.add(seekBar)
            bandLevelLabels.add(tvLevel)

            val freqHz = svc.getEqualizerCenterFreq(bandIndex)
            val tvFreq = TextView(this).apply {
                text = if (freqHz >= 1000) "${freqHz / 1000}k" else "$freqHz"
                textSize = 10f
                gravity = Gravity.CENTER
                setTextColor(ContextCompat.getColor(this@MusicPlayerActivity, R.color.text_hint))
            }

            column.addView(tvLevel)
            column.addView(sliderContainer)
            column.addView(tvFreq)
            llBands.addView(column)
        }

        val currentPreset = svc.getCurrentEqualizerPreset().toInt()
        val numPresets = presetNames.size - 1 // trừ mục "Tùy chỉnh" ở đầu danh sách
        spinnerPreset.setSelection(if (currentPreset in 0 until numPresets) currentPreset + 1 else 0)

        switchEnabled.isChecked = svc.isEqualizerEnabled()
        setEqControlsEnabled(llBands, spinnerPreset, switchEnabled.isChecked)

        switchEnabled.setOnCheckedChangeListener { _, isChecked ->
            svc.setEqualizerEnabled(isChecked)
            setEqControlsEnabled(llBands, spinnerPreset, isChecked)
        }

        spinnerPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, v: View?, position: Int, id: Long) {
                if (position == 0) return
                svc.useEqualizerPreset((position - 1).toShort())
                bandSeekBars.forEachIndexed { i, sb ->
                    val level = svc.getEqualizerBandLevel(i.toShort())
                    sb.progress = (level - minLevel).toInt()
                    bandLevelLabels[i].text = "${level / 100}dB"
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>) {}
        }

        AlertDialog.Builder(this)
            .setTitle("Equalizer")
            .setView(view)
            .setPositiveButton("Đóng", null)
            .show()
    }

    private fun setEqControlsEnabled(bandsContainer: LinearLayout, spinner: Spinner, enabled: Boolean) {
        bandsContainer.alpha = if (enabled) 1f else 0.4f
        spinner.isEnabled = enabled
        spinner.alpha = if (enabled) 1f else 0.4f
        for (i in 0 until bandsContainer.childCount) {
            setViewTreeEnabled(bandsContainer.getChildAt(i), enabled)
        }
    }

    private fun setViewTreeEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) setViewTreeEnabled(view.getChildAt(i), enabled)
        }
    }

    private fun showSleepTimerDialog() {
        val options = arrayOf("Tắt", "15 phút", "30 phút", "60 phút", "Tùy chỉnh")
        AlertDialog.Builder(this)
            .setTitle("Hẹn giờ tắt")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> cancelSleepTimer()
                    1 -> startSleepTimer(15)
                    2 -> startSleepTimer(30)
                    3 -> startSleepTimer(60)
                    4 -> { /* Custom input */ }
                }
            }
            .show()
    }

    private fun startSleepTimer(minutes: Int) {
        sleepTimerMinutes = minutes
        sleepTimerHandler?.removeCallbacksAndMessages(null)
        sleepTimerHandler = Handler(Looper.getMainLooper())
        sleepTimerHandler?.postDelayed({
            if (isPlaying) togglePlayPause()
            Toast.makeText(this, "Hẹn giờ: Đã dừng phát nhạc", Toast.LENGTH_LONG).show()
        }, minutes * 60 * 1000L)
        Toast.makeText(this, "Đã hẹn giờ tắt sau $minutes phút", Toast.LENGTH_SHORT).show()
    }

    private fun cancelSleepTimer() {
        sleepTimerHandler?.removeCallbacksAndMessages(null)
        Toast.makeText(this, "Đã hủy hẹn giờ tắt", Toast.LENGTH_SHORT).show()
    }

    private fun showQueueDialog() {
        if (playlist.isEmpty()) {
            Toast.makeText(this, "Danh sách phát trống", Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle("Danh sách phát (${playlist.size} bài)")
            .setNegativeButton("Đóng", null)
            .create()

        val recyclerView = RecyclerView(this)
        recyclerView.layoutManager = LinearLayoutManager(this)
        recyclerView.adapter = QueueAdapter(playlist, currentIndex) { index ->
            playSong(index)
            dialog.dismiss()
        }
        recyclerView.setPadding(32, 32, 32, 32)

        dialog.setView(recyclerView)
        dialog.show()
    }

    private fun showMenuDialog() {
        val options = arrayOf("Chia sẻ", "Thêm vào playlist", "Thông tin bài hát", "Đặt làm nhạc chuông", "Chuyển vào thùng rác")
        AlertDialog.Builder(this)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> shareSong()
                    1 -> currentSongUri?.let { PlaylistPicker.show(this, listOf(it)) }
                    2 -> showSongInfo()
                    3 -> Toast.makeText(this, "Tính năng đang phát triển", Toast.LENGTH_SHORT).show()
                    4 -> trashSong()
                }
            }
            .show()
    }

    private fun shareSong() {
        currentSongUri?.let { uri ->
            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "audio/*"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(shareIntent, "Chia sẻ bài hát"))
        }
    }

    private fun showSongInfo() {
        currentSongUri?.let { uri ->
            val info = getSongDetailedInfo(uri)
            AlertDialog.Builder(this)
                .setTitle("Thông tin bài hát")
                .setMessage(info)
                .setPositiveButton("OK", null)
                .show()
        }
    }

    // Không còn hộp thoại xác nhận riêng của app — chuyển vào thùng rác có thể khôi
    // phục được, Android 11+ đã tự hỏi qua hộp thoại hệ thống bên dưới rồi.
    private fun trashSong() {
        currentSongUri?.let { uri ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                pendingTrashUri = uri
                val pendingIntent = MediaStore.createTrashRequest(contentResolver, listOf(uri), true)
                trashLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
            } else {
                TrashManager.trash(this, listOf(uri), TrashManager.Kind.MUSIC)
                removeSongFromPlaylist(uri)
                Toast.makeText(this, "Đã chuyển vào thùng rác", Toast.LENGTH_SHORT).show()
                playAfterRemoval()
            }
        }
    }

    private fun getSongDetailedInfo(uri: Uri): String {
        val info = StringBuilder()
        try {
            contentResolver.query(
                uri,
                arrayOf(
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.DATA
                ),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    info.append("Tên: ${cursor.getString(0) ?: "Unknown"}\n")
                    info.append("Nghệ sĩ: ${cursor.getString(1) ?: "Unknown"}\n")
                    info.append("Album: ${cursor.getString(2) ?: "Unknown"}\n")
                    info.append("Thời lượng: ${formatDuration(cursor.getLong(3))}\n")
                    info.append("Kích thước: ${cursor.getLong(4) / 1024 / 1024} MB\n")
                    info.append("Đường dẫn: ${cursor.getString(5)}")
                }
            }
        } catch (e: Exception) {
            info.append("Không thể lấy thông tin")
        }
        return info.toString()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.fade_in, R.anim.slide_down)
    }

    override fun onDestroy() {
        super.onDestroy()
        seekHandler.removeCallbacks(seekRunnable)
        sleepTimerHandler?.removeCallbacksAndMessages(null)
        visualizer.release()
        musicService?.onCompletionListener = null
        if (serviceBound) {
            try {
                unbindService(serviceConnection)
            } catch (_: Exception) {
            }
            serviceBound = false
        }
    }

    // Nạp ảnh bìa cho hàng đợi phát — dùng lại albumArtCache/MusicCoverStore đã có sẵn,
    // không viết lại logic giải mã.
    private fun loadQueueArt(uri: Uri, imageView: ImageView) {
        val targetTag = uri.toString()
        imageView.tag = targetTag
        albumArtCache.get(targetTag)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }
        Thread {
            try {
                val customCoverUri = MusicCoverStore.getCoverUri(this, uri)
                val bitmap = if (customCoverUri != null) {
                    MusicCoverStore.decodeBitmapFromUri(this, customCoverUri)
                } else {
                    val retriever = MediaMetadataRetriever()
                    retriever.setDataSource(this, uri)
                    val art = retriever.embeddedPicture
                    val decoded = if (art != null) BitmapFactory.decodeByteArray(art, 0, art.size) else null
                    retriever.release()
                    decoded
                }
                if (bitmap != null) albumArtCache.put(targetTag, bitmap)
                runOnUiThread {
                    if (imageView.tag != targetTag) return@runOnUiThread
                    if (bitmap != null) fadeInBitmap(imageView, bitmap)
                    else imageView.setImageResource(android.R.drawable.ic_menu_gallery)
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (imageView.tag == targetTag) imageView.setImageResource(android.R.drawable.ic_menu_gallery)
                }
            }
        }.start()
    }

    // Ảnh vừa giải mã xong (không phải cache) thì mờ-dần-hiện thay vì hiện đột ngột.
    private fun fadeInBitmap(imageView: ImageView, bitmap: Bitmap) {
        imageView.alpha = 0f
        imageView.setImageBitmap(bitmap)
        imageView.animate().alpha(1f).setDuration(200).start()
    }

    inner class QueueAdapter(
        private val songs: List<SongInfo>,
        private val current: Int,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<QueueAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvIndex: TextView = view.findViewById(R.id.tvSongIndex)
            val tvTitle: TextView = view.findViewById(R.id.tvSongTitle)
            val tvArtist: TextView = view.findViewById(R.id.tvSongArtist)
            val tvDuration: TextView = view.findViewById(R.id.tvSongDuration)
            val imgAlbumArt: ImageView = view.findViewById(R.id.imgAlbumArt)
            val imgNowPlaying: ImageView = view.findViewById(R.id.imgNowPlaying)
            val cbSelect: CheckBox = view.findViewById(R.id.cbSelectSong)
            val btnHeart: ImageView = view.findViewById(R.id.btnHeartSong)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_song, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val song = songs[position]
            holder.tvIndex.text = "${position + 1}"
            holder.tvTitle.text = song.title
            holder.tvArtist.text = song.artist
            holder.tvDuration.visibility = View.GONE
            holder.cbSelect.visibility = View.GONE
            holder.btnHeart.visibility = View.GONE
            loadQueueArt(song.uri, holder.imgAlbumArt)

            val isCurrent = position == current
            holder.imgNowPlaying.visibility = if (isCurrent) View.VISIBLE else View.GONE
            holder.tvTitle.setTextColor(
                if (isCurrent) ContextCompat.getColor(holder.itemView.context, R.color.primary)
                else ContextCompat.getColor(holder.itemView.context, R.color.text_primary)
            )
            holder.itemView.setOnClickListener { onClick(position) }
        }

        override fun getItemCount() = songs.size
    }
}
