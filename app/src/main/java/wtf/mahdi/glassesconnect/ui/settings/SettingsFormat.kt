package wtf.mahdi.glassesconnect.ui.settings

import wtf.mahdi.glassesconnect.protocol.GlassesSettings
import java.util.Locale

/** Display helpers over [GlassesSettings] (labels stay in the protocol file; this only formats them). */
object SettingsFormat {
    private val isZh get() = Locale.getDefault().language.equals("zh", ignoreCase = true)

    fun group(field: Int) = GlassesSettings.groups.first { it.field == field }
    fun item(field: Int, vararg path: Int) = group(field).let { g -> g to g.items.first { it.path == path.toList() } }

    /** Glasses settings used on the Device tab. Fields/paths from GlassesSettings.groups. */
    val shootingMode get() = item(7, 1)
    val videoDuration get() = item(7, 2)
    val voiceWake get() = item(6, 1)

    /** Screen order and friendlier titles; unknown groups follow in protocol order. */
    private val order = listOf(7, 6, 8, 5, 9, 10, 1, 2, 3, 4)
    private val titles = mapOf(7 to "Camera", 8 to "Audio")
    private val zhTitles = mapOf(
        1 to "通知提醒",
        2 to "勿扰模式",
        3 to "佩戴与功耗",
        4 to "断连提醒",
        5 to "指示灯",
        6 to "AI 助手",
        7 to "相机与拍摄",
        8 to "音频与耳机",
        9 to "固件更新（OTA）",
        10 to "触控与按键手势",
    )
    private val zhItems = mapOf(
        "Brightness" to "指示灯亮度",
        "Lower level supported (read-only)" to "支持更低亮度（只读）",
        "Charging light" to "充电指示灯",
        "Voice wake-up" to "语音唤醒",
        "Camera access" to "允许 AI 调用相机",
        "Collaboration wake-up" to "协同唤醒",
        "Supported tones (read-only; 3 = both)" to "支持的音色（只读；3 = 全部支持）",
        "Voice tone" to "语音音色",
        "Eye tracking" to "眼动追踪",
        "Shooting mode" to "拍摄按键模式",
        "Video duration" to "单次录像时长",
        "Auto sync (official app always sends off)" to "自动同步（官方 App 始终关闭）",
        "Mic pickup" to "麦克风拾音方向",
        "Overheat protection" to "过热保护",
        "Shield reminder" to "遮挡提醒",
        "Hint volume" to "提示音量",
        "Record gesture" to "录音手势",
        "Preview on watch" to "手表端预览",
        "Live photo" to "动态照片",
        "Ratio / quality" to "画幅与画质",
        "Slow-motion duration" to "慢动作时长",
        "Exercise delay duration" to "运动延时拍摄时长",
        "Wear detection" to "佩戴检测",
        "Adaptive volume" to "自适应音量",
        "Prevent sound leak" to "防漏音",
        "Music control" to "音乐播放控制",
        "Sound effect" to "音效模式",
        "Silent update" to "静默更新",
        "Auto download" to "自动下载更新",
        "Auto upgrade" to "自动升级固件",
        "Touchpad: tap" to "触控板：单击",
        "Touchpad: double tap" to "触控板：双击",
        "Touchpad: triple tap" to "触控板：三击",
        "Touchpad: long press" to "触控板：长按",
        "Touchpad: swipe back→front" to "触控板：向后往前滑",
        "Touchpad: swipe front→back" to "触控板：向前先后滑",
        "Touchpad: two-finger tap" to "触控板：双指单击",
        "Touchpad: two-finger long press" to "触控板：双指长按",
        "Button: short press" to "实体按键：短按",
        "Button: long press" to "实体按键：长按",
        "Auto screen" to "自动亮屏",
        "Only on lock screen" to "仅锁屏时提醒",
        "Only when worn" to "仅佩戴时提醒",
        "Wrist drop" to "垂腕息屏",
        "Sync with phone" to "与手机同步",
        "Wear mode" to "佩戴模式",
        "Power mode" to "电源模式",
        "Alert" to "断连提示",
    )
    private val zhOptions = mapOf(
        "On" to "开",
        "Off" to "关",
        "Off (risky)" to "关（有风险）",
        "Lower" to "极低",
        "Low" to "低",
        "Middle" to "中",
        "High" to "高",
        "Auto" to "自动",
        "Suger" to "蜜糖",
        "Pomelo" to "西柚",
        "Tap photo / hold video" to "短按拍照 / 长按录像",
        "Tap video / hold photo" to "短按录像 / 长按拍照",
        "All directions" to "全向拾音",
        "Forward" to "前方定向拾音",
        "Two-finger tap" to "双指轻触",
        "Two-finger hold" to "双指长按",
        "None" to "无",
        "Single tap" to "单击",
        "Double tap" to "双击",
    )

    val ordered get() = GlassesSettings.groups.sortedBy { order.indexOf(it.field).let { i -> if (i < 0) 99 else i } }
    fun title(g: GlassesSettings.Group) = if (isZh) (zhTitles[g.field] ?: g.title) else (titles[g.field] ?: g.title)
    fun itemLabel(item: GlassesSettings.Item) = if (isZh) (zhItems[item.label] ?: item.label) else item.label

    fun options(kind: GlassesSettings.Choice, current: Long?): List<Pair<Long, String>> =
        (kind.options.keys + listOfNotNull(current)).distinct().map {
            it to (kind.options[it]?.let(::pretty) ?: if (isZh) "原始值 $it" else "Raw $it")
        }

    fun value(item: GlassesSettings.Item, v: Long?): String = when {
        v == null -> if (isZh) "未设置" else "Not set"
        item.kind is GlassesSettings.Choice -> item.kind.options[v]?.let(::pretty)
            ?: if (isZh) "原始值 $v" else "Raw $v"
        item.kind == GlassesSettings.Bool -> if (isZh) (if (v == 1L) "开" else "关") else (if (v == 1L) "On" else "Off")
        else -> v.toString()
    }

    /** "1200s (override)" -> "20 min (override)" / "20 分钟 (超规覆盖)", "15s" -> "15 s" / "15 秒". */
    fun pretty(label: String): String {
        val m = Regex("""^(\d+)s(.*)$""").find(label)
        if (m != null) {
            val sec = m.groupValues[1].toLong()
            val suffix = m.groupValues[2]
            return if (isZh) {
                val time = if (sec >= 60 && sec % 60 == 0L) "${sec / 60} 分钟" else "$sec 秒"
                time + suffix.replace("(override)", "(突破上限)")
            } else {
                val time = if (sec >= 60 && sec % 60 == 0L) "${sec / 60} min" else "$sec s"
                time + suffix
            }
        }
        return if (isZh) (zhOptions[label] ?: label) else label
    }

    fun readOnly(item: GlassesSettings.Item) = "read-only" in item.label
}
