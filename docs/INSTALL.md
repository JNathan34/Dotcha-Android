# Dotcha on your Galaxy S24 Ultra

**Start with a camera test.** It needs your glasses and Meta AI, and works without a ChatGPT account. For calls, you need internet access and a personal ChatGPT Dot with calling enabled. No OpenAI API key is needed.

## Install the app

1. Open the [latest release](https://github.com/JNathan34/Dotcha-Android/releases/latest) and download the file ending in `-S24-Ultra.apk`. You can also transfer it from the PC using USB or Quick Share.
2. Open **My Files → Downloads** or the folder you copied it into. Tap the APK, check that the app is **Dotcha**, then choose **Install**. If prompted, allow installation from the file manager you used. You can revoke that permission afterwards. If the phone blocks installation, read [Samsung’s guidance on Auto Blocker](https://www.samsung.com/us/support/answer/ANS10003636/). Follow any device management restrictions.
3. Open Dotcha. Leave [Meta AI](https://play.google.com/store/apps/details?id=com.facebook.stella) installed and your glasses paired with it. You can keep your other apps on the phone.

This is a privately signed ARM64 build, package `uk.plexpoint.dotcha`. If you have 1.0.0 or 1.0.1, install the new APK over your existing app once. Keep the existing installation to preserve settings and sign-in.

## Automatic updates

**Open Dotcha once after installing version 1.0.2 or later.** Automatic checks and downloads are enabled by default. They use [public GitHub Releases](https://github.com/JNathan34/Dotcha-Android/releases/latest) without a GitHub account, token or API key. If you previously turned updates off, Dotcha keeps that choice.

- **Check for updates** in **Settings → App updates → Check now**. The app shows the installed version, status and last successful check. Manual checks can use mobile data.
- **Automatic downloads** run about every six hours on unmetered networks, including most Wi-Fi connections. Android battery or network restrictions may delay them. Dotcha verifies the APK size, SHA-256, package ID, higher version and signing certificate.
- **Installation** waits until Dotcha is idle to avoid interrupting calls, capture or glasses standby. If Android requires permission, use **Settings → App updates → Allow installs from Dotcha**. This Android permission is separate from the initial installation through My Files. If [Android requests confirmation](https://developer.android.com/reference/android/content/pm/PackageInstaller.SessionParams#setRequireUserAction(int)), tap **Install update** and confirm.
- **Optional notifications** let you know when Android needs your input. A downloaded update also appears on Dotcha’s home screen. To stop background checks, switch off **Automatic updates**. Manual checks stay available.

<details>
<summary>See the update screen</summary>
<img src="https://raw.githubusercontent.com/JNathan34/Dotcha-Android/main/docs/screens/updates.png" width="320" alt="Dotcha App updates screen with automatic updates on and a Check now button">
</details>

**Previously connected a GitHub token in 1.0.1?** The app removes its old local copy when you upgrade. If you created a token solely for Dotcha, you can revoke it in [GitHub settings](https://github.com/settings/personal-access-tokens).

## Let Meta AI connect Dotcha

**Meta AI currently allows one Developer Mode app at a time.** Approving Dotcha can switch glasses access away from another developer app. This happens when you grant access in Meta AI. It does not uninstall the previous app. [Meta’s developer support explanation](https://github.com/meta/meta-wearables-dat-android/issues/197)

1. Put on your glasses. Turn on Bluetooth and Wi-Fi and check that Meta AI shows them as connected.
2. In **Meta AI → Settings → App settings → App info**, look for **Developer Mode**. In some versions, **App info** is directly under Settings. If the switch is hidden, tap the app version five times. Enable it for the connected glasses. If prompted, complete [Meta’s developer setup](https://wearables.developer.meta.com/docs/develop/) using your linked account. This is separate from Android USB debugging.
3. In Dotcha, tap **Register glasses in Meta AI → Continue**, grant **Nearby devices**, and approve the request in Meta AI. Return to Dotcha. The glasses icon opens connection details, including the Developer Mode and camera permission status.
4. Select **Preview** beside **Connect camera**, tap the camera button, and allow the glasses camera in Meta AI. Keep the phone unlocked during setup.
5. Wait for **Ready to shoot**, then press the round shutter. Use **Save to Gallery** if you want the original under **Pictures/Dotcha**. Close the photo, then use the square stop button to end the preview. Try **High resolution** for a single still without a viewfinder.

## Make a call

1. Tap **Sign in to ChatGPT**. Check the address before entering your details. Once you return to `chatgpt.com` and loading finishes, tap **Load my Dot**. Pick your Dot if several appear.
2. Allow the microphone for calls and notifications for call controls. The **Glasses remote** switch defaults to on. Turn it off if you prefer to call only from the screen.
3. Tap **Call [name]**. You can also call without glasses. Wait for **In call** and check the audio route before speaking. The sliders beside the call button open call options without dialling.
4. For a first photo question, point at a harmless object or a written number. Tap **Take a photo**, edit the question, check the destination and choose **Send photo** or **Discard**. Leaving the app clears an unapproved review.
5. **Message accepted** confirms the post. **Photo verified** means the receipt identified the attachment. Check the chat if you see **Receipt unknown**. Cancelling a transfer cannot recall a file already uploaded. Dotcha does not automatically resend it.

Dotcha follows [the original project’s unofficial ChatGPT integration](https://github.com/incago/Dotcha). Your account, workspace, provider sign-in rules and service changes can affect access. Use a personal Dot with calling enabled. If the sign-in screen offers **Update WebView**, update Android System WebView through Google Play and reopen Dotcha. If a provider declines embedded sign-in, use another normal sign-in method offered for your account.

## Use the glasses controls

Pause other media and choose the glasses in the Samsung **Media output** panel. Enable both calls and media for the glasses in Bluetooth settings. If the names differ, open the glasses icon and use **Use this audio output for my glasses** only when the displayed device really is the correct pair.

| Control | What happens |
| --- | --- |
| Double-tap or Next Track while the remote is ready | Call your selected Dot. Next Track from Android media controls can also dial. |
| Double-tap or Next Track during a call | End the call if Android forwards the command. The red phone button and call notification also hang up. |
| Triple-tap or Previous Track during standby | Switch between **Continuous standby** and **One call**. |
| Long-press the Dotcha launcher icon | **Call Dot** dials. **Auto-connect glasses** tries to resume an existing unlimited standby. |

Wait for the long–short standby tone before redialling. Keep Dotcha in the background for standby. Another media app, Android power management, removing the app from Recents or a disconnected audio route can interrupt it. Reopen Dotcha to restore readiness. Reconnection alone never dials or takes a photo. With notifications allowed, Dotcha can remind you to reopen it when standby ends or a background recovery needs attention. Reminders are limited to one every 15 minutes.

## Ask by voice

Start unlocked, in a connected call with the microphone unmuted. Tap **Enable hands-free → Allow while locked** with the registered glasses selected for call audio. Wait for three short tones. Nearby voices can trigger a photo. The call still sends audio to your Dot.

| Language | Send one photo immediately | Ask first | Confirm within 10 seconds | Stop listening |
| --- | --- | --- | --- | --- |
| English | Check with my glasses | What is this? | Take a photo | Turn off hands-free |
| Español | Mira con mis gafas | ¿Qué es esto? | Haz una foto | Desactiva el manos libres |
| 한국어 | 안경으로 확인해 줘 | 이거 뭐야? | 찍어 줘 | 핸즈프리 꺼 줘 |
| 日本語 | メガネで確認して | これは何？ | 写真を撮って | ハンズフリーをオフにして |
| 简体中文 | 用眼镜看一下 | 这是什么？ | 拍照 | 关闭免提 |

**Ask by voice** is a separate one-shot option. Choose review or immediate send, then speak the command within seven seconds. English recognition uses a bundled model. The other languages depend on the phone’s installed on-device recognition service. If speech is unavailable during a call, use the on-screen shutter and type the question.

**Quick capture**, **Keep camera connected**, **Prepare for the first photo**, **Send with glasses button** and **Auto-start hands-free** are opt-in. A warm preview can run for 60 seconds after a shot or preparation. A short press of the physical top button can **send one photo immediately**, including while locked, only during an enabled hands-free session. Firmware may intercept the press. Muting stops hands-free. Unmuting does not restart it.

## Disconnect

End any call. Use **Settings → Disconnect** to clear the local ChatGPT session, Dot selection and pending call references. Use **Connection details → Unregister glasses** separately for Meta AI access. Existing Gallery files and messages already sent to ChatGPT remain in their respective apps.
