# JAMZ!!! — Claude Code Project Guide

## What This Is
Personal Android music player fork of [Gramophone](https://github.com/FoedusProgramme/Gramophone) (GPL-3.0). Built for a large curated FLAC library (~39,500 tracks, ~349GB) with meticulous metadata. Owner is Clay — an analytically strong non-coder who directs AI to build.

## Identity
- **App ID:** `com.clayboi.player` (debug: `com.clayboi.player.debug`)
- **Namespace:** `org.akanework.gramophone` (kept for upstream merge compatibility)
- **GitHub:** `clayboicardi/JAMZ` (branch: `beta`)
- **Language:** Kotlin 100%, mixed Jetpack Compose + XML layouts with Fragments
- **Build:** Gradle 9.4.1 / AGP 9.2.1, Kotlin DSL; min SDK 23, target + compile SDK 37
- **Submodules:** `media3` (nift4/media fork, `gramophone` branch), `hificore/src/main/cpp/libusb-cmake`, `hificore/src/main/cpp/farbot`
- **Optimization target:** Pixel 10 Pro XL on Android 17 — the only device that matters for tuning; Clay listens over Bluetooth LDAC and USB, no Android Auto

## Environment
Paths below are the laptop's (Windows user `clayboicardi`), where this tree was last built and verified (Dec 2026). The desktop (user `chawo`) has not been set up for this tree yet; on any other machine discover the real paths (`android info`, `where adb`) instead of trusting these.
- **Project path:** `C:\Users\clayboicardi\Projects\JAMZ`
- **Android SDK:** `C:\Users\clayboicardi\AppData\Local\Android\Sdk` — needs Platform 37, build-tools 37.0.0, CMake 3.22.1 and the NDK AGP asks for (28.2.13676358 when this was written) for hificore's native code. Install missing pieces with `android sdk install cmake/3.22.1 ndk/28.2.13676358`
- **ADB:** `C:\Users\clayboicardi\AppData\Local\Android\Sdk\platform-tools\adb.exe` (on PATH)
- **JDK:** Temurin JDK 21 at `C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot` (the folder name changes with updates). NOT JBR — JBR causes TLS/SSL issues with Gradle. The laptop's system-wide `JAVA_HOME` points at a JDK folder that does not exist, so set it in the shell that runs Gradle
- **Shell setup for Gradle (PowerShell):** `$env:JAVA_HOME = 'C:\Program Files\Eclipse Adoptium\jdk-21.0.13.10002-hotspot'; $env:ANDROID_HOME = 'C:\Users\clayboicardi\AppData\Local\Android\Sdk'`. `ANDROID_HOME` is required: the included media3 build does not read the root `local.properties`
- **Primary device:** Pixel 10 Pro XL, serial `58081FDCQ000EB`
- **Secondary device:** Pixel 7 Pro (family member testing)

### Signing keys and what is on the phone
- **`com.clayboi.player.debug`** (debug and daily builds, the one in use since Dec 2026) is signed with the laptop's debug keystore, `C:\Users\clayboicardi\.android\debug.keystore` (certificate SHA-256 starts `29:6B:06:AC`). Android will not update an app across signing keys, so the desktop must copy that file to `C:\Users\chawo\.android\debug.keystore` before it builds, or its builds will not install over the phone's copy
- **`com.clayboi.player`** 0.10 (March 2026), the old install, was uninstalled on Dec 1, 2026 at Clay's request; its settings, EQ presets and saved queue went with it (they could not be copied out: it was a non-debuggable release build). It was signed with Clay's own release key (`CN=Clay, OU=Clayboi`, SHA-256 starts `3C:69:91:7E`), not a debug key. That key only matters again if a build under the plain `com.clayboi.player` ID is wanted (the `AKANE_RELEASE_*` properties in `package.properties`). A copy of the old APK is kept in `Edit Logs/device-verify-2026-12-01/`

## Build & Deploy
```bash
# Daily driver (use this on the phone): R8 + baseline profile, not debuggable (no StrictMode),
# arm64-only, signed with the debug key under the .debug app ID -> installs over a debug build
# and keeps all data
./gradlew :app:assembleDaily
adb -s 58081FDCQ000EB install -r app/build/outputs/apk/daily/JAMZ-*-daily.apk

# Debug build (only when debugging: debuggable, unoptimized, StrictMode on)
./gradlew :app:assembleDebug
adb -s 58081FDCQ000EB install -r app/build/outputs/apk/debug/JAMZ-*-debug.apk

# Launch
adb -s 58081FDCQ000EB shell am start -n com.clayboi.player.debug/org.akanework.gramophone.ui.MainActivity

# Submodule init (first time or after clean)
git submodule update --init --recursive

# Build prerequisites (all gitignored, so a fresh clone or worktree lacks them)
# package.properties in the repo root with: releaseType=SelfBuilt
# local.properties in the repo root with: sdk.dir=C:/Users/clayboicardi/AppData/Local/Android/Sdk
# ANDROID_HOME and JAVA_HOME set in the shell (see Environment)
```

## Architecture Quick Reference
```
app/src/main/java/org/akanework/gramophone/
├── logic/                     # Core app logic
│   ├── GramophoneApplication.kt
│   ├── GramophonePlaybackService.kt
│   ├── GramophoneExtensions.kt
│   ├── comparators/           # Sorting
│   ├── ui/                    # Logic-layer UI utilities
│   └── utils/                 # Shared utilities
└── ui/                        # Presentation layer
    ├── MainActivity.kt
    ├── MediaControllerViewModel.kt
    ├── Compose.kt
    ├── adapters/              # List/grid adapters
    ├── components/            # Custom views (PlayerBottomSheet, LyricsView, etc.)
    └── fragments/             # Screen fragments
```

## Workflow Rules
1. **One change at a time.** Each modification small enough to test independently.
2. **Build and verify after every change.** Install APK and confirm on device.
3. **Read source files before modifying.** Never guess how a component works.
4. **Commit after each working change** with a clear descriptive message.
5. **Explain what changed and why** in plain English.
6. **Edit logs** go in `Edit Logs/` directory — read existing logs at session start, write new one at session end.

## Tool Usage Priorities
1. **API/library lookups:** Context7 first, then web search
2. **Upstream Gramophone reference:** GitMCP to search `FoedusProgramme/Gramophone`, or fetch raw GitHub URLs (`https://raw.githubusercontent.com/FoedusProgramme/Gramophone/refs/heads/beta/[filepath]`)
3. **Complex planning:** Sequential Thinking MCP before writing code
4. **On-device testing:** Google's Android CLI (`android`, with the android-cli skill): `android layout` for the UI tree with tap coordinates (add `--no-idle` while the full player is animating), `android screen capture` for screenshots, `android analyze <apk>` for R8/optimization details, `android sdk` for SDK packages. Plain `adb` for installs, input, logcat and `dumpsys`. On Windows run `android` from PowerShell: under Git Bash its network calls fail with "Unable to establish loopback connection"
5. **GitHub remote ops:** GitHub MCP for commits, branches, PRs

## Hard Rules — Never Do These
- Don't modify the media3 submodule unless explicitly asked
- Don't remove existing features without asking
- Don't change minimum SDK version without a reason (it follows upstream; Clay is fine with any minimum)
- Don't introduce new external dependencies without discussing tradeoffs
- Don't batch multiple changes into one commit
- Don't use bare `assembleDebug` — always `:app:assembleDebug`

## Current State (Update This Section Each Phase)
**Phase:** 5+ — YouTube Music streaming integration
**Next feature:** NewPipe Extractor v0.26.0 integration for YT Music search/playback
**Reference architecture:** OuterTune (local + streaming hybrid, Kotlin/ExoPlayer)
**Research doc:** `JAMZ-streaming-research.md` in project root
**Completed features:** Custom branding, 5-band hardware EQ, 31-band parametric EQ, visualizer, spring animations, sectioned search, blurred album art backgrounds
**On the phone:** daily build `0.11.b4af8e6` (Dec 1, 2026), verified on-device: notification/lock-screen/earbud controls, both EQs, rotation, playlists, queue restore, Bluetooth LDAC output. See the Dec 2026 entry in `Edit Logs/`
**Open:** USB DAC signal-chain reading (postponed, the DAC is rarely used) and the optional USB DAC native-sample-rate feature that depends on it

## Parametric EQ Architecture
The 31-band parametric EQ was built in Sessions 1-4 (see `Session Blueprints/HANDOFF-EQ-SESSIONS-1-4.md`).
- **DSP:** `BiquadFilter.kt` → `ParametricEqProcessor.kt` (Media3 BaseAudioProcessor, TDF-II biquads)
- **Pipeline position:** ReplayGain → ParametricEQ → Visualizer Tee → AudioTrack
- **Config:** `ParametricEqConfig.kt` (immutable data classes, JSON serialization, SharedPreferences)
- **UI:** `ParametricEqActivity.kt` + `FrequencyResponseView.kt` + `activity_parametric_eq.xml`
- **Mode toggle:** `eq_mode` preference: `"simple"` = hardware EQ, `"parametric"` = software EQ
- **Thread safety:** `AtomicReference<EqConfig?>` for UI→audio thread handoff
- **Crossfade:** cos/sin energy-preserving crossfade (~10ms) when switching presets (>3 bands changed)
- **ProGuard:** Keep rules in `app/proguard-rules.pro` for all EQ classes
- **ANR fix:** `allowDiskAccessInStrictMode` wraps all disk I/O in onCreate + `window.decorView.post {}` defers 31-band grid creation and BiquadFilter instantiation to after activity transition completes
- **StrictMode pattern:** Any new Activity must wrap SharedPreferences and layout inflation disk I/O with `allowDiskAccessInStrictMode` (from `GramophoneExtensions.kt`), otherwise debug StrictMode dialogs cascade into ANR
- **Startup:** `GramophoneRenderFactory` calls `ParametricEqProcessor.loadSavedConfig()` — the processor must not depend on the EQ screen having been opened
- **Format changes:** DefaultAudioSink calls `configure()` for the next stream *before* draining the old one through the processors. `onConfigure()` must not touch state `queueInput()` uses; switch format-dependent state in `onFlush()`, and never consult an inner processor's `isActive()` (it reflects the *pending* config) from `queueInput()`
- **Mode gating:** hardware EQ runs only when `eq_enabled && eq_mode != parametric`; on mode change call `EqEffectWrapper.refreshMode()` — don't call `setEnabled(false)` (it persists the user's switch)
- **Tests:** `ParametricEqProcessorTest` (Robolectric) pins sample-rate changes, int/float switches mid-drain, reset, Nyquist bypass, passthrough, crossfade, startup load

## Key Learnings (Hard-Won)
- Gradle: `:app:assembleDebug` not bare `assembleDebug`
- JAVA_HOME: Must be Temurin JDK 21, not JBR (TLS issues)
- Configuration cache: Keep enabled
- Upstream source reading: Raw GitHub URLs only (API auth fails, blob URLs return HTML)
- Large code insertions: 200+ lines work best as single edit operations
- Git submodule: Must init before first build
- package.properties: Must exist with `releaseType=SelfBuilt`
- **Foreground service (Android 13–17):** the system *does* refuse background FGS starts on 13+ (lock-screen/notification play after the FGS stopped, BT media keys with the process dead). Never throw from `onForegroundServiceStartNotAllowedException` — post `FgsFailedNotification` instead. Android 17 blocks audio/audio focus without a visible activity or running FGS, so the service keeps the FGS for the 10 min max after pausing (`DEFAULT_FOREGROUND_SERVICE_TIMEOUT_MS`)
- **media3 fork gaps:** the submodule predates media3 1.11; the async-artwork `startForeground()` crash (androidx/media#3270) is caught in `MeiZuLyricsMediaNotificationProvider` instead of patching the submodule
- **Whole-library queues (~40k items):** keep anything O(n²) out of queue paths. The queue + shuffle order live in their own prefs file (`LastPlayedManagerQueue`), rewritten only when they change; `LastPlayedManager` prefs must stay tiny (it's written on every play/pause/skip and read by `MediaButtonReceiver` on the main thread)
- **targetSdk 37** came with the upstream merge (PR #6). Targeting 37 adds Android 17's while-in-use FGS requirement for background audio; the code audit found no target-gated hazards
- **Resume after a long pause, verified on the Pixel 10 Pro XL (Android 17, Dec 2026):** the foreground service is dropped 10 min after a pause and Android stops the service about a minute later ("Stopping service due to app idle"). Play from the earbuds (Technics EAH-AZ100, real button), from the lock-screen media card and from a media key all resumed after 11+ min, and the earbuds also resumed with the process dead (about 2 s, queue restored). Each time the system logged `Background started FGS: Allowed` (media buttons and SystemUI get a temporary allowlist), so `FgsFailedNotification` was never needed in practice. After that ~11 min mark the media card is only in the full quick-settings pull-down, not the notification pull-down. To retest, wait at least 11.5 min after the pause; anything shorter proves nothing because the service is still alive
- **Upstream merge:** Gramophone `beta` was merged at `ab0099f` (PR #6, Nov 2026). Favorites now live in the `gramophone_favourite` playlist instead of MediaStore `IS_FAVORITE`; `MainActivity.migrateMediaStoreFavorites()` imports the old flags once (pref `mediastore_favorites_migrated`)
- **Unit tests:** `./gradlew :app:testDebugUnitTest`. Only `LrcUtilsTest.testTemplateLrcTranslationType1` fails, on code identical to upstream (pre-existing). Robolectric's SDK 37 sandbox needs `--add-opens=java.base/jdk.internal.access=ALL-UNNAMED` on JDK 21 (set in `app/build.gradle.kts`)
- **Audio output:** LDAC bitrate/sample rate are system settings (Developer options), not app-side. The full player's format line opens an "Audio signal chain" dialog showing the real output device, rate and bit-perfect flag. USB bit-perfect (`MIXER_BEHAVIOR_BIT_PERFECT`) disables framework volume — never ship it without an opt-in and a hardware-volume caveat
- **Cloud sessions:** Maven Central rate-limits (HTTP 429) the cloud container; route Gradle + Robolectric (`robolectric.dependency.repo.url`) to `https://maven-central.storage-download.googleapis.com/maven2/` via a `~/.gradle/init.d` script. The cloud env needs `dl.google.com` and `jitpack.io` allowed
- **PR review loop:** comment `@codex review` on the PR; Codex replies within minutes
- **Building on Windows:** the media3 submodule has test assets with paths over 260 characters; from a deep folder (a worktree, for example) its checkout fails with "Filename too long" and leaves the submodule on the wrong commit. Fix: `git -C media3 config core.longpaths true`, then `git -C media3 checkout -f <pinned commit>`. Run Gradle and the `android` CLI from PowerShell
- **Unit tests on Windows:** `PauseableFlowsTest.testPauseableFlows` (upstream) uses real 100 ms delays and fails intermittently when the machine is busy; re-run before treating it as a regression. Tests that compare file paths must go through `java.io.File`, not raw `Uri` path strings (drive letters and backslashes)
- **Hidden APIs change between Android releases:** Android 17 added a third argument to `AudioSystem.listAudioPorts`; `AudioSystemHiddenApi` tries the new signature first. A `NoSuchMethodException` from hificore's reflection means the signature moved, not that the hidden-API bypass failed. To see the real signature, `adb pull /system/framework/framework.jar` and run build-tools `dexdump` on its `classes*.dex`
- **StrictMode and SharedPreferences:** every `Context` object looks up the prefs directory on disk the first time it is used, even when the prefs are already loaded. Code that runs on the main thread from the service (audio sink setup, effect wrappers) must use `context.applicationContext` for the default prefs. A StrictMode dialog blocks the main thread; left up for 20 s during service start it becomes an ANR
- **Notification permission:** playback notifications show without `POST_NOTIFICATIONS`, but `FgsFailedNotification` does not. `MainActivity` asks for it once (pref `notification_permission_asked`)
- **Killing the app in tests:** for 10 minutes after a pause the process holds a foreground service, and `adb shell am kill` silently does nothing. Use `adb shell am stop-app com.clayboi.player.debug`: it kills the process without putting the package in the stopped state, so the media-button receiver stays enabled. Never `am force-stop` for media-button tests
- **Signal chain dialog:** the format line only shows when Settings → Player UI → "Audio quality info" is on (off by default on a fresh install)
- **Not built yet (the UI suggests otherwise):** the "Edit Tags" button on the tag card is a placeholder that only shows a snackbar (`FlacTagManager.writeTags` exists but nothing calls it), and JAMZ's sectioned search has no Play All / Shuffle All. Play All on an empty list clears the current queue
