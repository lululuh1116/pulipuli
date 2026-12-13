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

/* 把存著的資料畫到預約小工具上（v2，LULU 2026-12-13）。不連網路，只讀 Store 和存好的 LOGO。 */
object WidgetRenderer {
    const val ACTION_SELECT_DAY = "tw.lulu.pulipuli.widget.SELECT_DAY"
    const val EXTRA_DAY = "day"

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

    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val store = Store(context)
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

    /* 小工具上選的那一天（只認今天起七天內的合法日期）。列表服務也用這個。 */
    fun selectedDay(store: Store, today: java.time.LocalDate): String? =
        store.selectedDay?.let { Fmt.parseDate(it) }?.takeIf { !it.isBefore(today) && !it.isAfter(today.plusDays(6)) }?.toString()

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

        // 右下角：打開 PuliPuli 主畫面（網頁版）
        rv.setInt(R.id.bk_home_bg, "setColorFilter", store.accent)
        rv.setInt(R.id.bk_home_icon, "setColorFilter", Look.onColor(store.accent))
        rv.setOnClickPendingIntent(R.id.bk_home, web(context))

        val loggedIn = store.loggedIn
        rv.setOnClickPendingIntent(R.id.bk_head, openApp(context))   // 點「預約」標題：小工具設定
        val fetched = store.fetchedAt
        rv.setTextViewText(R.id.bk_status, when {
            fetched <= 0L -> ""
            store.lastError != null && store.lastAttemptAt > fetched -> "更新失敗，顯示 ${Fmt.shortTime(Instant.ofEpochMilli(fetched))} 的資料"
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
            rv.setOnClickPendingIntent(R.id.bk_message, openApp(context))
            return rv
        }

        val brands = cache.brands
        val colorOf = brands.withIndex().associate { (i, b) -> b.id to Look.brandColor(store, b, i) }
        val today = Fmt.today()
        val selected = selectedDay(store, today)

        // ---- 七格 ----
        rv.setViewVisibility(R.id.wk_strip, View.VISIBLE)
        Rules.week(cache.bookings, brands, today).forEachIndexed { i, day ->
            val ymd = day.date.toString()
            chip(CELL_BG[i])
            rv.setTextViewText(CELL_DAY[i], if (i == 0) "今天" else "${day.date.dayOfMonth} ${WEEK[day.date.dayOfWeek.value - 1]}")
            sub(CELL_DAY[i])
            val dim = day.off || day.total == 0
            val numId = if (dim) CELL_NUMZ[i] else CELL_NUM[i]
            rv.setViewVisibility(CELL_NUM[i], if (dim) View.GONE else View.VISIBLE)
            rv.setViewVisibility(CELL_NUMZ[i], if (dim) View.VISIBLE else View.GONE)
            rv.setTextViewText(numId, if (day.off) "休" else day.total.toString())
            if (dim) sub(numId) else text(numId)
            val dots = SpannableStringBuilder()
            day.counts.forEachIndexed { bi, n ->
                val c = colorOf[brands[bi].id] ?: Look.PINK
                repeat(minOf(n, 3)) { dots.append(colored("●", c)) }
            }
            rv.setTextViewText(CELL_DOT[i], if (dots.isEmpty()) " " else dots)
            val ring = ymd == selected || (selected == null && i == 0)
            rv.setViewVisibility(CELL_RING[i], if (ring) View.VISIBLE else View.GONE)
            rv.setInt(CELL_RING[i], "setColorFilter", if (ymd == selected) store.accent else (store.accent and 0x00FFFFFF) or 0x99000000.toInt())
            val tap = Intent(context, BookingWidgetProvider::class.java).setAction(ACTION_SELECT_DAY).putExtra(EXTRA_DAY, ymd)
            rv.setOnClickPendingIntent(CELL[i], PendingIntent.getBroadcast(context, 200 + i, tap,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }

        // ---- 兩顆「+ 預約」：前面放店家 LOGO；只有能新增的帳號才出現 ----
        val canAdd = store.canWrite && brands.isNotEmpty()
        rv.setViewVisibility(R.id.bk_btns, if (canAdd) View.VISIBLE else View.GONE)
        BTN.forEachIndexed { i, btn ->
            val b = brands.getOrNull(i)
            if (!canAdd || b == null) { rv.setViewVisibility(btn, View.INVISIBLE); return@forEachIndexed }
            rv.setViewVisibility(btn, View.VISIBLE)
            // 按鈕用那家店的顏色（LULU 2026-12-13），字照底色亮度選黑或白
            val bc = colorOf[b.id] ?: store.accent
            rv.setInt(BTN_BG[i], "setColorFilter", bc)
            val logo = Logos.round(context, b.id)
            rv.setViewVisibility(BTN_LOGO[i], if (logo != null) View.VISIBLE else View.GONE)
            if (logo != null) rv.setImageViewBitmap(BTN_LOGO[i], logo)
            rv.setTextViewText(BTN_TEXT[i], "+ ${b.short} 預約")   // 有 LOGO 也寫店名（LULU 2026-12-13）
            rv.setTextColor(BTN_TEXT[i], Look.onColor(bc))
            val intent = Intent(context, BookingEntryActivity::class.java)
                .putExtra(BookingEntryActivity.EXTRA_BRAND, b.id)
                .putExtra(BookingEntryActivity.EXTRA_DATE, selected ?: "")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            rv.setOnClickPendingIntent(btn, activity(context, 10 + i, intent))
        }

        // ---- 預約列表 ----
        val list = Rules.listFor(cache.bookings, today, selected)
        rv.setViewVisibility(R.id.bk_label, View.VISIBLE)
        rv.setTextViewText(R.id.bk_label, when {
            selected == null -> "今天起的預約"
            list.isEmpty() -> "${Fmt.dayLabel(selected, today)} 還沒有預約・再點一次那格回到全部"
            else -> "${Fmt.dayLabel(selected, today)} 的預約・再點一次那格回到全部"
        })
        if (selected == null && list.isEmpty()) rv.setTextViewText(R.id.bk_label, "今天起還沒有預約")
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

    /* 點七格的某一天：選它；已經選了就取消。 */
    fun toggleDay(context: Context, ymd: String?) {
        val store = Store(context)
        // 廣播是對外開放的：只收合法日期，而且要在今天起七天內
        val d = Fmt.parseDate(ymd)?.takeIf { val t = Fmt.today(); !it.isBefore(t) && !it.isAfter(t.plusDays(6)) }?.toString()
        store.selectedDay = if (d == null || d == store.selectedDay) null else d
        updateAll(context)
    }
}
