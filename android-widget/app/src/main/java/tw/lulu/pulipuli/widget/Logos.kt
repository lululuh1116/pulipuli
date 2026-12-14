package tw.lulu.pulipuli.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.util.Base64
import java.io.File
import java.security.MessageDigest

/* 店家 LOGO（LULU 2026-12-13：兩家店前面放 LOGO）。來源是網頁版「基本資料」上傳的 LOGO（雲端 brand_options 的 store.logo，
   data:image/...;base64,...）。抓到後縮成 96px 存成 App 自己資料夾裡的 PNG；小工具和小視窗從這裡讀。LOGO 不是機密，不加密。
   審查 #1241：大圖先量尺寸再降採樣解碼，避免記憶體不足閃退；檔名用店家 id 的雜湊，不會撞名。 */
object Logos {
    private const val SIZE = 96
    private const val MAX_DATA_URL = 4 * 1024 * 1024   // 超過約 3MB 的圖片不處理
    private const val BAD = "bad:"
    private val memo = HashMap<String, Bitmap?>()
    private val roundMemo = HashMap<String, Bitmap?>()
    private val smallMemo = HashMap<String, Bitmap?>()
    private const val SMALL = 64

    private fun sha(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private fun file(context: Context, brandId: String): File =
        File(File(context.filesDir, "logos").apply { mkdirs() }, sha(brandId).take(32) + ".png")

    /* dataUrl 是 null 或空字串：這家店沒有 LOGO，刪掉舊的。內容沒變就不重寫；同一張壞圖不重試。 */
    fun save(context: Context, store: Store, brandId: String, dataUrl: String?) {
        val f = file(context, brandId)
        if (dataUrl.isNullOrBlank()) {
            if (f.exists()) f.delete()
            store.saveLogoHash(brandId, null)
            synchronized(memo) { memo.remove(brandId); roundMemo.remove(brandId); smallMemo.remove(brandId) }
            return
        }
        val hash = sha(dataUrl)
        val old = store.logoHash(brandId)
        if ((old == hash && f.exists()) || old == BAD + hash) return
        val bmp = decode(dataUrl)
        if (bmp == null) { store.saveLogoHash(brandId, BAD + hash); return }
        val tmp = File(f.parentFile, f.name + ".tmp")
        val ok = try { tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } } catch (e: Exception) { false }
        if (!ok || !(tmp.renameTo(f) || (f.delete() && tmp.renameTo(f)))) { tmp.delete(); return }
        store.saveLogoHash(brandId, hash)
        synchronized(memo) { memo[brandId] = bmp; roundMemo.remove(brandId); smallMemo.remove(brandId) }
    }

    private fun decode(dataUrl: String): Bitmap? {
        val comma = dataUrl.indexOf(',')
        if (!dataUrl.startsWith("data:image/") || comma < 0 || dataUrl.length > MAX_DATA_URL) return null
        val bytes = try { Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT) } catch (e: Exception) { return null }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE) sample *= 2
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (src.width <= 0 || src.height <= 0) return null
        val scale = SIZE.toFloat() / maxOf(src.width, src.height)
        if (scale >= 1f) return src
        val out = Bitmap.createScaledBitmap(src, maxOf(1, (src.width * scale).toInt()), maxOf(1, (src.height * scale).toInt()), true)
        if (out !== src) src.recycle()
        return out
    }

    fun load(context: Context, brandId: String): Bitmap? = synchronized(memo) {
        if (memo.containsKey(brandId)) return memo[brandId]
        val f = file(context, brandId)
        val b = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
        memo[brandId] = b
        b
    }

    /* 圓形的 LOGO（LULU 2026-12-13：LOGO 改成圓形）。從中間裁成正方形再切圓；同一張重複用（小工具傳圖時才會去重）。 */
    fun round(context: Context, brandId: String): Bitmap? {
        synchronized(memo) { if (roundMemo.containsKey(brandId)) return roundMemo[brandId] }
        val src = load(context, brandId)
        val out = src?.let { b ->
            val side = minOf(b.width, b.height)
            val sq = Bitmap.createBitmap(b, (b.width - side) / 2, (b.height - side) / 2, side, side)
            val o = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(sq, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            Canvas(o).drawCircle(side / 2f, side / 2f, side / 2f, paint)
            o
        }
        synchronized(memo) { roundMemo[brandId] = out }
        return out
    }

    /* 小工具上用的小張圓形 LOGO（按鈕、財務、清單都很小；縮小後每次重畫傳給桌面的資料少很多，換週比較不會卡）。 */
    fun small(context: Context, brandId: String): Bitmap? {
        synchronized(memo) { if (smallMemo.containsKey(brandId)) return smallMemo[brandId] }
        val r = round(context, brandId)
        val out = r?.let { if (it.width <= SMALL) it else Bitmap.createScaledBitmap(it, SMALL, SMALL, true) }
        synchronized(memo) { smallMemo[brandId] = out }
        return out
    }

    /* 登出時清掉（換帳號不留前一個帳號的 LOGO）。 */
    fun clearAll(context: Context, store: Store) {
        synchronized(memo) { memo.clear(); roundMemo.clear(); smallMemo.clear() }
        File(context.filesDir, "logos").listFiles()?.forEach { it.delete() }
        store.clearLogoHashes()
    }
}
