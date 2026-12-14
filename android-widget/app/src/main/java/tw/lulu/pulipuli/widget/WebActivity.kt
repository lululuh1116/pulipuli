package tw.lulu.pulipuli.widget

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/* PuliPuli 主畫面（LULU 2026-12-13 Q51A、Q53A）：打開 App 就是網頁版 PuliPuli，裝在 App 裡、沒有網址列。
   網頁版程式只有一份（GitHub Pages），改網頁版 App 裡就跟著變；網頁版用瀏覽器開照樣能登入（LULU：網頁登入端也要留著）。
   App 給網頁一個小橋（PuliPuliApp）：一起登入／登出小工具、桌面小工具設定、存檔到手機「下載」。
   小橋只對 PuliPuli 自己的網址開放；連到別的網站一律交給瀏覽器開。 */
class WebActivity : Activity() {
    private lateinit var web: WebView
    private var fileCallback: ValueCallback<Array<Uri>>? = null
    @Volatile private var currentUrl: String = ""
    private var pageReady = false          // 網頁載完才開設定分頁（審查 #1245）
    private var pendingTab: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true          // 網頁版的資料存在 localStorage
            databaseEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = true
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
        }
        web.addJavascriptInterface(Bridge(), "PuliPuliApp")
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                if (isOurs(url)) return false
                // 連到別的網站（例如 GitHub 建立權杖的頁面）交給瀏覽器
                try { startActivity(Intent(Intent.ACTION_VIEW, request.url)) } catch (e: Exception) { }
                return true
            }
            override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) { currentUrl = url; pageReady = false }
            override fun onPageFinished(view: WebView, url: String) {
                currentUrl = url
                pageReady = true
                openPendingTab()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            // 網頁版的「選檔案」（換 LOGO、背景圖、匯入備份）
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                fileCallback?.onReceiveValue(null)
                fileCallback = callback
                val chooser = params.createIntent()
                // 匯入備份（.json）在有些手機的檔案管理員會反灰選不到：不是只選圖片時改成什麼檔案都能選（審查 #1245）
                val accept = params.acceptTypes.filter { it.isNotBlank() }
                if (accept.isEmpty() || accept.any { !it.startsWith("image/") }) chooser.type = "*/*"
                return try { startActivityForResult(chooser, REQ_FILE); true }
                catch (e: Exception) { fileCallback = null; Toast.makeText(this@WebActivity, "這支手機沒有可以選檔案的 App", Toast.LENGTH_LONG).show(); false }
            }
        }
        pendingTab = intent?.getStringExtra(EXTRA_TAB)
        intent?.removeExtra(EXTRA_TAB)
        if (savedInstanceState != null && web.restoreState(savedInstanceState) != null) {
            currentUrl = web.url ?: ""   // 被系統收掉再回來：網址要補回來，小橋才認得（審查 #1245）
        } else {
            web.loadUrl(Config.WEB_URL)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_TAB)?.let { pendingTab = it; intent.removeExtra(EXTRA_TAB) }
        openPendingTab()
    }

    /* 小工具上點「預約」標題：打開設定的「桌面小工具」分頁（網頁還沒載完就等載完再開）。 */
    private fun openPendingTab() {
        if (!pageReady || pendingTab != "widget") return
        pendingTab = null
        web.evaluateJavascript("window.openSettings && openSettings('widget')", null)
    }

    /* 打開 App 時：小工具的資料舊了就順便更新（有些手機放著不動時不讓背景上網；恩恩 2026-12-14） */
    override fun onResume() {
        super.onResume()
        Scheduler.refreshIfStale(applicationContext)
    }

    override fun onSaveInstanceState(outState: Bundle) { super.onSaveInstanceState(outState); web.saveState(outState) }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == REQ_FILE) {
            fileCallback?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(resultCode, data))
            fileCallback = null
            return
        }
        super.onActivityResult(requestCode, resultCode, data)
    }

    /* 返回鍵：先關掉網頁裡打開的面板（設定、新增…），沒有面板才離開 App（審查 #1245）。 */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!pageReady) { super.onBackPressed(); return }
        web.evaluateJavascript("(window.__ppAppBack && window.__ppAppBack()) ? 1 : 0") { r ->
            if (r?.trim() == "1") return@evaluateJavascript
            if (web.canGoBack()) web.goBack() else finish()
        }
    }

    override fun onDestroy() {
        (web.parent as? android.view.ViewGroup)?.removeView(web)
        web.destroy()
        super.onDestroy()
    }

    /* 只認 PuliPuli 網頁版自己的網址：https、同一個網域、/pulipuli/ 底下，路徑不能有 ..（審查 #1245）。 */
    private fun isOurs(url: String): Boolean = try {
        val u = Uri.parse(url)
        val home = Uri.parse(Config.WEB_URL)
        u.scheme == "https" && u.host == home.host && u.port == home.port &&
            (u.path ?: "").startsWith(home.path ?: "/") && u.pathSegments.none { it == ".." || it == "." } &&
            u.userInfo == null
    } catch (e: Exception) { false }

    /* 把結果丟回網頁（window.__ppApp(type, json)）。 */
    private fun emit(type: String, data: JSONObject) {
        val js = "window.__ppApp && window.__ppApp(" + JSONObject.quote(type) + "," + data.toString() + ")"
        runOnUiThread { if (!isDestroyed) web.evaluateJavascript(js, null) }
    }

    private fun stateJson(): JSONObject {
        val store = Store(this)
        val cache = Codec.readCache(store.cacheJson)
        val brands = JSONArray()
        cache?.brands?.forEachIndexed { i, b ->
            brands.put(JSONObject().put("id", b.id).put("short", b.short).put("color", Look.hex(Look.brandColor(store, b, i))))
        }
        val presets = JSONArray()
        Look.PRESETS.forEach { (name, c) -> presets.put(JSONObject().put("name", name).put("color", Look.hex(c))) }
        return JSONObject()
            .put("loggedIn", store.loggedIn).put("email", store.email).put("role", store.role)
            .put("loginState", store.loginState)
            .put("theme", store.themeMode).put("accent", Look.hex(store.accent))
            .put("bgTransparency", store.bgTransparency)
            .put("fetchedAt", store.fetchedAt).put("lastError", store.lastError ?: "")
            .put("brands", brands).put("presets", presets)
    }

    /* 網頁那邊呼叫的小橋。每個方法都先確認是 PuliPuli 自己的網頁在叫；要連網路的另開執行緒，做完用 emit 回報。 */
    inner class Bridge {
        private fun ok(): Boolean = isOurs(currentUrl)

        @JavascriptInterface fun version(): String =
            if (ok()) (try { packageManager.getPackageInfo(packageName, 0).versionName ?: "" } catch (e: Exception) { "" }) else ""

        @JavascriptInterface fun widgetState(): String = if (ok()) stateJson().toString() else "{}"

        /* 網頁版登入成功後一起登入小工具（密碼只用這一次，不存）。 */
        @JavascriptInterface fun login(email: String, password: String) {
            if (!ok()) return
            Thread {
                val err = try { Auth.login(applicationContext, email.trim(), password) } catch (e: Exception) { "登入沒成功：發生錯誤" }
                emit("login", JSONObject().put("ok", err == null).put("message", err ?: "").put("state", stateJson()))
            }.start()
        }

        @JavascriptInterface fun logout() {
            if (!ok()) return
            Auth.logout(applicationContext)
            emit("state", stateJson())
        }

        @JavascriptInterface fun setTheme(mode: Int) {
            if (!ok() || mode !in 0..2) return
            Store(applicationContext).saveThemeMode(mode); WidgetRenderer.updateAll(applicationContext)
        }

        @JavascriptInterface fun setAccent(hex: String) {
            if (!ok()) return
            Look.parse(hex)?.let { Store(applicationContext).saveAccent(it); WidgetRenderer.updateAll(applicationContext) }
        }

        @JavascriptInterface fun setBrandColor(brandId: String, hex: String) {
            if (!ok()) return
            Look.parse(hex)?.let { Store(applicationContext).saveBrandColor(brandId, it); WidgetRenderer.updateAll(applicationContext) }
        }

        @JavascriptInterface fun setBgTransparency(value: Int) {
            if (!ok()) return
            Store(applicationContext).saveBgTransparency(value.coerceIn(0, 100)); WidgetRenderer.updateAll(applicationContext)
        }

        @JavascriptInterface fun refreshNow() {
            if (!ok()) return
            Thread {
                val out = try { Refresher.refresh(applicationContext) } catch (e: Exception) { null }
                val msg = when (out) {
                    is Refresher.Outcome.Ok -> "已更新"
                    is Refresher.Outcome.LoginNeeded -> "小工具的登入已失效，請重新登入。"
                    is Refresher.Outcome.Failed -> "更新沒成功：${out.message}"
                    null -> "更新沒成功：發生錯誤"
                }
                emit("refresh", JSONObject().put("message", msg).put("state", stateJson()))
            }.start()
        }

        /* 網頁版的「下載」（匯出備份、報表圖、預約表圖）：存到手機的「下載」資料夾。 */
        @JavascriptInterface fun saveFile(name: String, mime: String, base64: String) {
            if (!ok()) return
            val app = applicationContext
            // 只存網頁版會下載的那幾種檔（備份 .json、報表／預約表圖），大小有上限（審查 #1245）
            val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().take(120)
            val ext = safe.substringAfterLast('.', "").lowercase()
            val type = SAVE_TYPES[ext]
            val msg0 = when {
                type == null || safe.startsWith(".") -> "這種檔案不能存"
                base64.length > MAX_SAVE_BASE64 -> "檔案太大，存不下來"
                else -> null
            }
            if (msg0 != null) { runOnUiThread { Toast.makeText(app, msg0, Toast.LENGTH_LONG).show() }; return }
            Thread {
                val msg = try {
                    saveToDownloads(app, safe, type!!, Base64.decode(base64, Base64.DEFAULT))
                } catch (e: Exception) { "存檔沒成功：${e.message ?: "發生錯誤"}" }
                runOnUiThread { Toast.makeText(app, msg, Toast.LENGTH_LONG).show() }
            }.start()
        }
    }

    private fun saveToDownloads(ctx: android.content.Context, name: String, mime: String, bytes: ByteArray): String {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return "存檔沒成功：手機不讓存"
            try {
                resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: throw IllegalStateException("手機不讓存")
                values.clear(); values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                try { resolver.delete(uri, null, null) } catch (x: Exception) { }   // 寫到一半失敗：不留壞掉的檔
                throw e
            }
            return "已存到手機的「下載」：$name"
        }
        // Android 9 以前：存到 App 自己的下載資料夾（不用另外要權限）；同名不覆蓋
        val dir = (ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: ctx.filesDir).apply { mkdirs() }
        var f = File(dir, name)
        var n = 1
        while (f.exists()) { f = File(dir, name.substringBeforeLast('.') + "($n)." + name.substringAfterLast('.')); n++ }
        f.writeBytes(bytes)
        return "已存檔：${f.name}（在檔案管理的 Android/data/tw.lulu.pulipuli.widget 裡）"
    }

    companion object {
        const val EXTRA_TAB = "tab"
        private const val REQ_FILE = 41
        private const val MAX_SAVE_BASE64 = 40 * 1024 * 1024   // 約 30MB
        private val SAVE_TYPES = mapOf("json" to "application/json", "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg")
    }
}
