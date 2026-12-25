# Offline Translator review

Baseline `705f224`. Scope includes both native clients, first-run model delivery, voice and text turns, background transitions, user settings, permissions and the checks in CI. The field setting matters. Reading the wrong turn aloud or hiding an error behind the keyboard can matter as much as the speed of inference.

## Findings and changes

| Priority | Observed behavior in the baseline | Branch behavior and checks |
|---|---|---|
| High | In both state holders, Retry removed the selected error but replayed whichever input was most recent. That could be a different speaker or a different language pair. | Keep an input for a failed turn only. Validate identity, failure and both language roles in the UI and the state holder. Test stale IDs, cleared inputs, changed languages and reverse direction in both Turn test suites. |
| High | Android ignored the result of selecting the offline TTS voice. Removal of a language pack after scanning could leave an unintended voice selected. | Abort before submitting any text if voice selection fails. Keep the network flag off. The OS speech engine still has to honor its API contract. |
| High | A mic activated through accessibility could stay active without a pointer release. CPU translation or voice lookup could also finish while the conversation was hidden. | Cancel listening and stop speech on backgrounding. Gate new playback on visibility. Test permission prompts, calls, lock and app switching on hardware. |
| Medium | Android stored a draft using saved instance state. Both platforms could show conversation text in app previews. | Exclude the writing field from the Compose save registry. Disable Android Recents screenshots on API 33+ and cover the inactive iOS conversation, editor and full-screen translation. Android recreation can discard unsent text. This does not block user-initiated screenshots. |
| Medium | An oversized Android partial counted as complete for cellular consent, then got deleted and downloaded again. Android trusted any HTTP 206 offset. iOS waited until completion to reject excess data. | Validate usable length and exact Android suffix before append. Reject oversized responses, including when total length is unknown. Check the SHA-256 before installation as before. Keep iOS model staging out of backup and disable shared cookies, URL credentials and cache for downloads. |
| Medium | After an engine load error the only action deleted a 2.6 GB file. Android also exposed raw engine messages. | Offer offline Retry first and show localized errors. Deletion remains available. |
| Medium | Android Stop during a typed turn could request mic access. Changing the UI language could also leave both participants speaking the same language. | Only request access to start recording. Hold the language pair stable during recording and translation. If the stored partner matches the user, show language selection and preserve the stored preference for switching back. |
| Performance | Every playback triggered a full scan for every supported language. Dismissing a low-volume warning lasted only until the next turn. | Scan on startup and return to the app. Check volume separately on playback. Respect dismissal until a normal volume is observed. |
| Performance | WAV creation processed each sample separately, with extra whole-clip copies on Android. | Append contiguous trimmed PCM. Cover negative samples, slice boundaries and empty buffers with tests. |

## Privacy boundaries

- Download access exposes IP address and normal request metadata to the model host and its delivery network. The pinned digest authenticates the completed file. Subsequent launches intentionally check length only, relying on the private app sandbox. A same-size damaged file can pass that fast check.
- The observed Android debug merged manifest requests Internet, network state, microphone and an AndroidX app-private signature permission. Backup and cleartext are disabled. The launcher, Compose debug test activity and permission-protected profile installer receiver are exported. Check release packaging separately.
- Keyboard, accessibility services, installed speech providers and OS snapshots are outside the model sandbox. The application cannot certify an arbitrary installed provider. Users can copy text and people nearby can hear playback.
- Clearing the conversation drops application references. Managed memory, framework buffers and inference caches do not provide a secure erasure guarantee. The apps do not implement a history database.
- Code-scope tests find accidental use of known networking symbols. They cannot establish zero traffic from native libraries, system services or third-party providers.

## Device checks required before release

1. **Privacy** — use synthetic phrases. Try pointer and screen reader activation, switch apps while recording, while loading a voice, during playback and after typing a draft. Inspect the microphone indicator, speaker and task preview. Return and check for surprise playback. Repeat with the screen locked.
2. **Turn identity** — force a failed turn, then a different successful one. Confirm the old button disappears. Retry after switching languages and after cancelling the following turn. Stop a typed translation before granting mic access.
3. **First run** — check unmetered, cellular, interrupted, low-space and cancelled transfers, including a complete partial offline. Power-cycle during verification. Check the iOS backup exclusion after install. Check for network traffic on a later cold launch.
4. **Readability** — use a small screen, largest font, TalkBack or VoiceOver and a right-to-left partner. Check long paragraphs, missing voices, the keyboard, sunlight and large gloves. Test a reduced-motion setting.
5. **Performance and accuracy** — measure release-to-first-word, peak memory and battery temperature across at least 40 turns on the intended phones, including CPU fallback. Test noisy speech, quantities and safety instructions with a bilingual reviewer. Compare the Urdu screen and iOS Hindi stand-in separately. Never rely solely on a generated translation for a safety-critical instruction.

No model file or recorded conversation is needed for unit tests. Follow AGENTS.md for UI checks on a provisioned device. Record the device, OS, commit, test steps and observed result for each check.

## Local performance evidence

These are isolated Linux OpenJDK 21 microbenchmarks against `705f224` with Kotlin 2.4.10. They exclude Android ART, audio hardware, speech provider IPC, model inference and UI work. Timing is sensitive to concurrent build load. Allocation counts use the JVM thread allocation counter.

| Operation | Baseline median | Changed median | Bytes allocated before → after |
|---|---:|---:|---:|
| Match all 39 languages against a synthetic voice list | 206 µs | 198 µs | 16,971 → 9,344 |
| Trim and encode 5 seconds of PCM | 2.21 ms | 0.18 ms | 480,268 → 160,276 |
| Trim and encode 30 seconds of PCM | 14.73 ms | 1.64 ms | 2,880,268 → 960,276 |

Voice comparison used 200 seeded lists of 0–255 voices, with identical choices in all 7,800 cases, eight warmups and 15 alternating runs. WAV output matched byte for byte at 0, 1, 16, 480, 16,000, 80,000 and 480,000 samples with random offsets where possible. Timings use 11 runs of five encodes per size after warmup. The benchmark includes the baseline trim copy and excludes microphone capture.
