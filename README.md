# FitBridge

Own, license-independent Android bridge app for the Samsung Galaxy Fit 3
(SM-R390), targeting the Samsung J2 Core (SM-J260F, Android 8.1, SDK 27).

Written from scratch against documented protocol facts. It does not reuse the
code of any existing companion app.

## Status

Working, verified on a real Galaxy Fit 3 (firmware `R390XXU0AZA3`):

- BLE connection to the bonded band, ATT MTU negotiation (512).
- Samsung Accessory Protocol transport: capability handshake, SAP framing
  with fragmentation, CRC-16/ARC, `SAMessageData` TLV encoding.
- OOBE setup sequence (WatchInfo, device status, time/locale sync, user
  agreement) and battery level read.
- Auto-reconnect with exponential backoff.

In progress: health data (steps) sync.

## Layout

- `protocol/` - pure Kotlin codecs: `Crc16`, `SapFraming`, `SaMessages`.
- `ble/` - `BandTransport`: GATT connection, handshake, write queue.
- `session/` - `BandMessages`: OOBE, battery and related messages.
- `MainActivity.kt` - Compose UI with connection state and the traffic log.

## Build

Requires JDK 17 and the Android SDK (platform 35).

```
gradle assembleDebug
```

`minSdk` is 27 so the APK installs on the J2 Core.
