# Nosce Island for Android

Native Android 8.0+ app. The beta includes a three-item local watchlist, Hyperliquid perpetual market search, foreground mark-price snapshots, and a home-screen widget for the first watchlist asset. The widget updates when the app receives a quote and on Android's widget schedule.

## Build

Install JDK 17+, Android SDK platform 36, and build-tools 36.0.0. Set `JAVA_HOME` and `ANDROID_SDK_ROOT`, then run `bash Android/build.sh`. Set `ANDROID_BUILD_DIR` to put intermediates outside the checkout.

For a release, set `ANDROID_KEYSTORE`, `ANDROID_KEY_ALIAS`, and `ANDROID_KEY_PASSWORD_FILE` to the existing release signing material. Keep the signing material outside Git. The script verifies the signed APK and its alignment. Preserve the release key and increment the manifest version code for updates.

The signed APK is distributed directly through the website. The app does not require an account. Prices use Hyperliquid's public `info` endpoint and the home-screen widget displays a timestamped snapshot.
