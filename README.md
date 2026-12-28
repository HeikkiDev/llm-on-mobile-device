# Offline Real-Time Translator

| Android | iOS |
|:---:|:---:|
| <img src="docs/screenshot-android.png" alt="Offline Real-Time Translator main screen on Android, with Urdu as the partner language and the Hablo yo and Habla él buttons" width="300"> | <img src="docs/screenshot-ios.png" alt="Offline Real-Time Translator main screen on iOS, with Urdu as the partner language and the Hablo yo and Habla él buttons" width="300"> |

A minimalist **on-device voice translator** for Android and iOS, for two people talking face to face. It runs **Gemma 4 E2B** locally with [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM) (GPU with automatic CPU fallback, thinking off).

- Two big buttons ("Hablo yo" / "Habla él"): speak, and the phone translates and reads the translation aloud. Speech recognition and translation run on the phone with Gemma 4 E2B's audio encoder; the other person's language is detected automatically and remembered between uses. The UI is in Spanish, or in English when the phone is set to English.
- Internet is used **once**, on first launch, to download the model (~2.5 GB) from Hugging Face. After that the app is fully offline (works in airplane mode).
- No analytics, telemetry or any other network call. Audio is processed on the phone and never written to disk.
- Extra permission: microphone (Android `RECORD_AUDIO`, iOS `NSMicrophoneUsageDescription`), asked on the first mic press.
- Install the Spanish voice (and the other person's, e.g. Urdu) once, on Wi-Fi: Android *Settings → Accessibility → Text-to-speech output → Speech Services by Google → Install voice data*; iOS *Settings → Accessibility → Spoken Content → Voices*. On Android the app's **Instalar** button opens the same screen (Google's engine is used whenever it is installed, even if the phone's default engine is another). Google offers **Urdu (Pakistan)** (~61 MB) and **Sindhi (India)**, which also reads Arabic-script Sindhi; there is no Pashto or Pakistani Punjabi voice, so Pakistani Punjabi is read by the Urdu voice (same script, Urdu accent). iOS has no Urdu voice: on iPhone, Urdu is spoken by the Hindi voice, from a second translation made only for it, while the screen shows the Urdu text. Languages without an offline voice are shown in large text instead.

> **Status:** work in progress. See [`SPEC.md`](SPEC.md) (source of truth).

## Apps

| Platform | Folder | Stack | Requirements |
|---|---|---|---|
| Android | `android/` | Kotlin, Jetpack Compose, Material 3 Expressive | `compileSdk`/`targetSdk` 37 (Android 17), `minSdk` 26, JDK 17+ |
| iOS | `ios/` | Swift, SwiftUI, Liquid Glass | iOS 27, Xcode 27 |

**Devices:** 8 GB RAM recommended; ~2.7 GB free storage for the first download.

### iPhone Duo

The iOS app is ready for [iPhone Duo](https://developer.apple.com/iphone-duo/prepare/): it resizes cleanly when the phone folds or unfolds (outer ↔ inner display) and keeps the conversation, recording and speech going mid-resize.

- Built with the iOS 27.1 SDK; all orientations are allowed, so the app can take any shape.
- Layout comes from the available space (`GeometryReader`, width vs height), never from `UIScreen.main`, device orientation, idiom or hardcoded sizes. When the space is wider than tall, the two mic buttons get more compact so the conversation keeps room.

<img src="docs/screenshot-iphone-duo.png" alt="Offline Real-Time Translator unfolded on the iPhone Duo simulator, with the Urdu language chip on top and the Hablo yo and Habla él buttons side by side" width="600">

To try it: Xcode 27.1 → iPhone Duo simulator (iOS 27.1). In Xcode 27 the Simulator app is **DeviceHub**; pick *iPhone Duo* there. Quitting DeviceHub shuts the simulator down.

## Model

| | |
|---|---|
| Model | [`litert-community/gemma-4-E2B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) → `gemma-4-E2B-it.litertlm`, revision of 2026-12-14 (`ee5aff3`) |
| Size | 2,481,831,936 bytes |
| SHA-256 | `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415` |
| Licence | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) (not gated). Gemma is provided by Google. |

The model is downloaded by the app at runtime and is **never** committed to this repo or bundled in the apps.

## First run

1. Open the app. It shows a download screen (2.5 GB, Wi-Fi recommended, ~2.7 GB free space needed).
2. Tap **Download** and keep the app open. On mobile data it asks first. Cancelled or interrupted downloads resume where they stopped.
3. The file is checked (size and SHA-256), loaded, and the translator appears. Later launches go straight to the translator, fully offline.

If an app update changes the model, the old file is deleted and the app shows the download screen once more: update on Wi-Fi, because it can't translate until the new model is downloaded.

The only network request the apps ever make is that download (`ModelDownloader.kt` / `ModelDownloader.swift`). Your text and audio are never sent anywhere and are not stored: the conversation lives in memory, and only the languages you used are remembered. If the last sentence could not be translated, its audio or text is kept in memory for **Retry** until the next sentence or **New**.

If the model fails to load, tap **Retry** first: it opens the same file again, offline. Deleting it means downloading 2.5 GB again.

## Build and run

**Android** (Android Studio, or the command line with JDK 17+ and the Android SDK):

```sh
cd android
./gradlew assembleDebug        # build
./gradlew testDebugUnitTest    # unit tests
./gradlew installDebug         # install on a connected device or emulator
```

**iOS** (Xcode 27 on Apple Silicon): open `ios/Translator.xcodeproj`, pick the `Translator` scheme and run. From the command line:

```sh
cd ios
xcodebuild -scheme Translator -destination 'generic/platform=iOS Simulator' build
xcodebuild test -scheme Translator -destination 'platform=iOS Simulator,name=<iPhone simulator>' CODE_SIGNING_ALLOWED=NO
```

To run on a physical iPhone, set your own team and bundle ID (the one in the project is a placeholder) in the target's Signing settings.

## Measurements on a real device

iPhone 17 Pro (12 GB, iOS), LiteRT-LM 0.21.0, 2026-12-22, median of 5. Text: a 9-word sentence. Voice: a 3.5 s Spanish clip into Urdu.

| | GPU (used) | CPU |
|---|---|---|
| Model size on disk | 2.59 GB | 2.59 GB |
| Memory (footprint) | 600–650 MB | 370 MB |
| Time to first token, text / voice | 0.06 s / 0.25 s | 0.34 s / 0.72 s |
| Whole turn, text / voice | 0.24 s / 0.86 s | 0.77 s / 2.22 s |
| Tokens per second | 67 | 27 |
| 50 turns in a row | no error, steady memory, 67 → 49 tok/s | not run |

The app starts speaking when the turn ends; the time the system voice takes to start is not measured. **No Android phone has been measured yet** (the target is the Pixel 10a). Every translation logs its speed, never its text ("Turn on GPU: first token … ms, total … ms, … tokens"):

- **Android, in the app:** `adb logcat -s Translator:I`.
- **Android, GPU against CPU:** install the app and its test with `./gradlew installDebug installDebugAndroidTest` in `android/`, put a clip in the app's `files/smoke/es.wav` (16 kHz mono WAV, with `adb push` and `run-as dev.heikki.translator cp`), then run it with `backend gpu` and again with `backend cpu`. Results are in `adb logcat -s AudioSmoke`; add `-e repeat 10` to look for crashes after many turns.

  ```bash
  adb shell am instrument -w -e class dev.heikki.translator.AudioSmokeTest -e backend gpu dev.heikki.translator.test/androidx.test.runner.AndroidJUnitRunner
  ```
- **iPhone:** Console.app, filter by subsystem `dev.heikki.translator`. To force the CPU, launch the app from Xcode with the arguments `-gpuFailures_1 2` (the `1` is the build number).

## Known limits

- **Big first download:** 2.5 GB from Hugging Face, foreground only (keep the app open). If Hugging Face removes or gates the file, new installs can't download it; installed apps keep working.
- **Memory:** 8 GB RAM recommended; on smaller phones translation can be slow or the app may be closed by the system. A warning is shown.
- **GPU or CPU:** the apps try the GPU when they load the model and switch to the CPU by themselves if it is missing, fails or gives a wrong answer to a short test. The CPU is slower. After two failed attempts the GPU is not tried again until the app is updated.
- **Numbers on the Pixel 10a:** its GPU is reported to change digits with this model and older LiteRT-LM versions. Not checked yet on 0.21.0 ([SPEC.md](SPEC.md) §4.3).
- **Voice input:** hold the button while speaking, release to translate; up to 30 s per turn.
- **Typed input:** up to 1,000 characters.
- **Output:** capped at 1,500 characters; longer or looping output is cancelled ("No he entendido").
- **No history:** each turn is translated on its own; earlier turns are not sent to the model.
- **Quality:** a small on-device model; translations can be imperfect, especially for long or idiomatic text.
- **iOS:** LiteRT-LM for Swift is an early preview; the simulator build is arm64 only (Apple Silicon Macs).

## Docs

- [`SPEC.md`](SPEC.md): full specification and milestones (source of truth).
- [`AGENTS.md`](AGENTS.md): rules for coding agents.

## Testing on emulator / simulator

Besides unit tests, the apps are checked end to end on the Android emulator and the iOS Simulator by driving the real UI from the command line, so coding agents can do it too:

- **Android:** `adb` (`uiautomator dump` to read the screen, `input tap` / `input text` to interact, `screencap` for screenshots).
- **iOS:** [AXe](https://github.com/cameroncooke/AXe) for UI interaction (`describe-ui`, `tap`, `type`, `screenshot`), plus `xcodebuild` or Xcode's MCP server (`xcrun mcpbridge`) for building, running and logs.

The app performs its own first-run model download there; nothing fetches the model separately. Details in [`AGENTS.md`](AGENTS.md).

## CI

GitHub Actions build the apps and run the unit tests (`.github/workflows/android.yml`, `.github/workflows/ios.yml`). They never download the model.
