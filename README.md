# NEURO X

Phone-only camera interaction prototype for Android.

## Prototype features
- Front-camera preview with on-device ML Kit face detection.
- Head yaw and pitch move an on-screen cursor.
- A deliberate two-eye blink triggers a visual selection pulse.
- Camera frames are processed locally and are not uploaded.

## Important limitation
This is **not a brain-computer interface** and cannot read thoughts or brain signals. It is a camera-based head/eye interaction experiment. Blink selection is a visual event only.

## Build
Open in Android Studio with JDK 17 and Android SDK 35, or run `gradle :app:assembleDebug`.

GitHub Actions builds a debug APK on pushes to `main`.
