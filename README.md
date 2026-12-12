# BIDR — Bluetooth HID Remote

Zero-server native Android Bluetooth HID wireless media keyboard built in Kotlin (`minSdk 28`, `targetSdk 35`, Gradle Kotlin DSL). Designed for Windows PCs and tested for hardware-button control (including Nothing Phone Essential Key support).

> **Disclaimer:** Unofficial open-source project. Not affiliated with or endorsed by Nothing Technology Limited.

## Hardware Button Mapping (Foreground)
- **Volume Up** (`KEYCODE_VOLUME_UP`) → HID Right Arrow (`0x4F`)
- **Volume Down** (`KEYCODE_VOLUME_DOWN`) → HID Left Arrow (`0x50`)
- **Essential Key** (`scanCode == 250` or `KEYCODE_UNKNOWN`) → HID Spacebar (`0x2C`)

## Download APK (GitHub Actions)
Every push to `main` automatically compiles the APK via [build-apk.yml](.github/workflows/build-apk.yml):
1. Open the **Actions** tab in this repository.
2. Click the latest **Build BIDR APK** run.
3. Download the **BIDR-debug-apk** artifact, unzip it, and install `app-debug.apk` on your Android phone.

## Pairing with Windows PC
1. Open **BIDR** on your phone and grant Bluetooth permissions.
2. Tap **PAIR** to make the phone discoverable for 300 seconds.
3. On Windows, open **Settings → Bluetooth & devices → Add device → Bluetooth** and pair with **BIDR**.
4. Once connected, your PC's Bluetooth MAC address is saved automatically and reconnected on future launches.
