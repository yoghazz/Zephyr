package com.example.xiaozhiclone.protocol

import com.example.xiaozhiclone.audio.AudioTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import okio.ByteString
import java.util.concurrent.TimeUnit

sealed interface AssistantState { data object Idle: AssistantState; data object LoadingOta: AssistantState; data object Connecting: AssistantState; data object Connected: AssistantState; data object Listening: AssistantState; data object Interactive: AssistantState; data object Speaking: AssistantState; data class Error(val message: String): AssistantState }

data class ClientUiState(
    val state: AssistantState = AssistantState.Idle,
    val sessionId: String? = null,
    val lastText: String = "",
    val orbEmoji: String? = null,
    val audioLevel: Float = 0f,
    val log: List<String> = emptyList()
)

class XiaoZhiClient(
    private val scope: CoroutineScope,
    private val audio: AudioTransport,
    private val deviceId: String,
    private val clientId: String
) {
    private val okHttp = OkHttpClient.Builder().pingInterval(20, TimeUnit.SECONDS).build()
    private var socket: WebSocket? = null
    private var helloTimeout: Job? = null
    private var pendingInteractiveStart = false
    private var interactiveEnabled = false
    private val _ui = MutableStateFlow(ClientUiState())
    val ui: StateFlow<ClientUiState> = _ui

    init {
        audio.onLevel = { level -> update(audioLevel = level) }
    }

    fun connectFromOta(otaUrl: String, onOtaLoaded: (String) -> Unit = {}) {
        disconnect()
        val cleanUrl = otaUrl.trim()
        update(state = AssistantState.LoadingOta, log = "loading ota $cleanUrl")
        val otaBody = """
            {
              "application": {"version": "0.1.0"},
              "board": {"type": "android-zephyr"}
            }
        """.trimIndent().toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url(cleanUrl)
            .post(otaBody)
            .header("Device-Id", deviceId)
            .header("Client-Id", clientId)
            .header("Content-Type", "application/json")
            .build()
        okHttp.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                update(state = AssistantState.Error(e.message ?: "OTA request failed"), log = "ota failure ${e.message}")
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val body = it.body?.string().orEmpty()
                    if (!it.isSuccessful) {
                        update(state = AssistantState.Error("OTA HTTP ${it.code}"), log = "ota http ${it.code}")
                        return
                    }
                    runCatching { parseOtaConfig(body) }
                        .onSuccess { config ->
                            onOtaLoaded(cleanUrl)
                            if (!config.activationCode.isNullOrBlank()) {
                                val message = config.activationMessage ?: "Device not activated"
                                update(
                                    state = AssistantState.Error("Device activation required: ${config.activationCode}"),
                                    log = "activation required code=${config.activationCode} message=$message"
                                )
                                return@onSuccess
                            }
                            update(log = "ota loaded websocket=${config.websocketUrl}")
                            connect(config.websocketUrl, config.token.orEmpty())
                        }
                        .onFailure { err -> update(state = AssistantState.Error(err.message ?: "invalid OTA config"), log = "ota parse ${err.message}") }
                }
            }
        })
    }

    private fun connect(url: String, token: String) {
        disconnect()
        update(state = AssistantState.Connecting, log = "connecting $url")
        val builder = Request.Builder()
            .url(url)
            .header("Protocol-Version", XiaoZhiProtocol.PROTOCOL_VERSION)
            .header("Device-Id", deviceId)
            .header("Client-Id", clientId)
        if (token.isNotBlank()) builder.header("Authorization", "Bearer $token")
        val request = builder.build()
        socket = okHttp.newWebSocket(request, listener)
        helloTimeout = scope.launch(Dispatchers.IO) {
            delay(8_000)
            if (_ui.value.state == AssistantState.Connecting) {
                socket?.close(1002, "server hello timeout")
                update(state = AssistantState.Error("server hello timeout"), log = "server hello timeout")
            }
        }
    }

    fun startListen() {
        startCapture(AssistantState.Listening, "listen start")
    }

    fun startInteractiveFromOta(otaUrl: String, onOtaLoaded: (String) -> Unit = {}) {
        pendingInteractiveStart = true
        connectFromOta(otaUrl, onOtaLoaded)
    }

    fun startInteractive() {
        interactiveEnabled = true
        update(orbEmoji = null)
        socket?.send(XiaoZhiProtocol.ttsIntent("Welcome to Zephyr"))
        startCapture(AssistantState.Interactive, "interactive start")
    }

    private fun startCapture(nextState: AssistantState, logMessage: String) {
        val ws = socket ?: return
        ws.send(XiaoZhiProtocol.listen("start", mode = "auto"))
        update(state = nextState, log = logMessage)
        audio.startCapture { bytes -> ws.send(ByteString.of(*bytes)) }
    }

    fun stopListen() {
        interactiveEnabled = false
        stopCaptureOnly(AssistantState.Connected, "listen stop")
        // Keep last emoji on orb after stopping interactive.
    }

    private fun stopCaptureOnly(nextState: AssistantState, logMessage: String) {
        audio.stopCapture()
        socket?.send(XiaoZhiProtocol.listen("stop"))
        update(state = nextState, audioLevel = 0f, log = logMessage)
    }

    fun abort() {
        interactiveEnabled = false
        audio.stopCapture()
        socket?.send(XiaoZhiProtocol.abort())
        update(state = AssistantState.Connected, audioLevel = 0f, log = "abort")
    }

    fun disconnect() {
        helloTimeout?.cancel()
        interactiveEnabled = false
        audio.stopCapture()
        socket?.close(1000, "client disconnect")
        socket = null
        if (_ui.value.state !is AssistantState.Idle) update(state = AssistantState.Idle, orbEmoji = null, audioLevel = 0f, log = "disconnected")
    }

    fun endInteractive() {
        socket?.send(XiaoZhiProtocol.ttsIntent("Zephyr stop"))
        stopListen()
    }

    fun release() { disconnect(); audio.release(); okHttp.dispatcher.executorService.shutdown() }

    private val listener = object : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(XiaoZhiProtocol.deviceHello(audio.advertisedFormat))
            update(log = "ws open, hello sent format=${audio.advertisedFormat}")
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val msg = XiaoZhiProtocol.parseServerMessage(text)
            when (msg) {
                is ServerMessage.Hello -> {
                    helloTimeout?.cancel()
                    if (XiaoZhiProtocol.validateHello(msg)) {
                        update(state = AssistantState.Connected, sessionId = msg.sessionId, log = "server hello session=${msg.sessionId}")
                        if (pendingInteractiveStart) {
                            pendingInteractiveStart = false
                            startInteractive()
                        }
                    } else update(state = AssistantState.Error("invalid server hello"), log = "invalid server hello")
                }
                is ServerMessage.Stt -> update(lastText = msg.text ?: msg.raw, log = "stt ${msg.text.orEmpty()}")
                is ServerMessage.Llm -> {
                    val display = splitOrbEmoji(msg.text ?: msg.raw)
                    update(lastText = display.text, orbEmoji = display.emoji, log = "llm ${msg.text.orEmpty()}")
                }
                is ServerMessage.Tts -> {
                    val ttsState = msg.state.orEmpty()
                    val display = splitOrbEmoji(msg.text ?: _ui.value.lastText)
                    if (ttsState == "session_end") {
                        interactiveEnabled = false
                        audio.stopCapture()
                        update(state = AssistantState.Connected, lastText = display.text, orbEmoji = display.emoji ?: _ui.value.orbEmoji, audioLevel = 0f, log = "tts session_end")
                    } else if (ttsState == "start" || ttsState == "sentence_start") {
                        if (interactiveEnabled) {
                            audio.stopCapture()
                            update(audioLevel = 0f, log = "mic paused for tts")
                        }
                        update(state = AssistantState.Speaking, lastText = display.text, orbEmoji = display.emoji, log = "tts $ttsState")
                    } else {
                        if (interactiveEnabled) {
                            update(state = AssistantState.Interactive, lastText = display.text, orbEmoji = display.emoji, log = "tts $ttsState")
                            startCapture(AssistantState.Interactive, "mic resumed")
                        } else {
                            update(state = AssistantState.Connected, lastText = display.text, orbEmoji = display.emoji ?: _ui.value.orbEmoji, audioLevel = 0f, log = "tts $ttsState")
                        }
                    }
                }
                is ServerMessage.Alert -> {
                    val display = splitOrbEmoji(msg.message ?: msg.raw)
                    update(lastText = display.text, orbEmoji = display.emoji, log = "alert ${msg.message.orEmpty()}")
                }
                is ServerMessage.System -> update(log = "system ${msg.message.orEmpty()}")
                is ServerMessage.Mcp -> update(log = "mcp")
                is ServerMessage.Unknown -> update(log = "unknown ${msg.type}")
                is ServerMessage.ParseError -> update(log = "parse error ${msg.error}")
            }
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            audio.play(bytes.toByteArray())
            update(state = AssistantState.Speaking, log = "audio ${bytes.size} bytes")
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            audio.stopCapture()
            update(state = AssistantState.Error(t.message ?: "websocket failure"), orbEmoji = null, audioLevel = 0f, log = "failure ${t.message}")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            audio.stopCapture()
            update(state = AssistantState.Idle, orbEmoji = null, audioLevel = 0f, log = "closed $code $reason")
        }
    }

    private fun update(state: AssistantState? = null, sessionId: String? = null, lastText: String? = null, orbEmoji: String? = _ui.value.orbEmoji, audioLevel: Float? = null, log: String? = null) {
        val cur = _ui.value
        _ui.value = cur.copy(
            state = state ?: cur.state,
            sessionId = sessionId ?: cur.sessionId,
            lastText = lastText ?: cur.lastText,
            orbEmoji = orbEmoji,
            audioLevel = audioLevel ?: cur.audioLevel,
            log = (listOfNotNull(log) + cur.log).take(30)
        )
    }
}

private data class OrbEmojiDisplay(val text: String, val emoji: String?)

private fun splitOrbEmoji(raw: String): OrbEmojiDisplay {
    val emoji = extractFirstEmoji(raw)
    if (emoji == null) return OrbEmojiDisplay(raw.trim(), null)
    val cleaned = raw.replace(emoji, " ").replace(Regex("\\s+"), " ").trim()
    return OrbEmojiDisplay(cleaned, emoji)
}

private fun extractFirstEmoji(text: String): String? {
    val iterator = java.text.BreakIterator.getCharacterInstance()
    iterator.setText(text)
    var start = iterator.first()
    while (start != java.text.BreakIterator.DONE) {
        val end = iterator.next()
        if (end == java.text.BreakIterator.DONE) break
        val candidate = text.substring(start, end)
        if (candidate.codePoints().anyMatch(::isEmojiCodePoint)) return candidate
        start = end
    }
    return null
}

private fun isEmojiCodePoint(codePoint: Int): Boolean {
    val type = Character.getType(codePoint)
    return type == Character.OTHER_SYMBOL.toInt() ||
        codePoint in 0x1F000..0x1FAFF ||
        codePoint in 0x2600..0x27BF ||
        codePoint in 0xFE00..0xFE0F
}
