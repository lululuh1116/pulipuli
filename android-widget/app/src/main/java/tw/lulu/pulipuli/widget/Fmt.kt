package tw.lulu.pulipuli.widget

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/* 日期一律用台北時間。括號用半形（LULU 慣例）。 */
object Fmt {
    val TPE: ZoneId = ZoneId.of("Asia/Taipei")
    private val MD_HM: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    private val HM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val WEEK = arrayOf("一", "二", "三", "四", "五", "六", "日")

    fun today(now: Instant = Instant.now()): LocalDate = now.atZone(TPE).toLocalDate()

    /* 例：12/20(六) */
    fun md(d: LocalDate): String = "${d.monthValue}/${d.dayOfMonth}(${WEEK[d.dayOfWeek.value - 1]})"

    /* 小工具列表用：今天、明天，其他寫 12/20(六)。 */
    fun dayLabel(ymd: String, today: LocalDate = today()): String {
        val d = parseDate(ymd) ?: return ymd
        return when (d) {
            today -> "今天"
            today.plusDays(1) -> "明天"
            else -> md(d)
        }
    }

    fun parseDate(ymd: String?): LocalDate? = try { if (ymd == null) null else LocalDate.parse(ymd) } catch (e: Exception) { null }

    /* 今天的只寫時間，其他天的寫日期加時間。 */
    fun shortTime(at: Instant, now: Instant = Instant.now()): String {
        val sameDay = at.atZone(TPE).toLocalDate() == now.atZone(TPE).toLocalDate()
        return if (sameDay) HM.format(at.atZone(TPE)) else MD_HM.format(at.atZone(TPE))
    }

    fun ago(at: Instant, now: Instant = Instant.now()): String {
        val minutes = Duration.between(at, now).toMinutes().coerceAtLeast(0)
        return when {
            minutes < 1 -> "剛剛"
            minutes < 60 -> "$minutes 分鐘前"
            minutes < 48 * 60 -> "${minutes / 60} 小時前"
            else -> "${minutes / (24 * 60)} 天前"
        }
    }

    /* 輸入框用：800 不寫成 800.0。 */
    fun plain(v: Double): String = if (v == Math.floor(v)) v.toLong().toString() else v.toString()

    /* 財務頁：$12,800（四捨五入到元，加千分位）。 */
    fun moneyK(v: Double): String {
        val n = Math.round(v)   // 先四捨五入再看正負（-0.1 不會變成 -$0）
        return (if (n < 0) "-$" else "$") + String.format(java.util.Locale.US, "%,d", Math.abs(n))
    }

    fun money(v: Double): String = "$" + (if (v == Math.floor(v)) v.toLong().toString() else v.toString())
}
