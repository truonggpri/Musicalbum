package com.example.musicalbum

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

// Duyệt/tải nhạc miễn phí bản quyền qua Jamendo API (miễn phí, chính thức, không cần
// scrape) — chỉ Jamendo trong số Free Music Archive/Incompetech có API công khai còn
// hoạt động. Client ID đọc từ local.properties (JAMENDO_CLIENT_ID=...) qua BuildConfig
// — KHÔNG hard-code trực tiếp ở đây vì repo này là public trên GitHub. Đăng ký key miễn
// phí tại devportal.jamendo.com → Create new app, rồi thêm dòng JAMENDO_CLIENT_ID vào
// file local.properties (file này đã có sẵn trong .gitignore).
object JamendoManager {

    private val CLIENT_ID = BuildConfig.JAMENDO_CLIENT_ID

    private const val BASE_URL = "https://api.jamendo.com/v3.0/tracks/"

    data class JamendoTrack(
        val id: String,
        val name: String,
        val artistName: String,
        val albumImage: String?,
        val streamUrl: String,
        val downloadUrl: String?,
        val downloadAllowed: Boolean,
        val durationSec: Int
    )

    fun isConfigured(): Boolean = CLIENT_ID.isNotBlank()

    // Thể loại phổ biến trên Jamendo — API không có endpoint liệt kê toàn bộ tag một
    // cách gọn gàng nên chọn sẵn một danh sách tiêu biểu để lướt khám phá.
    val genres = listOf(
        "pop", "rock", "electronic", "jazz", "classical", "hiphop",
        "chillout", "ambient", "acoustic", "lounge", "reggae", "metal"
    )

    fun search(query: String, limit: Int = 30): List<JamendoTrack> {
        val url = "$BASE_URL?client_id=$CLIENT_ID&format=json&limit=$limit" +
            "&include=musicinfo&audioformat=mp32&search=${URLEncoder.encode(query, "UTF-8")}"
        return fetchTracks(url)
    }

    fun byGenre(tag: String, limit: Int = 30): List<JamendoTrack> {
        val url = "$BASE_URL?client_id=$CLIENT_ID&format=json&limit=$limit" +
            "&include=musicinfo&audioformat=mp32&tags=${URLEncoder.encode(tag, "UTF-8")}&order=popularity_total"
        return fetchTracks(url)
    }

    fun popular(limit: Int = 30): List<JamendoTrack> {
        val url = "$BASE_URL?client_id=$CLIENT_ID&format=json&limit=$limit" +
            "&include=musicinfo&audioformat=mp32&order=popularity_month"
        return fetchTracks(url)
    }

    private fun fetchTracks(url: String): List<JamendoTrack> {
        if (!isConfigured()) return emptyList()
        return try {
            val body = httpGet(url) ?: return emptyList()
            val results = JSONObject(body).optJSONArray("results") ?: JSONArray()
            (0 until results.length()).mapNotNull { i ->
                val o = results.getJSONObject(i)
                val stream = o.optString("audio", "")
                if (stream.isBlank()) return@mapNotNull null
                JamendoTrack(
                    id = o.optString("id", ""),
                    name = o.optString("name", "Không tên"),
                    artistName = o.optString("artist_name", "Không rõ"),
                    albumImage = o.optString("album_image", "").ifBlank { null },
                    streamUrl = stream,
                    downloadUrl = o.optString("audiodownload", "").ifBlank { null },
                    downloadAllowed = o.optBoolean("audiodownload_allowed", false),
                    durationSec = o.optInt("duration", 0)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Tải file nhạc về và đăng ký vào MediaStore Nhạc — cùng cách DriveManager.importFile
    // dùng cho nhập nhạc từ Google Drive, để bài tải về xuất hiện ngay trong tab Nhạc.
    fun downloadToLibrary(context: Context, track: JamendoTrack): Boolean {
        val sourceUrl = track.downloadUrl?.takeIf { track.downloadAllowed } ?: return false
        val displayName = "${track.artistName} - ${track.name}.mp3"
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "audio/mpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/Musicalbum")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MUSIC), "Musicalbum")
                if (!dir.exists()) dir.mkdirs()
                put(MediaStore.MediaColumns.DATA, File(dir, displayName).absolutePath)
            }
        }

        val uri = context.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values) ?: return false
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(sourceUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 15000
                requestMethod = "GET"
            }
            if (conn.responseCode != 200) {
                context.contentResolver.delete(uri, null, null)
                return false
            }
            context.contentResolver.openOutputStream(uri)?.use { out ->
                conn.inputStream.use { it.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, done, null, null)
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            context.contentResolver.delete(uri, null, null)
            false
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 8000
                requestMethod = "GET"
            }
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
