package tw.lulu.pulipuli.widget

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/* 預約細節小視窗（LULU 2026-12-13 Q40A）：在小工具點一筆預約跳出來。內容是小工具上一次更新時抓到的。
   「修改」直接打開修改小視窗（LULU 2026-12-13：要能改，不要進網頁版）；結帳還是在網頁版做。 */
class BookingDetailActivity : Activity() {
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float) = (v * d).toInt()
    private var cache: Codec.Cache? = null
    private var past = false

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
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(16f), 0, 0) }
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

    companion object {
        const val EXTRA_BRAND = "brand_id"
        const val EXTRA_ID = "record_id"
    }
}
