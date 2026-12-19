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

## Подпись и контрольные суммы

- v70 (versionCode 70), собрано 2026-12-15.
- Подпись: тот же ключ EngineX (V2), сертификат `CN=EngineX, OU=SubQ, O=SubQ, C=RU`, SHA-256 сертификата: `21eff5b4c777569bdfe730eaf171b855a28b529f9ece9d73b36d6effaef602fa`.
- APK SHA-256: `0E418CB7AABA0F4519B75397249A75659741E846A81CC58F45EA5C93D142FBCB` (202877370 байт).
- Проверка: `apksigner verify --print-certs app-release.apk`; сумма: `Get-FileHash app-release.apk -Algorithm SHA256`.

## Версионные ветки (Robolectric)

- `MediaKeepAliveServiceSdkTest`: SDK 26 (startForeground без типа), 29 и 34 (с типом mediaPlayback) — обе ветки выполняются.
- `MainActivitySdkTest`: создание MainActivity на SDK 26 и 30 без краша (установка слушателя инсетов); фактическая раздача инсетов в Robolectric не эмулируется.
- Эмуляторы: `engx_api26` (API 26, minSdk), `engx` (API 34), `engx_api36` (API 36, targetSdk), `engx_auto` (Automotive 34-ext9) — образы установлены 17.12.2026, см. «Матрица API» ниже.
- `DubPrefTest`: таблица случаев выбора русской дорожки (`ru/rus/Russian/ru-RU/und/unknown/zxx`, бейдж, дубляж > многоголосый > одноголосый, штраф AD/комментариев, память по серии, каналы/кодек/default как tie-break).

## Ручные пункты, ждут подключения телефона

- [ ] Фоновое воспроизведение 30-60 мин с погашенным экраном (HyperOS экономия батареи) — устройство `aff312be`.
- [x] Аудиофокус при звонке: радио и видео ставятся на паузу и продолжают играть после звонка (2026-12-15, aff312be, v72).
- [x] Мини-виджет «Play now»: свёртывание плеера кнопкой «–» и восстановление тапом (2026-12-15, aff312be, v75).
- [x] Пауза на IPTV: кнопки управляют общей сессией PlaybackService (2026-12-15, aff312be, v75).
- [x] Аудиокниги (archive.org) слышно (2026-12-15, aff312be, v75) — старый отчёт «включил книгу, а звука нет» закрыт.
- [x] Браузер: Enter в строке поиска и в поле на странице (2026-12-15, aff312be, v76).
- [x] Браузер: избранное — сохранение текущей страницы (☆/★) и открытие из списка (2026-12-15, aff312be, v77).
- [ ] Android Auto в машине / DHU: медиа-карточка, отключение наушников.
- [ ] Bluetooth: AVRCP-метаданные и управление.
- [ ] Читаемость вкладок: сейчас подписи 7sp; 12sp требуют прокручиваемой панели вкладок.

## Матрица API (эмуляторы, 17.12.2026, v102)

Критерий: boot → `install -r -g` → запуск MainActivity → процесс жив через 8 с, в logcat нет FATAL EXCEPTION. Раннер headless (swiftshader), скрипт `api_matrix.ps1` во временной папке (не в репозитории).

| Образ | AVD | install | запуск | FATAL в logcat |
| --- | --- | --- | --- | --- |
| API 26 (minSdk) | engx_api26 | OK | OK, процесс жив | нет |
| API 34 | engx | OK | OK, процесс жив | нет |
| API 36 (targetSdk) | engx_api36 | OK | OK, процесс жив | нет |
| Automotive 34-ext9 | engx_auto | OK | OK, процесс жив | нет |

Полная функциональная проверка на эмуляторах не делалась — только установка, запуск и отсутствие краша при старте на каждой версии.

## Android Auto: видимость EngineX Видео (18.12.2026, v103)

Диагноз по сравнению с видимыми в машине Fermata/AA Browser (сняты их манифесты с телефона):
у них нет `android:appCategory`, в automotive-дескрипторе есть `<uses name="template"/>`,
у Fermata — метадата `androidx.car.app.minCarApiLevel`. У EngineX было наоборот. Приведено к образцу.

Атрибуция установки: Gearhead показывает проекционные приложения только если
`installerPackageName=com.android.vending` (как ставит KingInstaller через
`Intent.EXTRA_INSTALLER_PACKAGE_NAME` системному установщику). Рабочая установка с adb:

```
adb push app-release.apk /sdcard/Download/enginex.apk
# MediaStore id файла -> content://media/external/file/<id>
adb shell am start -a android.intent.action.INSTALL_PACKAGE \
  -d content://media/external/file/<id> -t application/vnd.android.package-archive \
  --es android.intent.extra.INSTALLER_PACKAGE_NAME com.android.vending -f 0x10000001
```

file:// URI на HyperOS не резолвится — нужен content:// из MediaStore.
Итог на Poco (aff312be, v103): `installer=com.android.vending`,
`initiating=com.google.android.packageinstaller` (у Fermata так же; отличается только
originating: shell вместо kinginstaller). Все три AA-сервиса регистрируются,
приложение запускается, данные переживают переустановку, force-stop→relaunch чистый,
юнит-тесты зелёные (нужен JDK 21+: с JAVA_HOME=Android Studio JBR).
DHU-сервер (5277): из shell не стартует (DeveloperHeadUnitNetworkService не exported,
GearheadCarStartupService заблокирован background-стартом). Рабочий путь: Настройки Android Auto →
⋮ → Настройки разработчика → «Start head unit server» (руками на телефоне; shell-input HyperOS
блокирует) → `*:5277 LISTEN` → `adb forward tcp:5277 tcp:5277` → desktop-head-unit.exe (TLS ok).
Финальная проверка видимости — всё равно только в реальной машине (DHU фильтр установщика не применяет).

Отдельная иконка видео-сервисов и ярлыка «EngineX Видео» (тёмная киноплёнка с перфорацией,
`ic_video_service`); у Radio остался красный треугольник (v104, на Poco установлено той же
установкой с installer=vending, атрибуция и все три сервиса подтверждены).

DHU-прогон видео (18.12.2026, Poco v104→v107): «EngineX Видео» открывается в DHU с новой иконкой.
Rutube: первое заигранное видео было скрыто автором (`default_hidden_video`) — в список добавлена
фильтрация `is_hidden` (v105), остальные ролики играют. YouTube: инстанс yt.chocolatemoo53.com
отдавал 403 на HLS-манифест (с ПК тот же URL — 200; с телефона только через прокси) — добавлен
повторный резолв после HTTP 403 с пометкой хоста плохим (v106) и нормализация хоста в
`markInvidiousHostFailed` (v107; домен → полный URL, иначе retry возвращался на тот же инстанс).
Итог: YouTube-видео в DHU заиграло, в логе чистая цепочка resolving→playing без ошибок.
Финальная проверка видимости — по-прежнему подключение к автомобилю.

Доведение до согласованности (18.12.2026, v108–v111):
- v108: удалён второй видео-сервис (NAVIGATION CarAppService) — в лаунчере AA было две одинаковые
  иконки «EngineX Видео», одна с ошибкой. Остался один проекционный сервис.
- v109: обложка текущего видео прикладывается байтами в очередь (artworkData) — пустой виджет.
- v110: retry после 403 — сначала свежий URL с того же хоста, пометка хоста только после второго
  403 (иначе экран висел 20 с на тупиковом резолве). Корень 403 — ротация выходных IP прокси:
  подписанные URL инстанса умирают при смене IP; стабильный единый выход в ProxyDeck снимает класс.
- v111: редизайн видео-плеера в стиле Apple Music — градиентный фон от доминирующего цвета обложки,
  скруглённая карточка артворка с тенью, крупный заголовок+подзаголовок, тонкий сикбар со временем,
  три главные кнопки (белый круг Play), второстепенные режимы тихой строкой; списки: заголовок 24sp,
  строки 17sp + подзаголовок, миниатюры 56dp скруглённые. Мини-постеры <2.5 КБ отсекаются
  (битые заглушки давали пустой виджет). На Poco v111 играет (в т.ч. аудиокниги), крашей нет.
Все версии ставятся одной схемой INSTALL_PACKAGE + INSTALLER_PACKAGE_NAME=com.android.vending
(MediaStore content://), атрибуция и сервисы проверяются после каждой установки.

Браузер в видео-приложении (18.12.2026, v116): анти-зависание — watchdog загрузки страницы
20 с → reload, ещё 20 с → пересоздание WebView; таймаут JS-моста экранной клавиатуры 800 мс;
onResume добавлен (был только onPause — после сворачивания страницы замерзали). Клавиши `.` и `/`
на клавиатуре (URL было не ввести). Чипы YouTube/RuTube ведут в нативный поиск по API, а не грузят
тяжёлый сайт в WebView (рендерер идёт мимо per-app VPN). Retry при ошибках загрузки чинился
(условие по URL никогда не срабатывало — теперь по режиму BROWSER). Закладки белым текстом
(были чёрным по тёмному). Микрофон для голосового поиска запрашивается в телефонном приложении
(CarActivity — не Activity, диалог из машины не показать). Ручной поиск книг: выход без ловушки
истории скрытого WebView. Пользователь подтвердил: браузер работает.

Дочистка видео и браузера (18.12.2026, v112–v118):
- v112: карточка обложки ограничена по высоте (0.42H) и ниже контролов по z-order
  (на DHU-плотности 300dp превышал панель и закрывал управление); тап по обложке/шторке
  показывает контролы; выход из ручного поиска книг без ловушки истории WebView.
- v113: тонкий сикбар стандартным тинтом (кастомный LayerDrawable давал толстую полосу).
- v114: видео-сервис гарантирует общую PlaybackService-сессию при старте. Без неё видео
  играло локальным плеером без MediaSession — виджет AA пустой, контролы мертвы.
  Подтверждено скрином DHU: карточка книги с обложкой, названием и активными кнопками.
- v115: позиция аудиокниг/локальных песен восстанавливается при игре из видео-приложения
  (очередь мимо onSetMediaItems сессии — читаем те же prefs напрямую).
- v117: локальная стартовая страница браузера с плитками вместо DuckDuckGo (было два поиска:
  строка браузера + форма сайта). Плитки YouTube/RuTube — нативный поиск, остальные — WebView.
- v118: WebView не ставится на паузу при играющем fullscreen-видео (фильмы на Зоне паузились
  при потере фокуса из-за webView.onPause); watchdog загрузки отменяется по progress=100,
  первый этап 30 с. Пользователь: Зона работает, пауза не ставится.

Навигация и изоляция плеера (18.12.2026, v119–v123):
- v119: выход из плеера паузит активный (shared) плеер, а не только локальный — иначе общий
  плеер доигрывал трек и по STATE_ENDED сам открывал плеер обратно («Моя волна» не выпускала
  в меню); авто-переход и extend-радио только в режиме PLAYER; surface отвязывается при выходе;
  root invalidate при смене списков (DHU не перерисовывал кадры сам).
- v120: поверх параллельного Pro-коммита f692739 (flavors full/store, R8, нативная лицензия).
  Внимание: Pro-гейты fail-closed — без ключа видео/IPTV/браузер в AA показывают пейвол.
  Владельцу: ключ tools/pro_keygen.py issue → активировать в приложении (Профиль → EngineX Pro).
- v121: R8-keep для EngineXVideoCarActivity + @JavascriptInterface: без этого хост Gearhead
  падал NoSuchMethodException при открытии видео (класс не в манифесте, инстанс по рефлексии).
- v122: карточка обложки скрывается по первому кадру во всех путях, включая VLC Vout.
- v123: SurfaceView скрывается и отвязывается для аудио-контента — последний кадр видео
  больше не остаётся фоном в аудиокнигах. Пользователь подтвердил: баг ушёл.
Poco: v123, Pro активирован владельческим ключом. Redmi: обновить до v123 при подключении
(та же схема INSTALL_PACKAGE + installer=vending, ключ активируется отдельно).

⚠️ Урок (18.12.2026): переустановка через голый `adb install` сносит атрибуцию
(installer=null, initiating=shell) — Gearhead после этого прячет проекционное «Видео»
в машине (Radio-медиа продолжает показываться). Лечится только переустановкой через
INSTALL_PACKAGE + INSTALLER_PACKAGE_NAME=com.android.vending. Проверено на обоих телефонах:
после восстановления атрибуции «EngineX Видео» видно в реальной машине (Poco и Redmi).

Тапы в DHU (19.12.2026, v143–v146):
- v143: бесконечный postInvalidateOnAnimation в showList/showStationList вешал виртуалку
  (спам VRI) — оставлен только в onPageFinished WebView.
- v144: первое предупреждение видео открывало невидимую панель (statusView в скрытой
  панели) — ветка открывает PLAYER до return.
- v145: one-shot root invalidate в showControls() (DHU не перерисовывает смену
  видимости сам).
- v146: строки станций кликабельны напрямую (row.setOnClickListener в bind,
  дети isClickable=false) — встроенный клик ListView в DHU на кастомных строках
  не срабатывал: контент не запускался вообще. Пользователь подтвердил: работает
  (IPTV «Мир 24» играет).

Виджет дашборда (19.12.2026, v154):
- Карточка медиа в DHU/AA показывала пустой скелетон, а тап по ней никуда не вёл:
  медиа-сессия жива (метаданные есть), но виджету нужна привязанная MEDIA-сессия
  шаблонного приложения. Радио CarAppService был удалён из манифеста в v139
  (иконка в машине) — вернул обратно в v154: иконка «EngineX Radio» снова в лаунчере,
  зато карточка показывает обложку/название/контролы и тап открывает Now Playing.
  Подтверждено скрином DHU: обложка книги, title «001», активные кнопки.
  Компромисс осознанный: радио по-прежнему доступно и внутри видео-версии.


Обложки audiokniga (19.12.2026, v156): parseBookPage брал первый data-src=/uploads/ на странице — это сайдбар с чужими книгами (side-popular/side-recommend), поэтому в плеере/виджете показывалась обложка другой книги. Фикс: обложка ищется внутри #dle-content (главный контент книги), фолбэк — вся страница. Пользователь подтвердил: обложки правильные.

Поверхность видео (19.12.2026, v159): v158 прятал SurfaceView в INVISIBLE для адаптивного видео до первого кадра — DHU смену видимости не перерисовывал, поэтому видео не показывалось вообще (шёл только звук и постер). Фикс: адаптивная поверхность всегда VISIBLE, устаревший кадр затирается чёрной заливкой холдера при старте/переключении на аудио, при w>0 — re-attach поверхности и one-shot invalidate корня. Подтверждено пользователем на Redmi: YouTube-видео видно.
