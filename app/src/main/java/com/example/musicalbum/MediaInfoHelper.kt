package com.example.musicalbum

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.text.format.Formatter
import androidx.appcompat.app.AlertDialog
import java.text.SimpleDateFormat
import java.util.*

object MediaInfoHelper {

    fun showFileInfo(context: Context, uri: Uri, isVideo: Boolean) {
        val projection = if (isVideo) {
            arrayOf(
                MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.SIZE,
                MediaStore.Video.Media.DATE_ADDED,
                MediaStore.Video.Media.MIME_TYPE,
                MediaStore.Video.Media.WIDTH,
                MediaStore.Video.Media.HEIGHT,
                MediaStore.Video.Media.DURATION
            )
        } else {
            arrayOf(
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.WIDTH,
                MediaStore.Images.Media.HEIGHT
            )
        }

        val info = StringBuilder()
        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME))
                val size = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE))
                val dateAdded = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED))
                val mime = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE))
                val width = cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH))
                val height = cursor.getInt(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT))

                val dateStr = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                    .format(Date(dateAdded * 1000))

                info.append("Tên: $name\n")
                info.append("Dung lượng: ${Formatter.formatShortFileSize(context, size)}\n")
                if (width > 0 && height > 0) {
                    info.append("Kích thước: ${width}x${height}\n")
                }
                if (isVideo) {
                    val durationMs = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION))
                    info.append("Thời lượng: ${formatDuration(durationMs)}\n")
                }
                info.append("Định dạng: ${mime ?: "Không rõ"}\n")
                info.append("Ngày thêm: $dateStr")
            }
        }

        if (info.isEmpty()) {
            info.append("Không thể đọc thông tin tệp.")
        }

        AlertDialog.Builder(context)
            .setTitle("Chi tiết tệp")
            .setMessage(info.toString())
            .setPositiveButton("Đóng", null)
            .show()
    }

    // Nhạc dùng bộ cột MediaStore.Audio riêng (không có WIDTH/HEIGHT như ảnh/video, có
    // ALBUM/DURATION). displayTitle/displayArtist là tên đang hiển thị trong app (có thể
    // đã được người dùng đổi tên tùy chỉnh cục bộ) — hiện ra đây để khớp với những gì họ
    // thấy trong danh sách, thay vì chỉ hiện thẻ ID3 gốc trong file.
    fun showAudioFileInfo(context: Context, uri: Uri, displayTitle: String, displayArtist: String) {
        val projection = arrayOf(
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.MIME_TYPE,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.ALBUM
        )

        val info = StringBuilder()
        info.append("Tên bài hát: $displayTitle\n")
        info.append("Ca sĩ: $displayArtist\n")

        context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val name = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME))
                val size = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE))
                val dateAdded = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED))
                val mime = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE))
                val duration = cursor.getLong(cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION))
                val album = cursor.getString(cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM))

                val dateStr = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
                    .format(Date(dateAdded * 1000))

                if (!album.isNullOrBlank()) info.append("Album: $album\n")
                info.append("Tên tệp: $name\n")
                info.append("Dung lượng: ${Formatter.formatShortFileSize(context, size)}\n")
                info.append("Thời lượng: ${formatDuration(duration)}\n")
                info.append("Định dạng: ${mime ?: "Không rõ"}\n")
                info.append("Ngày thêm: $dateStr")
            } else {
                info.append("Không thể đọc thêm thông tin tệp.")
            }
        }

        AlertDialog.Builder(context)
            .setTitle("Chi tiết bài hát")
            .setMessage(info.toString())
            .setPositiveButton("Đóng", null)
            .show()
    }

    private fun formatDuration(ms: Long): String {
        val totalSeconds = ms / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }
}
