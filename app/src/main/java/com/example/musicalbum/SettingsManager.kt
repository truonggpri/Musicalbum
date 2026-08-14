package com.example.musicalbum

import android.content.Context

// Cài đặt chung của app — hiện chỉ có bật/tắt các tính năng nội dung trực tuyến
// (Pixabay, Jamendo) cho người chỉ muốn dùng file nội bộ, không cần mạng. Mặc định
// BẬT (true) vì đây là tính năng đã có sẵn từ trước — bật cài đặt mới không nên âm
// thầm ẩn mất tính năng người dùng đang dùng.
object SettingsManager {
    private const val PREFS = "app_settings"
    private const val KEY_FREE_MEDIA = "show_free_media"
    private const val KEY_FREE_MUSIC = "show_free_music"

    fun isFreeMediaEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FREE_MEDIA, true)

    fun setFreeMediaEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FREE_MEDIA, enabled).apply()
    }

    fun isFreeMusicEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_FREE_MUSIC, true)

    fun setFreeMusicEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_FREE_MUSIC, enabled).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
