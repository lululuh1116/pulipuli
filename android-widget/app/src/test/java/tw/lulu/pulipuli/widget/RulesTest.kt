package tw.lulu.pulipuli.widget

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/* 跟網頁版 index.html 同一套規則：時段、公休、撞單（90 分鐘內）、跨店、列表排序、紀錄 id。 */
class RulesTest {
    private fun bk(brand: String, time: String, type: String = "booking", date: String = "2026-12-20", name: String = "客") =
        Booking(brand, "id$brand$time$name", type, date, time, name, "", emptyList(), "", 0.0)

    private val main = Brand("b_main", "Pulipuli.studio", "PuliPuli", emptyList(), listOf("19:00", "11:00", "15:00"),
        mapOf("2026-12-21" to DayCfg(true, null), "2026-12-22" to DayCfg(false, listOf("13:00", "10:00"))))

    @Test fun shortNames() {
        assertEquals("PuliPuli", Rules.shortName("Pulipuli.studio", ""))
        assertEquals("OUO", Rules.shortName("ouo_fish.nail", ""))
        assertEquals("新店", Rules.shortName("", "新店"))
    }

    @Test fun slotsFollowWebApp() {
        assertEquals(listOf("11:00", "15:00", "19:00"), Rules.slotsFor(main, "2026-12-20"))
        assertEquals(emptyList<String>(), Rules.slotsFor(main, "2026-12-21"))
        assertEquals(listOf("10:00", "13:00"), Rules.slotsFor(main, "2026-12-22"))
        assertTrue(Rules.isOffDay(main, "2026-12-21"))
        assertFalse(Rules.isOffDay(main, "2026-12-22"))
    }

    @Test fun nearbyWithin90MinutesSameBrandOnly() {
        val day = listOf(bk("b_main", "15:00"), bk("b_main", "13:31"), bk("b_main", "13:30"), bk("b_ouo", "15:00"),
            bk("b_main", "16:20", type = "income"), bk("b_main", ""))
        val near = Rules.nearby(day, "b_main", "15:00").map { it.time }
        assertEquals(listOf("13:31", "15:00", "16:20"), near)   // 13:30 剛好 90 分鐘不算；別家店、沒時間的不算
        assertEquals(emptyList<Booking>(), Rules.nearby(day, "b_main", ""))   // 沒填時間不檢查
    }

    @Test fun otherBusyMeansOtherBrandHasAnything() {
        val day = listOf(bk("b_main", "15:00"), bk("b_ouo", "", type = "income"), bk("b_ouo", "11:00"))
        assertEquals(listOf("b_ouo"), Rules.otherBusy(day, "b_main"))
        assertEquals(listOf("b_main"), Rules.otherBusy(day, "b_ouo"))
        assertEquals(emptyList<String>(), Rules.otherBusy(listOf(bk("b_main", "15:00")), "b_main"))
    }

    @Test fun upcomingSortedFromToday() {
        val all = listOf(bk("b_main", "15:00", date = "2026-12-21"), bk("b_main", "", date = "2026-12-20"),
            bk("b_ouo", "09:00", date = "2026-12-20"), bk("b_main", "10:00", date = "2026-12-19"),
            bk("b_main", "08:00", type = "income", date = "2026-12-20"))
        val list = Rules.upcoming(all, LocalDate.parse("2026-12-20")).map { it.date + " " + it.time }
        assertEquals(listOf("2026-12-20 09:00", "2026-12-20 ", "2026-12-21 15:00"), list)
    }

    @Test fun idLooksLikeWebAppUid() {
        val id = Rules.newId(1765560000000L, java.util.Random(1))
        assertTrue(id.matches(Regex("^[0-9a-z]+$")))
        assertEquals(java.lang.Long.toString(1765560000000L, 36), id.dropLast(6))
        assertTrue(id.length <= 64)
    }

    @Test fun toMinRejectsBadTimes() {
        assertEquals(9 * 60 + 5, Rules.toMin("9:05"))
        assertEquals(null, Rules.toMin("24:00"))
        assertEquals(null, Rules.toMin("abc"))
    }

    @Test fun labels() {
        val today = LocalDate.parse("2026-12-20")
        assertEquals("今天", Fmt.dayLabel("2026-12-20", today))
        assertEquals("明天", Fmt.dayLabel("2026-12-21", today))
        assertEquals("12/23(三)", Fmt.dayLabel("2026-12-23", today))
        assertEquals("單色 $800 + 卸甲 $200.5", Rules.plansText(listOf(Item("單色", 800.0), Item("卸甲", 200.5))))
    }
}

/* v2（LULU 2026-12-13）：七格、選一天的列表、顏色。 */
class WeekTest {
    private fun bk(brand: String, date: String, time: String = "15:00", type: String = "booking") =
        Booking(brand, "id$brand$date$time", type, date, time, "客", "", emptyList(), "", 0.0)
    private val puli = Brand("b_main", "Pulipuli.studio", "PuliPuli", emptyList(), listOf("15:00"),
        mapOf("2026-12-16" to DayCfg(true, null), "2026-12-17" to DayCfg(true, null)))
    private val ouo = Brand("b_ouo", "ouo", "OUO", emptyList(), listOf("15:00"),
        mapOf("2026-12-16" to DayCfg(true, null)))
    private val today = LocalDate.parse("2026-12-13")

    @Test fun sevenDaysFromToday() {
        val all = listOf(bk("b_main", "2026-12-13"), bk("b_ouo", "2026-12-13", "17:00"), bk("b_ouo", "2026-12-15"),
            bk("b_main", "2026-12-15", type = "income"), bk("b_main", "2026-12-20"), bk("b_main", "2026-12-12"))
        val w = Rules.week(all, listOf(puli, ouo), today)
        assertEquals(7, w.size)
        assertEquals("2026-12-13", w[0].date.toString()); assertEquals("2026-12-19", w[6].date.toString())
        assertEquals(listOf(1, 1), w[0].counts)
        assertEquals(listOf(0, 1), w[2].counts)       // 收入不算預約
        assertTrue(w[3].off)                          // 12/16 兩家都公休
        assertFalse(w[4].off)                         // 12/17 只有一家公休
        assertEquals(0, w.sumOf { it.total } - 3)    // 12/20、12/12 不在七格裡
    }

    @Test fun offDayWithBookingIsNotOff() {
        val w = Rules.week(listOf(bk("b_main", "2026-12-16")), listOf(puli, ouo), today)
        assertFalse(w[3].off)
        assertEquals(1, w[3].total)
    }

    @Test fun listForSelectedDay() {
        val all = listOf(bk("b_main", "2026-12-13", "19:00"), bk("b_ouo", "2026-12-15"), bk("b_main", "2026-12-15", "11:00"))
        assertEquals(3, Rules.listFor(all, today, null).size)
        assertEquals(listOf("11:00", "15:00"), Rules.listFor(all, today, "2026-12-15").map { it.time })
        assertEquals(0, Rules.listFor(all, today, "2026-12-14").size)
    }

    @Test fun colors() {
        assertEquals(Look.PINK, Look.defaultBrandColor("PuliPuli", 0))
        assertEquals(Look.PURPLE, Look.defaultBrandColor("OUO", 1))
        assertEquals(0xFFF28DB2.toInt(), Look.parse("#f28db2"))
        assertEquals(0xFF123456.toInt(), Look.parse("123456"))
        assertEquals(null, Look.parse("#12345"))
        assertEquals(null, Look.parse("zz0000"))
        assertEquals("#F28DB2", Look.hex(Look.PINK))
    }
}
