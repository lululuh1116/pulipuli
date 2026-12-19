package tw.lulu.pulipuli.widget

import org.json.JSONArray
import org.json.JSONObject

/* 雲端資料（JSON）跟 Model 之間的轉換。存在手機上的快取也是這裡的格式：
   {brands:[{id,name,short,bookSvc,slots,days}], bookings:[{brand,id,type,date,time,name,channel,plans,planNote,deposit}]} */
object Codec {
    private fun JSONObject.str(k: String): String = if (isNull(k)) "" else optString(k, "")

    private fun items(a: JSONArray?): List<Item> {
        if (a == null) return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
            val p = o.optDouble("price")
            if (p.isNaN()) null else Item(o.str("name").take(100), p)
        }
    }

    /* 是數字才算（字串、NaN 都不算），跟網頁版 typeof==='number'&&isFinite 一樣。 */
    private fun num(o: JSONObject, k: String): Double? {
        val v = o.opt(k)
        return if (v is Number && v.toDouble().isFinite()) v.toDouble() else null
    }

    private val YM = Regex("""\d{4}-(0[1-9]|1[0-2])""")

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it, "") }.filter { Rules.toMin(it) != null }

    /* 雲端三張表 → 快取。已刪的店不要；預約表只留今天以後的日子（以前的用不到）。 */
    fun buildCache(brandsJson: String, optionsJson: String, upcomingJson: String, todayYmd: String): JSONObject {
        val opts = JSONArray(optionsJson)
        val optByBrand = (0 until opts.length()).mapNotNull { opts.optJSONObject(it) }.associateBy { it.str("brand_id") }
        val brandsOut = JSONArray()
        val alive = HashSet<String>()
        val rows = JSONArray(brandsJson)
        val list = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .filter { !it.optBoolean("deleted", false) && it.optJSONObject("payload")?.optBoolean("deleted", false) != true }
            // 主店（b_main）排第一，其他照 id
            .sortedWith(compareBy({ it.str("id") != "b_main" }, { it.str("id") }))
        for (b in list) {
            val id = b.str("id")
            val p = b.optJSONObject("payload") ?: JSONObject()
            val o = optByBrand[id]
            val storeName = o?.optJSONObject("store")?.str("name") ?: ""
            val sched = o?.optJSONObject("sched")
            val daysIn = sched?.optJSONObject("days")
            val daysOut = JSONObject()
            if (daysIn != null) for (k in daysIn.keys()) {
                if (k < todayYmd) continue
                val d = daysIn.optJSONObject(k) ?: continue
                val c = JSONObject().put("off", d.optBoolean("off", false))
                d.optJSONArray("slots")?.let { c.put("slots", JSONArray(strings(it))) }
                daysOut.put(k, c)
            }
            val svc = JSONArray()
            items(o?.optJSONArray("bookSvc")).forEach { svc.put(JSONObject().put("name", it.name).put("price", it.price)) }
            // 抽成設定（網頁版 commissionCfg 同一套規則）
            val c = o?.optJSONObject("commission")
            val enabled = c?.optBoolean("enabled", false) ?: false
            val rate = c?.let { num(it, "rate") }?.coerceIn(0.0, 1.0) ?: 0.0
            val legacy = c?.let { num(it, "legacyRate") }?.coerceIn(0.0, 1.0) ?: (if (enabled) rate else 0.0)
            val capRaw = c?.opt("monthlyCap")
            val cap = when (capRaw) {
                null, JSONObject.NULL, "" -> null
                else -> capRaw.toString().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { Math.round(it) }
            }
            val comm = JSONObject().put("enabled", enabled).put("rate", rate).put("legacyRate", legacy)
            if (cap != null) comm.put("cap", cap)
            brandsOut.put(JSONObject()
                .put("commission", comm)
                .put("id", id)
                .put("name", p.str("name").ifBlank { storeName })
                .put("short", Rules.shortName(storeName, p.str("name")))
                .put("bookSvc", svc)
                .put("slots", JSONArray(sched?.optJSONArray("slots")?.let { strings(it) } ?: listOf("11:00", "15:00", "19:00")))
                .put("slotHist", JSONArray().also { out ->
                    val ha = sched?.optJSONArray("slotHist")
                    val seen = HashSet<String>()
                    if (ha != null) for (i in 0 until ha.length()) {
                        val h = ha.optJSONObject(i) ?: continue
                        val from = h.str("from")
                        val sl = h.optJSONArray("slots") ?: continue
                        if (!YM.matches(from) || !seen.add(from)) continue   // 格式要對、同一個月只留第一筆（跟網頁版一樣）
                        out.put(JSONObject().put("from", from).put("slots", JSONArray(strings(sl))))
                    }
                })
                .put("days", daysOut))
            alive.add(id)
        }
        val bookingsOut = JSONArray()
        val rowsUp = JSONArray(upcomingJson).length()
        recordsOf(upcomingJson).filter { it.brand in alive }.forEach { bookingsOut.put(toJson(it)) }
        // 讀到上限：後面可能還有，小工具的「還有 N 筆」寫成「N 筆以上」
        return JSONObject().put("brands", brandsOut).put("bookings", bookingsOut).put("truncated", rowsUp >= Config.UPCOMING_LIMIT)
    }

    /* 雲端 brand_options（有 store）→ 每家店的 LOGO（data URL；沒有的是 null）。 */
    fun logosOf(optionsJson: String): Map<String, String?> {
        val a = JSONArray(optionsJson)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.filter { it.str("brand_id").isNotBlank() }.associate { o ->
            o.str("brand_id") to o.optJSONObject("store")?.let { st -> if (st.isNull("logo")) null else st.optString("logo", "").ifBlank { null } }
        }
    }

    /* 雲端 records 列（brand_id, id, payload）→ Booking。收入只留有預約時間的（檢查撞單用）。 */
    fun recordsOf(body: String): List<Booking> {
        val a = JSONArray(body)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { row ->
            val p = row.optJSONObject("payload") ?: return@mapNotNull null
            if (p.optBoolean("deleted", false)) return@mapNotNull null
            val type = p.str("type")
            val brand = row.str("brand_id")
            val id = row.str("id").ifBlank { p.str("id") }
            when (type) {
                "booking" -> Booking(brand, id, type, p.str("date"), p.str("time"), p.str("name"), p.str("channel"),
                    items(p.optJSONArray("plans")).ifEmpty { listOfNotNull(p.optJSONObject("plan")?.let { items(JSONArray().put(it)).firstOrNull() }) },
                    p.str("planNote"), p.optDouble("deposit", 0.0).takeIf { !it.isNaN() } ?: 0.0)
                "income" -> Booking(brand, id, type, p.str("date"), p.str("bkTime"), p.str("customer"), p.str("bkChannel"),
                    emptyList(), "", 0.0)
                else -> null
            }
        }
    }

    fun toJson(b: Booking): JSONObject {
        val plans = JSONArray()
        b.plans.forEach { plans.put(JSONObject().put("name", it.name).put("price", it.price)) }
        return JSONObject().put("brand", b.brand).put("id", b.id).put("type", b.type).put("date", b.date).put("time", b.time)
            .put("name", b.name).put("channel", b.channel).put("plans", plans).put("planNote", b.planNote).put("deposit", b.deposit)
    }

    class Cache(val brands: List<Brand>, val bookings: List<Booking>, val truncated: Boolean = false)

    fun readCache(json: String?): Cache? {
        if (json == null) return null
        return try {
            val j = JSONObject(json)
            val ba = j.optJSONArray("brands") ?: JSONArray()
            val brands = (0 until ba.length()).mapNotNull { ba.optJSONObject(it) }.map { o ->
                val days = HashMap<String, DayCfg>()
                o.optJSONObject("days")?.let { d ->
                    for (k in d.keys()) d.optJSONObject(k)?.let { c ->
                        days[k] = DayCfg(c.optBoolean("off", false), c.optJSONArray("slots")?.let { strings(it) })
                    }
                }
                val hist = ArrayList<Pair<String, List<String>>>()
                o.optJSONArray("slotHist")?.let { ha ->
                    for (i in 0 until ha.length()) ha.optJSONObject(i)?.let { h -> hist.add(h.str("from") to strings(h.optJSONArray("slots"))) }
                }
                val cm = o.optJSONObject("commission")
                Brand(o.str("id"), o.str("name"), o.str("short"), items(o.optJSONArray("bookSvc")),
                    strings(o.optJSONArray("slots")), days,
                    if (cm == null) Commission() else Commission(cm.optBoolean("enabled", false), cm.optDouble("rate", 0.0),
                        cm.optDouble("legacyRate", 0.0), if (cm.has("cap")) cm.optLong("cap") else null),
                    hist)
            }
            val bookings = bookingsFromJson(j.optJSONArray("bookings") ?: JSONArray())
            Cache(brands, bookings, j.optBoolean("truncated", false))
        } catch (e: Exception) {
            null
        }
    }

    /* 整數就存成整數（800，不是 800.0），跟網頁版存的一樣。 */
    fun num(v: Double): Any = if (v == Math.floor(v) && !v.isInfinite() && Math.abs(v) < 1e15) v.toLong() else v

    /* 新增預約要寫進雲端的內容：跟網頁版存預約的欄位一樣（index.html 的 save({type:'booking',…})）。 */
    fun bookingPayload(id: String, date: String, updatedAt: Long, name: String, time: String, channel: String,
                       plans: List<Item>, planNote: String, deposit: Double): JSONObject {
        val pl = JSONArray()
        plans.forEach { pl.put(JSONObject().put("name", it.name).put("price", num(it.price))) }
        return JSONObject()
            .put("id", id).put("type", "booking").put("date", date).put("updatedAt", updatedAt)
            .put("name", name).put("time", time).put("channel", channel)
            .put("plans", pl).put("planNote", planNote).put("deposit", if (deposit > 0) num(deposit) else 0)
    }

    /* 修改預約：以雲端讀到的那一版為底，只換表單上的欄位；其他欄位（網頁版才有的）原樣留著。
       服務項目沒動就留原本的寫法（價格、舊格式都不變）。 */
    fun mergeEdit(base: JSONObject, fresh: JSONObject, keepPlans: Boolean): JSONObject {
        val out = JSONObject(base.toString())
        for (k in listOf("id", "type", "date", "updatedAt", "name", "time", "channel", "planNote", "deposit")) if (fresh.has(k)) out.put(k, fresh.get(k))
        if (!keepPlans) { out.put("plans", fresh.getJSONArray("plans")); out.remove("plan") }
        return out
    }

    /* 雲端 records（收入、支出）→ 財務頁用的紀錄。刪掉的不算；金額不是數字的不算。 */
    fun finRecs(body: String): List<FinRec> {
        val a = JSONArray(body)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { row ->
            val p = row.optJSONObject("payload") ?: return@mapNotNull null
            if (p.optBoolean("deleted", false)) return@mapNotNull null
            val type = p.str("type")
            if (type != "income" && type != "expense") return@mapNotNull null
            val amount = num(p, "amount") ?: return@mapNotNull null
            FinRec(row.str("brand_id"), type, p.str("date"), amount, num(p, "commissionRate")?.coerceIn(0.0, 1.0))
        }
    }

    /* toJson 存的格式 → Booking（快取、上週紀錄都用）。 */
    fun bookingsFromJson(bk: JSONArray): List<Booking> =
        (0 until bk.length()).mapNotNull { bk.optJSONObject(it) }.map { o ->
            Booking(o.str("brand"), o.str("id"), o.str("type"), o.str("date"), o.str("time"), o.str("name"), o.str("channel"),
                items(o.optJSONArray("plans")), o.str("planNote"), o.optDouble("deposit", 0.0).takeIf { !it.isNaN() } ?: 0.0)
        }
}
