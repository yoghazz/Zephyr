package com.example.xiaozhiclone.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

object XiaoZhiProtocol {
    const val PROTOCOL_VERSION = "1"
    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun deviceHello(audioFormat: String = "opus"): String = buildJsonObject {
        put("type", "hello")
        put("version", 1)
        put("features", buildJsonObject { put("mcp", true); put("aec", true) })
        put("transport", "websocket")
        put("audio_params", buildJsonObject {
            put("format", audioFormat)
            put("sample_rate", 16000)
            put("channels", 1)
            put("frame_duration", 60)
        })
    }.toString()

    fun listen(state: String): String = buildJsonObject { put("type", "listen"); put("state", state) }.toString()
    fun abort(): String = buildJsonObject { put("type", "abort") }.toString()
    fun mcp(payload: JsonObject): String = buildJsonObject { put("type", "mcp"); put("payload", payload) }.toString()
    fun ttsIntent(text: String): String = buildJsonObject {
        put("type", "mcp")
        putJsonObject("payload") {
            put("type", "tts")
            put("text", text)
        }
    }.toString()

    fun parseServerMessage(text: String): ServerMessage = runCatching {
        val obj = json.parseToJsonElement(text).jsonObject
        when (val type = obj["type"]?.jsonPrimitive?.content ?: "unknown") {
            "hello" -> ServerMessage.Hello(
                sessionId = obj["session_id"]?.jsonPrimitive?.content,
                transport = obj["transport"]?.jsonPrimitive?.content,
                raw = text
            )
            "stt" -> ServerMessage.Stt(obj.stringAny("text"), text)
            "llm" -> ServerMessage.Llm(obj.stringAny("text"), text)
            "tts" -> ServerMessage.Tts(obj.stringAny("state") ?: obj.stringAny("event"), obj.stringAny("text"), text)
            "alert" -> ServerMessage.Alert(obj.stringAny("message") ?: obj.stringAny("text"), text)
            "system" -> ServerMessage.System(obj.stringAny("message") ?: obj.stringAny("text"), text)
            "mcp" -> ServerMessage.Mcp(obj, text)
            else -> ServerMessage.Unknown(type, text)
        }
    }.getOrElse { ServerMessage.ParseError(it.message ?: "parse error", text) }

    fun validateHello(msg: ServerMessage): Boolean = msg is ServerMessage.Hello && msg.transport == "websocket"
}

private fun JsonObject.stringAny(key: String): String? = this[key]?.jsonPrimitive?.content

sealed interface ServerMessage {
    val raw: String
    data class Hello(val sessionId: String?, val transport: String?, override val raw: String) : ServerMessage
    data class Stt(val text: String?, override val raw: String) : ServerMessage
    data class Llm(val text: String?, override val raw: String) : ServerMessage
    data class Tts(val state: String?, val text: String?, override val raw: String) : ServerMessage
    data class Alert(val message: String?, override val raw: String) : ServerMessage
    data class System(val message: String?, override val raw: String) : ServerMessage
    data class Mcp(val payload: JsonObject, override val raw: String) : ServerMessage
    data class Unknown(val type: String, override val raw: String) : ServerMessage
    data class ParseError(val error: String, override val raw: String) : ServerMessage
}
