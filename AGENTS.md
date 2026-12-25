# AGENTS.md

**Project:** "Traductor Offline" (Offline Real-Time Translator), a voice conversation translator for a Spanish-only speaker (or English, when the UI is switched to English) and one coworker, forked from the minimalist on-device translator app. Runs Gemma 4 E2B
(`gemma-4-E2B-it.litertlm` from `litert-community/gemma-4-E2B-it-litert-lm`, 2,588,147,712 bytes) locally with LiteRT-LM, GPU backend with automatic CPU fallback (SPEC.md §4.3), thinking off; its audio encoder recognizes and translates speech, and system offline voices speak the result.
On first use the app downloads the model once from Hugging Face (pinned commit URL in SPEC.md §2.1); after that it is offline forever.
Two native apps in this repo: `android/` (Kotlin + Jetpack Compose) and `ios/` (Swift + SwiftUI).

**Source of truth:** [`SPEC.md`](SPEC.md). Read it fully before coding. Follow its milestones (W0–W5) in order.
App/bundle ID and Android code package: `dev.heikki.translator`. UI strings: Spanish (default) + English, picked from the system language, then switchable with the EN/ES button in the top bar (SPEC.md §1); Android `res/values{,-en}/strings.xml`, iOS `Localizable.xcstrings`. Add every new UI string in both languages; on iOS, text kept in a String uses `String(localized: "…", bundle: .ui)` so the in-app switch applies.

**Hard constraints**
- Network is used ONLY for the one-time model download, and all network code lives in one file per platform (`ModelDownloader.kt` / `ModelDownloader.swift`). Translation is 100% local and must work in airplane mode. No analytics, telemetry, SDKs or any other network call.
- Android permissions: exactly `INTERNET` + `ACCESS_NETWORK_STATE` + `RECORD_AUDIO`. Speech recognition is Gemma only: no `SpeechRecognizer`/`SFSpeechRecognizer`/`SpeechAnalyzer`; TTS uses offline voices only. iOS asks only for the microphone (`NSMicrophoneUsageDescription`, no speech-recognition key). Download with plain `HttpURLConnection` (no OkHttp/WorkManager/DownloadManager); iOS with plain `URLSession`.
- Never commit or bundle model files (`*.litertlm`, `*.part`, `*.task`); the model is ~2.6 GB (Apache-2.0, not gated). URL, name, size and SHA-256 live in one constants block per platform; don't swap models silently.
- Model download: agents must never fetch the model themselves (no `curl`/`wget`/`huggingface-cli`/scripts), and CI never downloads it. Agents may build, install and run the apps on the Android emulator / iOS Simulator; letting the app perform its own first-run download there is allowed.
- Platforms: Android `compileSdk`/`targetSdk` 37 (Android 17), `minSdk` 26. iOS deployment target 27.0, built with Xcode 27.
- Android UI: Jetpack Compose with Material 3 Expressive. iOS UI: SwiftUI with Liquid Glass.
- Android LiteRT-LM code must follow the official skill (model delivery = its Path B, runtime download into `filesDir`):
  https://github.com/android/skills/blob/main/device-ai/litert/litert-lm/SKILL.md

**Simplicity first**
- One Gradle module (`:app`) and one Xcode target. A handful of files per platform.
- One state holder per app (one `AndroidViewModel`; one `@Observable` class). No DI frameworks, no clean-architecture layers, no navigation library, no single-implementation interfaces.
- Don't add dependencies beyond those in SPEC.md. Don't invent APIs: verify against the skill and official LiteRT-LM docs.

**Verifying on emulator / simulator (local only, never in CI)**

Drive the real app UI, read the screen from the accessibility/UI tree (take coordinates from it, never guess them from a screenshot), and take screenshots as evidence. Uninstalling the app deletes the downloaded model; the next launch downloads it again through the app.

Start with `scripts/ui-check.py ios|android [scenario ...|all]` (scenarios: `translate`, `stop`, `airplane`, `kill-verifying`, `cellular`, `low-space`; see its header; builds, installs, drives the app, writes screenshots, UI trees and a PASS/FAIL `summary.md` to the gitignored `evidence/`; exit code 0 only if every check passed). It needs the model already installed by the app and the partner language picked once. Add a scenario there for any flow you check by hand more than once; use the commands below for anything it does not cover yet.

*Android emulator* (`ADB=~/Library/Android/sdk/platform-tools/adb`; JDK from Android Studio: `JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"`)
- Start: `~/Library/Android/sdk/emulator/emulator -avd <avd> -no-snapshot-save -no-boot-anim` (list AVDs with `-list-avds`), then wait until `$ADB shell getprop sys.boot_completed` is `1`. Stop with `$ADB emu kill`. The emulator draws the app's animations on the CPU, which can make a translation take minutes: before a test run `$ADB shell settings put global animator_duration_scale 0`, and afterwards `settings delete global animator_duration_scale`.
- Install and launch: `./gradlew installDebug` in `android/`, then `$ADB shell am start -n dev.heikki.translator/.MainActivity` (`am force-stop` to restart).
- Read the UI: `$ADB shell uiautomator dump /sdcard/ui.xml && $ADB shell cat /sdcard/ui.xml` (use `text`, `content-desc` and `bounds`).
- Interact: `$ADB shell input tap <x> <y>`, `input text "Hello%sworld"` (`%s` is a space; tap the field first), `input keyevent KEYCODE_BACK`.
- Screenshot: `$ADB exec-out screencap -p > file.png`. Logs: `$ADB logcat -d`.
- Model files: `$ADB shell run-as dev.heikki.translator ls -l files` (the `.part` size shows download progress).
- Airplane mode: `$ADB shell cmd connectivity airplane-mode enable|disable`.

*iOS Simulator*
- Build, test, run: `xcodebuild` (see `.github/workflows/ios.yml`), or Xcode's MCP server (`xcrun mcpbridge`). For the MCP, enable Xcode → Settings → Intelligence → "Allow external agents to use Xcode tools", then call `XcodeOpenWorkspace` on `ios/Translator.xcodeproj` first so Xcode asks for approval. Its `DeviceInteractionInstallAndRun`, console output and crash logs are useful.
- Interact with [AXe](https://github.com/cameroncooke/AXe) for everything (every command needs `--udid <UDID>` and a booted simulator): `axe describe-ui` (JSON tree), `axe tap -x <x> -y <y>` or `axe tap --label "Translate"`, `axe type "<text>"` (tap the field first), `axe swipe`, `axe button home`, `axe screenshot --output file.png`. Right after a cold boot, label taps can time out; retry or use coordinates. Use `--tap-style physical` on taps (the default style may not focus a `TextEditor` or fire glass buttons). Before typing, turn off autocorrect: `xcrun simctl spawn <UDID> defaults write com.apple.Preferences KeyboardAutocorrection -bool NO` (same for `KeyboardPrediction`, `KeyboardAutocapitalization`, `KeyboardCheckSpelling`). If typing doesn't reach a field, `xcrun simctl pbcopy` and tap Paste. Check copy with `xcrun simctl pbpaste <UDID>`; Dynamic Type with `xcrun simctl ui <UDID> content_size accessibility-extra-extra-extra-large`.
- Don't use Xcode MCP's `DeviceInteractionSynthesize` for input: it can tap (`t x y`) and wait (`w <s>`) but can't type, and it reports `Crashed` when the app is relaunched outside its session.
- Microphone: `xcrun simctl privacy <UDID> grant microphone dev.heikki.translator` skips the permission alert; the simulator records from the Mac's input device.
- Boot / relaunch: `xcrun simctl boot <UDID> && xcrun simctl bootstatus <UDID> -b`, `xcrun simctl launch|terminate|uninstall <UDID> dev.heikki.translator`.
- Voice input on emulator/simulator: start the emulator with `-allow-host-audio`, then run `$ADB emu avd hostmicon` after boot (otherwise the app records silence); the Simulator uses the Mac mic. The mic buttons record while held: `$ADB shell input swipe <x> <y> <x> <y> 4000` or `axe touch -x <x> -y <y> --down --up --delay 4`. Play speech on the Mac with `say -v Mónica "…"` during the hold. The emulator mic bridge drops audio, so it is for smoke tests only; judge recognition quality on a phone.

**CI:** two workflows in `.github/workflows/` (`android.yml`, `ios.yml`) only run `scripts/check.sh` (build + unit tests, SPEC.md §3.1). No release, signing or distribution steps. Keep them green.

**The one command:** `scripts/check.sh [android|ios|all]` builds and runs the unit tests without the model. CI runs exactly this, so run it before claiming a task done. It does not cover the emulator/simulator and airplane-mode checks; use `scripts/ui-check.py` (above) for those.

**Done means:** `scripts/check.sh` passes locally and in CI (builds without the model present), network-scope and airplane-mode checks in SPEC.md §10–§11 pass.

**No proof, not done.** A change is not done, and a PR is not ready, until its description shows evidence that it works, using `.github/pull_request_template.md`: CI green, the `summary.md` of `scripts/ui-check.py` on both platforms for any change the app's behaviour can show, plus screenshots or logs for every manual check, each saying what was done and what was seen. Anything not verified is listed as such, with the reason; never tick a box you did not check. "Tests pass" alone is not proof of a UI, download, engine or platform-behaviour change.
