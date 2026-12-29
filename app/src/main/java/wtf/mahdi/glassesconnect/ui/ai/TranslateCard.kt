package wtf.mahdi.glassesconnect.ui.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import java.util.Locale
import androidx.compose.ui.unit.dp
import wtf.mahdi.glassesconnect.R
import wtf.mahdi.glassesconnect.ai.TranslateState
import wtf.mahdi.glassesconnect.ui.components.ListRow
import wtf.mahdi.glassesconnect.ui.components.Tone
import wtf.mahdi.glassesconnect.ui.components.XButton
import wtf.mahdi.glassesconnect.ui.components.XCard
import wtf.mahdi.glassesconnect.ui.components.XIcon
import wtf.mahdi.glassesconnect.ui.components.XSheet
import wtf.mahdi.glassesconnect.ui.theme.Xiao

data class TranslateUi(val state: TranslateState, val target: String, val connected: Boolean, val hasKey: Boolean)

private val LANGUAGES = listOf(
    "English", "Danish", "Persian", "German", "French", "Spanish", "Italian", "Portuguese", "Dutch", "Swedish",
    "Norwegian", "Arabic", "Turkish", "Russian", "Ukrainian", "Polish", "Chinese", "Japanese", "Korean", "Hindi",
)

private val ZH_LANGUAGES = mapOf(
    "English" to "英语", "Danish" to "丹麦语", "Persian" to "波斯语", "German" to "德语", "French" to "法语",
    "Spanish" to "西班牙语", "Italian" to "意大利语", "Portuguese" to "葡萄牙语", "Dutch" to "荷兰语", "Swedish" to "瑞典语",
    "Norwegian" to "挪威语", "Arabic" to "阿拉伯语", "Turkish" to "土耳其语", "Russian" to "俄语", "Ukrainian" to "乌克兰语",
    "Polish" to "波兰语", "Chinese" to "中文", "Japanese" to "日语", "Korean" to "韩语", "Hindi" to "印地语",
)

private fun displayLanguage(lang: String): String =
    if (Locale.getDefault().language.equals("zh", ignoreCase = true)) (ZH_LANGUAGES[lang] ?: lang) else lang

/** Live translation: glasses mic → Gemini interpreter → translation in the glasses speakers. */
@Composable
fun TranslateCard(ui: TranslateUi, onStart: () -> Unit, onStop: () -> Unit, onTarget: (String) -> Unit) {
    val c = Xiao.colors
    val st = ui.state
    var pick by rememberSaveable { mutableStateOf(false) }
    val targetDisplay = displayLanguage(ui.target)
    val runningTargetDisplay = displayLanguage(st.target)
    val (title, hint) = when (st.phase) {
        TranslateState.Phase.Starting -> stringResource(R.string.translate_starting) to stringResource(R.string.translate_starting_hint)
        TranslateState.Phase.Running -> stringResource(R.string.translate_running) to stringResource(R.string.translate_running_hint, runningTargetDisplay)
        TranslateState.Phase.Reconnecting -> stringResource(R.string.translate_reconnecting) to stringResource(R.string.translate_reconnecting_hint)
        TranslateState.Phase.Idle -> stringResource(R.string.translate_title) to when {
            !ui.hasKey -> stringResource(R.string.translate_need_key)
            !ui.connected -> stringResource(R.string.translate_need_connect)
            else -> stringResource(R.string.translate_idle_hint, targetDisplay)
        }
    }
    XCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            XIcon(if (st.active) R.drawable.ic_mic_fill else R.drawable.ic_mic, tint = if (st.active) c.accent else c.muted)
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(hint, style = MaterialTheme.typography.bodySmall, color = c.muted)
            }
            if (st.active) XButton(stringResource(R.string.common_stop), onStop, icon = R.drawable.ic_stop_fill, tone = Tone.Stop)
            else XButton(stringResource(R.string.common_start), onStart, enabled = ui.connected && ui.hasKey)
        }
        ListRow(stringResource(R.string.translate_to), value = targetDisplay, enabled = !st.active, onClick = { pick = true })
        st.error?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodySmall, color = c.rec) }
        val lines = (st.lines + listOfNotNull(st.current)).takeLast(8)
        if (lines.isNotEmpty()) Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            lines.forEach { line ->
                if (line.heard.isNotEmpty()) Text(line.heard, style = MaterialTheme.typography.bodySmall, color = c.muted)
                if (line.translation.isNotEmpty()) Text(line.translation,
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.surface2).padding(horizontal = 12.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
    if (pick) LanguageSheet(ui.target, onPick = { onTarget(it); pick = false }, onDismiss = { pick = false })
}

@Composable
private fun LanguageSheet(selected: String, onPick: (String) -> Unit, onDismiss: () -> Unit) = XSheet(onDismiss, stringResource(R.string.translate_to)) {
    val c = Xiao.colors
    val options = if (selected in LANGUAGES || selected.isBlank()) LANGUAGES else listOf(selected) + LANGUAGES
    LazyColumn(Modifier.heightIn(max = 480.dp)) {
        items(options) { lang ->
            val on = lang == selected
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton) { onPick(lang) }.padding(vertical = 12.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                XIcon(if (on) R.drawable.ic_radio_button_checked_fill else R.drawable.ic_radio_button_unchecked, tint = if (on) c.accent else c.muted)
                Text(displayLanguage(lang), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
