# OpenRecord

OpenRecord is an offline Android screen recorder.

## Recording architecture

The capture and encoding core is based on the MIT-licensed [LiteRec](https://github.com/geethut-stack/LiteRec) implementation, adapted for OpenRecord:

- `recording/Engine.kt` — screen, internal-audio and microphone capture pipelines; codec setup; timestamp handling; pause/resume.
- `recording/SafeMuxer.kt` — synchronized MP4 muxer, track readiness, pending samples and monotonic timestamps.
- `recording/Caps.kt` — device codec capability discovery and resolution/FPS fallback candidates.
- `recording/RecordingService.kt` — foreground service and recording-session lifecycle.
- `recording/Output.kt` / `recording/Folders.kt` — MediaStore output and storage locations.
- `recording/Prefs.kt` — recorder-specific persisted configuration.

The former monolithic `ProjectionRecorder.java` implementation has been removed.

## Requirements

- Android 10 (API 29) or newer.
- JDK 17 and Gradle 8.9.
- No network permission is required by the recorder.

## Build

```bash
gradle --no-daemon assembleDebug assembleRelease
```

Build artifacts are published by GitHub Actions.

## Third-party notices

The recording engine, codec-capability selection and output pipeline were adapted from LiteRec by geethut-stack under the MIT License. The full license text is in `THIRD_PARTY_NOTICES/LiteRec-MIT.txt`.
