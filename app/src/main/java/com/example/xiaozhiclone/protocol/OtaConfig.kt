package com.example.xiaozhiclone.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * OTA bootstrap result. OTA is config bootstrap, not audio transport.
 *
 * Supports both:
 * 1) JSON config bodies containing websocket fields
 * 2) Plain-text xiaozhi-unified health text such as:
 *    OTA接口运行正常，向设备发送的websocket地址是：ws://host:8000/xiaozhi/v1/
 */
data class OtaConfig(
    val websocketUrl: String,
    val token: String? = null,
    val raw: String
)

fun parseOtaConfig(raw: String): OtaConfig {
    parseOtaJson(raw)?.let { return it }

    val websocketUrl = Regex("""wss?://[^\s\"'<>]+""")
        .find(raw)
        ?.value
        ?.trim()
        ?: error("OTA config missing websocket URL")

    return OtaConfig(websocketUrl = websocketUrl, token = null, raw = raw)
}

private fun parseOtaJson(raw: String): OtaConfig? = runCatching {
    val root = XiaoZhiProtocol.json.parseToJsonElement(raw).jsonObject
    val websocketUrl = root.findFirstString(
        "websocket.url",
        "websocket_url",
        "websocketUrl",
        "ws_url",
        "wsUrl",
        "server.websocket",
        "server.websocket_url",
        "server.ws_url",
        "application.websocket",
        "application.websocket_url",
        "application.ws_url",
        "mqtt.websocket",
        "endpoint.websocket",
        "endpoint.url",
        "url"
    ) ?: root.deepFirstString { value -> value.startsWith("ws://") || value.startsWith("wss://") }
    ?: return null

    val token = root.findFirstString(
        "token",
        "bearer_token",
        "access_token",
        "authorization",
        "auth.token",
        "websocket.token",
        "server.token"
    )?.removePrefix("Bearer ")

    OtaConfig(websocketUrl = websocketUrl, token = token, raw = raw)
}.getOrNull()

private fun JsonObject.findFirstString(vararg paths: String): String? = paths.firstNotNullOfOrNull { path ->
    path.split('.').fold(this as JsonElement?) { cur, key -> cur?.jsonObject?.get(key) }
        ?.jsonPrimitive?.contentOrNull
        ?.takeIf { it.isNotBlank() }
}

private fun JsonElement.deepFirstString(match: (String) -> Boolean): String? = when (this) {
    is JsonObject -> values.firstNotNullOfOrNull { it.deepFirstString(match) }
    else -> runCatching { jsonPrimitive.contentOrNull }.getOrNull()?.takeIf(match)
}
