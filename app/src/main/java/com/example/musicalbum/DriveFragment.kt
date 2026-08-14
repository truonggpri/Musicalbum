package com.example.musicalbum

import android.app.AlertDialog
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.common.api.ApiException
import com.google.api.services.drive.Drive
import java.io.IOException

// Màn hình Google Drive: đăng nhập, duyệt thư mục, chọn nhiều tệp để nhập vào thư
// viện (copy Drive -> MediaStore đúng bộ sưu tập theo mimeType), và nút "Sao lưu tất
// cả" để đẩy toàn bộ Ảnh/Video/Nhạc trên máy (chưa sao lưu trước đó) lên thư mục
// "Musicalbum Backup" trên Drive. Toàn bộ lời gọi Drive API chạy trên Thread{} riêng
// rồi post kết quả về main thread — cùng phong cách với các Fragment khác trong app
// (project không dùng coroutine).
class DriveFragment : Fragment() {

    private var drive: Drive? = null
    private var account: GoogleSignInAccount? = null

    // Token dùng để đính kèm header Authorization khi tải thumbnail (Glide) và khi
    // xem trước (DrivePreviewActivity) — làm mới mỗi lần vào thư mục, đủ dùng trong
    // suốt phiên duyệt (access token Google sống khoảng 1 giờ).
    private var accessToken: String? = null

    // Ngăn xếp thư mục đang duyệt — luôn có ít nhất 1 phần tử (thư mục gốc).
    private val folderStack = mutableListOf(DriveManager.ROOT_FOLDER_ID to "Thư mục gốc")

    private val entries = mutableListOf<DriveManager.DriveEntry>()
    private val selected = LinkedHashMap<String, DriveManager.DriveEntry>()

    private lateinit var adapter: DriveAdapter
    private lateinit var recyclerView: RecyclerView
    private lateinit var swipeRefresh: androidx.swiperefreshlayout.widget.SwipeRefreshLayout
    private lateinit var layoutSignedOut: View
    private lateinit var layoutSignedIn: View
    private lateinit var layoutEmpty: View
    private lateinit var tvEmptyMessage: TextView
    private lateinit var tvAccount: TextView
    private lateinit var tvFolder: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var btnSignOut: TextView
    private lateinit var btnBackupAll: TextView
    private lateinit var btnImportSelected: TextView
    private lateinit var btnClearSelection: TextView

    private val mainHandler = Handler(Looper.getMainLooper())

    private val signInLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val task = GoogleSignIn.getSignedInAccountFromIntent(result.data)
        try {
            val acc = task.getResult(ApiException::class.java)
            onSignedIn(acc)
        } catch (e: ApiException) {
            Toast.makeText(requireContext(), "Đăng nhập thất bại (mã ${e.statusCode})", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.fragment_drive, container, false)

        view.findViewById<ImageView>(R.id.btnDriveBack).setOnClickListener { onBackPressed() }
        view.findViewById<TextView>(R.id.btnDriveSignIn).setOnClickListener { startSignIn() }

        layoutSignedOut = view.findViewById(R.id.layoutSignedOut)
        layoutSignedIn = view.findViewById(R.id.layoutSignedIn)
        layoutEmpty = view.findViewById(R.id.layoutDriveEmpty)
        tvEmptyMessage = view.findViewById(R.id.tvDriveEmptyMessage)
        tvAccount = view.findViewById(R.id.tvDriveAccount)
        tvFolder = view.findViewById(R.id.tvDriveFolder)
        progressBar = view.findViewById(R.id.progressDrive)
        btnSignOut = view.findViewById(R.id.btnDriveSignOut)
        btnBackupAll = view.findViewById(R.id.btnDriveBackupAll)
        btnImportSelected = view.findViewById(R.id.btnDriveImportSelected)
        btnClearSelection = view.findViewById(R.id.btnDriveClearSelection)
        swipeRefresh = view.findViewById(R.id.swipeRefreshDrive)
        recyclerView = view.findViewById(R.id.rvDriveFiles)

        recyclerView.layoutManager = LinearLayoutManager(requireContext())
        adapter = DriveAdapter()
        recyclerView.adapter = adapter

        swipeRefresh.setColorSchemeResources(R.color.primary)
        swipeRefresh.setOnRefreshListener { loadCurrentFolder() }

        btnSignOut.setOnClickListener { signOut() }
        btnBackupAll.setOnClickListener { confirmBackupAll() }
        btnImportSelected.setOnClickListener { importSelected() }
        btnClearSelection.setOnClickListener { clearSelection() }

        val existing = DriveManager.getSignedInAccount(requireContext())
        if (existing != null) onSignedIn(existing) else showSignedOut()

        return view
    }

    private fun startSignIn() {
        signInLauncher.launch(DriveManager.getSignInClient(requireContext()).signInIntent)
    }

    private fun signOut() {
        DriveManager.signOut(requireContext()) {
            if (!isAdded) return@signOut
            drive = null
            account = null
            accessToken = null
            folderStack.clear()
            folderStack.add(DriveManager.ROOT_FOLDER_ID to "Thư mục gốc")
            entries.clear()
            selected.clear()
            adapter.notifyDataSetChanged()
            showSignedOut()
            Toast.makeText(requireContext(), "Đã đăng xuất Google Drive", Toast.LENGTH_SHORT).show()
        }
    }

    private fun onSignedIn(acc: GoogleSignInAccount) {
        account = acc
        drive = DriveManager.getDriveService(requireContext(), acc)
        tvAccount.text = acc.email ?: acc.displayName ?: "Đã đăng nhập"
        showSignedIn()
        loadCurrentFolder()
    }

    private fun showSignedOut() {
        layoutSignedOut.visibility = View.VISIBLE
        layoutSignedIn.visibility = View.GONE
        btnSignOut.visibility = View.GONE
    }

    private fun showSignedIn() {
        layoutSignedOut.visibility = View.GONE
        layoutSignedIn.visibility = View.VISIBLE
        btnSignOut.visibility = View.VISIBLE
    }

    private fun onBackPressed() {
        when {
            selected.isNotEmpty() -> clearSelection()
            folderStack.size > 1 -> {
                folderStack.removeAt(folderStack.size - 1)
                loadCurrentFolder()
            }
            else -> parentFragmentManager.popBackStack()
        }
    }

    private fun loadCurrentFolder() {
        val d = drive ?: return
        val acc = account ?: return
        val (folderId, folderName) = folderStack.last()
        tvFolder.text = "📁 $folderName"
        selected.clear()
        updateActionBar()
        progressBar.visibility = View.VISIBLE
        layoutEmpty.visibility = View.GONE
        Thread {
            val loaded = try {
                DriveManager.listChildren(d, folderId)
            } catch (e: Exception) {
                e.printStackTrace()
                null
            }
            // Làm mới token cùng lúc — dùng để tải thumbnail/preview có xác thực.
            // Không chặn việc hiện danh sách nếu bước này lỗi, chỉ là ảnh sẽ hiện
            // icon chung thay vì thumbnail thật.
            val token = try {
                DriveManager.getAccessToken(requireContext().applicationContext, acc)
            } catch (e: Exception) {
                null
            }
            mainHandler.post {
                if (!isAdded) return@post
                accessToken = token
                swipeRefresh.isRefreshing = false
                progressBar.visibility = View.GONE
                if (loaded == null) {
                    Toast.makeText(requireContext(), "Không thể tải danh sách từ Drive. Kiểm tra kết nối mạng.", Toast.LENGTH_SHORT).show()
                    return@post
                }
                entries.clear()
                entries.addAll(loaded)
                adapter.notifyDataSetChanged()
                layoutEmpty.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
                tvEmptyMessage.text = "Thư mục trống"
            }
        }.start()
    }

    private fun openPreview(entry: DriveManager.DriveEntry) {
        val intent = Intent(requireContext(), DrivePreviewActivity::class.java).apply {
            putExtra(DrivePreviewActivity.EXTRA_FILE_ID, entry.id)
            putExtra(DrivePreviewActivity.EXTRA_FILE_NAME, entry.name)
            putExtra(DrivePreviewActivity.EXTRA_MIME_TYPE, entry.mimeType)
        }
        startActivity(intent)
    }

    private fun openFolder(entry: DriveManager.DriveEntry) {
        folderStack.add(entry.id to entry.name)
        loadCurrentFolder()
    }

    private fun toggleSelect(entry: DriveManager.DriveEntry) {
        if (selected.containsKey(entry.id)) selected.remove(entry.id) else selected[entry.id] = entry
        updateActionBar()
        adapter.notifyDataSetChanged()
    }

    private fun clearSelection() {
        if (selected.isEmpty()) return
        selected.clear()
        updateActionBar()
        adapter.notifyDataSetChanged()
    }

    private fun updateActionBar() {
        val count = selected.size
        btnImportSelected.visibility = if (count > 0) View.VISIBLE else View.GONE
        btnImportSelected.text = " Nhập $count tệp"
        btnClearSelection.visibility = if (count > 0) View.VISIBLE else View.GONE
    }

    private fun importSelected() {
        val d = drive ?: return
        val toImport = selected.values.toList()
        if (toImport.isEmpty()) return
        val dialog = progressDialog("Đang nhập tệp...")
        Thread {
            var success = 0
            toImport.forEach { entry ->
                if (DriveManager.importFile(requireContext(), d, entry)) success++
            }
            val finalSuccess = success
            mainHandler.post {
                dialog.dismiss()
                if (!isAdded) return@post
                Toast.makeText(
                    requireContext(),
                    "Đã nhập $finalSuccess/${toImport.size} tệp vào thư viện",
                    Toast.LENGTH_LONG
                ).show()
                clearSelection()
            }
        }.start()
    }

    private fun confirmBackupAll() {
        val d = drive ?: return
        AlertDialog.Builder(requireContext())
            .setTitle("Sao lưu lên Drive")
            .setMessage("Sao lưu toàn bộ Ảnh, Video và Nhạc chưa được sao lưu lên thư mục \"Musicalbum Backup\" trên Drive của bạn?")
            .setPositiveButton("Sao lưu") { _, _ -> backupAll(d) }
            .setNegativeButton("Hủy", null)
            .show()
    }

    private fun backupAll(d: Drive) {
        val context = requireContext().applicationContext
        val progressView = TextView(requireContext()).apply {
            setPadding(60, 40, 60, 40)
            text = "Đang chuẩn bị..."
        }
        val dialog = AlertDialog.Builder(requireContext())
            .setTitle("Đang sao lưu")
            .setView(progressView)
            .setCancelable(false)
            .show()

        Thread {
            val toBackup = collectLocalMediaForBackup(context)
            if (toBackup.isEmpty()) {
                mainHandler.post {
                    dialog.dismiss()
                    if (isAdded) Toast.makeText(requireContext(), "Không có tệp mới cần sao lưu", Toast.LENGTH_SHORT).show()
                }
                return@Thread
            }
            val folderId = try {
                DriveManager.ensureBackupFolder(d)
            } catch (e: Exception) {
                e.printStackTrace()
                mainHandler.post {
                    dialog.dismiss()
                    if (isAdded) Toast.makeText(requireContext(), "Lỗi tạo thư mục sao lưu trên Drive", Toast.LENGTH_SHORT).show()
                }
                return@Thread
            }
            var success = 0
            toBackup.forEachIndexed { index, item ->
                mainHandler.post { progressView.text = "Đang sao lưu ${index + 1}/${toBackup.size}\n${item.name}" }
                val ok = DriveManager.uploadFile(
                    d, folderId,
                    { context.contentResolver.openInputStream(item.uri) ?: throw IOException("Không mở được tệp") },
                    item.name, item.mimeType
                )
                if (ok) {
                    success++
                    DriveManager.markBackedUp(context, item.uri)
                }
            }
            val finalSuccess = success
            mainHandler.post {
                dialog.dismiss()
                if (isAdded) {
                    Toast.makeText(
                        requireContext(),
                        "Đã sao lưu $finalSuccess/${toBackup.size} tệp lên Drive",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private data class LocalMediaItem(val uri: Uri, val name: String, val mimeType: String)

    private fun collectLocalMediaForBackup(context: Context): List<LocalMediaItem> {
        val result = mutableListOf<LocalMediaItem>()
        val trashed = TrashManager.trashedUriSet(context)
        val sources = listOf(
            Triple(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE),
            Triple(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.MIME_TYPE),
            Triple(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.MIME_TYPE)
        )
        sources.forEach { (collection, nameCol, mimeCol) ->
            val selection = if (collection == MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
                "${MediaStore.Audio.Media.IS_MUSIC} != 0" else null
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, nameCol, mimeCol),
                selection, null, null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameIdx = cursor.getColumnIndexOrThrow(nameCol)
                val mimeIdx = cursor.getColumnIndexOrThrow(mimeCol)
                while (cursor.moveToNext()) {
                    val uri = ContentUris.withAppendedId(collection, cursor.getLong(idIdx))
                    if (uri.toString() in trashed) continue
                    if (DriveManager.isBackedUp(context, uri)) continue
                    result.add(
                        LocalMediaItem(
                            uri,
                            cursor.getString(nameIdx) ?: "file",
                            cursor.getString(mimeIdx) ?: "application/octet-stream"
                        )
                    )
                }
            }
        }
        return result
    }

    private fun progressDialog(title: String): AlertDialog {
        val bar = ProgressBar(requireContext()).apply { setPadding(60, 60, 60, 60) }
        return AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setView(bar)
            .setCancelable(false)
            .show()
    }

    private inner class DriveAdapter : RecyclerView.Adapter<DriveAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.imgDriveIcon)
            val name: TextView = view.findViewById(R.id.tvDriveName)
            val meta: TextView = view.findViewById(R.id.tvDriveMeta)
            val checkbox: CheckBox = view.findViewById(R.id.cbDriveSelect)
            val chevron: ImageView = view.findViewById(R.id.imgDriveChevron)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_drive_file, parent, false))

        override fun getItemCount() = entries.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val entry = entries[position]
            holder.name.text = entry.name
            if (entry.isFolder) {
                holder.icon.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(holder.itemView.context, R.color.text_secondary)
                )
                holder.icon.setImageResource(R.drawable.ic_folder)
                holder.meta.text = "Thư mục"
                holder.checkbox.visibility = View.GONE
                holder.chevron.visibility = View.VISIBLE
            } else {
                bindFileIcon(holder, entry)
                holder.meta.text = Formatter.formatShortFileSize(holder.itemView.context, entry.size)
                holder.checkbox.visibility = if (selected.isNotEmpty()) View.VISIBLE else View.GONE
                holder.checkbox.isChecked = selected.containsKey(entry.id)
                holder.chevron.visibility = View.GONE
            }

            holder.itemView.setOnClickListener {
                when {
                    entry.isFolder -> openFolder(entry)
                    selected.isNotEmpty() -> toggleSelect(entry)
                    else -> openPreview(entry)
                }
            }
            holder.itemView.setOnLongClickListener {
                if (!entry.isFolder) {
                    holder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    toggleSelect(entry)
                }
                true
            }
        }

        // Ảnh/video có thumbnailLink từ Drive thì tải qua Glide kèm header
        // Authorization (thumbnailLink là URL riêng tư, không có token sẽ nhận
        // 401/403); còn lại (chưa có thumbnail, hoặc nhạc) dùng icon chung theo loại.
        private fun bindFileIcon(holder: VH, entry: DriveManager.DriveEntry) {
            val token = accessToken
            val thumbLink = entry.thumbnailLink
            val isImageOrVideo = entry.mimeType.startsWith("image/") || entry.mimeType.startsWith("video/")
            if (isImageOrVideo && thumbLink != null && token != null) {
                holder.icon.imageTintList = null
                val glideUrl = GlideUrl(
                    thumbLink,
                    LazyHeaders.Builder().addHeader("Authorization", "Bearer $token").build()
                )
                Glide.with(holder.itemView)
                    .load(glideUrl)
                    .placeholder(fallbackIconRes(entry))
                    .error(fallbackIconRes(entry))
                    .centerCrop()
                    .transition(DrawableTransitionOptions.withCrossFade(200))
                    .into(holder.icon)
            } else {
                holder.icon.imageTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(holder.itemView.context, R.color.text_secondary)
                )
                holder.icon.setImageResource(fallbackIconRes(entry))
            }
        }

        private fun fallbackIconRes(entry: DriveManager.DriveEntry): Int = when {
            entry.mimeType.startsWith("image/") -> android.R.drawable.ic_menu_gallery
            entry.mimeType.startsWith("video/") -> android.R.drawable.ic_media_play
            else -> R.drawable.ic_music_note
        }
    }
}
