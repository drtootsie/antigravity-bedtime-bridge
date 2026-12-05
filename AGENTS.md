# AGENTS.md — antigravity-bedtime-bridge

## Purpose & Stack
Dedicated toddler bedtime companion Android app (`com.example.bedtimebridge`) built with Kotlin, Jetpack Compose, and AGP (`compileSdk = 36`, `targetSdk = 36`, `minSdk = 26`). Provides dock-triggered sleep clock/audio playback, Toniebox-style stories, sleep sensor monitoring, and mTLS bridge sync (`app/src/main/res/raw/bedtime_client.p12`).

## Key Entrypoints & Directories
- `app/src/main/kotlin/com/example/bedtimebridge/MainActivity.kt` — Compose bedtime UI and wake/sleep clock state.
- `app/src/main/kotlin/com/example/bedtimebridge/data/AntigravityBridgeClient.kt` — mTLS API bridge to Pepper-GCP PWA.
- `app/src/main/kotlin/com/example/bedtimebridge/service/BedtimePlaybackService.kt` & `receiver/BedtimeDockReceiver.kt` — Foreground audio playback and charger/dock trigger.
- `app/src/main/kotlin/com/example/bedtimebridge/util/` — `BedtimePolicies.kt`, `CircadianSoundEngine.kt`, `SleepSensorManager.kt`, `TonieStoryEngine.kt`.
- `app/src/test/` & `tests/test_bedtime_bridge_contracts.py` — Kotlin JUnit 4 tests and Python manifest/build contract tests.
- `.github/workflows/build-apk.yml` — CI test + APK build + GitHub Release (`apk-latest` branch).

## Build, Test & Deploy Commands
```bash
./gradlew testDebugUnitTest --no-daemon      # Kotlin JUnit 4 regression suite
python3 -m unittest discover -s tests -v     # Manifest & build contract tests
./gradlew assembleDebug --no-daemon          # Build sideload-ready debug APK
adb -s 35161JEHN05573 install -r app/build/outputs/apk/debug/app-debug.apk
```

## Guardrails
- **Child Device Isolation:** Deploy ONLY to Theo's Pixel 7a (`35161JEHN05573`), never Paul's Pixel 10 Pro (`57261FDCH003E7`). Pre-grant overlay/usage permissions when required on Theo's device.
- **Manifest & mTLS Contracts:** Keep required permissions (`INTERNET`, `WAKE_LOCK`, `RECORD_AUDIO`), `BedtimeDockReceiver`, and `bedtime_client.p12` intact; CI validates them via `tests/test_bedtime_bridge_contracts.py`.
- **CI Side Effects:** Pushing to `main` triggers GitHub Actions to publish `BedtimeBridge.apk` to GitHub Releases and `apk-latest`.
