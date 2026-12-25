# usb-serial-for-android

Drivers of USB-serial chips (FTDI, CP210x, CH34x, PL2303) and boards (CDC ACM) for Android's USB host.

- From <https://github.com/mik3y/usb-serial-for-android>, version 3.9.0 (commit `a8b9ecc7d32ce6df749c44a2b9e8cb208ac30609`), MIT (`LICENSE.txt`).
- The sources are not changed. Only `driver/` and the classes of `util/` it uses are here.
- It is copied here because upstream publishes it only on JitPack, and this app builds with Google's and Maven Central's repositories.

The app's side of it is `app/src/main/java/com/termoak/app/term/UsbSerial.kt`.
