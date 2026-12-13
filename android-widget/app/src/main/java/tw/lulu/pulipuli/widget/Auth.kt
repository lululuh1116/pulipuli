package tw.lulu.pulipuli.widget

import android.content.Context
import org.json.JSONObject

/* 小工具的登入和登出（App 裡的 PuliPuli 主畫面登入時一起呼叫；LULU 2026-12-13 Q53A：只登入一次）。
   密碼只拿來登入這一次，不存。小工具有自己的一組登入憑證，跟網頁那組分開，換憑證時互不干擾。 */
object Auth {
    /* 成功回傳 null；失敗回傳給人看的原因。會連網路，不能在畫面執行緒呼叫。 */
    fun login(context: Context, email: String, password: String): String? {
        val store = Store(context)
        return when (val result = Api.login(email, password)) {
            is Api.AuthResult.Ok -> {
                // 先用這次拿到的憑證確認是 PuliPuli 的帳號，確認了才存進手機（審查 #1229）
                val m = Api.membershipWith(result.tokens.access)
                val role = if (m is Api.Result.Ok) (try { JSONObject(m.body).optString("role", "") } catch (e: Exception) { "" }) else ""
                if (role == "owner" || role == "viewer") {
                    synchronized(Session.lock) {
                        store.saveTokens(result.tokens.access, result.tokens.refresh, result.tokens.expiresAt)
                        store.saveAccount(email, role)
                    }
                    Scheduler.ensurePeriodic(context.applicationContext)
                    Refresher.refresh(context.applicationContext)
                    null
                } else {
                    Api.logout(result.tokens.access)
                    if (m is Api.Result.Ok) "這個帳號不是 PuliPuli 的店家帳號。" else "登入後確認帳號沒成功，請再試一次。"
                }
            }
            is Api.AuthResult.Rejected -> "email 或密碼不對，請再試一次（忘記密碼請找 LULU）。"
            is Api.AuthResult.TooMany -> "試太多次了，請過幾分鐘再試。"
            is Api.AuthResult.Failed -> "登入沒成功：${result.message}"
        }
    }

    /* 登出：先清掉手機上的登入和客人資料、重畫小工具，再在背景通知雲端（沒網路也照樣登出；審查 #1229）。 */
    fun logout(context: Context) {
        val app = context.applicationContext
        val store = Store(app)
        val access = synchronized(Session.lock) {
            val a = store.accessToken
            store.clearLogin(Store.STATE_LOGGED_OUT)
            Logos.clearAll(app, store)
            a
        }
        WidgetRenderer.updateAll(app)
        if (access != null) Thread { try { Api.logout(access) } catch (e: Exception) { } }.start()
    }
}
