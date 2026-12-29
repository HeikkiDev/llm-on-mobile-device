# SPEC — Offline Real-Time Translator: on-device voice conversation translator (Android + iOS)

> Source of truth for the implementation. Written for a coding agent.
> Last verified against upstream sources: 2026-10-26 (download URL, redirect, Range support and no-auth verified with live requests) and 2026-10-28 (LiteRT-LM Kotlin/Swift multimodal API, Gemma 4 E2B audio capabilities). Model: **Gemma 4 E2B** from [`litert-community/gemma-4-E2B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) (the model's source of truth).
> The earlier text-only version of the app and its spec live on the `prototype` branch.

## 0. Simplicity first (read this before writing any code)

This is a **small, minimalist app**. Simplicity beats everything else, including "best practices" meant for large apps.

- **One module per platform.** Android: a single `:app` Gradle module. iOS: a single Xcode app target.
- **A handful of files.** Target ≤ 9 source files per platform (see §3). If you need more, justify it in the PR.
- **One state holder per app.** Android: one `AndroidViewModel`. iOS: one `@Observable` class. No repositories, use cases, interactors, mappers or "domain" layers.
- **No DI frameworks** (no Hilt, Dagger, Koin, Swinject). Construct objects directly.
- **No navigation library.** A few states of one screen (download, choose language, conversation, §8.1) plus sheets. Switch with a plain `if`/`when` on the state.
- **No extra libraries** beyond what is listed in this spec. No networking libraries (the one download uses the platform's built-in HTTP: `HttpURLConnection` / `URLSession`), no analytics, crash reporting, logging, image or audio libraries (recording, VAD, WAV and TTS use platform APIs only).
- **UI toolkit is fixed:** **Jetpack Compose** on Android, **SwiftUI** on iOS. No XML layouts, no UIKit views (except what SwiftUI needs implicitly).
- Prefer plain, readable code over abstractions. No interfaces/protocols with a single implementation.

## 1. Overview

### 1.1 Who it is for and what "done" feels like

The user is a Spanish-only speaker who works on construction sites in Spain. Their coworkers often come from **Pakistan** (Urdu, Punjabi, Pashto, Sindhi…) and other countries, and don't speak Spanish. The user uses an **Android** phone (iOS is built too, for the owner's testing).

The app lets the user and **one** coworker hold a fluid, spoken back-and-forth conversation, face to face, with the phone in the user's hand:

1. The user holds **"Hablo yo"** while speaking Spanish, the phone **says it aloud** in the coworker's language.
2. The user holds **"Habla él"** (or hands the phone over) while the coworker speaks his language, the phone **says it aloud in Spanish**.
3. Repeat. Typing remains available as a secondary option.

Success = the user can use it **without reading instructions, with gloves, in a noisy site, without internet**, and never has to pick the language again once it's set.

Design principles (in order): **big and obvious → few taps → fast feedback → forgiving**. Every screen must be usable by someone who doesn't read well: icons + short Spanish words + sound + haptics.

### 1.2 How it works

Everything runs **on-device** with **Gemma 4 E2B** through **LiteRT-LM** (Google AI Edge). The app needs internet **only once**, on first use, to download the model directly from Hugging Face; after that it works **offline forever**.

- **Voice input** for both sides, recognized and translated **on-device by Gemma 4 E2B's audio encoder** (same `.litertlm` file; no second model).
- **Spoken output** of each translation using the platform's **offline** system voices (Android `TextToSpeech`, iOS `AVSpeechSynthesizer`).
- **Automatic language detection** of the coworker's language from one spoken sentence, plus manual **search in a list**.
- **Remember the coworker's language** across launches and auto-select it (plus a short "recent languages" list).
- **Conversation view**: the current session's turns as bubbles (in memory only).
- **UI in Spanish (default) + English, from the system language** (issue #18). English system language → English UI; any other → Spanish. A top-bar button switches the UI between Spanish and English at any time (labelled with the language it switches to: "EN" / "ES"); the choice is kept across launches. Android 13+: the system per-app language (`LocaleManager`), older Android: stored in prefs and applied to the activity and view-model contexts. iOS: stored in `UserDefaults` (`uiLanguage`); strings are looked up in that language's `.lproj` (`Bundle.ui`) and the SwiftUI environment locale; `es.lproj` exists because the catalog's "EN" key has an explicit Spanish value. Only on-screen text is localized (labels, buttons, messages, dialogs, accessibility labels, microphone permission text, language names in the picker, app name: "Offline Translator" in English); the switch also sets **the user's language** (§9): Spanish UI → the user speaks and types Spanish, English UI → English; the coworker side is unchanged. The prompts (§6) take the user's language like any other. Android: `res/values/strings.xml` (Spanish) + `res/values-en/strings.xml`, `localeConfig` for the system per-app language setting. iOS: `Localizable.xcstrings` + `InfoPlist.xcstrings`, source language `es`, English translation.
- **Network rule:** the *only* network access in the whole app is the one-time model download (§2.1), from the pinned Hugging Face URL. Recognition, translation and speech are 100 % local and must work in airplane mode once the model is installed. No analytics, telemetry, update checks, crash reporting, fonts/images from the web, cloud speech or any other network call. Once a valid model is present, the app makes **zero** network requests.

### 1.3 Non-goals
- Cloud anything (speech, translation, voices).
- Persisted conversation history, accounts, sharing, settings screen.
- More than two people per conversation; group mode; continuous "always listening" mode; wake words.
- Split-screen / face-to-face rotated layout (decided: single orientation, the user holds the phone).
- Image/camera/OCR; `visionBackend` stays unset.
- Custom TTS engines or downloaded voice packs bundled in the app.
- Changing the user's own language (fixed: Spanish).
- No model updates, model choice, or second download source. No Play for On-Device AI packs / Play Asset Delivery and no Apple Background Assets (possible later, see §13).
- No NPU builds, no model conversion, no fine-tuning and no thinking mode.
- No cross-platform framework (no Flutter / KMP / React Native): two small native apps.

## 2. Model (verified)

Source of truth: the model card of [`litert-community/gemma-4-E2B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) (base model card: [`google/gemma-4-E2B-it`](https://huggingface.co/google/gemma-4-E2B-it)).

| Item | Value |
|---|---|
| Model | **Gemma 4 E2B instruction-tuned** (2.3B effective params, 5.1B with embeddings). Smallest Gemma 4 model; LiteRT-LM supports E2B and E4B. It is also the default model recommended by the Android litert-lm skill and the one used by the official LiteRT-LM iOS sample. |
| Hugging Face repo | [`litert-community/gemma-4-E2B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) |
| File to use | **`gemma-4-E2B-it.litertlm`** (Gemma 4 mobile quantization: mix of 2/4/8-bit weights) |
| Size | **2,481,831,936 bytes (~2.31 GiB / ~2.48 GB)**; the card still gives the older file's 2.58 GB |
| SHA-256 | `3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415` |
| Pinned revision | last change to the file: commit `ee5aff3ceb300961612fa38b314dd4ff8dfabea0` (2026-12-14, needs LiteRT-LM ≥ 0.19.0). **Download URL used by the apps:** `https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm` |
| License | **Apache-2.0**. The repo is **not gated** (no login, token or terms acceptance needed). Still: **never commit the model file to git** (2.5 GB). |
| Backends | **CPU and GPU** (both benchmarked on the card and listed in the skill). For the text model, both apps use the **GPU** and fall back to the **CPU** by themselves (§4.3). The audio encoder always runs on the CPU. |
| Context | Up to 32K tokens in LiteRT-LM per the card; this app caps the KV cache with `maxNumTokens = 4096` to bound memory. |

Do **not** use the other files in that repo: `gemma-4-E2B-it-gpu.litertlm` (not documented on the card; the card benchmarks the main file on GPU), `*-web.litertlm` / `*-web.task` (web builds), `*_Google_Tensor_G5/G6`, `*_Qualcomm_*`, `*_intel_*`, `*_NPU_Uncompiled*` (NPU builds).

**Performance and memory (model card; 1024 prefill + 256 decode tokens, context 2048, text only):**

| Device | Backend | Decode tok/s | Time to first token | Peak memory |
|---|---|---|---|---|
| Samsung S26 Ultra | CPU | 46.9 | 1.8 s | 1733 MB (CPU) |
| Samsung S26 Ultra | GPU | 52.1 | 0.3 s | 676 MB (CPU) |
| iPhone 17 Pro | CPU | 25.0 | 1.9 s | 607 MB |
| iPhone 17 Pro | GPU | 56.5 | 0.3 s | 1450 MB |

Main weights (~0.8 GB) stay in memory; the 1.12 GB of embedding parameters are memory-mapped. The audio encoder adds memory while loaded (§6.2). **Minimum RAM:** neither the card nor the LiteRT-LM docs state one. Google's AI Edge Gallery allowlist sets `minDeviceMemoryInGb: 8` for this model on Android → treat **8 GB RAM as the recommended minimum**; on smaller devices show a non-blocking warning (§4.5) instead of refusing to run. iOS: no official minimum; verify on the test device (§5.1).

**Android note from the card:** on supported Android devices Gemma 4 is also available through Android AICore as Gemini Nano, which the card calls the recommended path for production. Out of scope here (this project ships its own `.litertlm` via LiteRT-LM by design).

**Model updates:** because the apps download from the **pinned commit**, an upstream re-upload does not affect them. Moving to a new upload means changing revision, local name, size and SHA-256 together (§2.1), and every phone downloads the model again.

**Why the 2026-12-14 file** (`ee5aff3`, before: `6e5c4f1` of 2026-05-04, 2,588,147,712 bytes). Upstream lists: a fix for wrong digits on the GPU with float16 ([#3913](https://github.com/google-ai-edge/LiteRT-LM/issues/3913)), a new streaming audio encoder, the latest chat template and shared weights stored once (96 MiB of the saving). The whole file is 106,315,776 bytes (101.39 MiB) smaller. Compared on 2026-12-28 on a Mac M1 with LiteRT-LM 0.21.0, this app's prompts and the same synthetic recordings (108 speech turns, half of them with added noise; greedy, thinking off):

| | May | December |
|---|---|---|
| Turns with the key data right, GPU / CPU | 69 / 65 of 108 | 74 / 72 of 108 |
| Language detected, GPU / CPU | 32 / 33 of 42 | 32 / 30 of 42 |
| Clips without speech recognized, GPU / CPU | 11 / 12 of 12 | 12 / 12 of 12 |
| Lines with numbers copied exactly (1,341-token prompt), GPU / CPU | 31 / 60 of 60 | 60 / 60 of 60 |
| Speech turn, median total, GPU / CPU | 1.4 / 3.6 s | 1.2 / 3.6 s |

The voice difference is small and may partly be chance. Another heavy job was running on the Mac, so the times only serve to compare the two files. Our prompts are about 170 tokens, so the GPU fix matters little for one turn. Both files get typed numbers wrong about as often when they are written as words ("ochenta y cinco": about 14 of 32 wrong into Urdu and Arabic) and right as digits ("85": 32 of 32). Not compared: real voices, the iPhone, any Android GPU. The other measurements in this document were made with the May file.

**Fallback (only if the owner decides; §13):** the closest verified smaller LiteRT-LM files are `litert-community/Gemma3-1B-IT` → `gemma3-1b-it-int4.litertlm` (584,417,280 bytes) or `litert-community/gemma-3-270m-it` → `gemma3-270m-it-q8.litertlm` (304,005,120 bytes). Both are Gemma 3 (gated, Gemma Terms of Use; no native system role; **no audio encoder**), so voice input would stop working; switching would need a rethink. Keep file name, URL, size and SHA-256 in **one constants block per platform**.

### 2.1 Model provisioning: one-time download from Hugging Face

The app downloads the model itself on first use, straight from Hugging Face, and stores it in app-private storage. Nothing is bundled in the APK / `.app`.

Verified on 2026-10-26, and the headers again on 2026-12-28 for this revision, with anonymous requests (no token, no cookies):
- `GET <pinned URL>` → **HTTP 302** to a **signed, expiring** CDN URL (`*.cdn.hf.co`, `Expires=…`). Response headers on the 302 include `x-repo-commit: ee5aff3ceb300961612fa38b314dd4ff8dfabea0`, `x-linked-size: 2481831936`, `x-linked-etag: "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"` (= the SHA-256) and `accept-ranges: bytes`.
- The CDN honours **HTTP Range**: `Range: bytes=100-199` → **206** with `content-range: bytes 100-199/2481831936`. So resume works.
- No authentication is needed (the repo is not gated).
- Consequence: **always request the pinned `huggingface.co/.../resolve/<commit>/...` URL** and let the HTTP client follow the redirect. Never store or reuse the CDN URL (it expires); on every resume, start again from the pinned URL.

Constants (one place per platform, e.g. top of the downloader file):
```
MODEL_FILE       = "gemma-4-E2B-it-ee5aff3.litertlm"   // local name: carries the revision
MODEL_URL        = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/ee5aff3ceb300961612fa38b314dd4ff8dfabea0/gemma-4-E2B-it.litertlm"
MODEL_SIZE_BYTES = 2481831936
MODEL_SHA256     = "3bbd6af6e175fec302cf1a0ebbbf13a0dd15a446215e20abec980042d9f27415"
VERIFY_SHA256    = true   // one streaming hash after download; set false if it proves too slow on the test phone
```

Download rules (both platforms):
1. **Where:** Android `context.filesDir/gemma-4-E2B-it-ee5aff3.litertlm` (the litert-lm skill's **Path B**, "download at runtime into `filesDir`"; never `assets/`, never the APK). iOS `Application Support/gemma-4-E2B-it-ee5aff3.litertlm`, with `isExcludedFromBackup = true`.
2. **Model valid ⇔** the final file exists and its length `== MODEL_SIZE_BYTES`. On launch, check only the size (instant) and go straight to the app. The SHA-256 is computed **once**, right after a download, never on every launch.
3. **Free space before starting:** the file is written once (no import copy), so the need is `MODEL_SIZE_BYTES − bytesAlreadyDownloaded + 200 MB` margin, i.e. **≈ 2.7 GB free for a fresh download**. If not available, show "Libera unos X GB" and don't start.
4. **Cellular warning:** if the current network is metered/cellular (or "expensive" on iOS), show a dialog warning about the 2.5 GB download with *download anyway* / *wait for Wi-Fi*. No warning on Wi-Fi.
5. **Progress:** determinate progress bar + "1,2 GB de 2,5 GB". Throttle UI updates (e.g. every 1 % or 500 ms).
6. **Resume:** an interrupted download (no network, app killed, cancel) keeps its partial data and resumes from where it stopped on the next tap (Android: `.part` file + `Range`; iOS: resume data, falling back to restart).
7. **Completion:** verify size (and SHA-256 if enabled), then **atomically** move the temp file to the final name, then load the engine. On size/hash mismatch delete the temp file and show a "download corrupted, try again" error.
8. **Retry / cancel:** a *Cancel* button during download (keeps partial data), a *Retry* button on error. No automatic retry loops beyond the client's own redirect handling.
9. **Errors to surface in plain words:** no connection, HTTP error (show the code; 403/404/410/429/5xx → "model server unavailable, try later"), not enough space, corrupted file.
10. **Changing the model:** the local name, the `.part`, the iOS resume data and the engine caches all carry the revision. On launch the app deletes the model files and caches of any other version (~3.5 GB) before offering the download (on iOS also what a paused download left in `tmp`, and nothing else there), so an old partial download is never continued with the new file. Until the new model is downloaded the app can't translate.
11. **No other network code anywhere.** All networking lives in a single downloader file per platform (§10).

**Backgrounding (decision: foreground-only download with resume).** A 2.5 GB download takes minutes. The download runs while the app is open, the screen is kept awake during it (Android `View.keepScreenOn`; iOS `UIApplication.shared.isIdleTimerDisabled = true`), and the UI says to keep the app open. If the user leaves and the OS stops the app, the next launch shows the paused download with a *Resume* button. This is a one-time event, so we deliberately do **not** add a foreground service / WorkManager on Android or a background `URLSession` on iOS. Revisit only if on-device testing shows the foreground approach is unusable (§13).

**Developer shortcut (Android only, optional):** to avoid re-downloading 2.5 GB while iterating, the README may document copying a locally downloaded file with `adb` (§4.4). The app needs no code for this: it simply finds a valid file in `filesDir` and skips the download screen. No file-picker import.

## 3. Repository layout and app identity (keep it this small)

```
/
├── AGENTS.md
├── SPEC.md
├── README.md                  # build/run steps, first-run download, voices to install, requirements
├── .gitignore                 # must ignore *.litertlm, *.part, *.task
├── .github/workflows/
│   ├── android.yml            # CI: Android unit tests + assembleDebug
│   └── ios.yml                # CI: iOS build + tests on a macOS runner
├── scripts/                   # check.sh (what CI runs), ui-check.py (local emulator/simulator evidence)
├── android/                   # one Gradle project, ONE module
│   └── app/src/main/
│       ├── AndroidManifest.xml
│       ├── res/values/strings.xml       # Spanish strings (default); app_name = "Traductor Offline"
│       ├── res/values-en/strings.xml    # English strings (system language English); app_name = "Offline Translator"
│       ├── res/xml/locales_config.xml   # es, en
│       └── java/dev/heikki/translator/
│           ├── MainActivity.kt          # setContent { TranslatorTheme { TranslatorScreen() } }
│           ├── Theme.kt                 # MaterialExpressiveTheme setup
│           ├── Icons.kt
│           ├── TranslatorViewModel.kt   # the ONLY state holder: engine (+ audioBackend), download, turns, recorder/speaker orchestration, prefs
│           ├── ModelDownloader.kt       # the ONLY network code: resumable HTTP download + verify
│           ├── TranslatorScreen.kt      # all Compose UI (download, choose-language, conversation, picker, writing sheet, full-screen "Mostrar")
│           ├── Languages.kt             # §9 table + search + recents helpers
│           ├── Prompt.kt                # prompts A/B/C + parsers (pure functions, unit-tested)
│           ├── AudioRecorder.kt         # AudioRecord → VAD → WAV bytes; reports level and result via callback/Flow
│           └── Speaker.kt               # thin TextToSpeech wrapper: hasOfflineVoice, speak, stop, shutdown
└── ios/
    ├── Translator.xcodeproj
    └── TranslatorApp/
        ├── TranslatorApp.swift          # @main
        ├── TranslatorModel.swift        # @Observable: the ONLY state holder
        ├── ModelDownloader.swift        # the ONLY network code: URLSession download + verify
        ├── ContentView.swift            # all SwiftUI UI
        ├── Localizable.xcstrings        # UI strings: Spanish source, English translation
        ├── InfoPlist.xcstrings          # English NSMicrophoneUsageDescription
        ├── Languages.swift
        ├── Prompt.swift
        ├── AudioRecorder.swift
        └── Speaker.swift
```

`ModelDownloader`, `AudioRecorder` and `Speaker` are plain classes with a few functions that report through callbacks (or `Flow`/`AsyncStream`); they hold no UI state. The ViewModel / `@Observable` remains the only state holder. Turn state is a small sealed type: `Idle | Listening(side, level) | Translating(side) | Speaking(turnId)`. No model files live anywhere in the repo.

| | |
|---|---|
| Android `applicationId` / code package | `dev.heikki.translator` |
| iOS bundle ID | `dev.heikki.translator` (placeholder; set your own team and ID to run on a device) |
| App name (launcher / home screen) | **"Traductor Offline"** (English UI: "Offline Translator") |
| Xcode target / scheme | `Translator` |

iOS Info.plist: `NSMicrophoneUsageDescription` (Spanish; English in `InfoPlist.xcstrings`), `CFBundleDisplayName = Traductor Offline` ("Offline Translator" in `InfoPlist.xcstrings`), development region `es`, known regions `es`, `en`.

## 3.1 CI: two GitHub Actions workflows (build + tests only)

The repo has exactly two workflows in `.github/workflows/`. Both only run `scripts/check.sh` for their platform: compile the app and run the unit tests. **No distribution, signing, release, deploy or artifact-upload steps.**

- `android.yml`: on push to `main` and on pull requests touching `android/**`. Ubuntu runner, JDK 17, Gradle; runs `./gradlew testDebugUnitTest` and `./gradlew assembleDebug` in `android/`. Only JVM unit tests run in CI; instrumented tests (§11) need an emulator and are run locally.
- `ios.yml`: on push to `main` and on pull requests touching `ios/**`. `xcode-27` runner (macOS 27, Xcode 27 / iOS 27 SDK, Apple Silicon); picks an available iPhone simulator and runs `xcodebuild test -project Translator.xcodeproj -scheme Translator` with `CODE_SIGNING_ALLOWED=NO`. The `Translator` scheme must be **shared** (committed under `xcshareddata/xcschemes`) and include the unit-test target.
- Rules for both: no secrets, no model download (the model must never be fetched in CI), tests must pass without the model file. Keep the files short; no matrix builds, no caching tricks beyond the Gradle action.
- The network-scope grep checks from §10 run as unit tests so CI enforces them.

Agents can build and test both apps locally with the same commands the workflows use; CI is the safety net on each PR. Agents may also install and run the apps on the Android emulator and iOS Simulator. They must never download the model themselves (no `curl`, scripts, etc.), but letting the app perform its own first-run download on the emulator/simulator is allowed.

## 4. Android

Follow the official skill **[android/skills › device-ai/litert/litert-lm/SKILL.md](https://github.com/android/skills/blob/main/device-ai/litert/litert-lm/SKILL.md)** (and its `references/get-a-model.md`). Where this spec and the skill disagree on LiteRT-LM API usage, the skill + the [LiteRT-LM Android guide](https://ai.google.dev/edge/litert-lm/android) win; where they disagree on product scope (e.g. foreground-only download, single downloader file), this spec wins. Model delivery is the skill's **Path B** (runtime download into `filesDir`).

### 4.1 SDK and dependencies (verified 2026-10-26)

- `minSdk = 26` (LiteRT-LM AAR requires ≥ 24; 26 keeps things simple), `compileSdk = 37` and `targetSdk = 37` (Android 17); use an AGP version that supports API 37.
- Kotlin + Compose compiler plugin matching the Kotlin version. `litertlm-android` 0.21.0 carries Kotlin 2.4 metadata → use **Kotlin 2.4.x**.
- `ThinkingConfig`, `maxNumTokens`, `systemInstruction`, `audioBackend` and `Content.AudioBytes` exist in 0.21.0; `sendMessageStream` replaces the deprecated `sendMessageAsync`.
- `litertlm-android` 0.21.0 brings in `litert-ynnpack` and `litert-gpu`. Don't add `litert` next to them: it has the same classes and the build fails ([LiteRT-LM#5211](https://github.com/google-ai-edge/LiteRT-LM/issues/5211)).
- 0.21.0 also adds ModelSync, which can download model files. The app never calls it: `ModelDownloader` is the only network code (§10).
- Dependencies (Google Maven):

```kotlin
dependencies {
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.21.0")
    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.material3:material3:1.5.0-beta02")    // pinned above the BOM (1.4.0) for the Expressive APIs
    implementation("androidx.activity:activity-compose")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.10.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.10.0")
    // tests
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
}
```

If `1.5.0-beta02` causes problems, fall back to the BOM's `1.4.0` and keep only Expressive APIs that compile there. Do not add any other dependency without a reason in the PR.

### 4.2 Manifest

- Permissions, **exactly**: `INTERNET` (only for the one-time download), `ACCESS_NETWORK_STATE` (cellular/metered warning), `RECORD_AUDIO` (runtime permission, asked on the first mic press, §7.1). No `VIBRATE`, no `FOREGROUND_SERVICE*`, no `POST_NOTIFICATIONS`, no Bluetooth or storage permissions.
- `<queries><intent><action android:name="android.intent.action.TTS_SERVICE"/></intent></queries>` (Android 11+ package visibility, required to bind the system TTS engine). Not a permission.
- `android:usesCleartextTraffic="false"` (HTTPS only).
- GPU inference needs exactly the two `uses-native-library` entries from the skill inside `<application>` (`libvndksupport.so`, `libOpenCL.so`, `android:required="false"`). They are not permissions, and phones without them still install the app and use the CPU.
- `android:allowBackup="false"` (the 2.5 GB model must not go into Auto Backup).

### 4.3 Engine usage (align with the skill)

Use the skill's pattern (Steps 4, 5, 7):
- `Engine(EngineConfig(modelPath = <absolute path>, backend = Backend.GPU(), audioBackend = Backend.CPU(), maxNumTokens = 4096, cacheDir = app.cacheDir.path))`, then `initialize()` **on a single-thread executor**, never on the main thread. Show the loading state. `visionBackend` stays unset.
- **Backend choice, the same on both platforms:** GPU first, CPU if the GPU can't be used. `loadEngine` tries the GPU and accepts it only if it passes a **self-test**: one tiny turn with text and 1/3 s of silent audio ("Necesito agua" → Urdu), whose reply must contain "پانی" and only Arabic-script letters. Checking `initialize()` alone is not enough:
  - without OpenCL the engine can load and then fail on the first reply (Android skill, "Troubleshooting");
  - some GPUs answer with random words and no error ([LiteRT-LM#2611](https://github.com/google-ai-edge/LiteRT-LM/issues/2611), [#3879](https://github.com/google-ai-edge/LiteRT-LM/issues/3879));
  - a GPU driver can kill the whole process. So each attempt is counted in the preferences before it starts and cleared only when it works. **After 2 failed attempts in a row** the app goes straight to the CPU, until it is updated (Android: `lastUpdateTime`; iOS: build number). An attempt under way stops counting when the app leaves the screen, because the user or the system may close it there; on Android it counts again on return. On iOS an attempt cut short by the background is also made again on return.
- **Digits on the iPhone 17 Pro:** 15 sentences with quantities, times and dates, plus all of them as one text, into English and Urdu, on GPU and CPU: the GPU corrupted no digit. Both backends once turned "piso 11" into "first floor", and the CPU once wrote 10029 for 1029, so such mistakes also come from the model itself.
- **Open risk on the workers' Pixel 10a** (Tensor G4, Mali-G715): on that chip people report Gemma 4 E2B changing or repeating digits on the GPU with no error, while the CPU is right ([LiteRT-LM#2202](https://github.com/google-ai-edge/LiteRT-LM/issues/2202), seen up to 0.13.1, not checked on 0.21.0). The self-test can't catch it. **Check digits, 40+ turns and memory on a real Pixel 10a before releasing.** A likely cause is low precision (float16) at long contexts; Google fixed it in the model file this app now uses, not in the runtime ([#3913](https://github.com/google-ai-edge/LiteRT-LM/issues/3913)). Not checked on that chip. If the check fails: load the CPU engine only on Android.
- **iOS in the background:** Apple does not allow GPU work there. On leaving the app, the running translation or self-test is cancelled; on return the engine is loaded again and the same turn starts over by itself. `Engine.initialize()` can't be interrupted, but the self-test does not start until the app is back. On the CPU nothing is cancelled.
- **Stop while the engine loads** (after a memory release, on both platforms): the turn ends as soon as the engine is loaded, without translating.
- **Not covered:** a GPU that changes digits, or one that works in the self-test and fails later. That turn shows its error in the bubble, like any other failed inference.
- **YNNPACK stays off.** LiteRT-LM 0.21.0 ships it, but turns it off by itself for Gemma models, and on iOS for every model. Forced on (`ExperimentalFlags.enableYnnpack`) it was faster but used about three times the memory; numbers in §6.2.
- **Speed log:** each inference logs backend, time to first token, total time and tokens (tag `Translator`; iOS category `Engine`), never the text.
- One single-thread executor + `CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())` + `Mutex` owns the `Engine` and `Conversation`. Creation, streaming, `cancelProcess()` and `close()` all run on it.
- Store the engine only after `initialize()` returns. Close conversation before engine, each exactly once. Release in `onCleared` on the private scope (not `viewModelScope`).
- **Single-shot turns, not a chat:** for each turn, close the previous `Conversation` (if any) and create a new one with the turn's system instruction (§6.3), `SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0)` and `ThinkingConfig(enableThinking = false)`; send the user message (text, then audio as `Content.AudioBytes(wavBytes)`) and append streamed chunks to state. This keeps history out of the prompt and saves memory.
- Load the engine once at app start if a valid model file exists (size check, §2.1), or right after a successful download; keep it loaded for the lifetime of the ViewModel.

### 4.4 Downloading the model (`ModelDownloader.kt`)

Plain `java.net.HttpURLConnection` on `Dispatchers.IO`, launched from `viewModelScope`. No OkHttp, Ktor, Retrofit, DownloadManager or WorkManager:

1. `val part = File(filesDir, "$MODEL_FILE.part")`; `val done = part.length()`.
2. Free space: `filesDir.usableSpace >= MODEL_SIZE_BYTES - done + 200 MB`, else error.
3. Metered check: `ConnectivityManager.isActiveNetworkMetered` (or no active network → "no connection") → ask for cellular consent unless the user already accepted in this session.
4. `HttpURLConnection` to `MODEL_URL` (`instanceFollowRedirects = true`), `connectTimeout`/`readTimeout` ≈ 30 s, header `Range: bytes=$done-` if `done > 0`.
5. Response `206` → append to `part`; `200` → server ignored Range: truncate `part` and write from 0; anything else → error with the code. Write with a 1 MB buffer, check cancellation every chunk, report progress (throttled).
6. When `part.length() == MODEL_SIZE_BYTES`: if `VERIFY_SHA256`, stream the file through `MessageDigest.getInstance("SHA-256")` (state `Verifying`) and compare with `MODEL_SHA256`; on mismatch delete `part`. If `part.length() > MODEL_SIZE_BYTES` → delete and error.
7. `part.renameTo(File(filesDir, MODEL_FILE))` (same directory → atomic) → ViewModel loads the engine.
8. Keep the screen on while downloading/verifying.

**Developer shortcut (optional, skill Path A):**
```
adb push gemma-4-E2B-it.litertlm /data/local/tmp/model.litertlm
adb shell run-as dev.heikki.translator cp /data/local/tmp/model.litertlm files/gemma-4-E2B-it-ee5aff3.litertlm
adb shell rm /data/local/tmp/model.litertlm   # free 2.5 GB
```

### 4.5 Errors and low memory

- `initialize()` failure → error state with a "delete and download again" action; never close an engine whose `initialize` threw.
- Low-RAM warning: at startup read `ActivityManager.MemoryInfo.totalMem`; if below ~7.5 GB, show a one-line non-blocking warning on the download screen and in the app. Do not block download or loading.
- Stop: `conversation.cancelProcess()` on the executor.
- `onTrimMemory(TRIM_MEMORY_RUNNING_CRITICAL)` / `onLowMemory` → if idle, release the engine; reload lazily on the next turn.
- Catch exceptions from inference and show them in the bubble (§8.2); never crash.

## 5. iOS

### 5.1 Inference stack (verified)

**LiteRT-LM ships an official Swift API ("Early Preview")** — Swift Package `LiteRTLM` from `https://github.com/google-ai-edge/LiteRT-LM.git` (in SPM use **Exact Version `0.21.0`**; binary `CLiteRTLM.xcframework`). It reads the **same `.litertlm` file** as Android. Docs: [ai.google.dev/edge/litert-lm/swift](https://ai.google.dev/edge/litert-lm/swift), sample: `samples/ios_and_mac` in the LiteRT-LM repo (it loads exactly `gemma-4-E2B-it.litertlm`).

Caveats (be honest in the README):
- The Swift API is labelled **Early Preview**; APIs may change → pin the exact version.
- There is **no MediaPipe fallback** for this model. If LiteRT-LM Swift fails on device, stop and report.
- **Memory on iOS:** the card measures 607 MB (CPU) / 1450 MB (GPU) on iPhone 17 Pro (text only). If the system kills the app during load, the first remedy is Apple's `com.apple.developer.kernel.increased-memory-limit` entitlement; record it in the PR.
- If SPM resolution has Git LFS issues, follow the sample README (`GIT_LFS_SKIP_SMUDGE=1 xcodebuild -resolvePackageDependencies …`).
- The simulator is fine for UI but not for performance; the simulator build is arm64 only.

### 5.2 API usage

```swift
import LiteRTLM

let config = try EngineConfig(modelPath: path, backend: .gpu, audioBackend: .cpu(), maxNumTokens: 4096, cacheDir: cachesDir.path)
let engine = Engine(engineConfig: config)      // Engine is an actor
try await engine.initialize()

// per turn: fresh conversation
let conv = try await engine.createConversation(with: ConversationConfig(
    systemMessage: Message(systemInstruction, role: .system),
    samplerConfig: try SamplerConfig(topK: 1, topP: 1.0, temperature: 0.0),
    thinkingConfig: ThinkingConfig(enableThinking: false)))
// user message: prompt text, then Content.audioFile(wavPath); stream and append text chunks
// stop: try conv.cancel()
```

Hold the engine in the single `@Observable @MainActor final class TranslatorModel`. Run inference in a `Task`; keep a reference to cancel it and call `conversation.cancel()`. Backend: `.gpu` with the self-test and CPU fallback of §4.3. After `cancel()` a conversation can only be closed; the next turn creates a new one anyway.

### 5.3 Targets and settings

- **Minimum iOS 27.0**, Xcode 27+. Swift 6 language mode is fine; keep concurrency simple. All orientations allowed; layout comes from the available space (§8.2), never from `UIScreen.main`, device orientation, idiom or hardcoded sizes (iPhone Duo folds and unfolds mid-session).
- No `NSAppTransportSecurity` exceptions (HTTPS only). `URLSession` is used **only** in `ModelDownloader.swift`; no `Network` framework. The only SPM dependency is `LiteRTLM`.
- The model is **not** bundled in the app.
- Handle `didReceiveMemoryWarningNotification`: release engine if idle.
- Downloaded model in Application Support: set `isExcludedFromBackup = true` on the final file.

### 5.4 Downloading the model (`ModelDownloader.swift`)

Foreground `URLSession` (default configuration, delegate for progress) — no background session (§2.1):

1. Free space: `volumeAvailableCapacityForImportantUsage` on Application Support ≥ `MODEL_SIZE_BYTES + 200 MB`, else error.
2. Cellular: first attempt with `allowsExpensiveNetworkAccess = false`. If it fails with `networkUnavailableReason == .expensive`, show the cellular dialog; on consent retry with `allowsExpensiveNetworkAccess = true`.
3. `session.downloadTask(with: MODEL_URL)` (follows the 302), or `downloadTask(withResumeData:)` if resume data is saved. Progress throttled, published via the `@Observable` model.
4. Cancel → `task.cancel(byProducingResumeData:)`; on failure read `NSURLSessionDownloadTaskResumeData` from the error. Save resume data to `Caches/<MODEL_FILE>.resume`. If resuming fails, delete the resume data and restart from the pinned URL.
5. In `didFinishDownloadingTo`: check size, **move** it to `Application Support/gemma-4-E2B-it-ee5aff3.litertlm.part`; if `VERIFY_SHA256`, hash with CryptoKit `SHA256` in 1 MB chunks off the main actor; then move to the final name, set `isExcludedFromBackup = true`, load the engine.
6. `isIdleTimerDisabled = true` while downloading/verifying.

## 6. Model usage and prompts

### 6.1 Verified capabilities
From the Gemma 4 model card ([google/gemma-4-E2B-it](https://huggingface.co/google/gemma-4-E2B-it)) and the LiteRT-LM docs:
- E2B has a ~300M-param **audio encoder**; tasks: **ASR** (speech recognition) and **AST** (speech → translated text) "across multiple languages". Output is text only (no audio out → we use system TTS).
- **Max audio length: 30 s** per input. Input: **16 kHz, mono**; ~25 tokens per second of audio (30 s ≈ 750 tokens, fits in `maxNumTokens = 4096`).
- Prompt order: **text first, audio after** the text in the same user message.
- The litert-community card: "the Vision and Audio models are loaded on demand to further reduce memory consumption".
- **No per-language audio accuracy table is published.** Urdu/Punjabi/Pashto/Sindhi speech quality is **unverified** → milestone W5 is a real-world evaluation (§12).
- **W1 findings (Android emulator, CPU, LiteRT-LM 0.18.1):** 16 kHz mono PCM16 WAV via `Content.AudioBytes` works. Detection from clean clips was correct for en/es/hi/ro (~1 s); a voice turn takes ~2–2.5 s to the final translation; app PSS during a turn ≈ 1.6 GB. With a robotic input voice the model once looped forever on one syllable → the runaway guard in §6.4. The emulator's host-mic bridge drops audio, so recognition quality must be judged on a real phone (W5).

### 6.2 Engine config
- `audioBackend = CPU` on both platforms (§4.3, §5.2); `visionBackend` stays unset.
- Audio content: Android `Content.AudioBytes(wavBytes)`; iOS `Content.audioData(wav)`. Each recording is a **16 kHz, mono, 16-bit PCM WAV** kept only in memory (§7.1).
- **Single-shot conversations** (fresh `Conversation` per turn, no history in the prompt), thinking off, greedy sampling.
- **Backend:** GPU, or CPU when the GPU can't be used (§4.3). Target: **< 4 s from end of recording to start of spoken output** for a 5-second sentence; the end of recording is the release of the button plus 0.3 s (§7.1). MTP speculative decoding (GPU-only) is the next lever if it is still too slow. Not a hard gate.
- **Backends compared on a Mac** (M1, 16 GB, LiteRT-LM 0.21.0, 2026-12-22, a 3.5 s Spanish voice turn into Urdu; median of 3). It shows the trend only: the Mac's GPU path is WebGPU, not the phones' OpenCL or Metal. iPhone 17 Pro numbers are in README; **no Android phone has been measured**.

  | Backend | First token | Whole turn | Decode tok/s | Memory (footprint) |
  |---|---|---|---|---|
  | CPU (XNNPACK, default) | 0.78 s | 1.98 s | 30.1 | 383 MB |
  | CPU + YNNPACK (forced) | 0.66 s | 1.49 s | 46.8 | 1193 MB |
  | GPU | 0.53 s | 1.38 s | 39.9 | 590 MB |
- Memory: the audio encoder adds memory while loaded. Keep the low-RAM warning (§4.5).

### 6.3 Prompts (all in `Prompt.kt` / `Prompt.swift`, pure functions, unit-tested)

Gemma 4 has **native `system` role support**. The `.litertlm` file embeds the chat template and LiteRT-LM applies it, so pass instructions as `systemInstruction` (Android) / `systemMessage` (iOS) and never hand-build control tokens.

All prompts reference languages by their **English name** (what the model understands best), e.g. `Urdu`, `Punjabi`; a separate `scriptHint` (e.g. `Write Sindhi in Arabic script.`) is appended to voice and text prompts when the target needs a specific script.

**A. Voice turn, known languages (both directions)** — uses the card's official AST template. User message = this text, then the audio:
```
Transcribe the following speech segment in {SOURCE}, then translate it into {TARGET}.
When formatting the answer, first output the transcription in {SOURCE}, then one newline, then output the string '{TARGET}: ', then the translation in {TARGET}.
If there is no speech in the audio, output only: [SILENCE]
```
(a language's `scriptHint` goes before the last line)
- The user's turn: `SOURCE = Spanish`, `TARGET = <coworker language>`.
- Coworker's turn: `SOURCE = <coworker language>`, `TARGET = Spanish`.
- Parser `parseSpeechTranslation(raw, target) -> (transcript, translation)`: split at the first newline; strip the `"{TARGET}: "` label (case-insensitive, also accepts the native/Spanish name); clean with `cleanTranslation` (§6.5). If there is no newline/label, treat the whole output as the translation and the transcript as empty.
- System instruction: `You are a speech translation engine. Follow the requested output format exactly. Never add explanations. If the audio has no speech, output only: [SILENCE]`
- **Clips without speech** still reach the model: every hold is sent, because a quiet voice may stay under the VAD threshold. Without the `[SILENCE]` line the model repeated its own prompt or invented a sentence ("Puedo ayudarte"), on GPU and CPU. When the answer contains the marker or starts by repeating the prompt (`isNoSpeech`), the bubble is removed and the app says "No he oído nada".
  - Measured on a Mac with the app's model and prompts: 15 clips of silence and noise in 2 directions, and 59 of synthetic speech, mostly single words. Before: 0 of 30 recognized as silence. Now: 29 of 30 on the GPU and 30 of 30 on the CPU; real speech taken for silence: 1 of 59 on the GPU, 0 of 59 on the CPU.
  - The wording matters. `NO SPEECH` as the marker swallowed a spoken "No"; asking at the start of the prompt swallowed "Sí" and "Agua"; asking only once missed a third of the noises.

**B. Language detection** (one audio clip, coworker side). User message = this text, then the audio:
```
Identify the language spoken in this audio.
Answer with ONLY one code from this list, nothing else: {CODES}.
If the language is not in the list, answer: unknown
```
`{CODES}` = all codes from §9 (Spanish and English included); if the user's own language comes back, the user is told "Eso parece español. Pídele a tu compañero que diga una frase." ("That sounds like English…" in the English UI) and nothing is saved. Parser `parseDetectedLanguage(raw) -> Language?`: trim, lowercase, strip punctuation/quotes, take the first token, look it up (also accept English names). `unknown` / anything else → `null`.

**C. Typed text (secondary mode)** — always typed by the user, from the user's language (the UI language, §1) into the coworker's; never guessed:
```
You are a translation engine. Translate the user's text from {SOURCE} into {TARGET}.
Rules:
- Output ONLY the translation. No explanations, notes, quotes, labels, or the original text.
- Keep the meaning, tone, line breaks, numbers, names and emojis.
```
The result is always a user bubble ("Yo ⌨") and is spoken in the coworker's language. The writing sheet's field says which language to type in ("Escribe en español" / "Type in English").

### 6.4 Output limits
- Recording hard cap: **30 s** (model limit). At 25 s show "Termina la frase…", at 30 s stop automatically and process.
- Typed input limit: 1,000 characters.
- **Runaway guard:** while streaming, if the output exceeds 1,500 characters or its last 80 characters are one short pattern (period 1–20) repeating, cancel the inference and show "No he entendido, repite más despacio" with "Reintentar". `isRunaway(text)` is a pure, unit-tested function.

### 6.5 Thinking, sampling, post-processing
- **Thinking mode** must stay off: set `ThinkingConfig(enableThinking = false)` explicitly on both platforms and never pass `enable_thinking` via `extraContext`.
- **Sampling:** greedy (`topK = 1`, `topP = 1.0`, `temperature = 0`) for faithful, repeatable translations. If greedy output shows repetition loops on device, try the card's defaults (`temperature = 1.0, topP = 0.95, topK = 64`) and record it in the PR.
- **`cleanTranslation`** (unit-tested): trim whitespace; strip one leading label like `Translation:` / `{Target}:`; strip matching wrapping quotes. Nothing smarter.

## 7. Voice I/O

### 7.1 Recording ("hold to talk")
- **Hold** a mic button → haptic + "Escuchando…" + live level meter → speak → **release** to translate. Recording lasts while the finger is down, also if it slides off the button, and stops by itself only at 30 s. A pause never ends the turn, and noise never keeps it open.
- **The microphone must open fast** (people speak as they press): nothing slow between the press and the recording, and it is opened off the main thread. iPhone 17 Pro, real finger to recording: 0.24–0.31 s. Two things made it over 1 s there: SwiftUI's gestures report a held finger only after 0.78 s (UIKit's recognizer: 0.01 s), and setting the audio session's category on every press took 0.2–1.2 s with the screen frozen.
- Recording goes on for **0.3 s after the release** (`releaseTailMs`), because people let go on the last syllable.
- **A tap** (less than 0.5 s and no speech heard) sends nothing and says "Mantén pulsado para hablar". Same after the first press, which only asks for the permission.
- If the system cancels the touch (a call), it counts as a release: a recording can't be left running. **Leaving the app** discards the recording.
- The Android permission is asked only to start recording, never to stop a translation or the voice.
- **TalkBack, VoiceOver and keyboards can't hold a button:** for them one activation starts and the next one ends.
- Speech detection: a tiny energy-based VAD in the recorder (RMS per 30 ms frame vs an adaptive noise floor that follows the quietest frames and only adapts on non-speech frames; "speech" when 3 consecutive frames have RMS > max(floor × factor, minimum)). It never ends a recording; it only trims, and tells a tap from a short word. No ML VAD, no extra library. Constants are tuned in W5.
- A hold without detected speech is still sent for translation, because a quiet voice may stay under the threshold (§6.3 `[SILENCE]`). Language detection says "No he oído nada" instead: the model names a language even for silence.
- Trim leading/trailing silence before sending (fewer audio tokens = faster).
- Android: `AudioRecord` (`MediaRecorder.AudioSource.VOICE_RECOGNITION`, 16 kHz, mono, `ENCODING_PCM_16BIT`) on a background thread; write the 44-byte WAV header + PCM. Runtime permission `RECORD_AUDIO` requested on the **first mic press** (never at launch), with a Spanish rationale; if permanently denied, show a button to open app settings.
- iOS: `AVAudioEngine` input tap → `AVAudioConverter` to 16 kHz mono Int16 → WAV via `AVAudioFile`. `AVAudioSession` category `.playAndRecord`, options `[.defaultToSpeaker, .allowBluetoothHFP]`, mode `.default`. `NSMicrophoneUsageDescription` in Spanish ("Para escuchar lo que dices y traducirlo. El audio nunca sale del teléfono.").
- Recording and speaking are mutually exclusive: **pressing the other side's mic while the phone is speaking stops the speech immediately** and starts recording (barge-in), so TTS is never recorded. Pressing the button of the side that is being spoken just stops the speech.
- Audio is **never persisted**: the WAV lives in memory only until its turn ends, or longer only for "Reintentar" (§8.2).

### 7.2 Speaking ("auto speak-aloud")
- After each voice turn's translation completes, speak it automatically: coworker's language after the user's turn, Spanish after the coworker's turn. Each bubble has a **🔊 Repetir** button.
- Speech rate slightly slower than default (≈ 0.9×) for the coworker's language; normal for Spanish. Loudspeaker output (media stream).
- Leaving the app stops the voice, and a translation that ends while the app is away is not spoken.
- **Offline only.** Android: pick a `Voice` for the locale with `!isNetworkConnectionRequired` and without `KEY_FEATURE_NOT_INSTALLED`, and pass `KEY_FEATURE_NETWORK_SYNTHESIS = "false"`; if none exists, treat the language as "no voice". iOS: `AVSpeechSynthesisVoice(language:)`; `nil` → "no voice".
- Android engine: bind `TextToSpeech` to Google's engine (`com.google.android.tts`) whenever it is installed, else the phone's default; the voice installer intent targets that same engine. Emulator check 2026-11-20 (Android 17, Google TTS 2025-10): Urdu `ur-pk-x-cfn-local` and Sindhi `sd-in-x-end-local` are offline voices after their packs are downloaded (listed as `notInstalled` before); `sd-IN` reads Arabic-script Sindhi; `pa-in-*` reads Gurmukhi/Devanagari but returns ~silence for Shahmukhi; no Pashto or `pa-PK` voice exists. Diagnostic: `androidTest/…/VoiceDumpTest.kt` (local only).
- **No voice for the language** (expected for Punjabi, Pashto, Sindhi and others, §9): no error dialog. The bubble shows the translation **extra large** with a "Enséñale la pantalla 👀" hint and a **full-screen "Mostrar"** button (big text, white on black, max font size that fits) for the coworker to read. For Urdu-script languages, a `Language.fallbackVoice` may be set: **Punjabi-Pakistan → Urdu voice** (owner decision 2026-11-20). Used only when the language has no voice of its own. W5 confirms coworkers understand it.
- **Urdu on iOS → Hindi voice** (owner request 2026-12-21): Apple ships no Urdu voice (iOS 27 feature list), and the Hindi voice reads only Devanagari. When no Urdu voice is installed but a Hindi one is, a second single-shot inference translates the source text again, with prompt C, into Hindi with a `scriptHint` asking for words Urdu speakers from Pakistan understand (`Languages.standIn`). Only the voice uses it: the bubble keeps the Urdu text, so the two can differ in wording. Output that is not Devanagari is dropped and the screen is shown instead. Rewriting the Urdu translation in Devanagari was tried first and rejected: the model kept the Urdu script in 3 of 10 sentences or more. Measured on an iPhone 17 Pro: 13 of 13 sentences in Devanagari, ~0.75 s extra. Punjabi-Pakistan has no stand-in. W5: an Urdu speaker must confirm it is understood.
- **Voice matching:** a voice fits a language when its language subtag matches (`ur-IN` can speak `ur-PK`), preferring the exact region, then higher quality. Two exceptions: Punjabi (`pa-IN` / `pa-PK`) needs the exact region, so the two variants never mix; Arabic and Darija (`ar-SA`, `ar-MA`) accept any installed `ar` voice (`ar`, `ar-XA`, `ar-001`…).
- Voice availability is checked **on device at runtime** (neither Google nor Apple publishes a fixed list of offline voices): on launch, on returning to the app **and before speaking**. The last one matters: a voice can finish downloading after the user is back in the app, and without it Android stays silent until they leave and return (checked on the emulator, 2026-12-26). Show a small 🔇 icon next to languages without a voice in the picker.
- When the engine lists an offline voice for the coworker's language that is not downloaded yet, show "Falta la voz de <idioma> en el teléfono. · Instalar" (Android).
- Missing Spanish voice: on Android, offer "Instalar voz española" → `TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA` (system settings; the system downloads it, not this app). The README tells the owner to install the Spanish and Urdu voices once, on Wi-Fi.
- Haptics: light tick on record start, double tick on stop. Android `View.performHapticFeedback` (no `VIBRATE` permission); iOS `.sensoryFeedback`.
- If media volume < 40 %, show a dismissible chip "Sube el volumen 🔊", not shown again after "Vale" until the volume has been fine once. While it is on screen the volume is read every half second, so raising it takes the chip away (Android `AudioManager.getStreamVolume`; iOS `AVAudioSession.outputVolume`).

## 8. UX (Material 3 Expressive on Android, Liquid Glass on iOS)

Theming: Android `MaterialExpressiveTheme(motionScheme = MotionScheme.expressive())`, edge-to-edge, dynamic color on Android 12+ except for who speaks (below); verify every Expressive API against the pinned Material3 version and use the closest standard M3 component if one doesn't exist — do not invent APIs. iOS: `.glassEffect` / `.buttonStyle(.glass)` / `.glassProminent` on controls only, inside a `GlassEffectContainer`; don't stack glass on glass; respect Reduce Transparency.

**Color = who speaks, the same on both platforms:** blue for the user (`#0088FF`, dark `#0091FF`), orange for the coworker (`#FF8D28`, dark `#FF9230`), on the mic buttons, the bubbles (faint) and the language detection mic. White text and icons on the buttons. Not the wallpaper's colors: someone who changes phone must recognize the buttons without thinking.

### 8.1 States of the single screen
1. **Download** — shown whenever no valid model file exists; skipped entirely when it does. Spanish copy: the app needs to download a language model once (2.5 GB), then works without internet; Wi-Fi recommended; ~2.7 GB free; "Descargado de Hugging Face". Primary button to download (or resume, with bytes so far); while downloading a progress bar (Android `LinearWavyProgressIndicator`, iOS `ProgressView(value:)`) with "x,x GB de 2,5 GB", a "keep the app open" hint and *Cancel*; verifying/loading indicator; errors with *Retry* (if the model does not load, *Retry* opens the same file again, and deleting it is the second option); cellular consent dialog (§2.1 rule 4).
2. **Choose language** — shown only when no coworker language has ever been chosen:
   - Title: "¿Qué idioma habla tu compañero?"
   - Big primary button: **"🎤 Que hable él"** → detection flow (§8.3).
   - Secondary: **"🔍 Buscar en la lista"** → language picker.
3. **Conversation** — the main screen (everything below). The app opens directly here on every later launch with the remembered language.

### 8.2 Conversation screen (adaptive, usually held in portrait)
```
┌─────────────────────────────────────┐
│  Compañero: [ اردو  Urdu  ▾ ]  [🎤?] │  ← language chip (opens picker) + "Detectar"
├─────────────────────────────────────┤
│                                     │
│ ┌───────────────────────┐           │  coworker bubble (left, tonal):
│ │ ¿Dónde pongo el       │ 🔊         │   Spanish translation LARGE
│ │ cemento?              │           │   original transcript small below
│ │ سیمنٹ کہاں رکھوں؟        │           │
│ └───────────────────────┘           │
│           ┌───────────────────────┐ │  user bubble (right, primary):
│        🔊 │ سیمنٹ وہاں دیوار کے     │ │   translation LARGE (for coworker)
│           │ پاس رکھو               │ │   what the user said small below
│           │ Ponlo junto al muro   │ │
│           └───────────────────────┘ │
│                                     │
├─────────────────────────────────────┤
│ ┌───────────────┐ ┌───────────────┐ │
│ │      🎤        │ │      🎤        │ │  two huge buttons (≥ 120 dp tall,
│ │   HABLO YO    │ │   HABLA ÉL    │ │   ≈ half width each), distinct colors
│ │               │ │               │ │
│ └───────────────┘ └───────────────┘ │
│   ⌨ Escribir            🗑 Nueva     │  small secondary actions
└─────────────────────────────────────┘
```
- **Turn states shown on the active button** (and announced with sound/haptic): idle ("mantén pulsado") → *Escuchando…* (level meter, "suelta al acabar") → *Traduciendo…* (loading indicator; transcript streams into the new bubble) → *Hablando…* (tap to stop) → idle.
- **Turn hint:** after the user's translation is spoken, the **"Habla él" button gently pulses** (and vice versa). No automatic listening (noise would trigger it); one hold per turn.
- Only one turn at a time: while translating, both mic buttons are disabled except the active one's **Stop**. The languages can't be changed while recording or translating.
- The coworker's language can't be the user's: if switching the UI to English makes them equal, the app asks for the coworker's language (the saved one comes back with the UI language).
- The list auto-scrolls to the newest bubble. The newest bubble's translation uses the largest text style. User bubbles are labelled "Yo", coworker bubbles "Compañero".
- **Writing mode** (`⌨ Escribir`): a bottom sheet with a text field + "Traducir" (prompt C, §6.3). The result appears as a normal bubble and is spoken aloud like a voice turn.
- **Nueva** clears the in-memory conversation (confirm with a small dialog). The conversation is also lost when the app process dies — by design (privacy, simplicity).
- **Errors** in plain Spanish inside the bubble: "No he entendido, repite más despacio", "Falta permiso de micrófono". **Only the last message** has a "Reintentar" button: it repeats that same audio or text, kept in memory until the next turn or "Nueva", and only while both languages are the same.
- **Short notices** without a bubble ("No he oído nada", "Eso parece español…"): large bold text on a solid, inverted background for a few seconds, so they are seen at a glance in sunlight. In the middle of the screen on iOS, a snackbar at the bottom on Android.
- Screen kept on while the conversation screen is visible.
- Supports any orientation and display shape; controls reflow from the available width and height when the display resizes (when wider than tall, the mic buttons get more compact so the conversation keeps room).
- Accessibility: minimum 64 dp touch targets on primary actions (gloves), Dynamic Type / font scaling, TalkBack/VoiceOver labels in the UI language, live region announcement when a translation completes (once, not per token), content descriptions for 🔊/🎤 buttons, high contrast in sunlight (glass only on controls).

### 8.3 Language detection flow
Triggered from the "Choose language" state or the 🎤? button next to the language chip.
1. Sheet: "Pídele que diga una frase en su idioma" + a big mic (recording rules §7.1).
2. Run prompt B (§6.3). Show "Detectando idioma…".
3. **Detected:** the chip switches to that language (saved), a confirmation banner shows **native name large + Spanish name** ("اردو · Urdu — ¿Correcto?") with **"Sí"** and **"Cambiar"** (opens the picker with related languages first). The coworker can confirm by recognizing his language's native name.
4. **The same clip is then translated** with prompt A (coworker → Spanish) and added as the first bubble, so detection costs no extra turn.
5. **Not detected** (`unknown`/unparseable): "No lo he reconocido" + "Probar otra vez" / "Buscar en la lista".
6. Known ambiguity: spoken **Urdu and Hindi are nearly identical**; detection may return either. For Pakistan the script matters (Urdu = Perso-Arabic). The confirmation banner (native names in their own scripts) is the safeguard; the picker shows related languages (Urdu, Hindi, Punjabi) at the top after a detection.

### 8.4 Language picker
- Bottom sheet / sheet with a search field, matching **Spanish name, English name, native name or code**, accent-insensitive.
- Sections: **Parecidos** (only when opened from "Cambiar" after a detection: languages often confused with the detected one, from `Languages.related`), **Recientes** (last 5 used, most recent first) then **Todos** (alphabetical by Spanish name).
- Each language in **Recientes** has a ✕ that takes it off that list, without asking (it stays in **Todos**, and choosing it again puts it back). The one in use shows its ✓ instead and can't be removed.
- Each row: native name (large, own script) + Spanish name + 🔇 if no offline voice on this device.
- Selecting a language saves it and closes the sheet.

### 8.5 Persistence
- `coworkerLanguage` (code) — auto-selected on every launch.
- `recentLanguages` (up to 5 codes, comma-separated string).
- Nothing else: no conversation text, no audio. Android `SharedPreferences`, iOS `UserDefaults`.

## 9. Languages

The user's language follows the UI language (§1): **Spanish (`es`, voice `es-ES`)** by default, **English (`en`, voice `en-GB`)** with the English UI. Both are in the list; the picker hides the user's current one. The coworker list below is the default set; Gemma 4 claims 35+ languages out of the box and 140+ in pre-training but **Google publishes no per-language list** for text or audio, so quality marks are owner-verified in W5 and the list may be trimmed. Codes are BCP-47; `voice` is the locale requested from the TTS engine. Keep the list in one file per platform.

`Language(code, spanishName, englishName /*used in prompts*/, nativeName, voiceLocale, scriptHint /*optional output-script instruction, §6.3*/)`

| Group | Code | Español | English (prompt) | Native | Voice locale |
|---|---|---|---|---|---|
| South Asia | ur | Urdu | Urdu | اردو | ur-PK |
| | pa-Arab | Panyabí (Pakistán) | Punjabi (+ Shahmukhi script hint) | پنجابی | pa-PK¹ |
| | pa | Panyabí (India) | Punjabi (+ Gurmukhi script hint) | ਪੰਜਾਬੀ | pa-IN |
| | ps | Pastún | Pashto | پښتو | ps-AF¹ |
| | sd | Sindi | Sindhi (+ Arabic script hint) | سنڌي | sd-PK¹ |
| | hi | Hindi | Hindi | हिन्दी | hi-IN |
| | bn | Bengalí | Bengali | বাংলা | bn-BD |
| | ne | Nepalí | Nepali | नेपाली | ne-NP |
| | fa | Persa / Dari | Persian | فارسی | fa-IR¹ |
| Africa & Middle East | ar | Árabe | Arabic (Modern Standard) | العربية | ar-SA |
| | ary | Árabe marroquí (dariya) | Moroccan Arabic (Darija) | الدارجة | ar-MA¹ |
| | wo | Wolof | Wolof | Wolof | —¹ |
| | bm | Bambara | Bambara | Bamanankan | —¹ |
| | ha | Hausa | Hausa | Hausa | —¹ |
| | sw | Suajili | Swahili | Kiswahili | sw-KE¹ |
| | am | Amárico | Amharic | አማርኛ | am-ET¹ |
| | fr | Francés | French | Français | fr-FR |
| | en | Inglés | English | English | en-GB |
| Europe | ro | Rumano | Romanian | Română | ro-RO |
| | bg | Búlgaro | Bulgarian | Български | bg-BG |
| | uk | Ucraniano | Ukrainian | Українська | uk-UA |
| | ru | Ruso | Russian | Русский | ru-RU |
| | pl | Polaco | Polish | Polski | pl-PL |
| | pt | Portugués | Portuguese | Português | pt-PT |
| | it | Italiano | Italian | Italiano | it-IT |
| | de | Alemán | German | Deutsch | de-DE |
| | nl | Neerlandés | Dutch | Nederlands | nl-NL |
| | ca | Catalán | Catalan | Català | ca-ES |
| | sq | Albanés | Albanian | Shqip | sq-AL¹ |
| | ka | Georgiano | Georgian | ქართული | ka-GE¹ |
| | tr | Turco | Turkish | Türkçe | tr-TR |
| Asia | zh | Chino | Chinese (Simplified) | 简体中文 | zh-CN |
| | ja | Japonés | Japanese | 日本語 | ja-JP |
| | ko | Coreano | Korean | 한국어 | ko-KR |
| | vi | Vietnamita | Vietnamese | Tiếng Việt | vi-VN |
| | th | Tailandés | Thai | ไทย | th-TH |
| | id | Indonesio | Indonesian | Bahasa Indonesia | id-ID |
| | tl | Filipino (tagalo) | Filipino (Tagalog) | Filipino | fil-PH |

¹ Offline TTS voice probably **not** available on most phones (research 2026-10-28: no official evidence for Punjabi, Pashto, Sindhi, Wolof, Bambara, Hausa, Tamazight; uncertain for Persian, Darija, Swahili, Amharic, Albanian, Georgian; Urdu on Android after a download, none on iOS 27: see the Hindi stand-in, §7.2). The app never assumes: it checks at runtime (§7.2) and falls back to "show the screen".

Spanish (`es`) is not in the coworker list. Tamazight/Berber is excluded (no evidence of model or voice support). No default coworker language: first launch asks (§8.1).

## 10. Network scope, permissions and privacy

Android:
- Merged manifest requests **exactly** `INTERNET`, `ACCESS_NETWORK_STATE` and `RECORD_AUDIO` (check with `aapt2 dump permissions app-debug.apk` or `apkanalyzer manifest permissions`).
- Grep check (unit test reading the sources): `HttpURLConnection`, `java.net.URL`, `URLConnection`, `Socket` appear **only** in `ModelDownloader.kt`; `okhttp`, `ktor`, `retrofit`, `volley`, `DownloadManager`, `WorkManager`, `firebase`, `analytics` appear nowhere in `android/`. The only URL constant is `MODEL_URL` (grep `https://` in `android/app/src/main` → only that line).
- Speech recognition is Gemma (in-process). **No** `SpeechRecognizer` or `RecognizerIntent` anywhere (they can use cloud recognition) → part of the forbidden-symbols grep test.
- TTS: only offline voices with network synthesis disabled (§7.2). Grep check that `Speaker.kt` sets `KEY_FEATURE_NETWORK_SYNTHESIS`.

iOS:
- Grep check: `URLSession` appears **only** in `ModelDownloader.swift`; `NWConnection`, `import Network`, `SFSpeechRecognizer`, `SpeechAnalyzer` nowhere; the only `https://` string in `ios/TranslatorApp` is `MODEL_URL`.

Both:
- After the model is installed, the app makes no network request: with the model present, launch in **Airplane Mode** and run a full conversation (record, translate, speak, detect).
- Optional: watch traffic once (Android Studio Network Inspector / a proxy) on a launch with the model present → zero requests.
- README states: internet is used once to download the model from Hugging Face; everything else is offline; audio is processed on the phone and deleted right away; no data leaves the device.

**Privacy:** speech and text are never sent anywhere and never persisted (only the coworker language and recents are, §8.5). The single download request sends nothing but a standard HTTP GET to Hugging Face (which sees the IP address and user agent); no identifiers, no tokens. No analytics or crash reporting SDKs.

## 11. Testing and acceptance criteria

Unit tests (JVM / XCTest, no model):
- Prompt builders contain the right source/target English names, script hints and the audio instruction text; `isNoSpeech` recognizes the marker and leaves real words alone.
- `parseSpeechTranslation`: normal, missing label, label with native/Spanish name, extra blank lines, quotes, no newline.
- `parseDetectedLanguage`: exact code, uppercase, with punctuation, English name, `unknown`, garbage → null.
- `cleanTranslation` strips labels/quotes and leaves normal text untouched; `isRunaway` catches loops and leaves normal text alone.
- Languages: unique codes, every entry has all fields, search by Spanish/native/code, recents (dedupe, max 5, most recent first).
- VAD on synthetic PCM: a quick tap → "too short"; a short word and a long quiet hold are kept; a long pause keeps both parts; trims leading/trailing silence. WAV header bytes correct for N samples.
- Download: the `Range`/response-code decision (`206` append, `200` restart, other → error) and size validation, as small pure functions.
- Network scope (§10): permissions are exactly the three above; forbidden symbols absent.

Instrumented (Android, no model, local only): launches in the download state (strings read from resources, so it passes in Spanish or English); with a dummy file of the wrong size in `filesDir` it still shows the download state; permission set check.

Manual on device / emulator / simulator with the model (document results in the PR; `scripts/ui-check.py` automates part of it):
- First-run download on Wi-Fi completes: progress shown, size (+ SHA-256) verified, app appears. Interrupted download resumes from the same byte count (not 0), including after killing the app. Cellular warning on mobile data only; low free space blocks the download with a clear message. Relaunch with the model present skips the download screen instantly.
- Agents can exercise audio on the emulator/simulator through the Mac's microphone (emulator `-allow-host-audio`; Simulator uses the Mac mic) and `say -v Mónica "¿Dónde está el cemento?"`. Smoke tests only; real quality testing happens on the user's phone (W5).
- Spanish → Urdu → Spanish round trip in a quiet room, then with background noise.
- Detection: Urdu, Punjabi, Pashto, Arabic, Romanian, English speakers (or recordings) → correct or a sensible "unknown".
- Barge-in: pressing a mic while speaking stops the speech; TTS is never transcribed.
- Language persists across app kill/relaunch; recents order correct.
- No-voice language (e.g. Pashto) shows the large-text fallback without errors.
- Answers contain no thinking text and no chat-template tokens.
- **Airplane mode (model installed): full conversation (record, translate, speak, detect) works.**
- Latency per turn recorded (end of recording → first spoken word).

Acceptance criteria:
1. Both apps build from a clean checkout (`scripts/check.sh`) with no model file in the repo or the app bundle; unit tests pass locally and in CI.
2. First launch shows the download screen; the model downloads from the pinned Hugging Face URL with progress, free-space check, cellular warning, cancel/retry and resume, and is verified before use. A valid model on later launches skips the download.
3. First launch after the download asks for the coworker's language (detect or search); later launches open directly in the conversation with the saved language.
4. On the user's Android phone, in airplane mode: the user and a coworker complete a 10-turn spoken conversation using only the two big buttons.
5. Audio and conversation text are never written to persistent storage; network code is limited to the single downloader file per platform; Android permissions are exactly `INTERNET`, `ACCESS_NETWORK_STATE`, `RECORD_AUDIO` (§10).
6. The "Simplicity first" rules (§0) hold: one module/target, one state holder, one downloader file, no DI, no navigation library.
7. README explains: first use needs internet once for a 2.5 GB download, then the app is fully offline; source, licence and SHA-256 of the model; 8 GB RAM recommendation; voices to install; build steps.

## 12. Milestones

Done: the text translator base (Android A1–A5, iOS I1–I3, README D1; see the `prototype` branch) and the voice milestones below up to W4. Remaining work goes into `main`, one PR per milestone.

- **W0 — Identity & docs:** app/bundle ID, display name, Spanish strings, AGENTS.md, README, CI workflows.
- **W1 — Audio spike (Android first):** `audioBackend`, `AudioRecorder.kt`, prompt A, parser. WAV format confirmed. Measure CPU vs GPU latency and peak memory on the user's phone (or the closest device).
- **W2 — Conversation UI + TTS (Android):** conversation screen (§8.2), two buttons, bubbles, `Speaker.kt` with offline-voice selection and no-voice fallback, barge-in, haptics, hold to talk, writing sheet, "Nueva".
- **W3 — Languages, detection & persistence (Android):** §9 table, picker with recents and 🔇, first-launch choose-language state, detection flow (§8.3), persistence (§8.5), tests, network-scope tests.
- **W4 — iOS parity:** W1–W3 on iOS (`AudioRecorder.swift`, `Speaker.swift`, Liquid Glass styling), microphone permission, tests, CI green.
- **W5 — Field evaluation with the user (owner-driven):** real site, real coworkers. Record per language: detection right/wrong, translation understandable (yes/partly/no), voice available, latency. Tune VAD constants and speech rate; trim or mark languages that don't work. Results go into the README.

## 13. Risks and open questions

- **Speech quality for Pakistani languages is unknown.** Google publishes no per-language ASR/AST numbers for Gemma 4 E2B. Urdu is the most likely to work; Punjabi (Shahmukhi), Pashto and Sindhi are uncertain. Many Pakistani workers also understand Urdu → if a language fails in W5, the practical fallback is to use Urdu with that coworker.
- **No offline voices** for several languages (§9¹). Mitigation: the large-text "Mostrar" fallback. Coworkers who can't read would then be unreachable → W5 must check; Punjabi-Pakistan already falls back to the Urdu voice (§7.2).
- **Noise on site** may hurt recognition and the trimming of silence, but not when a recording ends (hold to talk); holding the phone closer is the documented tip. Platform noise suppression (`NoiseSuppressor`, iOS voice processing on the input node) may help — try in W5 before adding anything else.
- **Latency on CPU** (the fallback) might feel slow for a conversation.
- **Size and RAM:** 2.5 GB on disk, ~1.7 GB peak on Android CPU plus the audio encoder; 8 GB RAM recommended. Mid/low-end phones may be slow or get killed. The user's phone RAM is unknown.
- **Urdu/Hindi confusion** in detection (§8.3 step 6).
- **TTS reading the Spanish translation**: Gemma may output numbers, measurements or abbreviations ("3x4 m"); acceptable for now, revisit in W5.
- **Hugging Face availability / link stability:** the pinned `resolve/<commit>/` URL survives re-uploads, but not deletion of the repo/commit, gating, or HF URL changes; then first-run downloads fail (installed apps keep working). Mitigation: clear "server unavailable" error; ship an update with a new URL if needed. Never cache the signed CDN URL (§2.1).
- **Rate limits:** anonymous HF downloads are rate-limited per IP; HTTP 429 → clear message + Retry. No automatic retry loops.
- **Storage and data cost:** ~2.7 GB free needed, 2.5 GB kept; explicit cellular confirmation.
- **Interrupted downloads:** handled by resume; foreground-only means the user must keep the app open. Next step if unacceptable: Android foreground service / iOS background `URLSession` (owner's decision).
- **iOS LiteRT-LM Swift is Early Preview**; API churn risk. Pin versions.
- **GPU on Android is only as good as the phone's driver.** Known reports: random text on some GPUs (caught by the self-test) and a crash after about 40 turns on a Galaxy S24 Ultra with an old LiteRT-LM (0.12, [#4955](https://github.com/google-ai-edge/LiteRT-LM/issues/4955); open, not confirmed on 0.21.0; not caught). Check on the workers' phones before relying on it.
- **Material3 1.5.0-beta02** is a beta; Expressive APIs may change.
- **Licence:** Apache-2.0, not gated. The README and an "About" line credit Gemma (Google). The model is never committed to this repo.
- **Distribution:** store builds are small; listings must disclose the 2.5 GB first-run download. Play for On-Device AI packs and Apple Background Assets are out of scope.
- **Open questions for the owner:** app icon; the user's phone model (RAM, Android version ≥ 8.0); whether to keep the coworker's original transcript visible in bubbles (default: yes, small); whether "Habla él" should auto-arm after the user's turn in a quiet place (default: no).

## 14. References

- Android skill: https://github.com/android/skills/blob/main/device-ai/litert/litert-lm/SKILL.md
- LiteRT-LM: https://github.com/google-ai-edge/LiteRT-LM (release v0.21.0) · https://ai.google.dev/edge/litert-lm
- Kotlin guide (incl. multimodality, `audioBackend`, `Content.AudioBytes/AudioFile`): https://ai.google.dev/edge/litert-lm/android · Swift guide (`audioBackend`, `Content.audioFile`): https://ai.google.dev/edge/litert-lm/swift
- Model: https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm (download pinned to commit `ee5aff3ceb300961612fa38b314dd4ff8dfabea0`) · base card (sections "Audio" and "Audio and Video Length"): https://huggingface.co/google/gemma-4-E2B-it · https://ai.google.dev/gemma/docs/capabilities/audio · LiteRT-LM Gemma 4 page: https://ai.google.dev/edge/litert-lm/models/gemma-4
- Android `TextToSpeech` / `Voice`: https://developer.android.com/reference/android/speech/tts/TextToSpeech · https://developer.android.com/reference/android/speech/tts/Voice
- Android `AudioRecord`: https://developer.android.com/reference/android/media/AudioRecord
- iOS `AVSpeechSynthesizer`, `AVAudioEngine`, `AVAudioSession`: https://developer.apple.com/documentation/avfaudio
- Reference app: https://github.com/google-ai-edge/gallery
