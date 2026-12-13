package tw.lulu.pulipuli.widget

import android.content.Context

/* 抓一次新資料（店、預約設定、今天起的預約）、存起來、重畫小工具。背景排程、App 的「立即更新」、新增預約後都走這裡。 */
object Refresher {
    sealed class Outcome {
        object Ok : Outcome()
        object LoginNeeded : Outcome()
        class Failed(val message: String) : Outcome()
    }

    private val lock = Any()

    fun refresh(context: Context): Outcome = synchronized(lock) {
        val store = Store(context)
        val now = System.currentTimeMillis()
        val outcome = if (!store.loggedIn) Outcome.LoginNeeded else fetch(context, store, now)
        if (outcome is Outcome.Failed) store.saveError(outcome.message, now)
        WidgetRenderer.updateAll(context)
        outcome
    }

    private fun fetch(context: Context, store: Store, now: Long): Outcome {
        val today = Fmt.today().toString()
        val bodies = ArrayList<String>()
        for (call in listOf({ Api.brands(context) }, { Api.options(context) }, { Api.upcoming(context, today) })) {
            when (val r = call()) {
                is Api.Result.Ok -> bodies.add(r.body)
                is Api.Result.LoginNeeded -> return Outcome.LoginNeeded
                is Api.Result.Forbidden -> return Outcome.Failed("這個帳號讀不到資料")
                is Api.Result.Failed -> return Outcome.Failed(r.message)
            }
        }
        return try {
            val cache = Codec.buildCache(bodies[0], bodies[1], bodies[2], today).toString()
            // 抓的途中按了登出：不要把客人資料寫回去（登出也在同一把鎖裡清）
            synchronized(Session.lock) {
                if (!store.loggedIn) return Outcome.LoginNeeded
                store.saveCache(cache, now)
            }
            // 店家 LOGO：跟著店家設定一起抓，有變才重存（壞掉的 LOGO 不影響其他資料）
            try { Codec.logosOf(bodies[1]).forEach { (id, url) -> Logos.save(context, store, id, url) } } catch (e: Throwable) { }
            // 正在看過去的週或財務頁：那些資料也一起更新（LULU 2026-12-13 Q55A）
            try { Extra.ensure(context, force = true) } catch (e: Exception) { }
            Outcome.Ok
        } catch (e: Exception) {
            Outcome.Failed("雲端回的資料看不懂")
        }
    }
}
