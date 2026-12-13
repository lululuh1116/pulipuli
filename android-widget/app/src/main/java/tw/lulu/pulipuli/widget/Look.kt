package tw.lulu.pulipuli.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color

/* 外觀（LULU 2026-12-13）：
   - 淺色／深色／跟隨系統（預設跟隨系統），App 和小工具一起套用。
   - 主色（今天、選到的那天、App 的按鈕）和每家店的顏色都可以在 App 裡改；預設 PuliPuli 粉紅、OUO（魷魚）紫色。 */
object Look {
    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2

    const val PINK = 0xFFF28DB2.toInt()
    const val PURPLE = 0xFF9B7BEA.toInt()

    /* App 裡給選的 10 個顏色（也可以自己輸入色碼）。 */
    val PRESETS = listOf(
        "粉紅" to PINK, "紫" to PURPLE, "藍" to 0xFF5B9BF0.toInt(), "青" to 0xFF35B8A8.toInt(),
        "綠" to 0xFF62B866.toInt(), "黃" to 0xFFE0A92E.toInt(), "橘" to 0xFFEE8545.toInt(), "紅" to 0xFFE25B55.toInt(),
        "黑" to 0xFF222222.toInt(), "白" to 0xFFFFFFFF.toInt(),   // LULU 2026-12-13：顏色選項要有黑白
    )

    fun isNight(context: Context, mode: Int): Boolean = when (mode) {
        MODE_LIGHT -> false
        MODE_DARK -> true
        else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    /* App 的畫面：照設定強制淺色或深色（跟隨系統就不動）。各 Activity 在 attachBaseContext 用。 */
    fun wrap(base: Context): Context {
        val mode = Store(base).themeMode
        if (mode == MODE_SYSTEM) return base
        val cfg = Configuration(base.resources.configuration)
        cfg.uiMode = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or
            (if (mode == MODE_DARK) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO)
        return base.createConfigurationContext(cfg)
    }

    /* 小工具在強制淺色／深色時用的顏色（跟 values／values-night 的 colors.xml 同一組）。 */
    class Palette(val bg: Int, val text: Int, val sub: Int, val chip: Int, val warn: Int)

    val LIGHT = Palette(0xFFFFFFFF.toInt(), 0xFF1F2328.toInt(), 0xFF6B7480.toInt(), 0xFFEEF0F3.toInt(), 0xFFB8650A.toInt())
    val DARK = Palette(0xFF1B1F24.toInt(), 0xFFE8EDF2.toInt(), 0xFFA3AEB9.toInt(), 0xFF26303A.toInt(), 0xFFFFB45C.toInt())

    /* 店的預設顏色：PuliPuli 粉紅、OUO 紫色，其他店照順序輪。 */
    fun defaultBrandColor(short: String, index: Int): Int = when (short) {
        "PuliPuli" -> PINK
        "OUO" -> PURPLE
        else -> PRESETS[(index + 2) % PRESETS.size].second
    }

    fun brandColor(store: Store, b: Brand, index: Int): Int = store.brandColor(b.id) ?: defaultBrandColor(b.short, index)

    /* 「#F28DB2」「F28DB2」都可以；看不懂回 null。 */
    fun parse(hex: String): Int? {
        val h = hex.trim().removePrefix("#")
        if (!Regex("^[0-9a-fA-F]{6}$").matches(h)) return null
        return (0xFF000000.toInt()) or h.toInt(16)
    }

    fun hex(color: Int): String = String.format("#%06X", color and 0xFFFFFF)

    /* 放在這個顏色上的字要用黑還是白（照亮度）。 */
    fun onColor(color: Int): Int {
        val l = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return if (l > 0.62) 0xFF1F2328.toInt() else Color.WHITE
    }
}
