<p align="center">
  <img src="asset/feature-graphic.png" alt="EngineX" width="860">
</p>

# EngineX

An all-in-one media player for **Android** and **Android Auto**: internet radio, online sources, local media files, audiobooks and video — in one fast, clean app developed in Kotlin.

[![Latest release](https://img.shields.io/github/v/release/alexmit880-ops/enginex_android?label=latest%20release&color=blue)](https://github.com/alexmit880-ops/enginex_android/releases)
[![Downloads](https://img.shields.io/github/downloads/alexmit880-ops/enginex_android/total?label=downloads&color=green)](https://github.com/alexmit880-ops/enginex_android/releases)
[![License: GPL-3.0](https://img.shields.io/badge/License-GPL--3.0-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-brightgreen.svg)](#)

### Download

[![GitHub Releases](https://img.shields.io/badge/GitHub-Releases-black?logo=github)](https://github.com/alexmit880-ops/enginex_android/releases)
[![Buy Pro on Boosty](https://img.shields.io/badge/Buy%20Pro-499%20%E2%82%BD-orange)](https://boosty.to/enginex/posts/6a714b37-899b-4051-9745-3082f2a9e172)

Download the APK from [Releases](https://github.com/alexmit880-ops/enginex_android/releases) and install it on your phone. Every release ships in two builds — pick the one you need:

#### Full or Store build

| | Full | Store |
| --- | --- | --- |
| YouTube via NewPipeExtractor | Yes | No — YouTube via Invidious mirrors instead |
| Source code | Open, GPL-3.0 | Closed source |
| Android Auto video, IPTV, equalizer | via EngineX Pro license | via EngineX Pro license |

## Demo

<p align="center">
  <a href="https://raw.githubusercontent.com/alexmit880-ops/enginex_android/master/asset/enginex-promo.mp4"><img src="asset/demo.gif" alt="EngineX demo — watch the 15s promo video" width="760"></a>
</p>

<p align="center"><sub>▶ <a href="https://raw.githubusercontent.com/alexmit880-ops/enginex_android/master/asset/enginex-promo.mp4">Watch the 15-second promo video (MP4, 1920×1080)</a></sub></p>

## Features ✨

- **Internet radio** from all over the world — genres, countries and search (Radio Browser), plus all SomaFM channels
- **YouTube Music** home, charts and search (Full build)
- **RuTube** section in the home tabs
- **Local media library** — music and video files stored on your device
- **Audiobooks and e-books** with remembered playback position
- **Favorites and recent** stations, quick-start rail on the home screen
- **Library sync** between devices (OneDrive) — favorites follow you
- **Android Auto**: full browse/search experience in the car — categories, stations, voice search and a now-playing screen
- **Background playback** with media controls, mini-player and lock-screen/notification controls
- **Preferred dubbing/track** selection for streams with several audio tracks
- **EngineX Pro** (one-time license): experimental video on the car display via Android Auto (**parked vehicle / passenger only**), your own **IPTV playlists (M3U)**, and an **audio equalizer** with presets

> **Warning**
> EngineX (Full build) relies on unofficial public APIs of streaming services. Playback errors can happen when a source changes its format — this is external and usually fixed quickly. Please report issues you find.

## Screenshots

<p align="center">
  <img src="asset/screenshots/01-home.png" width="200" alt="Home">
  <img src="asset/screenshots/02-now-playing.png" width="200" alt="Now playing">
  <img src="asset/screenshots/03-home-landscape.png" width="340" alt="Home landscape">
  <img src="asset/screenshots/04-home-emulator.png" width="340" alt="Home on emulator">
</p>

<sub>The interface is currently in Russian; more languages are planned.</sub>

## EngineX Pro

EngineX is free: radio, online sources, local media and books work out of the box.

**EngineX Pro** is a one-time lifetime upgrade — **499 ₽, forever, no subscription**:

- 🚗 **Video in Android Auto** (experimental) — watch video on your car's display **while parked** (passenger use; never watch while driving — the app shows a warning before the first playback)
- 📺 **IPTV playlists** — load your own M3U playlists, channels grouped by category
- 🎛 **Audio equalizer** — built-in presets for a richer sound

> ⚠️ In-car video is experimental and intended for a parked vehicle and passengers only. You are responsible for complying with local traffic laws.

Buy it on [Boosty](https://boosty.to/enginex/posts/6a714b37-899b-4051-9745-3082f2a9e172) (one-time payment). After payment you receive a personal activation key by email — open EngineX → Profile → **EngineX Pro** → paste the key. The license is verified offline in native code and never expires.

## Privacy

EngineX contains **no ads and no third-party trackers**. Streams are fetched directly from the public sources you choose in the app (radio directories, SomaFM, your own files and playlists). EngineX servers collect nothing about you.

For IPTV you supply your own playlists — EngineX provides no channels, subscriptions or media content of its own.

## Build from source

Requirements: JDK 17, Android SDK (compile SDK 37), NDK 28 for the native license module.

```powershell
# Full flavor (open source, GPL-3.0, includes NewPipeExtractor)
.\gradlew.bat assembleFullRelease

# Store flavor (closed source, no NewPipeExtractor)
.\gradlew.bat assembleStoreRelease
```

Outputs:

- `app\build\outputs\apk\full\release\app-full-release.apk`
- `app\build\outputs\apk\store\release\app-store-release.apk`

## Tech stack

Kotlin · AndroidX Media3/ExoPlayer · Coil · OkHttp · AndroidX Car App · LibVLC (store builds) · native license core in C (micro-ecc, `libexguard.so`)

## Legal Disclaimer & Terms of Use

### 1. No hosting of copyrighted material

EngineX does not host, upload or distribute any audio, video or other media. All content is supplied by the user (own files, own playlists) or streamed from third-party servers chosen by the user, and remains the property of its respective owners.

### 2. User responsibility

The software is provided “AS IS”, without warranty of any kind. Users are solely responsible for ensuring their use complies with the laws of their country and the Terms of Service of the platforms they access. In-car video playback is intended for a parked vehicle and passengers only — never use any video feature while driving. The developers do not encourage or condone piracy.

### 3. Trademarks

Android Auto, YouTube, SomaFM and other named services are trademarks of their respective owners. EngineX is an independent project and is not affiliated with them.

## License

- **Full build** — [GPL-3.0](LICENSE) (includes [NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor), GPL-3.0).
- **Store build** — closed source; third-party components are listed in [THIRD_PARTY_LICENSES.md](THIRD_PARTY_LICENSES.md).

## Community

Have a question, an idea or a bug to report? Join [GitHub Discussions](https://github.com/alexmit880-ops/enginex_android/discussions) — or open an [issue](https://github.com/alexmit880-ops/enginex_android/issues).

## Support

If EngineX is useful to you, [buying Pro](https://boosty.to/enginex/posts/6a714b37-899b-4051-9745-3082f2a9e172) is the best way to support development. Thank you! ❤️
