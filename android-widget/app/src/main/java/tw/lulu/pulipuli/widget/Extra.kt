package tw.lulu.pulipuli.widget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.YearMonth

/* 小工具額外要讀的資料（LULU 2026-12-13 Q55A、Q56A）：
   - 換到過去的週：那幾天的預約和已結帳（七格的數字、選那天的列表）。
   - 財務頁：某個月兩家店的收入、抽成、支出、來客數（存算好的數字，不存每一筆）。
   存法（加密）：{weeks:{"週第一天":{at, records:[預約格式]}}, months:{"yyyy-MM":{at, truncated, sums:{店id:{gross,commission,expense,count}}}}}
   只在需要時才向雲端讀；失敗的 2 分鐘內不重試。 */
object Extra {
    private val lock = Any()
    private const val RETRY_MS = 2 * 60_000L
    private const val FRESH_MS = 15 * 60_000L          // 這週、這個月：15 分鐘內不重讀
    private const val OLD_FRESH_MS = 6 * 60 * 60_000L  // 以前的週、以前的月：6 小時
    private const val KEEP = 6

    fun weekStart(today: LocalDate, offset: Int): LocalDate = today.plusDays(7L * offset)
    fun month(today: LocalDate, offset: Int): YearMonth = YearMonth.from(today).plusMonths(offset.toLong())

    private fun root(store: Store): JSONObject = try { JSONObject(store.extraJson ?: "{}") } catch (e: Exception) { JSONObject() }

    /* 這一週裡今天以前那幾天的紀錄；還沒讀到是 null。 */
    fun pastWeek(store: Store, start: LocalDate): List<Booking>? {
        val w = root(store).optJSONObject("weeks")?.optJSONObject(start.toString()) ?: return null
        return Codec.bookingsFromJson(w.optJSONArray("records") ?: JSONArray())
    }

    class MonthData(val at: Long, val truncated: Boolean, val sums: Map<String, FinSum>)

    fun monthData(store: Store, ym: YearMonth): MonthData? {
        val m = root(store).optJSONObject("months")?.optJSONObject(ym.toString()) ?: return null
        val sums = HashMap<String, FinSum>()
        m.optJSONObject("sums")?.let { o -> for (k in o.keys()) o.optJSONObject(k)?.let { x ->
            sums[k] = FinSum(x.optDouble("gross", 0.0), x.optLong("commission", 0L), x.optDouble("expense", 0.0), x.optInt("count", 0))
        } }
        return MonthData(m.optLong("at", 0L), m.optBoolean("truncated", false), sums)
    }

    fun weekKey(start: LocalDate) = "w$start"
    fun monthKey(ym: YearMonth) = "m$ym"

    /* 抽成設定的指紋：網頁版改了抽成設定，財務頁就重算（審查 #1246）。 */
    private fun cfgOf(brands: List<Brand>): String = brands.joinToString("|") { b -> b.id + ":" + b.commission.toString() }

    /* 目前畫面需不需要去雲端讀（不連網路，很快）。 */
    fun needs(context: Context): Boolean {
        val store = Store(context)
        if (!store.loggedIn) return false
        val cache = Codec.readCache(store.cacheJson) ?: return false
        val today = Fmt.today()
        val now = System.currentTimeMillis()
        val start = weekStart(today, store.weekOffset)
        if (start.isBefore(today) && weekStale(store, start, today, now)) return true
        return store.widgetTab == Store.TAB_FINANCE && monthStale(store, cache.brands, month(today, store.financeMonthOffset), today, now)
    }

    /* 目前畫面需要、但還沒有（或太舊）的資料：去雲端讀。會連網路，不能在畫面執行緒呼叫。
       force：不管快取多新、不管剛失敗過，都重讀（背景更新、點「重試」用）。有變動（讀到或失敗）回傳 true。 */
    fun ensure(context: Context, force: Boolean = false): Boolean = synchronized(lock) {
        val store = Store(context)
        if (!store.loggedIn) return false
        val cache = Codec.readCache(store.cacheJson) ?: return false
        val today = Fmt.today()
        val now = System.currentTimeMillis()
        var changed = false
        val start = weekStart(today, store.weekOffset)
        if (start.isBefore(today)) changed = fetchWeek(context, store, start, today, now, force) || changed
        if (store.widgetTab == Store.TAB_FINANCE) changed = fetchMonth(context, store, cache.brands, month(today, store.financeMonthOffset), today, now, force) || changed
        changed
    }

    private fun tooSoon(store: Store, key: String, now: Long, force: Boolean) = !force && now - store.extraTriedAt(key) < RETRY_MS

    private fun weekStale(store: Store, start: LocalDate, today: LocalDate, now: Long): Boolean {
        val have = root(store).optJSONObject("weeks")?.optJSONObject(start.toString()) ?: return true
        val end = minOf(start.plusDays(6), today.minusDays(1))
        val fresh = if (end.isBefore(today.minusDays(1))) OLD_FRESH_MS else FRESH_MS
        return now - have.optLong("at", 0L) >= fresh
    }

    private fun monthStale(store: Store, brands: List<Brand>, ym: YearMonth, today: LocalDate, now: Long): Boolean {
        val have = root(store).optJSONObject("months")?.optJSONObject(ym.toString()) ?: return true
        if (have.optString("cfg") != cfgOf(brands)) return true
        val fresh = if (ym.isBefore(YearMonth.from(today))) OLD_FRESH_MS else FRESH_MS
        return now - have.optLong("at", 0L) >= fresh
    }

    private fun fetchWeek(context: Context, store: Store, start: LocalDate, today: LocalDate, now: Long, force: Boolean): Boolean {
        val key = weekKey(start)
        val end = minOf(start.plusDays(6), today.minusDays(1))
        if (!force && !weekStale(store, start, today, now)) return false
        if (tooSoon(store, key, now, force)) return false
        store.saveExtraTried(key, now)
        val r = Api.range(context, start.toString(), end.toString(), "booking,income")
        val out = JSONArray()
        val ok = r is Api.Result.Ok && try { Codec.recordsOf(r.body).forEach { out.put(Codec.toJson(it)) }; true } catch (e: Exception) { false }
        store.saveExtraFailed(key, !ok)
        if (!ok) return true   // 失敗也要重畫，畫面才會顯示「讀不到，點一下重試」
        save(store) { root -> put(root, "weeks", start.toString(), JSONObject().put("at", now).put("records", out)) }
        return true
    }

    private fun fetchMonth(context: Context, store: Store, brands: List<Brand>, ym: YearMonth, today: LocalDate, now: Long, force: Boolean): Boolean {
        val key = monthKey(ym)
        if (!force && !monthStale(store, brands, ym, today, now)) return false
        if (tooSoon(store, key, now, force)) return false
        store.saveExtraTried(key, now)
        val r = Api.range(context, ym.atDay(1).toString(), ym.atEndOfMonth().toString(), "income,expense")
        val parsed = if (r is Api.Result.Ok) try { Pair(JSONArray(r.body).length(), Codec.finRecs(r.body)) } catch (e: Exception) { null } else null
        store.saveExtraFailed(key, parsed == null)
        if (parsed == null) return true   // 失敗也要重畫，畫面才會顯示「讀不到，點一下重試」
        val (rows, recs) = parsed
        val sums = JSONObject()
        brands.forEach { b ->
            val s = Rules.monthSummary(recs, b)
            sums.put(b.id, JSONObject().put("gross", s.gross).put("commission", s.commission).put("expense", s.expense).put("count", s.count))
        }
        save(store) { root -> put(root, "months", ym.toString(), JSONObject().put("at", now).put("truncated", rows >= Api.RANGE_LIMIT)
            .put("cfg", cfgOf(brands)).put("sums", sums)) }
        return true
    }

    /* 放進一組（weeks 或 months），太多就丟掉最舊的。 */
    private fun put(root: JSONObject, group: String, key: String, value: JSONObject) {
        val g = root.optJSONObject(group) ?: JSONObject().also { root.put(group, it) }
        g.put(key, value)
        val keys = g.keys().asSequence().toList()
        if (keys.size > KEEP) keys.sortedBy { g.optJSONObject(it)?.optLong("at", 0L) ?: 0L }.take(keys.size - KEEP).forEach { g.remove(it) }
    }

    /* 寫回之前確認還在登入（中途按了登出就不要把資料寫回去）。 */
    private fun save(store: Store, edit: (JSONObject) -> Unit) {
        synchronized(Session.lock) {
            if (!store.loggedIn) return
            val r = root(store)
            edit(r)
            store.saveExtra(r.toString())
        }
    }

    /* 某一筆過去的紀錄（細節小視窗用）。 */
    fun findPast(store: Store, brand: String, id: String): Booking? {
        val weeks = root(store).optJSONObject("weeks") ?: return null
        for (k in weeks.keys()) {
            val recs = Codec.bookingsFromJson(weeks.optJSONObject(k)?.optJSONArray("records") ?: JSONArray())
            recs.firstOrNull { it.brand == brand && it.id == id }?.let { return it }
        }
        return null
    }
}
