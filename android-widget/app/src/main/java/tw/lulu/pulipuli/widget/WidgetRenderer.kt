package tw.lulu.pulipuli.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
    private val ROW = intArrayOf(R.id.bk_row0, R.id.bk_row1, R.id.bk_row2, R.id.bk_row3, R.id.bk_row4, R.id.bk_row5)
    private val ROW_LOGO = intArrayOf(R.id.bk_logo0, R.id.bk_logo1, R.id.bk_logo2, R.id.bk_logo3, R.id.bk_logo4, R.id.bk_logo5)
    private val ROW_TIME = intArrayOf(R.id.bk_time0, R.id.bk_time1, R.id.bk_time2, R.id.bk_time3, R.id.bk_time4, R.id.bk_time5)
    private val ROW_NAME = intArrayOf(R.id.bk_name0, R.id.bk_name1, R.id.bk_name2, R.id.bk_name3, R.id.bk_name4, R.id.bk_name5)
    private val WEEK = arrayOf("一", "二", "三", "四", "五", "六", "日")

    private fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, BookingWidgetProvider::class.java))

    fun hasAnyWidget(context: Context): Boolean = ids(context).isNotEmpty()

    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val store = Store(context)
        val cache = Codec.readCache(store.cacheJson)
        for (id in ids(context)) manager.updateAppWidget(id, views(context, store, cache, manager.getAppWidgetOptions(id)))
    }

    /* 透明度 0～100 → alpha 0～255（透明度 0＝255 不透明）。 */
    private fun alphaOf(transparency: Int): Int = ((100 - transparency.coerceIn(0, 100)) * 255 + 50) / 100

    private fun activity(context: Context, code: Int, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, code, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun web(context: Context) = activity(context, 2, Intent(Intent.ACTION_VIEW, Uri.parse(Config.WEB_URL)))

    private fun openApp(context: Context) = activity(context, 1, Intent(context, MainActivity::class.java))

    /* 能放幾筆：看高度。留白約 15dp、標題 18、七格 52、按鈕 42、說明 18、「還有」16，每筆 24。 */
    private fun rowsFor(options: Bundle?, hasButtons: Boolean): Int {
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
        if (h <= 0) return 4
        return ((h - 15 - 18 - 52 - (if (hasButtons) 42 else 0) - 18 - 16) / 24).coerceIn(0, ROW.size)
    }

    private fun colored(text: String, color: Int): CharSequence =
        SpannableStringBuilder(text).apply { setSpan(ForegroundColorSpan(color), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    private fun views(context: Context, store: Store, cache: Codec.Cache?, options: Bundle?): RemoteViews {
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
        text(R.id.bk_title); sub(R.id.bk_status); sub(R.id.bk_label); sub(R.id.bk_more)
        if (forced != null) rv.setTextColor(R.id.bk_message, forced.warn)

        val loggedIn = store.loggedIn
        rv.setOnClickPendingIntent(R.id.bk_head, if (loggedIn) web(context) else openApp(context))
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
            ROW.forEach { rv.setViewVisibility(it, View.GONE) }
            rv.setViewVisibility(R.id.bk_more, View.GONE)
            rv.setOnClickPendingIntent(R.id.bk_message, openApp(context))
            return rv
        }

        val brands = cache.brands
        val colorOf = brands.withIndex().associate { (i, b) -> b.id to Look.brandColor(store, b, i) }
        val shortOf = brands.associate { it.id to it.short }
        val today = Fmt.today()
        val selected = store.selectedDay?.let { Fmt.parseDate(it) }?.takeIf { !it.isBefore(today) && !it.isAfter(today.plusDays(6)) }?.toString()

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
            val logo = Logos.load(context, b.id)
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
        val max = rowsFor(options, canAdd)
        ROW.forEachIndexed { i, rowId ->
            val bk = list.getOrNull(i)
            if (i >= max || bk == null) { rv.setViewVisibility(rowId, View.GONE); return@forEachIndexed }
            rv.setViewVisibility(rowId, View.VISIBLE)
            val logo = Logos.load(context, bk.brand)
            if (logo != null) {
                rv.setImageViewBitmap(ROW_LOGO[i], logo)
            } else {
                rv.setImageViewResource(ROW_LOGO[i], R.drawable.dot)
                rv.setInt(ROW_LOGO[i], "setColorFilter", colorOf[bk.brand] ?: Look.PINK)
            }
            val head = (if (selected == null) Fmt.dayLabel(bk.date, today) + " " else "") + bk.time.ifEmpty { if (selected == null) "" else "沒填時間" }
            rv.setTextViewText(ROW_TIME[i], head.trim())
            // 今天的預約用那家店的顏色標出來
            if (bk.date == today.toString()) rv.setTextColor(ROW_TIME[i], colorOf[bk.brand] ?: store.accent) else text(ROW_TIME[i])
            rv.setTextViewText(ROW_NAME[i], bk.name.ifBlank { "客人" } + if (logo == null) "  " + (shortOf[bk.brand] ?: "") else "")
            text(ROW_NAME[i])
            val intent = Intent(context, BookingDetailActivity::class.java)
                .putExtra(BookingDetailActivity.EXTRA_BRAND, bk.brand)
                .putExtra(BookingDetailActivity.EXTRA_ID, bk.id)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            rv.setOnClickPendingIntent(rowId, activity(context, 100 + i, intent))
        }
        val more = list.size - minOf(max, list.size)
        rv.setViewVisibility(R.id.bk_more, if (more > 0) View.VISIBLE else View.GONE)
        rv.setTextViewText(R.id.bk_more, if (cache.truncated && selected == null) "還有 $more 筆以上" else "還有 $more 筆")
        rv.setOnClickPendingIntent(R.id.bk_more, web(context))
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
