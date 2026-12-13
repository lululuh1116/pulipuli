package tw.lulu.pulipuli.widget

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import java.time.Instant
import org.json.JSONObject

/* App 主畫面。沒登入：用 PuliPuli 網頁版同一組 email、密碼登入。登入後：登入狀態、立即更新小工具、背景透明度、登出。
   密碼只在按「登入」的當下送給雲端，送完就從輸入框清掉；不存、不寫 log。 */
class MainActivity : Activity() {
    private lateinit var store: Store
    private lateinit var loginGroup: View
    private lateinit var statusGroup: View
    private lateinit var emailView: EditText
    private lateinit var passwordView: EditText
    private lateinit var loginButton: Button
    private lateinit var loginMessage: TextView
    private lateinit var statusText: TextView
    private lateinit var roleText: TextView
    private lateinit var fetchedText: TextView
    private lateinit var errorText: TextView
    private lateinit var refreshButton: Button
    private lateinit var refreshMessage: TextView
    private lateinit var logoutButton: TextView
    private lateinit var transparencyLabel: TextView
    private lateinit var transparencySeek: SeekBar

    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(Look.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        // 沒登入時一打開就擋截圖（輸入密碼的畫面），不等到 onResume
        if (!store.loggedIn) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(R.layout.activity_main)
        loginGroup = findViewById(R.id.login_group)
        statusGroup = findViewById(R.id.status_group)
        emailView = findViewById(R.id.email)
        passwordView = findViewById(R.id.password)
        loginButton = findViewById(R.id.login_button)
        loginMessage = findViewById(R.id.login_message)
        statusText = findViewById(R.id.status_text)
        roleText = findViewById(R.id.role_text)
        fetchedText = findViewById(R.id.fetched_text)
        errorText = findViewById(R.id.error_text)
        refreshButton = findViewById(R.id.refresh_button)
        refreshMessage = findViewById(R.id.refresh_message)
        logoutButton = findViewById(R.id.logout_button)
        transparencyLabel = findViewById(R.id.transparency_label)
        transparencySeek = findViewById(R.id.transparency_seek)
        if (store.email.isNotEmpty()) emailView.setText(store.email)
        setupTransparency()
        val howtoBody = findViewById<TextView>(R.id.howto_body)
        val howtoToggle = findViewById<TextView>(R.id.howto_toggle)
        findViewById<View>(R.id.howto_head).setOnClickListener {
            val open = howtoBody.visibility != View.VISIBLE
            howtoBody.visibility = if (open) View.VISIBLE else View.GONE
            howtoToggle.text = if (open) "收起 ▴" else "展開 ▾"
        }
        loginButton.setOnClickListener { doLogin() }
        passwordView.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) { doLogin(); true } else false
        }
        refreshButton.setOnClickListener { doRefresh() }
        logoutButton.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage("要登出嗎？登出後小工具會顯示「請打開 App 登入」。網頁版不受影響。")
                .setPositiveButton("登出") { _, _ -> doLogout() }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun setupTransparency() {
        val current = store.bgTransparency
        transparencySeek.progress = current / 5
        transparencyLabel.text = "$current%"
        transparencySeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val value = progress * 5
                transparencyLabel.text = "$value%"
                store.saveBgTransparency(value)
                WidgetRenderer.updateAll(applicationContext)
            }
            override fun onStartTrackingTouch(bar: SeekBar) {}
            override fun onStopTrackingTouch(bar: SeekBar) {}
        })
    }

    private fun alive() = !isFinishing && !isDestroyed

    /* 背景工作；發生沒預料到的錯誤時，也要把按鈕恢復（finally 交給呼叫的人）。 */
    private fun background(work: () -> Unit) = Thread { try { work() } catch (e: Exception) { } }.start()

    private fun render() {
        val loggedIn = store.loggedIn
        // 只有輸入密碼的登入頁擋截圖和最近使用的縮圖
        if (loggedIn) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        loginGroup.visibility = if (loggedIn) View.GONE else View.VISIBLE
        statusGroup.visibility = if (loggedIn) View.VISIBLE else View.GONE
        if (!loggedIn) {
            paintButtons()
            if (loginMessage.text.isNullOrEmpty() && store.loginState == Store.STATE_EXPIRED) {
                loginMessage.text = "登入已經失效（例如在網頁版改了密碼並登出其他裝置），請重新登入。"
            }
            return
        }
        paintButtons()
        buildLook()
        statusText.text = "已登入：${store.email}"
        roleText.text = if (store.canWrite) "店家帳號，可以新增預約" else "這個帳號只能看，不能新增預約"
        val fetchedAt = store.fetchedAt
        fetchedText.text = if (fetchedAt > 0L) Fmt.shortTime(Instant.ofEpochMilli(fetchedAt)) else "還沒抓過"
        val err = store.lastError?.takeIf { store.lastAttemptAt > fetchedAt }
        errorText.visibility = if (err != null) View.VISIBLE else View.GONE
        errorText.text = if (err != null) "上次更新失敗：$err" else ""
    }

    private fun doLogin() {
        if (!loginButton.isEnabled) return   // 登入中，鍵盤的「完成」再按一次不理
        val email = emailView.text?.toString()?.trim() ?: ""
        val password = passwordView.text?.toString() ?: ""
        if (email.isEmpty() || password.isEmpty()) {
            loginMessage.text = "請輸入 email 和密碼。"
            return
        }
        passwordView.text?.clear()
        loginButton.isEnabled = false
        loginMessage.text = "登入中…"
        background {
            var message = "登入沒成功：發生錯誤"
            var refreshed: Refresher.Outcome? = null
            try {
                val result = Api.login(email, password)
                message = when (result) {
                    is Api.AuthResult.Ok -> {
                        // 先用這次拿到的憑證確認是 PuliPuli 的帳號，確認了才存進手機（審查 #1229）
                        val m = Api.membershipWith(result.tokens.access)
                        val role = if (m is Api.Result.Ok) (try { JSONObject(m.body).optString("role", "") } catch (e: Exception) { "" }) else ""
                        if (role == "owner" || role == "viewer") {
                            synchronized(Session.lock) {
                                store.saveTokens(result.tokens.access, result.tokens.refresh, result.tokens.expiresAt)
                                store.saveAccount(email, role)
                            }
                            Scheduler.ensurePeriodic(applicationContext)
                            refreshed = Refresher.refresh(applicationContext)
                            ""
                        } else {
                            Api.logout(result.tokens.access)
                            if (m is Api.Result.Ok) "這個帳號不是 PuliPuli 的店家帳號。" else "登入後確認帳號沒成功，請再試一次。"
                        }
                    }
                    is Api.AuthResult.Rejected -> "email 或密碼不對，請再試一次（忘記密碼請找 LULU）。"
                    is Api.AuthResult.TooMany -> "試太多次了，請過幾分鐘再試。"
                    is Api.AuthResult.Failed -> "登入沒成功：${result.message}"
                }
            } finally {
                val msg = message
                val out = refreshed
                runOnUiThread {
                    if (!alive()) return@runOnUiThread
                    loginButton.isEnabled = true
                    loginMessage.text = msg
                    if (out != null) setRefreshMessage(outcomeText(out))
                    render()
                }
            }
        }
    }

    private fun setRefreshMessage(text: String) {
        refreshMessage.text = text
        refreshMessage.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun outcomeText(outcome: Refresher.Outcome?): String = when (outcome) {
        is Refresher.Outcome.Ok -> "已更新"
        is Refresher.Outcome.LoginNeeded -> "登入已失效，請重新登入。"
        is Refresher.Outcome.Failed -> "更新沒成功：${outcome.message}"
        null -> ""
    }

    private fun doRefresh() {
        refreshButton.isEnabled = false
        setRefreshMessage("更新中…")
        background {
            var outcome: Refresher.Outcome? = null
            try {
                outcome = Refresher.refresh(applicationContext)
            } finally {
                val out = outcome
                runOnUiThread {
                    if (!alive()) return@runOnUiThread
                    refreshButton.isEnabled = true
                    setRefreshMessage(if (out == null) "更新沒成功：發生錯誤" else outcomeText(out))
                    render()
                }
            }
        }
    }

    /* 登出：先清掉手機上的登入和客人資料、重畫小工具，再在背景通知雲端（沒網路也照樣登出；審查 #1229）。 */
    private fun doLogout() {
        val access = synchronized(Session.lock) {
            val a = store.accessToken
            store.clearLogin(Store.STATE_LOGGED_OUT)
            Logos.clearAll(applicationContext, store)
            a
        }
        WidgetRenderer.updateAll(applicationContext)
        loginMessage.text = "已登出。"
        setRefreshMessage("")
        render()
        if (access != null) background { Api.logout(access) }
    }

    /* ---------- 外觀與顏色（LULU 2026-12-13） ---------- */

    private val d by lazy { resources.displayMetrics.density }
    private fun dp(v: Float) = (v * d).toInt()

    /* 主要按鈕（登入、立即更新）用主色。 */
    private fun paintButtons() {
        val a = store.accent
        listOf(loginButton, refreshButton).forEach {
            it.backgroundTintList = android.content.res.ColorStateList.valueOf(a)
            it.setTextColor(Look.onColor(a))
        }
    }

    private fun label(text: String) = TextView(this).apply {
        this.text = text; textSize = 13f; setTextColor(getColor(R.color.widget_sub))
        setPadding(0, dp(10f), 0, dp(4f))
    }

    private fun pill(text: String, on: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text; textSize = 13f
        setTextColor(if (on) Look.onColor(store.accent) else getColor(R.color.widget_text))
        background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (on) store.accent else getColor(R.color.chip_off)); cornerRadius = 8f * d
        }
        setPadding(dp(14f), dp(7f), dp(14f), dp(7f))
        setOnClickListener { onClick() }
        layoutParams = android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6f) }
    }

    /* 一排顏色圓點＋色碼輸入框。選到的圓點外面加一圈。 */
    private fun colorRow(current: Int, onPick: (Int) -> Unit): View {
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        val dots = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        Look.PRESETS.forEach { (name, c) ->
            dots.addView(View(this).apply {
                contentDescription = name
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(c)
                    if ((c and 0xFFFFFF) == (current and 0xFFFFFF)) setStroke(dp(3f), getColor(R.color.widget_text))
                }
                setOnClickListener { onPick(c) }
                layoutParams = android.widget.LinearLayout.LayoutParams(dp(28f), dp(28f)).apply { marginEnd = dp(8f) }
            })
        }
        box.addView(android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(dots) })
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f), 0, 0)
        }
        val input = EditText(this).apply {
            setText(Look.hex(current)); textSize = 14f; isSingleLine = true
            setTextColor(getColor(R.color.widget_text))
            filters = arrayOf(android.text.InputFilter.LengthFilter(12))
            background = getDrawable(R.drawable.app_input)
            setPadding(dp(10f), dp(6f), dp(10f), dp(6f))
            layoutParams = android.widget.LinearLayout.LayoutParams(dp(120f), -2)
        }
        row.addView(input)
        row.addView(pill("套用色碼", false) {
            val c = Look.parse(input.text.toString())
            if (c == null) input.error = "色碼像 #F28DB2 這樣，6 個 0～9 或 A～F" else onPick(c)
        }.apply { (layoutParams as android.widget.LinearLayout.LayoutParams).marginStart = dp(8f) })
        box.addView(row)
        return box
    }

    private fun changed(recreateScreen: Boolean) {
        WidgetRenderer.updateAll(applicationContext)
        if (recreateScreen) recreate() else { paintButtons(); buildLook() }
    }

    private fun buildLook() {
        val box = findViewById<android.widget.LinearLayout>(R.id.look_box) ?: return
        box.removeAllViews()
        box.addView(label("外觀").apply { setPadding(0, 0, 0, dp(4f)) })
        val modes = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        listOf(Look.MODE_SYSTEM to "跟隨系統", Look.MODE_LIGHT to "淺色", Look.MODE_DARK to "深色").forEach { (m, t) ->
            modes.addView(pill(t, store.themeMode == m) {
                if (store.themeMode != m) { store.saveThemeMode(m); changed(true) }
            })
        }
        box.addView(modes)
        box.addView(label("主色（今天、選到的日子、按鈕）"))
        box.addView(colorRow(store.accent) { c -> store.saveAccent(c); changed(false) })
        val cache = Codec.readCache(store.cacheJson) ?: return
        cache.brands.forEachIndexed { i, b ->
            val head = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(10f), 0, dp(4f))
            }
            Logos.load(this, b.id)?.let { bmp ->
                head.addView(android.widget.ImageView(this).apply {
                    setImageBitmap(bmp)
                    layoutParams = android.widget.LinearLayout.LayoutParams(dp(18f), dp(18f)).apply { marginEnd = dp(6f) }
                })
            }
            head.addView(TextView(this).apply { text = "${b.short} 的顏色"; textSize = 13f; setTextColor(getColor(R.color.widget_sub)) })
            box.addView(head)
            box.addView(colorRow(Look.brandColor(store, b, i)) { c -> store.saveBrandColor(b.id, c); changed(false) })
        }
    }
}
