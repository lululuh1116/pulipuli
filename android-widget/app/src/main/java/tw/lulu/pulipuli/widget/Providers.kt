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
        val step = intent.getIntExtra(WidgetRenderer.EXTRA_STEP, 0)
        when (intent.action) {
            WidgetRenderer.ACTION_SELECT_DAY -> WidgetRenderer.toggleDay(context, intent.getStringExtra(WidgetRenderer.EXTRA_DAY))
            WidgetRenderer.ACTION_WEEK -> WidgetRenderer.changeWeek(context, step)
            WidgetRenderer.ACTION_TAB -> WidgetRenderer.setTab(context, intent.getStringExtra(WidgetRenderer.EXTRA_TAB))
            WidgetRenderer.ACTION_MONTH -> WidgetRenderer.changeMonth(context, step)
            WidgetRenderer.ACTION_COMMISSION -> WidgetRenderer.toggleCommission(context)
            else -> { super.onReceive(context, intent); return }
        }
        // 換到過去的週、打開財務頁：需要的資料到背景讀，讀到了再重畫
        val app = context.applicationContext
        val pending = goAsync()
        Thread {
            try { if (Extra.ensure(app)) WidgetRenderer.updateAll(app) } catch (e: Exception) { } finally { pending.finish() }
        }.start()
        return
    }

    override fun onEnabled(context: Context) {
        Scheduler.ensurePeriodic(context)
    }

    override fun onDisabled(context: Context) {
        Scheduler.cancelIfNoWidgets(context)
    }
}
