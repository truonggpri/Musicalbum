package com.example.musicalbum

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.TextView
import androidx.fragment.app.FragmentActivity
import java.io.IOException

// Logic sao lưu dùng chung cho nút "Sao lưu" ở thanh chọn nhiều của Ảnh/Video/Nhạc
// và nút "Sao lưu tất cả" trong DriveFragment — tránh viết lại luồng xin đăng nhập +
// tạo thư mục + upload + tiến trình 3 lần ở 3 Fragment khác nhau.
object DriveBackupHelper {

    fun backupUris(activity: FragmentActivity, uris: List<Uri>, onDone: (successCount: Int) -> Unit) {
        if (uris.isEmpty()) return
        val account = DriveManager.getSignedInAccount(activity)
        if (account == null) {
            AlertDialog.Builder(activity)
                .setTitle("Chưa kết nối Google Drive")
                .setMessage("Bạn cần đăng nhập Google Drive trước khi sao lưu. Mở màn hình Google Drive để đăng nhập?")
                .setPositiveButton("Mở") { _, _ -> (activity as? MainActivity)?.openDrive() }
                .setNegativeButton("Hủy", null)
                .show()
            return
        }

        val context = activity.applicationContext
        val drive = DriveManager.getDriveService(activity, account)
        val progressView = TextView(activity).apply {
            setPadding(60, 40, 60, 40)
            text = "Đang chuẩn bị..."
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("Đang sao lưu")
            .setView(progressView)
            .setCancelable(false)
            .show()
        val handler = Handler(Looper.getMainLooper())

        Thread {
            var success = 0
            try {
                val folderId = DriveManager.ensureBackupFolder(drive)
                uris.forEachIndexed { index, uri ->
                    handler.post { progressView.text = "Đang sao lưu ${index + 1}/${uris.size}" }
                    val (name, mime) = queryNameAndMime(context, uri)
                    val ok = DriveManager.uploadFile(
                        drive, folderId,
                        { context.contentResolver.openInputStream(uri) ?: throw IOException("Không mở được tệp") },
                        name, mime
                    )
                    if (ok) {
                        success++
                        DriveManager.markBackedUp(context, uri)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
            val finalSuccess = success
            handler.post {
                dialog.dismiss()
                onDone(finalSuccess)
            }
        }.start()
    }

    private fun queryNameAndMime(context: Context, uri: Uri): Pair<String, String> {
        var name = "file"
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        context.contentResolver.query(
            uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null
        )?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0) ?: name
        }
        return name to mime
    }
}
