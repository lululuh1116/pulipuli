package tw.lulu.pulipuli.widget

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/* 新增預約小視窗（LULU 2026-12-13 Q38B、Q39、Q40A）：從小工具的「+ 預約」跳出來，浮在桌面上。
   欄位跟網頁版的預約一樣（客人名字、日期、時間、管道、預計做的服務、款式細節、訂金），
   存之前照網頁版問三個確認：公休日、這天已經在別家店有行程、同一家店時間差不到 90 分鐘（撞單）。
   寫入走雲端唯一的寫入入口 apply_mutation（跟網頁版同一支）；同一次按「存」重送，雲端只會寫一次。 */
class BookingEntryActivity : Activity() {
    private lateinit var store: Store
    private lateinit var brands: List<Brand>
    private var brandId = ""
    private var date: LocalDate = Fmt.today()
    private var time = ""
    private var channel = ""
    private val chosen = LinkedHashMap<String, Item>()   // 服務名稱 → 項目（複選）

    /* 這一筆的 id 整個小視窗不變；mutationId 跟著內容變（內容一樣的重送用同一個，雲端只寫一次）。 */
    private val recordId = Rules.newId(System.currentTimeMillis())
    private var mutationId = UUID.randomUUID().toString()
    private var sentFingerprint: String? = null
    private var sentPayload: JSONObject? = null
    private var sending = false
    private var done = false

    /* 每一天兩家店的預約（檢查撞單、跨店、顯示「這天已有」）。null＝讀不到。 */
    private val dayRecords = HashMap<String, List<Booking>?>()
    private val loadingDays = HashSet<String>()

    private lateinit var brandRow: LinearLayout
    private lateinit var nameView: EditText
    private lateinit var dateRow: LinearLayout
    private lateinit var dateText: TextView
    private lateinit var dayText: TextView
    private lateinit var timeRow: LinearLayout
    private lateinit var channelRow: LinearLayout
    private lateinit var channelOther: EditText
    private lateinit var svcLabel: TextView
    private lateinit var svcRow: LinearLayout
    private lateinit var noteView: EditText
    private lateinit var depositView: EditText
    private lateinit var messageView: TextView
    private lateinit var saveButton: TextView

    private val main = Handler(Looper.getMainLooper())
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float) = (v * d).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        val cache = Codec.readCache(store.cacheJson)
        if (!store.loggedIn || !store.canWrite || cache == null || cache.brands.isEmpty()) {
            Toast.makeText(this, if (!store.loggedIn) "請先打開 PuliPuli 小工具 App 登入" else if (!store.canWrite) "這個帳號不能新增預約"
                else "還沒讀到店家資料，請打開 App 按「立即更新」", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        brands = cache.brands
        brandId = intent.getStringExtra(EXTRA_BRAND)?.takeIf { id -> brands.any { it.id == id } } ?: brands.first().id
        channel = store.lastChannel
        setContentView(build())
        render()
        loadDay(date.toString())
    }

    private fun brand(): Brand = brands.first { it.id == brandId }

    /* ---------- 畫面 ---------- */

    private fun bg(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius * d }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun lp(top: Float = 0f) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    private fun label(s: String) = text(s, 12f, getColor(R.color.widget_sub)).apply { layoutParams = lp(10f) }

    private fun input(hint: String, type: Int) = EditText(this).apply {
        this.hint = hint
        textSize = 14f
        setTextColor(getColor(R.color.widget_text)); setHintTextColor(getColor(R.color.widget_sub))
        background = bg(getColor(R.color.app_page), 8f)
        setPadding(dp(10f), dp(8f), dp(10f), dp(8f))
        inputType = type
        isSingleLine = true
        layoutParams = lp(4f)
    }

    private fun chipRow() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }

    private fun scroller(row: LinearLayout) = HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(row)
        layoutParams = lp(4f)
    }

    private fun chip(label: String, on: Boolean, dim: Boolean = false, onClick: () -> Unit) = text(label, 13f,
        if (on) getColor(R.color.app_btn_text) else getColor(if (dim) R.color.app_line else R.color.widget_text), bold = on).apply {
        background = bg(if (on) getColor(R.color.brand) else getColor(R.color.chip_off), 7f)
        setPadding(dp(11f), dp(6f), dp(11f), dp(6f))
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
    }

    private fun build(): View {
        val c = { id: Int -> getColor(id) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(text("新增預約", 16f, c(R.color.widget_text), bold = true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(text("關閉", 13f, c(R.color.widget_sub)).apply {
            setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
            setOnClickListener { finish() }
        })
        root.addView(head)

        brandRow = chipRow(); root.addView(scroller(brandRow).apply { layoutParams = lp(8f) })

        root.addView(label("客人名字（必填）"))
        nameView = input("例：布丁狗", InputType.TYPE_CLASS_TEXT)
        root.addView(nameView)

        root.addView(label("日期"))
        dateRow = chipRow(); root.addView(scroller(dateRow))
        dateText = text("", 13f, c(R.color.widget_text)).apply { layoutParams = lp(6f) }
        root.addView(dateText)
        dayText = text("", 12f, c(R.color.widget_sub)).apply { layoutParams = lp(2f) }
        root.addView(dayText)

        root.addView(label("時間（24 小時制）"))
        timeRow = chipRow(); root.addView(scroller(timeRow))

        root.addView(label("預約管道"))
        channelRow = chipRow(); root.addView(scroller(channelRow))
        channelOther = input("其他管道（自行輸入）", InputType.TYPE_CLASS_TEXT)
        if (channel.isNotEmpty() && channel !in Rules.CHANNELS) { channelOther.setText(channel); channel = "" }
        channelOther.setOnFocusChangeListener { _, focus -> if (focus && channel.isNotEmpty()) { channel = ""; renderChannels() } }
        root.addView(channelOther)

        svcLabel = label("預計做的服務（可複選）")
        root.addView(svcLabel)
        svcRow = chipRow(); root.addView(scroller(svcRow))
        noteView = input("款式細節、客人需求…", InputType.TYPE_CLASS_TEXT)
        root.addView(noteView)

        root.addView(label("訂金"))
        depositView = input("已收訂金金額（沒收留空）", InputType.TYPE_CLASS_NUMBER)
        root.addView(depositView)

        messageView = text("", 13f, c(R.color.widget_warn)).apply { visibility = View.GONE; layoutParams = lp(10f) }
        root.addView(messageView)

        saveButton = text("存", 16f, c(R.color.app_btn_text), bold = true).apply {
            gravity = Gravity.CENTER
            background = bg(c(R.color.brand), 9f)
            setOnClickListener { if (done) finish() else submit() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46f)).apply { topMargin = dp(12f) }
        }
        root.addView(saveButton)

        // 整個視窗可以上下捲（欄位多，鍵盤跳出來時也看得到「存」）
        return ScrollView(this).apply {
            background = bg(c(R.color.widget_bg), 16f)
            isFillViewport = false
            addView(root)
            layoutParams = ViewGroup.LayoutParams(dp(336f), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
    }

    private fun render() {
        brandRow.removeAllViews()
        brands.forEach { b -> brandRow.addView(chip(b.short, b.id == brandId) { brandId = b.id; chosen.clear(); render() }) }
        renderDate()
        renderTimes()
        renderChannels()
        renderServices()
        saveButton.alpha = if (sending) 0.5f else 1f
    }

    private fun renderDate() {
        dateRow.removeAllViews()
        val today = Fmt.today()
        listOf("今天" to today, "明天" to today.plusDays(1), "後天" to today.plusDays(2)).forEach { (l, v) ->
            dateRow.addView(chip(l, date == v) { setDate(v) })
        }
        val custom = date.isAfter(today.plusDays(2)) || date.isBefore(today)
        dateRow.addView(chip(if (custom) Fmt.md(date) else "選日期…", custom) {
            DatePickerDialog(this, { _, y, m, dd -> setDate(LocalDate.of(y, m + 1, dd)) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        })
        val ymd = date.toString()
        val off = Rules.isOffDay(brand(), ymd)
        dateText.text = Fmt.md(date) + (if (off) "　這天是公休日" else "")
        dateText.setTextColor(getColor(if (off) R.color.widget_warn else R.color.widget_text))
        dayText.text = when {
            ymd in loadingDays -> "讀取這天的預約中…"
            !dayRecords.containsKey(ymd) -> ""
            dayRecords[ymd] == null -> "這天的預約讀不到（存的時候會再試一次）"
            else -> dayLine(dayRecords[ymd]!!)
        }
    }

    /* 「這天已有：PuliPuli 15:00 布丁狗、OUO 已結帳 2 筆」 */
    private fun dayLine(list: List<Booking>): String {
        if (list.isEmpty()) return "這天兩家店都還沒有預約"
        val shortOf = brands.associate { it.id to it.short }
        val parts = list.sortedWith(compareBy({ it.brand != brandId }, { Rules.toMin(it.time) ?: 9999 })).map { b ->
            val who = if (b.type == "income") "${b.name.ifBlank { "客人" }}(已結帳)" else b.name.ifBlank { "客人" }
            listOf(shortOf[b.brand] ?: "", b.time, who).filter { it.isNotEmpty() }.joinToString(" ")
        }
        return "這天已有：" + parts.joinToString("、")
    }

    private fun renderTimes() {
        timeRow.removeAllViews()
        val ymd = date.toString()
        val taken = (dayRecords[ymd] ?: emptyList()).filter { it.brand == brandId }.map { it.time }.toSet()
        val slots = Rules.slotsFor(brand(), ymd)
        slots.forEach { s -> timeRow.addView(chip(if (s in taken) "$s 已約" else s, time == s, dim = s in taken && time != s) { time = if (time == s) "" else s; renderTimes() }) }
        val custom = time.isNotEmpty() && time !in slots
        timeRow.addView(chip(if (custom) time else "其他時間…", custom) {
            val m = Rules.toMin(time)
            TimePickerDialog(this, { _, h, mi -> time = String.format(java.util.Locale.US, "%02d:%02d", h, mi); renderTimes() },
                (m ?: 12 * 60) / 60, (m ?: 0) % 60, true).show()
        })
        if (time.isNotEmpty()) timeRow.addView(chip("不填時間", false) { time = ""; renderTimes() })
    }

    private fun renderChannels() {
        channelRow.removeAllViews()
        Rules.CHANNELS.forEach { ch ->
            channelRow.addView(chip(ch, channel == ch) {
                channel = if (channel == ch) "" else ch
                if (channel.isNotEmpty()) channelOther.setText("")
                renderChannels()
            })
        }
    }

    private fun renderServices() {
        svcRow.removeAllViews()
        val svc = brand().bookSvc
        svcLabel.visibility = if (svc.isEmpty()) View.GONE else View.VISIBLE
        svcRow.visibility = if (svc.isEmpty()) View.GONE else View.VISIBLE
        svc.forEach { item ->
            val on = chosen.containsKey(item.name)
            svcRow.addView(chip(item.name + " " + Fmt.money(item.price), on) {
                if (on) chosen.remove(item.name) else chosen[item.name] = item
                renderServices()
            })
        }
    }

    private fun setDate(v: LocalDate) {
        date = v   // 選好的時間留著（換日期不清掉），新日期的時段照樣列出來
        render()
        loadDay(v.toString())
    }

    private fun showMessage(msg: String?) {
        messageView.text = msg ?: ""
        messageView.visibility = if (msg.isNullOrEmpty()) View.GONE else View.VISIBLE
    }

    /* ---------- 讀某一天 ---------- */

    private fun fetchDay(ymd: String): Api.Result {
        val r = Api.day(applicationContext, ymd)
        if (r is Api.Result.Ok) {
            val list = try { Codec.recordsOf(r.body) } catch (e: Exception) { null }
            return if (list == null) Api.Result.Failed("資料看不懂") else { main.post { dayRecords[ymd] = list }; r }
        }
        return r
    }

    private fun loadDay(ymd: String) {
        if (ymd in loadingDays || dayRecords[ymd] != null) return
        loadingDays.add(ymd)
        renderDate()
        Thread {
            val r = fetchDay(ymd)
            main.post {
                loadingDays.remove(ymd)
                if (r !is Api.Result.Ok) dayRecords[ymd] = null
                if (r is Api.Result.LoginNeeded) showMessage("登入失效，請打開 App 重新登入")
                if (!isFinishing) { renderDate(); renderTimes() }
            }
        }.start()
    }

    /* ---------- 存 ---------- */

    private fun currentChannel(): String = channel.ifEmpty { channelOther.text.toString().trim() }

    private fun deposit(): Double = depositView.text.toString().trim().toDoubleOrNull()?.takeIf { it > 0 } ?: 0.0

    private fun fingerprint(name: String): String = listOf(brandId, date.toString(), time, name, currentChannel(),
        chosen.keys.joinToString("|"), noteView.text.toString().trim(), deposit().toString()).joinToString("\u0001")

    private fun submit() {
        if (sending) return
        val name = nameView.text.toString().trim()
        if (name.isEmpty()) { showMessage("先填客人名字"); nameView.requestFocus(); return }
        sending = true
        showMessage("檢查這天的預約…")
        render()
        val ymd = date.toString()
        Thread {
            val r = if (dayRecords[ymd] != null) null else fetchDay(ymd)
            main.post {
                if (r is Api.Result.LoginNeeded) { stop("登入失效，請打開 App 重新登入"); return@post }
                confirmThen(name, ymd, dayRecords[ymd])
            }
        }.start()
    }

    private fun stop(msg: String?) {
        sending = false
        showMessage(msg)
        render()
    }

    /* 跟網頁版同樣的三個確認，一個一個問；按取消就不存。 */
    private fun confirmThen(name: String, ymd: String, day: List<Booking>?) {
        val asks = ArrayList<String>()
        val md = Fmt.md(date)
        if (day == null) asks.add("這天的預約讀不到，沒辦法檢查撞單和別家店的行程，仍要存嗎？")
        if (Rules.isOffDay(brand(), ymd)) asks.add("$md 是公休日，仍要把預約排在這天嗎？")
        if (day != null) {
            val other = Rules.otherBusy(day, brandId)
            if (other.isNotEmpty()) {
                val names = other.map { id -> brands.firstOrNull { it.id == id }?.short ?: "別家店" }.joinToString("、")
                asks.add("$md 你在「$names」已經有行程，仍要把預約排在這一家嗎？")
            }
            val near = Rules.nearby(day, brandId, time)
            if (near.isNotEmpty()) {
                val who = near.joinToString("、") { it.time + " " + it.name.ifBlank { if (it.type == "income") "已結帳客人" else "客人" } }
                asks.add("注意撞單：當天已有「$who」的預約，時間很接近，仍要儲存嗎？")
            }
        }
        fun next(i: Int) {
            if (i >= asks.size) { send(name); return }
            AlertDialog.Builder(this)
                .setMessage(asks[i])
                .setPositiveButton("仍要存") { _, _ -> next(i + 1) }
                .setNegativeButton("取消") { _, _ -> stop(null) }
                .setOnCancelListener { stop(null) }
                .show()
        }
        next(0)
    }

    private fun send(name: String) {
        showMessage("存檔中…")
        val fp = fingerprint(name)
        val changedAfterTry = sentFingerprint != null && sentFingerprint != fp
        if (sentFingerprint != fp) {
            mutationId = UUID.randomUUID().toString()
            sentPayload = Codec.bookingPayload(recordId, date.toString(), System.currentTimeMillis(), name, time, currentChannel(),
                chosen.values.toList(), noteView.text.toString().trim(), deposit())
        }
        val payload = sentPayload!!
        val mid = mutationId
        val bid = brandId
        Thread {
            // 上一次按「存」結果不明、這次內容又改了：先確認上一次有沒有其實已經存進去，避免存成兩筆
            if (changedAfterTry) {
                val ex = Api.recordExists(applicationContext, recordId)
                if (ex is Api.Result.Ok && (try { JSONArray(ex.body).length() > 0 } catch (e: Exception) { false })) {
                    main.post { alreadySaved() }
                    return@Thread
                }
                if (ex !is Api.Result.Ok) {
                    main.post { stop("沒存到：" + resultText(ex) + "。再按一次「存」試試。") }
                    return@Thread
                }
            }
            main.post { sentFingerprint = fp }
            val r = Api.addRecord(applicationContext, bid, payload, mid)
            main.post {
                when (r) {
                    is Api.Result.Ok -> {
                        val j = try { JSONObject(r.body) } catch (e: Exception) { JSONObject() }
                        when (j.optString("status")) {
                            "ok" -> saved(name)
                            "conflict" -> alreadySaved()
                            else -> stop("沒存到：雲端回的資料看不懂。再按一次「存」不會存兩筆。")
                        }
                    }
                    else -> stop("沒存到：" + resultText(r) + "。再按一次「存」不會存兩筆。")
                }
            }
        }.start()
    }

    private fun resultText(r: Api.Result): String = when (r) {
        is Api.Result.LoginNeeded -> "登入失效，請打開 App 重新登入"
        is Api.Result.Forbidden -> "這個帳號不能新增預約"
        is Api.Result.Failed -> r.message
        is Api.Result.Ok -> ""
    }

    private fun saved(name: String) {
        if (channel.isNotEmpty() || channelOther.text.toString().isNotBlank()) store.lastChannel = currentChannel()
        Toast.makeText(applicationContext, "已新增預約：$name（${brand().short} ${Fmt.md(date)}${if (time.isNotEmpty()) " $time" else ""}）", Toast.LENGTH_LONG).show()
        val app = applicationContext
        Thread { Refresher.refresh(app) }.start()   // 小工具馬上更新
        finish()
    }

    /* 上一次按「存」其實已經存進去了（當時沒收到回應）。不再存第二筆。 */
    private fun alreadySaved() {
        sending = false
        done = true
        showMessage("這筆剛剛已經存進去了（是前一次按「存」的內容）。要改內容請到 PuliPuli 網頁版修改。")
        saveButton.text = "關閉"
        val app = applicationContext
        Thread { Refresher.refresh(app) }.start()
        render()
    }

    companion object {
        const val EXTRA_BRAND = "brand_id"
    }
}
