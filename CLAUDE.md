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
- **Project path:** `C:\Users\chawo\Projects\GRAMOPHONE_CUSTOM\`
- **ADB:** `C:\Users\chawo\Desktop\platform-tools\adb.exe`
- **Primary device:** Pixel 10 Pro XL, serial `58081FDCQ000EB`
- **Secondary device:** Pixel 7 Pro (family member testing)
- **JAVA_HOME:** Temurin JDK 21 (NOT JBR — JBR causes TLS/SSL issues with Gradle)
- **Android SDK:** `C:\Users\chawo\AppData\Local\Android\Sdk` — needs Platform 37, build-tools 37.0.0, CMake 3.22.1 and the NDK AGP asks for (28.2.13676358 when this was written) for hificore's native code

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

# Build prerequisite
# Ensure package.properties exists in repo root with: releaseType=SelfBuilt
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
4. **On-device testing:** android-mcp for screenshots and interaction after APK install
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
- **targetSdk 37** came with the upstream merge (PR #6). Targeting 37 adds Android 17's while-in-use FGS requirement for background audio; the code audit found no target-gated hazards, but lock-screen/notification/BT resume after a >10 min pause still needs on-device verification
- **Upstream merge:** Gramophone `beta` was merged at `ab0099f` (PR #6, Nov 2026). Favorites now live in the `gramophone_favourite` playlist instead of MediaStore `IS_FAVORITE`; `MainActivity.migrateMediaStoreFavorites()` imports the old flags once (pref `mediastore_favorites_migrated`)
- **Unit tests:** `./gradlew :app:testDebugUnitTest`. Only `LrcUtilsTest.testTemplateLrcTranslationType1` fails, on code identical to upstream (pre-existing). Robolectric's SDK 37 sandbox needs `--add-opens=java.base/jdk.internal.access=ALL-UNNAMED` on JDK 21 (set in `app/build.gradle.kts`)
- **Audio output:** LDAC bitrate/sample rate are system settings (Developer options), not app-side. The full player's format line opens an "Audio signal chain" dialog showing the real output device, rate and bit-perfect flag. USB bit-perfect (`MIXER_BEHAVIOR_BIT_PERFECT`) disables framework volume — never ship it without an opt-in and a hardware-volume caveat
- **Cloud sessions:** Maven Central rate-limits (HTTP 429) the cloud container; route Gradle + Robolectric (`robolectric.dependency.repo.url`) to `https://maven-central.storage-download.googleapis.com/maven2/` via a `~/.gradle/init.d` script. The cloud env needs `dl.google.com` and `jitpack.io` allowed
- **PR review loop:** comment `@codex review` on the PR; Codex replies within minutes
