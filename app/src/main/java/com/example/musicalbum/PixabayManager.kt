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

// Duyệt/tải ảnh và video miễn phí bản quyền qua Pixabay API chính thức (chỉ có 2 mảng
// Images và Videos — Pixabay không có API Music, xem JamendoManager.kt cho nhạc).
// Lưu ý: Pixabay dùng 2 API key RIÊNG BIỆT cho Images và Videos (khác Jamendo chỉ cần
// 1 client_id chung). Cả 2 key đọc từ local.properties qua BuildConfig — KHÔNG hard-code
// trực tiếp ở đây vì repo này là public trên GitHub. Đăng ký key miễn phí tại
// pixabay.com/api/docs (mục Images/Videos), rồi thêm PIXABAY_API_KEY_IMAGE và
// PIXABAY_API_KEY_VIDEO vào local.properties (file này đã có sẵn trong .gitignore).
object PixabayManager {

    private val API_KEY_IMAGE = BuildConfig.PIXABAY_API_KEY_IMAGE
    private val API_KEY_VIDEO = BuildConfig.PIXABAY_API_KEY_VIDEO

    private const val IMAGE_URL = "https://pixabay.com/api/"
    private const val VIDEO_URL = "https://pixabay.com/api/videos/"

    enum class MediaType { IMAGE, VIDEO }

    data class PixabayItem(
        val id: String,
        val mediaType: MediaType,
        val thumbnailUrl: String,
        val previewUrl: String,      // dùng để xem trước cỡ vừa
        val downloadUrl: String,     // dùng để tải về bản đầy đủ
        val user: String,
        val width: Int,
        val height: Int,
        val durationSec: Int = 0
    )

    fun isImageConfigured(): Boolean = API_KEY_IMAGE.isNotBlank()
    fun isVideoConfigured(): Boolean = API_KEY_VIDEO.isNotBlank()
    fun isConfigured(type: MediaType): Boolean =
        if (type == MediaType.IMAGE) isImageConfigured() else isVideoConfigured()

    fun search(type: MediaType, query: String, page: Int = 1): List<PixabayItem> =
        if (type == MediaType.IMAGE) searchImages(query, page) else searchVideos(query, page)

    fun searchImages(query: String, page: Int = 1): List<PixabayItem> {
        if (!isImageConfigured()) return emptyList()
        val q = if (query.isBlank()) "" else "&q=${URLEncoder.encode(query, "UTF-8")}"
        val url = "$IMAGE_URL?key=$API_KEY_IMAGE&image_type=photo&safesearch=true&per_page=30&page=$page$q"
        return try {
            val body = httpGet(url) ?: return emptyList()
            val hits = JSONObject(body).optJSONArray("hits") ?: JSONArray()
            (0 until hits.length()).map { i ->
                val o = hits.getJSONObject(i)
                PixabayItem(
                    id = o.optString("id", ""),
                    mediaType = MediaType.IMAGE,
                    thumbnailUrl = o.optString("previewURL", ""),
                    previewUrl = o.optString("webformatURL", ""),
                    downloadUrl = o.optString("largeImageURL", o.optString("webformatURL", "")),
                    user = o.optString("user", "Không rõ"),
                    width = o.optInt("imageWidth", 0),
                    height = o.optInt("imageHeight", 0)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun searchVideos(query: String, page: Int = 1): List<PixabayItem> {
        if (!isVideoConfigured()) return emptyList()
        val q = if (query.isBlank()) "" else "&q=${URLEncoder.encode(query, "UTF-8")}"
        val url = "$VIDEO_URL?key=$API_KEY_VIDEO&safesearch=true&per_page=30&page=$page$q"
        return try {
            val body = httpGet(url) ?: return emptyList()
            val hits = JSONObject(body).optJSONArray("hits") ?: JSONArray()
            (0 until hits.length()).mapNotNull { i ->
                val o = hits.getJSONObject(i)
                val videos = o.optJSONObject("videos") ?: return@mapNotNull null
                // Ưu tiên bản "medium" cho xem trước/tải về — cân bằng giữa dung lượng
                // và chất lượng, "large" không phải video nào cũng có.
                val chosen = videos.optJSONObject("medium")
                    ?: videos.optJSONObject("small")
                    ?: videos.optJSONObject("large")
                    ?: videos.optJSONObject("tiny")
                    ?: return@mapNotNull null
                val videoUrl = chosen.optString("url", "")
                if (videoUrl.isBlank()) return@mapNotNull null
                // Mỗi cỡ video trong "videos" đều có sẵn field "thumbnail" riêng — dùng
                // trực tiếp field này thay vì đoán URL qua picture_id (không đáng tin cậy
                // vì Pixabay không tài liệu hóa quy ước đó).
                val thumb = chosen.optString("thumbnail", "")
                    .ifBlank { videos.optJSONObject("large")?.optString("thumbnail", "") ?: "" }
                    .ifBlank { videos.optJSONObject("tiny")?.optString("thumbnail", "") ?: "" }
                PixabayItem(
                    id = o.optString("id", ""),
                    mediaType = MediaType.VIDEO,
                    thumbnailUrl = thumb,
                    previewUrl = videoUrl,
                    downloadUrl = videoUrl,
                    user = o.optString("user", "Không rõ"),
                    width = chosen.optInt("width", 0),
                    height = chosen.optInt("height", 0),
                    durationSec = o.optInt("duration", 0)
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Tải về và đăng ký vào MediaStore Ảnh/Video — cùng cách DriveManager.importFile và
    // JamendoManager.downloadToLibrary dùng, để tệp tải về xuất hiện ngay trong tab
    // tương ứng của app.
    fun downloadToLibrary(context: Context, item: PixabayItem): Boolean {
        val isImage = item.mediaType == MediaType.IMAGE
        val collection = if (isImage) MediaStore.Images.Media.EXTERNAL_CONTENT_URI else MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val relDir = if (isImage) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES
        val ext = if (isImage) "jpg" else "mp4"
        val mime = if (isImage) "image/jpeg" else "video/mp4"
        val displayName = "pixabay_${item.id}.$ext"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$relDir/Musicalbum")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(relDir), "Musicalbum")
                if (!dir.exists()) dir.mkdirs()
                put(MediaStore.MediaColumns.DATA, File(dir, displayName).absolutePath)
            }
        }

        val uri = context.contentResolver.insert(collection, values) ?: return false
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(item.downloadUrl).openConnection() as HttpURLConnection).apply {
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
