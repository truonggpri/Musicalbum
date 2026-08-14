package com.example.musicalbum

import android.app.Dialog
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions

// Duyệt/tìm/tải ảnh và video miễn phí bản quyền từ Pixabay — tệp tải về được ghi thẳng
// vào MediaStore Ảnh/Video (xem PixabayManager.downloadToLibrary) nên xuất hiện lại
// ngay trong tab tương ứng như mọi ảnh/video khác.
class PixabayFragment : Fragment() {

    companion object {
        private const val ARG_TYPE = "arg_type"
        fun newInstance(defaultType: PixabayManager.MediaType): PixabayFragment {
            return PixabayFragment().apply {
                arguments = Bundle().apply { putString(ARG_TYPE, defaultType.name) }
            }
        }
    }

    private lateinit var recyclerView: RecyclerView
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private lateinit var etSearch: EditText
    private lateinit var layoutEmpty: View
    private lateinit var tvEmptyMessage: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var chipImage: TextView
    private lateinit var chipVideo: TextView
    private lateinit var adapter: MediaAdapter

    private val items = mutableListOf<PixabayManager.PixabayItem>()
    private val downloadingIds = mutableSetOf<String>()
    private val downloadedIds = mutableSetOf<String>()

    private var currentType = PixabayManager.MediaType.IMAGE
    private var currentQuery = ""
    private var loadToken = 0

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_pixabay, container, false)

        currentType = arguments?.getString(ARG_TYPE)?.let {
            runCatching { PixabayManager.MediaType.valueOf(it) }.getOrNull()
        } ?: PixabayManager.MediaType.IMAGE

        view.findViewById<View>(R.id.btnPixabayBack).setOnClickListener {
            parentFragmentManager.popBackStack()
        }

        recyclerView = view.findViewById(R.id.rvPixabayMedia)
        recyclerView.layoutManager = GridLayoutManager(requireContext(), 3)
        adapter = MediaAdapter()
        recyclerView.adapter = adapter

        swipeRefresh = view.findViewById(R.id.swipeRefreshPixabay)
        swipeRefresh.setOnRefreshListener { loadCurrent() }

        layoutEmpty = view.findViewById(R.id.layoutPixabayEmpty)
        tvEmptyMessage = view.findViewById(R.id.tvPixabayEmptyMessage)
        progressBar = view.findViewById(R.id.progressPixabay)

        etSearch = view.findViewById(R.id.etPixabaySearch)
        etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                currentQuery = etSearch.text.toString().trim()
                loadCurrent()
                true
            } else {
                false
            }
        }

        chipImage = view.findViewById(R.id.chipPixabayImage)
        chipVideo = view.findViewById(R.id.chipPixabayVideo)
        chipImage.setOnClickListener { switchType(PixabayManager.MediaType.IMAGE) }
        chipVideo.setOnClickListener { switchType(PixabayManager.MediaType.VIDEO) }
        updateTypeChips()

        loadCurrent()

        return view
    }

    private fun switchType(type: PixabayManager.MediaType) {
        if (currentType == type) return
        currentType = type
        updateTypeChips()
        loadCurrent()
    }

    private fun updateTypeChips() {
        chipImage.setBackgroundResource(if (currentType == PixabayManager.MediaType.IMAGE) R.drawable.bg_pill_accent else R.drawable.bg_pill_button)
        chipVideo.setBackgroundResource(if (currentType == PixabayManager.MediaType.VIDEO) R.drawable.bg_pill_accent else R.drawable.bg_pill_button)
    }

    private fun loadCurrent() {
        val type = currentType
        if (!PixabayManager.isConfigured(type)) {
            val label = if (type == PixabayManager.MediaType.IMAGE) "Images" else "Videos"
            showEmpty("Chưa cấu hình API key $label của Pixabay.\nMở PixabayManager.kt và điền đúng key (đăng ký miễn phí tại pixabay.com/api/docs).")
            return
        }
        val token = ++loadToken
        progressBar.visibility = View.VISIBLE
        layoutEmpty.visibility = View.GONE
        val query = currentQuery
        Thread {
            val result = PixabayManager.search(type, query)
            activity?.runOnUiThread {
                if (!isAdded || token != loadToken) return@runOnUiThread
                progressBar.visibility = View.GONE
                swipeRefresh.isRefreshing = false
                items.clear()
                items.addAll(result)
                adapter.notifyDataSetChanged()
                layoutEmpty.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
                tvEmptyMessage.text = "Không tìm thấy kết quả nào"
            }
        }.start()
    }

    private fun showEmpty(message: String) {
        progressBar.visibility = View.GONE
        layoutEmpty.visibility = View.VISIBLE
        tvEmptyMessage.text = message
        items.clear()
        adapter.notifyDataSetChanged()
    }

    private fun downloadItem(item: PixabayManager.PixabayItem) {
        downloadingIds.add(item.id)
        notifyItemChangedById(item.id)
        val ctx = requireContext().applicationContext
        Thread {
            val ok = PixabayManager.downloadToLibrary(ctx, item)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                downloadingIds.remove(item.id)
                if (ok) {
                    downloadedIds.add(item.id)
                    val label = if (item.mediaType == PixabayManager.MediaType.IMAGE) "ảnh" else "video"
                    Toast.makeText(requireContext(), "Đã tải $label vào thư viện", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(requireContext(), "Tải thất bại, thử lại sau", Toast.LENGTH_SHORT).show()
                }
                notifyItemChangedById(item.id)
            }
        }.start()
    }

    private fun notifyItemChangedById(id: String) {
        val idx = items.indexOfFirst { it.id == id }
        if (idx != -1) adapter.notifyItemChanged(idx)
    }

    private fun showPreview(item: PixabayManager.PixabayItem) {
        val dialog = Dialog(requireContext(), android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = LayoutInflater.from(requireContext()).inflate(R.layout.dialog_pixabay_preview, null)
        dialog.setContentView(view)

        val imgPreview = view.findViewById<ImageView>(R.id.imgPixabayPreview)
        val videoPreview = view.findViewById<VideoView>(R.id.videoPixabayPreview)
        val progress = view.findViewById<ProgressBar>(R.id.progressPixabayPreview)
        val tvAuthor = view.findViewById<TextView>(R.id.tvPixabayPreviewAuthor)
        val btnDownload = view.findViewById<TextView>(R.id.btnPixabayPreviewDownload)

        tvAuthor.text = "Ảnh/Video bởi ${item.user} · Pixabay"
        view.findViewById<ImageButton>(R.id.btnPixabayPreviewClose).setOnClickListener { dialog.dismiss() }
        btnDownload.setOnClickListener {
            downloadItem(item)
            dialog.dismiss()
        }

        if (item.mediaType == PixabayManager.MediaType.IMAGE) {
            // Không cần theo dõi trạng thái tải chính xác qua RequestListener — crossfade
            // + placeholder của Glide đã đủ mượt, ẩn progress ngay sau khi gọi load().
            progress.visibility = View.GONE
            Glide.with(view)
                .load(item.previewUrl)
                .transition(DrawableTransitionOptions.withCrossFade(200))
                .into(imgPreview)
        } else {
            imgPreview.visibility = View.GONE
            videoPreview.visibility = View.VISIBLE
            progress.visibility = View.VISIBLE
            videoPreview.setVideoURI(Uri.parse(item.previewUrl))
            videoPreview.setOnPreparedListener {
                progress.visibility = View.GONE
                it.isLooping = true
                videoPreview.start()
            }
            videoPreview.setOnErrorListener { _, _, _ ->
                progress.visibility = View.GONE
                Toast.makeText(requireContext(), "Không phát được video xem trước", Toast.LENGTH_SHORT).show()
                true
            }
        }

        dialog.setOnDismissListener {
            if (videoPreview.visibility == View.VISIBLE) videoPreview.stopPlayback()
        }
        dialog.show()
    }

    inner class MediaAdapter : RecyclerView.Adapter<MediaAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val img: ImageView = view.findViewById(R.id.imgPixabayThumb)
            val iconVideo: ImageView = view.findViewById(R.id.iconPixabayVideo)
            val btnDownload: ImageButton = view.findViewById(R.id.btnPixabayDownload)
            val progress: ProgressBar = view.findViewById(R.id.progressPixabayItem)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_pixabay_media, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]

            Glide.with(holder.itemView)
                .load(item.thumbnailUrl)
                .placeholder(android.R.drawable.ic_menu_gallery)
                .error(android.R.drawable.ic_menu_gallery)
                .transition(DrawableTransitionOptions.withCrossFade(150))
                .into(holder.img)

            holder.iconVideo.visibility = if (item.mediaType == PixabayManager.MediaType.VIDEO) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { showPreview(item) }

            when (item.id) {
                in downloadingIds -> {
                    holder.progress.visibility = View.VISIBLE
                    holder.btnDownload.visibility = View.INVISIBLE
                }
                in downloadedIds -> {
                    holder.progress.visibility = View.GONE
                    holder.btnDownload.visibility = View.VISIBLE
                    holder.btnDownload.setImageResource(android.R.drawable.stat_sys_download_done)
                    holder.btnDownload.isEnabled = false
                    holder.btnDownload.setOnClickListener(null)
                }
                else -> {
                    holder.progress.visibility = View.GONE
                    holder.btnDownload.visibility = View.VISIBLE
                    holder.btnDownload.setImageResource(android.R.drawable.stat_sys_download)
                    holder.btnDownload.isEnabled = true
                    holder.btnDownload.setOnClickListener { downloadItem(item) }
                }
            }
        }
    }
}
