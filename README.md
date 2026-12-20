# Inyon Hub Android client

Source snapshot for **0.1.22** (version code **23**), package `tech.inyon.hub`.
A lightweight Android WebView client with native session-status monitoring,
completion/attention notifications and supported device live-status displays.
Enter your own HTTPS Hub address on first launch and sign in through its page.

## Build

Requirements: JDK 17, Gradle 8.2.1, Android SDK platform 34 and the SDK build tools.
The app targets Android 14, requires Android 10 or newer, and builds for ARM64.
Set `ANDROID_HOME` or create an untracked `local.properties` with your SDK path.
No SDK, JDK, Gradle distribution, wrapper JAR, signing key or APK is stored here.

1. Prepare the pinned WebView dependency:
   ```sh
   python3 scripts/prepare-webview.py
   ```
   This downloads the upstream asset and checks its SHA-256 before saving
   `app/src/main/assets/webview146.apk`. The file stays ignored by Git.
2. Build and check using Gradle 8.2.1:
   ```sh
   gradle :app:assembleDebug :app:lintDebug :app:assembleDebugAndroidTest
   ```
3. The app APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.
   The separately compiled Android test APK is not the app and is not needed
   for normal installation. Building does not install either package.

A debug build uses the developer's local Android debug key. Updating an existing
installation requires its original signing key, which is intentionally absent
from this repository. Release signing must be configured locally.

## WebView selection

On first launch, the app persists its engine choice. A supported Google WebView
or Chrome system provider uses the system engine; other providers use the bundled
WebView asset. The choice survives process restarts and app updates. Clearing app
data or reinstalling resets it. Bundle preparation is required for the complete
build even when the testing device uses Google WebView.

The bundled engine is version 146.0.7680.164, min API 29. Source and checksum are
recorded in `app/src/main/assets/webview146.source.txt`. The loader in `core/`
originates from WebViewUpgrade; its upstream revision and Apache-2.0 license are
preserved in `core/UPSTREAM.md` and `core/LICENSE`. The runtime-loading adaptation
is device-dependent and should be validated on target devices.

## Tests

`app/src/androidTest/` contains instrumented smoke tests. Compile them with the
build command above; run them only on a chosen test device.
The engine-choice policy can also be tested without Android:

```sh
mkdir -p build/policy-test
javac -d build/policy-test app/src/main/java/tech/inyon/hub/WebViewEnginePolicy.java tests/WebViewEnginePolicyTest.java
java -cp build/policy-test tech.inyon.hub.WebViewEnginePolicyTest
```

## Repository scope

This repository contains app/library source, UI resources, build definitions and
generic tests. Local SDK paths, credentials, cookies, signing keys, device IDs,
private Hub addresses, operational notes, test logs, screenshots, release APKs
and the bundled WebView APK are excluded. Existing local operational scripts are
not part of this source snapshot. Hub notification policy is maintained in the
Hub, not in this client.
