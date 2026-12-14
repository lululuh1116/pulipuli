package tw.lulu.pulipuli.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.widget.RemoteViews
import java.time.Instant
import java.time.LocalDate

/* 把存著的資料畫到預約小工具上（v2，LULU 2026-12-13）。不連網路，只讀 Store 和存好的 LOGO。 */
object WidgetRenderer {
    const val ACTION_SELECT_DAY = "tw.lulu.pulipuli.widget.SELECT_DAY"
    const val ACTION_WEEK = "tw.lulu.pulipuli.widget.WEEK"          // ‹ › 換週（EXTRA_STEP ±1）
    const val ACTION_TAB = "tw.lulu.pulipuli.widget.TAB"            // 預約／財務（EXTRA_TAB）
    const val ACTION_MONTH = "tw.lulu.pulipuli.widget.MONTH"        // 財務頁換月（EXTRA_STEP ±1）
    const val ACTION_COMMISSION = "tw.lulu.pulipuli.widget.COMMISSION"   // 扣抽成開關
    const val ACTION_RETRY = "tw.lulu.pulipuli.widget.RETRY"        // 讀不到時點一下重試
    const val ACTION_REFRESH = "tw.lulu.pulipuli.widget.REFRESH"    // 「更新失敗」點一下馬上重新更新
    const val EXTRA_DAY = "day"
    const val EXTRA_STEP = "step"
    const val EXTRA_TAB = "tab"

    private val CELL = intArrayOf(R.id.wk_cell0, R.id.wk_cell1, R.id.wk_cell2, R.id.wk_cell3, R.id.wk_cell4, R.id.wk_cell5, R.id.wk_cell6)
    private val CELL_BG = intArrayOf(R.id.wk_bg0, R.id.wk_bg1, R.id.wk_bg2, R.id.wk_bg3, R.id.wk_bg4, R.id.wk_bg5, R.id.wk_bg6)
    private val CELL_RING = intArrayOf(R.id.wk_ring0, R.id.wk_ring1, R.id.wk_ring2, R.id.wk_ring3, R.id.wk_ring4, R.id.wk_ring5, R.id.wk_ring6)
    private val CELL_DAY = intArrayOf(R.id.wk_day0, R.id.wk_day1, R.id.wk_day2, R.id.wk_day3, R.id.wk_day4, R.id.wk_day5, R.id.wk_day6)
    private val CELL_NUM = intArrayOf(R.id.wk_num0, R.id.wk_num1, R.id.wk_num2, R.id.wk_num3, R.id.wk_num4, R.id.wk_num5, R.id.wk_num6)
    // 0 筆和「休」用的灰字版本（跟隨系統時靠 colors.xml 換色，不用程式寫死顏色）
    private val CELL_NUMZ = intArrayOf(R.id.wk_numz0, R.id.wk_numz1, R.id.wk_numz2, R.id.wk_numz3, R.id.wk_numz4, R.id.wk_numz5, R.id.wk_numz6)
    private val CELL_DOT = intArrayOf(R.id.wk_dot0, R.id.wk_dot1, R.id.wk_dot2, R.id.wk_dot3, R.id.wk_dot4, R.id.wk_dot5, R.id.wk_dot6)
    private val BTN = intArrayOf(R.id.bk_btn0, R.id.bk_btn1)
    private val BTN_BG = intArrayOf(R.id.bk_btn_bg0, R.id.bk_btn_bg1)
    private val BTN_LOGO = intArrayOf(R.id.bk_btn_logo0, R.id.bk_btn_logo1)
    private val BTN_TEXT = intArrayOf(R.id.bk_btn_text0, R.id.bk_btn_text1)
    private val WEEK = arrayOf("一", "二", "三", "四", "五", "六", "日")

    private fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, BookingWidgetProvider::class.java))

    fun hasAnyWidget(context: Context): Boolean = ids(context).isNotEmpty()

    /* 每次都整份重畫。LOGO 一律用小張的（Logos.small），每次傳給桌面的資料少，換週時上面七格才跟得上下面清單
       （恩恩 2026-12-14 影片；審查 #1252：不用部分更新，避免各家桌面殘留舊畫面）。 */
    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val store = Store(context)
        store.resetViewIfNewDay(Fmt.today().toString())
        val cache = Codec.readCache(store.cacheJson)
        val all = ids(context)
        for (id in all) manager.updateAppWidget(id, views(context, store, cache, id))
        manager.notifyAppWidgetViewDataChanged(all, R.id.bk_list)   // 列表跟著重讀
    }

    /* 透明度 0～100 → alpha 0～255（透明度 0＝255 不透明）。 */
    private fun alphaOf(transparency: Int): Int = ((100 - transparency.coerceIn(0, 100)) * 255 + 50) / 100

    private fun activity(context: Context, code: Int, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, code, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    /* PuliPuli 主畫面（App 裡的網頁版；LULU 2026-12-13 Q51A）。 */
    private fun web(context: Context) = activity(context, 2, Intent(context, WebActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))

    /* 主畫面設定的「桌面小工具」分頁（登入、外觀、顏色；LULU 2026-12-13 Q53A）。 */
    private fun openApp(context: Context) = activity(context, 1, Intent(context, WebActivity::class.java)
        .putExtra(WebActivity.EXTRA_TAB, "widget")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))

    private fun colored(text: String, color: Int): CharSequence =
        SpannableStringBuilder(text).apply { setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /* 小工具上選的那一天（只認目前顯示那一週裡的合法日期）。列表服務也用這個。 */
    fun selectedDay(store: Store, today: LocalDate): String? {
        val start = Extra.weekStart(today, store.weekOffset)
        return store.selectedDay?.let { Fmt.parseDate(it) }?.takeIf { !it.isBefore(start) && !it.isAfter(start.plusDays(6)) }?.toString()
    }

    /* 下面那塊預約列表要列什麼（列表服務和標題共用）。past：這週過去那幾天的紀錄（還沒讀到是 null）。 */
    class ListState(val label: String, val items: List<Booking>)

    fun listState(store: Store, cache: Codec.Cache, today: LocalDate): ListState {
        val offset = store.weekOffset
        val start = Extra.weekStart(today, offset)
        val end = start.plusDays(6)
        val sel = selectedDay(store, today)
        val past = if (start.isBefore(today)) Extra.pastWeek(store, start) else null
        val failed = start.isBefore(today) && past == null && store.extraFailed(Extra.weekKey(start))
        val loading = start.isBefore(today) && past == null && !failed
        val up = Rules.upcoming(cache.bookings, today)
        // 未來的週超過手上讀到的範圍（預約太多被截斷）：提醒一下，不要讓人以為那週是空的
        val beyond = cache.truncated && up.isNotEmpty() && start.toString() > up.last().date
        if (sel != null) {
            val d = LocalDate.parse(sel)
            val items = if (d.isBefore(today)) (past?.let { Rules.pastDay(it, sel) } ?: emptyList()) else up.filter { it.date == sel }
            val what = if (d.isBefore(today)) "紀錄" else "預約"
            val label = when {
                d.isBefore(today) && failed -> "${Fmt.dayLabel(sel, today)} 讀不到，點這裡重試"
                d.isBefore(today) && loading -> "${Fmt.dayLabel(sel, today)} 讀取中…"
                items.isEmpty() -> "${Fmt.dayLabel(sel, today)} 沒有$what・再點一次那格回到全部"
                else -> "${Fmt.dayLabel(sel, today)} 的$what・再點一次那格回到全部"
            }
            return ListState(label, items)
        }
        if (offset == 0) return ListState(if (up.isEmpty()) "今天起還沒有預約" else "今天起的預約", up)
        val s = start.toString(); val e = end.toString()
        // 之後的週：從那週起往後全部列出來，跟「今天起的預約」一樣，不會一換週就變少（恩恩 2026-12-14，LULU Q63A）
        if (!start.isBefore(today)) {
            val from = "${start.monthValue}/${start.dayOfMonth}"
            val items = up.filter { it.date >= s }
            return ListState(when {
                beyond -> "$from 起的預約可能沒列全，請看網頁版"
                items.isEmpty() -> "$from 起還沒有預約"
                else -> "$from 起的預約"
            }, items)
        }
        val pastItems = (past ?: emptyList()).filter { it.date in s..e && (it.type == "booking" || it.type == "income") }
            .sortedWith(compareBy({ it.date }, { Rules.toMin(it.time) ?: 24 * 60 }, { it.name }))
        val items = pastItems + up.filter { it.date in s..e }
        val range = "${start.monthValue}/${start.dayOfMonth}–${end.monthValue}/${end.dayOfMonth}"
        val what = if (start.isBefore(today)) "紀錄" else "預約"
        return ListState(when {
            failed -> "$range 讀不到，點這裡重試"
            loading -> "$range 讀取中…"
            beyond -> "$range 的預約可能沒列全，請看網頁版"
            items.isEmpty() -> "$range 沒有$what"
            else -> "$range 的$what"
        }, items)
    }

    private fun broadcast(context: Context, code: Int, intent: Intent): PendingIntent =
        PendingIntent.getBroadcast(context, code, intent.setClass(context, BookingWidgetProvider::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun views(context: Context, store: Store, cache: Codec.Cache?, widgetId: Int): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_bookings)
        // 強制淺色／深色：自己上色；跟隨系統：用 colors.xml（系統切換時桌面會自動換）
        val forced: Look.Palette? = when (store.themeMode) {
            Look.MODE_LIGHT -> Look.LIGHT
            Look.MODE_DARK -> Look.DARK
            else -> null
        }
        val pal = forced ?: if (Look.isNight(context, Look.MODE_SYSTEM)) Look.DARK else Look.LIGHT
        fun text(id: Int) { if (forced != null) rv.setTextColor(id, forced.text) }
        fun sub(id: Int) { if (forced != null) rv.setTextColor(id, forced.sub) }
        fun chip(id: Int) { if (forced != null) rv.setInt(id, "setColorFilter", forced.chip) }
        if (forced != null) rv.setInt(R.id.widget_bg_img, "setColorFilter", forced.bg)
        rv.setInt(R.id.widget_bg_img, "setImageAlpha", alphaOf(store.bgTransparency))
        text(R.id.bk_title); sub(R.id.bk_status); sub(R.id.bk_label)
        if (forced != null) rv.setTextColor(R.id.bk_message, forced.warn)

        // 「預約｜財務」那排最右邊：打開 PuliPuli 主畫面
        rv.setInt(R.id.bk_home_bg, "setColorFilter", store.accent)
        rv.setInt(R.id.bk_home_icon, "setColorFilter", Look.onColor(store.accent))
        rv.setOnClickPendingIntent(R.id.bk_home, web(context))

        val loggedIn = store.loggedIn
        val fetched = store.fetchedAt
        val stale = store.lastError != null && store.lastAttemptAt > fetched
        val retrying = stale && store.refreshRequestedAt > store.lastAttemptAt &&   // 排了、還沒有結果
            System.currentTimeMillis() - store.refreshRequestedAt in 0 until Scheduler.REQUEST_HOLD_MS
        // 最上面那行一樣是開小工具設定；「更新失敗」那幾個字點了是馬上重新更新（恩恩 2026-12-14；審查 #1252）
        rv.setOnClickPendingIntent(R.id.bk_head, openApp(context))
        if (fetched > 0L && stale) rv.setOnClickPendingIntent(R.id.bk_status, broadcast(context, 250, Intent(ACTION_REFRESH)))
        rv.setTextViewText(R.id.bk_status, when {
            fetched <= 0L -> ""
            retrying -> "更新中…（目前是 ${Fmt.shortTime(Instant.ofEpochMilli(fetched))} 的資料）"
            stale -> "更新失敗（${Fmt.shortTime(Instant.ofEpochMilli(fetched))} 的資料）・點這裡重試"
            else -> "更新 ${Fmt.shortTime(Instant.ofEpochMilli(fetched))}"
        })

        val message = when {
            !loggedIn && store.loginState == Store.STATE_EXPIRED -> "登入失效，請打開 App 重新登入"
            !loggedIn -> "請打開 App 登入"
            cache == null && store.lastError != null -> "更新失敗：${store.lastError}"
            cache == null -> "讀取中…"
            else -> null
        }
        rv.setViewVisibility(R.id.bk_message, if (message != null) View.VISIBLE else View.GONE)
        rv.setTextViewText(R.id.bk_message, message ?: "")
        if (message != null || cache == null) {
            rv.setViewVisibility(R.id.wk_strip, View.GONE)
            rv.setViewVisibility(R.id.bk_btns, View.GONE)
            rv.setViewVisibility(R.id.bk_label, View.GONE)
            rv.setViewVisibility(R.id.bk_list, View.GONE)
            rv.setViewVisibility(R.id.bk_tabs, View.GONE)
            rv.setViewVisibility(R.id.fin_box, View.GONE)
            rv.setOnClickPendingIntent(R.id.bk_message, openApp(context))
            return rv
        }

        val brands = cache.brands
        val colorOf = brands.withIndex().associate { (i, b) -> b.id to Look.brandColor(store, b, i) }
        val today = Fmt.today()
        val selected = selectedDay(store, today)

        // ---- 七格（‹ › 換週；LULU 2026-12-13 Q55A） ----
        val weekStart = Extra.weekStart(today, store.weekOffset)
        val past = if (weekStart.isBefore(today)) Extra.pastWeek(store, weekStart) else null
        rv.setViewVisibility(R.id.wk_strip, View.VISIBLE)
        sub(R.id.wk_prev); sub(R.id.wk_next)
        rv.setOnClickPendingIntent(R.id.wk_prev, broadcast(context, 210, Intent(ACTION_WEEK).putExtra(EXTRA_STEP, -1)))
        rv.setOnClickPendingIntent(R.id.wk_next, broadcast(context, 211, Intent(ACTION_WEEK).putExtra(EXTRA_STEP, 1)))
        Rules.weekFrom(weekStart, cache.bookings, past, brands, today).forEachIndexed { i, day ->
            val ymd = day.date.toString()
            chip(CELL_BG[i])
            rv.setTextViewText(CELL_DAY[i], if (day.date == today) "今天" else "${day.date.dayOfMonth} ${WEEK[day.date.dayOfWeek.value - 1]}")
            sub(CELL_DAY[i])
            val dim = day.off || day.total == 0
            val numId = if (dim) CELL_NUMZ[i] else CELL_NUM[i]
            rv.setViewVisibility(CELL_NUM[i], if (dim) View.GONE else View.VISIBLE)
            rv.setViewVisibility(CELL_NUMZ[i], if (dim) View.VISIBLE else View.GONE)
            rv.setTextViewText(numId, when { day.counts == null -> "…"; day.off -> "休"; else -> day.total.toString() })
            if (dim) sub(numId) else text(numId)
            val dots = SpannableStringBuilder()
            day.counts?.forEachIndexed { bi, n ->
                val c = colorOf[brands[bi].id] ?: Look.PINK
                repeat(minOf(n, 3)) { dots.append(colored("●", c)) }
            }
            rv.setTextViewText(CELL_DOT[i], if (dots.isEmpty()) " " else dots)
            val ring = ymd == selected || (selected == null && day.date == today)
            rv.setViewVisibility(CELL_RING[i], if (ring) View.VISIBLE else View.GONE)
            rv.setInt(CELL_RING[i], "setColorFilter", if (ymd == selected) store.accent else (store.accent and 0x00FFFFFF) or 0x99000000.toInt())
            rv.setOnClickPendingIntent(CELL[i], broadcast(context, 200 + i, Intent(ACTION_SELECT_DAY).putExtra(EXTRA_DAY, ymd)))
        }

        // ---- 兩顆「+ 預約」：前面放店家 LOGO；只有能新增的帳號才出現 ----
        val canAdd = store.canWrite && brands.isNotEmpty()
        rv.setViewVisibility(R.id.bk_btns, if (canAdd) View.VISIBLE else View.GONE)
        val btnBrands = brands.reversed()   // LULU 2026-12-13：OUO 和 PuliPuli 按鈕互換位置（OUO 在左）
        BTN.forEachIndexed { i, btn ->
            val b = btnBrands.getOrNull(i)
            if (!canAdd || b == null) { rv.setViewVisibility(btn, View.INVISIBLE); return@forEachIndexed }
            rv.setViewVisibility(btn, View.VISIBLE)
            // 按鈕用那家店的顏色（LULU 2026-12-13），字照底色亮度選黑或白
            val bc = colorOf[b.id] ?: store.accent
            rv.setInt(BTN_BG[i], "setColorFilter", bc)
            val logo = Logos.small(context, b.id)
            rv.setViewVisibility(BTN_LOGO[i], if (logo != null) View.VISIBLE else View.GONE)
            if (logo != null) rv.setImageViewBitmap(BTN_LOGO[i], logo)
            rv.setTextViewText(BTN_TEXT[i], "+ ${b.short} 預約")   // 有 LOGO 也寫店名（LULU 2026-12-13）
            rv.setTextColor(BTN_TEXT[i], Look.onColor(bc))
            val intent = Intent(context, BookingEntryActivity::class.java)
                .putExtra(BookingEntryActivity.EXTRA_BRAND, b.id)
                .putExtra(BookingEntryActivity.EXTRA_DATE, selected?.takeIf { it >= today.toString() } ?: "")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            rv.setOnClickPendingIntent(btn, activity(context, 10 + i, intent))
        }

        // ---- 預約／財務（點一下切換；LULU 2026-12-13 Q55A） ----
        val finance = store.widgetTab == Store.TAB_FINANCE
        rv.setViewVisibility(R.id.bk_tabs, View.VISIBLE)
        listOf(Triple(R.id.tab_bk, Store.TAB_BOOKING, 220), Triple(R.id.tab_fin, Store.TAB_FINANCE, 221)).forEach { (id, tab, code) ->
            rv.setOnClickPendingIntent(id, broadcast(context, code, Intent(ACTION_TAB).putExtra(EXTRA_TAB, tab)))
        }
        rv.setInt(R.id.tab_bk_bg, "setColorFilter", if (!finance) store.accent else pal.chip)
        rv.setInt(R.id.tab_fin_bg, "setColorFilter", if (finance) store.accent else pal.chip)
        rv.setTextColor(R.id.tab_bk_text, if (!finance) Look.onColor(store.accent) else pal.sub)
        rv.setTextColor(R.id.tab_fin_text, if (finance) Look.onColor(store.accent) else pal.sub)
        rv.setViewVisibility(R.id.fin_box, if (finance) View.VISIBLE else View.GONE)
        if (finance) {
            renderFinance(context, rv, store, brands, colorOf, today, pal, forced)
            rv.setViewVisibility(R.id.bk_label, View.GONE)
            rv.setViewVisibility(R.id.bk_list, View.GONE)
            return rv
        }
        val ls = listState(store, cache, today)
        val list = ls.items
        rv.setViewVisibility(R.id.bk_label, View.VISIBLE)
        rv.setTextViewText(R.id.bk_label, ls.label)
        rv.setOnClickPendingIntent(R.id.bk_label, broadcast(context, 240, Intent(ACTION_RETRY)))
        // 列表交給 BookingListService（可以上下滑）
        rv.setViewVisibility(R.id.bk_list, if (list.isEmpty()) View.GONE else View.VISIBLE)
        val svc = Intent(context, BookingListService::class.java).putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
        svc.data = Uri.parse(svc.toUri(Intent.URI_INTENT_SCHEME))   // 每個小工具一個，不會共用到別的
        rv.setRemoteAdapter(R.id.bk_list, svc)
        val tpl = Intent(context, BookingDetailActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        rv.setPendingIntentTemplate(R.id.bk_list, PendingIntent.getActivity(context, 100, tpl,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)))
        return rv
    }

    private val FIN_ROW = intArrayOf(R.id.fin_row0, R.id.fin_row1)
    private val FIN_LOGO = intArrayOf(R.id.fin_logo0, R.id.fin_logo1)
    private val FIN_NAME = intArrayOf(R.id.fin_name0, R.id.fin_name1)
    private val FIN_IN = intArrayOf(R.id.fin_in0, R.id.fin_in1)
    private val FIN_EX = intArrayOf(R.id.fin_ex0, R.id.fin_ex1)
    private val FIN_CNT = intArrayOf(R.id.fin_cnt0, R.id.fin_cnt1)

    /* 財務頁：兩家店某個月的收入、支出、來客數；扣抽成預設開（LULU 2026-12-13）。抽成算法跟網頁版報表一樣。 */
    private fun renderFinance(context: Context, rv: RemoteViews, store: Store, brands: List<Brand>, colorOf: Map<String, Int>,
                              today: LocalDate, pal: Look.Palette, forced: Look.Palette?) {
        fun text(id: Int) { if (forced != null) rv.setTextColor(id, forced.text) }
        fun sub(id: Int) { if (forced != null) rv.setTextColor(id, forced.sub) }
        val ym = Extra.month(today, store.financeMonthOffset)
        rv.setTextViewText(R.id.fin_month, "${ym.year} 年 ${ym.monthValue} 月")
        text(R.id.fin_month); sub(R.id.fin_prev); sub(R.id.fin_next)
        listOf(R.id.fin_h0, R.id.fin_h1, R.id.fin_h2, R.id.fin_h3, R.id.fin_note).forEach { sub(it) }
        rv.setOnClickPendingIntent(R.id.fin_prev, broadcast(context, 230, Intent(ACTION_MONTH).putExtra(EXTRA_STEP, -1)))
        rv.setOnClickPendingIntent(R.id.fin_next, broadcast(context, 231, Intent(ACTION_MONTH).putExtra(EXTRA_STEP, 1)))
        val data = Extra.monthData(store, ym)
        val on = store.commissionOn
        // 有抽成的店才需要開關（例：OUO 扣抽成）
        val cmBrands = brands.filter { it.commission.enabled || (data?.sums?.get(it.id)?.commission ?: 0L) > 0L }
        rv.setViewVisibility(R.id.fin_cm, if (cmBrands.isEmpty()) View.GONE else View.VISIBLE)
        rv.setTextViewText(R.id.fin_cm_label, cmBrands.joinToString("、") { it.short } + " 扣抽成")
        text(R.id.fin_cm_label)
        rv.setInt(R.id.fin_cm_bg, "setColorFilter", if (on) store.accent else pal.chip)
        rv.setTextViewText(R.id.fin_cm_text, if (on) "開" else "關")
        rv.setTextColor(R.id.fin_cm_text, if (on) Look.onColor(store.accent) else pal.sub)
        rv.setOnClickPendingIntent(R.id.fin_cm_btn, broadcast(context, 232, Intent(ACTION_COMMISSION)))
        // 合計算全部的店（畫面最多列兩家；審查 #1246）
        var tIn = 0.0; var tEx = 0.0; var tCnt = 0
        brands.forEach { b -> data?.sums?.get(b.id)?.let { s -> tIn += if (on) s.net else s.gross; tEx += s.expense; tCnt += s.count } }
        FIN_ROW.forEachIndexed { i, rowId ->
            val b = brands.getOrNull(i)
            if (b == null) { rv.setViewVisibility(rowId, View.GONE); return@forEachIndexed }
            rv.setViewVisibility(rowId, View.VISIBLE)
            val logo = Logos.small(context, b.id)
            if (logo != null) { rv.setInt(FIN_LOGO[i], "setColorFilter", 0); rv.setImageViewBitmap(FIN_LOGO[i], logo) }
            else { rv.setImageViewResource(FIN_LOGO[i], R.drawable.dot); rv.setInt(FIN_LOGO[i], "setColorFilter", colorOf[b.id] ?: Look.PINK) }
            rv.setTextViewText(FIN_NAME[i], b.short)
            val s = data?.sums?.get(b.id)
            if (s == null) {
                listOf(FIN_IN[i], FIN_EX[i], FIN_CNT[i]).forEach { rv.setTextViewText(it, "…") }
            } else {
                val inc = if (on) s.net else s.gross
                val inText = SpannableStringBuilder(Fmt.moneyK(inc))
                if (on && s.commission > 0) {
                    val extra = "\n已扣抽成 " + Fmt.moneyK(s.commission.toDouble())
                    val st = inText.length
                    inText.append(extra)
                    inText.setSpan(android.text.style.RelativeSizeSpan(0.75f), st, inText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    inText.setSpan(ForegroundColorSpan(pal.sub), st, inText.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                rv.setTextViewText(FIN_IN[i], inText)
                rv.setTextViewText(FIN_EX[i], Fmt.moneyK(s.expense))
                rv.setTextViewText(FIN_CNT[i], "${s.count} 人")
            }
            listOf(FIN_NAME[i], FIN_IN[i], FIN_EX[i], FIN_CNT[i]).forEach { text(it) }
        }
        rv.setTextViewText(R.id.fin_namet, "合計")
        rv.setTextViewText(R.id.fin_int, if (data == null) "…" else Fmt.moneyK(tIn))
        rv.setTextViewText(R.id.fin_ext, if (data == null) "…" else Fmt.moneyK(tEx))
        rv.setTextViewText(R.id.fin_cntt, if (data == null) "…" else "$tCnt 人")
        listOf(R.id.fin_namet, R.id.fin_int, R.id.fin_ext, R.id.fin_cntt).forEach { text(it) }
        val note = when {
            data == null && store.extraFailed(Extra.monthKey(ym)) -> "讀不到（沒有網路？），點這裡重試"
            data == null -> "讀取中…"
            data.truncated -> "這個月的紀錄太多，數字可能不完整，請以網頁版報表為準。"
            else -> null
        }
        rv.setViewVisibility(R.id.fin_note, if (note == null) View.GONE else View.VISIBLE)
        rv.setTextViewText(R.id.fin_note, note ?: "")
        rv.setOnClickPendingIntent(R.id.fin_note, broadcast(context, 241, Intent(ACTION_RETRY)))
    }

    /* 點七格的某一天：選它；已經選了就取消。 */
    fun toggleDay(context: Context, ymd: String?) {
        val store = Store(context)
        // 廣播是對外開放的：只收合法日期，而且要在目前顯示的那一週裡
        val start = Extra.weekStart(Fmt.today(), store.weekOffset)
        val d = Fmt.parseDate(ymd)?.takeIf { !it.isBefore(start) && !it.isAfter(start.plusDays(6)) }?.toString()
        store.selectedDay = if (d == null || d == store.selectedDay) null else d
        store.widgetTab = Store.TAB_BOOKING   // 在財務頁點某一天：回到預約，才看得到那天（審查 #1246）
        updateAll(context)
    }

    /* ‹ › 換週、預約／財務、財務換月、扣抽成。改完先用手上的資料畫，需要的資料再到背景讀。 */
    fun changeWeek(context: Context, step: Int) {
        val store = Store(context)
        store.weekOffset = store.weekOffset + step.coerceIn(-1, 1)
        store.selectedDay = null
        updateAll(context)
    }

    fun setTab(context: Context, tab: String?) {
        Store(context).widgetTab = if (tab == Store.TAB_FINANCE) Store.TAB_FINANCE else Store.TAB_BOOKING
        updateAll(context)
    }

    fun changeMonth(context: Context, step: Int) {
        val store = Store(context)
        store.financeMonthOffset = store.financeMonthOffset + step.coerceIn(-1, 1)
        updateAll(context)
    }

    fun toggleCommission(context: Context) {
        val store = Store(context)
        store.commissionOn = !store.commissionOn
        updateAll(context)
    }
}
