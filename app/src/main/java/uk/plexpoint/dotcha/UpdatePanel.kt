package uk.plexpoint.dotcha

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

internal fun Updates.description(): String = when (phase) {
    UpdatePhase.Setup -> tr("Connect GitHub for private releases.")
    UpdatePhase.Idle -> tr("Ready to check for updates.")
    UpdatePhase.Current -> tr("Dotcha is up to date.")
    UpdatePhase.Checking -> tr("Checking GitHub…")
    UpdatePhase.Downloading -> tr("Downloading update…") + " $progress%"
    UpdatePhase.Ready -> tr("Verified and ready to install.")
    UpdatePhase.Staging -> tr("Verifying the installation…")
    UpdatePhase.Installing -> tr("Waiting for Android to finish installing.")
    UpdatePhase.Approval -> tr("Android needs your confirmation. Tap Install update to continue.")
    UpdatePhase.Access -> tr("Check the token, its expiry and read access to Dotcha-Android.")
    UpdatePhase.Invalid -> tr("Update verification failed. The installed app is unchanged.")
    UpdatePhase.Offline -> tr("Couldn’t reach GitHub. Check your connection and try again.")
    UpdatePhase.Full -> tr("Free up some storage and try again.")
    UpdatePhase.Failed -> tr("Android couldn’t install the update. Check installation permissions or open GitHub Releases.")
    UpdatePhase.KeyError -> tr("Couldn’t protect the token on this device. Reconnect GitHub.")
    UpdatePhase.Deferred -> tr("Finish your call or camera session before installing.")
}

@Composable
internal fun UpdatesPanel(m: Dotcha) {
    val updates = m.app.updates
    val activity = LocalActivity.current as? MainActivity
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    // Never save the field in instance state or display a saved token.
    var token by remember { mutableStateOf("") }
    val pending = updates.pending
    val canConnect = !updates.connected || updates.phase == UpdatePhase.Access || updates.phase == UpdatePhase.KeyError
    fun open(intent: Intent) {
        runCatching { activity?.startActivity(intent) }.onFailure { m.openSettings() }
    }
    Section("Dotcha " + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")") {
        ValueRow(tr("Status"), updates.description())
        if (updates.phase == UpdatePhase.Downloading) {
            LinearProgressIndicator(progress = { updates.progress / 100f }, modifier = Modifier.fillMaxWidth())
        }
        if (updates.lastChecked > 0) {
            DividerLine()
            ValueRow(tr("Last checked"), DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT,
                Language.locale).format(Date(updates.lastChecked)))
        }
        if (pending != null) {
            DividerLine()
            ValueRow(tr("Available version"), pending.version)
            if (updates.allowed) {
                val ready = m.safeToUpdate(true)
                Action(tr("Install update"), Modifier.fillMaxWidth().testTag("installUpdate"), Symbol.Save,
                    enabled = ready && !updates.busy, compact = true) { updates.installNow() }
                if (!ready) Note(tr("Finish your call or camera session before installing."))
                Spacer(Modifier.height(6.dp))
            }
        }
        if (updates.connected && !canConnect) {
            DividerLine()
            RowAction(tr("Check now"), Modifier.testTag("checkUpdates"), Symbol.Retry, enabled = !updates.busy) {
                updates.checkNow()
            }
        }
    }
    if (canConnect) {
        Section(tr("Private GitHub access"),
            tr("Dotcha verifies access before saving the token on this phone with Android Keystore.")) {
            Note(tr("Choose “Only select repositories”, select Dotcha-Android and set “Contents” to “Read-only”."),
                Modifier.padding(vertical = 10.dp))
            DividerLine()
            RowAction(tr("Create a read-only token"), Modifier.testTag("createToken"), Symbol.External) {
                open(Intent(Intent.ACTION_VIEW, TOKEN_PAGE.toUri()))
            }
            OutlinedTextField(
                value = token, onValueChange = { token = it.trim().take(200) },
                modifier = Modifier.fillMaxWidth().testTag("updateToken"),
                label = { Label(tr("Fine-grained token"), size = 14, color = colors.detail) },
                enabled = !updates.busy,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(color = colors.ink),
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = colors.ink,
                    unfocusedBorderColor = colors.detail, cursorColor = colors.ink)
            )
            Spacer(Modifier.height(12.dp))
            Action(tr("Connect and check"), Modifier.fillMaxWidth().testTag("connectUpdates"),
                enabled = isFineGrained(token), busy = updates.busy, compact = true) {
                focus.clearFocus()
                updates.connect(token)
                token = ""
            }
            Spacer(Modifier.height(8.dp))
        }
    }
    Section(tr("Downloads and installation"), tr("Manual checks can download the APK using mobile data.")) {
        ToggleLine(tr("Automatic updates"), updates.enabled, Modifier.testTag("autoUpdate"),
            subtitle = tr("Check every six hours on unmetered networks. Install signed updates while Dotcha is idle."),
            enabled = updates.phase != UpdatePhase.Installing) { updates.automatic(it) }
        if (updates.enabled && !updates.scheduled) {
            Note(tr("Background checks are unavailable. Reopen Dotcha to retry."))
        }
        DividerLine()
        if (updates.allowed) {
            ValueRow(tr("Install permission"), tr("Allowed"))
        } else {
            RowAction(tr("Allow installs from Dotcha"), Modifier.testTag("allowUpdates"), Symbol.External) {
                open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, ("package:" + m.app.packageName).toUri()))
            }
            Note(tr("Android may ask you to confirm an update."), Modifier.padding(bottom = 10.dp))
        }
        if (m.app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            DividerLine()
            RowAction(tr("Allow update notifications"), Modifier.testTag("updateNotices"), Symbol.External) {
                scope.launch {
                    if (activity?.ask(Manifest.permission.POST_NOTIFICATIONS) == false)
                        open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, m.app.packageName))
                }
            }
        }
    }
    Section("GitHub") {
        RowAction(tr("Open GitHub Releases"), Modifier.testTag("releasePage"), Symbol.External) {
            open(Intent(Intent.ACTION_VIEW, RELEASE_PAGE.toUri()))
        }
        if (updates.connected) {
            DividerLine()
            TextAction(tr("Remove update access"), danger = true, enabled = !updates.busy) {
                updates.forget()
                token = ""
            }
        }
    }
}
