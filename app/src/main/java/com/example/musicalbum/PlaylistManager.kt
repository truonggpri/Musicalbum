package com.example.musicalbum

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

// Cùng phong cách với FavoritesManager: lưu thẳng qua SharedPreferences, không dùng
// database — dữ liệu (vài chục playlist, mỗi playlist vài trăm bài) nhỏ đến mức
// đọc/ghi cả khối JSON mỗi lần sửa là đủ nhanh, không cần thêm Room vào project.
object PlaylistManager {

    private const val PREF_NAME = "playlists"
    private const val KEY_PLAYLISTS = "playlists_json"

    data class Playlist(
        val id: String,
        var name: String,
        val songUris: MutableList<String>
    )

    private fun getPrefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getAllPlaylists(context: Context): List<Playlist> {
        val json = getPrefs(context).getString(KEY_PLAYLISTS, null) ?: return emptyList()
        return try {
            parsePlaylists(json)
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun getPlaylist(context: Context, id: String): Playlist? =
        getAllPlaylists(context).firstOrNull { it.id == id }

    fun createPlaylist(context: Context, name: String): Playlist {
        val playlists = getAllPlaylists(context).toMutableList()
        val playlist = Playlist(UUID.randomUUID().toString(), name, mutableListOf())
        playlists.add(playlist)
        savePlaylists(context, playlists)
        return playlist
    }

    fun renamePlaylist(context: Context, id: String, newName: String) {
        val playlists = getAllPlaylists(context).toMutableList()
        val index = playlists.indexOfFirst { it.id == id }
        if (index == -1) return
        playlists[index].name = newName
        savePlaylists(context, playlists)
    }

    fun deletePlaylist(context: Context, id: String) {
        val playlists = getAllPlaylists(context).filterNot { it.id == id }
        savePlaylists(context, playlists)
    }

    // Bỏ qua bài đã có sẵn trong playlist thay vì thêm trùng.
    fun addSongs(context: Context, id: String, uris: List<Uri>) {
        val playlists = getAllPlaylists(context).toMutableList()
        val index = playlists.indexOfFirst { it.id == id }
        if (index == -1) return
        val songUris = playlists[index].songUris
        uris.forEach { uri ->
            val uriStr = uri.toString()
            if (!songUris.contains(uriStr)) songUris.add(uriStr)
        }
        savePlaylists(context, playlists)
    }

    fun removeSong(context: Context, id: String, uri: Uri) {
        val playlists = getAllPlaylists(context).toMutableList()
        val index = playlists.indexOfFirst { it.id == id }
        if (index == -1) return
        playlists[index].songUris.remove(uri.toString())
        savePlaylists(context, playlists)
    }

    fun reorderSongs(context: Context, id: String, newOrderedUris: List<String>) {
        val playlists = getAllPlaylists(context).toMutableList()
        val index = playlists.indexOfFirst { it.id == id }
        if (index == -1) return
        playlists[index] = playlists[index].copy(songUris = newOrderedUris.toMutableList())
        savePlaylists(context, playlists)
    }

    private fun parsePlaylists(json: String): List<Playlist> {
        val array = JSONArray(json)
        val result = mutableListOf<Playlist>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val songsArray = obj.getJSONArray("songs")
            val songs = mutableListOf<String>()
            for (j in 0 until songsArray.length()) {
                songs.add(songsArray.getString(j))
            }
            result.add(Playlist(obj.getString("id"), obj.getString("name"), songs))
        }
        return result
    }

    private fun savePlaylists(context: Context, playlists: List<Playlist>) {
        val array = JSONArray()
        playlists.forEach { playlist ->
            val obj = JSONObject()
            obj.put("id", playlist.id)
            obj.put("name", playlist.name)
            obj.put("songs", JSONArray(playlist.songUris))
            array.put(obj)
        }
        getPrefs(context).edit().putString(KEY_PLAYLISTS, array.toString()).apply()
    }
}
