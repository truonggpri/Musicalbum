package com.example.musicalbum

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.github.chrisbanes.photoview.PhotoView

// Xem trước 1 tệp Drive (ảnh/video) trước khi quyết định "Nhập vào thư viện" — phát
// trực tiếp qua URL tải của Drive kèm access token trong header Authorization, không
// tải hẳn tệp về máy chỉ để xem, chỉ tải thật khi bấm Nhập.
class DrivePreviewActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_FILE_ID = "file_id"
        const val EXTRA_FILE_NAME = "file_name"
        const val EXTRA_MIME_TYPE = "mime_type"
    }

    private var player: ExoPlayer? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
        setContentView(R.layout.activity_drive_preview)

        val fileId = intent.getStringExtra(EXTRA_FILE_ID) ?: return
        val fileName = intent.getStringExtra(EXTRA_FILE_NAME) ?: "Tệp"
        val mimeType = intent.getStringExtra(EXTRA_MIME_TYPE) ?: ""

        val photoView = findViewById<PhotoView>(R.id.photoPreview)
        val playerView = findViewById<PlayerView>(R.id.playerViewPreview)
        val progressBar = findViewById<ProgressBar>(R.id.progressPreview)
        val tvName = findViewById<TextView>(R.id.tvPreviewName)
        val btnImport = findViewById<TextView>(R.id.btnPreviewImport)

        tvName.text = fileName
        findViewById<ImageView>(R.id.btnPreviewBack).setOnClickListener { finish() }

        val account = DriveManager.getSignedInAccount(this)
        if (account == null) {
            Toast.makeText(this, "Phiên đăng nhập Google Drive đã hết hạn", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        btnImport.setOnClickListener {
            btnImport.isEnabled = false
            btnImport.text = " Đang nhập..."
            val drive = DriveManager.getDriveService(this, account)
            val entry = DriveManager.DriveEntry(fileId, fileName, mimeType, 0L, false)
            Thread {
                val ok = DriveManager.importFile(this, drive, entry)
                mainHandler.post {
                    Toast.makeText(
                        this,
                        if (ok) "Đã nhập vào thư viện" else "Nhập tệp thất bại",
                        Toast.LENGTH_SHORT
                    ).show()
                    btnImport.isEnabled = true
                    btnImport.text = " Nhập vào thư viện"
                }
            }.start()
        }

        // Lấy access token trên background thread rồi mới phát/hiện ảnh — thumbnailLink
        // và link tải của Drive đều là URL riêng tư, thiếu token sẽ nhận 401/403.
        Thread {
            val token = DriveManager.getAccessToken(applicationContext, account)
            mainHandler.post {
                if (isFinishing) return@post
                progressBar.visibility = View.GONE
                if (token == null) {
                    Toast.makeText(this, "Không lấy được quyền truy cập, thử lại sau", Toast.LENGTH_SHORT).show()
                    return@post
                }
                val url = DriveManager.directDownloadUrl(fileId)
                when {
                    mimeType.startsWith("image/") -> showImage(photoView, url, token)
                    mimeType.startsWith("video/") -> playVideo(playerView, url, token)
                    else -> {
                        Toast.makeText(this, "Không hỗ trợ xem trước loại tệp này", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                }
            }
        }.start()
    }

    private fun showImage(photoView: PhotoView, url: String, token: String) {
        photoView.visibility = View.VISIBLE
        val glideUrl = GlideUrl(url, LazyHeaders.Builder().addHeader("Authorization", "Bearer $token").build())
        Glide.with(this).load(glideUrl)
            .transition(DrawableTransitionOptions.withCrossFade(250))
            .into(photoView)
    }

    private fun playVideo(playerView: PlayerView, url: String, token: String) {
        playerView.visibility = View.VISIBLE
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(mapOf("Authorization" to "Bearer $token"))
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
            .build().also {
                playerView.player = it
                it.setMediaItem(MediaItem.fromUri(url))
                it.prepare()
                it.playWhenReady = true
            }
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.fade_in, R.anim.fade_out)
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}
