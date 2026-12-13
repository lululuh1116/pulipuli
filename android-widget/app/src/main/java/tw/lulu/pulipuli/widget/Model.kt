package tw.lulu.pulipuli.widget

import java.time.LocalDate
import kotlin.math.abs

/* 小工具用到的資料。全部是純 Kotlin（不用 Android、不用 org.json），規則才能在電腦上跑測試。 */

data class Item(val name: String, val price: Double)

/* 一家店（品牌）。slots／days 是網頁版「預約表」的時段設定（opts.sched）。 */
data class Brand(
    val id: String,
    val name: String,
    val short: String,
    val bookSvc: List<Item>,
    val slots: List<String>,
    val days: Map<String, DayCfg>,
)

data class DayCfg(val off: Boolean, val slots: List<String>?)

/* 一筆預約（type=booking），或拿來檢查撞單的「已結帳、當初有預約時間」的收入（type=income 的 bkTime）。 */
data class Booking(
    val brand: String,
    val id: String,
    val type: String,
    val date: String,
    val time: String,
    val name: String,
    val channel: String,
    val plans: List<Item>,
    val planNote: String,
    val deposit: Double,
)

/* 跟網頁版 index.html 同一套規則（renderBooking 存檔前的三個確認）。 */
object Rules {
    /* 網頁版預約管道（BK_CHANNELS）。 */
    val CHANNELS = listOf("LINE", "IG", "Threads", "FB", "電話")

    /* 標題用的簡稱：跟日曆同步腳本 CONFIG.STUDIO 一樣；沒列到的用店名。 */
    fun shortName(storeName: String, brandName: String): String {
        val n = storeName.ifBlank { brandName }
        return when (n.lowercase()) {
            "pulipuli.studio" -> "PuliPuli"
            "ouo_fish.nail" -> "OUO"
            else -> if (n.length > 10) n.take(10) else n.ifBlank { "店" }
        }
    }

    /* 網頁版 effSlots：公休沒有時段；當天有自訂時段用當天的；不然用預設時段。 */
    fun slotsFor(b: Brand, date: String): List<String> {
        val c = b.days[date]
        if (c != null && c.off) return emptyList()
        return (c?.slots ?: b.slots).sorted()
    }

    fun isOffDay(b: Brand, date: String): Boolean = b.days[date]?.off == true

    fun toMin(t: String): Int? {
        val m = Regex("^(\\d{1,2}):(\\d{2})$").find(t) ?: return null
        val h = m.groupValues[1].toInt(); val mi = m.groupValues[2].toInt()
        if (h > 23 || mi > 59) return null
        return h * 60 + mi
    }

    /* 撞單：同一家店、同一天，有時間的預約（或結帳時帶預約時間的收入）跟這次差不到 90 分鐘。沒填時間就不檢查。 */
    fun nearby(sameDay: List<Booking>, brand: String, time: String): List<Booking> {
        val mine = toMin(time) ?: return emptyList()
        return sameDay.filter { it.brand == brand }.filter { r ->
            val t = toMin(r.time) ?: return@filter false
            abs(t - mine) < 90
        }.sortedBy { it.time }
    }

    /* 跨店：這一天在別家店已經有預約或收入（網頁版 otherBusy：一天只在一間店）。回傳別家店 id。 */
    fun otherBusy(sameDay: List<Booking>, brand: String): List<String> =
        sameDay.filter { it.brand != brand }.map { it.brand }.distinct()

    /* 小工具列表：今天起的預約，照日期、時間排（沒時間的排在當天最後）。 */
    fun upcoming(all: List<Booking>, today: LocalDate): List<Booking> {
        val t = today.toString()
        return all.filter { it.type == "booking" && it.date >= t }
            .sortedWith(compareBy({ it.date }, { toMin(it.time) ?: 24 * 60 }, { it.name }))
    }

    /* 小工具上方的七格（LULU 2026-12-13 Q46 提案一、Q47 照建議：今天起連續七天）。
       每格：日期、每家店幾筆預約（照 brands 的順序）、是不是休息（每家店那天都是公休，而且沒有預約）。 */
    data class Day(val date: LocalDate, val counts: List<Int>, val off: Boolean) {
        val total: Int get() = counts.sum()
    }

    fun week(all: List<Booking>, brands: List<Brand>, today: LocalDate): List<Day> = (0L until 7L).map { i ->
        val d = today.plusDays(i)
        val ymd = d.toString()
        val counts = brands.map { b -> all.count { it.type == "booking" && it.brand == b.id && it.date == ymd } }
        val off = brands.isNotEmpty() && brands.all { isOffDay(it, ymd) } && counts.sum() == 0
        Day(d, counts, off)
    }

    /* 列表：沒選日子＝今天起全部；選了＝只有那天。 */
    fun listFor(all: List<Booking>, today: LocalDate, selected: String?): List<Booking> {
        val up = upcoming(all, today)
        return if (selected == null) up else up.filter { it.date == selected }
    }

    /* 紀錄 id：跟網頁版 uid() 同一種寫法（時間 36 進位＋6 碼亂數）。 */
    fun newId(nowMs: Long, rnd: java.util.Random = java.security.SecureRandom()): String {
        val chars = "0123456789abcdefghijklmnopqrstuvwxyz"
        val tail = (1..6).map { chars[rnd.nextInt(36)] }.joinToString("")
        return java.lang.Long.toString(nowMs, 36) + tail
    }

    /* 「項目」那一行：單色 $800 + 卸甲 $200 */
    fun plansText(plans: List<Item>): String = plans.joinToString(" + ") { it.name + " " + Fmt.money(it.price) }
}
