package com.example.musicalbum

import android.app.DatePickerDialog
import android.content.ContentUris
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import java.text.SimpleDateFormat
import java.util.*

// Tìm kiếm toàn bộ thư viện (Ảnh + Video + Nhạc) theo tên, có thể lọc theo loại tệp
// và khoảng thời gian thêm vào máy. Bố cục/adapter mượn lại cấu trúc section+grid+list
// đã dùng ở TrashFragment để giữ nhất quán trong toàn app.
class SearchFragment : Fragment() {

    private enum class TypeFilter { ALL, IMAGE, VIDEO, MUSIC }

    private sealed class SearchRow {
        data class Section(val title: String, val count: Int) : SearchRow()
        data class Photo(val uri: Uri, val name: String, val dateAdded: Long) : SearchRow()
        data class Video(val uri: Uri, val name: String, val duration: Long, val dateAdded: Long) : SearchRow()
        data class Song(
            val uri: Uri, val title: String, val artist: String,
            val duration: Long, val dateAdded: Long
        ) : SearchRow()
    }

    private var typeFilter = TypeFilter.ALL
    private var dateFrom: Long? = null // epoch giây
    private var dateTo: Long? = null
    private var query = ""

    private val allPhotos = mutableListOf<SearchRow.Photo>()
    private val allVideos = mutableListOf<SearchRow.Video>()
    private val allSongs = mutableListOf<SearchRow.Song>()
    private val displayed = mutableListOf<SearchRow>()

    private lateinit var adapter: SearchAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var etSearch: EditText
    private lateinit var layoutEmpty: View
    private lateinit var tvEmptyMessage: TextView
    private lateinit var chipAll: TextView
    private lateinit var chipImage: TextView
    private lateinit var chipVideo: TextView
    private lateinit var chipMusic: TextView
    private lateinit var btnDateFilter: TextView

    private val albumArtCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_search, container, false)

        view.findViewById<ImageView>(R.id.btnSearchBack).setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        etSearch = view.findViewById(R.id.etSearchGlobal)
        recyclerView = view.findViewById(R.id.rvSearchResults)
        layoutEmpty = view.findViewById(R.id.layoutEmpty)
        tvEmptyMessage = view.findViewById(R.id.tvEmptyMessage)
        chipAll = view.findViewById(R.id.chipAll)
        chipImage = view.findViewById(R.id.chipImage)
        chipVideo = view.findViewById(R.id.chipVideo)
        chipMusic = view.findViewById(R.id.chipMusic)
        btnDateFilter = view.findViewById(R.id.btnDateFilter)

        val layoutManager = GridLayoutManager(requireContext(), 3)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (position >= displayed.size) return 1
                return when (displayed[position]) {
                    is SearchRow.Section, is SearchRow.Song -> 3
                    is SearchRow.Photo, is SearchRow.Video -> 1
                }
            }
        }
        recyclerView.layoutManager = layoutManager
        recyclerView.setHasFixedSize(true)

        adapter = SearchAdapter()
        recyclerView.adapter = adapter

        chipAll.setOnClickListener { selectTypeFilter(TypeFilter.ALL) }
        chipImage.setOnClickListener { selectTypeFilter(TypeFilter.IMAGE) }
        chipVideo.setOnClickListener { selectTypeFilter(TypeFilter.VIDEO) }
        chipMusic.setOnClickListener { selectTypeFilter(TypeFilter.MUSIC) }
        btnDateFilter.setOnClickListener { showDateFilterDialog() }

        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString().orEmpty()
                applyFilter()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        updateChipStyles()
        loadAllMedia()
        return view
    }

    private fun selectTypeFilter(filter: TypeFilter) {
        if (filter == typeFilter) return
        typeFilter = filter
        updateChipStyles()
        applyFilter()
    }

    private fun updateChipStyles() {
        val chips = mapOf(
            TypeFilter.ALL to chipAll, TypeFilter.IMAGE to chipImage,
            TypeFilter.VIDEO to chipVideo, TypeFilter.MUSIC to chipMusic
        )
        chips.forEach { (filter, chip) ->
            val selected = filter == typeFilter
            chip.setBackgroundResource(if (selected) R.drawable.bg_pill_accent else R.drawable.bg_pill_button)
            chip.setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    if (selected) R.color.text_primary else R.color.text_secondary
                )
            )
        }
    }

    private fun showDateFilterDialog() {
        val options = arrayOf("Tất cả thời gian", "Hôm nay", "7 ngày qua", "30 ngày qua", "Tùy chỉnh...")
        AlertDialog.Builder(requireContext())
            .setTitle("Lọc theo thời gian")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        dateFrom = null
                        dateTo = null
                        updateDateFilterLabel()
                        applyFilter()
                    }
                    1 -> {
                        val start = Calendar.getInstance().apply {
                            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
                        }
                        dateFrom = start.timeInMillis / 1000
                        dateTo = System.currentTimeMillis() / 1000
                        btnDateFilter.text = " Hôm nay"
                        applyFilter()
                    }
                    2 -> {
                        dateFrom = (System.currentTimeMillis() - 7L * 86_400_000L) / 1000
                        dateTo = System.currentTimeMillis() / 1000
                        btnDateFilter.text = " 7 ngày qua"
                        applyFilter()
                    }
                    3 -> {
                        dateFrom = (System.currentTimeMillis() - 30L * 86_400_000L) / 1000
                        dateTo = System.currentTimeMillis() / 1000
                        btnDateFilter.text = " 30 ngày qua"
                        applyFilter()
                    }
                    4 -> showCustomRangePicker()
                }
            }
            .show()
    }

    private fun updateDateFilterLabel() {
        btnDateFilter.text = " Thời gian"
    }

    private fun showCustomRangePicker() {
        val cal = Calendar.getInstance()
        DatePickerDialog(requireContext(), { _, fromYear, fromMonth, fromDay ->
            val fromCal = Calendar.getInstance().apply {
                set(fromYear, fromMonth, fromDay, 0, 0, 0)
            }
            DatePickerDialog(requireContext(), { _, toYear, toMonth, toDay ->
                val toCal = Calendar.getInstance().apply {
                    set(toYear, toMonth, toDay, 23, 59, 59)
                }
                if (toCal.timeInMillis < fromCal.timeInMillis) {
                    Toast.makeText(requireContext(), "Ngày kết thúc phải sau ngày bắt đầu", Toast.LENGTH_SHORT).show()
                    return@DatePickerDialog
                }
                dateFrom = fromCal.timeInMillis / 1000
                dateTo = toCal.timeInMillis / 1000
                val fmt = SimpleDateFormat("dd/MM", Locale.getDefault())
                btnDateFilter.text = " ${fmt.format(fromCal.time)} - ${fmt.format(toCal.time)}"
                applyFilter()
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun loadAllMedia() {
        val context = requireContext().applicationContext
        Thread {
            val trashedUris = TrashManager.trashedUriSet(context)
            val photos = mutableListOf<SearchRow.Photo>()
            val videos = mutableListOf<SearchRow.Video>()
            val songs = mutableListOf<SearchRow.Song>()

            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Images.Media._ID,
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_ADDED
                ),
                null, null,
                "${MediaStore.Images.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                    if (uri.toString() in trashedUris) continue
                    photos.add(SearchRow.Photo(uri, cursor.getString(nameCol) ?: "", cursor.getLong(dateCol)))
                }
            }

            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATE_ADDED
                ),
                null, null,
                "${MediaStore.Video.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                    if (uri.toString() in trashedUris) continue
                    videos.add(SearchRow.Video(uri, cursor.getString(nameCol) ?: "", cursor.getLong(durCol), cursor.getLong(dateCol)))
                }
            }

            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATE_ADDED
                ),
                "${MediaStore.Audio.Media.IS_MUSIC} != 0", null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(idCol))
                    if (uri.toString() in trashedUris) continue
                    songs.add(
                        SearchRow.Song(
                            uri,
                            cursor.getString(titleCol) ?: "Unknown",
                            cursor.getString(artistCol) ?: "Unknown Artist",
                            cursor.getLong(durCol),
                            cursor.getLong(dateCol)
                        )
                    )
                }
            }

            recyclerView.post {
                if (!isAdded) return@post
                allPhotos.clear(); allPhotos.addAll(photos)
                allVideos.clear(); allVideos.addAll(videos)
                allSongs.clear(); allSongs.addAll(songs)
                applyFilter()
            }
        }.start()
    }

    private fun matchesQuery(text: String, q: String) = q.isEmpty() || text.contains(q, ignoreCase = true)

    private fun matchesDate(dateAddedSec: Long): Boolean {
        dateFrom?.let { if (dateAddedSec < it) return false }
        dateTo?.let { if (dateAddedSec > it) return false }
        return true
    }

    private fun applyFilter() {
        val q = query.trim()

        val photosFiltered = if (typeFilter == TypeFilter.ALL || typeFilter == TypeFilter.IMAGE)
            allPhotos.filter { matchesQuery(it.name, q) && matchesDate(it.dateAdded) } else emptyList()
        val videosFiltered = if (typeFilter == TypeFilter.ALL || typeFilter == TypeFilter.VIDEO)
            allVideos.filter { matchesQuery(it.name, q) && matchesDate(it.dateAdded) } else emptyList()
        val songsFiltered = if (typeFilter == TypeFilter.ALL || typeFilter == TypeFilter.MUSIC)
            allSongs.filter { (matchesQuery(it.title, q) || matchesQuery(it.artist, q)) && matchesDate(it.dateAdded) } else emptyList()

        val newList = mutableListOf<SearchRow>()
        val mediaCount = photosFiltered.size + videosFiltered.size
        val showSections = mediaCount > 0 && songsFiltered.isNotEmpty()
        if (mediaCount > 0) {
            if (showSections) newList.add(SearchRow.Section("Ảnh & Video", mediaCount))
            newList.addAll(photosFiltered)
            newList.addAll(videosFiltered)
        }
        if (songsFiltered.isNotEmpty()) {
            if (showSections) newList.add(SearchRow.Section("Nhạc", songsFiltered.size))
            newList.addAll(songsFiltered)
        }

        updateDisplayed(newList)

        val hasActiveSearch = q.isNotEmpty() || dateFrom != null || typeFilter != TypeFilter.ALL
        val isEmpty = newList.isEmpty()
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
        layoutEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        tvEmptyMessage.text = if (!hasActiveSearch)
            "Nhập từ khóa hoặc chọn bộ lọc để tìm kiếm"
        else
            "Không tìm thấy kết quả phù hợp"
    }

    private fun updateDisplayed(newList: List<SearchRow>) {
        val oldList = ArrayList(displayed)
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldList.size
            override fun getNewListSize() = newList.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val o = oldList[oldItemPosition]
                val n = newList[newItemPosition]
                return when {
                    o is SearchRow.Section && n is SearchRow.Section -> o.title == n.title
                    o is SearchRow.Photo && n is SearchRow.Photo -> o.uri == n.uri
                    o is SearchRow.Video && n is SearchRow.Video -> o.uri == n.uri
                    o is SearchRow.Song && n is SearchRow.Song -> o.uri == n.uri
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

    private fun formatDuration(ms: Long): String {
        val seconds = (ms / 1000) % 60
        val minutes = (ms / 1000) / 60
        return "%d:%02d".format(minutes, seconds)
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
                val bitmap = if (art != null) android.graphics.BitmapFactory.decodeByteArray(art, 0, art.size) else null
                retriever.release()
                if (bitmap != null) albumArtCache.put(targetTag, bitmap)
                imageView.post {
                    if (imageView.tag != targetTag) return@post
                    if (bitmap != null) {
                        imageView.alpha = 0f
                        imageView.setImageBitmap(bitmap)
                        imageView.animate().alpha(1f).setDuration(200).start()
                    } else imageView.setImageResource(android.R.drawable.ic_menu_gallery)
                }
            } catch (e: Exception) {
                imageView.post {
                    if (imageView.tag == targetTag) imageView.setImageResource(android.R.drawable.ic_menu_gallery)
                }
            }
        }.start()
    }

    private inner class SearchAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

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
        }

        inner class SongVH(view: View) : RecyclerView.ViewHolder(view) {
            val tvIndex: TextView = view.findViewById(R.id.tvSongIndex)
            val tvTitle: TextView = view.findViewById(R.id.tvSongTitle)
            val tvArtist: TextView = view.findViewById(R.id.tvSongArtist)
            val tvDuration: TextView = view.findViewById(R.id.tvSongDuration)
            val imgAlbumArt: ImageView = view.findViewById(R.id.imgAlbumArt)
            val btnHeart: ImageView = view.findViewById(R.id.btnHeartSong)
        }

        override fun getItemViewType(position: Int): Int = when (displayed[position]) {
            is SearchRow.Section -> TYPE_SECTION
            is SearchRow.Photo -> TYPE_PHOTO
            is SearchRow.Video -> TYPE_VIDEO
            is SearchRow.Song -> TYPE_SONG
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
                is SearchRow.Section -> {
                    val h = holder as SectionVH
                    h.tvTitle.text = row.title
                    h.tvCount.text = "${row.count} mục"
                }

                is SearchRow.Photo -> {
                    val h = holder as MediaVH
                    Glide.with(h.itemView).load(row.uri).centerCrop()
                        .transition(DrawableTransitionOptions.withCrossFade(200)).into(h.img)
                    h.iconVideo.visibility = View.GONE
                    h.tvDuration.visibility = View.GONE
                    bindHeart(h.btnHeart, isFav = FavoritesManager.isImageFavorite(requireContext(), row.uri)) {
                        FavoritesManager.toggleImage(requireContext(), row.uri)
                    }
                    h.itemView.setOnClickListener {
                        val intent = Intent(requireContext(), PhotoViewActivity::class.java)
                        intent.data = row.uri
                        startActivity(intent)
                    }
                }

                is SearchRow.Video -> {
                    val h = holder as MediaVH
                    Glide.with(h.itemView).load(row.uri).centerCrop()
                        .transition(DrawableTransitionOptions.withCrossFade(200)).into(h.img)
                    h.iconVideo.visibility = View.VISIBLE
                    h.tvDuration.visibility = View.VISIBLE
                    h.tvDuration.text = formatDuration(row.duration)
                    bindHeart(h.btnHeart, isFav = FavoritesManager.isVideoFavorite(requireContext(), row.uri)) {
                        FavoritesManager.toggleVideo(requireContext(), row.uri)
                    }
                    h.itemView.setOnClickListener {
                        val intent = Intent(requireContext(), VideoPlayerActivity::class.java)
                        intent.data = row.uri
                        startActivity(intent)
                    }
                }

                is SearchRow.Song -> {
                    val h = holder as SongVH
                    h.tvIndex.text = ""
                    h.tvTitle.text = row.title
                    h.tvArtist.text = row.artist
                    h.tvDuration.text = formatDuration(row.duration)
                    loadAlbumArtAsync(row.uri, h.imgAlbumArt)
                    bindHeart(h.btnHeart, isFav = FavoritesManager.isMusicFavorite(requireContext(), row.uri)) {
                        FavoritesManager.toggleMusic(requireContext(), row.uri)
                    }
                    h.itemView.setOnClickListener {
                        val intent = Intent(requireContext(), MusicPlayerActivity::class.java).apply {
                            putExtra(MusicPlayerActivity.EXTRA_SONG_URI, row.uri.toString())
                            putExtra(MusicPlayerActivity.EXTRA_SONG_TITLE, row.title)
                            putExtra(MusicPlayerActivity.EXTRA_SONG_ARTIST, row.artist)
                        }
                        startActivity(intent)
                    }
                }
            }
        }

        private fun bindHeart(btnHeart: ImageView, isFav: Boolean, onToggle: () -> Boolean) {
            btnHeart.setImageResource(if (isFav) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off)
            btnHeart.setOnClickListener {
                val added = onToggle()
                btnHeart.setImageResource(if (added) android.R.drawable.btn_star_big_on else android.R.drawable.btn_star_big_off)
            }
        }
    }
}
