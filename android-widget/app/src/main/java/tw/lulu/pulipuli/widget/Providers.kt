package tw.lulu.pulipuli.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.os.Bundle

/* 預約小工具（LULU 2026-12-13 Q40A）：上面兩家店的「＋預約」，下面今天起的預約。
   系統要求更新時先用手上的資料畫，再排一次背景抓新資料。每次重畫都用當下的日期，過了午夜下一次更新「今天」「明天」就會換。 */
class BookingWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        WidgetRenderer.updateAll(context)
        Scheduler.ensurePeriodic(context)
        Scheduler.refreshSoon(context)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) {
        WidgetRenderer.updateAll(context)   // 拉大縮小後重畫（顯示幾筆跟著高度變）
    }

    /* 點七格的某一天（小工具送來的廣播）。 */
    override fun onReceive(context: Context, intent: android.content.Intent) {
        if (intent.action == WidgetRenderer.ACTION_SELECT_DAY) {
            WidgetRenderer.toggleDay(context, intent.getStringExtra(WidgetRenderer.EXTRA_DAY))
            return
        }
        super.onReceive(context, intent)
    }

    override fun onEnabled(context: Context) {
        Scheduler.ensurePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        Scheduler.cancelIfNoWidgets(context)
    }
}
