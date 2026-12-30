<p align="center">
  <img src="app/src/main/res/drawable-nodpi/dot_avatar.png" width="112" alt="">
</p>
<h1 align="center">Dotcha for Android</h1>
<p align="center">
  Call your ChatGPT Dot from your Ray-Ban Meta glasses.<br>
  Take a photo mid-call and hear the answer through your glasses.
</p>
<p align="center">
  <strong><a href="https://github.com/JNathan34/Dotcha-Android/releases/latest">Get the signed APK</a></strong>
  &nbsp; · &nbsp; <a href="docs/INSTALL.md">Set up your glasses</a>
  &nbsp; · &nbsp; <a href="docs/INSTALL.md#automatic-updates">Automatic updates</a>
</p>

**Galaxy S24 Ultra · Android 13+ · ARM64**<br>
This native Kotlin and Jetpack Compose port of [incago/Dotcha, iOS build 51](https://github.com/incago/Dotcha/tree/93fa7a84f8a3d1317cac06365f08a346384fbed5) runs alongside Meta AI. Pair your glasses there, then try the standalone camera in Dotcha before signing into ChatGPT.

> **New in 1.0.8** · [Glasses remote](docs/INSTALL.md#use-the-glasses-controls) can resume when you put the glasses back on. Listen for a [steady double ring](https://raw.githubusercontent.com/JNathan34/Dotcha-Android/main/docs/call-sounds.wav) while a call connects. [Preview sounds](docs/screens/sounds.png) has individual Play and Pause buttons, and [launcher icons](docs/screens/launcher-layout.png) give your pet more room.

<p align="center"><a href="docs/INSTALL.md#personalise-your-dot"><img src="docs/screens/pets.gif" width="560" alt="Animated previews of the kitten, cloud and pixel moth drawn by Dotcha"></a></p>

> **Update** in **Settings → App updates → Check now**. [Sign-in help](docs/INSTALL.md#sign-in-to-chatgpt) · [Meta AI setup](docs/INSTALL.md#let-meta-ai-connect-dotcha)

## Screenshots

| First launch | Home | In a call |
| --- | --- | --- |
| <img src="docs/screens/first-launch.png" width="242" alt="Dotcha home before setup"> | <img src="docs/screens/home.png" width="242" alt="Home with Luna selected and the remote ready"> | <img src="docs/screens/call.png" width="242" alt="In-call controls and visual questions"> |

| Glasses preview | Review before sending | Dark theme |
| --- | --- | --- |
| <img src="docs/screens/camera.png" width="242" alt="Simulated preview and shutter"> | <img src="docs/screens/review.png" width="242" alt="Photo, editable question and send controls"> | <img src="docs/screens/dark.png" width="242" alt="Home in dark mode"> |

| Personalise your Dot | Gallery | Settings |
| --- | --- | --- |
| <img src="docs/screens/picture.png" width="242" alt="Choose a shape, then a colour"> | <img src="docs/screens/gallery.png" width="242" alt="Gallery filters and an unsaved photo ready to review"> | <img src="docs/screens/settings.png" width="242" alt="Settings with glasses and camera controls"> |

The first screen is a release test render. The others use a fictional Dot and simulated glasses. The demo disables video recording. [Verification and hardware checklist](docs/VERIFY.md) · [Sources and notices](THIRD_PARTY.md)

## Automatic updates

**Automatic updates are on by default.** Dotcha checks public GitHub Releases without a GitHub account or token. You can view the installed version, check manually or turn off updates in **Settings → App updates**. The updater runs independently of Meta AI and ChatGPT.

| Stage | What Dotcha does |
| --- | --- |
| Check | Requests the latest stable GitHub release every six hours on unmetered networks, subject to Android scheduling. **Check now** also works on mobile data. |
| Verify | Checks the asset name, byte count, SHA-256, package ID, higher version code and the signing certificate of the installed app. |
| Install | Waits until Dotcha is idle. If Android needs permission, tap **Allow installs from Dotcha** under **Settings → App updates**. Confirm the update if prompted. |

Only published stable releases trigger updates. See the [update guide](docs/INSTALL.md#automatic-updates) and [App updates screen](docs/screens/updates.png).

## What's included

- Keep Classic, customise one of 11 animated pets or bring your own photo or ChatGPT or Codex pet sheet. Choose a shape once, then change its colour, face, glasses, headwear and neckwear independently. [See the editor](docs/INSTALL.md#personalise-your-dot).
- Light and dark layouts, nine [sound previews](docs/screens/sounds.png) and an English, Spanish, Korean, Japanese and Simplified Chinese interface.
- A standalone camera with [Meta’s Android toolkit](https://github.com/meta/meta-wearables-dat-android), portrait correction, adjustable photo size and local MP4 video with optional microphone sound. The Gallery shows photos and videos saved by Dotcha. You can browse, play or share them without signing in.
- ChatGPT sign-in in a private Android WebView, Dot selection, session restoration, audio-only WebRTC calls, mute and hang-up, Bluetooth routing, background controls and call recovery.
- Photo review, typed questions, one-shot voice requests and opt-in hands-free capture. The same chat receives a JPEG and the question. The camera preview stays local. Failed transfers are never automatically resent.
- Timed or unlimited glasses standby, a one-call option, optional quick capture and camera warm-up, launcher shortcuts, recovery history and capture, battery and call diagnostics.

The original uses unofficial ChatGPT interfaces, as does this port. Calls require an eligible personal Dot and a working embedded sign-in. Service changes can break the integration. There is no API key, companion server or custom account backend. Use the [setup guide](docs/INSTALL.md) to check the camera independently of the account.

**Developer Mode.** This personal build sets the Meta app ID and client token to `0`. [Register with Meta Wearables](https://wearables.developer.meta.com/signup/landing/), finish verification, link the personal account used in Meta AI and enable Developer Mode for your glasses. [Meta reports a one-app limit in Developer Mode](https://github.com/meta/meta-wearables-dat-android/issues/197). Connecting Dotcha may change which developer app can use the glasses.

## Android-specific behaviour

| Area | Implementation |
| --- | --- |
| Calls and lock screen | An Android foreground service, call notification, audio focus, communication-device selection and a temporary media session. Android and glasses firmware decide whether to forward a gesture. |
| Standby | Swiping away the activity leaves an already running foreground service in [Active apps](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping). Android’s Stop control still ends the process. Reconnecting the same glasses never dials automatically. |
| Recording | Dotcha records the decoded [glasses stream](https://github.com/meta/meta-wearables-dat-android/blob/main/.cursor/rules/camera-streaming.mdc#resolution-options) at up to 720 × 1280. A full-resolution still uses the separate photo interface. Videos stay on the phone unless you share them. |
| Shortcuts | Long-press the app icon for **Call Dot** and **Auto-connect glasses**. These are launcher shortcuts. No system automation is installed. |
| Photo transport | The Meta SDK chooses the link. Connection details report an unknown transfer route when the SDK cannot identify the route. |
| Speech | English uses the bundled small Vosk model on a copy of the WebRTC microphone frames. Other languages request Android on-device recognition from the same audio via a pipe. Device and language support varies. |
| Sign-in | Dotcha opens [ChatGPT’s account link](https://chatgpt.com/auth/login_with?callback_path=%2F) in Android System WebView. OpenAI handles the form. The app waits for the ChatGPT page and its isolated message channel before enabling Dot lookup. **Fit page** changes the layout without reloading. |

## Build

This is an independent Android Studio project. The iOS checkout is optional and is only needed to refresh imported translations. The Gradle wrapper, artwork, signalling scripts, UI resources, tests and speech model are included.

- Use a recent Android Studio with its bundled JDK, the Android 37 SDK and Android SDK Build Tools 36.0.0. This project was built with JBR 25, Gradle 9.8.2, Android Gradle Plugin 9.4.1 and Kotlin Compose compiler 2.4.20.
- Set `ANDROID_HOME` and `JAVA_HOME` or open the project in Android Studio. The first build downloads Maven and Gradle dependencies. The project uses Google Maven and Maven Central.
- Minimum Android 13 (API 33). Target API 36. Version 1.0.8, code 59. The release APK is ARM64. The debug app uses a separate package with the `.debug` suffix and cannot install release updates.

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

See [Publishing a signed release](docs/RELEASING.md) for the local build, verification and GitHub release procedure.

## Privacy and data

The WebView keeps its own site data, separate from Chrome and the ChatGPT app. It allows third-party cookies during interactive sign-in for provider and verification screens. It blocks them again when Dots load, during calls and when restoring an account. Dotcha stores selection IDs, local settings, pending call IDs, a fingerprint for the approved device/output pairing, any enabled hands-free grant and a small log of recovery outcomes. The updater makes anonymous requests to GitHub. Versions from 1.0.2 discard any update credential saved by 1.0.1 and preserve your update preference. Android backup and device transfer are excluded. The Meta SDK analytics opt-out is set.

ChatGPT receives live call audio. A submitted photo question sends one JPEG and its text. The standalone camera holds the latest image in memory and saves to the Gallery only on request. Call measurements and command outcomes are kept in memory, with no saved microphone recordings or transcripts. Keep private objects out of view during tests. Nearby voices can trigger hands-free commands.

Disconnect the ChatGPT session and unregister the glasses independently in Dotcha. Neither action deletes previously posted chat content. See [the setup guide](docs/INSTALL.md) for controls and troubleshooting.
