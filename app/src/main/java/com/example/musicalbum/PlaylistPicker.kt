package com.example.musicalbum

import android.content.Context
import android.net.Uri
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog

// Hộp thoại "Thêm vào playlist" dùng chung cho MusicFragment (chọn nhiều bài) và
// MusicPlayerActivity (bài đang phát) — tránh viết trùng logic chọn/tạo playlist 2 lần.
object PlaylistPicker {

    fun show(context: Context, uris: List<Uri>, onChanged: () -> Unit = {}) {
        if (uris.isEmpty()) return
        val playlists = PlaylistManager.getAllPlaylists(context)
        val options = (playlists.map { it.name } + "➕ Tạo playlist mới").toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("Thêm vào playlist")
            .setItems(options) { _, which ->
                if (which == playlists.size) {
                    showCreateDialog(context, uris, onChanged)
                } else {
                    val playlist = playlists[which]
                    PlaylistManager.addSongs(context, playlist.id, uris)
                    Toast.makeText(context, "Đã thêm vào \"${playlist.name}\"", Toast.LENGTH_SHORT).show()
                    onChanged()
                }
            }
            .setNegativeButton("Hủy", null)
            .show()
    }

    fun showCreateDialog(context: Context, uris: List<Uri>, onChanged: () -> Unit = {}) {
        val et = EditText(context).apply {
            hint = "Tên playlist"
            setPadding(60, 40, 60, 40)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle("Playlist mới")
            .setView(et)
            .setPositiveButton("Tạo") { _, _ ->
                val name = et.text.toString().trim()
                if (name.isEmpty()) {
                    Toast.makeText(context, "Tên playlist không được trống", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val playlist = PlaylistManager.createPlaylist(context, name)
                if (uris.isNotEmpty()) {
                    PlaylistManager.addSongs(context, playlist.id, uris)
                }
                Toast.makeText(context, "Đã tạo playlist \"$name\"", Toast.LENGTH_SHORT).show()
                onChanged()
            }
            .setNegativeButton("Hủy", null)
            .create()
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        et.requestFocus()
    }
}
