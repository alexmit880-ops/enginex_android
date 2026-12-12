# EngineX Radio — контрольные SHA-256 релизных артефактов

Файл хранится отдельно от keystore (`%USERPROFILE%\.enginex\`).
При подаче в Play: включить Play App Signing — тогда этот keystore
становится upload key (потеря = перевыпуск через поддержку Google).

Дата сборки: 2026-12-12 (пересборка: automotive_app_desc <uses name="media"/> для Android Auto projection + монохромная attribution-иконка)
Подпись: apksigner verify — v2 OK
Версия: versionCode 1 / versionName 0.1.0

| Файл | Размер, байт | SHA-256 |
|---|---|---|
| EngineX-Radio-release.apk | 202548553 | `FA62424A9538C85A0D41881BE7C63BE297A1FDDFA3BE8116B3C40D1251CAA4F1` |
| EngineX-Radio-release.aab | 97229171 | `35A5549D4FD0067C17D3857D0C1A2FD3E9F9CF0B5FE6AE54C5CFB1352F43133B` |

Предыдущие сборки (заменены):
- USAGE_MEDIA-фикс: APK `CFEE08B2BD2320B995D1BFBD36E38607CCEA8FFAD4FB4F7BCFC3082FA4D26F91`,
  AAB `DB141C9295229CC5EC32B376860FCB6906382A8AC959BDEAD6B5E67FFC7C54D0`.
- IPTV-фиксы: APK `679C5AC3D2D792A5B45C923679A6D33248BA75E2A31361B140E79C065BC36557`,
  AAB `33ADF0FEB22393E59C498063971C248CF6B493C617DE09DC1406750FFC88DEAA`.
- Первая релизная: APK `815F892F0BFD86FFADF1354D044A91F99A6FB3846FC3E9DAA130A346904E65AB`,
  AAB `3930A7DA20E70C5C157DE3AD8AA23B3304824F1BA5479954BD6DA26B1729FBF2`.

Проверка: `certutil -hashfile <файл> SHA256` или PowerShell
`(Get-FileHash <файл> -Algorithm SHA256).Hash`.
