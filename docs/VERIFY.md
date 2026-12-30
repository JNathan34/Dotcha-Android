# Verification

## What was exercised

The Windows checks use local fixtures and Robolectric's Android framework and native graphics. They require neither a ChatGPT session nor paired glasses.

| Area | Evidence |
| --- | --- |
| Release startup | The real release source set on simulated API 34, 35 and 36. No preselected Dot, simulated session, call or service. The debug-only simulation switch is absent. |
| Android screens | Compose interactions, dark mode, five languages, portrait layouts from 320 to 412 dp wide, landscape, review, keyboard editing, cancellation, call state, reconnect, diagnostics, settings and history. Renders are in [screens](screens). |
| Call safety | An ordinary relaunch and a public callback URI do not dial. Old notification controls cannot affect the next call. Standby reminders require permission, have no call actions and respect the 15-minute limit. Late creation, cancellation, server cleanup, conflicts, microphone state and audio-only offers are tested. |
| Standby | A simulated Bluetooth route on API 34, 35 and 36 exercises the real service, foreground notification and removal from Recents. The checks cover first wear after closing the screen, repeat wear, headset Pause and Stop events, loss of the Meta AI connection, competing audio, stale gestures, camera use and explicit opt-out. Upgrade tests cover the old off setting. A simulated Android service restart checks the permissions, saved pair and continuous standby policy, plus safe shutdown if the signed-in account cannot be verified. |
| Sounds | Virtual time covers double rings, the initial Bluetooth switch, reconnection, cancellation, redial during the end sound, audio focus and missing routes. Android framework tests inspect SoundPool playback requests on simulated media and call outputs. Touch tests check the 48 dp buttons and inert text, pause during playback and gaps, resume, switching sounds and exiting. The APK verifier checks the nine sound files against source, PCM timing, both ring frequencies and the rising and falling tones. |
| Photos | Checks cover full-size I420 conversion, preview buffer reuse, both sensor rotations, full-size originals, manual rotation, review, discard, cancellation, receipts and recipient changes. |
| Gallery | A local Android content provider checks the app and folder filters, media order, read-only sharing, full-size saving, failure cleanup and reopening a shot for display or a private avatar. |
| Recording | Tests exercise the frame pool, rate measurement, encoder thread, backpressure, stopping twice, short recordings and error cleanup. A Windows check fed synthetic I420 frames through the compiled preview and recording queues. FFmpeg via PyAV encoded and decoded the recorder output at all nine size and frame-rate combinations. Checks covered portrait dimensions, timing, frame count, colour bands and a moving mark. Android’s EGL and MediaRecorder path requires the device test below. |
| Appearance | Compose tests check switch geometry, colour choices, crop and zoom controls, activity recreation, cancellation, restoring the original and reloading a private photo. Repeated flings sample the footer, header and scroll limits over eight frames and after settling in Settings, Preview sounds, Connection details, Auto-connect glasses, Remote recovery history and Speed and battery. The same test checks the call and options lists. |
| Personalisation | The original tint and crop format migrates to the new editor. Shape, expression, eyewear, headwear, neckwear, cheeks, colours and motion save together. Tests exercise portrait, narrow dark mode, landscape and large text. |
| Pet library | Offline fixtures exercise nine-row sheets, directional frames in eleven-row sheets, names, dimensions, local storage, multi-file selection, multi-pet ZIPs, duplicate imports, removal, invalid images and archive paths. Private artwork is excluded from source, screenshots and releases. |
| Launcher | Checks cover all 120 icon resources, the original default component and atomic switches between icons. [Native renders](screens/launcher-layout.png) measure the margin around every drawer icon and a shortcut for each character. An existing shortcut is updated once without adding a pin. The APK verifier checks every compiled alias and the independent Meta callback. Samsung’s icon cache and pin confirmation require a phone. |
| Call setup | A local channel check sends no HTTP request. Tests cover an unresponsive document, cancellation, an ordinary dial with no cleanup phase, overlapping previous-call checks, the shared cleanup timeout and a burst of notifications without reopening the activity. A test holds one hangup open, checks local mute and close, then verifies exactly one new connection and one stop per call. |
| Fast redial | A simulated glasses route drops its media output, then restores it. Tests send Play and Next Track, reject duplicate events and cancel a queued command on removal. The Android route and server timings in these tests are synthetic. |
| Notification categories | The Settings row opens the standby channel. Tests exercise a blocked standby channel, in-call controls and cleanup while the service stays active. |
| Meta | Actual SDK initialization and Mock Device Kit registration state on the JVM. Tests cover the [setup dialog](screens/glasses-setup.png), its guide link, unknown Developer Mode status, missing companion app, missing glasses and a late error during sign-in. |
| Commands | Language parsing, negation, confirmation, expiry, mute, physical shutter filtering and binding of consent to the glasses, audio output and Dot thread. |
| English speech | A separate PC check used the packaged recogniser model, two synthetic voices and 58 recordings in 10 ms PCM chunks. Both voices matched “Capture”, “What am I looking at?”, “Take a photo” and “Check with my glasses”. All 32 non-command samples were ignored. One rendition of the longer “Capture a photo” fell below the confidence threshold. Real microphone, noise and accent performance may vary. |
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

Nine instrumentation cases compile with `:app:assembleDebugAndroidTest`. Run them on an isolated Android test device with a current WebView. First check `adb devices -l`. Use a dedicated target and the debug package only. Do not run the connected suite across unrelated devices.

```powershell
$env:ANDROID_SERIAL = '<authorized-test-device-serial>'
.\gradlew.bat :app:connectedDebugAndroidTest
```

- `WearablesTest` uses Meta’s Mock Device Kit for wear state and camera permission, session reuse and full still capture, preview and still capture, and capture-button filtering. Its native Android pairing library cannot run in the Windows JVM.
- `NativeAudioTest` uses two local WebRTC peers. Recording and playout stay disabled. It checks audio-only SDP, connectivity, an output signal over the data channel and cleanup.
- `ClipRecordingTest` sends synthetic I420 frames through the app’s EGL and MediaRecorder path at each size, checks portrait geometry, colour orientation, silent video and Gallery publication, then deletes the test clips.
- `WebChannelTest` uses local documents with networking blocked. It checks the private world, top-level origin, cookie policy and the response path. It walks through local stand-ins for each sign-in page and verifies that Dot lookup stays unavailable on redirects and provider pages. It also resizes a clipped panel and sends a tap to the actual WebView. No user account is involved.

These nine cases are **compiled and unrun** until executed on Android.

## First test on an S24 Ultra

Use a spare piece of paper with a random number as the only photo subject. Keep accounts, names and private information out of screenshots and logs.

1. Follow [installation](INSTALL.md) and check that Dotcha launches without calling or requesting the phone camera. Open the glasses icon and confirm that the registration and wear state reflect Meta AI.
2. Use **Preview** and compare the orientation of a full-resolution still and a quick shot with the live view. Check the dimensions after saving in **Pictures/Dotcha**. Try **Photo only** without a preview. Record a short clip with and without sound, stop, play it in Gallery and check **Movies/Dotcha**. Check that leaving the camera stops recording.
   - Choose **Settings → Camera → Video resolution → 720p** and **Frame rate → 30 fps**. Verify that changing one leaves the other and the still-photo choice intact. Compare the received dimensions and rate with the saved clip. Varying delivery is possible.
   - Fling several settings lists to the end. Hold a finger there and release, then fling again. Try larger text, gesture navigation and three-button navigation. The last row and header should stay still. Swipe down on the header to dismiss.
3. Open **Sign in to ChatGPT**. Verify that `auth.openai.com` shows an account chooser or the full form. Confirm that waiting 12 seconds keeps the form intact. Open and dismiss the keyboard, complete sign-in and check that **Load my Dot** becomes available back on `chatgpt.com`. Select the correct Dot, place an unlocked call and confirm that the glasses carry both microphone and playback audio. Mute and unmute from the app and notification. End the call and verify the microphone indicator clears.
4. During a new call, review and discard one photo. Start a second review and background the app before sending. Confirm no chat post for either. Explicitly send one harmless photo question and check the correct chat, the receipt and the spoken answer separately.
5. Test one-shot voice review before enabling hands-free. Try a negative phrase and let a pending confirmation expire. Neither should take a photo. Say “Capture” once. Then ask “What am I looking at?” and confirm with “Take a photo” after the tone. Check each post separately. Muting must stop hands-free.
6. Test **Quick capture**, **Keep camera connected** and **Prepare for the first photo** separately. Preparation should never take a still. Check that the preview closes on timeout, mute and hang-up. If testing the optional shutter, use one short press and verify one message. A hold, double press or pause must not send one.
7. With other media paused, wait for remote readiness, swipe Dotcha out of Recents and check **Active apps**. Test the remote first unlocked, then locked. Confirm that removing or folding the glasses suspends standby, that reconnecting alone does not dial and that the duration and one-call settings are honoured. Check calls after competing audio, a brief network interruption and a Bluetooth disconnect.
   - Check **Settings → Sounds → Preview sounds**. Try the text first, then the round button. Pause during a ring and between pairs. Check that the button resets after the third pair. Listen for regular double rings while connecting, a rising pair on connection and a falling pair on hangup. Cancel before connection and check for a single end sound and no further rings. Disable **Call sounds** and repeat. The remote standby and photo sounds should remain independent.
   - After an update, open Dotcha with the registered glasses in their case, then leave the screen. Put them on and check for the standby sound. Fold and wear them again. Repeat after playing music, then switch the remote off explicitly and make sure it stays off. Check the app drawer icon, pinned shortcut and Icon tab for space around the character.
   - While connected, double-tap once and check that both directions of audio stop. Double-tap again after about half a second and check for one new call. Repeat once standby is ready, with the screen locked, and with the phone unlocked. Compare the stage times in **Call options → ⋯ → Recent calls**.
   - Open **Settings → Glasses remote → Standby notification**, disable **Glasses standby** and keep **Dot calls** on. Check that standby stays in Active apps, the in-call controls appear and then disappear on hangup, and the setting reports **Off** on return. Re-enable the category and repeat.
8. Disconnect from ChatGPT and reopen. The previous Dot must not load. Unregister the glasses only if you want to remove Dotcha’s Meta access.
