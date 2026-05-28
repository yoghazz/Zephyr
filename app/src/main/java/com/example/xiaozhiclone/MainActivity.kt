package com.example.xiaozhiclone

import android.Manifest
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.xiaozhiclone.audio.OpusAudioTransport
import com.example.xiaozhiclone.protocol.AssistantState
import com.example.xiaozhiclone.protocol.XiaoZhiClient
import com.example.xiaozhiclone.storage.AppSettings
import com.example.xiaozhiclone.storage.DeviceIds

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val ids = DeviceIds(this)
        val settings = AppSettings(this)
        setContent { App(ids.deviceId, ids.clientId, settings) }
    }
}

@Composable
fun App(deviceId: String, clientId: String, settings: AppSettings) {
    val scope = rememberCoroutineScope()
    val client = remember { XiaoZhiClient(scope, OpusAudioTransport(scope), deviceId, clientId) }
    DisposableEffect(Unit) { onDispose { client.release() } }
    val ui by client.ui.collectAsState()
    var otaUrl by remember { mutableStateOf(settings.otaUrl) }
    var screen by remember { mutableStateOf("interactive") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) client.startListen()
    }
    val interactivePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) client.startInteractiveFromOta(otaUrl) { settings.otaUrl = it }
    }
    val interactiveActive = ui.state is AssistantState.Interactive || ui.state is AssistantState.Listening || ui.state is AssistantState.Speaking

    val context = LocalContext.current
    DisposableEffect(interactiveActive) {
        val activity = context as? android.app.Activity
        if (interactiveActive) {
            activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    MaterialTheme {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF08111F)) {
            val topInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            Column(
                Modifier
                    .fillMaxSize()
                    .background(Brush.verticalGradient(listOf(Color(0xFF0B1220), Color(0xFF111827), Color(0xFF020617))))
                    .padding(start = 20.dp, end = 20.dp, top = topInset + 20.dp, bottom = 20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Header()
                TopMenu(screen = screen, onSelect = { screen = it })

                when (screen) {
                    "ota" -> OtaScreen(
                        otaUrl = otaUrl,
                        onOtaUrlChange = { otaUrl = it },
                        state = ui.state,
                        onConnect = { client.connectFromOta(otaUrl) { settings.otaUrl = it } }
                    )
                    "ptt" -> PttScreen(
                        state = ui.state,
                        onListen = { permission.launch(Manifest.permission.RECORD_AUDIO) },
                        onStop = { client.stopListen() },
                        onAbort = { client.abort() },
                        onDisconnect = { client.disconnect() }
                    )
                    else -> InteractiveScreen(
                        state = ui.state,
                        level = if (interactiveActive) ui.audioLevel else 0f,
                        lastText = ui.lastText,
                        orbEmoji = ui.orbEmoji,
                        active = interactiveActive,
                        onToggle = {
                            if (interactiveActive) client.endInteractive()
                            else interactivePermission.launch(Manifest.permission.RECORD_AUDIO)
                        }
                    )
                }

                if (screen != "interactive" && ui.lastText.isNotBlank()) InfoCard("Last message", ui.lastText)
                if (screen != "interactive") {
                    InfoCard("Device", "device: $deviceId\nclient: $clientId")
                    LogCard(ui.log)
                }
            }
        }
    }
}

@Composable
private fun TopMenu(screen: String, onSelect: (String) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
        MenuChip("Interaktif", screen == "interactive") { onSelect("interactive") }
        MenuChip("PTT", screen == "ptt") { onSelect("ptt") }
        MenuChip("OTA", screen == "ota") { onSelect("ota") }
    }
}

@Composable
private fun MenuChip(label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (active) Color(0xFF38BDF8) else Color.White.copy(alpha = 0.06f))
            .border(1.dp, if (active) Color(0xFF7DD3FC) else Color.White.copy(alpha = 0.10f), RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp)
    ) {
        Text(label, color = if (active) Color(0xFF06111F) else Color.White, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun InteractiveScreen(
    state: AssistantState,
    level: Float,
    lastText: String,
    orbEmoji: String?,
    active: Boolean,
    onToggle: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)), shape = RoundedCornerShape(32.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("Interactive mode", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            XiaoZhiOrb(state = state, level = level, orbEmoji = orbEmoji)
            VoiceLine(level)
            StatusBadge(state = state)
            Button(
                onClick = onToggle,
                modifier = Modifier.fillMaxWidth().height(56.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (active) Color(0xFFF87171) else Color(0xFF34D399))
            ) {
                Text(if (active) "Stop" else "Start", color = if (active) Color.White else Color(0xFF052014), fontWeight = FontWeight.Bold)
            }
            if (lastText.isNotBlank()) InfoCard("Conversation", lastText)
        }
    }
}

@Composable
private fun XiaoZhiOrb(state: AssistantState, level: Float, orbEmoji: String?) {
    val ringColor = when (state) {
        AssistantState.Connected, AssistantState.Interactive -> Color(0xFF34D399)
        AssistantState.Listening -> Color(0xFF38BDF8)
        AssistantState.Speaking -> Color(0xFFA78BFA)
        AssistantState.LoadingOta, AssistantState.Connecting -> Color(0xFFFBBF24)
        is AssistantState.Error -> Color(0xFFF87171)
        AssistantState.Idle -> Color(0xFF475569)
    }
    val displayLevel = meterLevel(level)
    Box(
        Modifier
            .size(152.dp)
            .clip(CircleShape)
            .background(ringColor.copy(alpha = 0.12f))
            .border(4.dp, ringColor, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size((78 + displayLevel * 50).dp)
                .clip(CircleShape)
                .background(ringColor.copy(alpha = 0.88f)),
            contentAlignment = Alignment.Center
        ) {
            Text(orbEmoji ?: "Z", color = Color.White, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black)
        }
    }
}

@Composable
private fun VoiceLine(level: Float) {
    Canvas(Modifier.fillMaxWidth().height(84.dp)) {
        val displayLevel = meterLevel(level)
        val lineColor = if (displayLevel > 0.12f) Color(0xFF38BDF8) else Color(0xFF475569)
        val points = 28
        val stepX = size.width / (points - 1)
        val centerY = size.height / 2f
        val amplitude = size.height * (0.12f + (displayLevel * 0.52f))
        val path = Path().apply {
            moveTo(0f, centerY)
            for (i in 1 until points) {
                val wave = kotlin.math.sin(i * 0.55f).toFloat() * 0.55f + kotlin.math.cos(i * 0.23f).toFloat() * 0.25f
                val accent = kotlin.math.sin((i + displayLevel * 8f) * 0.8f).toFloat() * (0.15f + displayLevel * 0.35f)
                val y = centerY - ((wave + accent) * amplitude)
                lineTo(i * stepX, y)
            }
        }
        drawLine(
            color = Color(0xFF1E293B),
            start = Offset(0f, centerY),
            end = Offset(size.width, centerY),
            strokeWidth = 2.dp.toPx()
        )
        drawPath(path = path, color = lineColor, style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))
    }
}

private fun meterLevel(level: Float): Float {
    val clamped = level.coerceIn(0f, 1f)
    if (clamped <= 0f) return 0f
    return kotlin.math.sqrt(clamped) * 0.85f + clamped * 0.25f
}

@Composable
private fun StatusBadge(state: AssistantState) {
    val color = state.color()
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.18f))
            .border(1.dp, color.copy(alpha = 0.75f), RoundedCornerShape(999.dp))
            .padding(horizontal = 14.dp, vertical = 8.dp)
    ) {
        Text(state.label(), color = color, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun OtaScreen(
    otaUrl: String,
    onOtaUrlChange: (String) -> Unit,
    state: AssistantState,
    onConnect: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)), shape = RoundedCornerShape(28.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("OTA settings", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = otaUrl,
                onValueChange = onOtaUrlChange,
                label = { Text("OTA URL", color = Color.White) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = Color.White,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.65f),
                    cursorColor = Color.White,
                    focusedLabelColor = Color.White,
                    unfocusedLabelColor = Color.White.copy(alpha = 0.8f)
                )
            )
            Button(
                onClick = onConnect,
                enabled = state !is AssistantState.LoadingOta && state !is AssistantState.Connecting,
                modifier = Modifier.fillMaxWidth().height(52.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38BDF8))
            ) {
                if (state is AssistantState.LoadingOta || state is AssistantState.Connecting) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                else Text("Load OTA & Connect", color = Color(0xFF06111F), fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun PttScreen(
    state: AssistantState,
    onListen: () -> Unit,
    onStop: () -> Unit,
    onAbort: () -> Unit,
    onDisconnect: () -> Unit
) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)), shape = RoundedCornerShape(28.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text("Push-to-talk", color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onListen,
                    enabled = state is AssistantState.Connected || state is AssistantState.Speaking,
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("Listen") }
                OutlinedButton(
                    onClick = onStop,
                    enabled = state is AssistantState.Listening || state is AssistantState.Interactive,
                    modifier = Modifier.weight(1f).height(52.dp)
                ) { Text("Stop") }
            }
            OutlinedButton(onClick = onAbort, enabled = state !is AssistantState.Idle, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Abort") }
            OutlinedButton(onClick = onDisconnect, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Disconnect") }
        }
    }
}

@Composable
private fun Header() {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(54.dp).clip(CircleShape).background(Color(0xFF38BDF8)), contentAlignment = Alignment.Center) { Text("Z", color = Color(0xFF06111F), fontWeight = FontWeight.Black) }
        Column(Modifier.weight(1f)) {
            Text("Zephyr", color = Color.White, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun InfoCard(title: String, body: String) {
    Card(colors = CardDefaults.cardColors(containerColor = Color.White.copy(alpha = 0.08f)), shape = RoundedCornerShape(24.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, color = Color.White, fontWeight = FontWeight.SemiBold)
            Text(body, color = Color(0xFFCBD5E1))
        }
    }
}

@Composable
private fun LogCard(log: List<String>) {
    InfoCard("Log", if (log.isEmpty()) "No events yet." else log.joinToString("\n") { "• $it" })
}

private fun AssistantState.label(): String = when (this) {
    AssistantState.Idle -> "Ready"
    AssistantState.LoadingOta -> "Loading OTA config"
    AssistantState.Connecting -> "Connecting WebSocket"
    AssistantState.Connected -> "Connected"
    AssistantState.Listening -> "Listening"
    AssistantState.Interactive -> "Interactive listening"
    AssistantState.Speaking -> "Speaking"
    is AssistantState.Error -> "Error: $message"
}

private fun AssistantState.color(): Color = when (this) {
    AssistantState.Idle -> Color(0xFF94A3B8)
    AssistantState.LoadingOta, AssistantState.Connecting -> Color(0xFFFBBF24)
    AssistantState.Connected -> Color(0xFF34D399)
    AssistantState.Listening -> Color(0xFF38BDF8)
    AssistantState.Interactive -> Color(0xFF34D399)
    AssistantState.Speaking -> Color(0xFFA78BFA)
    is AssistantState.Error -> Color(0xFFF87171)
}
