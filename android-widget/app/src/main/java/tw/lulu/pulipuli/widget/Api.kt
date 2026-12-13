package tw.lulu.pulipuli.widget

import android.content.Context
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import org.json.JSONArray
import org.json.JSONObject

/* 跟雲端資料庫（Supabase）講話。用到的只有：
   登入／換憑證／登出（/auth/v1）、讀 brands、brand_options、records 三張表（唯讀，資料庫的權限規則只讓店家成員讀）、
   my_membership（我是哪家店、能不能改），和唯一的寫入入口 apply_mutation（跟網頁版同一支，新資料 base revision 送 0）。
   密碼只在登入這一次送出，不寫 log、不存。 */
object Api {
    class Response(val code: Int, val body: String)

    private fun call(method: String, path: String, token: String?, json: String?): Response {
        val conn = URL(Config.SUPABASE_URL + path).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = Config.CONNECT_TIMEOUT_MS
            conn.readTimeout = Config.READ_TIMEOUT_MS
            conn.instanceFollowRedirects = false
            conn.useCaches = false
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("apikey", Config.SUPABASE_KEY)
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            if (json != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            return Response(code, body)
        } finally {
            conn.disconnect()
        }
    }

    fun networkMessage(e: Exception): String = when (e) {
        is SocketTimeoutException -> "連線逾時，稍後再試"
        is IOException -> "連不上雲端（看看網路）"
        else -> "發生錯誤"
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /* ---------- 登入 ---------- */

    class Tokens(val access: String, val refresh: String, val expiresAt: Long)

    sealed class AuthResult {
        class Ok(val tokens: Tokens) : AuthResult()
        object Rejected : AuthResult()      // 帳號密碼不對，或長期憑證已失效
        object TooMany : AuthResult()
        class Failed(val message: String) : AuthResult()
    }

    private fun tokenResult(r: Response): AuthResult = when {
        r.code == 200 -> {
            val j = JSONObject(r.body)
            val access = j.optString("access_token"); val refresh = j.optString("refresh_token")
            val expiresIn = j.optLong("expires_in", 3600L)
            if (access.isEmpty() || refresh.isEmpty()) AuthResult.Failed("雲端沒有給登入憑證")
            else AuthResult.Ok(Tokens(access, refresh, System.currentTimeMillis() + expiresIn * 1000L))
        }
        r.code == 400 || r.code == 401 || r.code == 403 -> AuthResult.Rejected
        r.code == 429 -> AuthResult.TooMany
        else -> AuthResult.Failed("雲端回應 ${r.code}")
    }

    fun login(email: String, password: String): AuthResult = try {
        tokenResult(call("POST", "/auth/v1/token?grant_type=password", null,
            JSONObject().put("email", email).put("password", password).toString()))
    } catch (e: org.json.JSONException) {
        AuthResult.Failed("雲端回的資料看不懂")
    } catch (e: Exception) {
        AuthResult.Failed(networkMessage(e))
    }

    fun refresh(refreshToken: String): AuthResult = try {
        tokenResult(call("POST", "/auth/v1/token?grant_type=refresh_token", null,
            JSONObject().put("refresh_token", refreshToken).toString()))
    } catch (e: org.json.JSONException) {
        AuthResult.Failed("雲端回的資料看不懂")
    } catch (e: Exception) {
        AuthResult.Failed(networkMessage(e))
    }

    /* 只登出這支手機（scope=local），不會把網頁版也登出。 */
    fun logout(access: String) {
        try { call("POST", "/auth/v1/logout?scope=local", access, "{}") } catch (e: Exception) { }
    }

    /* ---------- 要登入的呼叫 ---------- */

    sealed class Result {
        class Ok(val body: String) : Result()
        object LoginNeeded : Result()
        object Forbidden : Result()
        /* unknown＝送出去了但不知道雲端有沒有處理（斷線、逾時、雲端 5xx）；false＝確定沒有寫進去。 */
        class Failed(val message: String, val unknown: Boolean = false) : Result()
    }

    /* 帶短期憑證呼叫；雲端說憑證過期（401）就換一次新的再送一次。
       只有換憑證的端點明確拒絕（Session 裡）才清掉登入；這裡第二次 401 只回報失敗，不清登入。 */
    fun authed(context: Context, method: String, path: String, json: String? = null): Result {
        var rejected: String? = null
        for (attempt in 0..1) {
            val token = when (val t = Session.accessToken(context, rejected)) {
                is Session.Token.Ok -> t.value
                is Session.Token.LoginNeeded -> return Result.LoginNeeded
                is Session.Token.Failed -> return Result.Failed(t.message)   // 還沒送出，確定沒寫進去
            }
            val r = try { call(method, path, token, json) } catch (e: Exception) { return Result.Failed(networkMessage(e), unknown = true) }
            when {
                r.code in 200..299 -> return Result.Ok(r.body)
                r.code == 401 && attempt == 0 -> rejected = token
                r.code == 401 -> return Result.Failed("雲端拒絕這次請求（401），請稍後再試；一直這樣就重新登入")
                r.code == 403 -> return Result.Forbidden
                else -> return Result.Failed(errorText(r), unknown = r.code >= 500)
            }
        }
        return Result.Failed("發生錯誤")
    }

    private fun errorText(r: Response): String = try {
        val j = JSONObject(r.body)
        j.optString("message").ifBlank { "雲端回應 ${r.code}" }
    } catch (e: Exception) { "雲端回應 ${r.code}" }

    /* 登入後還沒存憑證之前，用這次拿到的短期憑證直接問「我是哪家店、什麼角色」。 */
    fun membershipWith(access: String): Result = try {
        val r = call("POST", "/rest/v1/rpc/my_membership", access, "{}")
        if (r.code in 200..299) Result.Ok(r.body) else Result.Failed(errorText(r))
    } catch (e: Exception) {
        Result.Failed(networkMessage(e))
    }

    fun brands(context: Context): Result = authed(context, "GET", "/rest/v1/brands?select=id,payload,deleted&order=id")

    /* 只拿小工具用得到的設定：店名、預約服務清單、預約表時段。 */
    fun options(context: Context): Result = authed(context, "GET",
        "/rest/v1/brand_options?select=brand_id,store:payload->store,bookSvc:payload->bookSvc,sched:payload->sched,commission:payload->commission&order=brand_id")

    fun upcoming(context: Context, fromYmd: String): Result = authed(context, "GET",
        "/rest/v1/records?select=brand_id,id,payload&deleted=is.false&type=eq.booking&date=gte.${enc(fromYmd)}" +
            "&order=date,id&limit=${Config.UPCOMING_LIMIT}")

    const val DAY_LIMIT = 500
    const val RANGE_LIMIT = 3000

    /* 一段日子的紀錄（types 例：booking,income 或 income,expense）。上週的七格、財務頁用。 */
    fun range(context: Context, fromYmd: String, toYmd: String, types: String): Result = authed(context, "GET",
        "/rest/v1/records?select=brand_id,id,payload&deleted=is.false&type=in.(${types.split(",").joinToString(",") { enc(it.trim()) }})" +
            "&date=gte.${enc(fromYmd)}&date=lte.${enc(toYmd)}&order=date,id&limit=$RANGE_LIMIT")

    /* 某一天兩家店的預約和收入（新增預約時檢查撞單、跨店用）。 */
    fun day(context: Context, ymd: String): Result = authed(context, "GET",
        "/rest/v1/records?select=brand_id,id,payload&deleted=is.false&type=in.(booking,income)&date=eq.${enc(ymd)}&order=id&limit=$DAY_LIMIT")

    /* 存一筆預約。新增：base 送 0；修改：base 送讀到時的 revision（中間被別人改過，雲端回 conflict，不會蓋掉）。
       mutationId 同一次重送不變：雲端只會寫一次，回傳同一個結果。 */
    fun saveRecord(context: Context, brandId: String, payload: JSONObject, mutationId: String, base: Long): Result {
        val body = JSONObject()
            .put("p_kind", "record").put("p_brand_id", brandId).put("p_id", payload.getString("id"))
            .put("p_payload", payload).put("p_base_revision", base).put("p_mutation_id", mutationId)
        return authed(context, "POST", "/rest/v1/rpc/apply_mutation", body.toString())
    }

    /* 讀一筆紀錄的完整內容和版本（修改預約用；修改時把沒動到的欄位原樣留著）。 */
    fun record(context: Context, brandId: String, id: String): Result = authed(context, "GET",
        "/rest/v1/records?select=brand_id,id,payload,revision,deleted&brand_id=eq.${enc(brandId)}&id=eq.${enc(id)}&limit=1")

    fun parseArray(body: String): JSONArray = JSONArray(body)
}
