package com.example.musicalbum

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.SimpleItemAnimator
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions

// Tab Yêu thích hợp nhất: 1 màn hình duy nhất, lọc theo loại (Tất cả/Ảnh/Video/Nhạc)
// thay vì 3 màn hình rời rạc mở qua menu như trước. Vì đây giờ là 1 tab thật trong
// ViewPager2, onResume() sẽ tự chạy mỗi khi người dùng vuốt lại tab này — nhờ đó danh
// sách luôn khớp với trạng thái tim đã đổi ở các tab Ảnh/Video/Nhạc, không còn lệch.
class FavoritesFragment : Fragment() {

    private enum class Filter { ALL, IMAGE, VIDEO, MUSIC }

    private sealed class FavItem {
        data class Section(val title: String, val count: Int) : FavItem()
        data class Photo(val uri: Uri) : FavItem()
        data class Video(val uri: Uri, val duration: Long) : FavItem()
        data class Song(val uri: Uri, val title: String, val artist: String) : FavItem()
    }

    private var currentFilter = Filter.ALL
    private val allPhotos = mutableListOf<FavItem.Photo>()
    private val allVideos = mutableListOf<FavItem.Video>()
    private val allSongs = mutableListOf<FavItem.Song>()
    private val displayed = mutableListOf<FavItem>()

    private lateinit var adapter: FavAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var layoutEmpty: View
    private lateinit var tvEmptyMessage: TextView
    private lateinit var chipAll: TextView
    private lateinit var chipImage: TextView
    private lateinit var chipVideo: TextView
    private lateinit var chipMusic: TextView

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_favorites, container, false)

        recyclerView = view.findViewById(R.id.rvFavorites)
        layoutEmpty = view.findViewById(R.id.layoutEmpty)
        tvEmptyMessage = view.findViewById(R.id.tvEmptyMessage)
        chipAll = view.findViewById(R.id.chipAll)
        chipImage = view.findViewById(R.id.chipImage)
        chipVideo = view.findViewById(R.id.chipVideo)
        chipMusic = view.findViewById(R.id.chipMusic)

        val layoutManager = GridLayoutManager(requireContext(), 3)
        layoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                if (position >= displayed.size) return 1
                return when (displayed[position]) {
                    is FavItem.Section, is FavItem.Song -> 3
                    is FavItem.Photo, is FavItem.Video -> 1
                }
            }
        }
        recyclerView.layoutManager = layoutManager
        recyclerView.setHasFixedSize(true)
        (recyclerView.itemAnimator as? SimpleItemAnimator)?.supportsChangeAnimations = false

        adapter = FavAdapter()
        recyclerView.adapter = adapter

        chipAll.setOnClickListener { selectFilter(Filter.ALL) }
        chipImage.setOnClickListener { selectFilter(Filter.IMAGE) }
        chipVideo.setOnClickListener { selectFilter(Filter.VIDEO) }
        chipMusic.setOnClickListener { selectFilter(Filter.MUSIC) }

        updateChipStyles()
        return view
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun selectFilter(filter: Filter) {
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
                ContextCompat.getColor(
                    requireContext(),
                    if (selected) R.color.text_primary else R.color.text_secondary
                )
            )
        }
    }

    private fun reload() {
        val context = requireContext().applicationContext
        Thread {
            // Mục đã chuyển vào thùng rác coi như không tồn tại cho tới khi được
            // khôi phục — ẩn khỏi Yêu thích chứ không xóa khỏi danh sách yêu thích.
            val trashedUris = TrashManager.trashedUriSet(context)
            val photos = FavoritesManager.getFavoriteImages(context)
                .filterNot { it in trashedUris }
                .map { FavItem.Photo(Uri.parse(it)) }
            val videos = FavoritesManager.getFavoriteVideos(context)
                .filterNot { it in trashedUris }
                .map { uriStr ->
                    val uri = Uri.parse(uriStr)
                    FavItem.Video(uri, getVideoDuration(context, uri))
                }
            val songs = FavoritesManager.getFavoriteMusic(context)
                .filterNot { it in trashedUris }
                .map { uriStr ->
                    val uri = Uri.parse(uriStr)
                    val (title, artist) = getSongInfo(context, uri)
                    FavItem.Song(uri, title, artist)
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

    private fun getVideoDuration(context: Context, uri: Uri): Long {
        return try {
            context.contentResolver.query(
                uri, arrayOf(MediaStore.Video.Media.DURATION), null, null, null
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else 0L } ?: 0L
        } catch (_: Exception) {
            0L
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

    // Xây lại danh sách hiển thị theo bộ lọc hiện tại. Khi lọc "Tất cả" và có nhiều
    // hơn 1 loại, chèn thêm tiêu đề nhóm (dùng lại layout item_date_header) để dễ phân biệt.
    private fun applyFilter() {
        val newList = mutableListOf<FavItem>()
        when (currentFilter) {
            Filter.ALL -> {
                val mediaCount = allPhotos.size + allVideos.size
                val sectionsPresent = listOf(mediaCount > 0, allSongs.isNotEmpty()).count { it }
                if (mediaCount > 0) {
                    if (sectionsPresent > 1) newList.add(FavItem.Section("Ảnh & Video", mediaCount))
                    newList.addAll(allPhotos)
                    newList.addAll(allVideos)
                }
                if (allSongs.isNotEmpty()) {
                    if (sectionsPresent > 1) newList.add(FavItem.Section("Nhạc", allSongs.size))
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
        tvEmptyMessage.text = when (currentFilter) {
            Filter.ALL -> "Chưa có mục yêu thích nào"
            Filter.IMAGE -> "Chưa có ảnh yêu thích"
            Filter.VIDEO -> "Chưa có video yêu thích"
            Filter.MUSIC -> "Chưa có nhạc yêu thích"
        }
    }

    private fun updateDisplayed(newList: List<FavItem>) {
        val oldList = ArrayList(displayed)
        val diffResult = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize() = oldList.size
            override fun getNewListSize() = newList.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val o = oldList[oldItemPosition]
                val n = newList[newItemPosition]
                return when {
                    o is FavItem.Section && n is FavItem.Section -> o.title == n.title
                    o is FavItem.Photo && n is FavItem.Photo -> o.uri == n.uri
                    o is FavItem.Video && n is FavItem.Video -> o.uri == n.uri
                    o is FavItem.Song && n is FavItem.Song -> o.uri == n.uri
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

    private inner class FavAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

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
            val btnHeart: ImageView = view.findViewById(R.id.btnHeartSong)
        }

        override fun getItemViewType(position: Int): Int = when (displayed[position]) {
            is FavItem.Section -> TYPE_SECTION
            is FavItem.Photo -> TYPE_PHOTO
            is FavItem.Video -> TYPE_VIDEO
            is FavItem.Song -> TYPE_SONG
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                TYPE_SECTION -> SectionVH(inflater.inflate(R.layout.item_date_header, parent, false))
                TYPE_SONG -> SongVH(inflater.inflate(R.layout.item_song_fav, parent, false))
                else -> MediaVH(inflater.inflate(R.layout.item_media, parent, false))
            }
        }

        override fun getItemCount() = displayed.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = displayed[position]) {
                is FavItem.Section -> {
                    val h = holder as SectionVH
                    h.tvTitle.text = item.title
                    h.tvCount.text = "${item.count} mục"
                }

                is FavItem.Photo -> bindMedia(holder as MediaVH, item.uri, isVideo = false, duration = 0) {
                    FavoritesManager.toggleImage(requireContext(), item.uri)
                    allPhotos.removeAll { it.uri == item.uri }
                    applyFilter()
                    Toast.makeText(requireContext(), "Đã bỏ khỏi ảnh yêu thích", Toast.LENGTH_SHORT).show()
                }

                is FavItem.Video -> bindMedia(holder as MediaVH, item.uri, isVideo = true, duration = item.duration) {
                    FavoritesManager.toggleVideo(requireContext(), item.uri)
                    allVideos.removeAll { it.uri == item.uri }
                    applyFilter()
                    Toast.makeText(requireContext(), "Đã bỏ khỏi video yêu thích", Toast.LENGTH_SHORT).show()
                }

                is FavItem.Song -> {
                    val h = holder as SongVH
                    h.tvIndex.text = (position + 1).toString()
                    h.tvTitle.text = item.title
                    h.tvArtist.text = item.artist
                    h.btnHeart.setImageResource(android.R.drawable.btn_star_big_on)
                    h.btnHeart.setOnClickListener {
                        FavoritesManager.toggleMusic(requireContext(), item.uri)
                        allSongs.removeAll { it.uri == item.uri }
                        applyFilter()
                        Toast.makeText(requireContext(), "Đã bỏ khỏi nhạc yêu thích", Toast.LENGTH_SHORT).show()
                    }
                    h.itemView.setOnClickListener {
                        val playlistForIntent = ArrayList(allSongs.map {
                            MusicPlayerActivity.SongInfo(it.uri.toString(), it.title, it.artist)
                        })
                        val songIndex = allSongs.indexOfFirst { it.uri == item.uri }.coerceAtLeast(0)
                        val intent = Intent(requireContext(), MusicPlayerActivity::class.java).apply {
                            putExtra(MusicPlayerActivity.EXTRA_SONG_URI, item.uri.toString())
                            putExtra(MusicPlayerActivity.EXTRA_SONG_TITLE, item.title)
                            putExtra(MusicPlayerActivity.EXTRA_SONG_ARTIST, item.artist)
                            putExtra(MusicPlayerActivity.EXTRA_CURRENT_INDEX, songIndex)
                            putExtra(MusicPlayerActivity.EXTRA_PLAYLIST, playlistForIntent)
                        }
                        startActivity(intent)
                    }
                }
            }
        }

        private fun bindMedia(h: MediaVH, uri: Uri, isVideo: Boolean, duration: Long, onRemove: () -> Unit) {
            Glide.with(h.itemView).load(uri).centerCrop()
                .transition(DrawableTransitionOptions.withCrossFade(200)).into(h.img)
            h.cbSelect.visibility = View.GONE
            h.iconVideo.visibility = if (isVideo) View.VISIBLE else View.GONE
            h.tvDuration.visibility = if (isVideo) View.VISIBLE else View.GONE
            if (isVideo) h.tvDuration.text = formatDuration(duration)

            h.btnHeart.visibility = View.VISIBLE
            h.btnHeart.setImageResource(android.R.drawable.btn_star_big_on)
            h.btnHeart.setOnClickListener {
                val pulseAnim = android.view.animation.AnimationUtils.loadAnimation(requireContext(), R.anim.pulse)
                h.btnHeart.startAnimation(pulseAnim)
                onRemove()
            }

            h.itemView.setOnClickListener {
                if (isVideo) {
                    val intent = Intent(requireContext(), VideoPlayerActivity::class.java)
                    intent.data = uri
                    startActivity(intent)
                } else {
                    val intent = Intent(requireContext(), PhotoViewActivity::class.java)
                    intent.data = uri
                    intent.putStringArrayListExtra(
                        PhotoViewActivity.EXTRA_PHOTO_URIS,
                        ArrayList(allPhotos.map { it.uri.toString() })
                    )
                    startActivity(intent)
                }
            }
        }
    }
}
