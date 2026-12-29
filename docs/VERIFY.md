# Verification

## What was exercised

The Windows checks use local fixtures and Robolectric's Android framework and native graphics. They require neither a ChatGPT session nor paired glasses.

| Area | Evidence |
| --- | --- |
| Release startup | The real release source set on simulated API 34, 35 and 36. No preselected Dot, simulated session, call or service. The debug-only simulation switch is absent. |
| Android screens | Compose interactions, dark mode, five languages, portrait layouts from 320 to 412 dp wide, landscape, review, keyboard editing, cancellation, call state, reconnect, diagnostics, settings and history. Renders are in [screens](screens). |
| Call safety | An ordinary relaunch and a public callback URI do not dial. Old notification controls cannot affect the next call. Standby reminders require permission, have no call actions and respect the 15-minute limit. Late creation, cancellation, server cleanup, conflicts, microphone state and audio-only offers are tested. |
| Photos | I420 conversion, resizing, manual review and discard, in-flight cancellation, receipt validation and destination changes use local images and scripted responses. |
| Meta | Actual SDK initialization and Mock Device Kit registration state on the JVM. Tests cover the [setup dialog](screens/glasses-setup.png), its guide link, unknown Developer Mode status, missing companion app, missing glasses and a late error during sign-in. |
| Commands | Language parsing, negation, confirmation, expiry, mute, physical shutter filtering and binding of consent to the glasses, audio output and Dot thread. |
| English speech | A separate PC test using the packaged model and two synthetic voices in 10 ms PCM chunks matched the four commands per voice and rejected eleven other utterances per voice. This does not measure microphone, noise or accent performance on a phone. |
| Browser contract | Node tests run the supplied signalling and photo scripts and the Android wrapper against local, synthetic web responses. |
| Sign-in | Tests cover the account link, approved origins, the return path, a slow redirect, manual retry and the native sign-in control below ChatGPT home. Compose tests cover 384 dp portrait, 320 dp portrait and 832 dp landscape widths. A test-only WebView shadow applies the parent’s bounds because Robolectric has no Chromium layout provider. |
| Update screen | Release UI tests on Android 14, 15 and 16 verify automatic scheduling at launch, the absence of a token form, the manual check button, the on/off switch and navigation back to Settings. |
| Release feed | Tests cover numeric version order, duplicate or missing APKs, prereleases, digest and size checks, restricted redirects, partial transfers, anonymous requests to both the API and the download host, and recovery after a rate limit or missing release. |
| Installation policy | Simulated jobs and installer responses cover unmetered scheduling, idle retries, revoked releases, permission gates, a call starting while staging, mismatched certificates and package names, and Android confirmation or cancellation. |
| APK | Signature, package, permissions, asset equality, ARM64-only contents, 16 KiB ZIP/ELF alignment and absence of test recordings and demo IDs. |

The release was built and signed on Windows. The phone and paired glasses were unavailable during testing. The Windows Android Emulator could not boot with software CPU emulation. Physical Bluetooth routing, real account access, WebView provider compatibility, a live Dot call, camera transfer, lock-screen gestures and Samsung background behaviour remain unverified.

The 1.0.4 account link reached an OpenAI account chooser in a desktop browser with an existing session. **Use another account** opened a full page on `auth.openai.com` with an email field and provider buttons. Layout checks at 320, 360, 384, 412 and 805 CSS pixels found all controls within the available width. No credentials were entered. This confirms the web route and layout. Signing in from a fresh Android WebView, returning to ChatGPT and loading a Dot still require a phone test.

The compiled Android release client checks the public GitHub release on a desktop JVM without credentials. See the verification report attached to each release for the build and signing results. Samsung background scheduling and installation still require a phone test.

## Update check on the phone

1. Install 1.0.2 or newer and open Dotcha on Wi-Fi. Check **Settings → App updates** for the correct version, last check time and an enabled automatic update switch. No GitHub sign-in should appear.
2. On the next signed release, verify that the file downloads on unmetered internet. Leave the app idle. If prompted by Android, confirm the install. Confirm that settings, sign-in and glasses access survive the update.
3. Repeat with automatic updates disabled. No background download should start. A manual check should still work.
4. Turn automatic updates on again. Disconnect Wi-Fi and reconnect after a missed check. Verify that the next check succeeds and the app still offers no GitHub sign-in or token prompt.

## Repeat the checks

Run the commands in [the build instructions](../README.md#build). Gradle stores reports in `app/build/reports`, JUnit XML under `app/build/test-results` and the rendered screens in `app/build/screens`. The generated reports contain test and local build paths, so they stay outside the source archive.

For the offline UI demo, install a debug build, open the glasses icon and enable **Use simulated glasses**. Choose **Connect camera** for the colour bars. The sign-in flow uses fictional Dots in this mode. The signed personal release never automatically falls back to test data.

## Android-only tests

Eight instrumentation cases compile with `:app:assembleDebugAndroidTest`. Run them on an isolated Android test device with a current WebView. First check `adb devices -l`. Use a dedicated target and the debug package only. Do not run the connected suite across unrelated devices.

```powershell
$env:ANDROID_SERIAL = '<authorized-test-device-serial>'
.\gradlew.bat :app:connectedDebugAndroidTest
```

- `WearablesTest` uses Meta’s Mock Device Kit for wear state and camera permission, session reuse and full still capture, preview and still capture, and capture-button filtering. Its native Android pairing library cannot run in the Windows JVM.
- `NativeAudioTest` uses two local WebRTC peers. Recording and playout stay disabled. It checks audio-only SDP, connectivity, an output signal over the data channel and cleanup.
- `WebChannelTest` uses local documents with networking blocked. It checks the private world, top-level origin, cookie policy and the response path. It walks through local stand-ins for each sign-in page and verifies that Dot lookup stays unavailable on redirects and provider pages. It also resizes a clipped panel and sends a tap to the actual WebView. No user account is involved.

These eight cases are **compiled and unrun** until executed on Android.

## First test on an S24 Ultra

Use a spare piece of paper with a random number as the only photo subject. Keep accounts, names and private information out of screenshots and logs.

1. Follow [installation](INSTALL.md) and check that Dotcha launches without calling or requesting the phone camera. Open the glasses icon and confirm that the registration and wear state reflect Meta AI.
2. Before signing in, preview the glasses camera. Take one photo, save it, and verify a single original under **Pictures/Dotcha**. Stop the camera. Try a high-resolution still and confirm the preview stays closed.
3. Open **Sign in to ChatGPT**. Verify that `auth.openai.com` shows an account chooser or the full form. Confirm that waiting 12 seconds keeps the form intact. Open and dismiss the keyboard, complete sign-in and check that **Load my Dot** becomes available back on `chatgpt.com`. Select the correct Dot, place an unlocked call and confirm that the glasses carry both microphone and playback audio. Mute and unmute from the app and notification. End the call and verify the microphone indicator clears.
4. During a new call, review and discard one photo. Start a second review and background the app before sending. Confirm no chat post for either. Explicitly send one harmless photo question and check the correct chat, the receipt and the spoken answer separately.
5. Test one-shot voice review before enabling hands-free. Try a negative phrase and let a pending confirmation expire. Neither should take a photo. Confirm one deliberate request, then mute and verify that unmuting leaves hands-free off.
6. Test **Quick capture**, **Keep camera connected** and **Prepare for the first photo** separately. Preparation should never take a still. Check that the preview closes on timeout, mute and hang-up. If testing the optional shutter, use one short press and verify one message. A hold, double press or pause must not send one.
7. With other media paused, test the remote first unlocked, then locked. Confirm that doffing or folding the glasses suspends standby, that reconnecting alone does not dial and that the duration and one-call settings are honoured. Check calls after competing audio, a brief network interruption and a Bluetooth disconnect.
8. Disconnect from ChatGPT and reopen. The previous Dot must not load. Unregister the glasses only if you want to remove Dotcha’s Meta access.
