package com.example.musicalbum

import android.app.RecoverableSecurityException
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions

// Màn hình Thùng rác hợp nhất — cùng khung sườn với FavoritesFragment (lọc theo loại,
// DiffUtil) nhưng dùng chế độ chọn nhiều của Photos/Video/Music thay vì nút tim trên
// từng dòng, vì ở đây cần 2 hành động khác nhau (Khôi phục / Xóa vĩnh viễn) chứ không
// phải 1 hành động bật-tắt như yêu thích.
class TrashFragment : Fragment() {

    private enum class Filter { ALL, IMAGE, VIDEO, MUSIC }

    private sealed class TrashRow {
        data class Section(val title: String, val count: Int) : TrashRow()
        data class Photo(val item: TrashManager.TrashedItem, var isSelected: Boolean = false) : TrashRow()
        data class Video(val item: TrashManager.TrashedItem, var isSelected: Boolean = false) : TrashRow()
        data class Song(
            val item: TrashManager.TrashedItem,
            val title: String,
            val artist: String,
            var isSelected: Boolean = false
        ) : TrashRow()
    }

    private var currentFilter = Filter.ALL
    private val allPhotos = mutableListOf<TrashRow.Photo>()
    private val allVideos = mutableListOf<TrashRow.Video>()
    private val allSongs = mutableListOf<TrashRow.Song>()
    private val displayed = mutableListOf<TrashRow>()

    private var isSelectionMode = false
    private var selectedCount = 0

    private lateinit var adapter: TrashAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var swipeRefresh: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private lateinit var layoutEmpty: View
    private lateinit var layoutSelectionBar: View
    private lateinit var tvSelectionCount: TextView
    private lateinit var tvTrashHint: View
    private lateinit var chipAll: TextView
    private lateinit var chipImage: TextView
    private lateinit var chipVideo: TextView
    private lateinit var chipMusic: TextView

    private val albumArtCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    // ── Khôi phục ──────────────────────────────────────────────
    private var pendingRestoreUris: List<Uri> = emptyList()

    private val restoreLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            TrashManager.restore(requireContext(), pendingRestoreUris)
            Toast.makeText(requireContext(), "Đã khôi phục ${pendingRestoreUris.size} mục", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(requireContext(), "Đã hủy", Toast.LENGTH_SHORT).show()
        }
        exitSelectionMode()
        reload()
    }

    // ── Xóa vĩnh viễn ──────────────────────────────────────────
    // Đây là nơi tiếp nhận logic xóa-có-xin-quyền vốn nằm ở Photos/Video/Music trước
    // khi có thùng rác — giờ chỉ còn chạy khi người dùng chủ động dọn thùng rác.
    private var pendingDeleteQueue = ArrayDeque<Uri>()
    private var deletedCount = 0
    private var currentDeletingUri: Uri? = null
    private var isBatchDeleteInFlight = false
    private var pendingForeverUris: List<Uri> = emptyList()

    private val deleteForeverLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (isBatchDeleteInFlight) {
            isBatchDeleteInFlight = false
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                TrashManager.removeEntries(requireContext(), pendingForeverUris)
                Toast.makeText(requireContext(), "Đã xóa vĩnh viễn ${pendingForeverUris.size} mục", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(requireContext(), "Đã hủy", Toast.LENGTH_SHORT).show()
            }
            exitSelectionMode()
            reload()
        } else {
            if (result.resultCode == android.app.Activity.RESULT_OK) {
                currentDeletingUri?.let {
                    TrashManager.removeEntries(requireContext(), listOf(it))
                    deletedCount++
                }
            }
            processNextForeverDelete()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_trash, container, false)

        view.findViewById<ImageView>(R.id.btnTrashBack).setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        recyclerView = view.findViewById(R.id.rvTrash)
        swipeRefresh = view.findViewById(R.id.swipeRefresh)
        swipeRefresh.setColorSchemeResources(R.color.primary)
        swipeRefresh.setOnRefreshListener { reload() }
        layoutEmpty = view.findViewById(R.id.layoutEmpty)
        layoutSelectionBar = view.findViewById(R.id.layoutSelectionBar)
        tvSelectionCount = view.findViewById(R.id.tvSelectionCount)
        tvTrashHint = view.findViewById(R.id.tvTrashHint)
        chipAll = view.findViewById(R.id.chipAll)
        chipImage = view.findViewById(R.id.chipImage)
        chipVideo = view.findViewById(R.id.chipVideo)
        chipMusic = view.findViewById(R.id.chipMusic)

        val layoutManager = GridLayoutManager(requireContext(), 3)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (position >= displayed.size) return 1
                return when (displayed[position]) {
                    is TrashRow.Section, is TrashRow.Song -> 3
                    is TrashRow.Photo, is TrashRow.Video -> 1
                }
            }
        }
        recyclerView.layoutManager = layoutManager
        recyclerView.setHasFixedSize(true)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        adapter = TrashAdapter()
        recyclerView.adapter = adapter

        chipAll.setOnClickListener { selectFilter(Filter.ALL) }
        chipImage.setOnClickListener { selectFilter(Filter.IMAGE) }
        chipVideo.setOnClickListener { selectFilter(Filter.VIDEO) }
        chipMusic.setOnClickListener { selectFilter(Filter.MUSIC) }

        view.findViewById<TextView>(R.id.btnSelectAll).setOnClickListener {
            val selectable = displayed.filter { it !is TrashRow.Section }
            val allSelected = selectable.all { isRowSelected(it) }
            selectable.forEach { setRowSelected(it, !allSelected) }
            selectedCount = if (allSelected) 0 else selectable.size
            updateSelectionBar()
            adapter.notifyDataSetChanged()
        }

        view.findViewById<TextView>(R.id.btnRestoreTrash).setOnClickListener {
            val uris = collectSelectedUris()
            if (uris.isEmpty()) {
                Toast.makeText(requireContext(), "Chưa chọn mục nào!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            restoreSelected(uris)
        }

        view.findViewById<TextView>(R.id.btnDeleteForeverTrash).setOnClickListener {
            val uris = collectSelectedUris()
            if (uris.isEmpty()) {
                Toast.makeText(requireContext(), "Chưa chọn mục nào!", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            androidx.appcompat.app.AlertDialog.Builder(requireContext())
                .setTitle("Xóa vĩnh viễn")
                .setMessage("Xóa vĩnh viễn ${uris.size} mục? Không thể hoàn tác.")
                .setPositiveButton("Xóa") { _, _ -> deleteForeverSelected(uris) }
                .setNegativeButton("Hủy", null)
                .show()
        }

        view.findViewById<TextView>(R.id.btnCancelTrash).setOnClickListener {
            exitSelectionMode()
        }

        updateChipStyles()
        return view
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun isRowSelected(row: TrashRow): Boolean = when (row) {
        is TrashRow.Photo -> row.isSelected
        is TrashRow.Video -> row.isSelected
        is TrashRow.Song -> row.isSelected
        is TrashRow.Section -> false
    }

    private fun setRowSelected(row: TrashRow, selected: Boolean) {
        when (row) {
            is TrashRow.Photo -> row.isSelected = selected
            is TrashRow.Video -> row.isSelected = selected
            is TrashRow.Song -> row.isSelected = selected
            is TrashRow.Section -> {}
        }
    }

    private fun collectSelectedUris(): List<Uri> {
        val uris = mutableListOf<Uri>()
        allPhotos.filter { it.isSelected }.forEach { uris.add(Uri.parse(it.item.uri)) }
        allVideos.filter { it.isSelected }.forEach { uris.add(Uri.parse(it.item.uri)) }
        allSongs.filter { it.isSelected }.forEach { uris.add(Uri.parse(it.item.uri)) }
        return uris
    }

    private fun restoreSelected(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingRestoreUris = uris
            val pendingIntent = MediaStore.createTrashRequest(requireContext().contentResolver, uris, false)
            restoreLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } else {
            TrashManager.restore(requireContext(), uris)
            Toast.makeText(requireContext(), "Đã khôi phục ${uris.size} mục", Toast.LENGTH_SHORT).show()
            exitSelectionMode()
            reload()
        }
    }

    private fun deleteForeverSelected(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingForeverUris = uris
            isBatchDeleteInFlight = true
            val pendingIntent = MediaStore.createDeleteRequest(requireContext().contentResolver, uris)
            deleteForeverLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } else {
            isBatchDeleteInFlight = false
            deletedCount = 0
            pendingDeleteQueue = ArrayDeque(uris)
            processNextForeverDelete()
        }
    }

    private fun processNextForeverDelete() {
        val uri = pendingDeleteQueue.removeFirstOrNull()
        if (uri == null) {
            Toast.makeText(requireContext(), "Đã xóa vĩnh viễn $deletedCount mục", Toast.LENGTH_SHORT).show()
            exitSelectionMode()
            reload()
            return
        }
        currentDeletingUri = uri
        try {
            val rows = requireContext().contentResolver.delete(uri, null, null)
            if (rows > 0) {
                TrashManager.removeEntries(requireContext(), listOf(uri))
                deletedCount++
            }
            processNextForeverDelete()
        } catch (e: SecurityException) {
            val recoverable = e as? RecoverableSecurityException
            if (recoverable != null) {
                val intentSender = recoverable.userAction.actionIntent.intentSender
                deleteForeverLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
            } else {
                processNextForeverDelete()
            }
        }
    }

    private fun selectFilter(filter: Filter) {
        if (isSelectionMode) exitSelectionMode()
        if (filter == currentFilter) return
        currentFilter = filter
        updateChipStyles()
        applyFilter()
    }

    private fun updateChipStyles() {
        val chips = mapOf(
            Filter.ALL to chipAll, Filter.IMAGE to chipImage,
            Filter.VIDEO to chipVideo, Filter.MUSIC to chipMusic
        )
        chips.forEach { (filter, chip) ->
            val selected = filter == currentFilter
            chip.setBackgroundResource(if (selected) R.drawable.bg_pill_accent else R.drawable.bg_pill_button)
            chip.setTextColor(
                androidx.core.content.ContextCompat.getColor(
                    requireContext(),
                    if (selected) R.color.text_primary else R.color.text_secondary
                )
            )
        }
    }

    private fun enterSelectionMode() {
        isSelectionMode = true
        layoutSelectionBar.visibility = View.VISIBLE
        val slideDown = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.item_fall_down)
        layoutSelectionBar.startAnimation(slideDown)
        updateSelectionBar()
        adapter.notifyDataSetChanged()
    }

    private fun exitSelectionMode() {
        isSelectionMode = false
        selectedCount = 0
        allPhotos.forEach { it.isSelected = false }
        allVideos.forEach { it.isSelected = false }
        allSongs.forEach { it.isSelected = false }
        val fadeOut = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.fade_out)
        fadeOut.setAnimationListener(object : android.view.animation.Animation.AnimationListener {
            override fun onAnimationStart(a: android.view.animation.Animation?) {}
            override fun onAnimationRepeat(a: android.view.animation.Animation?) {}
            override fun onAnimationEnd(a: android.view.animation.Animation?) {
                layoutSelectionBar.visibility = View.GONE
            }
        })
        layoutSelectionBar.startAnimation(fadeOut)
        adapter.notifyDataSetChanged()
    }

    private fun updateSelectionBar() {
        val total = displayed.count { it !is TrashRow.Section }
        tvSelectionCount.text = "Đã chọn $selectedCount/$total mục"
    }

    private fun reload() {
        val context = requireContext().applicationContext
        Thread {
            purgeExpiredSilently(context)
            val all = TrashManager.getAll(context)
            val photos = all.filter { it.kind == TrashManager.Kind.IMAGE }.map { TrashRow.Photo(it) }
            val videos = all.filter { it.kind == TrashManager.Kind.VIDEO }.map { TrashRow.Video(it) }
            val songs = all.filter { it.kind == TrashManager.Kind.MUSIC }.map { item ->
                val (title, artist) = getSongInfo(context, Uri.parse(item.uri))
                TrashRow.Song(item, title, artist)
            }
            recyclerView.post {
                if (!isAdded) return@post
                allPhotos.clear(); allPhotos.addAll(photos)
                allVideos.clear(); allVideos.addAll(videos)
                allSongs.clear(); allSongs.addAll(songs)
                applyFilter()
                swipeRefresh.isRefreshing = false
            }
        }.start()
    }

    // Android 11+ tự purge ở tầng OS sau 30 ngày rồi nên chỉ cần dọn sổ sách của app;
    // <11 thì app tự xóa thật — món nào cần xin quyền thì bỏ qua, thử lại lần mở sau
    // (không có UI để xin quyền giữa lúc tải ngầm).
    private fun purgeExpiredSilently(context: Context) {
        val expired = TrashManager.getAll(context).filter { TrashManager.daysRemaining(it) <= 0 }
        if (expired.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            TrashManager.removeEntries(context, expired.map { Uri.parse(it.uri) })
        } else {
            expired.forEach { item ->
                try {
                    val uri = Uri.parse(item.uri)
                    val rows = context.contentResolver.delete(uri, null, null)
                    if (rows > 0) TrashManager.removeEntries(context, listOf(uri))
                } catch (_: Exception) {
                    // để lại, thử lại ở lần mở Thùng rác tiếp theo
                }
            }
        }
    }

    private fun getSongInfo(context: Context, uri: Uri): Pair<String, String> {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    (cursor.getString(0) ?: "Không rõ tên") to (cursor.getString(1) ?: "Không rõ ca sĩ")
                } else null
            } ?: ("Bài hát đã bị xóa" to "Không rõ")
        } catch (_: Exception) {
            ("Bài hát đã bị xóa" to "Không rõ")
        }
    }

    private fun applyFilter() {
        val newList = mutableListOf<TrashRow>()
        when (currentFilter) {
            Filter.ALL -> {
                val mediaCount = allPhotos.size + allVideos.size
                val sectionsPresent = listOf(mediaCount > 0, allSongs.isNotEmpty()).count { it }
                if (mediaCount > 0) {
                    if (sectionsPresent > 1) newList.add(TrashRow.Section("Ảnh & Video", mediaCount))
                    newList.addAll(allPhotos)
                    newList.addAll(allVideos)
                }
                if (allSongs.isNotEmpty()) {
                    if (sectionsPresent > 1) newList.add(TrashRow.Section("Nhạc", allSongs.size))
                    newList.addAll(allSongs)
                }
            }
            Filter.IMAGE -> newList.addAll(allPhotos)
            Filter.VIDEO -> newList.addAll(allVideos)
            Filter.MUSIC -> newList.addAll(allSongs)
        }
        updateDisplayed(newList)

        val isEmpty = newList.isEmpty()
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
        layoutEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        tvTrashHint.visibility = if (isEmpty) View.GONE else View.VISIBLE
        if (isSelectionMode) updateSelectionBar()
    }

    private fun updateDisplayed(newList: List<TrashRow>) {
        val oldList = ArrayList(displayed)
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldList.size
            override fun getNewListSize() = newList.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val o = oldList[oldItemPosition]
                val n = newList[newItemPosition]
                return when {
                    o is TrashRow.Section && n is TrashRow.Section -> o.title == n.title
                    o is TrashRow.Photo && n is TrashRow.Photo -> o.item.uri == n.item.uri
                    o is TrashRow.Video && n is TrashRow.Video -> o.item.uri == n.item.uri
                    o is TrashRow.Song && n is TrashRow.Song -> o.item.uri == n.item.uri
                    else -> false
                }
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newList[newItemPosition]
        })
        displayed.clear()
        displayed.addAll(newList)
        diffResult.dispatchUpdatesTo(adapter)
    }

    private fun loadAlbumArtAsync(uri: Uri, imageView: ImageView) {
        val targetTag = uri.toString()
        imageView.tag = targetTag
        albumArtCache.get(targetTag)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }
        val ctx = context?.applicationContext ?: return
        Thread {
            try {
                val retriever = android.media.MediaMetadataRetriever()
                retriever.setDataSource(ctx, uri)
                val art = retriever.embeddedPicture
                val bitmap = if (art != null) {
                    android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size)
                } else {
                    null
                }
                retriever.release()
                if (bitmap != null) albumArtCache.put(targetTag, bitmap)
                imageView.post {
                    if (imageView.tag != targetTag) return@post
                    if (bitmap != null) {
                        imageView.alpha = 0f
                        imageView.setImageBitmap(bitmap)
                        imageView.animate().alpha(1f).setDuration(200).start()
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

    private inner class TrashAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_SECTION = 0
        private val TYPE_PHOTO = 1
        private val TYPE_VIDEO = 2
        private val TYPE_SONG = 3

        inner class SectionVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvTitle: TextView = view.findViewById(R.id.tvDateHeader)
            val tvCount: TextView = view.findViewById(R.id.tvDateCount)
        }

        inner class MediaVH(view: View) : RecyclerView.ViewHolder(view) {
            val img: ImageView = view.findViewById(R.id.imgPhoto)
            val iconVideo: ImageView = view.findViewById(R.id.iconVideo)
            val tvDuration: TextView = view.findViewById(R.id.tvDuration)
            val btnHeart: ImageView = view.findViewById(R.id.btnHeart)
            val cbSelect: CheckBox = view.findViewById(R.id.cbSelect)
        }

        inner class SongVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvIndex: TextView = view.findViewById(R.id.tvSongIndex)
            val tvTitle: TextView = view.findViewById(R.id.tvSongTitle)
            val tvArtist: TextView = view.findViewById(R.id.tvSongArtist)
            val tvDuration: TextView = view.findViewById(R.id.tvSongDuration)
            val imgAlbumArt: ImageView = view.findViewById(R.id.imgAlbumArt)
            val cbSelect: CheckBox = view.findViewById(R.id.cbSelectSong)
            val btnHeart: ImageView = view.findViewById(R.id.btnHeartSong)
        }

        override fun getItemViewType(position: Int): Int = when (displayed[position]) {
            is TrashRow.Section -> TYPE_SECTION
            is TrashRow.Photo -> TYPE_PHOTO
            is TrashRow.Video -> TYPE_VIDEO
            is TrashRow.Song -> TYPE_SONG
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                TYPE_SECTION -> SectionVH(inflater.inflate(R.layout.item_date_header, parent, false))
                TYPE_SONG -> SongVH(inflater.inflate(R.layout.item_song, parent, false))
                else -> MediaVH(inflater.inflate(R.layout.item_media, parent, false))
            }
        }

        override fun getItemCount() = displayed.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = displayed[position]) {
                is TrashRow.Section -> {
                    val h = holder as SectionVH
                    h.tvTitle.text = row.title
                    h.tvCount.text = "${row.count} mục"
                }

                is TrashRow.Photo -> bindMedia(holder as MediaVH, row.item, false, row.isSelected, position)
                is TrashRow.Video -> bindMedia(holder as MediaVH, row.item, true, row.isSelected, position)

                is TrashRow.Song -> {
                    val h = holder as SongVH
                    h.tvIndex.text = ""
                    h.tvTitle.text = row.title
                    h.tvArtist.text = row.artist
                    h.tvDuration.text = "Còn ${TrashManager.daysRemaining(row.item)} ngày"
                    h.btnHeart.visibility = View.GONE
                    loadAlbumArtAsync(Uri.parse(row.item.uri), h.imgAlbumArt)

                    h.cbSelect.visibility = if (isSelectionMode) View.VISIBLE else View.GONE
                    h.cbSelect.isChecked = row.isSelected

                    h.itemView.setOnClickListener { handleRowTap(row, position) }
                    h.itemView.setOnLongClickListener { handleRowLongPress(h.itemView, row, position) }
                }
            }
        }

        private fun bindMedia(
            h: MediaVH, item: TrashManager.TrashedItem, isVideo: Boolean, isSelected: Boolean, position: Int
        ) {
            Glide.with(h.itemView).load(Uri.parse(item.uri)).centerCrop()
                .transition(DrawableTransitionOptions.withCrossFade(200)).into(h.img)
            h.iconVideo.visibility = if (isVideo) View.VISIBLE else View.GONE
            h.btnHeart.visibility = View.GONE
            h.tvDuration.visibility = View.VISIBLE
            h.tvDuration.text = "Còn ${TrashManager.daysRemaining(item)} ngày"

            h.cbSelect.visibility = if (isSelectionMode) View.VISIBLE else View.GONE
            h.cbSelect.isChecked = isSelected

            val row = displayed[position]
            h.itemView.setOnClickListener { handleRowTap(row, position) }
            h.itemView.setOnLongClickListener { handleRowLongPress(h.itemView, row, position) }
        }

        private fun handleRowTap(row: TrashRow, position: Int) {
            if (!isSelectionMode) return
            val newSelected = !isRowSelected(row)
            setRowSelected(row, newSelected)
            selectedCount += if (newSelected) 1 else -1
            updateSelectionBar()
            notifyItemChanged(position)
        }

        private fun handleRowLongPress(view: View, row: TrashRow, position: Int): Boolean {
            if (!isSelectionMode) {
                view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                enterSelectionMode()
                setRowSelected(row, true)
                selectedCount = 1
                updateSelectionBar()
                notifyItemChanged(position)
            }
            return true
        }
    }
}
