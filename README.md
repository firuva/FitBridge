# FitBridge

Android bridge app for the Samsung Galaxy Fit 3 (SM-R390), targeting the
Samsung J2 Core (SM-J260F, Android 8.1, SDK 27).

## Status

Early skeleton: BLE scanning and connection with GATT service listing.
Protocol handshake and data sync are next.

## Build

Requires JDK 17 and the Android SDK (platform 35).

```
gradle assembleDebug
```

`minSdk` is 27 so the APK installs on the J2 Core.
