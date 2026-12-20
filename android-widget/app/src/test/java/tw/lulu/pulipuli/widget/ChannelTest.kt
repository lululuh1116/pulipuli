package tw.lulu.pulipuli.widget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/* 各店自己的預約管道（LULU 2026-12-20 Q67A）：OUO 有小樹Line 和分支，其他店維持原本。 */
class ChannelTest {
    private val ouo = "b_mtiyak5waelvsm"

    @Test fun ouoHasXiaoshuLineWithoutLineAndPhone() {
        assertEquals(listOf("小樹Line", "IG", "Threads", "FB"), Rules.channelsFor(ouo))
        assertEquals(listOf("LINE", "IG", "Threads", "FB", "電話"), Rules.channelsFor("b_main"))
        assertEquals(listOf("樹.舊客", "魷魚.舊客", "新客"), Rules.channelSubs(ouo, "小樹Line"))
        assertNull(Rules.channelSubs("b_main", "LINE"))
    }

    @Test fun channelMainMatchesButtonsOrOther() {
        assertEquals("小樹Line", Rules.channelMain(ouo, "小樹Line"))
        assertEquals("小樹Line", Rules.channelMain(ouo, "小樹Line・新客"))
        assertEquals("", Rules.channelMain(ouo, "小樹Line・不存在"))
        assertEquals("", Rules.channelMain(ouo, "LINE"))          // 舊的 LINE 在 OUO 變成「其他」照字顯示
        assertEquals("IG", Rules.channelMain(ouo, "IG"))
        assertEquals("LINE", Rules.channelMain("b_main", "LINE"))
        assertEquals("", Rules.channelMain("b_main", "小樹Line・新客"))
    }
}
