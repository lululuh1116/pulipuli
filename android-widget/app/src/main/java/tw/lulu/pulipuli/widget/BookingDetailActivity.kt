package tw.lulu.pulipuli.widget

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/* 預約細節小視窗（LULU 2026-12-13 Q40A）：在小工具點一筆預約跳出來。內容是小工具上一次更新時抓到的。
   「修改」直接打開修改小視窗（LULU 2026-12-13：要能改，不要進網頁版）；結帳還是在網頁版做。
   「刪除」（恩恩 2026-12-15，LULU Q65A）：先跳確認；跟網頁版垃圾桶一樣只是標記「已刪除」，雲端資料還在，救得回來。
   讀最新版本再送（中間被別人改過就不刪）；同一次重送用同一個編號，雲端只會處理一次。 */
class BookingDetailActivity : Activity() {
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float) = (v * d).toInt()
    private var cache: Codec.Cache? = null
    private var past = false
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var msg: TextView? = null
    private var buttonsRow: LinearLayout? = null
    private var delBtn: TextView? = null
    private var deleting = false
    private var delPending: Pair<String, JSONObject>? = null   // 結果不明時留著：同一個編號、同一份內容再送一次
    private var delBase = 0L
    private var delBrand = ""
    private var confirmDlg: AlertDialog? = null

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Store(this)
        val cache = Codec.readCache(store.cacheJson)
        val brandId = intent.getStringExtra(EXTRA_BRAND) ?: ""
        val id = intent.getStringExtra(EXTRA_ID) ?: ""
        // 過去的週（已結帳或沒結帳的預約）也看得到內容；過去的只看不改
        val bk = cache?.bookings?.firstOrNull { it.brand == brandId && it.id == id } ?: Extra.findPast(store, brandId, id)
        // 已結帳、今天以前的、或手上沒有這筆最新資料：只看不改（審查 #1246）
        this.past = bk == null || bk.type != "booking" || bk.date < Fmt.today().toString() ||
            cache?.bookings?.none { it.brand == brandId && it.id == id } != false
        val brand = cache?.brands?.firstOrNull { it.id == brandId }
        // 款式細節很長時整個小視窗可以捲（審查 #1229）
        this.cache = cache
        setContentView(android.widget.ScrollView(this).apply { addView(build(bk, brand)) })
    }

    private fun bg(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius * d }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun build(bk: Booking?, brand: Brand?): LinearLayout {
        val c = { id: Int -> getColor(id) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = bg(c(R.color.widget_bg), 16f)
            setPadding(dp(18f), dp(16f), dp(18f), dp(14f))
            layoutParams = ViewGroup.LayoutParams(dp(312f), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        if (bk == null) {
            root.addView(text("這筆預約已經不在接下來的預約裡（可能剛結帳、改期或刪除）。", 14f, c(R.color.widget_text)))
        } else {
            root.addView(text(bk.name.ifBlank { "客人" }, 18f, c(R.color.widget_text), bold = true))
            val date = Fmt.parseDate(bk.date)?.let { Fmt.md(it) } ?: bk.date
            val lines = listOf(
                "店" to (brand?.short ?: ""),
                "狀態" to (if (bk.type == "income") "已結帳" else ""),
                "時間" to (date + if (bk.time.isNotEmpty()) " " + bk.time else "（沒填時間）"),
                "管道" to bk.channel,
                "項目" to Rules.plansText(bk.plans),
                "款式細節" to bk.planNote,
                "訂金" to (if (bk.deposit > 0) Fmt.money(bk.deposit) else ""),
            ).filter { it.second.isNotBlank() }
            lines.forEach { (k, v) ->
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0) }
                row.addView(text(k, 13f, c(R.color.widget_sub)), LinearLayout.LayoutParams(dp(72f), ViewGroup.LayoutParams.WRAP_CONTENT))
                row.addView(text(v, 14f, c(R.color.widget_text)), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                root.addView(row)
            }
        }
        msg = text("", 13f, c(R.color.widget_sub)).apply { visibility = android.view.View.GONE; setPadding(0, dp(12f), 0, 0) }
        root.addView(msg)
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(16f), 0, 0) }
        buttonsRow = buttons
        val store = Store(this)
        val color = brand?.let { b -> val i = cache?.brands?.indexOf(b) ?: 0; Look.brandColor(store, b, maxOf(0, i)) } ?: store.accent
        if (bk != null && store.canWrite && !past) {
            buttons.addView(text("修改", 14f, Look.onColor(color), bold = true).apply {
                gravity = Gravity.CENTER
                background = bg(color, 21f)
                setOnClickListener {
                    startActivity(Intent(this@BookingDetailActivity, BookingEntryActivity::class.java)
                        .putExtra(BookingEntryActivity.EXTRA_BRAND, bk.brand)
                        .putExtra(BookingEntryActivity.EXTRA_EDIT_ID, bk.id)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    finish()
                }
            }, LinearLayout.LayoutParams(0, dp(42f), 1f))
            delBtn = text("刪除", 14f, DEL_RED, bold = true).apply {
                gravity = Gravity.CENTER
                background = bg(c(R.color.chip_off), 21f)
                minWidth = dp(72f); setPadding(dp(14f), 0, dp(14f), 0); maxLines = 1
                setOnClickListener { if (!deleting) { if (delPending != null) sendDelete() else confirmDelete(bk, brand) } }
            }
            buttons.addView(delBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42f)).apply { marginStart = dp(8f) })
        }
        buttons.addView(text("關閉", 14f, c(R.color.widget_text)).apply {
            gravity = Gravity.CENTER
            background = bg(c(R.color.chip_off), 21f)
            setOnClickListener { finish() }
        }, if (buttons.childCount > 0) LinearLayout.LayoutParams(dp(80f), dp(42f)).apply { marginStart = dp(8f) }
           else LinearLayout.LayoutParams(0, dp(42f), 1f))
        root.addView(buttons)
        return root
    }

    /* ---------- 刪除 ---------- */

    private fun say(s: String?) {
        msg?.apply { text = s ?: ""; visibility = if (s.isNullOrEmpty()) android.view.View.GONE else android.view.View.VISIBLE }
    }

    private fun busy(on: Boolean) {
        deleting = on
        buttonsRow?.let { row -> for (i in 0 until row.childCount) row.getChildAt(i).apply { isEnabled = !on; alpha = if (on) 0.5f else 1f } }
    }

    private fun label(bk: Booking, brand: Brand?): String {
        val md = Fmt.parseDate(bk.date)?.let { Fmt.md(it) } ?: bk.date
        val shop = brand?.short?.takeIf { it.isNotBlank() }?.let { "$it　" } ?: ""
        return "$shop$md${if (bk.time.isNotEmpty()) " " + bk.time else ""}　${bk.name.ifBlank { "客人" }}"
    }

    private fun gone() = isFinishing || isDestroyed

    private fun confirmDelete(bk: Booking, brand: Brand?) {
        if (gone() || deleting || confirmDlg?.isShowing == true) return   // 連點不會疊兩個確認視窗（審查 #1269）
        val dlg = AlertDialog.Builder(this)
            .setTitle("刪除這筆預約？")
            .setMessage(label(bk, brand) + "\n刪除後，小工具和網頁都不會再顯示這筆。")
            .setNegativeButton("取消", null)
            .setPositiveButton("刪除") { _, _ -> startDelete(bk, brand) }
            .create()
        dlg.setOnShowListener { dlg.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(DEL_RED) }
        confirmDlg = dlg
        dlg.show()
    }

    /* 先讀雲端最新的那筆（拿完整內容和版本），再把它標成已刪除送出去。 */
    private fun startDelete(bk: Booking, brand: Brand?) {
        if (deleting || gone()) return
        busy(true); say("刪除中…")
        val app = applicationContext
        Thread {
            val r = try { Api.record(app, bk.brand, bk.id) } catch (e: Exception) { Api.Result.Failed("讀取失敗") }
            main.post {
                if (gone()) return@post
                if (r !is Api.Result.Ok) {
                    busy(false)
                    say(when (r) {
                        is Api.Result.LoginNeeded -> "沒刪：登入失效，請打開 App 重新登入。"
                        is Api.Result.Forbidden -> "沒刪：這個帳號不能改預約。"
                        else -> "沒刪：讀不到這筆預約的最新內容，請稍後再按一次「刪除」。"
                    })
                    return@post
                }
                val row = try { JSONArray(r.body).optJSONObject(0) } catch (e: Exception) { null }
                val payload = row?.optJSONObject("payload")
                val rev = row?.optLong("revision", 0L) ?: 0L
                val now = Fmt.today().toString()
                // 雲端最新的跟小卡上看到的不一樣（別人改了日期、時間或客人）：先不刪，請她重新確認（審查 #1269）
                val fresh = try { row?.let { Codec.recordsOf(JSONArray().put(it).toString()).firstOrNull() } } catch (e: Exception) { null }
                val changed = fresh != null && (fresh.date != bk.date || fresh.time != bk.time || fresh.name != bk.name)
                when {
                    row == null || payload == null || row.optBoolean("deleted", false) || payload.optBoolean("deleted", false) ->
                        stop("這筆預約已經不在了（可能已經刪掉、結帳或改期）。")
                    row.optString("id") != bk.id || row.optString("brand_id") != bk.brand -> stop("沒刪：讀到的不是這一筆，請關掉重新打開。")
                    payload.optString("type") != "booking" -> stop("沒刪：這筆已經結帳了，不是待結帳的預約。")   // 網頁版結帳是把同一筆改成收入
                    rev <= 0L -> { busy(false); say("沒刪：讀不到這筆預約的版本，請稍後再按一次「刪除」。") }
                    changed -> stop("沒刪：這筆預約剛剛被改過（現在是 ${fresh?.let { label(it, null) } ?: ""}）。請關掉重新打開確認後再刪。")
                    payload.optString("date") < now -> stop("沒刪：這筆預約的日期已經過了，請到網頁版處理。")
                    else -> {
                        // 跟網頁版垃圾桶一樣：內容原樣留著，只加上已刪除和時間
                        payload.put("deleted", true).put("updatedAt", System.currentTimeMillis())
                        delPending = UUID.randomUUID().toString() to payload
                        delBase = rev; delBrand = bk.brand
                        sendDelete(label(bk, brand), brand?.short ?: "")
                    }
                }
            }
        }.start()
    }

    /* 這筆已經不能刪了：修改和刪除都關掉，只留「關閉」，小工具順便更新 */
    private fun stop(s: String) {
        busy(false)
        delPending = null
        buttonsRow?.let { row -> for (i in 0 until row.childCount - 1) row.getChildAt(i).apply { isEnabled = false; alpha = 0.4f } }
        say(s)
        val app = applicationContext
        Thread { try { Refresher.refresh(app) } catch (e: Exception) { } }.start()
    }

    private fun resetDel() { delPending = null; delBtn?.text = "刪除" }

    private var delLabel = ""
    private var delShop = ""
    private fun sendDelete(lb: String = delLabel, shop: String = delShop) {
        val p = delPending ?: return
        if (gone()) return
        delLabel = lb; delShop = shop
        busy(true); say("刪除中…")
        val app = applicationContext
        val brandId = delBrand; val base = delBase
        Thread {
            val r = try { Api.saveRecord(app, brandId, p.second, p.first, base) } catch (e: Exception) { Api.Result.Failed("送出失敗", unknown = true) }
            main.post {
                val status = if (r is Api.Result.Ok) (try { JSONObject(r.body).optString("status") } catch (e: Exception) { "" }) else ""
                if (status == "ok") {
                    delPending = null
                    Toast.makeText(app, "已刪除預約：$delLabel", Toast.LENGTH_LONG).show()
                    Thread { try { Refresher.refresh(app) } catch (e: Exception) { } }.start()   // 小工具馬上更新
                    if (!gone()) finish()
                    return@post
                }
                if (gone()) return@post
                busy(false)
                when {
                    r is Api.Result.Ok && status == "conflict" -> stop("沒刪：這筆預約剛剛在別的地方被改過。請關掉重新打開再刪。")
                    r is Api.Result.Ok -> { delBtn?.text = "再試一次"; say("雲端回的資料看不懂，不確定有沒有刪掉。按「再試一次」不會重複刪。") }
                    r is Api.Result.LoginNeeded -> { resetDel(); say("沒刪：登入失效，請打開 App 重新登入。") }
                    r is Api.Result.Forbidden -> { resetDel(); say("沒刪：這個帳號不能改預約。") }
                    r is Api.Result.Failed && r.unknown -> { delBtn?.text = "再試一次"; say("不確定有沒有刪掉（${r.message}）。按「再試一次」不會重複刪。") }
                    r is Api.Result.Failed -> { resetDel(); say("沒刪：${r.message}。可以再按一次「刪除」。") }
                }
            }
        }.start()
    }

    override fun onDestroy() {
        confirmDlg?.dismiss(); confirmDlg = null
        super.onDestroy()
    }

    companion object {
        private val DEL_RED = 0xFFE5534B.toInt()   // 深淺色底都看得清楚（審查 #1269）
        const val EXTRA_BRAND = "brand_id"
        const val EXTRA_ID = "record_id"
    }
}
