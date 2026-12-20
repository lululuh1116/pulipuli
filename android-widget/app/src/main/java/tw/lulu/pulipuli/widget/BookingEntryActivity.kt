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
import org.json.JSONObject

/* 新增預約小視窗（LULU 2026-12-13 Q38B、Q39、Q40A）：從小工具的「+ 預約」跳出來，浮在桌面上。
   同一個小視窗也用來修改預約（LULU 2026-12-13：點客人進去要能改，不用進網頁版）：帶 EXTRA_EDIT_ID 打開，
   先從雲端讀那筆的完整內容和版本，存的時候只換畫面上的欄位、其他欄位原樣留著，中間被別人改過就不蓋掉。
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

    /* 按「存」那一刻把內容凍結成一份（Pending），存在手機上（加密）。結果不明時表單鎖住，
       只能「再送一次」（同一個 mutationId、同一份內容，雲端只會寫一次）或「放棄」；
       小視窗關掉、轉橫、手機重開機後再打開，也是先處理這一筆（審查 #1228）。 */
    private class Pending(val recordId: String, val mutationId: String, val brandId: String, val payload: JSONObject, val at: Long,
                          val base: Long = 0L) {
        val isEdit: Boolean get() = base > 0L
        fun toJson(): String = JSONObject().put("recordId", recordId).put("mutationId", mutationId).put("brandId", brandId)
            .put("payload", payload).put("at", at).put("base", base).toString()
        companion object {
            fun parse(json: String?): Pending? = try {
                val j = JSONObject(json ?: return null)
                Pending(j.getString("recordId"), j.getString("mutationId"), j.getString("brandId"), j.getJSONObject("payload"), j.getLong("at"),
                    j.optLong("base", 0L))
            } catch (e: Exception) { null }
        }
    }
    private var pending: Pending? = null

    /* 修改模式：editId 有值。baseRevision／basePayload 是從雲端讀到的那一版（讀到之前不能存）。 */
    private var editId: String? = null
    private var baseRevision: Long = 0L
    private var basePayload: JSONObject? = null
    private var originalPlans: List<String> = emptyList()
    private var loadFailed = false
    private val isEdit: Boolean get() = editId != null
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
    private lateinit var channelSubBox: LinearLayout
    private lateinit var channelSubLabel: TextView
    private lateinit var channelSubRow: LinearLayout
    private lateinit var svcLabel: TextView
    private lateinit var svcRow: LinearLayout
    private lateinit var noteView: EditText
    private lateinit var depositView: EditText
    private lateinit var messageView: TextView
    private lateinit var saveButton: TextView
    private lateinit var form: LinearLayout
    private lateinit var giveUpButton: TextView
    private lateinit var titleView: TextView

    private val main = Handler(Looper.getMainLooper())
    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float) = (v * d).toInt()

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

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
        editId = intent.getStringExtra(EXTRA_EDIT_ID)?.takeIf { it.isNotBlank() }
        channel = if (isEdit) "" else store.lastChannel
        // 小工具上選了某一天再按「+ 預約」：日期直接帶那天
        Fmt.parseDate(intent.getStringExtra(EXTRA_DATE))?.takeIf { !it.isBefore(Fmt.today()) }?.let { date = it }
        pending = Pending.parse(store.pendingJson)
        setContentView(build())
        if (isEdit) cache.bookings.firstOrNull { it.brand == brandId && it.id == editId }?.let { fill(it) }
        render()
        if (pending != null) showPendingPrompt() else loadDay(date.toString())
        // 有上一筆還不確定的，先處理那筆；放棄後才讀要改的這筆（審查 #1245）
        if (isEdit && pending == null) loadRecord()
    }

    private fun alive() = !isFinishing && !isDestroyed

    private fun brand(): Brand = brands.first { it.id == brandId }

    /* 修改時，這筆自己不算「撞單」「這天已有」。 */
    private fun others(list: List<Booking>): List<Booking> = if (editId == null) list else list.filter { !(it.brand == brandId && it.id == editId) }

    /* 小視窗的顏色跟著目前選的店走（LULU 2026-12-13：顏色跟兩家店的標準色）。 */
    private fun colorOf(id: String): Int {
        val i = brands.indexOfFirst { it.id == id }
        return if (i < 0) store.accent else Look.brandColor(store, brands[i], i)
    }
    private fun tint(): Int = colorOf(brandId)

    /* ---------- 畫面 ---------- */

    private fun bg(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius * d }

    private fun text(s: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size; setTextColor(color)
        if (bold) typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }

    private fun lp(top: Float = 0f) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(top) }

    private fun label(s: String) = text(s, 12f, getColor(R.color.widget_sub)).apply { layoutParams = lp(10f) }

    private fun input(hint: String, type: Int, max: Int) = EditText(this).apply {
        this.hint = hint
        // 長度上限跟網頁版的白名單一樣（名字 100、管道 50、款式細節 500），超過的網頁版也會切掉
        filters = arrayOf(android.text.InputFilter.LengthFilter(max))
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

    private fun chip(label: String, on: Boolean, dim: Boolean = false, color: Int = tint(), onClick: () -> Unit) = text(label, 13f,
        if (on) Look.onColor(color) else getColor(if (dim) R.color.app_line else R.color.widget_text), bold = on).apply {
        background = bg(if (on) color else getColor(R.color.chip_off), 18f)   // 膠囊形（LULU 2026-12-13 Q50A 照預覽圖）
        setPadding(dp(11f), dp(6f), dp(11f), dp(6f))
        setOnClickListener { if (isEnabled) onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) }
    }

    private fun build(): View {
        val c = { id: Int -> getColor(id) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16f), dp(14f), dp(16f), dp(14f))
        }
        form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleView = text(if (isEdit) "修改預約" else "新增預約", 16f, c(R.color.widget_text), bold = true)
        head.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(text("關閉", 13f, c(R.color.widget_sub)).apply {
            setPadding(dp(8f), dp(4f), dp(4f), dp(4f))
            setOnClickListener { finish() }
        })
        root.addView(head)

        brandRow = chipRow(); form.addView(scroller(brandRow).apply { layoutParams = lp(8f) })

        form.addView(label("客人名字（必填）"))
        nameView = input("例：布丁狗", InputType.TYPE_CLASS_TEXT, 100)
        form.addView(nameView)

        form.addView(label("日期"))
        dateRow = chipRow(); form.addView(scroller(dateRow))
        dateText = text("", 13f, c(R.color.widget_text)).apply { layoutParams = lp(6f) }
        form.addView(dateText)
        dayText = text("", 12f, c(R.color.widget_sub)).apply { layoutParams = lp(2f) }
        form.addView(dayText)

        form.addView(label("時間（24 小時制）"))
        timeRow = chipRow(); form.addView(scroller(timeRow))

        form.addView(label("預約管道"))
        channelRow = chipRow(); form.addView(scroller(channelRow))
        // 有分支的管道（OUO 的小樹Line）：選了之後多一排，選哪一種客人
        channelSubBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE; setPadding(dp(10f), dp(4f), 0, 0) }
        channelSubLabel = text("", 12f, c(R.color.widget_sub))
        channelSubBox.addView(channelSubLabel)
        channelSubRow = chipRow(); channelSubBox.addView(scroller(channelSubRow))
        form.addView(channelSubBox)
        channelOther = input("其他管道（自行輸入）", InputType.TYPE_CLASS_TEXT, 50)
        if (channel.isNotEmpty() && Rules.channelMain(brandId, channel).isEmpty()) {
            // 上次用的管道這家店沒有（例如在 PuliPuli 選過「LINE」）：不要帶過來；自己打的才放進「其他」
            if (Rules.CHANNELS.none { it == channel } && Rules.channelMain("b_mtiyak5waelvsm", channel).isEmpty()) channelOther.setText(channel)
            channel = ""
        }
        channelOther.setOnFocusChangeListener { _, focus -> if (focus && channel.isNotEmpty()) { channel = ""; renderChannels() } }
        form.addView(channelOther)

        svcLabel = label("預計做的服務（可複選）")
        form.addView(svcLabel)
        svcRow = chipRow(); form.addView(scroller(svcRow))
        noteView = input("款式細節、客人需求…", InputType.TYPE_CLASS_TEXT, 500)
        form.addView(noteView)

        form.addView(label("訂金"))
        depositView = input("已收訂金金額（沒收留空）", InputType.TYPE_CLASS_NUMBER, 7)
        form.addView(depositView)

        root.addView(form)

        messageView = text("", 13f, c(R.color.widget_warn)).apply { visibility = View.GONE; layoutParams = lp(10f) }
        root.addView(messageView)

        saveButton = text("存", 16f, Look.onColor(tint()), bold = true).apply {
            gravity = Gravity.CENTER
            background = bg(tint(), 23f)
            setOnClickListener {
                when {
                    done -> finish()
                    sending -> Unit
                    pending != null -> resend()
                    isEdit && basePayload == null -> if (loadFailed) loadRecord()
                    else -> submit()
                }
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46f)).apply { topMargin = dp(12f) }
        }
        root.addView(saveButton)
        giveUpButton = text("放棄這筆", 13f, c(R.color.widget_sub)).apply {
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(10f), 0, dp(2f))
            setOnClickListener { giveUp() }
        }
        root.addView(giveUpButton)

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
        // 修改時不能換店（換店等於另一筆紀錄）
        brands.filter { !isEdit || it.id == brandId }.forEach { b ->
            brandRow.addView(chip(b.short, b.id == brandId, color = colorOf(b.id)) { if (!isEdit) { brandId = b.id; chosen.clear(); if (Rules.channelMain(brandId, channel).isEmpty()) channel = ""; render() } })
        }
        renderDate()
        renderTimes()
        renderChannels()
        renderServices()
        val locked = sending || pending != null || done || (isEdit && basePayload == null)
        saveButton.isEnabled = !(isEdit && basePayload == null && !loadFailed && pending == null && !done)
        setEnabledDeep(form, !locked)
        saveButton.alpha = if (sending) 0.5f else 1f
        saveButton.background = bg(tint(), 23f)
        saveButton.setTextColor(Look.onColor(tint()))
        saveButton.text = when {
            done -> "關閉"
            pending != null -> "再送一次（不會存兩筆）"
            isEdit && basePayload == null && loadFailed -> "重新讀取"
            isEdit && basePayload == null -> "讀取中…"
            isEdit -> "存修改"
            else -> "存"
        }
        giveUpButton.visibility = if (pending != null && !sending && !done) View.VISIBLE else View.GONE
    }

    /* 送出中、結果不明時整個表單鎖住，送出去的內容跟畫面上的不會不一樣（審查 #1228）。 */
    private fun setEnabledDeep(v: View, enabled: Boolean) {
        v.isEnabled = enabled
        v.alpha = if (v === form) (if (enabled) 1f else 0.55f) else v.alpha
        if (v is ViewGroup) for (i in 0 until v.childCount) setEnabledDeep(v.getChildAt(i), enabled)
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
    private fun dayLine(all: List<Booking>): String {
        val list = others(all)
        if (list.isEmpty()) return if (isEdit) "這天除了這筆，兩家店都沒有別的預約" else "這天兩家店都還沒有預約"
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
        val taken = others(dayRecords[ymd] ?: emptyList()).filter { it.brand == brandId }.map { it.time }.toSet()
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
        val main = Rules.channelMain(brandId, channel)
        Rules.channelsFor(brandId).forEach { ch ->
            channelRow.addView(chip(ch, main == ch) {
                channel = if (main == ch) "" else ch
                if (channel.isNotEmpty()) channelOther.setText("")
                renderChannels()
            })
        }
        channelSubRow.removeAllViews()
        val subs = if (main.isEmpty()) null else Rules.channelSubs(brandId, main)
        channelSubBox.visibility = if (subs == null) View.GONE else View.VISIBLE
        if (subs != null) {
            channelSubLabel.text = "$main 的哪一種客人？"
            val cur = if (channel.startsWith(main + Rules.CH_SEP)) channel.substring(main.length + Rules.CH_SEP.length) else ""
            subs.forEach { sb ->
                channelSubRow.addView(chip(sb, cur == sb) {
                    channel = if (cur == sb) main else main + Rules.CH_SEP + sb
                    renderChannels()
                })
            }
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

    /* ---------- 修改：讀那一筆 ---------- */

    /* 把一筆預約填進表單。 */
    private fun fill(b: Booking) {
        nameView.setText(b.name)
        Fmt.parseDate(b.date)?.let { date = it }
        time = b.time
        if (Rules.channelMain(brandId, b.channel).isNotEmpty()) { channel = b.channel; channelOther.setText("") } else { channel = ""; channelOther.setText(b.channel) }
        chosen.clear()
        b.plans.forEach { chosen[it.name] = it }
        originalPlans = chosen.keys.toList()
        noteView.setText(b.planNote)
        depositView.setText(if (b.deposit > 0) Fmt.plain(b.deposit) else "")
    }

    private fun loadRecord() {
        val bid = brandId
        val id = editId ?: return
        loadFailed = false
        Thread {
            val r = Api.record(applicationContext, bid, id)
            main.post {
                if (!alive()) return@post
                when (r) {
                    is Api.Result.Ok -> {
                        val row = try { org.json.JSONArray(r.body).optJSONObject(0) } catch (e: Exception) { null }
                        val payload = row?.optJSONObject("payload")
                        val bk = row?.takeIf { !it.optBoolean("deleted", false) }?.let { Codec.recordsOf(org.json.JSONArray().put(it).toString()).firstOrNull() }
                        val rev = row?.optLong("revision", 0L) ?: 0L
                        if (row != null && rev <= 0L) {
                            loadFailed = true   // 讀不到版本：不讓存（不然會被當成新增；審查 #1245）
                            showMessage("讀不到這筆預約的版本，請按「重新讀取」。")
                        } else if (row == null || payload == null || bk == null || bk.type != "booking") {
                            done = true
                            showMessage("這筆預約已經不在了（可能剛結帳、改期或刪除）。")
                        } else if (pending == null) {
                            baseRevision = rev
                            basePayload = payload
                            fill(bk)
                            showMessage(null)
                            loadDay(date.toString())
                        }
                    }
                    is Api.Result.LoginNeeded -> { loadFailed = true; showMessage("登入失效，請打開 App 重新登入") }
                    else -> { loadFailed = true; showMessage("讀不到這筆預約的最新內容，請按「重新讀取」。") }
                }
                render()
            }
        }.start()
    }

    /* ---------- 讀某一天 ---------- */

    private fun fetchDay(ymd: String): Api.Result {
        val r = Api.day(applicationContext, ymd)
        if (r is Api.Result.Ok) {
            val rows = try { org.json.JSONArray(r.body).length() } catch (e: Exception) { -1 }
            // 讀到上限就當成讀不完整（不能說「這天沒有撞單」），存的時候會多問一次
            val list = if (rows < 0 || rows >= Api.DAY_LIMIT) null else try { Codec.recordsOf(r.body) } catch (e: Exception) { null }
            return if (list == null) Api.Result.Failed("這天的資料讀不完整") else { main.post { dayRecords[ymd] = list }; r }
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
                if (!alive()) return@post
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

    private fun submit() {
        if (sending || pending != null) return
        val name = nameView.text.toString().trim()
        if (name.isEmpty()) { showMessage("先填客人名字"); nameView.requestFocus(); return }
        if (isEdit && basePayload == null) return
        // 按下去這一刻的內容凍結起來；之後的確認、送出、提示都用這一份（審查 #1228）
        val now = System.currentTimeMillis()
        val fresh = Codec.bookingPayload(editId ?: Rules.newId(now), date.toString(), now,
            name, time, currentChannel(), chosen.values.toList(), noteView.text.toString().trim(), deposit())
        val snap = basePayload?.let { base -> Codec.mergeEdit(base, fresh, keepPlans = chosen.keys.toSet() == originalPlans.toSet() && chosen.size == originalPlans.size) } ?: fresh
        val bid = brandId
        sending = true
        showMessage("檢查這天的預約…")
        render()
        val ymd = date.toString()
        Thread {
            val r = if (dayRecords[ymd] != null) null else fetchDay(ymd)
            main.post {
                if (!alive()) return@post
                if (r is Api.Result.LoginNeeded) { stop("登入失效，請打開 App 重新登入"); return@post }
                confirmThen(bid, snap, dayRecords[ymd])
            }
        }.start()
    }

    private fun stop(msg: String?) {
        sending = false
        showMessage(msg)
        render()
    }

    /* 跟網頁版同樣的三個確認，一個一個問；按取消就不存。 */
    private fun confirmThen(bid: String, snap: JSONObject, day0: List<Booking>?) {
        val ymd = snap.getString("date")
        val time = snap.getString("time")
        val b = brands.first { it.id == bid }
        val md = Fmt.parseDate(ymd)?.let { Fmt.md(it) } ?: ymd
        val asks = ArrayList<String>()
        val day = day0?.let { others(it) }
        if (day == null) asks.add("這天的預約讀不完整，沒辦法檢查撞單和別家店的行程，仍要存嗎？")
        if (Rules.isOffDay(b, ymd)) asks.add("$md 是公休日，仍要把預約排在這天嗎？")
        if (day != null) {
            val other = Rules.otherBusy(day, bid)
            if (other.isNotEmpty()) {
                val names = other.map { id -> brands.firstOrNull { it.id == id }?.short ?: "別家店" }.joinToString("、")
                asks.add("$md 你在「$names」已經有行程，仍要把預約排在這一家嗎？")
            }
            val near = Rules.nearby(day, bid, time)
            if (near.isNotEmpty()) {
                val who = near.joinToString("、") { it.time + " " + it.name.ifBlank { if (it.type == "income") "已結帳客人" else "客人" } }
                asks.add("注意撞單：當天已有「$who」的預約，時間很接近，仍要儲存嗎？")
            }
        }
        fun next(i: Int) {
            if (!alive()) return
            if (i >= asks.size) {
                val p = Pending(snap.getString("id"), UUID.randomUUID().toString(), bid, snap, System.currentTimeMillis(), if (isEdit) baseRevision else 0L)
                store.savePending(p.toJson())   // 先記下來再送：送到一半被關掉，下次打開還找得到
                pending = p
                send(p)
                return
            }
            AlertDialog.Builder(this)
                .setMessage(asks[i])
                .setPositiveButton("仍要存") { _, _ -> next(i + 1) }
                .setNegativeButton("取消") { _, _ -> stop(null) }
                .setOnCancelListener { stop(null) }
                .show()
        }
        next(0)
    }

    private fun resend() {
        val p = pending ?: return
        sending = true
        render()
        send(p)
    }

    /* 送出 pending。同一個 mutationId＋同一份內容：不管送幾次，雲端只會寫一次、回傳同一個結果。 */
    private fun send(p: Pending) {
        sending = true
        showMessage("存檔中…")
        render()
        Thread {
            val r = Api.saveRecord(applicationContext, p.brandId, p.payload, p.mutationId, p.base)
            main.post { onResult(p, r) }
        }.start()
    }

    private fun onResult(p: Pending, r: Api.Result) {
        val status = if (r is Api.Result.Ok) (try { JSONObject(r.body).optString("status") } catch (e: Exception) { "" }) else ""
        // 確定的結果才清掉 pending；結果不明的留著（關掉小視窗也還在）
        val decided = when (r) {
            is Api.Result.Ok -> status == "ok" || status == "conflict"
            is Api.Result.Failed -> !r.unknown
            is Api.Result.LoginNeeded, is Api.Result.Forbidden -> true
        }
        if (decided) store.clearPending()
        if (!alive()) {
            if (status == "ok") Thread { Refresher.refresh(applicationContext) }.start()
            return
        }
        sending = false
        if (decided) pending = null
        when {
            r is Api.Result.Ok && status == "ok" -> { saved(p); return }
            r is Api.Result.Ok && status == "conflict" && p.isEdit -> {
                // 讀到之後，這筆在網頁版或別的手機被改過（或刪掉）了：不蓋掉別人的修改
                done = true
                showMessage("這筆預約剛剛在別的地方被改過，這次的修改沒有存。請關掉小視窗重新打開再改。")
            }
            r is Api.Result.Ok && status == "conflict" -> {
                // 新紀錄的 id 是這次才產生的，雲端已經有同一個 id 幾乎不可能（不是前一次按的那筆：同一次重送雲端回的是 ok）
                done = true
                showMessage("雲端已經有同一個編號的紀錄，這筆沒有存。請關掉小視窗重新開一次再存。")
            }
            r is Api.Result.Ok -> showMessage("雲端回的資料看不懂，不確定有沒有存進去。按「再送一次」不會存兩筆。")
            r is Api.Result.LoginNeeded -> showMessage("沒存到：登入失效，請打開 App 重新登入。")
            r is Api.Result.Forbidden -> showMessage("沒存到：這個帳號不能新增預約。")
            r is Api.Result.Failed && r.unknown -> showMessage("不確定有沒有存進去（${r.message}）。按「再送一次」不會存兩筆。")
            r is Api.Result.Failed -> showMessage("沒存到：${r.message}。改好可以再按「存」。")
        }
        render()
    }

    private fun saved(p: Pending) {
        val ch = p.payload.optString("channel")
        if (ch.isNotEmpty()) store.lastChannel = ch
        val b = brands.firstOrNull { it.id == p.brandId }
        val ymd = p.payload.optString("date")
        val t = p.payload.optString("time")
        val md = Fmt.parseDate(ymd)?.let { Fmt.md(it) } ?: ymd
        Toast.makeText(applicationContext, (if (p.isEdit) "已修改預約：" else "已新增預約：") + "${p.payload.optString("name")}（${b?.short ?: ""} $md${if (t.isNotEmpty()) " $t" else ""}）",
            Toast.LENGTH_LONG).show()
        val app = applicationContext
        Thread { Refresher.refresh(app) }.start()   // 小工具馬上更新
        finish()
    }

    /* 打開小視窗時，上一次按「存」還不知道結果：先問要再送一次還是放棄。 */
    private fun showPendingPrompt() {
        val p = pending ?: return
        val pl = p.payload
        val b = brands.firstOrNull { it.id == p.brandId }
        val ymd = pl.optString("date")
        val md = Fmt.parseDate(ymd)?.let { Fmt.md(it) } ?: ymd
        val t = pl.optString("time")
        showMessage("上一次按「存」的${if (p.isEdit) "修改" else ""}「${pl.optString("name")}　${b?.short ?: ""} $md${if (t.isNotEmpty()) " $t" else ""}」還不確定有沒有存進去。" +
            "按「再送一次」不會存兩筆；不要這筆就按「放棄這筆」。")
        render()
    }

    private fun giveUp() {
        AlertDialog.Builder(this)
            .setMessage("放棄這筆？如果它其實已經存進去了，會照樣出現在預約列表裡，要刪請到網頁版。")
            .setPositiveButton("放棄") { _, _ ->
                store.clearPending()
                pending = null
                showMessage(null)
                render()
                loadDay(date.toString())
                if (isEdit && basePayload == null) loadRecord()
                val app = applicationContext
                Thread { Refresher.refresh(app) }.start()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    companion object {
        const val EXTRA_BRAND = "brand_id"
        const val EXTRA_DATE = "date"
        const val EXTRA_EDIT_ID = "edit_id"
    }
}
