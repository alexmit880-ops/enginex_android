# Contributing to EngineX

Thanks for your interest in contributing! EngineX is developed in Kotlin
(Android, minSdk 26) with Media3/ExoPlayer, and ships in two flavors:

- **Full** — open source (GPL-3.0), includes NewPipeExtractor for YouTube sources.
- **Store** — closed source, no NewPipeExtractor. Contributions to shared
  and Full code are welcome under GPL-3.0; changes to Store-only parts are
  handled by agreement with the maintainer.

## Getting started

Requirements:

- JDK 17
- Android SDK (compile SDK 37)
- NDK 28 (native license module in `app/src/main/cpp/`)
- CMake 4.1.2 (bundled with the Android SDK)

Build and run tests:

```powershell
# Full flavor (GPL, with YouTube support)
.\gradlew.bat assembleFullRelease

# Store flavor (closed, no NewPipeExtractor)
.\gradlew.bat assembleStoreRelease

# Unit tests (Robolectric) for both flavors
.\gradlew.bat testFullReleaseUnitTest testStoreReleaseUnitTest
```

Outputs:

- `app\build\outputs\apk\full\release\app-full-release.apk`
- `app\build\outputs\apk\store\release\app-store-release.apk`

## Before opening a PR

1. **Start from an issue** — open one first so the change is agreed before
   the code exists, especially for larger features.
2. **Run the tests** for both flavors (`testFullReleaseUnitTest`,
   `testStoreReleaseUnitTest`) and both release builds.
3. Keep changes focused; match the existing style (Kotlin, programmatic
   views, no new heavy dependencies without discussion).
4. UI strings are currently in Russian; new user-facing text should follow
   the existing localization approach.

## Reporting bugs

Use the [bug report template](https://github.com/alexmit880-ops/enginex_android/issues/new/choose).
Please include: build flavor (Full/Store), app version, device and Android
version, Android Auto setup if relevant, and steps to reproduce.

**Never paste license keys or personal data into issues.**

## License of contributions

By submitting a contribution you agree that it is licensed under GPL-3.0
(the license of the Full build). See [LICENSE](LICENSE).

## Questions

Use [GitHub Discussions](https://github.com/alexmit880-ops/enginex_android/discussions)
for questions and ideas, and Issues for concrete bugs.
