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

### How to Allow Restricted Settings (Android 13+)
Because PixelEQ is sideloaded from GitHub, Android may block **Notification Access** (needed for Metrolist/media detection). To unlock it:

1. Try enabling **Notification Access** for PixelEQ once — if a *"Restricted setting"* popup appears, tap **OK**.
2. Open your phone's **App Info** page for **PixelEQ** (long-press the app icon → **App info**).
3. Follow the step for your phone brand:
   - **Stock Android / Pixel / Motorola:** Tap the **⋮ (three dots)** in the top-right corner → **Allow restricted settings**.
   - **Samsung (One UI):** Tap the **⋮ (three dots)** in the top-right corner → **Allow restricted settings**.
   - **Xiaomi / Redmi / POCO (HyperOS / MIUI):** Scroll down to the bottom of App Info → tap **Allow restricted settings** (if hidden, tap **⋮** at top-right).
   - **OPPO / Realme / OnePlus (ColorOS / Realme UI / OxygenOS):** Tap the **⋮ (three dots)** in the top-right corner → **Allow restricted settings**.
   - **vivo / iQOO (Funtouch OS / OriginOS):** Tap the **⋮ (three dots)** in the top-right corner → **Allow restricted settings**.
   - **Transsion (Infinix / TECNO / itel):** Tap **⋮ (three dots)** in the top-right corner → **Allow restricted settings** (if not shown, look under **App management → Special app access → Notification access**).
4. Go back and enable **Notification Access** for PixelEQ normally.

> **Tip:** If the **⋮** menu doesn't appear at all, make sure you've tried turning on Notification Access at least once first — Android only shows the *"Allow restricted settings"* option after it blocks the permission once.
