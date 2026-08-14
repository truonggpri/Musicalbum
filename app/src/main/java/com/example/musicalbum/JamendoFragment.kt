package com.example.musicalbum

import android.media.MediaPlayer
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions

// Duyệt/tìm/tải nhạc miễn phí bản quyền từ Jamendo — bài tải về được ghi thẳng vào
// MediaStore Nhạc (xem JamendoManager.downloadToLibrary) nên xuất hiện lại ngay trong
// tab Nhạc như mọi bài hát khác.
class JamendoFragment : Fragment() {

    private lateinit var recyclerView: RecyclerView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var etSearch: EditText
    private lateinit var layoutEmpty: View
    private lateinit var tvEmptyMessage: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var llGenres: LinearLayout
    private lateinit var chipPopular: TextView
    private lateinit var adapter: TrackAdapter

    private val tracks = mutableListOf<JamendoManager.JamendoTrack>()
    private val downloadingIds = mutableSetOf<String>()
    private val downloadedIds = mutableSetOf<String>()

    private var previewPlayer: MediaPlayer? = null
    private var previewingTrackId: String? = null

    private var currentQuery: String? = null
    private var currentGenre: String? = null
    private var loadToken = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_jamendo, container, false)

        view.findViewById<View>(R.id.btnJamendoBack).setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        recyclerView = view.findViewById(R.id.rvJamendoTracks)
        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        adapter = TrackAdapter()
        recyclerView.adapter = adapter

        swipeRefresh = view.findViewById(R.id.swipeRefreshJamendo)
        swipeRefresh.setOnRefreshListener { loadCurrent() }

        layoutEmpty = view.findViewById(R.id.layoutJamendoEmpty)
        tvEmptyMessage = view.findViewById(R.id.tvJamendoEmptyMessage)
        progressBar = view.findViewById(R.id.progressJamendo)

        etSearch = view.findViewById(R.id.etJamendoSearch)
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val q = etSearch.text.toString().trim()
                if (q.isNotEmpty()) {
                    currentQuery = q
                    currentGenre = null
                    setSelectedChip(null)
                    loadCurrent()
                }
                true
            } else {
                false
            }
        }

        llGenres = view.findViewById(R.id.llJamendoGenres)
        chipPopular = view.findViewById(R.id.chipJamendoPopular)
        chipPopular.setOnClickListener {
            currentQuery = null
            currentGenre = null
            etSearch.setText("")
            setSelectedChip(chipPopular)
            loadCurrent()
        }
        JamendoManager.genres.forEach { genre -> llGenres.addView(buildGenreChip(genre)) }
        setSelectedChip(chipPopular)

        if (!JamendoManager.isConfigured()) {
            showEmpty("Chưa cấu hình Jamendo Client ID.\nMở JamendoManager.kt và điền CLIENT_ID (đăng ký miễn phí tại devportal.jamendo.com).")
        } else {
            loadCurrent()
        }

        return view
    }

    private fun buildGenreChip(genre: String): TextView {
        val density = resources.displayMetrics.density
        return TextView(requireContext()).apply {
            text = " ${genre.replaceFirstChar { it.uppercase() }}"
            setTextColor(ContextCompat.getColor(requireContext(), R.color.text_secondary))
            textSize = 13f
            setBackgroundResource(R.drawable.bg_pill_button)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (8 * density).toInt() }
            setOnClickListener {
                currentGenre = genre
                currentQuery = null
                etSearch.setText("")
                setSelectedChip(this)
                loadCurrent()
            }
        }
    }

    private fun setSelectedChip(selected: View?) {
        for (i in 0 until llGenres.childCount) {
            val child = llGenres.getChildAt(i)
            child.setBackgroundResource(if (child === selected) R.drawable.bg_pill_accent else R.drawable.bg_pill_button)
        }
    }

    private fun loadCurrent() {
        val token = ++loadToken
        stopPreview()
        progressBar.visibility = View.VISIBLE
        layoutEmpty.visibility = View.GONE
        val query = currentQuery
        val genre = currentGenre
        Thread {
            val result = when {
                query != null -> JamendoManager.search(query)
                genre != null -> JamendoManager.byGenre(genre)
                else -> JamendoManager.popular()
            }
            activity?.runOnUiThread {
                if (!isAdded || token != loadToken) return@runOnUiThread
                progressBar.visibility = View.GONE
                swipeRefresh.isRefreshing = false
                tracks.clear()
                tracks.addAll(result)
                adapter.notifyDataSetChanged()
                layoutEmpty.visibility = if (tracks.isEmpty()) View.VISIBLE else View.GONE
                tvEmptyMessage.text = "Không tìm thấy bài hát nào"
            }
        }.start()
    }

    private fun showEmpty(message: String) {
        progressBar.visibility = View.GONE
        layoutEmpty.visibility = View.VISIBLE
        tvEmptyMessage.text = message
        tracks.clear()
        adapter.notifyDataSetChanged()
    }

    private fun togglePreview(track: JamendoManager.JamendoTrack) {
        if (previewingTrackId == track.id) {
            stopPreview()
            return
        }
        stopPreview()
        try {
            previewPlayer = MediaPlayer().apply {
                setDataSource(track.streamUrl)
                setOnPreparedListener { start() }
                setOnCompletionListener { stopPreview() }
                setOnErrorListener { _, _, _ -> stopPreview(); true }
                prepareAsync()
            }
            previewingTrackId = track.id
            notifyTrackChanged(track.id)
        } catch (_: Exception) {
            Toast.makeText(requireContext(), "Không phát được bản nghe thử", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopPreview() {
        val wasId = previewingTrackId
        previewPlayer?.release()
        previewPlayer = null
        previewingTrackId = null
        if (wasId != null) notifyTrackChanged(wasId)
    }

    private fun downloadTrack(track: JamendoManager.JamendoTrack) {
        if (!track.downloadAllowed || track.downloadUrl.isNullOrBlank()) {
            Toast.makeText(requireContext(), "Bài này không cho phép tải về", Toast.LENGTH_SHORT).show()
            return
        }
        downloadingIds.add(track.id)
        notifyTrackChanged(track.id)
        val ctx = requireContext().applicationContext
        Thread {
            val ok = JamendoManager.downloadToLibrary(ctx, track)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                downloadingIds.remove(track.id)
                if (ok) {
                    downloadedIds.add(track.id)
                    Toast.makeText(requireContext(), "Đã tải \"${track.name}\" vào tab Nhạc", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(requireContext(), "Tải thất bại, thử lại sau", Toast.LENGTH_SHORT).show()
                }
                notifyTrackChanged(track.id)
            }
        }.start()
    }

    private fun notifyTrackChanged(trackId: String) {
        val idx = tracks.indexOfFirst { it.id == trackId }
        if (idx != -1) adapter.notifyItemChanged(idx)
    }

    private fun formatDuration(totalSeconds: Int): String {
        val m = totalSeconds / 60
        val s = totalSeconds % 60
        return String.format("%d:%02d", m, s)
    }

    override fun onPause() {
        super.onPause()
        stopPreview()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        previewPlayer?.release()
        previewPlayer = null
    }

    inner class TrackAdapter : RecyclerView.Adapter<TrackAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val img: ImageView = view.findViewById(R.id.imgJamendoCover)
            val tvTitle: TextView = view.findViewById(R.id.tvJamendoTitle)
            val tvArtist: TextView = view.findViewById(R.id.tvJamendoArtist)
            val tvDuration: TextView = view.findViewById(R.id.tvJamendoDuration)
            val btnPlay: ImageButton = view.findViewById(R.id.btnJamendoPlay)
            val btnDownload: ImageButton = view.findViewById(R.id.btnJamendoDownload)
            val progress: ProgressBar = view.findViewById(R.id.progressJamendoItem)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_jamendo_track, parent, false))

        override fun getItemCount() = tracks.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val track = tracks[position]
            holder.tvTitle.text = track.name
            holder.tvArtist.text = track.artistName
            holder.tvDuration.text = formatDuration(track.durationSec)
            holder.btnDownload.alpha = 1f

            Glide.with(holder.itemView)
                .load(track.albumImage)
                .placeholder(android.R.drawable.ic_menu_gallery)
                .error(android.R.drawable.ic_menu_gallery)
                .transition(DrawableTransitionOptions.withCrossFade(150))
                .into(holder.img)

            val isPreviewing = previewingTrackId == track.id
            holder.btnPlay.setImageResource(
                if (isPreviewing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            )
            holder.btnPlay.setOnClickListener { togglePreview(track) }

            when (track.id) {
                in downloadingIds -> {
                    holder.progress.visibility = View.VISIBLE
                    holder.btnDownload.visibility = View.INVISIBLE
                }
                in downloadedIds -> {
                    holder.progress.visibility = View.GONE
                    holder.btnDownload.visibility = View.VISIBLE
                    holder.btnDownload.setImageResource(android.R.drawable.stat_sys_download_done)
                    holder.btnDownload.isEnabled = false
                    holder.btnDownload.alpha = 0.5f
                    holder.btnDownload.setOnClickListener(null)
                }
                else -> {
                    holder.progress.visibility = View.GONE
                    holder.btnDownload.visibility = View.VISIBLE
                    holder.btnDownload.setImageResource(android.R.drawable.stat_sys_download)
                    holder.btnDownload.isEnabled = true
                    holder.btnDownload.setOnClickListener { downloadTrack(track) }
                }
            }
        }
    }
}
