# SHADOW Launcher 0.2.0

SHADOW is an Android Home launcher with a separate hidden-app list.

## First-time setup

1. Install and open SHADOW.
2. Tap **تعيين SHADOW كواجهة رئيسية** (Set SHADOW as default Home launcher).
3. Confirm SHADOW in Android's system prompt. If Android opens Home settings instead, choose **SHADOW** under the default Home app setting.
4. Return to the Home screen. SHADOW will now be the Home launcher and its app list replaces the stock launcher's app drawer.
5. In SHADOW, tap **إخفاء** beside a game or app to move it into the Hidden tab.
6. Open the Hidden tab and tap the app row to launch it. Use **إظهار** to restore it to the normal SHADOW list.

## Important Android limitation

A regular launcher cannot hide or uninstall packages from Android itself. SHADOW only controls the app list shown by SHADOW. Apps remain installed and may still appear in Android Settings, Play Store, notification surfaces, and any other launcher you switch back to. SHADOW does not hide an app from MIUI/HyperOS until SHADOW is selected as the device's default Home launcher.

## Build

From the repository root:

```bash
./gradlew -p shadow-launcher :app:assembleDebug
```

APK output: `shadow-launcher/app/build/outputs/apk/debug/app-debug.apk`.

The app requests `QUERY_ALL_PACKAGES` to build its launcher list. Google Play distribution is subject to package-visibility policy.
