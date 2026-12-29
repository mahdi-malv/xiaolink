package wtf.mahdi.glassesconnect.ui.ai

import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.StateFlow
import wtf.mahdi.glassesconnect.GlassesController
import wtf.mahdi.glassesconnect.R
import wtf.mahdi.glassesconnect.ai.PcmPlayer
import wtf.mahdi.glassesconnect.ai.VideoChatState
import wtf.mahdi.glassesconnect.stream.PreviewState
import wtf.mahdi.glassesconnect.ui.CollectMessages
import wtf.mahdi.glassesconnect.ui.ControllerViewModel
import wtf.mahdi.glassesconnect.ui.LocalController
import wtf.mahdi.glassesconnect.ui.LocalNav
import wtf.mahdi.glassesconnect.ui.Route
import wtf.mahdi.glassesconnect.ui.components.AppBar
import wtf.mahdi.glassesconnect.ui.components.ChipRow
import wtf.mahdi.glassesconnect.ui.components.IconBtn
import wtf.mahdi.glassesconnect.ui.components.ListGroup
import wtf.mahdi.glassesconnect.ui.components.ListRow
import wtf.mahdi.glassesconnect.ui.components.Pill
import wtf.mahdi.glassesconnect.ui.components.Segmented
import wtf.mahdi.glassesconnect.ui.components.Tone
import wtf.mahdi.glassesconnect.ui.components.XButton
import wtf.mahdi.glassesconnect.ui.components.XCard
import wtf.mahdi.glassesconnect.ui.components.XLink
import wtf.mahdi.glassesconnect.ui.components.XSheet
import wtf.mahdi.glassesconnect.ui.components.XTextField
import wtf.mahdi.glassesconnect.ui.theme.Xiao
import wtf.mahdi.glassesconnect.ui.theme.XiaoTheme

@Stable
data class VideoChatUi(
    val chat: VideoChatState = VideoChatState(),
    val preview: PreviewState = PreviewState(),
    val phoneIps: List<Pair<String, String>> = emptyList(),
    val wifiSsid: String = "",
    val wifiPassword: String = "",
    val wifiStatus: String = "",
    val connected: Boolean = false,
    val hasKey: Boolean = false,
)

class VideoChatViewModel(c: GlassesController) : ControllerViewModel(c) {
    val state: StateFlow<VideoChatUi> = derive { u ->
        VideoChatUi(
            chat = u.videoChat,
            preview = u.stream.preview,
            phoneIps = u.stream.phoneIps,
            wifiSsid = u.stream.ssid,
            wifiPassword = u.stream.password,
            wifiStatus = u.stream.wifi,
            connected = u.ready,
            hasKey = u.aiSettings.key.isNotBlank(),
        )
    }

    var selectedIp by mutableStateOf("")
        private set
    var draftText by mutableStateOf("")
        private set
    var showWifiSheet by mutableStateOf(false)
        private set

    init {
        c.previewRefreshIps()
        selectedIp = c.ui.value.stream.phoneIps.firstOrNull()?.second.orEmpty()
    }

    fun selectIp(ip: String) { selectedIp = ip }

    fun refreshIps() {
        c.previewRefreshIps()
        val ips = c.ui.value.stream.phoneIps
        if (selectedIp.isBlank() || ips.none { it.second == selectedIp }) {
            selectedIp = ips.firstOrNull()?.second.orEmpty()
        }
    }

    fun start() {
        if (!c.ui.value.ready) return message(c.str(R.string.common_connect_first))
        val ip = effectiveIp(state.value.phoneIps)
        if (ip.isBlank()) return message(c.str(R.string.msg_no_phone_ip))
        c.startVideoChat(ip)
    }

    fun stop() = c.stopVideoChat()

    fun surface(s: Surface?) = c.previewSurface(s)

    fun onDraftChange(v: String) { draftText = v }

    fun sendDraft() {
        val text = draftText.trim()
        if (text.isEmpty()) return
        c.sendVideoChatText(text)
        draftText = ""
    }

    fun toggleMute() = c.toggleVideoChatMute()
    fun toggleEchoGate() = c.toggleVideoChatEchoGate()
    fun setOutput(output: PcmPlayer.Output) = c.setVideoChatOutput(output)

    fun openWifiSheet() { showWifiSheet = true }
    fun closeWifiSheet() { showWifiSheet = false }
    fun editWifiSsid(v: String) = c.editStream { it.copy(ssid = v) }
    fun editWifiPassword(v: String) = c.editStream { it.copy(password = v) }
    fun sendWifi() { if (c.ui.value.ready) c.streamWifi() else message(c.str(R.string.common_connect_first)) }
    fun wifiList() { if (c.ui.value.ready) c.streamWifiList() else message(c.str(R.string.common_connect_first)) }

    fun effectiveIp(ips: List<Pair<String, String>>): String =
        selectedIp.takeIf { ip -> ip.isNotBlank() && ips.any { it.second == ip } }
            ?: ips.firstOrNull()?.second.orEmpty()
}

@Composable
fun VideoChatScreen() {
    val controller = LocalController.current
    val vm = viewModel { VideoChatViewModel(controller) }
    CollectMessages(vm)
    val ui by vm.state.collectAsStateWithLifecycle()
    val nav = LocalNav.current

    VideoChatContent(
        ui = ui,
        selectedIp = vm.effectiveIp(ui.phoneIps),
        draftText = vm.draftText,
        showWifiSheet = vm.showWifiSheet,
        onBack = nav::back,
        onRefreshIps = vm::refreshIps,
        onSelectIp = vm::selectIp,
        onSurface = vm::surface,
        onStart = vm::start,
        onStop = vm::stop,
        onToggleMute = vm::toggleMute,
        onToggleEchoGate = vm::toggleEchoGate,
        onSelectOutput = vm::setOutput,
        onDraftChange = vm::onDraftChange,
        onSendDraft = vm::sendDraft,
        onOpenWifiSheet = vm::openWifiSheet,
        onCloseWifiSheet = vm::closeWifiSheet,
        onEditWifiSsid = vm::editWifiSsid,
        onEditWifiPassword = vm::editWifiPassword,
        onSendWifi = vm::sendWifi,
        onWifiList = vm::wifiList,
        onOpenStream = { nav.go(Route.Stream) },
        onOpenAiSettings = { nav.go(Route.AiSettings) },
    )
}

@Composable
private fun VideoChatContent(
    ui: VideoChatUi,
    selectedIp: String,
    draftText: String,
    showWifiSheet: Boolean,
    onBack: () -> Unit,
    onRefreshIps: () -> Unit,
    onSelectIp: (String) -> Unit,
    onSurface: (Surface?) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleEchoGate: () -> Unit,
    onSelectOutput: (PcmPlayer.Output) -> Unit,
    onDraftChange: (String) -> Unit,
    onSendDraft: () -> Unit,
    onOpenWifiSheet: () -> Unit,
    onCloseWifiSheet: () -> Unit,
    onEditWifiSsid: (String) -> Unit,
    onEditWifiPassword: (String) -> Unit,
    onSendWifi: () -> Unit,
    onWifiList: () -> Unit,
    onOpenStream: () -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val c = Xiao.colors
    val chat = ui.chat
    val transcript = chat.lines + listOfNotNull(chat.current)
    val listState = rememberLazyListState()

    LaunchedEffect(transcript.size, chat.current?.heard?.length, chat.current?.answer?.length) {
        if (transcript.isNotEmpty()) listState.animateScrollToItem(transcript.lastIndex)
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        AppBar(stringResource(R.string.vchat_title), onBack = onBack) {
            if (chat.active) {
                val isPhone = chat.output == PcmPlayer.Output.PhoneSpeaker
                XLink(
                    text = stringResource(if (isPhone) R.string.vchat_output_phone_short else R.string.vchat_output_default_short),
                    onClick = { onSelectOutput(if (isPhone) PcmPlayer.Output.Default else PcmPlayer.Output.PhoneSpeaker) },
                )
            } else {
                IconBtn(R.drawable.ic_refresh, stringResource(R.string.vchat_refresh_ips_cd), onRefreshIps)
                IconBtn(R.drawable.ic_wifi, stringResource(R.string.vchat_wifi_cd), onOpenWifiSheet)
            }
        }

        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VideoPreviewCard(chat = chat, preview = ui.preview, onSurface = onSurface)

            if (!chat.active) {
                PreflightBanner(
                    ui = ui,
                    selectedIp = selectedIp,
                    onSelectIp = onSelectIp,
                    onSelectOutput = onSelectOutput,
                    onOpenWifiSheet = onOpenWifiSheet,
                    onOpenStream = onOpenStream,
                    onOpenAiSettings = onOpenAiSettings,
                )
            }

            chat.error?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = c.rec)
            }
            ui.preview.error?.let { err ->
                Text(err, style = MaterialTheme.typography.bodySmall, color = c.rec)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (transcript.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(when (chat.phase) {
                            VideoChatState.Phase.Live -> R.string.vchat_hint_live
                            VideoChatState.Phase.WaitingVideo, VideoChatState.Phase.Starting -> R.string.vchat_hint_waiting
                            VideoChatState.Phase.Reconnecting -> R.string.vchat_hint_reconnecting
                            VideoChatState.Phase.Idle -> R.string.vchat_hint_idle
                        }),
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp),
                        style = MaterialTheme.typography.bodyMedium,
                        color = c.muted,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                itemsIndexed(transcript, key = { idx, _ -> idx }) { _, line ->
                    TranscriptItem(line)
                }
            }
        }

        HorizontalDivider(color = c.line, thickness = 1.dp)
        Column(
            Modifier.fillMaxWidth().background(c.bg).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (chat.active) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    XTextField(
                        value = draftText,
                        onChange = onDraftChange,
                        label = stringResource(R.string.vchat_msg_label),
                        modifier = Modifier.weight(1f),
                        placeholder = stringResource(R.string.vchat_msg_placeholder),
                        enabled = chat.phase == VideoChatState.Phase.Live,
                    )
                    XButton(
                        text = stringResource(R.string.common_send),
                        onClick = onSendDraft,
                        enabled = chat.phase == VideoChatState.Phase.Live && draftText.isNotBlank(),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                XButton(
                    text = stringResource(if (chat.muted) R.string.vchat_muted else R.string.vchat_mic),
                    onClick = onToggleMute,
                    icon = if (chat.muted) R.drawable.ic_mic else R.drawable.ic_mic_fill,
                    tone = if (chat.muted) Tone.Stop else Tone.Ghost,
                )
                XButton(
                    text = stringResource(if (chat.echoGate) R.string.vchat_echo_gate else R.string.vchat_barge_in),
                    onClick = onToggleEchoGate,
                    tone = Tone.Ghost,
                    modifier = Modifier.weight(1f),
                )
                if (chat.active) {
                    XButton(
                        text = stringResource(R.string.common_stop),
                        onClick = onStop,
                        icon = R.drawable.ic_stop_fill,
                        tone = Tone.Stop,
                    )
                } else {
                    XButton(
                        text = stringResource(R.string.common_start),
                        onClick = onStart,
                        icon = R.drawable.ic_videocam_fill,
                        enabled = ui.connected && ui.hasKey && selectedIp.isNotBlank(),
                    )
                }
            }
        }
    }

    if (showWifiSheet) {
        XSheet(onCloseWifiSheet, stringResource(R.string.vchat_glasses_wifi)) {
            Text(
                stringResource(R.string.vchat_wifi_desc),
                style = MaterialTheme.typography.bodySmall,
                color = c.muted,
            )
            XTextField(ui.wifiSsid, onEditWifiSsid, stringResource(R.string.wifi_ssid_label))
            XTextField(ui.wifiPassword, onEditWifiPassword, stringResource(R.string.wifi_password_label), password = true)
            if (ui.wifiStatus.isNotEmpty()) Text(ui.wifiStatus, style = MaterialTheme.typography.bodySmall, color = c.muted)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                XButton(stringResource(R.string.wifi_send_btn), onSendWifi, Modifier.weight(1f))
                XButton(stringResource(R.string.wifi_saved_list), onWifiList, tone = Tone.Ghost)
            }
        }
    }
}

@Composable
private fun VideoPreviewCard(chat: VideoChatState, preview: PreviewState, onSurface: (Surface?) -> Unit) {
    val c = Xiao.colors
    val ratio = if (preview.width > 0 && preview.height > 0) (preview.width.toFloat() / preview.height).coerceIn(1.2f, 2.0f) else 16f / 9f
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF23343A), Color(0xFF0B1214)))),
    ) {
        if (preview.listening || chat.active) {
            AndroidView(
                factory = { ctx ->
                    SurfaceView(ctx).apply {
                        holder.addCallback(object : SurfaceHolder.Callback {
                            override fun surfaceCreated(h: SurfaceHolder) = onSurface(h.surface)
                            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, ht: Int) = Unit
                            override fun surfaceDestroyed(h: SurfaceHolder) = onSurface(null)
                        })
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(
            Modifier.align(Alignment.TopStart).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (chat.phase == VideoChatState.Phase.Live || preview.client != null) {
                Pill(stringResource(R.string.vchat_live_badge), fg = Color.White, bg = c.rec)
                Pill("1 FPS", fg = Color.White, bg = Color.Black.copy(alpha = 0.55f))
            }
            if (chat.speaking) {
                Pill(stringResource(R.string.vchat_speaking_badge), icon = R.drawable.ic_graphic_eq, fg = c.onAccent, bg = c.accent)
            }
        }
        val stats = listOfNotNull(
            preview.codec,
            if (preview.width > 0) "${preview.width}×${preview.height}" else null,
            if (preview.client != null) "${preview.fps} fps" else null,
            if (chat.framesSent > 0) stringResource(R.string.vchat_frames_fmt, chat.framesSent) else null,
        ).joinToString(" · ")
        if (stats.isNotEmpty()) {
            Text(
                stats,
                Modifier.align(Alignment.BottomStart).padding(10.dp),
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        if (preview.client == null) {
            val statusText = stringResource(when (chat.phase) {
                VideoChatState.Phase.Starting -> R.string.vchat_preview_starting
                VideoChatState.Phase.WaitingVideo -> R.string.vchat_preview_waiting
                VideoChatState.Phase.Reconnecting -> R.string.vchat_hint_reconnecting
                VideoChatState.Phase.Live -> R.string.vchat_preview_connected
                VideoChatState.Phase.Idle -> R.string.vchat_preview_idle
            })
            Text(
                statusText,
                Modifier.align(Alignment.Center).padding(24.dp),
                color = Color.White.copy(alpha = 0.78f),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PreflightBanner(
    ui: VideoChatUi,
    selectedIp: String,
    onSelectIp: (String) -> Unit,
    onSelectOutput: (PcmPlayer.Output) -> Unit,
    onOpenWifiSheet: () -> Unit,
    onOpenStream: () -> Unit,
    onOpenAiSettings: () -> Unit,
) {
    val c = Xiao.colors
    val outputs = listOf(PcmPlayer.Output.PhoneSpeaker, PcmPlayer.Output.Default)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!ui.hasKey) {
            XCard(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(stringResource(R.string.vchat_need_key), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = c.warn)
                    XLink(stringResource(R.string.common_settings), onOpenAiSettings)
                }
            }
        }
        Segmented(
            options = listOf(stringResource(R.string.vchat_out_phone_speaker), stringResource(R.string.vchat_out_default_headset)),
            selected = outputs.indexOf(ui.chat.output).coerceAtLeast(0),
            onSelect = { onSelectOutput(outputs[it]) },
        )
        if (ui.phoneIps.isEmpty()) {
            Text(stringResource(R.string.vchat_no_ip), style = MaterialTheme.typography.bodySmall, color = c.warn)
        } else {
            val idx = ui.phoneIps.indexOfFirst { it.second == selectedIp }.coerceAtLeast(0)
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ChipRow(ui.phoneIps.map { "${it.second} · ${it.first}" }, idx) { onSelectIp(ui.phoneIps[it].second) }
            }
        }
        ListGroup {
            row {
                ListRow(
                    title = stringResource(R.string.vchat_glasses_wifi),
                    subtitle = ui.wifiSsid.ifEmpty { stringResource(R.string.vchat_wifi_not_configured) } +
                        if (ui.wifiStatus.isNotEmpty()) " · ${ui.wifiStatus}" else "",
                    icon = R.drawable.ic_wifi,
                    onClick = onOpenWifiSheet,
                    trailing = { XLink(stringResource(R.string.vchat_stream_link), onOpenStream) },
                )
            }
        }
    }
}

@Composable
private fun TranscriptItem(line: VideoChatState.Line) {
    val c = Xiao.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (line.heard.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (line.typed) {
                    Text(stringResource(R.string.vchat_typed), style = MaterialTheme.typography.labelSmall, color = c.accent)
                }
                Text(line.heard, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
        }
        if (line.answer.isNotEmpty()) {
            Text(
                line.answer,
                Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface2).padding(horizontal = 12.dp, vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Preview
@Composable
private fun VideoChatLivePreview() {
    XiaoTheme(dark = true) {
        VideoChatContent(
            ui = VideoChatUi(
                chat = VideoChatState(
                    phase = VideoChatState.Phase.Live,
                    speaking = false,
                    framesSent = 14,
                    audioPackets = 420,
                    lines = listOf(
                        VideoChatState.Line("What am I looking at?", "That's a matte black coffee mug sitting next to a laptop."),
                        VideoChatState.Line("Is there anything written on it?", "Yes, it says Good Morning in white letters.", typed = true),
                    ),
                ),
                preview = PreviewState(listening = true, client = "192.168.1.42", codec = "AVC", width = 640, height = 480, fps = 15),
                phoneIps = listOf("wlan0" to "192.168.1.10"),
                wifiSsid = "HomeWiFi",
                connected = true,
                hasKey = true,
            ),
            selectedIp = "192.168.1.10",
            draftText = "",
            showWifiSheet = false,
            onBack = {},
            onRefreshIps = {},
            onSelectIp = {},
            onSurface = {},
            onStart = {},
            onStop = {},
            onToggleMute = {},
            onToggleEchoGate = {},
            onSelectOutput = {},
            onDraftChange = {},
            onSendDraft = {},
            onOpenWifiSheet = {},
            onCloseWifiSheet = {},
            onEditWifiSsid = {},
            onEditWifiPassword = {},
            onSendWifi = {},
            onWifiList = {},
            onOpenStream = {},
            onOpenAiSettings = {},
        )
    }
}
