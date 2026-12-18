# EngineX Pro: лицензии, монетизация и защита кода

Документ описывает, как устроена платная версия EngineX, как выпускать
ключи, принимать оплату и собирать защищённые сборки.

## 1. Модель продукта

**Бесплатно навсегда:** радио (RadioBrowser, SomaFM и др.), онлайн-источники,
локальные файлы, книги/поиск.

**EngineX Pro — 5.99 USD один раз, навсегда:**

- видео в Android Auto (`EngineXVideoProjectionService`);
- видео в машине на Android Automotive (`CarVideoActivity`);
- IPTV-плейлисты (в приложении и в Android Auto);
- эквалайзер (`AudioFx`).

Закрытые точки в коде:

| Место | Что закрыто |
|---|---|
| `AudioFx.load` / `AudioFx.setPreset` | без Pro пресет принудительно OFF |
| `MainActivity.setMode(Mode.IPTV)` / `playStation` / `playAt` | IPTV-режим и запуск IPTV-станций |
| `EngineXVideoProjectionService.playAt` / `openBrowser` / кнопка EQ | видео в Android Auto, браузер, эквалайзер |
| `CarVideoActivity.playAt` | видео на головном устройстве |
| `Catalog.rootChildren` / `childrenOf` / `itemById` / `search` | IPTV-станции не отдаются в списки и поиск (в т.ч. Android Auto) |
| `PlaybackService.onSetMediaItems` | IPTV-элементы выбрасываются из очереди без Pro |

## 2. Как устроена офлайн-лицензия

Формат ключа (одна строка, пробелы/переносы игнорируются):

```
EX1-<base64url(payload)>.<base64url(DER ECDSA signature)>
payload = "v1|<order>|<email>|<issued unix seconds>|enginex-pro"
```

- Подпись: **ECDSA P-256 / SHA-256** приватным ключом продавца.
- Приватный ключ: `%USERPROFILE%\.enginex\pro_private.pem` — **вне репозитория**.
- Публичный ключ и SHA-256 сертификата подписи APK зашиты в нативный слой
  `libexguard.so` (`app/src/main/cpp/license_core.c`) в XOR-маскированном виде.
- Проверка в приложении (`Pro.current` / `Pro.activate`):
  1. Kotlin вызывает JNI `Pro.nativeVerifyLicense(key, signerDigestHex)`
     (класс `Pro` и нативный метод сохранены правилами R8).
  2. Нативный код: разбирает ключ, проверяет поля payload, считает SHA-256,
     проверяет подпись через `uECC_verify`, сравнивает SHA-256 сертификата
     установленного APK с зашитым значением.
  3. Только после успеха Kotlin разбирает поля для показа в UI.
  4. Если нативная библиотека недоступна — доступ закрыт (fail closed).
- Ключ лицензии хранится в SharedPreferences `enginex` под именем `ex_lic`.
  Ключ не является секретом (его нужно передать покупателю).
- `Pro.CHECKOUT_URL` — ссылка на оплату для кнопки «Купить».

### Что это даёт и чего не даёт

- Ключ нельзя подделать без приватного ключа продавца.
- Ключ нельзя перенести в APK, пересобранный и подписанный чужим ключом:
  сертификат не совпадёт.
- Ключи **привязаны к сертификату подписи**, а не к версии приложения:
  обновления, подписанные тем же keystore, продолжают принимать старые ключи.
  Если keystore потерян и подпись сменится — старые ключи придётся
  перевыпустить (или принять, что Pro перестанет активироваться).
- Это офлайн-замок «от честных людей»: на рутированном устройстве патч
  возможен, но R8 + нативный слой + привязка к сертификату поднимают порог
  взлома. Абсолютной защиты на Android нет.

## 3. Выпуск ключей

Ключ и сертификат уже сгенерированы, константы в `license_core.c` им
соответствуют. Инструмент: `tools/pro_keygen.py`.

```powershell
# Посмотреть/проверить, что приватный ключ на месте (создавать заново не нужно):
uv run --with cryptography python tools/pro_keygen.py init

# Выпустить ключ после оплаты:
uv run --with cryptography python tools/pro_keygen.py issue `
    --order "ORD-123" --email buyer@example.com

# Проверить ключ:
uv run --with cryptography python tools/pro_keygen.py verify EX1-...
```

`--count N` — сколько ключей напечатать (например, 2–3 для повторной отправки
письма). Один ключ = одна лицензия; срок действия не ограничен.

**Бэкапы (сделать до первой продажи):**

- `%USERPROFILE%\.enginex\pro_private.pem`
- `%USERPROFILE%\.enginex\enginex-release.jks`
- `%USERPROFILE%\.enginex\keystore.properties`

Хранить в двух независимых местах. Потеря `pro_private.pem` = больше не
выпустить ключи; потеря `.jks` = не обновить приложение для существующих
покупателей.

**Ротация ключа/сертификата** (если приватный ключ утёк или сменился
сертификат):

```powershell
# 1. Убрать/заменить pro_private.pem в ~/.enginex
uv run --with cryptography python tools/pro_keygen.py init
# 2. Перегенерировать маскированные C-константы:
uv run --with cryptography python tools/gen_native_constants.py <signer_sha256_hex>
# 3. Заменить блок от "/* Masked ECDSA" до "static int b64_value" в
#    app/src/main/cpp/license_core.c, пересобрать APK.
```

После ротации старые ключи перестанут работать в новых версиях (выданные
ранее придётся перевыпустить).

## 4. Приём оплаты

Покупатель — физлицо из Казахстана/Армении/Грузии (и русскоязычных
диаспор). Нужен канал, который принимает международные карты и делает
payout в доступную тебе страну.

Варианты:

- **Merchant of Record (MoR)**: Polar, Lemon Squeezy, Paddle, Gumroad.
  Платформа берёт на себя приём платежей, налоги и возвраты; ты получаешь
  payout. **Перед выбором проверить актуальный список поддерживаемых
  стран payout** — он меняется, часть платформ не делает выплаты в РФ.
- **Ko-fi / GitHub Sponsors / Patreon** — для донатов и «спасибо»; Ko-fi
  позволяет продавать цифровые товары (shop) и принимать карты.
- **Stripe** — поддерживается для Армении и Грузии (нужен бизнес-аккаунт
  в этой стране), для Казахстана недоступен.
- Не забыть: возвраты (refund policy), чек/подтверждение, простую форму
  «проблема с ключом».

Пока продаж мало, выдача ключей вручную: оплата → письмо → `issue` →
отправить ключ на email. Позже это автоматизируется вебхуком платформы
(вызов `pro_keygen.py issue` + отправка письма).

## 5. Сборки: Full и Store

| | Full | Store |
|---|---|---|
| YouTube/NewPipeExtractor | да | нет (заглушка `YoutubeResolver` в `app/src/store`) |
| Лицензия кода | GPL-3.0 (из-за NewPipeExtractor) | можно закрывать (если ты единственный правообладатель) |
| Где распространять | GitHub Releases, IzzyOnDroid, 4PDA, сайт | магазины приложений |

- `applicationId` у обоих flavor одинаковый (`com.subq.enginex`): на одном
  устройстве одновременно не установятся. Если нужно — добавить
  `applicationIdSuffix = ".store"` только для store.
- **Google Play**: продажа цифровых функций внутри приложения, распространяемого
  через Google Play, требует Play Billing; внешняя ссылка на оплату
  (кнопка «Купить») в Play-сборке запрещена. Поэтому либо не публиковать
  в Play, либо делать отдельную сборку с Play Billing/без кнопки покупки.
- **Amazon Appstore** — Fire TV/планшеты, хороший канал для Store-сборки
  (перед публикацией проверить требования Amazon к цифровым товарам).
- Остальные каналы: Samsung Galaxy Store, Huawei AppGallery, RuStore.
- Store-сборка без YouTube: `Catalog`/`YoutubeResolver` не тянут
  NewPipeExtractor, Android Auto browse и радио работают как обычно.

### Команды

```powershell
# Тесты (обе flavor-сборки):
.\gradlew.bat testFullReleaseUnitTest testStoreReleaseUnitTest

# Сборка Store (закрытая, без YouTube):
.\gradlew.bat assembleStoreRelease
# -> app/build/outputs/apk/store/release/app-store-release.apk

# Сборка Full (sideload, YouTube, открытые исходники по GPL):
.\gradlew.bat assembleFullRelease
# -> app/build/outputs/apk/full/release/app-full-release.apk
```

> В `app/build/outputs/apk/` могут лежать старые артефакты `app-release.apk`
> (v0.1.0) и `app-debug.apk` — не путать с новыми `full/release` и
> `store/release`.

R8 генерирует `app/build/outputs/mapping/{full,store}Release/mapping.txt` —
**не коммитить**: нужен только для расшифровки стеков от пользователей/в
Play Console. Правила обфускации: `app/proguard-rules.pro`, словарь:
`app/proguard-dictionary.txt`.

## 6. Что сделано для защиты кода

1. **R8/ProGuard**: `isMinifyEnabled = true`, `isShrinkResources = true`,
   `-repackageclasses 'e'`, собственный словарь переименования,
   удаление всех вызовов `android.util.Log` и `PrintStream` в release.
   Класс `Pro` и нативный метод оставлены только в объёме, нужном JNI.
2. **Нативный слой** `libexguard.so` (C/C++ + CMake/NDK): SHA-256,
   micro-ecc P-256 (`app/src/main/cpp/third_party/uecc`, BSD-2-Clause),
   JNI-мост; публичный ключ, ожидаемый digest сертификата и строки
   замаскированы в `.so`, в APK нет строк `enginex-pro`, `EX1-` (кроме
   подсказки `EX1-…` в диалоге ввода), `pro_license`, `EngineXPro`.
3. **Привязка к подписи APK**: digest сертификата проверяется до проверки
   ключа.
4. **Разделение Full/Store**: NewPipeExtractor только в full; store-dex не
   содержит `org/schabi/newpipe`.
5. **Секреты — только вне APK**: приватный ключ лицензий и keystore лежат в
   `%USERPROFILE%\.enginex\`, в репозиторий и APK не попадают.
6. **Не входит**: коммерческие упаковщики (DexGuard, Legu, Bangcle, Virbox).
   При необходимости подключаются к этому же R8-конфигу отдельно.

## 7. Чек-лист перед первой продажей

- [ ] Вставить `Pro.CHECKOUT_URL` в `app/src/main/java/com/subq/enginex/Pro.kt`.
- [ ] Собрать Store-сборку и **проверить на реальном устройстве**:
      без ключа IPTV/видео в AA/видео в машине/EQ закрыты (диалог/заглушка);
      ключ выпущенный `pro_keygen.py` активируется и открывает функции.
- [ ] Проверить, что обновление поверх предыдущей версии с тем же keystore
      сохраняет активацию (ключ привязан к сертификату, не к версии).
- [ ] Бэкап `.enginex/` в двух местах.
- [ ] Проверить Store-сборку без YouTube (поиск YouTube не падает).
- [ ] Приватность/описание для магазинов; не рекламировать YouTube в Store.
- [ ] `git status`: ключи, `.jks`, `mapping.txt`, `.cxx` — не в репозитории.
