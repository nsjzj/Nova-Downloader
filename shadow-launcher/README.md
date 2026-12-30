# SHADOW Launcher

An Android Home launcher with a separate in-app list for apps the user marks as hidden.

## Use

1. Install SHADOW.
2. Set SHADOW as the device's default Home app.
3. In SHADOW, use **Hide** to move an app into the Hidden tab.
4. Open the Hidden tab and tap an app row to launch it. Use **Show** to return it to the regular SHADOW app list.

The Home button returns to SHADOW because it is the selected Home launcher.

## Build

From the repository root:

```bash
./gradlew -p shadow-launcher :app:assembleDebug
```

APK output: `shadow-launcher/app/build/outputs/apk/debug/app-debug.apk`

## Android limitation

SHADOW can control the app list shown by SHADOW only. Setting it as the default Home app replaces the ordinary Home launcher and its app drawer. It cannot remove installed apps from Android Settings, the Play Store, notifications, or other launchers. Apps remain installed; this prototype does not move apps or their data into an isolated Android profile.

The prototype requests QUERY_ALL_PACKAGES to populate its app list. Google Play distribution is subject to package-visibility policy.
