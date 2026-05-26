# XiaoZhi Android Clone

Native Android MVP that mimics XiaoZhi ESP32 WebSocket voice-assistant client flow.

## Architecture

- `MainActivity.kt`: polished Jetpack Compose UI, OTA-first connect flow, push/tap-to-talk controls, permission request.
- `protocol/XiaoZhiClient.kt`: WebSocket lifecycle, headers, hello handshake, session state, JSON/binary routing.
- `protocol/Protocol.kt`: XiaoZhi JSON builders and safe server-message parser.
- `audio/AudioTransport.kt`: audio abstraction with real `OpusAudioTransport` plus fallback `PcmDevAudioTransport`.
- `storage/DeviceIds.kt`: persistent UUID-based `Device-Id` and `Client-Id`.
- `storage/AppSettings.kt`: persists OTA URL after successful load, so app autofills it next launch.

Core states: `idle`, `loading_ota`, `connecting`, `connected`, `listening`, `speaking`, `error`.

## Finished

- Uses OTA-first bootstrap: app fetches OTA config, extracts WebSocket URL/token, then connects WebSocket via OkHttp.
- Sends required headers:
  - `Authorization: Bearer <token>`
  - `Protocol-Version: 1`
  - `Device-Id`
  - `Client-Id`
- Sends XiaoZhi device `hello` JSON on open:
  - version 1
  - features `{mcp:true,aec:true}`
  - transport `websocket`
  - audio params `opus`, 16 kHz, mono, 60 ms
- Waits for server `hello`; validates `type=hello` and `transport=websocket`; stores `session_id`.
- Handshake timeout: 8 seconds.
- Token removed from UI; optional token from OTA config is used internally only.
- OTA URL persists locally after successful load and autofills on next app open.
- Sends `listen` start/stop.
- Streams microphone audio as binary frames while listening.
- Receives binary frames and plays them.
- Sends `abort`.
- Safely parses server messages: `hello`, `stt`, `llm`, `tts`, `alert`, `system`, `mcp`, unknown, parse error.
- Persistent install IDs via SharedPreferences.
- Minimal Compose UI usable in Android Studio.

## Audio Status

XiaoZhi default audio is Opus. Project now wires `OpusAudioTransport` as primary path using native/lib wrapper dependency `eu.buney.kopus:kopus:1.6.1.2`.

Current design:

- Capture PCM16 16 kHz mono from microphone.
- Encode each 60 ms frame to Opus before sending WS binary.
- Decode inbound Opus WS binary back to PCM16 for playback.
- Keep `PcmDevAudioTransport` as fallback/debug path.

Important note:

- Source code already switched to Opus-first path.
- This machine still could not run full Android build verification because JDK/Android SDK are not installed here.
- Until compile is verified on Android Studio or proper CLI toolchain, treat Opus integration as implemented-in-source but not yet runtime-proven.

## Build

Requirements:

- Android Studio Ladybug/newer or Android Gradle Plugin compatible environment.
- JDK 17.
- Android SDK 35 installed.

Command:

```bash
./gradlew :app:assembleDebug
```

If Gradle wrapper missing, use installed Gradle:

```bash
gradle :app:assembleDebug
```

Current local blocker on this machine:

- `java: command not found`
- Android SDK not present under default paths checked

## Set OTA URL

Open app. Fill:

- `OTA URL`, e.g. `http://10.0.2.2:8000/xiaozhi/ota/` for Android emulator talking to host machine.

Tap `Load OTA & Connect`, then `Listen`, then `Stop` or `Abort`.

Notes:

- OTA URL is saved after successful OTA load, then autofilled on next app launch.
- Token is not shown in UI. If OTA config includes a token, app sends it internally as `Authorization: Bearer <token>`.
- WebSocket URL is not manually entered; it comes from OTA config.

## XiaoZhi Protocol Notes

Device hello:

```json
{
  "type":"hello",
  "version":1,
  "features":{"mcp":true,"aec":true},
  "transport":"websocket",
  "audio_params":{"format":"opus","sample_rate":16000,"channels":1,"frame_duration":60}
}
```

Implemented device messages:

- `hello`
- `listen` with `state=start|stop`
- `abort`
- `mcp` builder exists for passthrough support

Implemented server parsing:

- `hello`
- `stt`
- `llm`
- `tts` (`start`, `stop`, `sentence_start` tolerated)
- `alert`
- `system`
- `mcp`
- unknown/parse errors safely logged

## Technical Decisions

- Native Kotlin + Jetpack Compose for smallest Android-native MVP.
- OkHttp WebSocket because stable, small, and supports text/binary frames plus custom headers.
- UUID install IDs instead of MAC address, because Android cannot/should not expose physical MAC for this use.
- Push/tap-to-talk replaces wake word for MVP.
- Audio abstraction lets app keep protocol flow stable while switching between Opus and PCM fallback.
- Chosen Opus route: JNI/native wrapper library instead of fake PCM-over-Opus-claim.
