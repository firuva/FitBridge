# FitBridge

Own, license-independent Android bridge app for the Samsung Galaxy Fit 3
(SM-R390), targeting the Samsung J2 Core (SM-J260F, Android 8.1, SDK 27).

Written from scratch against documented protocol facts. It does not reuse the
code of any existing companion app.

## Status

Working, verified on a real Galaxy Fit 3 (firmware `R390XXU0AZA3`):

- BLE connection to the bonded band, ATT MTU negotiation (517 requested).
- Samsung Accessory Protocol transport: capability handshake, SAP framing
  with fragmentation, CRC-16/ARC, `SAMessageData` TLV encoding.
- OOBE setup sequence (WatchInfo, device status, time/locale sync, user
  agreement) and battery level read.
- Auto-reconnect with exponential backoff, peer info (firmware, MTU).
- Health data: steps (pedometer intervals), heart rate, stress, SpO2 and
  sleep, decoded from chunked health messages.
- Band settings: read, brightness, always-on display, raise-to-wake,
  touch-to-wake, screen timeout; current watch face.
- Notification forwarding to the band: notification listener service, the
  notification codec (new message, ack, band commands), icon capability and
  the `APP_ICON_<id>` announcement.
- Compose UI on three tabs: Home, Band, Log.

## Layout

- `protocol/` - pure Kotlin codecs: `Crc16`, `SapFraming`, `SaMessages`.
- `ble/` - `BandTransport`: GATT connection, handshake, write queue.
- `band/` - `BandSession`: the live session, wiring transport, messages and UI state.
- `session/` - message builders and decoders: `BandMessages` (OOBE, battery,
  settings, watch face), `HealthMessages`, `HealthPackets`,
  `HealthChunkReceiver`, `PedometerIntervals`, `Vitals`, `Sleep`,
  `NotificationCodec`.
- `notifications/` - `FitNotificationListener` (system listener) and
  `Forwarder` (bridge to the active session).
- `MainActivity.kt` - Compose UI.

## Build

Requires JDK 17 and the Android SDK (platform 35).

```
gradle assembleDebug testDebugUnitTest
```

`minSdk` is 27 so the APK installs on the J2 Core.

## Notification access

Android requires the user to grant notification access. On the J2 Core the
settings page can be unavailable; the secure setting can be enabled with adb:

```
adb shell settings put secure enabled_notification_listeners \
  dev.fitbridge/dev.fitbridge.notifications.FitNotificationListener
```

The listener binds after the phone restarts.

## License

Proprietary. All rights reserved by the owner.
