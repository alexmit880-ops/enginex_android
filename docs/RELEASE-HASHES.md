# EngineX Radio — контрольные SHA-256 релизных артефактов

Файл хранится отдельно от keystore (`%USERPROFILE%\.enginex\`).
При подаче в Play: включить Play App Signing — тогда этот keystore
становится upload key (потеря = перевыпуск через поддержку Google).

Дата сборки: 2026-12-12
Подпись: apksigner verify — v2 OK
Версия: versionCode 1 / versionName 0.1.0

| Файл | Размер, байт | SHA-256 |
|---|---|---|
| EngineX-Radio-release.apk | 202548033 | `815F892F0BFD86FFADF1354D044A91F99A6FB3846FC3E9DAA130A346904E65AB` |
| EngineX-Radio-release.aab | 97228191 | `3930A7DA20E70C5C157DE3AD8AA23B3304824F1BA5479954BD6DA26B1729FBF2` |

Проверка: `certutil -hashfile <файл> SHA256` или PowerShell
`(Get-FileHash <файл> -Algorithm SHA256).Hash`.
