package com.example.xiaozhiclone.storage

import android.content.Context
import java.util.UUID

class DeviceIds(context: Context) {
    private val prefs = context.getSharedPreferences("xiaozhi_ids", Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString("device_id", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("device_id", it).apply()
    }
    val clientId: String = prefs.getString("client_id", null) ?: UUID.randomUUID().toString().also {
        prefs.edit().putString("client_id", it).apply()
    }
}
