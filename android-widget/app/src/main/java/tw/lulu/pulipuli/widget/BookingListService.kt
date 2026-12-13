package tw.lulu.pulipuli.widget

import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/* 小工具的預約列表可以上下滑（LULU 2026-12-13：拉長之後還有幾筆沒出現 → 改成可以滑動）。
   列表內容跟小工具上方一致：沒選日子＝今天起全部；選了某一天＝只有那天。點一筆打開預約細節小視窗。 */
class BookingListService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = Factory(applicationContext)

    private class Row(val bk: Booking, val head: String, val headColor: Int?, val name: String, val brandColor: Int)

    private class Factory(private val context: Context) : RemoteViewsFactory {
        private var rows: List<Row> = emptyList()
        private var forced: Look.Palette? = null

        override fun onCreate() {}
        override fun onDestroy() {}

        override fun onDataSetChanged() {
            val store = Store(context)
            val cache = Codec.readCache(store.cacheJson)
            forced = when (store.themeMode) {
                Look.MODE_LIGHT -> Look.LIGHT
                Look.MODE_DARK -> Look.DARK
                else -> null
            }
            if (cache == null || !store.loggedIn) { rows = emptyList(); return }
            val today = Fmt.today()
            val selected = WidgetRenderer.selectedDay(store, today)
            val weekMode = selected == null && store.weekOffset != 0
            val colorOf = cache.brands.withIndex().associate { (i, b) -> b.id to Look.brandColor(store, b, i) }
            val shortOf = cache.brands.associate { it.id to it.short }
            rows = WidgetRenderer.listState(store, cache, today).items.map { bk ->
                val head = (if (selected == null || weekMode) Fmt.dayLabel(bk.date, today) + " " else "") +
                    bk.time.ifEmpty { if (selected != null) "沒填時間" else "" }
                val c = colorOf[bk.brand] ?: Look.PINK
                val logo = Logos.round(context, bk.brand)
                Row(bk, head.trim(), if (bk.date == today.toString()) c else null,
                    bk.name.ifBlank { "客人" } + (if (bk.type == "income") "（已結帳）" else "") +
                        (if (logo == null) "  " + (shortOf[bk.brand] ?: "") else ""), c)
            }
        }

        override fun getCount(): Int = rows.size

        override fun getViewAt(position: Int): RemoteViews {
            val rv = RemoteViews(context.packageName, R.layout.widget_row)
            val row = rows.getOrNull(position) ?: return rv
            val logo = Logos.round(context, row.bk.brand)
            if (logo != null) {
                rv.setInt(R.id.row_logo, "setColorFilter", 0)   // 格子會重複用：清掉上一列的染色（審查 #1245）
                rv.setImageViewBitmap(R.id.row_logo, logo)
            } else {
                rv.setImageViewResource(R.id.row_logo, R.drawable.dot)
                rv.setInt(R.id.row_logo, "setColorFilter", row.brandColor)
            }
            // 今天的預約用那家店的顏色標出來：另一個文字元件（格子重複用時，一般的那個不會留著店家色；審查 #1245）
            val hl = row.headColor != null
            rv.setViewVisibility(R.id.row_time, if (hl) android.view.View.GONE else android.view.View.VISIBLE)
            rv.setViewVisibility(R.id.row_time_hl, if (hl) android.view.View.VISIBLE else android.view.View.GONE)
            rv.setTextViewText(if (hl) R.id.row_time_hl else R.id.row_time, row.head)
            if (hl) rv.setTextColor(R.id.row_time_hl, row.headColor!!)
            rv.setTextViewText(R.id.row_name, row.name)
            val f = forced
            if (!hl && f != null) rv.setTextColor(R.id.row_time, f.text)
            if (f != null) rv.setTextColor(R.id.row_name, f.text)
            rv.setOnClickFillInIntent(R.id.row_root, Intent()
                .putExtra(BookingDetailActivity.EXTRA_BRAND, row.bk.brand)
                .putExtra(BookingDetailActivity.EXTRA_ID, row.bk.id))
            return rv
        }

        override fun getLoadingView(): RemoteViews? = null
        override fun getViewTypeCount(): Int = 1
        override fun getItemId(position: Int): Long = rows.getOrNull(position)?.let { (it.bk.brand + "|" + it.bk.id).hashCode().toLong() } ?: position.toLong()
        override fun hasStableIds(): Boolean = true
    }
}
