package uk.plexpoint.dotcha

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
private fun Stat(label: String, value: Long?) {
    if (value != null) ValueRow(tr(label), elapsedText(value))
}

@Composable
private fun Latencies(label: String, values: List<Long>) {
    if (values.isNotEmpty()) ValueRow(tr(label), elapsedText(values.median()) + " / " + elapsedText(values.maxOrNull()))
}

@Composable
private fun Timing(title: String, timing: CheckTiming?) {
    if (timing == null) return
    Label(tr(title), weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 10.dp))
    Stat("Account check", timing.auth)
    Stat(if (timing.parallel) "Chat check · Parallel" else "Chat check", timing.profile)
    Stat(if (title == "Upload") "File transfer" else "Posting message", timing.transfer)
}

@Composable
fun StatsPanel(m: Dotcha) {
    val history = m.metrics
    LaunchedEffect(Unit) { history.refresh() }
    Section(tr("Hands-free photos"), tr("Applies to the next shot. Economy reduces upload size and quality. Use Standard for small print.")) {
        CaptureSettings(m)
    }
    Section(tr("Photo questions · Median / longest"),
        tr("Times start at capture request. Parallel steps overlap. Only reached stages count. Audio within 30 seconds of acceptance may be unrelated. Background does not imply screen lock.")) {
        if (history.photos.isEmpty()) Note(tr("Try saying “Check with my glasses” in hands-free mode."), Modifier.padding(vertical = 12.dp))
        for ((key, rows) in history.photos.groupBy { Triple(it.mode, it.size, it.reused) }) {
            val label = when {
                key.third -> "Quick capture · Reused connection"
                key.first == CaptureMode.Preview -> "Quick capture"
                else -> "High resolution"
            }
            Label(tr(label) + " · " + tr(key.second.title), size = 16, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 12.dp))
            ValueRow(tr("Message accepted"), rows.count { it.accepted != null }.toString() + " / " + rows.size)
            Latencies("Photo received", rows.mapNotNull { it.arrival })
            Latencies("Message accepted", rows.mapNotNull { it.accepted })
            Latencies("Next audio signal", rows.mapNotNull { it.audio ?: it.estimated })
            DividerLine()
        }
    }
    if (history.photos.isNotEmpty()) Section(tr("Photo questions")) {
        history.photos.forEachIndexed { index, row ->
            if (index > 0) DividerLine()
            var open by remember(row.start) { mutableStateOf(false) }
            RowAction(stamp(row.date), value = tr(row.status)) { open = !open }
            if (open) {
                ValueRow(tr("Capture mode"), tr(row.mode.title) + if (row.background) tr(" · Background") else "")
                Stat("Request → first frame", row.first)
                Stat("Request → shutter", row.shutter)
                Stat("Request → receipt", row.arrival)
                if (row.arrival != null && row.shutter != null) Stat("Shutter → photo data", row.arrival - row.shutter)
                if (row.arrival != null && row.prepared != null) Stat("JPEG conversion", row.prepared - row.arrival)
                row.bytes?.let { ValueRow(tr("Uploaded photo"), tr(row.size.title) + " · " + it / 1024 + " KB") }
                if (row.held) Note(tr("Camera stays connected for 60s after a photo"))
                else if (row.uploadStart != null && row.prepared != null)
                    Stat("Waiting for camera to close", row.uploadStart - row.prepared)
                Timing("Upload", row.upload)
                Timing("Sending message", row.post)
                Stat("Request → acceptance", row.accepted)
                Stat("Request → next audio", row.audio)
                if (row.audio == null) Stat("Estimated from volume", row.estimated)
            }
        }
    }
    history.current?.let { current -> Section(tr("Current call connection")) { CallData(current) } }
    if (history.calls.isNotEmpty()) Section(tr("Call connection")) {
        ValueRow(tr("Connected / ended calls"), history.calls.count { it.connected != null }.toString() + " / " + history.calls.size)
        Latencies("Connection median / longest", history.calls.mapNotNull { it.connected })
        RowAction(tr("Recent calls"), symbol = Symbol.Clock) { m.sheet = Sheet.Calls }
    }
    Section(tr("Battery at start and end"), tr("Levels update on mode changes, opening this screen or refreshing. Changes are hidden if charging occurred or is unknown. Other apps affect the readings.")) {
        if (history.intervals.isEmpty()) Note(tr("Start remote standby or a call to measure battery levels."), Modifier.padding(vertical = 10.dp))
        history.intervals.forEachIndexed { index, value ->
            if (index > 0) DividerLine()
            val extra = when (value.charging) {
                true -> tr("Charging detected")
                null -> tr("Charging unknown")
                false -> (value.start.level?.toString() ?: "—") + "% → " + (value.end.level?.toString() ?: "—") + "%"
            }
            ValueRow(tr(value.mode) + "\n" + durationText(value.end.time - value.start.time), extra)
        }
        if (history.intervals.isNotEmpty()) TextAction(tr("Refresh interval")) { history.refresh() }
    }
    Note(tr("Holds up to 50 photo questions, 10 calls and 30 battery intervals in memory. End calls and standby to clear."))
    TextAction(tr("Clear history"), true, !m.call.busy && !m.remote.armed) { m.dialog = Dialog.ClearHistory }
}

@Composable
private fun CallData(row: CallMetric) {
    ValueRow(tr("Voice call"), tr(row.source.title) + if (row.background) tr(" · Background") else "")
    row.sessionReady?.let { Stat("ChatGPT ready", it) }
    row.cleanupTime?.let { Stat("Closing previous call", it) }
    if (row.stalled) Note(tr("ChatGPT was slow to respond in the background."))
    row.failedAt?.let { ValueRow(tr("Stopped at"), tr(it.title)) }
    Stat("Audio ready", row.audioReady)
    row.createTime?.let { Stat("Connecting to Dot", it) }
    row.attachTime?.let { Stat("Waiting for Dot", it) }
    row.routeTime?.let { Stat("Connecting audio", it) }
    row.hangupTime?.let { Stat("Server hangup", it) }
    Stat("Call connection", row.connected)
    Stat("First audio signal", row.first)
    if (row.first == null) Stat("Estimated from volume", row.estimated)
    ValueRow(tr("Connection recoveries"), row.recoveries.toString())
    if (row.end != null) {
        ValueRow(tr("Status"), tr(when {
            row.finishing -> "Waiting for server"
            !row.clean -> "Check required"
            row.connected == null -> "Didn’t connect"
            else -> "Ended"
        }))
        ValueRow(tr("Time since dialing"), durationText(row.end - row.started))
    }
    if (row.automatic) Note(tr("Auto-start hands-free"))
}

@Composable
fun CallHistory(m: Dotcha) {
    val calls = m.metrics.calls
    Section(tr("Recent calls · Connected %@ / %@", calls.count { it.connected != null }, calls.size),
        tr("Background means the app left the foreground during a call. Lock status is unknown.")) {
        calls.forEachIndexed { i, row ->
            if (i > 0) DividerLine()
            Label(stamp(row.date), size = 16, weight = FontWeight.Medium, modifier = Modifier.padding(top = 10.dp))
            CallData(row)
        }
        if (calls.isEmpty()) Note(tr("None"), Modifier.padding(vertical = 12.dp))
        else TextAction(tr("Clear recent calls"), true, !m.call.busy) { m.dialog = Dialog.ClearCalls }
    }
}

@Composable
fun CallDetails(m: Dotcha) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Group {
            ValueRow(tr("Status"), tr(m.call.phase.title))
            ValueRow(tr("Voice call"), m.audio.route?.name ?: m.glassesText)
            ValueRow(tr("Camera access"), tr(m.camera.phase.title))
            if (m.call.serverStatus.isNotBlank()) Note(tr(m.call.serverStatus))
            if (m.remote.lastCommand.isNotEmpty()) Note(tr("Last media command · ") + tr(m.remote.lastCommand))
            m.metrics.current?.let { CallData(it) }
            Spacer(Modifier.height(8.dp))
        }
        Section(tr("Voice command diagnostics"), tr("Only the last six steps appear. No audio or transcripts are saved.")) {
            m.metrics.commands.forEach { Note(tr(it), Modifier.padding(vertical = 7.dp)) }
            if (m.metrics.commands.isEmpty()) Note(tr("None"), Modifier.padding(vertical = 7.dp))
        }
    }
}
