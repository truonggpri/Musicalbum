package com.example.musicalbum

import android.content.Context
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
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

// Màn hình chi tiết 1 playlist — mở từ MusicFragment (thẻ playlist) qua fragmentContainer,
// giống hệt cách AlbumsFragment mở AlbumDetailFragment.
class PlaylistDetailFragment : Fragment() {

    companion object {
        private const val ARG_PLAYLIST_ID = "playlist_id"
        fun newInstance(playlistId: String) = PlaylistDetailFragment().apply {
            arguments = Bundle().apply { putString(ARG_PLAYLIST_ID, playlistId) }
        }
    }

    private data class Row(val uri: Uri, val title: String, val artist: String, val duration: Long)

    private var playlistId: String? = null
    private val rows = mutableListOf<Row>()

    // Bài đã bị chuyển vào thùng rác thì ẩn khỏi danh sách hiển thị (rows), nhưng
    // vẫn phải giữ lại trong playlist thật sự — nếu không, kéo-thả sắp xếp lại sẽ
    // ghi đè songUris chỉ bằng phần đang hiển thị và vô tình xóa các bài đó khỏi
    // playlist trước khi thùng rác kịp tự dọn hoặc người dùng khôi phục.
    private var hiddenTrashedUris: List<String> = emptyList()
    private lateinit var adapter: SongRowAdapter
    private lateinit var tvTitle: TextView
    private lateinit var tvCount: TextView
    private lateinit var layoutEmpty: View
    private lateinit var layoutPlayAll: View
    private lateinit var recyclerView: RecyclerView

    private val albumArtCache = object : LruCache<String, Bitmap>(
        (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt()
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_playlist_detail, container, false)
        val id = arguments?.getString(ARG_PLAYLIST_ID) ?: return view
        playlistId = id

        tvTitle = view.findViewById(R.id.tvPlaylistDetailTitle)
        tvCount = view.findViewById(R.id.tvPlaylistCount)
        layoutEmpty = view.findViewById(R.id.layoutEmpty)
        layoutPlayAll = view.findViewById(R.id.layoutPlayAll)
        recyclerView = view.findViewById(R.id.rvPlaylistSongs)

        view.findViewById<ImageView>(R.id.btnBack).setOnClickListener {
            parentFragmentManager.popBackStack()
        }
        view.findViewById<ImageView>(R.id.btnPlaylistMenu).setOnClickListener {
            showMenu(id)
        }
        tvTitle.setOnClickListener {
            showRenameDialog(id)
        }
        layoutPlayAll.setOnClickListener {
            playAll()
        }

        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        adapter = SongRowAdapter()
        recyclerView.adapter = adapter

        // Kéo-thả sắp xếp lại thứ tự bài hát trong playlist.
        val touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0
        ) {
            override fun onMove(
                rv: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                val from = viewHolder.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from == RecyclerView.NO_POSITION || to == RecyclerView.NO_POSITION) return false
                val moved = rows.removeAt(from)
                rows.add(to, moved)
                adapter.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(rv: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(rv, viewHolder)
                val newOrder = rows.map { it.uri.toString() } + hiddenTrashedUris
                PlaylistManager.reorderSongs(requireContext(), id, newOrder)
            }

            override fun isLongPressDragEnabled() = true
        })
        touchHelper.attachToRecyclerView(recyclerView)

        return view
    }

    override fun onResume() {
        super.onResume()
        reload()
    }

    private fun reload() {
        val id = playlistId ?: return
        val playlist = PlaylistManager.getPlaylist(requireContext(), id)
        if (playlist == null) {
            // Playlist đã bị xóa (ví dụ từ một chỗ khác) — không còn gì để hiển thị.
            parentFragmentManager.popBackStack()
            return
        }
        tvTitle.text = playlist.name
        val context = requireContext().applicationContext
        val trashedUris = TrashManager.trashedUriSet(context)
        hiddenTrashedUris = playlist.songUris.filter { it in trashedUris }
        val uris = playlist.songUris.filterNot { it in trashedUris }
        Thread {
            val loaded = uris.map { uriStr ->
                val uri = Uri.parse(uriStr)
                val (title, artist, duration) = getSongMeta(context, uri)
                Row(uri, title, artist, duration)
            }
            recyclerView.post {
                if (!isAdded) return@post
                rows.clear()
                rows.addAll(loaded)
                adapter.notifyDataSetChanged()
                updateCountAndEmptyState()
            }
        }.start()
    }

    private fun updateCountAndEmptyState() {
        val isEmpty = rows.isEmpty()
        recyclerView.visibility = if (isEmpty) View.GONE else View.VISIBLE
        layoutEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        layoutPlayAll.visibility = if (isEmpty) View.GONE else View.VISIBLE
        tvCount.text = "Phát tất cả · ${rows.size} bài hát"
    }

    // Giữ nguyên hàng cho bài đã bị xóa khỏi thiết bị (thay vì ẩn) để người dùng vẫn
    // thấy và có thể bỏ nó khỏi playlist — cùng tinh thần với FavoritesFragment.
    private fun getSongMeta(context: Context, uri: Uri): Triple<String, String, Long> {
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION),
                null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    Triple(
                        cursor.getString(0) ?: "Không rõ tên",
                        cursor.getString(1) ?: "Không rõ ca sĩ",
                        cursor.getLong(2)
                    )
                } else null
            } ?: Triple("Bài hát đã bị xóa", "Không rõ", 0L)
        } catch (_: Exception) {
            Triple("Bài hát đã bị xóa", "Không rõ", 0L)
        }
    }

    private fun playAll() {
        if (rows.isEmpty()) return
        val playlistForIntent = ArrayList(rows.map {
            MusicPlayerActivity.SongInfo(it.uri.toString(), it.title, it.artist)
        })
        val first = rows.first()
        val intent = Intent(requireContext(), MusicPlayerActivity::class.java).apply {
            putExtra(MusicPlayerActivity.EXTRA_SONG_URI, first.uri.toString())
            putExtra(MusicPlayerActivity.EXTRA_SONG_TITLE, first.title)
            putExtra(MusicPlayerActivity.EXTRA_SONG_ARTIST, first.artist)
            putExtra(MusicPlayerActivity.EXTRA_CURRENT_INDEX, 0)
            putExtra(MusicPlayerActivity.EXTRA_PLAYLIST, playlistForIntent)
        }
        startActivity(intent)
    }

    private fun showRenameDialog(id: String) {
        val et = EditText(requireContext()).apply {
            hint = "Tên playlist"
            setText(tvTitle.text)
            setPadding(60, 40, 60, 40)
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle("Đổi tên playlist")
            .setView(et)
            .setPositiveButton("Lưu") { _, _ ->
                val name = et.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(requireContext(), "Tên không được trống", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                PlaylistManager.renamePlaylist(requireContext(), id, name)
                tvTitle.text = name
            }
            .setNegativeButton("Hủy", null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        et.requestFocus()
        et.setSelection(0, et.text.length)
    }

    private fun showMenu(id: String) {
        AlertDialog.Builder(requireContext())
            .setItems(arrayOf("Đổi tên", "Xóa playlist")) { _, which ->
                when (which) {
                    0 -> showRenameDialog(id)
                    1 -> confirmDeletePlaylist(id)
                }
            }
            .show()
    }

    private fun confirmDeletePlaylist(id: String) {
        AlertDialog.Builder(requireContext())
            .setTitle("Xóa playlist")
            .setMessage("Bạn có chắc muốn xóa playlist \"${tvTitle.text}\"? Các bài hát vẫn còn trên thiết bị.")
            .setPositiveButton("Xóa") { _, _ ->
                PlaylistManager.deletePlaylist(requireContext(), id)
                parentFragmentManager.popBackStack()
            }
            .setNegativeButton("Hủy", null)
            .show()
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

    private inner class SongRowAdapter : RecyclerView.Adapter<SongRowAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val tvIndex: TextView = view.findViewById(R.id.tvSongIndex)
            val tvTitle: TextView = view.findViewById(R.id.tvSongTitle)
            val tvArtist: TextView = view.findViewById(R.id.tvSongArtist)
            val tvDuration: TextView = view.findViewById(R.id.tvSongDuration)
            val imgAlbumArt: ImageView = view.findViewById(R.id.imgAlbumArt)
            val btnRemove: ImageView = view.findViewById(R.id.btnHeartSong)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_song, parent, false))

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = rows[position]
            holder.tvIndex.text = "${position + 1}"
            holder.tvTitle.text = row.title
            holder.tvArtist.text = row.artist
            holder.tvDuration.text = formatDuration(row.duration)
            loadAlbumArtAsync(row.uri, holder.imgAlbumArt)

            // Dùng icon "X" thay vì icon trái tim (khác ngữ cảnh: đây là bỏ khỏi
            // playlist, không phải yêu thích) để tránh gây nhầm lẫn với các màn khác.
            holder.btnRemove.setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            holder.btnRemove.setOnClickListener {
                val id = playlistId ?: return@setOnClickListener
                val pos = holder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
                val removed = rows[pos]
                PlaylistManager.removeSong(requireContext(), id, removed.uri)
                rows.removeAt(pos)
                adapter.notifyItemRemoved(pos)
                updateCountAndEmptyState()
                Toast.makeText(requireContext(), "Đã bỏ khỏi playlist", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
