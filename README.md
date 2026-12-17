# FitBridge

[![License](https://img.shields.io/badge/license-Proprietary-red.svg)](#лицензия--license)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(minSdk%2027)-3DDC84.svg?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/UI-Jetpack%20Compose-4285F4.svg?logo=jetpackcompose&logoColor=white)](https://developer.android.com/compose)
[![Device](https://img.shields.io/badge/device-Galaxy%20Fit%203%20(SM--R390)-1428A0.svg?logo=samsung&logoColor=white)](https://www.samsung.com)

**Русский** | [English](#english)

> ⚠️ **ВНИМАНИЕ / ATTENTION**
>
> **🇷🇺 Русский**
> - Проект **сделан с помощью ИИ**: весь код написан и оптимизирован ИИ-агентом.
> - **Интерфейс может меняться** в дальнейших версиях.
> - Всё, что опубликовано в этой ветке, — **ознакомительный процесс**: автору было просто нечем заняться :)
> - **Код можно использовать в некоммерческих целях.** Коммерческое использование, а также публикация кода или производных без письменного согласия владельца **запрещены**.
>
> **🇬🇧 English**
> - This project is **made with AI**: all code was written and optimized by an AI agent.
> - The **UI may change** in later versions.
> - Everything published in this branch is for **familiarisation**: the author simply had nothing else to do :)
> - **The code may be used for non-commercial purposes.** Commercial use, and publishing the code or derivatives without the owner's written consent, are **not allowed**.

Своё, независимое от чужого кода Android-приложение для часов **Samsung Galaxy Fit 3 (SM-R390)**, написанное с нуля по документированным фактам протокола. Цель проекта - полный компаньон вместо фирменного Samsung Wearable на старых телефонах (проверено на Samsung J2 Core, Android 8.1, minSdk 27).

> Проект не использует и не копирует код других компаньон-приложений. Протокол изучен самостоятельно на реальных часах с прошивкой `R390XXU0AZA3`.

---

## Содержание

- [Возможности](#возможности)
- [Архитектура](#архитектура)
- [Сборка](#сборка)
- [Доступ к уведомлениям](#доступ-к-уведомлениям)
- [Документация протокола](#документация-протокола)
- [Структура репозитория](#структура-репозитория)
- [Лицензия](#лицензия--license)

## Возможности

Работает и проверено на реальных часах:

| Область | Что умеет |
|---|---|
| **Связь** | BLE-подключение к спаренным часам, ATT MTU 517, авто-переподключение с экспоненциальной паузой |
| **Протокол** | SAP-транспорт: capability-handshake, кадрирование с фрагментацией, CRC-16/ARC, `SAMessageData` TLV |
| **Настройка** | OOBE: WatchInfo, статус устройства, синхронизация времени/языка/часового пояса, соглашение |
| **Часы** | Прошивка, MTU, уровень батареи и зарядка |
| **Здоровье** | Шаги, пульс, стресс, SpO2, сон |
| **Настройки** | Чтение настроек, яркость, постоянный экран (AOD), экран при подъёме руки и по касанию, тайм-аут |
| **Циферблат** | Текущий циферблат и стиль |
| **Уведомления** | Пересылка уведомлений телефона на часы с иконкой приложения (форматы 1/2/3/5, чанковая передача) |
| **Меню** | Порядок карточек, быстрой панели и приложений; быстрые ответы |
| **Интерфейс** | Вкладки Главная / Браслет / Журнал |

## Архитектура

```
┌──────────────────────────── Android-телефон ────────────────────────────┐
│  MainActivity (Compose UI)                                              │
│        │                                                                │
│  BandSession ── состояние сессии, диагностика, логи ────────────────┐   │
│        │                                                            │   │
│  BandTransport (BLE GATT)                                           │   │
│    • сервис 00001a1a…, notify/write характеристики, CCCD            │   │
│    • handshake 0x14/0x15, ATT MTU                                    │   │
│    • очередь записей, авто-переподключение                           │   │
│        │                                                            │   │
│  protocol/  Crc16 · SapFraming · SaMessages                          │   │
│  session/   BandMessages · HealthMessages · NotificationCodec · …    │   │
│  notifications/  FitNotificationListener · Forwarder                 │   │
└─────────────────────────────────────────────────────────────────────┘
                              ⇅ BLE
┌──────────────────────── Samsung Galaxy Fit 3 (SM-R390) ─────────────────┐
│  SAP-сервисы: 1 OOBE · 5 Погода · 6 Циферблат · 7 Уведомления ·         │
│               9 Медиа · 10 Здоровье · 11 Настройки · 15/18/19/24 Меню   │
└─────────────────────────────────────────────────────────────────────────┘
```

## Сборка

Нужны JDK 17 и Android SDK (platform 35).

```bash
export JAVA_HOME=/path/to/jdk17
./gradlew assembleDebug testDebugUnitTest
```

APK появится в `app/build/outputs/apk/debug/app-debug.apk`. Установка:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`minSdk` = 27, чтобы APK ставился на J2 Core (Android 8.1).

## Совместимость: Android 8 - 14+

Одно APK работает от Android 8.0 (minSdk 27) до Android 14 и новее (compileSdk/targetSdk 35).

- **Android 8-11:** Bluetooth требует разрешения на геолокацию (`ACCESS_FINE_LOCATION`).
- **Android 12+:** используются `BLUETOOTH_SCAN` (с флагом `neverForLocation`) и `BLUETOOTH_CONNECT`.
- **Android 13+:** приложение просит разрешение на уведомления (`POST_NOTIFICATIONS`) для фонового уведомления статуса.
- **Android 14+:** работают и ужесточённые правила для фоновых сервисов и уведомлений; медиа-мост читает активный плеер через доступ к уведомлениям.
- Версионно-зависимый код (запись характеристик, дескрипторы, каналы уведомлений) разделён проверками `Build.VERSION.SDK_INT`.

## Доступ к уведомлениям

Android требует явно разрешить доступ. На J2 Core страница настроек может быть недоступна, тогда включите через adb:

```bash
adb shell settings put secure enabled_notification_listeners \
  dev.fitbridge/dev.fitbridge.notifications.FitNotificationListener
```

Слушатель привязывается после перезагрузки телефона.

## Документация протокола

Подробные заметки по протоколу, собранные на реальных часах, лежат в [`docs/`](docs/) ([PROTOCOL.md](docs/PROTOCOL.md)).

## Структура репозитория

```
app/src/main/java/dev/fitbridge/
├── protocol/     чистые кодеки: CRC, кадрирование SAP, SAMessageData
├── ble/          BandTransport: GATT, handshake, очередь записей
├── band/         BandSession: живая сессия, связывает транспорт, сообщения и UI
├── session/      построители и декодеры сообщений (OOBE, здоровье, уведомления, меню)
├── notifications/ слушатель системных уведомлений и мост к сессии
└── MainActivity.kt  интерфейс на Compose

app/src/test/     юнит-тесты на реальных байтовых векторах с часов
docs/             документация протокола
```

## Лицензия / License

Проприетарная лицензия: все права принадлежат владельцу проекта, см. [LICENSE](LICENSE).

Proprietary license: all rights reserved by the project owner, see [LICENSE](LICENSE).

---

<a id="english"></a>
# English

[Русский](#fitbridge) | **English**

An **own, license-independent Android companion app for the Samsung Galaxy Fit 3 (SM-R390)**, written from scratch against documented protocol facts. The goal is a full companion replacing Samsung Wearable on older phones (verified on a Samsung J2 Core, Android 8.1, minSdk 27).

> The project does not use or copy the code of other companion apps. The protocol was studied independently on a real band running firmware `R390XXU0AZA3`.

## Features

Working and verified on a real band:

| Area | What it does |
|---|---|
| **Connection** | BLE to the bonded band, ATT MTU 517, auto-reconnect with exponential backoff |
| **Protocol** | SAP transport: capability handshake, framing with fragmentation, CRC-16/ARC, `SAMessageData` TLV |
| **Setup** | OOBE: WatchInfo, device status, time/locale/timezone sync, user agreement |
| **Device** | Firmware version, MTU, battery level and charging |
| **Health** | Steps, heart rate, stress, SpO2, sleep |
| **Settings** | Read settings; brightness, always-on display, raise-to-wake, touch-to-wake, screen timeout |
| **Watch face** | Current face and style |
| **Notifications** | Phone notifications forwarded to the band with app icons (formats 1/2/3/5, chunked transfer) |
| **Menus** | Widget, quick-panel and app order; quick replies |
| **UI** | Home / Band / Log tabs |

## Build

Requires JDK 17 and the Android SDK (platform 35).

```bash
export JAVA_HOME=/path/to/jdk17
./gradlew assembleDebug testDebugUnitTest
```

`minSdk` is 27 so the APK installs on the J2 Core.

## Compatibility: Android 8 - 14+

One APK runs from Android 8.0 (minSdk 27) to Android 14 and newer (compileSdk/targetSdk 35).

- **Android 8-11:** Bluetooth requires the location permission (`ACCESS_FINE_LOCATION`).
- **Android 12+:** uses `BLUETOOTH_SCAN` (with `neverForLocation`) and `BLUETOOTH_CONNECT`.
- **Android 13+:** the app asks for the notification permission (`POST_NOTIFICATIONS`) for the status notification.
- **Android 14+:** works under the stricter background and notification rules; the media bridge reads the active player through notification access.
- Version-dependent code (characteristic writes, descriptors, notification channels) is split with `Build.VERSION.SDK_INT` checks.

## Notification access

```bash
adb shell settings put secure enabled_notification_listeners \
  dev.fitbridge/dev.fitbridge.notifications.FitNotificationListener
```

The listener binds after the phone restarts.

## License

Proprietary: all rights reserved by the project owner, see [LICENSE](LICENSE).

The source code is published in the main branch of this repository. You may
**read and use it for non-commercial purposes** (personal study, hobby
projects, non-commercial forks). **Commercial use is not allowed**, and
**redistributing/publishing the code or a derivative without the owner's
written consent is not allowed**. For any other use, ask the owner first.

Исходный код опубликован в основной ветке репозитория. Код можно
**использовать в некоммерческих целях** (личное изучение, хобби-проекты,
некоммерческие форки). **Коммерческое использование запрещено**, и
**публиковать код или его производные без письменного согласия владельца
нельзя**. Для любого другого использования сначала спросите владельца.
