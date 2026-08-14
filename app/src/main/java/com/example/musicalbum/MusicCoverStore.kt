package com.example.musicalbum

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

// Nơi lưu duy nhất cho tên/ca sĩ/ảnh bìa tùy chỉnh của từng bài hát — dùng chung giữa
// MusicFragment (danh sách nhạc) và MusicPlayerActivity (màn phát nhạc, tính năng đồng
// bộ ảnh bìa từ mạng) để tránh 2 nơi tự đọc/ghi cùng một SharedPreferences theo 2 cách
// khác nhau rồi lệch pha.
object MusicCoverStore {
    private const val PREFS = "music_edit_prefs"

    fun getCoverUri(context: Context, songUri: Uri): Uri? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val value = prefs.getString(songUri.toString(), null) ?: return null
        return if (value.startsWith("/")) Uri.fromFile(File(value)) else Uri.parse(value)
    }

    fun getCustomTitle(context: Context, songUri: Uri): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("title_$songUri", null)

    fun getCustomArtist(context: Context, songUri: Uri): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("artist_$songUri", null)

    fun saveCustomTitleArtist(context: Context, songUri: Uri, title: String, artist: String) {
        val key = songUri.toString()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("title_$key", title)
            .putString("artist_$key", artist)
            .apply()
    }

    // sourceUri do người dùng chọn thủ công (thường là content://...) — copy vào bộ nhớ
    // trong của app để không phụ thuộc quyền truy cập tạm thời của content Uri gốc.
    fun saveCoverFromPickedUri(context: Context, songUri: Uri, sourceUri: Uri?) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val key = songUri.toString()
        prefs.edit().apply {
            val oldValue = prefs.getString(key, null)
            if (sourceUri == null) {
                oldValue?.let { deleteInternalCoverIfNeeded(it) }
                remove(key)
            } else {
                val persistedPath = copyToInternalStorage(context, sourceUri, songUri)
                if (persistedPath != null) {
                    if (oldValue != null && oldValue != persistedPath) deleteInternalCoverIfNeeded(oldValue)
                    putString(key, persistedPath)
                } else {
                    putString(key, sourceUri.toString())
                }
            }
        }.apply()
    }

    // Lưu bitmap tải về từ mạng (đồng bộ ảnh bìa) thẳng vào bộ nhớ trong — không cần
    // qua content Uri trung gian như đường dẫn chọn ảnh thủ công.
    fun saveCoverBitmap(context: Context, songUri: Uri, bitmap: Bitmap): Boolean {
        return try {
            val coversDir = File(context.filesDir, "music_covers")
            if (!coversDir.exists()) coversDir.mkdirs()
            val fileName = "${songUri.toString().hashCode()}_cover.jpg"
            val outFile = File(coversDir, fileName)
            FileOutputStream(outFile).use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out) }

            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val key = songUri.toString()
            val oldValue = prefs.getString(key, null)
            if (oldValue != null && oldValue != outFile.absolutePath) deleteInternalCoverIfNeeded(oldValue)
            prefs.edit().putString(key, outFile.absolutePath).apply()
            true
        } catch (_: Exception) {
            false
        }
    }

    fun decodeBitmapFromUri(context: Context, uri: Uri): Bitmap? {
        return try {
            when (uri.scheme) {
                "file" -> uri.path?.let { BitmapFactory.decodeFile(it) }
                else -> context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun copyToInternalStorage(context: Context, sourceUri: Uri, songUri: Uri): String? {
        return try {
            val coversDir = File(context.filesDir, "music_covers")
            if (!coversDir.exists()) coversDir.mkdirs()
            val fileName = "${songUri.toString().hashCode()}_cover.jpg"
            val outFile = File(coversDir, fileName)
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(outFile).use { output -> input.copyTo(output) }
            } ?: return null
            outFile.absolutePath
        } catch (_: Exception) {
            null
        }
    }

    private fun deleteInternalCoverIfNeeded(value: String) {
        if (!value.startsWith("/")) return
        runCatching {
            val file = File(value)
            if (file.exists()) file.delete()
        }
    }
}
