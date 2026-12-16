# Clicky for Android

Clicky on a phone: a floating bubble that sees your screen when you ask it something, answers out loud, and sends the blue triangle cursor flying over whatever app you are in to point at what to tap.

It is a port of the Mac app's core loop (push-to-talk → screenshot → AI → speak + point). It keeps the same prompt voice, the same `[POINT:x,y:label]` tag and the same `#3380FF` cursor.

## How it maps from the Mac app

| Mac | Android |
|-----|---------|
| Menu bar panel | Setup screen (`MainActivity`) plus a floating bubble |
| ctrl + option push-to-talk | Press and hold the bubble |
| ScreenCaptureKit screenshot | `MediaProjection` screen sharing, one frame grabbed per question |
| Full-screen `NSPanel` overlay | `TYPE_APPLICATION_OVERLAY` window that passes touches through |
| AssemblyAI / Apple Speech | Android `SpeechRecognizer` (on-device where available) |
| ElevenLabs | Android `TextToSpeech` |
| Claude via the Worker | Any OpenAI-compatible endpoint with a vision model (set in the app) |

## Using it

1. Open Clicky. Allow **float over your apps**, **hear you**, and optionally **show that it's on**.
2. Under **your ai**, enter an OpenAI-compatible base URL (the app appends `/chat/completions`), an API key, and a model that accepts images.
3. Tap **start clicky** and accept Android's "share your screen" dialog.
4. In any app:
   - **Hold** the bubble and talk. Let go to send.
   - **Tap** the bubble to type a question instead.
   - **Drag** the bubble anywhere. It snaps to the nearest edge.
   - **Tap** it while Clicky is talking to stop it.

   When Clicky points, tap the thing it points at. If the task takes more steps, Clicky looks again after each tap and points at the next one. It stops when the AI sees the task is finished (`[DONE]`), when you tap the bubble, or after two minutes with no touches. Talking to it in the middle of a task counts as feedback on that task.

Clicky hides its own bubble for the instant it grabs a frame, so the AI sees only your app. Frames that arrive between questions are dropped and never stored or sent.

## Build

Requires JDK 21 and the Android SDK (platform `android-37.2`).

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds may also call a plain-HTTP proxy on the host computer (`10.0.2.2`, `localhost`). Release builds are HTTPS-only.

## Files

| File | Purpose |
|------|---------|
| `ClickyOverlayService.kt` | Foreground service and the Android `CompanionManager`. Owns the bubble, the cursor overlay, screen sharing, voice, history and the answer pipeline. |
| `ScreenCaptureSession.kt` | MediaProjection → VirtualDisplay → ImageReader mirror at about 1280px. Keeps only the newest frame and encodes JPEG on request. |
| `CursorOverlayView.kt` | The blue triangle's curved flight, the landing label, the target pulse and the spoken-reply caption. |
| `BuddyBubbleView.kt` | The bubble: hold-to-talk, tap, drag, and the idle, listening, thinking and speaking visuals. |
| `TypeQuestionPanel.kt` | "Ask clicky" text box over the current app. |
| `PushToTalkListener.kt` | `SpeechRecognizer` held open for as long as the bubble is pressed. |
| `ClickyVoice.kt` | `TextToSpeech` wrapper. |
| `VisionChatClient.kt` | OpenAI-compatible `/chat/completions` call with the screenshot. |
| `CompanionPrompt.kt` | Phone system prompt, `[POINT]` parser and screenshot → screen mapping (unit-tested). |
| `MainActivity.kt` | Compose setup screen (permissions, AI endpoint, start/stop). |

## Known limits

- **Android Settings, banking apps and some others hide all third-party overlays** to stop tapjacking. The bubble disappears in those apps. Screens marked secure (passwords, some banking views) show up black in the screenshot.
- **Pointing is only as accurate as the model's coordinates.** Tested on a Clock screen: `gemini-4-argon` and `qwen3.8-flash` both pointed inside the correct tab. Snapping to the real button positions from an accessibility service would make it exact.
- Android asks for screen-sharing consent each time Clicky is started, and some versions stop sharing when the phone locks. Clicky turns itself off when sharing ends.
