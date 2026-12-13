package tw.lulu.pulipuli.widget

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/* 加密儲存（同 ALAYA 小工具）：鑰匙放在手機的 Android Keystore（拿不出來），用 AES-GCM 加密後才寫進 App 自己的設定檔。
   存的是登入憑證和上一次抓到的預約（有客人名字，所以也加密）。密碼從來不存。 */
object Crypto {
    private const val ALIAS = "pulipuli_widget_key"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    @Synchronized
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORM)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(body, Base64.NO_WRAP)
    }

    /* 解不開（例如手機重設過鑰匙）就當成沒有，回 null，App 會請她重新登入。 */
    fun decrypt(stored: String?): String? {
        if (stored.isNullOrEmpty()) return null
        return try {
            val parts = stored.split(":", limit = 2)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
            String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (e: Exception) {
            null
        }
    }
}

/* App 的狀態。登入憑證與快取資料加密；時間、狀態碼、email 不是機密，直接存。 */
class Store(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("pulipuli_widget", Context.MODE_PRIVATE)

    /* 雲端資料庫的登入：refresh＝長期憑證（會換新），access＝短期憑證（約 1 小時）。 */
    val refreshToken: String? get() = Crypto.decrypt(prefs.getString(K_REFRESH, null))
    val accessToken: String? get() = Crypto.decrypt(prefs.getString(K_ACCESS, null))
    val accessExpiresAt: Long get() = prefs.getLong(K_ACCESS_EXP, 0L)
    val loggedIn: Boolean get() = refreshToken != null
    val email: String get() = prefs.getString(K_EMAIL, "") ?: ""
    /* owner＝可以新增預約；viewer＝只能看。 */
    val role: String get() = prefs.getString(K_ROLE, "") ?: ""
    val canWrite: Boolean get() = role == "owner"
    /* logged_out：沒登入過或自己登出；expired：雲端說登入失效（例如在網頁版改密碼並登出其他裝置）。 */
    val loginState: String get() = prefs.getString(K_LOGIN_STATE, STATE_LOGGED_OUT) ?: STATE_LOGGED_OUT
    val cacheJson: String? get() = Crypto.decrypt(prefs.getString(K_CACHE, null))
    val fetchedAt: Long get() = prefs.getLong(K_FETCHED_AT, 0L)
    val lastError: String? get() = prefs.getString(K_LAST_ERROR, null)
    val lastAttemptAt: Long get() = prefs.getLong(K_LAST_ATTEMPT_AT, 0L)
    /* 小工具背景透明度 0～100（0＝不透明）。登出不清掉。 */
    val bgTransparency: Int get() = prefs.getInt(K_BG_TRANSPARENCY, DEFAULT_BG_TRANSPARENCY).coerceIn(0, 100)

    fun saveTokens(access: String, refresh: String, expiresAt: Long) {
        prefs.edit()
            .putString(K_ACCESS, Crypto.encrypt(access))
            .putString(K_REFRESH, Crypto.encrypt(refresh))
            .putLong(K_ACCESS_EXP, expiresAt)
            .putString(K_LOGIN_STATE, STATE_OK)
            .commit()
    }

    fun saveAccount(email: String, role: String) {
        prefs.edit().putString(K_EMAIL, email).putString(K_ROLE, role).remove(K_LAST_ERROR).commit()
    }

    fun clearLogin(state: String) {
        prefs.edit()
            .remove(K_ACCESS).remove(K_REFRESH).remove(K_ACCESS_EXP).remove(K_ROLE)
            .remove(K_CACHE).remove(K_FETCHED_AT).remove(K_LAST_ERROR).remove(K_LAST_ATTEMPT_AT).remove(K_PENDING)
            .remove(K_SELECTED_DAY)
            .putString(K_LOGIN_STATE, state)
            .commit()
    }

    fun saveCache(json: String, at: Long) {
        prefs.edit()
            .putString(K_CACHE, Crypto.encrypt(json))
            .putLong(K_FETCHED_AT, at)
            .putLong(K_LAST_ATTEMPT_AT, at)
            .remove(K_LAST_ERROR)
            .commit()
    }

    fun saveError(message: String, at: Long) {
        prefs.edit().putString(K_LAST_ERROR, message).putLong(K_LAST_ATTEMPT_AT, at).commit()
    }

    fun saveBgTransparency(value: Int) {
        prefs.edit().putInt(K_BG_TRANSPARENCY, value.coerceIn(0, 100)).commit()
    }

    /* 按了「存」、還不知道雲端有沒有寫進去的那一筆（有客人名字，加密）。
       內容：{recordId, mutationId, brandId, payload, at}。確定結果（成功、確定沒寫進去）才清掉；
       小視窗關掉、手機重開機都還在，下次打開小視窗會先問要「再送一次」（同一個 mutationId，雲端只會寫一次）或「放棄」。 */
    val pendingJson: String? get() = Crypto.decrypt(prefs.getString(K_PENDING, null))

    fun savePending(json: String) { prefs.edit().putString(K_PENDING, Crypto.encrypt(json)).commit() }

    fun clearPending() { prefs.edit().remove(K_PENDING).commit() }

    /* 外觀（Look）：MODE_SYSTEM／LIGHT／DARK；主色；每家店的顏色（沒設定就用預設）。登出不清掉。 */
    val themeMode: Int get() = prefs.getInt(K_THEME, Look.MODE_SYSTEM)
    val accent: Int get() = prefs.getInt(K_ACCENT, Look.PINK)
    fun brandColor(brandId: String): Int? = if (prefs.contains(K_BRAND_COLOR + brandId)) prefs.getInt(K_BRAND_COLOR + brandId, 0) else null
    fun saveThemeMode(v: Int) { prefs.edit().putInt(K_THEME, v).commit() }
    fun saveAccent(v: Int) { prefs.edit().putInt(K_ACCENT, v).commit() }
    fun saveBrandColor(brandId: String, v: Int) { prefs.edit().putInt(K_BRAND_COLOR + brandId, v).commit() }

    /* 小工具上點選的那一天（點同一格取消）。過了那天自動當成沒選。 */
    var selectedDay: String?
        get() = prefs.getString(K_SELECTED_DAY, null)?.takeIf { it >= Fmt.today().toString() }
        set(v) { prefs.edit().apply { if (v == null) remove(K_SELECTED_DAY) else putString(K_SELECTED_DAY, v) }.commit() }

    /* 店家 LOGO 上次存的版本（內容的雜湊），一樣就不重存。 */
    fun logoHash(brandId: String): String? = prefs.getString(K_LOGO_HASH + brandId, null)
    fun saveLogoHash(brandId: String, h: String?) {
        prefs.edit().apply { if (h == null) remove(K_LOGO_HASH + brandId) else putString(K_LOGO_HASH + brandId, h) }.commit()
    }

    fun clearLogoHashes() {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith(K_LOGO_HASH) }.forEach { remove(it) } }.commit()
    }

    /* 新增預約小視窗記住上次用的管道（下次預設選它）。 */
    var lastChannel: String
        get() = prefs.getString(K_LAST_CHANNEL, null) ?: ""
        set(v) { prefs.edit().putString(K_LAST_CHANNEL, v).commit() }

    companion object {
        const val STATE_OK = "ok"
        const val STATE_LOGGED_OUT = "logged_out"
        const val STATE_EXPIRED = "expired"
        private const val K_ACCESS = "access_enc"
        private const val K_REFRESH = "refresh_enc"
        private const val K_ACCESS_EXP = "access_exp"
        private const val K_EMAIL = "email"
        private const val K_ROLE = "role"
        private const val K_LOGIN_STATE = "login_state"
        private const val K_CACHE = "cache_enc"
        private const val K_FETCHED_AT = "fetched_at"
        private const val K_LAST_ERROR = "last_error"
        private const val K_LAST_ATTEMPT_AT = "last_attempt_at"
        private const val K_BG_TRANSPARENCY = "bg_transparency"
        private const val K_LAST_CHANNEL = "last_channel"
        private const val K_PENDING = "pending_enc"
        private const val K_THEME = "theme_mode"
        private const val K_ACCENT = "accent_color"
        private const val K_BRAND_COLOR = "brand_color_"
        private const val K_SELECTED_DAY = "selected_day"
        private const val K_LOGO_HASH = "logo_hash_"
        const val DEFAULT_BG_TRANSPARENCY = 5
    }
}
