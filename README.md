# OpenRecord

Native Android screen recorder. The UI uses a restrained grayscale layout and the user-provided Artegra Soft Bold font.

## Audio sources
- No audio
- Microphone
- Phone playback audio (Android 10+; only apps that allow playback capture)

## Build
JDK 17 and Android SDK Platform 35:
```bash
gradle assembleDebug assembleRelease
```

CI release APK is signed with the debug key for sideload testing. Use a private release keystore for distribution.
