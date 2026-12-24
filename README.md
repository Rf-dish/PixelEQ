# PixelEQ
Butuh JDK 17 dan Android SDK (platform 34, build-tools 34.0.0).

    export ANDROID_HOME=$HOME/Android/Sdk
    sdkmanager "platforms;android-34" "build-tools;34.0.0" "platform-tools"
    ./gradlew assembleDebug
    adb install -r app/build/outputs/apk/debug/app-debug.apk

itel OS: izinkan auto-start dan set baterai PixelEQ ke "Tidak dibatasi".
