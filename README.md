# Clicky for Android

![Clicky for Android demo: it sets a timer, starts a stopwatch and shows how to start one, on a real phone](android/docs/clicky-android-demo.webp)

Recorded on a real phone (Samsung Galaxy M30s, Android 11) and shown at 2× speed. 🔊 [Download the version with the voiceover and music](https://github.com/itsramananshul/heyclicky-android/raw/main/android/docs/clicky-android-demo.mp4) (MP4, 6 MB).

Clicky is an AI buddy that lives on your phone. It floats as a small bubble over whatever app you're in. Just talk to it: it sees your screen, answers out loud, and can use your phone for you.

- **Ask it to do something** ("set a timer for 3 minutes") and it does it. It opens the app, then taps, types and scrolls one step at a time until the job is done.
- **Ask it how** ("how do I start the stopwatch? show me") and a blue cursor flies over and points at exactly what to tap. After each tap, it shows you the next step.
- **No wake word.** It listens while it's on, so you just talk. Saying "hey clicky" first is fine but not needed.
- **Bring your own model.** It works with any OpenAI-compatible endpoint and any model that can see images.

This is an Android port of [Clicky](https://github.com/farzaa/clicky) by Farza. It's an unofficial community project by Anshul Raman, not made by the HeyClicky team. The official HeyClicky apps for Mac and Windows are at [heyclicky.com](https://www.heyclicky.com/).

## Install

1. Download the APK from the [latest release](https://github.com/itsramananshul/heyclicky-android/releases/latest) on your phone. It needs **Android 11 or later**.
2. Open it and allow your browser or file manager to install apps when Android asks.
3. You'll need an API key for an OpenAI-compatible endpoint with a vision model.

## Using it

1. Open Clicky. Allow **float over your apps** and **hear you**. Optionally turn on **tap for you** (so it can act for you) and **show that it's on**.
2. Under **your ai**, enter an OpenAI-compatible base URL (the app appends `/chat/completions`), an API key, and a model that accepts images.
3. Tap **start clicky** and accept Android's "share your screen" dialog.
4. In any app, just talk: "set an alarm for 6:30", "what does this button do?", "start the stopwatch". Clicky ignores speech that isn't meant for it, like you talking to someone else.

The bubble:

- **Say** "stop" to stop a task, or **tap** the bubble to stop anything, including a spoken answer. Clicky doesn't listen while it talks, so it never hears itself.
- **Tap** the bubble when it's idle to type a question instead.
- **Hold** the bubble to talk when **just talk** is off.
- **Drag** the bubble anywhere. It snaps to the nearest edge.

On Android 13 and later, a sideloaded app's **tap for you** switch is greyed out at first ("restricted setting"). Open Clicky's App info, tap ⋮ → **Allow restricted settings**, then turn it on.

## How it works

Clicky runs the same loop as the Mac app: you talk → it takes a screenshot → the AI looks at it → Clicky speaks, points or acts.

**Doing.** With **tap for you** on, each AI reply carries one action: tap, type, scroll, open an app, go back, go home, or wait for loading. Clicky does it, takes a fresh screenshot and asks again, until the AI says the task is done. A caption shows what it's doing. If it taps the wrong thing, the next screenshot shows it, and the AI corrects itself.

**Showing.** When you ask how to do something, it points instead of acting. It watches for your tap, then points at the next step.

Talking mid-task counts as feedback on that task. Touching the screen while Clicky is acting hands control back to you.

**Staying in charge.** The AI is told never to do the final step that sends, posts, buys, pays, deletes or changes account settings, and never to answer a permission prompt. It points at those and leaves the tap to you. That's an instruction, not a guarantee, so watch what it does. Some things are enforced on the phone itself:

- Clicky won't type into password fields.
- Android ignores taps on permission buttons while Clicky's overlay is up.
- Clicky stops a task it's doing after 30 actions, and a task it's showing you after two minutes without a tap.

**Privacy.** Clicky hides its own bubble for the instant it grabs a frame, so the AI sees only your app. It takes screenshots only while it is answering you or working on a task. Frames between questions are dropped, never stored or sent. Speech recognition prefers the phone's on-device recognizer and listens only while Clicky is on.

**Speed.** Each step is one round trip to the AI. With `qwen3.8-flash` a step takes about 2–3 seconds. Clicky asks the model to skip hidden reasoning (`reasoning_effort: "none"`), and drops that setting if the endpoint rejects it. Steps Clicky carries out itself show a caption instead of speaking, so they don't wait on text-to-speech.

## Known limits

- **Some apps hide all overlays.** Android Settings, banking apps and a few others hide third-party bubbles to stop tapjacking, so the bubble disappears there. Screens marked secure (passwords, some banking views) show up black in the screenshot.
- **Taps are only as accurate as the model.** On Clock and YouTube, `gemini-4-argon`, `qwen3.8-flash` and `deepseek-v4.1-flash` hit the right controls, and fix a miss on the next step. Small, packed keys like a calculator keypad are often missed by one key.
- **Typing into some apps needs Android 13 or later.** On older versions, some text fields (YouTube's search box, for one) refuse text set through accessibility.
- **Permission prompts are always yours.** Android hides overlays over them, and a covered permission button ignores taps.
- **The mic stays on while Clicky runs.** Android shows its green mic dot, and Clicky hears everyone in the room. It ignores most talk that isn't meant for it, but not all. Turn off **just talk** to listen only while you hold the bubble.
- **Screen sharing needs your OK each time.** Android asks every time Clicky starts, and some versions stop sharing when the phone locks. Clicky turns itself off when sharing ends.

## Build it yourself

You need JDK 21 and the Android SDK (platform `android-37.2`).

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds can also call a plain-HTTP proxy on your computer (`10.0.2.2`, `localhost`). Release builds use HTTPS only.

A signed release build reads its key from `android/keystore.properties` (git-ignored, with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`). Without that file, `assembleRelease` makes an unsigned APK.

```bash
./gradlew assembleRelease   # app/build/outputs/apk/release/
```

## From the Mac app to Android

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

It keeps the Mac app's prompt voice, its `[POINT:x,y:label]` tag and its `#3380FF` blue cursor, and adds action tags for doing tasks.

## Code map

All Android code is in [`android/app/src/main/java/dev/clicky/android/`](android/app/src/main/java/dev/clicky/android/).

| File | What it does |
|------|---------|
| `ClickyOverlayService.kt` | The foreground service at the centre of the app. Owns the bubble, the cursor overlay, screen sharing, voice and the step loop: screenshot → AI → point, act, or finish. |
| `ScreenCaptureSession.kt` | Mirrors the screen at about 1280px. Keeps only the newest frame, and encodes a JPEG on request once the screen has been still for a moment. |
| `ClickyAccessibilityService.kt` | "Tap for you": taps and swipes, types (never into password fields), and goes back or home. |
| `AppLauncher.kt` | Opens an installed app by the name the AI gives (`[OPEN:clock]`). |
| `VoiceInput.kt` | Speech recognition for always-listening and hold-to-talk. Restarts between sentences and pauses while Clicky speaks. |
| `HeardSpeech.kt` | Strips an optional "hey clicky" and spots "stop"-type phrases. |
| `CursorOverlayView.kt` | The blue cursor's curved flight, its label, the target pulse and the caption. |
| `BuddyBubbleView.kt` | The bubble: tap, hold, drag, and its idle, listening, thinking and speaking looks. |
| `TypeQuestionPanel.kt` | The "ask clicky" text box over the current app. |
| `ClickyVoice.kt` | Text-to-speech. |
| `VisionChatClient.kt` | The OpenAI-compatible `/chat/completions` call with the screenshot. |
| `CompanionPrompt.kt` | The system prompt, the reply-tag parser, and mapping screenshot positions to the screen. |
| `ClickySettings.kt` | The saved AI endpoint and the "just talk" switch. |
| `MainActivity.kt` | The setup screen: permissions, talking, AI endpoint, start and stop. |
| `ClickyColors.kt`, `Dimensions.kt` | Colours shared by the setup screen and the overlays, and `dp` conversion. |

## Credits and license

Clicky was made by [Farza](https://x.com/farzatv) and released under the MIT license; see [LICENSE](LICENSE). This port keeps that license. The original Mac app's source is still in this repo (`leanring-buddy/` and `worker/`, described in [CLAUDE.md](CLAUDE.md)), and upstream lives at [farzaa/clicky](https://github.com/farzaa/clicky).

For HeyClicky on your computer, get the official apps for [Mac](https://www.heyclicky.com/for-mac) and [Windows](https://www.heyclicky.com/for-windows).
