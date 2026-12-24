# PixelEQ

A lightweight Android global auto-equalizer built in pure Kotlin with dynamic cover-art theming, Metrolist integration, and Gentle EQ for spatial/8D audio.

## Download
Download the latest APK directly from the [Releases](https://github.com/Rf-dish/PixelEQ/releases) page.

## Build from Source
Requires **JDK 17** and **Android SDK** (platform 34, build-tools 34.0.0).

```bash
export ANDROID_HOME=$HOME/Android/Sdk
sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Note
If your OS keeps killing the app in the background, set PixelEQ's battery optimization to **Unrestricted** in your phone settings.

"Because this app is not on the Google Play Store, Play Protect may show an 'Unrecognized app' warning during installation. Tap More details > Install anyway."
