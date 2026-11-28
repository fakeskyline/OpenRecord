# OpenRecord

Kotlin + Jetpack Compose Android screen recorder.

Implemented baseline: MediaProjection screen capture, foreground service, MP4/H.264, optional microphone/AAC, mono/stereo selection, bitrate/resolution/frame-rate controls, pause/resume/stop, MediaStore output in Movies/OpenRecord, basic recordings list with external playback/share/delete, persistent local preferences, light/dark/system themes. No advertising, analytics, account, or upload SDKs.

## Build
JDK 17 and Android SDK Platform 35. Run `gradle assembleDebug assembleRelease`.

## Known limitations
This revision does not yet meet the full specification: internal playback audio/mixing, codec capability negotiation, true display refresh/FPS intersection, complete metadata/thumbnails, in-app playback controls, and robust storage recovery are not implemented. FPS is capped at 60. Requested dimensions may be rejected by some encoders. Physical-device testing is required. Google Sans is not bundled because its redistribution license is not generally available; Android sans-serif is used.