# Dotcha on your Galaxy S24 Ultra

**You can set up either connection first.** The glasses camera works without ChatGPT. You can sign in and call without registering the glasses. For calls, you need internet access and a personal ChatGPT Dot with calling enabled. No OpenAI API key is needed.

On 1.0.2 or later, open **Settings → App updates → Check now**. Install over the current app to keep your sign-in and glasses connection. [Camera and Gallery](#camera-and-gallery) · [Glasses remote](#use-the-glasses-controls) · [Sign-in help](#sign-in-to-chatgpt) · [Glasses setup](#let-meta-ai-connect-dotcha)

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

**If Meta says you need a verified developer account**, tap **Register with Meta Wearables** in Dotcha or open [Wearables Developer Centre registration](https://wearables.developer.meta.com/signup/landing/). Complete the email check, account setup and review on Meta’s site. Use [Developer Centre login](https://wearables.developer.meta.com/devcenter/) if you already have a developer account.

In the Developer Centre, check **Team → Verification**. For personal development, follow the individual verification steps Meta offers. Verifying an email alone does not complete identity verification. Under **Team → Members**, choose **Connect** for the personal account you use with your glasses in Meta AI. Follow the link Meta supplies. [Meta’s account-linking guidance](https://github.com/meta/meta-wearables-dat-ios/issues/407) covers the separate developer and personal accounts.

**Meta AI currently allows one Developer Mode app at a time.** Approving Dotcha can switch glasses access away from another developer app. This happens when you grant access in Meta AI. It does not uninstall the previous app. [Meta’s developer support explanation](https://github.com/meta/meta-wearables-dat-android/issues/197)

1. Put on your glasses. Turn on Bluetooth and Wi-Fi and check that Meta AI shows them as connected.
2. In the **Meta AI app**, open your profile or the main menu and choose **App settings → App info**. Some versions put **App info** directly under **Settings**. Tap **App version** five times to reveal **Developer Mode**. Enable it for your connected glasses. If prompted, complete [Meta’s developer setup](https://wearables.developer.meta.com/docs/develop/) using your linked account. Samsung Developer options and USB debugging are separate.
3. Check the glasses row in **App info**. If **DAT SDK** says **Not installed**, tap **Install** and wait for a version number. [Meta support describes the steps](https://github.com/meta/meta-wearables-dat-android/issues/129). If Meta AI shows “This app can’t connect to your glasses”, dismiss it and finish steps 1–3 before trying again.
4. In Dotcha, tap **Register glasses in Meta AI → Connect glasses**, grant **Nearby devices**, and approve the request in Meta AI. Return to Dotcha. The glasses icon opens connection details. Developer Mode reads **Not checked** until Meta AI confirms registration.
5. Select **Preview** beside **Connect camera**, tap the camera button, and allow the glasses camera in Meta AI. Keep the phone unlocked during setup.
6. Wait for **Ready to shoot**, then press the round shutter. Review the photo and tap **Save to Gallery** to keep it. Close the photo to return to the camera. The × at the top of the camera disconnects it.

<details>
<summary>See the glasses setup screen</summary>
<img src="https://raw.githubusercontent.com/JNathan34/Dotcha-Android/main/docs/screens/glasses-setup.png" width="340" alt="Dotcha setup instructions and Open Meta AI button">
</details>

## Camera and Gallery

Choose **Preview** beside **Connect camera** for photos and video. Choose **Photo only** to take a still without opening the live preview. You can also change quality in **Settings → Camera** before connecting.

| Control | What it does |
| --- | --- |
| **Photo** | **Full resolution** requests the largest still available from the glasses. The preview freezes during transfer because [Meta uses a separate photo mode](https://github.com/meta/meta-wearables-dat-android/blob/main/.cursor/rules/camera-capture.mdc). **Large** and **Medium** request smaller stills. **Quick shot** takes a still while the preview is running. |
| **Round shutter** | Review the photo, check its dimensions, rotate it if necessary and tap **Save to Gallery**. Dotcha keeps only the latest unsaved shot in memory. Save it before taking another one or closing the app. |
| **Video resolution** | Choose 720p (720 × 1280), 504p (504 × 896) or 360p (360 × 640). This sets the live stream and the local video recording. |
| **Frame rate** | Choose 30, 24 or 15 fps independently. Fresh installs start at 720p and 30 fps. Upgrades keep your saved choices. If you used an earlier version, check **Settings → Camera → Frame rate** to select 30 fps. |
| **Sound on / off** | Choose whether to record microphone audio before tapping Record. If you do not want sound, switch it off. |
| **Record** | Starts a local MP4 with the selected settings. Tap the red square to finish. Leaving the camera or losing the connection stops recording. Dotcha saves a playable clip when possible. A clip with fewer than two frames is discarded. |
| **Gallery** | Open it from Home or the camera. Choose **All**, **Photos** or **Videos**. Tap an item to view or share it. Saved photos are in **Pictures/Dotcha** and recordings in **Movies/Dotcha**. Opening Gallery closes the camera. |

The [camera controls](screens/camera-settings.png) work before connecting, or in the viewfinder when the camera is idle. Changing resolution or frame rate restarts the live stream. The numbers below the picture show the size and measured delivery rate of the incoming frames. Allow a second for the first reading. Actual delivery and recorded frame rates can vary with the connection and phone.

[Meta’s Android streaming interface](https://github.com/meta/meta-wearables-dat-android/blob/main/plugins/mwdat-android/skills/camera-streaming/SKILL.md) supports up to 720p and 30 fps. Higher settings in the glasses’ own recorder do not extend this live feed. At 720p Dotcha requests a 12 Mbps H.264 recording, about 90 MB per minute of video at that rate. The phone’s encoder determines the final file size.

The camera and Gallery work without ChatGPT. Standalone recordings are never sent to your Dot. Photo questions during a call use separate upload settings.

## Personalise your Dot

Tap the picture or pencil on Home, or open **Settings → Edit Dot picture**. Changes stay on this phone. Tap **Save** to apply your choice on Home and in calls. Close the editor to discard your draft.

| Pet | Wear | Icon |
| --- | --- | --- |
| <img src="screens/picture.png" width="242" alt="Shape and colour controls"> | <img src="screens/wear.png" width="242" alt="Choose glasses, headphones and a bow tie together"> | <img src="screens/icon.png" width="242" alt="App icon and separate Home screen shortcut"> |

- **Pet** offers Classic and 11 animated designs. Pick one shape, then choose from ten colours. Tap shuffle to try an outfit or tap the animated preview to wave. Pause switches off motion on Home and in calls, too. Dotcha respects Android’s animation setting.
- **Face** changes the expression and cheeks. **Wear** combines glasses, a hat or headphones, and a bow tie, scarf or other neckwear. Change the accessory colour independently. Classic keeps the original drawing intact. Picking a face or accessory on Classic switches to the animated Cloud.
- **Choose photo** opens Android’s photo picker. Drag, pinch, or use the arrows and zoom slider to crop. **Restore original → Save** clears the chosen picture. Your photo is never sent to ChatGPT.
- **Icon** matches the app drawer icon to the built-in shape and colour. Android uses [packaged launcher icons](https://developer.android.com/guide/topics/manifest/activity-alias-element). Photos and imported pets keep the default drawer icon. To show the full look, choose **Add Home screen shortcut → Save** and confirm with your launcher. This [separate shortcut](https://developer.android.com/develop/ui/compose/system/shortcuts/creating-shortcuts) updates when you save another look. The editor shows both icons with the phone’s adaptive mask and [more space around each character](screens/launcher-layout.png). Existing pinned pictures refresh when you open the updated app. Both icons are still images. Some launchers may move, badge, recolour or cache them.

### Import your ChatGPT or Codex pets

Copy your own pet files to the phone, then open **Pet → Import pets**. Choose one or more PNG or WebP sprite sheets in Files, or select a ZIP without unpacking it. Use the [ChatGPT pet layout](https://learn.chatgpt.com/docs/pets) or a [Codex pet sheet](https://github.com/openai/skills/blob/main/skills/.curated/hatch-pet/references/codex-pet-contract.md) with 192 × 208 pixel frames. Dotcha accepts 1536 × 1872 and 1536 × 2288 sheets up to 20 MB each. A ZIP can include a folder per pet, each with an optional `pet.json` display name. The limit is 96 MB uncompressed per ZIP.

Tap a pet in your library and use **Motion** to select an animation. Imported pets play their original animations. Eleven-row sheets add **Look around**, which plays the last 16 poses in order. The built-in face and clothing layers apply only to Dotcha’s editable shapes. Tap **Save** to select the pet. Importing adds items to the local library even if you cancel the selection. To delete one, select it and choose **Remove from library → Save**. The library holds 24 pets and does not sync with your ChatGPT account.

## Sign in to ChatGPT

1. Stop the camera preview if it’s open. Tap **Sign in to ChatGPT**. Dotcha opens [ChatGPT’s account link](https://chatgpt.com/auth/login_with?callback_path=%2F). The top bar should switch from `chatgpt.com` to `auth.openai.com` for account selection or the sign-in form.
2. Check the site address, choose your account or **Use another account**, and sign in using a method enabled for that account. Complete any browser check in place. **Done** hides the keyboard. **Fit page** resizes the page without reloading it.
3. When you return to ChatGPT, tap **Load my Dot**. Choose your Dot if several appear. If the list is empty, check your personal workspace and Dot availability.

**If ChatGPT home dims or shows only Cookie preferences**, use Dotcha’s **OpenAI sign-in** button below the website, or choose **… → OpenAI sign-in** from the toolbar. Both start the full-page flow. If the initial redirect stalls, **Retry sign-in** appears after 12 seconds. Retrying restarts navigation, so leave a working verification screen open. **… → ChatGPT home** takes you back to an existing ChatGPT session.

You can leave the glasses registered while troubleshooting ChatGPT. An active camera connection and a successful ChatGPT sign-in are separate checks.

Dotcha uses its own browser session. Signing in to Chrome or the ChatGPT app separately does not sign you in here. If a provider refuses embedded sign-in, use another method already enabled on your account. [OpenAI’s login help](https://help.openai.com/en/articles/7426629-why-cant-i-log-in-to-chatgpt) covers verification loops and account-specific errors. Update Android System WebView through Google Play if Dotcha offers **Update WebView**. Keep passwords and verification codes private.

## Make a call

**Starting call** prepares Bluetooth, checks the signed-in ChatGPT page and prepares a muted WebRTC offer at the same time. For glasses calls, Dotcha verifies the selected glasses and call audio before it dials. The microphone and remote voice start only after the connection is ready.

**End call** mutes both directions immediately. Dotcha releases the audio connection separately from the server hangup. If you dial again while the server is responding, the new call waits for the same request. **Closing previous call** means there’s an unfinished request for this Dot. Dotcha gives the check up to eight seconds, then stops that dial. It never retries a dial on its own. Server and network delays can still affect connection time.

If Android suspends the signed-in page, **Tap to resume call setup** gives you a chance to open Dotcha. After the timeout, make a fresh call. Opening an old notification won’t redial. **Call options → ⋯ → Recent calls** shows audio preparation, call connection, server hangup and the stage where a failed call stopped. Some stages overlap.

1. [Sign in to ChatGPT](#sign-in-to-chatgpt) and load your Dot.
2. Allow the microphone for calls and notifications for call controls. The **Glasses remote** switch defaults to on. Turn it off if you prefer to call only from the screen.
3. Tap **Call [name]**. You can also call without glasses. Wait for **In call** and check the audio route before speaking. The **Call options** button beside Call opens the remote and call controls without dialling. The gear at the top of Home opens app-wide Settings.
4. For a first photo question, point at a harmless object or a written number. Tap **Take a photo**, edit the question, check the destination and choose **Send photo** or **Discard**. Leaving the app clears an unapproved review.
5. **Message accepted** confirms the post. **Photo verified** means the receipt identified the attachment. Check the chat if you see **Receipt unknown**. Cancelling a transfer cannot recall a file already uploaded. Dotcha does not automatically resend it.

Dotcha follows [the original project’s unofficial ChatGPT integration](https://github.com/incago/Dotcha). Your account, workspace, provider sign-in rules and service changes can affect access. Use a personal Dot with calling enabled.

## Call sounds

[Listen to a nine-second sample of the double ring, connection and hang-up sounds](https://raw.githubusercontent.com/JNathan34/Dotcha-Android/main/docs/call-sounds.wav).

Go to **Settings → Sounds → Preview sounds** to [try each sound](screens/sounds.png) without calling. Tap the circular **Play** button beside the sound you want to hear. **Pause** holds your place, including the gap between rings. Tap **Play** again to resume. Choosing another sound or leaving the panel stops the preview. The connecting preview plays three double rings. During a call the same pattern repeats until the call connects or ends.

| What you hear | What it means |
| --- | --- |
| A double ring every 2.8 seconds | Dotcha is connecting or trying to reconnect. |
| Two rising tones | Call audio is ready. |
| Two falling tones | Local call audio has stopped, or the attempt was cancelled or failed. Server cleanup can continue separately. |

Turn **Call sounds** off to mute those three effects. **Sound effect volume** sets the level for Dotcha’s effects, including hands-free photo feedback. **Quieter standby tone** affects only the sound when the glasses remote becomes ready. Neither setting changes the voice volume or the microphone in video recordings.

For a glasses gesture, Dotcha looks for the selected pair before playing. If Bluetooth disconnects or another app takes audio focus, a tone can be missed. [Meta controls the glasses’ indicator light in firmware](https://github.com/facebook/meta-wearables-dat-ios/discussions/170). Dotcha leaves it alone and never opens the camera just to signal call status.

## Use the glasses controls

Pause other media and choose the glasses in the Samsung **Media output** panel. Enable both calls and media for the glasses in Bluetooth settings. If the names differ, open the glasses icon and use **Use this audio output for my glasses** only when the displayed device really is the correct pair.

| Control | What happens |
| --- | --- |
| Double-tap or Next Track while the remote is ready | Call your selected Dot. Next Track from Android media controls can also dial. |
| Double-tap or Next Track during a call | End the call. During a live call, Play, Pause, Play/Pause, headset hook and Stop also end it if Android forwards them. The red phone button and call notification also hang up. |
| Triple-tap or Previous Track during standby | Switch between **Continuous standby** and **One call**. |
| Long-press the Dotcha launcher icon | **Call Dot** dials. **Auto-connect glasses** tries to resume an existing unlimited standby. |

**Glasses remote**, **Auto-connect glasses**, **Continuous standby** and **No limit** are the defaults. Open Dotcha once after installing an update. After sign-in and registration, Dotcha can wait for the glasses while they’re still in their case. You can swipe it away from Recents and see it in **Active apps**. Putting the same glasses back on restores the remote once Bluetooth media audio reconnects. Listen for the long–short standby tone. The camera and microphone stay off in standby.

**Upgrading from 1.0.7 or earlier** may switch the remote back on once. Older versions recorded a headset pause and a manual stop identically. This repair only applies to previously ready, unlimited automatic standby with a saved Dot and a matching stop entry. Look for **Automatic standby restored** under **Settings → Remote recovery history**. Hands-free camera approval stays off. Turning the switch off in this version keeps it off.

**To call again quickly**, double-tap once to hang up, then double-tap again when you want another call. If Android is still restoring the glasses audio, Dotcha can remember one new Next Track command for up to four seconds after hangup. It checks the same Dot, glasses and audio device before using it. Removing the glasses, starting other media or opening the camera cancels the request. In **One call** mode, standby ends when you hang up.

**To hide the idle notification**, open **Settings → Glasses remote → Standby notification**. On the [Android category screen](https://developer.android.com/develop/ui/compose/notifications/channels) switch off **Glasses standby**. Leave app notifications and **Dot calls** enabled for in-call controls. Android still lists Dotcha in **Active apps**. To restore the standby notification, return to the same setting. If notifications for the whole app are off, enable them first and then open the standby setting again.

To stop standby, turn off **Glasses remote** or choose **Turn off remote** on the standby notification. Choosing **Stop** in [Android’s Active apps](https://developer.android.com/develop/background-work/services/fgs/handle-user-stopping) ends the app, including calls. Open Dotcha again to resume. Other media and Bluetooth changes can pause standby without turning off the switch. With automatic standby enabled, [Android can restart an existing service](https://developer.android.com/reference/android/app/Service#START_STICKY) after reclaiming memory. Dotcha checks the saved account and glasses again. After a reboot, force-stop or a power restriction that closes the service, open Dotcha once to [start standby from a visible screen](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start). Reconnecting alone never dials or takes a photo. A reminder to check the connection can appear if recovery fails, at most once every 15 minutes.

## Ask by voice

Start unlocked, in a connected call with the microphone unmuted. Tap **Enable hands-free → Allow while locked** with the registered glasses selected for call audio. Wait for three short tones. Nearby voices can trigger a photo. The call still sends audio to your Dot.

| Language | Send one photo immediately | Ask first | Confirm within 10 seconds | Stop listening |
| --- | --- | --- | --- | --- |
| English | Capture · Check with my glasses | What am I looking at? · What is this? | Take a photo · Take a picture · Capture | Turn off hands-free |
| Español | Mira con mis gafas | ¿Qué es esto? | Haz una foto | Desactiva el manos libres |
| 한국어 | 안경으로 확인해 줘 | 이거 뭐야? | 찍어 줘 | 핸즈프리 꺼 줘 |
| 日本語 | メガネで確認して | これは何？ | 写真を撮って | ハンズフリーをオフにして |
| 简体中文 | 用眼镜看一下 | 这是什么？ | 拍照 | 关闭免提 |

Say a command as a separate phrase. For **What am I looking at?**, wait for the confirmation tone, then say **Take a photo** within ten seconds. Staying silent or saying **Cancel** skips the photo. Turn off **Settings → Show tips and examples** to hide extra on-screen explanations and sample phrases. This leaves voice commands and the length of Dot’s answers unchanged.

**Ask by voice** is a separate one-shot option. Choose review or immediate send, then speak the command within seven seconds. English recognition uses a bundled model. The other languages depend on the phone’s installed on-device recognition service. If speech is unavailable during a call, use the on-screen shutter and type the question.

**Quick capture**, **Keep camera connected**, **Prepare for the first photo**, **Send with glasses button** and **Auto-start hands-free** are opt-in. A warm preview can run for 60 seconds after a shot or preparation. A short press of the physical top button can **send one photo immediately**, including while locked, only during an enabled hands-free session. Firmware may intercept the press. Muting stops hands-free. Unmuting does not restart it.

## Disconnect

End any call. Use **Settings → Disconnect** to clear the local ChatGPT session, Dot selection and pending call references. Use **Connection details → Unregister glasses** separately for Meta AI access. Existing Gallery files and messages already sent to ChatGPT remain in their respective apps.
