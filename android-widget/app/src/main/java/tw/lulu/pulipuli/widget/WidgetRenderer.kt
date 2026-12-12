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
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.view.View
import android.widget.RemoteViews
import java.time.Instant

/* 把存著的資料畫到預約小工具上。不連網路，只讀 Store。 */
object WidgetRenderer {
    private val BTN_IDS = intArrayOf(R.id.bk_btn0, R.id.bk_btn1)
    private val ROW_IDS = intArrayOf(R.id.bk_row0, R.id.bk_row1, R.id.bk_row2, R.id.bk_row3, R.id.bk_row4, R.id.bk_row5)

    private fun ids(context: Context): IntArray =
        AppWidgetManager.getInstance(context).getAppWidgetIds(ComponentName(context, BookingWidgetProvider::class.java))

    fun hasAnyWidget(context: Context): Boolean = ids(context).isNotEmpty()

    fun updateAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context)
        val store = Store(context)
        val cache = Codec.readCache(store.cacheJson)
        for (id in ids(context)) manager.updateAppWidget(id, views(context, store, cache, manager.getAppWidgetOptions(id)))
    }

    /* 透明度 0～100 → ImageView 的 alpha 0～255（透明度 0＝255 不透明）。 */
    private fun alphaOf(transparency: Int): Int = ((100 - transparency.coerceIn(0, 100)) * 255 + 50) / 100

    private fun pending(context: Context, code: Int, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, code, intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    private fun openApp(context: Context) = pending(context, 1, Intent(context, MainActivity::class.java))

    /* 每次能放幾筆：看小工具高度。上下留白約 16dp、標題約 22dp、按鈕約 42dp、「還有」約 18dp、每筆約 24dp。 */
    private fun rowsFor(options: Bundle?): Int {
        val h = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
        if (h <= 0) return 4
        return ((h - 16 - 22 - 42 - 18) / 24).coerceIn(1, ROW_IDS.size)
    }

    private fun views(context: Context, store: Store, cache: Codec.Cache?, options: Bundle?): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.widget_bookings)
        rv.setInt(R.id.widget_bg_img, "setImageAlpha", alphaOf(store.bgTransparency))
        val loggedIn = store.loggedIn
        rv.setOnClickPendingIntent(R.id.bk_head,
            if (loggedIn) pending(context, 2, Intent(Intent.ACTION_VIEW, Uri.parse(Config.WEB_URL))) else openApp(context))

        // 右上角：什麼時候更新的；最近一次更新失敗就講出來
        val fetched = store.fetchedAt
        val status = when {
            fetched <= 0L -> ""
            store.lastError != null && store.lastAttemptAt > fetched -> "更新失敗，顯示 ${Fmt.shortTime(Instant.ofEpochMilli(fetched))} 的資料"
            else -> "更新 ${Fmt.shortTime(Instant.ofEpochMilli(fetched))}"
        }
        rv.setTextViewText(R.id.bk_status, status)

        val message = when {
            !loggedIn && store.loginState == Store.STATE_EXPIRED -> "登入失效，請打開 App 重新登入"
            !loggedIn -> "請打開 App 登入"
            cache == null && store.lastError != null -> "更新失敗：${store.lastError}"
            cache == null -> "讀取中…"
            else -> null
        }

        // 兩顆「+ 預約」：一家店一顆（最多兩家；其他店在小視窗裡可以切換）。
        // 只有能新增的帳號、而且已經抓到店家資料才出現；沒登入、只能看、還沒抓到資料都不顯示（審查 #1229）。
        val brands = cache?.brands ?: emptyList()
        BTN_IDS.forEachIndexed { i, btn ->
            val b = brands.getOrNull(i)
            if (!loggedIn || !store.canWrite || cache == null || b == null) {
                rv.setViewVisibility(btn, View.GONE)
                return@forEachIndexed
            }
            rv.setViewVisibility(btn, View.VISIBLE)
            rv.setTextViewText(btn, "+ ${b.short} 預約")
            val intent = Intent(context, BookingEntryActivity::class.java)
                .putExtra(BookingEntryActivity.EXTRA_BRAND, b.id)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
            rv.setOnClickPendingIntent(btn, pending(context, 10 + i, intent))
        }

        rv.setViewVisibility(R.id.bk_message, if (message != null) View.VISIBLE else View.GONE)
        rv.setTextViewText(R.id.bk_message, message ?: "")
        if (message != null || cache == null) {
            ROW_IDS.forEach { rv.setViewVisibility(it, View.GONE) }
            rv.setViewVisibility(R.id.bk_more, View.GONE)
            rv.setOnClickPendingIntent(R.id.bk_message, openApp(context))
            return rv
        }

        val today = Fmt.today()
        val list = Rules.upcoming(cache.bookings, today)
        val shortOf = brands.associate { it.id to it.short }
        val max = rowsFor(options)
        ROW_IDS.forEachIndexed { i, rowId ->
            val bk = list.getOrNull(i)
            when {
                i >= max -> rv.setViewVisibility(rowId, View.GONE)
                bk == null && i == 0 -> {
                    rv.setViewVisibility(rowId, View.VISIBLE)
                    rv.setTextViewText(rowId, colored(context, "今天起還沒有預約", R.color.widget_sub))
                    rv.setOnClickPendingIntent(rowId, pending(context, 2, Intent(Intent.ACTION_VIEW, Uri.parse(Config.WEB_URL))))
                }
                bk == null -> rv.setViewVisibility(rowId, View.GONE)
                else -> {
                    rv.setViewVisibility(rowId, View.VISIBLE)
                    rv.setTextViewText(rowId, rowText(context, bk, shortOf[bk.brand] ?: "", today))
                    val intent = Intent(context, BookingDetailActivity::class.java)
                        .putExtra(BookingDetailActivity.EXTRA_BRAND, bk.brand)
                        .putExtra(BookingDetailActivity.EXTRA_ID, bk.id)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    rv.setOnClickPendingIntent(rowId, pending(context, 100 + i, intent))
                }
            }
        }
        val more = list.size - minOf(max, list.size)
        rv.setViewVisibility(R.id.bk_more, if (more > 0) View.VISIBLE else View.GONE)
        rv.setTextViewText(R.id.bk_more, if (cache.truncated) "還有 $more 筆以上" else "還有 $more 筆")
        rv.setOnClickPendingIntent(R.id.bk_more, pending(context, 2, Intent(Intent.ACTION_VIEW, Uri.parse(Config.WEB_URL))))
        return rv
    }

    private fun colored(context: Context, text: String, color: Int): CharSequence =
        SpannableStringBuilder(text).apply { setSpan(ForegroundColorSpan(context.getColor(color)), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    /* 一筆：「今天 15:00  布丁狗  PuliPuli」。日期時間粗體、店名淡色。 */
    private fun rowText(context: Context, b: Booking, short: String, today: java.time.LocalDate): CharSequence {
        val s = SpannableStringBuilder()
        val head = Fmt.dayLabel(b.date, today) + (if (b.time.isNotEmpty()) " " + b.time else "")
        s.append(head)
        s.setSpan(StyleSpan(Typeface.BOLD), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(context.getColor(if (b.date == today.toString()) R.color.brand else R.color.widget_text)),
            0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.append("  ").append(b.name.ifBlank { "客人" })
        if (short.isNotEmpty()) {
            val start = s.length
            s.append("  ").append(short)
            s.setSpan(ForegroundColorSpan(context.getColor(R.color.widget_sub)), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }
}
