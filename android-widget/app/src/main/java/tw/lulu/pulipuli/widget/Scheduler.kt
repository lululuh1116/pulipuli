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
    const val EXTRA_ID = 2215
    const val KEY_FORCE = "force"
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

    /* 有人在用（點小工具、打開 App）時：資料超過 15 分鐘沒更新就馬上更新一次。
       有些手機放著不動時會擋背景上網（恩恩的 realme：13:23 之後背景更新都沒連到雲端，她點小工具那一下就連得上）。
       擋連點（審查 #1252）：剛試過 1 分鐘內不再試；排了 2 分鐘內不重排（重排會把跑到一半的那次砍掉）；
       排了超過 2 分鐘還卡著（例如手機一直壓著不讓跑）就重排，趁有人在用時跑。桌面沒有小工具就不抓。 */
    private const val STALE_MS = 15 * 60_000L
    private const val RETRY_GAP_MS = 60_000L
    const val REQUEST_HOLD_MS = 2 * 60_000L

    fun refreshIfStale(context: Context) {
        val store = Store(context)
        if (System.currentTimeMillis() - store.fetchedAt < STALE_MS) return
        requestRefresh(context, store)
    }

    /* 「更新失敗・點這裡重試」：不管多久沒更新都試，一樣擋連點。回傳有沒有真的排。 */
    fun refreshFromTap(context: Context): Boolean = requestRefresh(context, Store(context))

    private fun requestRefresh(context: Context, store: Store): Boolean {
        if (!store.loggedIn || !WidgetRenderer.hasAnyWidget(context)) return false
        val now = System.currentTimeMillis()
        if (now - store.lastAttemptAt in 0 until RETRY_GAP_MS) return false
        if (now - store.refreshRequestedAt in 0 until REQUEST_HOLD_MS) return false
        store.refreshRequestedAt = now
        refreshSoon(context, force = true)
        return true
    }

    /* 小工具換到過去的週、打開財務頁：到背景讀那些資料（排成一個工作，連點幾下也只跑一個；審查 #1246）。 */
    fun extraSoon(context: Context, force: Boolean = false) {
        val js = scheduler(context) ?: return
        js.schedule(
            JobInfo.Builder(EXTRA_ID, component(context))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setExtras(android.os.PersistableBundle().apply { putInt(KEY_FORCE, if (force) 1 else 0) })
                .build()
        )
    }

    fun cancelIfNoWidgets(context: Context) {
        if (WidgetRenderer.hasAnyWidget(context)) return
        val js = scheduler(context) ?: return
        js.cancel(PERIODIC_ID)
        js.cancel(ONCE_ID)
        js.cancel(EXTRA_ID)
    }
}

class RefreshJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            try {
                if (params.jobId == Scheduler.EXTRA_ID) {
                    // 只讀小工具額外要的資料；有變動（讀到或失敗）才重畫
                    if (Extra.ensure(applicationContext, params.extras.getInt(Scheduler.KEY_FORCE, 0) == 1)) WidgetRenderer.updateAll(applicationContext)
                } else {
                    Refresher.refresh(applicationContext)
                }
            } catch (e: Exception) {
            } finally {
                jobFinished(params, false)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
