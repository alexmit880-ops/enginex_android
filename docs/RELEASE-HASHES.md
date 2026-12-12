# EngineX Radio — контрольные SHA-256 релизных артефактов

Файл хранится отдельно от keystore (`%USERPROFILE%\.enginex\`).
При подаче в Play: включить Play App Signing — тогда этот keystore
становится upload key (потеря = перевыпуск через поддержку Google).

Дата сборки: 2026-12-12 (пересборка с IPTV-фиксами: изоляция авто-скипа, LoadControl видео)
Подпись: apksigner verify — v2 OK
Версия: versionCode 1 / versionName 0.1.0

| Файл | Размер, байт | SHA-256 |
|---|---|---|
| EngineX-Radio-release.apk | 202548033 | `679C5AC3D2D792A5B45C923679A6D33248BA75E2A31361B140E79C065BC36557` |
| EngineX-Radio-release.aab | 97228500 | `33ADF0FEB22393E59C498063971C248CF6B493C617DE09DC1406750FFC88DEAA` |

Предыдущая сборка (до IPTV-фиксов, заменена):
APK `815F892F0BFD86FFADF1354D044A91F99A6FB3846FC3E9DAA130A346904E65AB`,
AAB `3930A7DA20E70C5C157DE3AD8AA23B3304824F1BA5479954BD6DA26B1729FBF2`.

Проверка: `certutil -hashfile <файл> SHA256` или PowerShell
`(Get-FileHash <файл> -Algorithm SHA256).Hash`.
