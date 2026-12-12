package tw.lulu.pulipuli.widget

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context

/* 背景更新（同 ALAYA 小工具）：Android 內建的系統排程，每 30 分鐘左右、有網路時抓一次。
   手機省電時系統可能延後，這是 Android 的規定，App 管不到。沒有小工具在桌面上就取消。 */
object Scheduler {
    private const val PERIODIC_ID = 2213
    private const val ONCE_ID = 2214
    /* 小工具剛被更新過 10 分鐘內，就不再多抓一次。 */
    private const val MIN_GAP_MS = 10 * 60_000L

    private fun scheduler(context: Context) = context.getSystemService(JobScheduler::class.java)
    private fun component(context: Context) = ComponentName(context, RefreshJobService::class.java)

    fun ensurePeriodic(context: Context) {
        val js = scheduler(context) ?: return
        if (js.getPendingJob(PERIODIC_ID) != null) return
        js.schedule(
            JobInfo.Builder(PERIODIC_ID, component(context))
                .setPeriodic(Config.REFRESH_MINUTES * 60_000L, 10 * 60_000L)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
        )
    }

    fun refreshSoon(context: Context, force: Boolean = false) {
        if (!force && System.currentTimeMillis() - Store(context).lastAttemptAt < MIN_GAP_MS) return
        val js = scheduler(context) ?: return
        js.schedule(
            JobInfo.Builder(ONCE_ID, component(context))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
        )
    }

    fun cancelIfNoWidgets(context: Context) {
        if (WidgetRenderer.hasAnyWidget(context)) return
        val js = scheduler(context) ?: return
        js.cancel(PERIODIC_ID)
        js.cancel(ONCE_ID)
    }
}

class RefreshJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            try {
                Refresher.refresh(applicationContext)
            } finally {
                jobFinished(params, false)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
