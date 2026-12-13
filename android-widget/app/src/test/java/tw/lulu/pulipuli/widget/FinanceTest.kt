package tw.lulu.pulipuli.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class FinanceTest {
    private fun brand(c: Commission) = Brand("b_ouo", "ouo", "OUO", emptyList(), listOf("15:00"), emptyMap(), c)

    @Test fun commissionUsesRecordRateThenLegacyAndCap() {
        val b = brand(Commission(enabled = true, rate = 0.1, legacyRate = 0.2, cap = null))
        val recs = listOf(
            FinRec("b_ouo", "income", "2026-12-01", 1000.0, 0.15),   // 150
            FinRec("b_ouo", "income", "2026-12-02", 805.0, null),    // 舊紀錄用 legacyRate：161
            FinRec("b_ouo", "expense", "2026-12-03", 300.0, null),
            FinRec("b_main", "income", "2026-12-03", 999.0, 0.5),    // 別家不算
        )
        val s = Rules.monthSummary(recs, b)
        assertEquals(1805.0, s.gross, 0.0)
        assertEquals(311L, s.commission)
        assertEquals(300.0, s.expense, 0.0)
        assertEquals(2, s.count)
        assertEquals(1494.0, s.net, 0.0)
        val capped = Rules.monthSummary(recs, brand(Commission(true, 0.1, 0.2, 200L)))
        assertEquals(200L, capped.commission)
    }

    @Test fun pastWeekUnknownUntilLoaded() {
        val today = LocalDate.of(2026, 12, 13)
        val b = brand(Commission())
        val start = today.minusDays(7)
        val notYet = Rules.weekFrom(start, emptyList(), null, listOf(b), today)
        assertNull(notYet[0].counts)
        val past = listOf(Booking("b_ouo", "1", "income", "2026-12-06", "", "A", "", emptyList(), "", 0.0),
            Booking("b_ouo", "2", "booking", "2026-12-06", "13:00", "B", "", emptyList(), "", 0.0))
        val loaded = Rules.weekFrom(start, emptyList(), past, listOf(b), today)
        assertEquals(2, loaded[0].total)
    }

    @Test fun moneyFormat() {
        assertEquals("$12,800", Fmt.moneyK(12800.0))
        assertEquals("-$1,200", Fmt.moneyK(-1200.4))
    }
}
