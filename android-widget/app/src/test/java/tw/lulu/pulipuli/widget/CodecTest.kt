package tw.lulu.pulipuli.widget

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* 雲端回傳（brands、brand_options、records 的 REST 格式）→ 快取 → Model；新增預約的內容格式。 */
class CodecTest {
    private val brands = """[
      {"id":"b_mtiyak5waelvsm","payload":{"id":"b_mtiyak5waelvsm","name":"OUO FISH+","updatedAt":1},"deleted":false},
      {"id":"b_main","payload":{"id":"b_main","name":"PuliPuli","updatedAt":1},"deleted":false},
      {"id":"b_old","payload":{"id":"b_old","name":"舊","deleted":true},"deleted":true}]"""
    private val options = """[
      {"brand_id":"b_main","store":{"name":"Pulipuli.studio","logo":""},"bookSvc":[{"id":"s1","name":"單色","price":800},{"id":"s2","name":"壞的","price":"x"}],
       "sched":{"slots":["11:00","15:00","bad"],"days":{"2026-12-01":{"off":true},"2026-12-25":{"off":true},"2026-12-26":{"slots":["10:00"]}}}},
      {"brand_id":"b_mtiyak5waelvsm","store":{"name":"ouo_fish.nail"},"bookSvc":null,"sched":null}]"""
    private val upcoming = """[
      {"brand_id":"b_main","id":"r1","payload":{"id":"r1","type":"booking","date":"2026-12-20","time":"15:00","name":"布丁狗","channel":"LINE",
        "plans":[{"name":"單色","price":800}],"planNote":"貓眼","deposit":200,"updatedAt":5}},
      {"brand_id":"b_old","id":"r2","payload":{"id":"r2","type":"booking","date":"2026-12-20","name":"舊店客"}},
      {"brand_id":"b_mtiyak5waelvsm","id":"r3","payload":{"id":"r3","type":"booking","date":"2026-12-21","name":"小美","plan":{"name":"舊格式","price":500}}}]"""

    /* 每日預設時段分月份（恩恩 2026-12-20）：改哪個月就只影響那個月和之後；某天自訂優先；格式壞的不收 */
    @Test fun slotHistByMonth() {
        val opts = """[{"brand_id":"b_main","store":{"name":"Pulipuli.studio"},
          "sched":{"slots":["13:00","19:00"],"slotHist":[{"from":"2027-01","slots":["15:00","13:00"]},{"from":"bad","slots":["09:00"]},{"from":"2026-13","slots":["09:00"]},{"from":"2027-01","slots":["08:00"]},{"from":"2027-03","slots":["11:00"]}],
           "days":{"2027-01-10":{"slots":["10:00"]},"2027-01-11":{"off":true}}}}]"""
        val cache = Codec.readCache(Codec.buildCache(brands, opts, "[]", "2026-12-13").toString())!!
        val b = cache.brands.first { it.id == "b_main" }
        assertEquals(listOf("2027-01", "2027-03"), b.slotHist.map { it.first })
        assertEquals(listOf("13:00", "19:00"), Rules.slotsFor(b, "2026-12-21"))
        assertEquals(listOf("13:00", "15:00"), Rules.slotsFor(b, "2027-01-05"))
        assertEquals(listOf("13:00", "15:00"), Rules.slotsFor(b, "2027-02-28"))
        assertEquals(listOf("11:00"), Rules.slotsFor(b, "2027-03-01"))
        assertEquals(listOf("10:00"), Rules.slotsFor(b, "2027-01-10"))
        assertEquals(emptyList<String>(), Rules.slotsFor(b, "2027-01-11"))
    }

    @Test fun buildCacheKeepsAliveBrandsMainFirst() {
        val cache = Codec.readCache(Codec.buildCache(brands, options, upcoming, "2026-12-13").toString())
        assertNotNull(cache)
        cache!!
        assertEquals(listOf("b_main", "b_mtiyak5waelvsm"), cache.brands.map { it.id })
        assertEquals(listOf("PuliPuli", "OUO"), cache.brands.map { it.short })
        val main = cache.brands[0]
        assertEquals(listOf(Item("單色", 800.0)), main.bookSvc)
        assertEquals(listOf("11:00", "15:00"), main.slots)
        assertEquals(setOf("2026-12-25", "2026-12-26"), main.days.keys)   // 過去的日子不留
        assertEquals(listOf("11:00", "15:00", "19:00"), cache.brands[1].slots)   // 沒設定用網頁版預設
        assertEquals(listOf("r1", "r3"), cache.bookings.map { it.id })   // 已刪店的預約不要
        val r1 = cache.bookings[0]
        assertEquals("布丁狗", r1.name); assertEquals("15:00", r1.time); assertEquals(200.0, r1.deposit, 0.0)
        assertEquals(listOf(Item("舊格式", 500.0)), cache.bookings[1].plans)   // 舊版單一 plan 也讀得到
    }

    @Test fun dayRecordsIncludeCheckedOutWithBookingTime() {
        val day = """[
          {"brand_id":"b_main","id":"a","payload":{"id":"a","type":"income","date":"2026-12-20","customer":"阿花","bkTime":"14:00","amount":900}},
          {"brand_id":"b_main","id":"b","payload":{"id":"b","type":"expense","date":"2026-12-20","amount":100}},
          {"brand_id":"b_main","id":"c","payload":{"id":"c","type":"booking","date":"2026-12-20","time":"15:00","name":"x","deleted":true}}]"""
        val list = Codec.recordsOf(day)
        assertEquals(1, list.size)
        assertEquals("income", list[0].type); assertEquals("14:00", list[0].time); assertEquals("阿花", list[0].name)
    }

    @Test fun bookingPayloadMatchesWebFormat() {
        val p = Codec.bookingPayload("mj4abcdef123", "2026-12-20", 1765560000000L, "布丁狗", "15:00", "IG",
            listOf(Item("單色", 800.0), Item("卸甲", 150.5)), "貓眼", 0.0)
        assertEquals(setOf("id", "type", "date", "updatedAt", "name", "time", "channel", "plans", "planNote", "deposit"), p.keySet())
        assertEquals("booking", p.getString("type"))
        val plans = p.getJSONArray("plans")
        assertEquals(listOf("單色" to "800", "卸甲" to "150.5"),
            (0 until plans.length()).map { plans.getJSONObject(it).let { o -> o.getString("name") to o.get("price").toString() } })
        assertTrue(!p.toString().contains("800.0"))   // 整數價格不要寫成 800.0
        assertEquals(0, p.getInt("deposit"))
        // 給網頁版的白名單驗證（tests/calendar-sync 旁的 node 測試）比對用
        val out = System.getProperty("payloadOut")
        if (out != null) File(out).writeText(JSONArray().put(p).put(
            Codec.bookingPayload("mj4zzzzzz999", "2026-12-21", 1765560000001L, "小美", "", "", emptyList(), "", 300.0)).toString())
        assertTrue(p.getLong("updatedAt") > 0)
    }

    @Test fun mergeEditKeepsOtherFields() {
        val base = org.json.JSONObject("""{"id":"r1","type":"booking","date":"2026-12-20","name":"A","time":"13:00","channel":"IG",
            "plans":[{"name":"單色","price":800,"extra":1}],"planNote":"","deposit":0,"phone":"0912","updatedAt":1}""")
        val fresh = Codec.bookingPayload("r1", "2026-12-21", 2L, "B", "15:00", "LINE", listOf(Item("單色", 800.0)), "n", 300.0)
        val kept = Codec.mergeEdit(base, fresh, keepPlans = true)
        assertEquals("0912", kept.getString("phone"))
        assertEquals("B", kept.getString("name"))
        assertEquals("2026-12-21", kept.getString("date"))
        assertEquals(1, kept.getJSONArray("plans").getJSONObject(0).getInt("extra"))
        val changed = Codec.mergeEdit(base, fresh, keepPlans = false)
        assertEquals(false, changed.getJSONArray("plans").getJSONObject(0).has("extra"))
        assertEquals(300L, changed.get("deposit"))
    }
}
