# Third-party licenses

EngineX Radio (Android) uses the following third-party components. Full
license texts are those of the respective projects.

## Libraries (Maven, linked into the APK/AAB)

- **AndroidX Media3** (including ExoPlayer) — Apache License 2.0
- **AndroidX** (AppCompat, Core, Lifecycle, Car App Library) — Apache License 2.0
- **Coil** (image loading) — Apache License 2.0
- **OkHttp** — Apache License 2.0
- **Kotlin standard library** — Apache License 2.0

## Bundled native/media components

- **micro-ecc** (Kenneth MacKay) - BSD-2-Clause; P-256 ECDSA verification
  in `app/src/main/cpp/third_party/uecc` (used for offline Pro license keys).
- **NewPipeExtractor** (Team NewPipe) - GPL-3.0; used **only** in the
  `full` flavor (`app/src/full`). The `store` flavor does not include it.
- **libVLC / VLC** (VideoLAN) - LGPL-2.1-or-later for libVLC as distributed
  by VideoLAN; used for software decoding of legacy codecs (e.g. XviD/AVI)
  that platform decoders corrupt.
- **SMARTBOX / Android Auto SDK (aauto.aar)** — Google Android Auto SDK,
  used under Google's terms for Android Auto media apps.

## Network services (no code copied)

RadioBrowser, LRCLIB, Internet Archive, Jamendo, Audius and the
YouTube/Rutube/SoundCloud web endpoints are accessed over the network under
their respective terms of service / API licenses. Stream resolution follows
publicly documented API behaviour; no third-party player code is copied.

## Notes

- The release keystore is **not** part of this repository (held outside the
  repo by the developer). See `docs/RELEASE-HASHES.md`.
