package com.example.musicalbum

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInAccount
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.Scope
import com.google.api.client.googleapis.extensions.android.gms.auth.GoogleAccountCredential
import com.google.api.client.http.InputStreamContent
import com.google.api.client.http.javanet.NetHttpTransport
import com.google.api.client.json.gson.GsonFactory
import com.google.api.services.drive.Drive
import com.google.api.services.drive.DriveScopes
import com.google.api.services.drive.model.File as DriveFile
import java.io.File

// Toàn bộ phần "nói chuyện" với Google Drive (đăng nhập, liệt kê, tải xuống để nhập
// vào thư viện, tải lên để sao lưu) gom vào một chỗ — DriveFragment và các màn hình
// Ảnh/Video/Nhạc (nút "Sao lưu") đều gọi lại các hàm ở đây thay vì tự viết riêng.
object DriveManager {

    private const val BACKUP_FOLDER_NAME = "Musicalbum Backup"
    private const val PREFS = "drive_backup_state"
    private const val KEY_BACKED_UP = "backed_up_uris"
    private const val FOLDER_MIME = "application/vnd.google-apps.folder"
    const val ROOT_FOLDER_ID = "root"

    data class DriveEntry(
        val id: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val isFolder: Boolean,
        val thumbnailLink: String? = null
    )

    private fun requiredScopes() = arrayOf(
        Scope(DriveScopes.DRIVE_READONLY),
        Scope(DriveScopes.DRIVE_FILE)
    )

    fun getSignInClient(context: Context): GoogleSignInClient {
        val options = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestEmail()
            .requestScopes(Scope(DriveScopes.DRIVE_READONLY), Scope(DriveScopes.DRIVE_FILE))
            .build()
        return GoogleSignIn.getClient(context, options)
    }

    // Chỉ coi là "đã đăng nhập" khi tài khoản còn giữ đủ quyền Drive đã xin — nếu
    // người dùng thu hồi quyền trong Cài đặt Google, phải bắt đăng nhập lại chứ
    // không được âm thầm gọi API và nhận lỗi 403 khó hiểu.
    fun getSignedInAccount(context: Context): GoogleSignInAccount? {
        val account = GoogleSignIn.getLastSignedInAccount(context) ?: return null
        return if (GoogleSignIn.hasPermissions(account, *requiredScopes())) account else null
    }

    fun signOut(context: Context, onDone: () -> Unit) {
        getSignInClient(context).signOut().addOnCompleteListener { onDone() }
    }

    fun getDriveService(context: Context, account: GoogleSignInAccount): Drive {
        val credential = GoogleAccountCredential.usingOAuth2(
            context, requiredScopes().map { it.scopeUri }
        )
        credential.selectedAccount = account.account
        return Drive.Builder(NetHttpTransport(), GsonFactory.getDefaultInstance(), credential)
            .setApplicationName("Musicalbum")
            .build()
    }

    // thumbnailLink và link tải trực tiếp đều là URL riêng tư — Glide/ExoPlayer cần
    // đính kèm access token này vào header Authorization thì mới tải được, nếu
    // không sẽ nhận lỗi 401/403. Đây là lời gọi mạng (đồng bộ) — luôn gọi trên
    // background thread, KHÔNG gọi trực tiếp trong lúc bind RecyclerView.
    fun getAccessToken(context: Context, account: GoogleSignInAccount): String? {
        return try {
            val credential = GoogleAccountCredential.usingOAuth2(context, requiredScopes().map { it.scopeUri })
            credential.selectedAccount = account.account
            credential.token
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun directDownloadUrl(fileId: String): String =
        "https://www.googleapis.com/drive/v3/files/$fileId?alt=media"

    // Gọi trên background thread — đây là lời gọi mạng đồng bộ (blocking), giống
    // cách các Fragment khác trong app tự mở Thread{} cho MediaStore thay vì dùng
    // coroutine (project này không có thư viện coroutines).
    fun listChildren(drive: Drive, folderId: String): List<DriveEntry> {
        val result = mutableListOf<DriveEntry>()
        var pageToken: String? = null
        val mimeFilter = "(mimeType contains 'image/' or mimeType contains 'video/' " +
                "or mimeType contains 'audio/' or mimeType = '$FOLDER_MIME')"
        do {
            val response = drive.files().list()
                .setQ("'$folderId' in parents and trashed = false and $mimeFilter")
                .setSpaces("drive")
                .setFields("nextPageToken, files(id, name, mimeType, size, thumbnailLink)")
                .setPageToken(pageToken)
                .setPageSize(200)
                .execute()
            response.files.forEach { f ->
                result.add(
                    DriveEntry(
                        id = f.id,
                        name = f.name ?: "Không tên",
                        mimeType = f.mimeType ?: "",
                        size = f.getSize() ?: 0L,
                        isFolder = f.mimeType == FOLDER_MIME,
                        thumbnailLink = f.thumbnailLink
                    )
                )
            }
            pageToken = response.nextPageToken
        } while (pageToken != null)
        return result.sortedWith(compareBy({ !it.isFolder }, { it.name.lowercase() }))
    }

    // Tải 1 tệp Drive về và đăng ký vào đúng bộ sưu tập MediaStore (Ảnh/Video/Nhạc)
    // theo mimeType, để tệp xuất hiện lại ngay trong các tab tương ứng của app.
    fun importFile(context: Context, drive: Drive, entry: DriveEntry): Boolean {
        val (collection, relDir) = when {
            entry.mimeType.startsWith("image/") -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_PICTURES
            entry.mimeType.startsWith("video/") -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MOVIES
            entry.mimeType.startsWith("audio/") -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI to Environment.DIRECTORY_MUSIC
            else -> return false
        }
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, entry.name)
                put(MediaStore.MediaColumns.MIME_TYPE, entry.mimeType)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$relDir/Musicalbum")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                } else {
                    val dir = File(Environment.getExternalStoragePublicDirectory(relDir), "Musicalbum")
                    if (!dir.exists()) dir.mkdirs()
                    put(MediaStore.MediaColumns.DATA, File(dir, entry.name).absolutePath)
                }
            }
            val uri = context.contentResolver.insert(collection, values) ?: return false
            val ok = context.contentResolver.openOutputStream(uri)?.use { out ->
                drive.files().get(entry.id).executeMediaAndDownloadTo(out)
                true
            } ?: false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val pendingDone = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                context.contentResolver.update(uri, pendingDone, null, null)
            }
            if (!ok) context.contentResolver.delete(uri, null, null)
            ok
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // Tìm (hoặc tạo mới nếu chưa có) thư mục "Musicalbum Backup" ở gốc Drive — mọi
    // bản sao lưu đều nằm gọn một chỗ, không lẫn với các tệp khác của người dùng.
    fun ensureBackupFolder(drive: Drive): String {
        val existing = drive.files().list()
            .setQ("name = '$BACKUP_FOLDER_NAME' and mimeType = '$FOLDER_MIME' and trashed = false and '$ROOT_FOLDER_ID' in parents")
            .setSpaces("drive")
            .setFields("files(id, name)")
            .execute()
        existing.files.firstOrNull()?.let { return it.id }
        val folderMeta = DriveFile().apply {
            name = BACKUP_FOLDER_NAME
            mimeType = FOLDER_MIME
            parents = listOf(ROOT_FOLDER_ID)
        }
        return drive.files().create(folderMeta).setFields("id").execute().id
    }

    fun uploadFile(drive: Drive, folderId: String, inputStreamOpener: () -> java.io.InputStream, displayName: String, mimeType: String): Boolean {
        return try {
            inputStreamOpener().use { input ->
                val metadata = DriveFile().apply {
                    name = displayName
                    parents = listOf(folderId)
                }
                val content = InputStreamContent(mimeType, input)
                drive.files().create(metadata, content).setFields("id").execute()
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // Đánh dấu URI đã sao lưu để "Sao lưu tất cả" ở lần bấm sau không tải lại từ
    // đầu toàn bộ thư viện — chỉ upload những tệp mới thêm kể từ lần sao lưu trước.
    fun isBackedUp(context: Context, uri: Uri): Boolean =
        prefs(context).getStringSet(KEY_BACKED_UP, emptySet())!!.contains(uri.toString())

    fun markBackedUp(context: Context, uri: Uri) {
        val prefs = prefs(context)
        val updated = HashSet(prefs.getStringSet(KEY_BACKED_UP, emptySet())!!)
        updated.add(uri.toString())
        prefs.edit().putStringSet(KEY_BACKED_UP, updated).apply()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
