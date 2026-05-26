package com.example.xiaozhiclone.storage

import android.content.Context

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("xiaozhi_settings", Context.MODE_PRIVATE)

    var otaUrl: String
        get() = prefs.getString(KEY_OTA_URL, DEFAULT_OTA_URL).orEmpty()
        set(value) {
            prefs.edit().putString(KEY_OTA_URL, value.trim()).apply()
        }

    companion object {
        const val DEFAULT_OTA_URL = "http://111.68.27.24:8002/xiaozhi/ota/"
        private const val KEY_OTA_URL = "ota_url"
    }
}
