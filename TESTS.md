# EngineX: тестовый план и регрессия

Каждый найденный баг = пункт чек-листа, который прогоняется перед релизом.

## Баг-репорты

ID | Билд | Телефон/ГУ/AA | Шаги | Ожидание | Факт | N из 3 | Лог/видео | Severity
--- | --- | --- | --- | --- | --- | --- | --- | ---

| ID | Описание | Статус |
| --- | --- | --- | --- |
| B1 | Дедup списков скрывал разные файлы с одинаковым именем (CD2, разные годы) | fixed v13 (ключ = имя+поток), тест `dedupStations_sameNameDifferentPath_kept` |
| B2 | Каналы IPTV с другим часовым поясом («+2») и дубли по имени | fixed v9, тест `sanitizeIptv_dedupAndTimezone` |
| B3 | Чёрный кадр после смены ролика / пересоздания surface | fixed v18: VLC через setVideoView(SurfaceView)+avcodec SW, слой под панелью, fd для content:// |
| B4 | VLC не открывает `content://` | fixed v13 (AssetFileDescriptor) |
| B5 | Ошибка «Can't set view when already attached» | fixed v13 (attach только если не привязан) |

## Автотесты

```
gradlew.bat testDebugUnitTest                    # JUnit + Robolectric (8+ tests)
gradlew.bat assembleReleaseAndroidTest           # тестовый APK под release-подпись
adb shell am instrument -w com.subq.enginex.test/androidx.test.runner.AndroidJUnitRunner
```

## Матрица форматов (PlayTestActivity)

Харнесс: `adb shell am start -n com.subq.enginex/.PlayTestActivity --es path <файл|url> --es engine exo|vlc [--ei seconds 15]`, результат в `adb logcat -s EngineXTest` (BEGIN/ENGINE/STATE/FIRST_FRAME/VIDEO_SIZE/ERROR/TIMEOUT).

Тестовый набор: H.264+AAC 720p/1080p, HEVC 8/10-bit, AV1, VP9, XviD/DivX, MPEG2, AC3/DTS/MP3 в MKV, SRT/PGS-подобные субтитры, битый файл, 0 байт, кириллица/пробелы/`&`/эмодзи в имени. Потоки: HLS mux, DASH akamai, progressive MP4, мёртвый URL.

Таблица: файл | движок | первый кадр ≤3с | seek | пауза | дорожки | субтитры | вердикт | лог.

Правило движков: локальные файлы → VLC; потоки → ExoPlayer; при ошибке кодека в VLC → fallback на ExoPlayer с логом причины.

## Чек-лист v13+ (ручной прогон DHU/машина)

- [ ] Возврат из Карт ×5 → видео без чёрного экрана (re-attach surface)
- [ ] Seek ×5, пауза/резюме, смена дорожки/субтитров
- [ ] Reconnect ×10 → resume
- [ ] Клавиатура: все ряды, АБВ/EN, ⌫ (long-press), ➜ при пустой строке, скрытие
- [ ] Кириллический запрос → корректный URL-encode
- [ ] День/ночь, смена разрешения DHU
- [ ] Звонок/навигация поверх → duck/pause и восстановление
- [ ] Экран телефона выключен → playback продолжается
- [ ] Стресс: 2-часовой фильм, meminfo (PSS + Views/Activities/Contexts) каждые 15 мин, температура
- [ ] monkey 1500+ событий без крашей

| B6 | DASH (.mpd) падал с ClassNotFoundException DashMediaSource$Factory | fixed v15 (media3-exoplayer-dash) |
| B7 | VLC-слой перекрывал кнопки управления (нельзя выйти из видео) | fixed v17 (z-order: слой под панелью, ✕ останавливает VLC) |

## Матрица форматов v19 (Poco F5 Pro, content:// из MediaStore)

| файл | ExoPlayer | VLC |
| --- | --- | --- |
| av1.webm | OK 640x360 | OK |
| broken.mp4 (обрезан) | FAIL READ_POSITION_OUT_OF_RANGE | NO_FRAME (ошибка не в окне ожидания) |
| empty_0b.mp4 | FAIL PARSING_CONTAINER_UNSUPPORTED | FAIL (error event) |
| h264_aac_1080p.mkv | OK 1920x1080 | OK |
| h264_aac_720p.mp4 | OK 1280x720 | OK |
| hevc_10bit.mkv | OK 1280x720 | OK |
| hevc_8bit.mkv | OK 1280x720 | OK |
| Movie.mkv | OK 1280x720 | OK |
| mpeg2.mpg | FAIL PARSING_CONTAINER_UNSUPPORTED | OK (fallback оправдан) |
| multi_track.mkv (AC3/DTS/MP3) | OK 640x360 | OK |
| subs_pgs_like.mkv | OK 640x360 | OK |
| subs_srt.mkv | OK 640x360 | OK |
| vp9.webm | OK 640x360 | OK |
| xvid_divx.avi | OK 640x360 | OK |
| HLS x36xhzz.m3u8 | OK 1920x1080 | - |
| DASH bbb_30fps.mpd | OK 3840x2160 | - |
| dead.m3u8 | FAIL NETWORK_CONNECTION_FAILED (ожидаемо, без зависания) | - |

Вывод: оба движка покрывают почти всё; MPEG-PS (.mpg) играет только в VLC => per-file fallback Exo -> VLC оставляем. Кириллическое имя с & не проиндексировалось медиасканером (quoting adb broadcast, не приложения).

| B8 | Ошибка VLC показывалась молчанием/чёрным экраном вместо сообщения | fixed v20 (EncounteredError -> тот же UI, что у Exo) |
| B9 | Риск цикла fallback Exo -> VLC -> Exo | guarded v20 (одна попытка на файл, fallbackDone) |

| B16 | Полные URL (с токенами) в release-логе | fixed v26 (host-only логи); ассерт: grep logcat по 'https?://.*\?' из наших тегов |
| B17 | VLC молчит на битом файле (нет EncounteredError) | fixed v27: watchdog первого кадра (8с) + END без кадра = ошибка; проверено: ERROR code=NO_FRAME_BEFORE_END |
