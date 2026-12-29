# Dotcha for Android

A native Kotlin and Jetpack Compose port of [incago/Dotcha, iOS build 51](https://github.com/incago/Dotcha/tree/93fa7a84f8a3d1317cac06365f08a346384fbed5) for a Galaxy S24 Ultra. It runs alongside Meta AI. Pair your glasses there, then open Dotcha to use the camera, call a personal ChatGPT Dot and ask about a still photo in the same conversation.

**[Install and connect the glasses](docs/INSTALL.md)** · [Verification and hardware checklist](docs/VERIFY.md) · [Sources and notices](THIRD_PARTY.md)

| First launch | Home | In a call |
| --- | --- | --- |
| <img src="docs/screens/first-launch.png" width="242" alt="Dotcha home before setup"> | <img src="docs/screens/home.png" width="242" alt="Home with Luna selected and the remote ready"> | <img src="docs/screens/call.png" width="242" alt="In-call controls and visual questions"> |

| Glasses preview | Review before sending | Dark theme |
| --- | --- | --- |
| <img src="docs/screens/camera.png" width="242" alt="Simulated preview and shutter"> | <img src="docs/screens/review.png" width="242" alt="Photo, editable question and send controls"> | <img src="docs/screens/dark.png" width="242" alt="Home in dark mode"> |

These are Compose test renders. The first screen uses the release variant. The other screens use a fictional Dot, a test image and offline responses in the debug build. None are captures from a physical phone.

## What's included

- The original avatar, launcher artwork, six feedback sounds, light and dark layouts, animated in-call avatar and English, Spanish, Korean, Japanese and Simplified Chinese UI.
- [Meta’s Android device toolkit](https://github.com/meta/meta-wearables-dat-android) for registration, wear status, glasses permissions, preview, high-resolution photos and optional shutter input. The camera works independently of ChatGPT. Saving writes only the chosen image to Gallery.
- ChatGPT sign-in in a private Android WebView, Dot selection, session restoration, audio-only WebRTC calls, mute and hang-up, Bluetooth routing, background controls and call recovery.
- Photo review, typed questions, one-shot voice requests and opt-in hands-free capture. The same chat receives a JPEG and the question. The camera preview stays local. Failed transfers are never automatically resent.
- Timed or unlimited glasses standby, a one-call option, optional quick capture and camera warm-up, launcher shortcuts, recovery history and capture, battery and call diagnostics.

The original uses unofficial ChatGPT interfaces, as does this port. Calls require an eligible personal Dot and a working embedded sign-in. Service changes can break the integration. There is no API key, companion server or custom account backend. Use the [setup guide](docs/INSTALL.md) to check the camera independently of the account.

**Developer Mode.** This personal build sets the Meta app ID and client token to `0`. Enable Developer Mode for your glasses in Meta AI. [Meta reports a one-app limit in Developer Mode](https://github.com/meta/meta-wearables-dat-android/issues/197). Connecting Dotcha may change which developer app can use the glasses.

## Android-specific behaviour

| Area | Implementation |
| --- | --- |
| Calls and lock screen | An Android foreground service, call notification, audio focus, communication-device selection and a temporary media session. Android and glasses firmware decide whether to forward a gesture. |
| Standby | Reconciles the registered pair and Bluetooth output while the process and service are available. Relaunching validates the saved Dot. There is no boot receiver or automatic dial on connection. |
| Shortcuts | Long-press the app icon for **Call Dot** and **Auto-connect glasses**. These are launcher shortcuts. No system automation is installed. |
| Photo transport | The Meta SDK chooses the link. Connection details report an unknown transfer route when the SDK cannot identify the route. |
| Speech | English uses the bundled small Vosk model on a copy of the WebRTC microphone frames. Other languages request Android on-device recognition from the same audio via a pipe. Device and language support varies. |
| Sign-in | Requires an Android System WebView with isolated JavaScript execution worlds. The native channel accepts the exact ChatGPT HTTPS origin in the main frame. If support is missing, update the provider in Google Play. |

## Build

This is an independent Android Studio project. The iOS checkout is optional and is only needed to refresh imported translations. The Gradle wrapper, artwork, signalling scripts, UI resources, tests and speech model are included.

- Use a recent Android Studio with its bundled JDK, the Android 37 SDK and Android SDK Build Tools 36.0.0. This project was built with JBR 25, Gradle 9.8.2, Android Gradle Plugin 9.4.1 and Kotlin Compose compiler 2.4.20.
- Set `ANDROID_HOME` and `JAVA_HOME` or open the project in Android Studio. The first build downloads Maven and Gradle dependencies. The project uses Google Maven and Maven Central.
- Minimum Android 13 (API 33). Target API 36. Version 1.0.0, code 51. The release APK is ARM64. The debug app uses a separate package with the `.debug` suffix.

On Windows PowerShell, from this folder, run the following commands.

```powershell
.\gradlew.bat :app:test :app:lintDebug :app:lintRelease :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease
node --test tests/*.test.mjs
.\tools\Sign-Local.ps1 -SkipBuild
python .\tools\verify_apk.py
.\tools\Install-S24Ultra.ps1 -CheckOnly
```

The signing helper without `-SkipBuild` builds first. It creates or reuses a private signing identity under `%USERPROFILE%\.android\dotcha-private`. Preserve the PKCS#12 file and protected password under the same Windows user profile. The password uses Windows DPAPI. Neither file is part of this project or its ZIP. A new signing identity cannot update a previously installed copy signed with another key.

The optional installer requires the Android SDK and one authorized Galaxy S24 Ultra. It checks the checksum, signature, package, device model, Android version and ABI. Run `.\tools\Install-S24Ultra.ps1` after checking the target. It uses an in-place install, opens Dotcha and leaves account and glasses approvals to the phone owner.

For a registered Meta project, the optional `mwdat_application_id` and `mwdat_client_token` properties can be provided in the ignored `local.properties` file. Check [Meta's tooling and release guidance](https://github.com/meta/meta-wearables-dat-android/blob/main/CHANGELOG.md) before selecting a release channel. The developer-only camera and input paths require separate eligibility review.

## Privacy and data

The WebView keeps its own site data. Dotcha stores selection IDs, local settings, pending call IDs, a fingerprint for the approved device/output pairing, any enabled hands-free grant and a small log of recovery outcomes. No access tokens or passwords are copied into app preferences. Android backup and device transfer are excluded. The Meta SDK analytics opt-out is set.

ChatGPT receives live call audio. A submitted photo question sends one JPEG and its text. The standalone camera holds the latest image in memory and saves to the Gallery only on request. Call measurements and command outcomes are kept in memory, with no saved microphone recordings or transcripts. Keep private objects out of view during tests. Nearby voices can trigger hands-free commands.

Disconnect the ChatGPT session and unregister the glasses independently in Dotcha. Neither action deletes previously posted chat content. See [the setup guide](docs/INSTALL.md) for controls and troubleshooting.
