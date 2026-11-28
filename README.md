# OpenRecord

Native Android screen recorder built with Kotlin, Jetpack Compose and MediaProjection.

## Features
- Screen capture to MP4 / H.264 through a foreground service.
- Optional microphone audio (AAC), mono or stereo.
- Resolution, frame-rate and video bitrate controls.
- Pause, resume and stop controls.
- Saves recordings to Movies/OpenRecord using MediaStore.
- Recording library with playback, sharing and deletion.
- Dark, light and system themes.
- Google Sans Flex typography, distributed under the SIL Open Font License 1.1.
- No ads, analytics, accounts or upload SDKs.

## Build
Requires JDK 17 and Android SDK Platform 35. The GitHub Actions workflow fetches Google Sans Flex and its OFL license, then builds both APK variants.

```bash
gradle assembleDebug assembleRelease
```

The release APK in CI is signed with the repository's debug signing key so it can be installed for testing. For Play Store distribution, configure a private release keystore; never publish a debug-signed build as a production release.

## Device testing
MediaRecorder encoder support varies by device and firmware. The app reports startup errors and writes diagnostic details to Logcat under the `OpenRecord` tag. Test resolution and FPS combinations on the target device before relying on long recordings.
