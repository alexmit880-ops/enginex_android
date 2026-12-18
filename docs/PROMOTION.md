# EngineX — promotion drafts

Площадки ниже заполняются **от твоего имени** (аккаунты на HN / Reddit / Habr / 4PDA нужно завести самому).
Ссылки ведут на https://github.com/alexmit880-ops/enginex_android

---

## 1. Hacker News — Show HN (EN, коротко и без маркетинга)

**Title:** Show HN: EngineX – Android Auto player with video, radio and IPTV (Kotlin, Media3)

**Text:**
> I built a media player for Android that also works as an Android Auto app. It plays internet radio (Radio Browser + SomaFM), local files, audiobooks, and on the Full build YouTube/RuTube sources via NewPipeExtractor.
>
> The part I'm most happy with is video on the car display through Android Auto (AAOS/Car App projection), plus IPTV M3U playlists and an equalizer — those are the Pro features, everything else is free.
>
> Stack: Kotlin, Media3/ExoPlayer, Car App library, LibVLC. Two builds: Full (GPL-3.0) and Store (no NewPipeExtractor, closed source).
>
> APK and screenshots: https://github.com/alexmit880-ops/enginex_android
> I'd love feedback on the Car App part and the UX in general.

---

## 2. Reddit (EN)

### r/AndroidAuto
**Title:** I made an Android Auto app that plays radio, local media and video (video only when parked)

> Hi! I've been working on EngineX, a player for Android that has its own Android Auto app. In the car you get categories, stations, voice search and a now-playing screen. The Pro version adds video on the car display (parked only), IPTV playlists and an equalizer.
>
> Free version: internet radio, SomaFM, local media library, audiobooks, favorites/recent, OneDrive sync.
> APK: https://github.com/alexmit880-ops/enginex_android
>
> Built with Kotlin + Media3 + Car App library. Would appreciate feedback on what's missing for daily driving.

### r/androidapps
**Title:** EngineX — free all-in-one media player (radio, local files, audiobooks) with Android Auto and optional Pro

> [Dev] EngineX is a single app for radio (Radio Browser, SomaFM), local music/video, audiobooks, and YouTube/RuTube sources in the Full build. It has an Android Auto app and a Pro one-time license (499 ₽ via Boosty) for video in the car, IPTV playlists and EQ.
>
> No ads, no trackers. Full build is GPL-3.0, Store build is closed source without NewPipeExtractor.
> GitHub: https://github.com/alexmit880-ops/enginex_android

---

## 3. Habr (RU) — пост-статья

**Заголовок:** Как я сделал плеер для Android Auto с видео на экране машины и что из этого вышло

**Структура:**
1. Проблема: штатный плеер умеет мало, а видео в Android Auto — вообще редкость.
2. Что внутри: Kotlin, Media3/ExoPlayer, Car App library (Session/Screen/Template), LibVLC для нестандартных кодеков.
3. Самое интересное — видео в машине: проекция через отдельный сервис, только на стоянке (требования безопасности Android Auto).
4. IPTV и эквалайзер как Pro-фичи, офлайн-лицензия на ECDSA P-256 + нативная проверка в `.so` — почему выбрал и как устроено.
5. Full vs Store: GPL из-за NewPipeExtractor и закрытая Store-сборка.
6. Цифры: 97 коммитов, что показали тесты на реальном телефоне и эмуляторе.
7. Ссылки: GitHub Releases и Boosty.

---

## 4. 4PDA (RU) — шапка темы

**Название:** EngineX — радио, локальная медиатека, IPTV, Android Auto

**Описание:**
> Плеер для Android и Android Auto: интернет-радио (Radio Browser, SomaFM), локальные аудио/видео, аудиокниги, YouTube/RuTube (Full-сборка). В машине — полноценное приложение Android Auto с поиском и экраном «сейчас играет».
>
> Pro (499 ₽ разово, Boosty): видео на экране машины (на стоянке), IPTV-плейлисты M3U, эквалайзер.
>
> Версии: Full (GPL-3.0, с NewPipeExtractor) и Store (без NewPipe).
> Скачать: https://github.com/alexmit880-ops/enginex_android/releases

---

## 5. Каталоги

- **AlternativeTo** — карточка «EngineX» в категории Music Players / Media Players, альтернатива VLC / SimpMusic / Poweramp.
- **awesome-android** / **awesome-android-auto** — PR со ссылкой (сначала посмотреть, принимают ли PR в список).
- **IzzyOnDroid / F-Droid** — подать Full-сборку (GPL-3.0, исходники открыты).

## 6. Чек-лист перед постом

- [ ] Демо-GIF в README (видео в Android Auto — главный крючок)
- [ ] Проверить, что Releases качаются без логина (репозиторий публичный — ок)
- [ ] В Boosty-посте и на GitHub указан один и тот же способ связи (support email)
