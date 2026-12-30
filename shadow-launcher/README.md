# SHADOW Launcher

An Android launcher prototype that keeps a locally stored list of apps hidden from SHADOW's own app drawer.

## Build

From the repository root:

```bash
./gradlew -p shadow-launcher :app:assembleDebug
```

APK output: `shadow-launcher/app/build/outputs/apk/debug/app-debug.apk`

## Android limitation

SHADOW filters apps only inside its own launcher. Ordinary Android apps cannot invisibly remove arbitrary installed apps from every launcher, Settings screen, or system surface. Choose SHADOW as the default Home app to use its filtered app drawer. The installed apps remain installed and can still be found in Android Settings or another launcher.

The prototype requests QUERY_ALL_PACKAGES to populate its app list. Google Play distribution is subject to package-visibility policy.
