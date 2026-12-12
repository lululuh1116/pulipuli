package tw.lulu.pulipuli.widget

import android.content.Context

/* 短期憑證快過期就用長期憑證換新的。同一時間只換一次（小工具、背景更新、小視窗可能同時要），
   換到的新長期憑證馬上存起來（雲端每換一次就給一把新的，舊的不能再用）。 */
object Session {
    sealed class Token {
        class Ok(val value: String) : Token()
        object LoginNeeded : Token()
        class Failed(val message: String) : Token()
    }

    val lock = Any()

    /* rejected：剛被雲端拒絕的那把短期憑證。進鎖後發現別的執行緒已經換好新的（跟被拒的不同、還沒過期），就直接用，不再多換一次。 */
    fun accessToken(context: Context, rejected: String? = null): Token = synchronized(lock) {
        val store = Store(context)
        val refresh = store.refreshToken ?: return Token.LoginNeeded
        val access = store.accessToken
        if (access != null && access != rejected && store.accessExpiresAt - 60_000L > System.currentTimeMillis()) return Token.Ok(access)
        return when (val r = Api.refresh(refresh)) {
            is Api.AuthResult.Ok -> {
                store.saveTokens(r.tokens.access, r.tokens.refresh, r.tokens.expiresAt)
                Token.Ok(r.tokens.access)
            }
            is Api.AuthResult.Rejected -> {
                // 換憑證的端點明確拒絕長期憑證：真的失效了（例如網頁版改密碼並登出其他裝置），請她重新登入
                store.clearLogin(Store.STATE_EXPIRED)
                Token.LoginNeeded
            }
            is Api.AuthResult.TooMany -> Token.Failed("太頻繁了，稍後再試")
            is Api.AuthResult.Failed -> Token.Failed(r.message)
        }
    }
}
