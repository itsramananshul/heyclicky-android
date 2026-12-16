# Clicky for Android

Clicky on a phone: a floating bubble that listens while it's on, sees your screen when you ask it something, answers out loud, and sends the blue triangle cursor flying over whatever app you are in to point at what to tap. Ask it to *do* something and it taps, types and scrolls through the steps itself.

[![Watch the one-minute demo, recorded on a real phone](docs/demo-poster.jpg)](docs/clicky-android-demo.mp4)

▶ [Watch the one-minute demo](docs/clicky-android-demo.mp4), recorded on a real phone (Samsung Galaxy M30s, Android 11) and shown at 2× speed.

It is a port of the Mac app's core loop (talk → screenshot → AI → speak + point). It keeps the same prompt voice, the same `[POINT:x,y:label]` tag and the same `#3380FF` cursor, and adds action tags for doing tasks.

## How it maps from the Mac app

| Mac | Android |
|-----|---------|
| Menu bar panel | Setup screen (`MainActivity`) plus a floating bubble |
| ctrl + option push-to-talk | Just talk (always listening), or press and hold the bubble |
| ScreenCaptureKit screenshot | `MediaProjection` screen sharing, one frame grabbed per question |
| Full-screen `NSPanel` overlay | `TYPE_APPLICATION_OVERLAY` window that passes touches through |
| AssemblyAI / Apple Speech | Android `SpeechRecognizer` (on-device where available) |
| ElevenLabs | Android `TextToSpeech` |
| Claude via the Worker | Any OpenAI-compatible endpoint with a vision model (set in the app) |
| — | An accessibility service that taps, types and scrolls for you (optional) |

## Using it

1. Open Clicky. Allow **float over your apps** and **hear you**. Optionally turn on **tap for you** and **show that it's on**.
2. Under **your ai**, enter an OpenAI-compatible base URL (the app appends `/chat/completions`), an API key, and a model that accepts images.
3. Tap **start clicky** and accept Android's "share your screen" dialog.
4. In any app, just talk: "set an alarm for 6:30", "what does this button do?", "search youtube for rain sounds". Saying "hey clicky" first is fine but not needed. Clicky ignores speech that isn't meant for it, like you talking to someone else.
   - **Say** "stop" to stop a task, or **tap** the bubble to stop anything, including a spoken answer (Clicky doesn't listen while it talks, so it never hears itself).
   - **Tap** the bubble when it's idle to type instead.
   - **Hold** the bubble to talk when **just talk** is off.
   - **Drag** the bubble anywhere. It snaps to the nearest edge.

**Doing vs. showing.** Ask Clicky to do something and, with **tap for you** on, it does it: one action per AI reply (tap, type, scroll, open an app, back, home, wait for loading), with a fresh screenshot after each, until the AI says `[DONE]`. Its captions say what it's doing. Ask it *how* to do something and it points instead, then looks again after each of your taps and points at the next step. Either way, talking mid-task counts as feedback on that task, and touching the screen while Clicky is acting hands control back to you.

The AI is told never to do the final step that sends, posts, buys, pays, deletes or changes account settings, and never to answer a permission prompt: it points at those and lets you tap. That is an instruction, not a guarantee, so watch what it does. Two things are enforced on the phone: Clicky won't type into password fields, and Android itself ignores taps on permission buttons while Clicky's overlay is up. Clicky stops a task it is doing itself after 30 actions, and a task it is showing you after two minutes without a tap.

Clicky hides its own bubble for the instant it grabs a frame, so the AI sees only your app. Frames that arrive between questions are dropped and never stored or sent. Speech recognition prefers the phone's on-device recognizer and listens only while Clicky is on.

**Speed.** Each step is one AI round trip. With `qwen3.8-flash` a step takes about 2–3 seconds; Clicky asks for no hidden reasoning (`reasoning_effort: "none"`) and drops that field automatically if the endpoint rejects it. Steps Clicky carries out itself show a caption instead of speaking, so they don't wait on text-to-speech.

## Build

Requires JDK 21 and the Android SDK (platform `android-37.2`).

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds may also call a plain-HTTP proxy on the host computer (`10.0.2.2`, `localhost`). Release builds are HTTPS-only.

A signed release build reads its key from `android/keystore.properties` (git-ignored; `storeFile`, `storePassword`, `keyAlias`, `keyPassword`). Without that file `assembleRelease` produces an unsigned APK.

```bash
./gradlew assembleRelease   # app/build/outputs/apk/release/
```

Because a sideloaded APK isn't from a store, Android 13+ greys out **tap for you** at first ("restricted setting"). Open Clicky's App info, tap ⋮ → **Allow restricted settings**, then turn it on.

## Files

| File | Purpose |
|------|---------|
| `ClickyOverlayService.kt` | Foreground service and the Android `CompanionManager`. Owns the bubble, the cursor overlay, screen sharing, voice and the step loop: screenshot → AI → point, act, or finish. |
| `ScreenCaptureSession.kt` | MediaProjection → VirtualDisplay → ImageReader mirror at about 1280px. Keeps only the newest frame and encodes JPEG on request, after the screen has been still for a moment. |
| `ClickyAccessibilityService.kt` | "Tap for you": taps and swipes with `dispatchGesture`, types through the accessibility keyboard connection (Android 13+) or `ACTION_SET_TEXT` (never into password fields), and goes back/home. |
| `AppLauncher.kt` | Opens an installed app by the name the AI gives (`[OPEN:clock]`). |
| `VoiceInput.kt` | `SpeechRecognizer` for always-listening and hold-to-talk. Restarts itself between sentences and pauses while Clicky speaks. |
| `HeardSpeech.kt` | Strips an optional "hey clicky" and spots "stop"-type phrases (unit-tested). |
| `CursorOverlayView.kt` | The blue triangle's curved flight, the landing label, the target pulse and the caption. |
| `BuddyBubbleView.kt` | The bubble: tap, hold, drag, and the idle, listening, thinking and speaking visuals. |
| `TypeQuestionPanel.kt` | "Ask clicky" text box over the current app. |
| `ClickyVoice.kt` | `TextToSpeech` wrapper. |
| `VisionChatClient.kt` | OpenAI-compatible `/chat/completions` call with the screenshot. |
| `CompanionPrompt.kt` | Phone system prompt, the reply-tag parser and screenshot → screen mapping (unit-tested). |
| `ClickySettings.kt` | Saved AI endpoint and the "just talk" switch. |
| `MainActivity.kt` | Compose setup screen (permissions, talking, AI endpoint, start/stop). |
| `ClickyColors.kt`, `Dimensions.kt` | Colours shared by the setup screen and the overlays, and `dp` conversion. |

## Known limits

- **Android Settings, banking apps and some others hide all third-party overlays** to stop tapjacking. The bubble disappears in those apps. Screens marked secure (passwords, some banking views) show up black in the screenshot.
- **Pointing and tapping are only as accurate as the model's coordinates.** Tested on Clock and YouTube: `gemini-4-argon`, `qwen3.8-flash` and `deepseek-v4.1-flash` hit the right controls; a miss shows up in the next screenshot and the AI corrects it. Small, packed keys (a calculator keypad) are often missed by a key. Snapping to real button positions from the accessibility tree would make it exact.
- **Typing into some apps needs Android 13 or later.** Below that, Clicky can only set text through accessibility, which some fields refuse (YouTube's search box does), so it can't type there.
- **Android hides overlays over permission prompts**, and a covered permission button ignores taps, so those are always yours to answer.
- Always listening keeps the microphone on while Clicky runs (Android shows its green mic dot), and it hears everyone in the room. It ignores most talk that isn't meant for it, but not all. Turn off **just talk** to listen only while you hold the bubble.
- Android asks for screen-sharing consent each time Clicky is started, and some versions stop sharing when the phone locks. Clicky turns itself off when sharing ends.
