package com.example.musicalbum

import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Build
import android.app.Activity
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.IBinder
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator

class MusicFragment : Fragment(), OnReturnFromOverlay {

    data class Song(
        val id: Long,
        val title: String,
        val artist: String,
        val uri: android.net.Uri,
        val duration: Long,
        var isSelected: Boolean = false
    )

    private val songs = mutableListOf<Song>()
    private val fullSongsList = mutableListOf<Song>()
    private val playlists = mutableListOf<PlaylistManager.Playlist>()
    private lateinit var playlistAdapter: PlaylistRowAdapter

    // Cache bìa album đã giải mã trong bộ nhớ, tránh việc mỗi lần cuộn lại danh sách
    // phải tạo Thread + MediaMetadataRetriever mới để đọc lại ảnh nhúng (rất tốn và giật).
    private val albumArtCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    private var mediaPlayer: MediaPlayer? = null
    private var currentIndex = -1
    private var isPlaying = false
    private var musicService: MusicService? = null
    private var serviceBound = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            musicService = (binder as MusicService.MusicBinder).getService()
            serviceBound = true
            attachCompletionListener()
            syncMiniPlayerWithService()
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            musicService = null
            serviceBound = false
        }
    }

    // Chỉ cập nhật UI mini-player + phát tiếp trong service, KHÔNG mở MusicPlayerActivity.
    // Nếu không có hàm riêng này, mỗi lần bài hát tự chuyển bài (khi người dùng đang ở
    // ngoài màn hình phát nhạc) sẽ vô tình mở lại MusicPlayerActivity.
    private fun attachCompletionListener() {
        musicService?.onCompletionListener = {
            view?.post {
                when {
                    repeatMode == 2 -> playSongInService(currentIndex)
                    else -> playNextInBackground()
                }
            }
        }
    }
    private var isSelectionMode = false
    private var selectedCount = 0
    private var isShuffle = false
    private var repeatMode = 0  // 0=off, 1=repeat all, 2=repeat one

    private lateinit var tvTitle: TextView
    private lateinit var tvArtist: TextView
    private lateinit var tvCurrentTime: TextView
    private lateinit var tvTotalTime: TextView
    private lateinit var btnPlayPause: ImageButton
    private lateinit var seekBar: SeekBar
    private lateinit var adapter: SongAdapter
    private lateinit var swipeRefresh: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private lateinit var etSearch: android.widget.EditText
    private lateinit var layoutSelectionBar: View
    private lateinit var tvSelectionCount: TextView
    private lateinit var btnShuffle: ImageButton
    private lateinit var btnRepeat: ImageButton
    private lateinit var tvCount: TextView
    private lateinit var btnFreeMusic: TextView
    private lateinit var imgMiniPlayerArt: ImageView

    private var pendingTrashUris: List<Uri> = emptyList()

    private val trashMusicLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            TrashManager.trash(requireContext(), pendingTrashUris, TrashManager.Kind.MUSIC)
            Toast.makeText(requireContext(), "Đã chuyển ${pendingTrashUris.size} bài vào thùng rác", Toast.LENGTH_SHORT).show()
            exitSelectionMode()
            refreshSongs()
        } else {
            Toast.makeText(requireContext(), "Đã hủy", Toast.LENGTH_SHORT).show()
        }
    }
    
    private var editingCoverUri: Uri? = null
    private var coverPreviewView: ImageView? = null

    data class PendingMusicEdit(
        val songUri: Uri,
        val newTitle: String,
        val newArtist: String,
        val coverUri: Uri?
    )

    private val pickCoverLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            editingCoverUri = uri
            coverPreviewView?.let { updateCoverPreview(it, uri) }
        }
    }

    private val seekHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val seekRunnable = object : Runnable {
        override fun run() {
            if (serviceBound && musicService != null) {
                val pos = musicService!!.getCurrentPosition()
                seekBar.progress = pos
                tvCurrentTime.text = formatDuration(pos.toLong())
            } else {
                mediaPlayer?.let {
                    seekBar.progress = it.currentPosition
                    tvCurrentTime.text = formatDuration(it.currentPosition.toLong())
                }
            }
            seekHandler.postDelayed(this, 500)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_music, container, false)

        etSearch         = view.findViewById(R.id.etSearchMusic)
        tvTitle          = view.findViewById(R.id.tvNowTitle)
        tvArtist         = view.findViewById(R.id.tvNowArtist)
        tvCurrentTime    = view.findViewById(R.id.tvCurrentTime)
        tvTotalTime      = view.findViewById(R.id.tvTotalTime)
        btnPlayPause     = view.findViewById(R.id.btnPlayPause)
        seekBar          = view.findViewById(R.id.seekBar)
        layoutSelectionBar = view.findViewById(R.id.layoutSelectionBar)
        tvSelectionCount = view.findViewById(R.id.tvSelectionCount)
        btnShuffle = view.findViewById(R.id.btnShuffle)
        btnRepeat = view.findViewById(R.id.btnRepeat)
        tvCount = view.findViewById(R.id.tvCount)

        imgMiniPlayerArt = view.findViewById(R.id.imgMiniPlayerArt)

        val recyclerView = view.findViewById<RecyclerView>(R.id.rvSongs)
        swipeRefresh = view.findViewById(R.id.swipeRefresh)
        swipeRefresh.setColorSchemeResources(R.color.primary)
        swipeRefresh.setOnRefreshListener { refreshSongs() }
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        recyclerView.setHasFixedSize(true)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        adapter = SongAdapter(songs) { index -> playSong(index) }
        recyclerView.adapter = adapter

        val rvPlaylists = view.findViewById<RecyclerView>(R.id.rvPlaylists)
        rvPlaylists.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        playlistAdapter = PlaylistRowAdapter()
        rvPlaylists.adapter = playlistAdapter
        reloadPlaylists()

        val context = requireContext()
        Thread {
            val loaded = loadSongs(context)
            recyclerView.post {
                fullSongsList.clear()
                fullSongsList.addAll(loaded)
                refreshVisibleSongs()
                tvCount.text = "${songs.size} bài hát"
                tvCount.visibility = View.VISIBLE
                swipeRefresh.isRefreshing = false
            }
        }.start()

        // Bấm vào phần thông tin bài hát trên mini-player → mở màn hình phát nhạc đầy đủ
        // (không phát lại từ đầu, chỉ đồng bộ UI với bài đang phát trong service).
        view.findViewById<View>(R.id.layoutMiniPlayerRow).setOnClickListener {
            openFullPlayer()
        }

        // Nút phát nhạc
        btnPlayPause.setOnClickListener {
            val scaleAnim = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.scale_press)
            btnPlayPause.startAnimation(scaleAnim)
            togglePlayPause()
        }
        // Prev/Next trên mini-player chỉ chuyển bài ngầm trong service (giống Play/Pause),
        // không được mở MusicPlayerActivity — dùng playSongInService()/playNextInBackground()
        // thay vì playSong()/playNext() vốn luôn startActivity().
        view.findViewById<ImageButton>(R.id.btnPrev).setOnClickListener {
            playPreviousInBackground()
        }
        view.findViewById<ImageButton>(R.id.btnNext).setOnClickListener {
            playNextInBackground()
        }

        // Shuffle
        btnShuffle.setOnClickListener {
            isShuffle = !isShuffle
            btnShuffle.imageTintList = android.content.res.ColorStateList.valueOf(
                if (isShuffle) androidx.core.content.ContextCompat.getColor(requireContext(), R.color.primary)
                else androidx.core.content.ContextCompat.getColor(requireContext(), R.color.text_hint)
            )
            Toast.makeText(requireContext(),
                if (isShuffle) "Phát ngẫu nhiên: BẬT" else "Phát ngẫu nhiên: TẮT",
                Toast.LENGTH_SHORT).show()
        }

        // Repeat
        btnRepeat.setOnClickListener {
            repeatMode = (repeatMode + 1) % 3
            when (repeatMode) {
                0 -> {
                    btnRepeat.imageTintList = android.content.res.ColorStateList.valueOf(
                        androidx.core.content.ContextCompat.getColor(requireContext(), R.color.text_hint))
                    Toast.makeText(requireContext(), "Lặp lại: TẮT", Toast.LENGTH_SHORT).show()
                }
                1 -> {
                    btnRepeat.imageTintList = android.content.res.ColorStateList.valueOf(
                        androidx.core.content.ContextCompat.getColor(requireContext(), R.color.primary))
                    Toast.makeText(requireContext(), "Lặp lại: TẤT CẢ", Toast.LENGTH_SHORT).show()
                }
                2 -> {
                    btnRepeat.imageTintList = android.content.res.ColorStateList.valueOf(
                        androidx.core.content.ContextCompat.getColor(requireContext(), R.color.accent))
                    Toast.makeText(requireContext(), "Lặp lại: MỘT BÀI", Toast.LENGTH_SHORT).show()
                }
            }
        }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    if (serviceBound && musicService != null) {
                        musicService!!.seekTo(progress)
                    } else {
                        mediaPlayer?.seekTo(progress)
                    }
                    tvCurrentTime.text = formatDuration(progress.toLong())
                }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {}
            override fun onStopTrackingTouch(sb: SeekBar) {}
        })

        // Tìm kiếm
        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterMusic(s.toString())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        // ✅ Chọn tất cả
        view.findViewById<TextView>(R.id.btnSelectAll).setOnClickListener {
            val allSelected = songs.all { it.isSelected }
            songs.forEach { it.isSelected = !allSelected }
            selectedCount = if (allSelected) 0 else songs.size
            updateSelectionBar()
            adapter.notifyDataSetChanged()
        }

        // ✅ Thêm vào yêu thích hàng loạt
        view.findViewById<TextView>(R.id.btnAddFavMusic).setOnClickListener {
            val selected = songs.filter { it.isSelected }
            if (selected.isEmpty()) {
                Toast.makeText(requireContext(),
                    "Chưa chọn bài nào!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            FavoritesManager.addMusic(requireContext(), selected.map { it.uri })
            Toast.makeText(requireContext(),
                "Đã thêm ${selected.size} bài vào nhạc yêu thích ❤️",
                Toast.LENGTH_SHORT).show()
            exitSelectionMode()
        }

        // Thêm vào playlist hàng loạt
        view.findViewById<TextView>(R.id.btnAddToPlaylist).setOnClickListener {
            val selected = songs.filter { it.isSelected }
            if (selected.isEmpty()) {
                Toast.makeText(requireContext(), "Chưa chọn bài nào!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            PlaylistPicker.show(requireContext(), selected.map { it.uri }) {
                reloadPlaylists()
                exitSelectionMode()
            }
        }

        // Chuyển nhạc đã chọn vào thùng rác
        view.findViewById<TextView>(R.id.btnDeleteMusic).setOnClickListener {
            val selected = songs.filter { it.isSelected }.map { it.uri }
            if (selected.isEmpty()) {
                Toast.makeText(requireContext(), "Chưa chọn bài nào!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            trashSelectedMusic(selected)
        }

        // Sửa tên nhạc (chỉ 1 bài)
        view.findViewById<TextView>(R.id.btnRenameMusic).setOnClickListener {
            val selected = songs.filter { it.isSelected }
            if (selected.size != 1) {
                Toast.makeText(requireContext(), "Chọn đúng 1 bài để sửa tên!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            showEditMusicDialog(selected.first())
        }

        // Xem chi tiết bài hát (chỉ 1 bài)
        view.findViewById<TextView>(R.id.btnInfoMusic).setOnClickListener {
            val selected = songs.filter { it.isSelected }
            if (selected.size != 1) {
                Toast.makeText(requireContext(), "Chọn đúng 1 bài để xem chi tiết!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val song = selected.first()
            MediaInfoHelper.showAudioFileInfo(requireContext(), song.uri, song.title, song.artist)
        }

        // Sao lưu bài hát đã chọn lên Google Drive
        view.findViewById<TextView>(R.id.btnBackupMusic).setOnClickListener {
            val selected = songs.filter { it.isSelected }.map { it.uri }
            if (selected.isEmpty()) {
                Toast.makeText(requireContext(), "Chưa chọn bài nào!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            DriveBackupHelper.backupUris(requireActivity(), selected) { successCount ->
                if (!isAdded) return@backupUris
                Toast.makeText(requireContext(), "Đã sao lưu $successCount/${selected.size} bài lên Drive", Toast.LENGTH_LONG).show()
                exitSelectionMode()
            }
        }

        // ✅ Hủy chọn
        view.findViewById<TextView>(R.id.btnCancelMusic).setOnClickListener {
            exitSelectionMode()
        }

        // Sort button
        val btnSort = view.findViewById<TextView>(R.id.btnSortMusic)
        btnSort.visibility = View.VISIBLE
        btnSort.setOnClickListener { showSortDialog() }

        // Duyệt/tải nhạc miễn phí bản quyền từ Jamendo
        btnFreeMusic = view.findViewById(R.id.btnFreeMusic)
        btnFreeMusic.setOnClickListener {
            openFreeMusicBrowser()
        }

        if (!serviceBound) {
            val serviceIntent = Intent(requireContext(), MusicService::class.java)
            requireContext().bindService(serviceIntent, serviceConnection, Context.BIND_AUTO_CREATE)
        }

        return view
    }

    private var currentSortMode = 0 // 0=title, 1=artist, 2=duration, 3=date(id)

    private fun showSortDialog() {
        val options = arrayOf("Theo tên (A-Z)", "Theo ca sĩ (A-Z)", "Theo thời lượng", "Mới nhất")
        AlertDialog.Builder(requireContext())
            .setTitle("Sắp xếp")
            .setSingleChoiceItems(options, currentSortMode) { dialog, which ->
                currentSortMode = which
                applySortMode()
                dialog.dismiss()
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun applySortMode() {
        refreshVisibleSongs()
        val labels = arrayOf("Tên ▾", "Ca sĩ ▾", "Thời lượng ▾", "Mới nhất ▾")
        view?.findViewById<TextView>(R.id.btnSortMusic)?.text = labels.getOrElse(currentSortMode) { "Sắp xếp ▾" }
    }

    // DiffUtil thay vì notifyDataSetChanged() — khi đổi kiểu sắp xếp, các item sẽ
    // trượt mượt tới vị trí mới thay vì cả danh sách chớp tắt và tải lại ảnh bìa.
    private fun updateSongs(newList: List<Song>) {
        val oldList = ArrayList(songs)
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldList.size
            override fun getNewListSize() = newList.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                oldList[oldItemPosition].id == newList[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                oldList[oldItemPosition] == newList[newItemPosition]
        })
        songs.clear()
        songs.addAll(newList)
        diffResult.dispatchUpdatesTo(adapter)
    }

    private fun trashSelectedMusic(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                pendingTrashUris = uris
                val pendingIntent = MediaStore.createTrashRequest(requireContext().contentResolver, uris, true)
                trashMusicLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
            } catch (e: Exception) {
                Toast.makeText(requireContext(), "Lỗi: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        } else {
            TrashManager.trash(requireContext(), uris, TrashManager.Kind.MUSIC)
            Toast.makeText(requireContext(), "Đã chuyển ${uris.size} bài vào thùng rác", Toast.LENGTH_SHORT).show()
            exitSelectionMode()
            refreshSongs()
        }
    }

    private fun showEditMusicDialog(song: Song) {
        val container = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 40, 60, 20)
        }
        val etTitle = EditText(requireContext()).apply {
            hint = "Tên bài hát"
            setText(song.title)
        }
        val etArtist = EditText(requireContext()).apply {
            hint = "Ca sĩ"
            setText(song.artist)
        }
        val imgCover = ImageView(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                420
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        val btnChooseCover = Button(requireContext()).apply {
            text = "Chọn ảnh nền"
        }
        val btnClearCover = Button(requireContext()).apply {
            text = "Xóa ảnh nền"
        }
        editingCoverUri = MusicCoverStore.getCoverUri(requireContext(), song.uri)
        coverPreviewView = imgCover
        updateCoverPreview(imgCover, editingCoverUri)
        btnChooseCover.setOnClickListener {
            pickCoverLauncher.launch("image/*")
        }
        btnClearCover.setOnClickListener {
            editingCoverUri = null
            updateCoverPreview(imgCover, null)
        }
        container.addView(etTitle)
        container.addView(etArtist)
        container.addView(imgCover)
        container.addView(btnChooseCover)
        container.addView(btnClearCover)
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle("Chỉnh sửa nhạc")
            .setView(container)
            .setPositiveButton("Lưu") { _, _ ->
                val newTitle = etTitle.text.toString().trim()
                val newArtist = etArtist.text.toString().trim()
                if (newTitle.isEmpty()) {
                    Toast.makeText(requireContext(), "Tên bài hát không được trống", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val artistValue = if (newArtist.isEmpty()) "Unknown Artist" else newArtist
                applyMusicEdits(PendingMusicEdit(song.uri, newTitle, artistValue, editingCoverUri))
            }
            .setNegativeButton("Hủy", null)
            .create()
        dialog.setOnDismissListener {
            coverPreviewView = null
            editingCoverUri = null
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        etTitle.requestFocus()
        etTitle.setSelection(0, etTitle.text.length)
    }

    // Trước đây hàm này ghi trực tiếp TITLE/ARTIST/DISPLAY_NAME vào MediaStore —
    // nhưng đổi DISPLAY_NAME khiến Android đổi tên file vật lý và kích hoạt quét lại
    // media ngay sau đó, quét lại sẽ đọc thẻ ID3 gốc trong file và GHI ĐÈ TITLE/ARTIST
    // vừa sửa, nên tên hiển thị luôn quay về như cũ dù lưu không báo lỗi gì. Giải pháp:
    // lưu tên tùy chỉnh cục bộ trong app (giống cách lưu ảnh bìa tùy chỉnh) và áp đè khi
    // hiển thị — không đụng vào file gốc nên không bị quét lại ghi đè, và cũng không cần
    // xin quyền chỉnh sửa file của app khác (RecoverableSecurityException).
    private fun applyMusicEdits(edit: PendingMusicEdit) {
        MusicCoverStore.saveCustomTitleArtist(requireContext(), edit.songUri, edit.newTitle, edit.newArtist)
        MusicCoverStore.saveCoverFromPickedUri(requireContext(), edit.songUri, edit.coverUri)
        // Ảnh bìa cũ trong cache đã lỗi thời sau khi sửa — bỏ để lần bind tới đọc lại.
        albumArtCache.remove(edit.songUri.toString())
        Toast.makeText(requireContext(), "Đã cập nhật bài hát", Toast.LENGTH_SHORT).show()
        exitSelectionMode()
        refreshSongs()
    }

    private fun updateCoverPreview(imageView: ImageView, uri: Uri?) {
        if (uri == null) {
            imageView.setImageResource(android.R.drawable.ic_menu_gallery)
            return
        }
        runCatching {
            imageView.setImageURI(uri)
        }.onFailure {
            imageView.setImageResource(android.R.drawable.ic_menu_gallery)
        }
    }

    private fun refreshSongs() {
        val context = requireContext()
        val rv = view?.findViewById<RecyclerView>(R.id.rvSongs) ?: return
        Thread {
            val loaded = loadSongs(context)
            rv.post {
                if (!isAdded) return@post
                fullSongsList.clear()
                fullSongsList.addAll(loaded)
                refreshVisibleSongs()
                tvCount.text = "${songs.size} bài hát"
                tvCount.visibility = View.VISIBLE
                swipeRefresh.isRefreshing = false
            }
        }.start()
    }

    override fun onResume() {
        super.onResume()
        // Lấy lại quyền nhận sự kiện "phát xong bài" — nếu người dùng vừa đóng
        // MusicPlayerActivity (1 Activity riêng, không phải overlay) thì service
        // đang giữ listener của activity đó.
        attachCompletionListener()
        syncMiniPlayerWithService()
        adapter.notifyDataSetChanged()
        refreshAfterReturn()
    }

    // Gọi từ MainActivity khi người dùng vừa đóng 1 màn hình đè lên fragmentContainer
    // (Cài đặt, Jamendo, PlaylistDetail...) và quay lại tab này — onResume() KHÔNG tự
    // chạy trong trường hợp đó vì tab này chưa từng bị pause (xem OnReturnFromOverlay
    // trong MainActivity.kt).
    override fun onReturnFromOverlay() {
        refreshAfterReturn()
    }

    private fun refreshAfterReturn() {
        // Playlist có thể vừa được sửa (đổi tên/thêm-xóa bài) ở PlaylistDetailFragment.
        reloadPlaylists()
        // Có thể vừa tải bài mới từ Jamendo hoặc nhập từ Drive — tải lại để bài mới
        // hiện ra ngay, không phải chờ người dùng tự kéo-để-làm-mới.
        refreshSongs()
        // Có thể vừa đổi trong Cài đặt — ẩn/hiện lại nút ngay khi quay lại tab.
        btnFreeMusic.visibility = if (SettingsManager.isFreeMusicEnabled(requireContext())) View.VISIBLE else View.GONE
    }

    private fun reloadPlaylists() {
        val newList = PlaylistManager.getAllPlaylists(requireContext())
        val oldList = ArrayList(playlists)
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldList.size
            override fun getNewListSize() = newList.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                oldList[oldItemPosition].id == newList[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                oldList[oldItemPosition] == newList[newItemPosition]
        })
        playlists.clear()
        playlists.addAll(newList)
        // +1 vì vị trí 0 luôn là thẻ "Tạo mới" — dời toàn bộ chỉ số diff sang phải 1.
        diffResult.dispatchUpdatesTo(object : ListUpdateCallback {
            override fun onInserted(position: Int, count: Int) = playlistAdapter.notifyItemRangeInserted(position + 1, count)
            override fun onRemoved(position: Int, count: Int) = playlistAdapter.notifyItemRangeRemoved(position + 1, count)
            override fun onMoved(fromPosition: Int, toPosition: Int) = playlistAdapter.notifyItemMoved(fromPosition + 1, toPosition + 1)
            override fun onChanged(position: Int, count: Int, payload: Any?) = playlistAdapter.notifyItemRangeChanged(position + 1, count, payload)
        })
    }

    private fun openPlaylistDetail(playlistId: String) {
        val fragment = PlaylistDetailFragment.newInstance(playlistId)
        parentFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.slide_up, R.anim.fade_out,
                R.anim.fade_in, R.anim.slide_down
            )
            .replace(R.id.fragmentContainer, fragment)
            .addToBackStack(null)
            .commit()
        requireActivity().findViewById<View>(R.id.fragmentContainer).visibility = View.VISIBLE
    }

    private fun openFreeMusicBrowser() {
        parentFragmentManager.beginTransaction()
            .setCustomAnimations(
                R.anim.slide_up, R.anim.fade_out,
                R.anim.fade_in, R.anim.slide_down
            )
            .replace(R.id.fragmentContainer, JamendoFragment())
            .addToBackStack(null)
            .commit()
        requireActivity().findViewById<View>(R.id.fragmentContainer).visibility = View.VISIBLE
    }

    inner class PlaylistRowAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_CREATE = 0
        private val TYPE_PLAYLIST = 1

        inner class CreateVH(view: View) : RecyclerView.ViewHolder(view)

        inner class PlaylistVH(view: View) : RecyclerView.ViewHolder(view) {
            val img: ImageView = view.findViewById(R.id.imgPlaylistCover)
            val tvName: TextView = view.findViewById(R.id.tvPlaylistName)
            val tvCount: TextView = view.findViewById(R.id.tvPlaylistCount)
        }

        override fun getItemViewType(position: Int) = if (position == 0) TYPE_CREATE else TYPE_PLAYLIST

        override fun getItemCount() = playlists.size + 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_CREATE) {
                CreateVH(inflater.inflate(R.layout.item_playlist_create_card, parent, false)).apply {
                    itemView.setOnClickListener {
                        PlaylistPicker.showCreateDialog(requireContext(), emptyList()) { reloadPlaylists() }
                    }
                }
            } else {
                PlaylistVH(inflater.inflate(R.layout.item_playlist_card, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            if (holder !is PlaylistVH) return
            val playlist = playlists[position - 1]
            holder.tvName.text = playlist.name
            holder.tvCount.text = "${playlist.songUris.size} bài hát"
            val firstUri = playlist.songUris.firstOrNull()?.let { Uri.parse(it) }
            if (firstUri != null) {
                loadAlbumArtAsync(firstUri, holder.img)
            } else {
                holder.img.setImageResource(android.R.drawable.ic_menu_gallery)
            }
            holder.itemView.setOnClickListener {
                openPlaylistDetail(playlist.id)
            }
        }
    }

    private fun syncMiniPlayerWithService() {
        val svc = musicService ?: return
        val playing = serviceBound && svc.isPlaying()
        isPlaying = playing
        btnPlayPause.setImageResource(
            if (playing) android.R.drawable.ic_media_pause
            else android.R.drawable.ic_media_play
        )

        val duration = svc.getDuration()
        if (duration > 0) {
            seekBar.max = duration
            tvTotalTime.text = formatDuration(duration.toLong())
            seekHandler.post(seekRunnable)
        } else {
            seekHandler.removeCallbacks(seekRunnable)
        }

        val currentUri = svc.getCurrentSongUri()
        if (currentUri != null) {
            tvTitle.text = svc.getCurrentTitle()
            tvArtist.text = svc.getCurrentArtist()
            loadAlbumArtAsync(currentUri, imgMiniPlayerArt)

            val idx = songs.indexOfFirst { it.uri == currentUri }
            if (idx >= 0) {
                currentIndex = idx
                adapter.setCurrentIndex(idx)
            }
        }
    }

    private fun formatDuration(ms: Long): String {
        val seconds = (ms / 1000) % 60
        val minutes = (ms / 1000) / 60
        return "%d:%02d".format(minutes, seconds)
    }

    private var currentQuery = ""

    private fun filterMusic(query: String) {
        currentQuery = query
        refreshVisibleSongs()
    }

    // Áp cả sắp xếp (currentSortMode) lẫn tìm kiếm (currentQuery) cùng lúc từ
    // fullSongsList — trước đây applySortMode()/filterMusic() mỗi hàm tự lọc/sắp xếp
    // riêng từ fullSongsList nên đổi cái này sẽ vô tình xóa mất tác dụng của cái kia
    // (đổi sắp xếp làm mất từ khóa tìm kiếm, và ngược lại).
    private fun refreshVisibleSongs() {
        val currentSong = if (currentIndex in songs.indices) songs[currentIndex] else null
        val sorted = when (currentSortMode) {
            0 -> fullSongsList.sortedBy { it.title.lowercase() }
            1 -> fullSongsList.sortedBy { it.artist.lowercase() }
            2 -> fullSongsList.sortedBy { it.duration }
            3 -> fullSongsList.sortedByDescending { it.id }
            else -> fullSongsList
        }
        val filtered = if (currentQuery.isEmpty()) sorted
        else sorted.filter {
            it.title.contains(currentQuery, ignoreCase = true) ||
                    it.artist.contains(currentQuery, ignoreCase = true)
        }
        updateSongs(filtered)
        // Cập nhật lại currentIndex theo danh sách mới
        currentIndex = if (currentSong != null) songs.indexOfFirst { it.id == currentSong.id } else -1
        adapter.setCurrentIndex(currentIndex)
    }

    private fun loadSongs(context: android.content.Context): List<Song> {
        val result = mutableListOf<Song>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.DURATION
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        val trashedUris = TrashManager.trashedUriSet(context)
        context.contentResolver.query(
            collection, projection, selection, null,
            "${MediaStore.Audio.Media.TITLE} ASC"
        )?.use { cursor ->
            val idCol       = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol    = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol   = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (cursor.moveToNext()) {
                val id  = cursor.getLong(idCol)
                val uri = ContentUris.withAppendedId(collection, id)
                if (uri.toString() in trashedUris) continue
                // Áp tên/ca sĩ tùy chỉnh đã lưu (nếu có) — xem giải thích ở applyMusicEdits()
                // vì sao không ghi thẳng vào MediaStore.
                val title = MusicCoverStore.getCustomTitle(context, uri) ?: cursor.getString(titleCol)
                val artist = MusicCoverStore.getCustomArtist(context, uri) ?: cursor.getString(artistCol)
                result.add(Song(
                    id,
                    title,
                    artist,
                    uri,
                    cursor.getLong(durationCol)
                ))
            }
        }
        return result
    }

    // Mở màn hình phát nhạc đầy đủ cho bài đang phát trong service (bấm vào mini-player).
    // Dùng musicService.getCurrentSongUri()/Title/Artist thay vì songs[currentIndex] vì
    // danh sách hiển thị có thể đang bị lọc (tìm kiếm) và không khớp chỉ số nữa.
    private fun openFullPlayer() {
        val svc = musicService
        val uri = svc?.getCurrentSongUri()
        if (svc == null || uri == null) {
            Toast.makeText(requireContext(), "Chưa có bài hát nào đang phát", Toast.LENGTH_SHORT).show()
            return
        }
        val title = svc.getCurrentTitle()
        val artist = svc.getCurrentArtist()
        val index = fullSongsList.indexOfFirst { it.uri == uri }.coerceAtLeast(0)
        val playlistForIntent = ArrayList(fullSongsList.map {
            MusicPlayerActivity.SongInfo(it.uri.toString(), it.title, it.artist)
        })

        val intent = Intent(requireContext(), MusicPlayerActivity::class.java).apply {
            putExtra(MusicPlayerActivity.EXTRA_SONG_URI, uri.toString())
            putExtra(MusicPlayerActivity.EXTRA_SONG_TITLE, title)
            putExtra(MusicPlayerActivity.EXTRA_SONG_ARTIST, artist)
            putExtra(MusicPlayerActivity.EXTRA_CURRENT_INDEX, index)
            putExtra(MusicPlayerActivity.EXTRA_PLAYLIST, playlistForIntent)
            putExtra(MusicPlayerActivity.EXTRA_RESUME_ONLY, true)
        }
        startActivity(intent)
    }

    private fun playSong(index: Int) {
        if (isSelectionMode) return
        if (index < 0 || index >= songs.size) return
        currentIndex = index
        val song = songs[index]

        // Update mini player info and album art
        tvTitle.text = song.title
        tvArtist.text = song.artist
        loadAlbumArtAsync(song.uri, imgMiniPlayerArt)
        adapter.setCurrentIndex(index)

        // Mở MusicPlayerActivity với toàn bộ playlist
        val playlistForIntent = ArrayList(songs.map { 
            MusicPlayerActivity.SongInfo(it.uri.toString(), it.title, it.artist) 
        })
        
        val intent = Intent(requireContext(), MusicPlayerActivity::class.java).apply {
            putExtra(MusicPlayerActivity.EXTRA_SONG_URI, song.uri.toString())
            putExtra(MusicPlayerActivity.EXTRA_SONG_TITLE, song.title)
            putExtra(MusicPlayerActivity.EXTRA_SONG_ARTIST, song.artist)
            putExtra(MusicPlayerActivity.EXTRA_CURRENT_INDEX, index)
            putExtra(MusicPlayerActivity.EXTRA_PLAYLIST, playlistForIntent)
        }
        startActivity(intent)
    }

    private fun playPreviousInBackground() {
        if (songs.isEmpty()) return
        val prevIndex = if (currentIndex - 1 < 0) songs.size - 1 else currentIndex - 1
        playSongInService(prevIndex)
    }

    // Giống playSong() nhưng chỉ cập nhật mini-player và ra lệnh cho service phát —
    // dùng cho auto-advance khi bài hát kết thúc, để không mở MusicPlayerActivity.
    private fun playSongInService(index: Int) {
        if (index < 0 || index >= songs.size) return
        currentIndex = index
        val song = songs[index]
        tvTitle.text = song.title
        tvArtist.text = song.artist
        loadAlbumArtAsync(song.uri, imgMiniPlayerArt)
        adapter.setCurrentIndex(index)
        musicService?.play(song.uri, song.title, song.artist)
    }

    private fun playNextInBackground() {
        if (songs.isEmpty()) return
        if (isShuffle) {
            playSongInService((0 until songs.size).random())
        } else if (currentIndex < songs.size - 1) {
            playSongInService(currentIndex + 1)
        } else if (repeatMode == 1) {
            playSongInService(0)
        }
    }

    private fun togglePlayPause() {
        val svc = musicService
        if (svc != null && serviceBound) {
            if (svc.isPlaying()) {
                svc.pause()
                isPlaying = false
                btnPlayPause.setImageResource(android.R.drawable.ic_media_play)
                seekHandler.removeCallbacks(seekRunnable)
            } else {
                svc.resume()
                isPlaying = true
                btnPlayPause.setImageResource(android.R.drawable.ic_media_pause)
                seekHandler.post(seekRunnable)
            }
        }
    }

    // Vào chế độ chọn nhiều
    private fun enterSelectionMode() {
        isSelectionMode = true
        layoutSelectionBar.visibility = View.VISIBLE
        val slideDown = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.item_fall_down)
        layoutSelectionBar.startAnimation(slideDown)
        updateSelectionBar()
        adapter.notifyDataSetChanged()
    }

    // ✅ Thoát chế độ chọn nhiều
    private fun exitSelectionMode() {
        isSelectionMode = false
        selectedCount = 0
        songs.forEach { it.isSelected = false }
        val slideUp = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.fade_out)
        slideUp.setAnimationListener(object : android.view.animation.Animation.AnimationListener {
            override fun onAnimationStart(a: android.view.animation.Animation?) {}
            override fun onAnimationRepeat(a: android.view.animation.Animation?) {}
            override fun onAnimationEnd(a: android.view.animation.Animation?) {
                layoutSelectionBar.visibility = View.GONE
            }
        })
        layoutSelectionBar.startAnimation(slideUp)
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionBar() {
        tvSelectionCount.text = "Đã chọn $selectedCount/${songs.size} bài"
        view?.findViewById<TextView>(R.id.btnSelectAll)?.text =
            if (songs.all { it.isSelected }) "Bỏ chọn tất cả" else "Chọn tất cả"
    }

    override fun onDestroyView() {
        super.onDestroyView()
        seekHandler.removeCallbacks(seekRunnable)
        musicService?.onCompletionListener = null
        if (serviceBound) {
            try { requireContext().unbindService(serviceConnection) } catch (_: Exception) {}
            serviceBound = false
        }
    }

    inner class SongAdapter(
        private val songs: List<Song>,
        private val onClick: (Int) -> Unit
    ) : RecyclerView.Adapter<SongAdapter.SongViewHolder>() {

        private var currentPlaying = -1

        inner class SongViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle   : TextView  = view.findViewById(R.id.tvSongTitle)
            val tvArtist  : TextView  = view.findViewById(R.id.tvSongArtist)
            val tvIndex   : TextView  = view.findViewById(R.id.tvSongIndex)
            val tvDuration: TextView  = view.findViewById(R.id.tvSongDuration)
            val btnHeart  : ImageView = view.findViewById(R.id.btnHeartSong)
            val cbSelect  : CheckBox  = view.findViewById(R.id.cbSelectSong)
            val imgAlbumArt: ImageView = view.findViewById(R.id.imgAlbumArt)
            val imgNowPlaying: ImageView = view.findViewById(R.id.imgNowPlaying)
        }

        fun setCurrentIndex(index: Int) {
            val old = currentPlaying
            currentPlaying = index
            if (old >= 0 && old < itemCount) notifyItemChanged(old)
            if (index >= 0 && index < itemCount) notifyItemChanged(index)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            SongViewHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_song, parent, false)
            )

        override fun getItemCount() = songs.size

        override fun onBindViewHolder(holder: SongViewHolder, position: Int) {
            val song = songs[position]
            holder.tvTitle.text    = song.title
            holder.tvArtist.text   = song.artist
            holder.tvDuration.text = formatDuration(song.duration)

            // Item entrance animation
            animateItem(holder.itemView, position)

            // Load album art
            loadAlbumArtAsync(song.uri, holder.imgAlbumArt)

            // Now Playing indicator with pulse animation
            val isCurrentSong = position == currentPlaying && !isSelectionMode
            if (isCurrentSong) {
                holder.imgNowPlaying.visibility = View.VISIBLE
                val pulseAnim = android.view.animation.AnimationUtils.loadAnimation(
                    holder.itemView.context, R.anim.now_playing_pulse
                )
                holder.imgNowPlaying.startAnimation(pulseAnim)
            } else {
                holder.imgNowPlaying.clearAnimation()
                holder.imgNowPlaying.visibility = View.GONE
            }

            // Số thứ tự / đang phát
            holder.tvIndex.text = when {
                isSelectionMode          -> ""
                position == currentPlaying -> ""
                else                     -> "${position + 1}"
            }
            holder.tvIndex.visibility = if (isSelectionMode || position != currentPlaying) View.VISIBLE else View.GONE

            holder.tvTitle.setTextColor(
                if (position == currentPlaying && !isSelectionMode)
                    androidx.core.content.ContextCompat.getColor(requireContext(), R.color.primary)
                else androidx.core.content.ContextCompat.getColor(requireContext(), R.color.text_primary)
            )

            // ✅ Checkbox chọn nhiều
            holder.cbSelect.visibility = if (isSelectionMode) View.VISIBLE else View.GONE
            holder.cbSelect.isChecked  = song.isSelected

            // ✅ Trái tim yêu thích
            holder.btnHeart.visibility = if (isSelectionMode) View.GONE else View.VISIBLE
            val isFav = FavoritesManager.isMusicFavorite(requireContext(), song.uri)
            holder.btnHeart.setImageResource(
                if (isFav) android.R.drawable.btn_star_big_on
                else android.R.drawable.btn_star_big_off
            )
            holder.btnHeart.setOnClickListener {
                val added = FavoritesManager.toggleMusic(requireContext(), song.uri)
                holder.btnHeart.setImageResource(
                    if (added) android.R.drawable.btn_star_big_on
                    else android.R.drawable.btn_star_big_off
                )
                // Pulse animation on heart toggle
                val pulseAnim = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.pulse)
                holder.btnHeart.startAnimation(pulseAnim)
                Toast.makeText(
                    requireContext(),
                    if (added) "Đã thêm vào nhạc yêu thích ❤️"
                    else "Đã bỏ khỏi nhạc yêu thích",
                    Toast.LENGTH_SHORT
                ).show()
            }

            // ✅ Bấm thường
            holder.itemView.setOnClickListener {
                if (isSelectionMode) {
                    song.isSelected = !song.isSelected
                    selectedCount += if (song.isSelected) 1 else -1
                    updateSelectionBar()
                    notifyItemChanged(position)
                } else {
                    onClick(position)
                }
            }

            // ✅ Giữ lâu → vào chế độ chọn
            holder.itemView.setOnLongClickListener {
                if (!isSelectionMode) {
                    holder.itemView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    enterSelectionMode()
                    song.isSelected = true
                    selectedCount = 1
                    updateSelectionBar()
                    notifyItemChanged(position)
                }
                true
            }
        }

        private var lastAnimatedPosition = -1

        private fun animateItem(view: View, position: Int) {
            if (position > lastAnimatedPosition) {
                val anim = android.view.animation.AnimationUtils.loadAnimation(
                    view.context, R.anim.item_slide_in_right
                )
                anim.startOffset = (position % 10 * 30).toLong()
                view.startAnimation(anim)
                lastAnimatedPosition = position
            }
        }
    }

    private fun loadAlbumArtAsync(uri: Uri, imageView: ImageView) {
        val targetTag = uri.toString()
        imageView.tag = targetTag

        // Đã giải mã trước đó → hiện ngay, không tốn Thread/MediaMetadataRetriever
        // mới. Đây là nguyên nhân chính khiến danh sách nhạc giật khi cuộn qua lại.
        albumArtCache.get(targetTag)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }

        // Lấy Context ngay trên main thread trước khi vào background thread — gọi
        // requireContext()/requireActivity() bên trong Thread{} có thể ném
        // IllegalStateException nếu fragment đã detach lúc thread chạy xong.
        val ctx = context?.applicationContext ?: return
        Thread {
            try {
                val customCover = MusicCoverStore.getCoverUri(ctx, uri)
                if (customCover != null) {
                    val customBitmap = MusicCoverStore.decodeBitmapFromUri(ctx, customCover)
                    if (customBitmap != null) {
                        albumArtCache.put(targetTag, customBitmap)
                        // ImageView.post() an toàn ngay cả khi view đã bị detach,
                        // không giống requireActivity() có thể crash.
                        imageView.post {
                            if (imageView.tag == targetTag) {
                                fadeInBitmap(imageView, customBitmap)
                            }
                        }
                        return@Thread
                    }
                }

                val retriever = android.media.MediaMetadataRetriever()
                retriever.setDataSource(ctx, uri)
                val art = retriever.embeddedPicture
                val bitmap = if (art != null) {
                    android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size)
                } else {
                    null
                }
                retriever.release()

                if (bitmap != null) {
                    albumArtCache.put(targetTag, bitmap)
                }

                imageView.post {
                    if (imageView.tag != targetTag) return@post
                    if (bitmap != null) {
                        fadeInBitmap(imageView, bitmap)
                    } else {
                        imageView.setImageResource(android.R.drawable.ic_menu_gallery)
                    }
                }
            } catch (e: Exception) {
                imageView.post {
                    if (imageView.tag == targetTag) {
                        imageView.setImageResource(android.R.drawable.ic_menu_gallery)
                    }
                }
            }
        }.start()
    }

    // Ảnh bìa vừa giải mã xong (không phải lấy từ cache) thì mờ-dần-hiện thay vì hiện
    // đột ngột — chỉ áp dụng cho lần đầu tải, cache hit vẫn hiện ngay để cuộn mượt.
    private fun fadeInBitmap(imageView: ImageView, bitmap: Bitmap) {
        imageView.alpha = 0f
        imageView.setImageBitmap(bitmap)
        imageView.animate().alpha(1f).setDuration(200).start()
    }
}
