package uk.plexpoint.dotcha

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
fun Dialogs(m: Dotcha) {
    val error = m.problem
    if (error != null) {
        val meta = error == tr("Install Meta AI and connect your glasses first.") ||
            error == tr("Allow glasses camera access in Meta AI.") ||
            error == tr("Finish registering in Meta AI") || error == tr("Meta AI couldn’t complete the request. Try again.")
        AlertDialog(onDismissRequest = { m.problem = null }, title = { Label(tr("Connection help"), size = 20, weight = FontWeight.Bold) },
            text = { Label(error) },
            dismissButton = {
                TextButton(onClick = { m.problem = null; if (meta) m.openMeta() else m.openSettings() }) {
                    Label(tr(if (meta) "Open Meta AI" else "Open Settings"))
                }
            },
            confirmButton = { TextButton(onClick = { m.problem = null }) { Label(tr("Close"), weight = FontWeight.SemiBold) } })
        return
    }
    val dialog = m.dialog ?: return
    val request = remember(dialog) { if (dialog == Dialog.AutoHandsFree) m.remote.requestAuto() else null }
    val dot = request?.dot?.name ?: m.dot?.name ?: "Dot"
    val close = { m.dialog = null }
    if (dialog == Dialog.Register) {
        val failure = m.registrationIssue
        AlertDialog(onDismissRequest = close,
            title = { Label(tr(if (failure == null) "Register glasses in Meta AI" else "Check Meta AI setup"),
                size = 20, weight = FontWeight.Bold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (failure != null) Label(failure, color = colors.caution)
                    Label(tr("First, verify your developer account and link the account you use in Meta AI under Team → Members."))
                    TextAction(tr("Register with Meta Wearables")) { m.openMetaGuide(signUp = true) }
                    Label(tr("1. Connect your glasses in Meta AI. Open your profile → App settings → App info."))
                    Label(tr("2. Tap App version five times. Turn on Developer Mode for your glasses and finish any account checks."))
                    Label(tr("3. If DAT SDK says Not installed, tap Install. Wait for a version number, then return to Dotcha."))
                    Action(tr("Open Meta AI"), Modifier.fillMaxWidth(), Symbol.External, compact = true) { m.openMeta() }
                    Note(tr("Meta AI allows one Developer Mode app at a time. Approving Dotcha can replace another app’s glasses access."))
                    TextAction(tr("Meta setup guide")) { m.openMetaGuide() }
                }
            },
            confirmButton = {
                TextButton(enabled = !m.glasses.registering && !m.cameraPending, onClick = { close(); m.register() }) {
                    Label(tr(if (m.glasses.registering) "Registering" else "Connect glasses"),
                        color = if (m.glasses.registering) colors.muted else colors.ink, weight = FontWeight.SemiBold)
                }
            },
            dismissButton = { TextButton(onClick = close) { Label(tr("Cancel")) } })
        return
    }
    if (dialog == Dialog.Voice) {
        AlertDialog(onDismissRequest = close, title = { Label(tr("One voice request"), size = 20, weight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Label(if (Language.locale.language == "en")
                        "Say " + voiceExample() + " within 7 seconds. Immediate send shares one photo with " + dot + " in ChatGPT. Dot still receives call audio."
                        else tr("Say “Check with my glasses” within 7 seconds. Immediate send shares one photo and your words with %@ in ChatGPT. Dot still receives call audio.", dot))
                    Action(tr("Review first"), Modifier.fillMaxWidth(), compact = true) { close(); m.vision.voiceOnce(false) }
                    Action(tr("Send this shot immediately"), Modifier.fillMaxWidth(), primary = false, compact = true) {
                        close(); m.vision.voiceOnce(true)
                    }
                }
            }, confirmButton = { TextButton(onClick = close) { Label(tr("Cancel")) } })
        return
    }
    val english = Language.locale.language == "en"
    val instructions = "“Capture” or “Check with my glasses” sends one photo to $dot in ChatGPT, even while locked. " +
        "For “What am I looking at?”, wait for the tone and say “Take a photo”. Anyone nearby could trigger this."
    val (title, message, confirm) = when (dialog) {
        Dialog.HandsFree -> Triple(tr("Enable hands-free for this call"),
            if (english) instructions + "\n\n$dot still hears the call. Muting or ending the call stops hands-free."
            else tr("Even while locked, “Check with my glasses” sends one photo and your words to %@ in ChatGPT. After “What is this?”, say “Take a photo” at the tone. Others can trigger it. Dot still hears the call. Muting or ending the call stops hands-free.", dot),
            tr("Allow while locked"))
        Dialog.AutoHandsFree -> Triple(tr("Auto-start hands-free on remote calls"),
            if (english) "Double-tap your glasses or use Next Track to call $dot. $instructions\n\n" +
                "This stays on for these glasses and this conversation when you reconnect. " +
                "Turn off the remote, mute the remote call or turn off hands-free to revoke access."
            else tr("Double-tap %@ or use Next Track to call %@. Even while locked, “Check with my glasses” sends one photo and your words. For “What is this?” confirm with “Take a photo”. Nearby voices can trigger this. Permission persists for these glasses and this conversation when you put them back on or reopen the app. Turn off the remote, mute the remote call or turn off hands-free to revoke it.",
                m.glasses.info.name.ifBlank { tr("Glasses") }, dot), tr("Always allow for these glasses and Dot"))
        Dialog.Disconnect -> Triple(tr("Disconnect"),
            tr("This clears your ChatGPT sign-in, Dot selection and pending call records from this app."), tr("Disconnect"))
        Dialog.Permission -> Triple(tr("Open Settings"), tr("Allow Nearby devices and microphone access for Dotcha in Android Settings."), tr("Open Settings"))
        Dialog.Unregister -> Triple(tr("Unregister glasses"), tr("Remove Dotcha’s access in Meta AI? Your glasses will stay paired with your phone."), tr("Continue"))
        Dialog.ClearCalls -> Triple(tr("Clear only recent calls?"), tr("Photo and battery records will be kept."), tr("Clear call history"))
        Dialog.ClearHistory -> Triple(tr("Clear history"), tr("Clear photo metrics, recent calls and battery history?"), tr("Clear history"))
    }
    val destructive = dialog in listOf(Dialog.ClearCalls, Dialog.ClearHistory, Dialog.Disconnect, Dialog.Unregister)
    AlertDialog(
        onDismissRequest = close, title = { Label(title, size = 20, weight = FontWeight.SemiBold) },
        text = { Label(message, modifier = Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            TextButton(onClick = {
                close()
                when (dialog) {
                    Dialog.HandsFree -> m.vision.enableHandsFree()
                    Dialog.AutoHandsFree -> m.scope.launch {
                        try {
                            if (request == null) m.report(tr("Check the glasses and Dot, then allow auto-start again."))
                            else if (!m.cameraAccess()) m.report(tr("Allow glasses camera access in Meta AI."))
                            else if (!m.remote.allowAuto(request))
                                m.report(tr("Check the glasses and Dot, then allow auto-start again."))
                        } catch (error: Failure) { m.report(tr(error.reason)) }
                    }
                    Dialog.Disconnect -> m.disconnect()
                    Dialog.Permission -> m.openSettings()
                    Dialog.Unregister -> { m.sheet = null; m.register(true) }
                    Dialog.ClearCalls -> m.metrics.calls.clear()
                    Dialog.ClearHistory -> m.metrics.clear()
                }
            }) {
                Label(confirm, size = 15, color = if (destructive) colors.caution else colors.ink, weight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = close) { Label(tr("Cancel")) } }
    )
}
