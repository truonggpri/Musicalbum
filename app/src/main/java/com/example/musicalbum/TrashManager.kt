package com.example.musicalbum

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

// Cùng phong cách với FavoritesManager/PlaylistManager: SharedPreferences + JSON, không
// cần database cho lượng dữ liệu nhỏ này. Đây là nguồn dữ liệu "sự thật" duy nhất cho
// UI của app — kể cả trên Android 11+ nơi MediaStore.createTrashRequest() đã đánh dấu
// IS_TRASHED thật ở tầng OS, app vẫn cần tự lưu thời điểm xóa để tính "còn N ngày"
// (OS không lộ ra cột trashed-timestamp qua API công khai).
object TrashManager {

    private const val PREF_NAME = "trash"
    private const val KEY_TRASH = "trash_json"
    const val RETENTION_DAYS = 30

    enum class Kind { IMAGE, VIDEO, MUSIC }

    data class TrashedItem(val uri: String, val kind: Kind, val trashedAtMillis: Long)

    private fun getPrefs(context: Context) =
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    fun getAll(context: Context): List<TrashedItem> {
        val json = getPrefs(context).getString(KEY_TRASH, null) ?: return emptyList()
        return try {
            parseTrash(json)
        } catch (_: Exception) {
            emptyList()
        }
    }

    // Dùng để lọc nhanh danh sách ảnh/video/nhạc ở các màn khác — item nào nằm trong
    // tập này thì coi như "không tồn tại" cho tới khi được khôi phục.
    fun trashedUriSet(context: Context): Set<String> =
        getAll(context).mapTo(mutableSetOf()) { it.uri }

    fun trash(context: Context, uris: List<Uri>, kind: Kind) {
        val items = getAll(context).toMutableList()
        val now = System.currentTimeMillis()
        uris.forEach { uri ->
            val uriStr = uri.toString()
            if (items.none { it.uri == uriStr }) {
                items.add(TrashedItem(uriStr, kind, now))
            }
        }
        saveTrash(context, items)

        // Bỏ khỏi Yêu thích ngay lúc này — không dựa vào việc màn Yêu thích tự tải
        // lại đúng lúc (chỉ chạy ở onResume của tab đó) để tránh mục đã xóa vẫn còn
        // hiện ở Yêu thích cho tới lần sau mới vô tình vuốt qua tab đó. Đánh đổi:
        // khôi phục từ thùng rác sẽ không tự thêm lại vào Yêu thích — phải bấm tim lại.
        when (kind) {
            Kind.IMAGE -> FavoritesManager.removeImages(context, uris)
            Kind.VIDEO -> FavoritesManager.removeVideos(context, uris)
            Kind.MUSIC -> FavoritesManager.removeMusic(context, uris)
        }
    }

    // Khôi phục về danh sách bình thường — chỉ bỏ khỏi sổ sách, không đụng gì tới file.
    fun restore(context: Context, uris: List<Uri>) = untrack(context, uris)

    // Sau khi đã xóa vĩnh viễn thật sự khỏi thiết bị — cũng chỉ là bỏ khỏi sổ sách,
    // tách tên riêng để chỗ gọi thể hiện đúng ý định.
    fun removeEntries(context: Context, uris: List<Uri>) = untrack(context, uris)

    private fun untrack(context: Context, uris: List<Uri>) {
        val uriStrings = uris.map { it.toString() }.toSet()
        val items = getAll(context).filterNot { it.uri in uriStrings }
        saveTrash(context, items)
    }

    fun daysRemaining(item: TrashedItem): Int {
        val elapsedDays = (System.currentTimeMillis() - item.trashedAtMillis) / (24L * 60 * 60 * 1000)
        return (RETENTION_DAYS - elapsedDays).toInt().coerceAtLeast(0)
    }

    private fun parseTrash(json: String): List<TrashedItem> {
        val array = JSONArray(json)
        val result = mutableListOf<TrashedItem>()
        for (i in 0 until array.length()) {
            val obj = array.getJSONObject(i)
            val kind = try {
                Kind.valueOf(obj.getString("kind"))
            } catch (_: Exception) {
                Kind.IMAGE
            }
            result.add(TrashedItem(obj.getString("uri"), kind, obj.getLong("trashedAt")))
        }
        return result
    }

    private fun saveTrash(context: Context, items: List<TrashedItem>) {
        val array = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
            obj.put("uri", item.uri)
            obj.put("kind", item.kind.name)
            obj.put("trashedAt", item.trashedAtMillis)
            array.put(obj)
        }
        getPrefs(context).edit().putString(KEY_TRASH, array.toString()).apply()
    }
}
