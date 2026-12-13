package tw.lulu.pulipuli.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.File
import java.security.MessageDigest

/* 店家 LOGO（LULU 2026-12-13：兩家店前面放 LOGO）。來源是網頁版「基本資料」上傳的 LOGO（雲端 brand_options 的 store.logo，
   data:image/...;base64,...）。抓到後縮成 96px 存成 App 自己資料夾裡的 PNG；小工具和小視窗從這裡讀。LOGO 不是機密，不加密。 */
object Logos {
    private const val SIZE = 96
    private val memo = HashMap<String, Bitmap?>()

    private fun file(context: Context, brandId: String): File {
        val safe = brandId.replace(Regex("[^A-Za-z0-9_]"), "_")
        return File(File(context.filesDir, "logos").apply { mkdirs() }, "$safe.png")
    }

    /* dataUrl 是 null 或空字串：這家店沒有 LOGO，刪掉舊的。內容沒變就不重寫。 */
    fun save(context: Context, store: Store, brandId: String, dataUrl: String?) {
        val f = file(context, brandId)
        if (dataUrl.isNullOrBlank()) {
            if (f.exists()) f.delete()
            store.saveLogoHash(brandId, null)
            synchronized(memo) { memo.remove(brandId) }
            return
        }
        val hash = MessageDigest.getInstance("SHA-256").digest(dataUrl.toByteArray()).joinToString("") { "%02x".format(it) }
        if (hash == store.logoHash(brandId) && f.exists()) return
        val comma = dataUrl.indexOf(',')
        if (!dataUrl.startsWith("data:image/") || comma < 0) return
        val bytes = try { Base64.decode(dataUrl.substring(comma + 1), Base64.DEFAULT) } catch (e: Exception) { return }
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return
        val scale = SIZE.toFloat() / maxOf(src.width, src.height)
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, maxOf(1, (src.width * scale).toInt()), maxOf(1, (src.height * scale).toInt()), true) else src
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        tmp.renameTo(f)
        store.saveLogoHash(brandId, hash)
        synchronized(memo) { memo[brandId] = bmp }
    }

    fun load(context: Context, brandId: String): Bitmap? = synchronized(memo) {
        if (memo.containsKey(brandId)) return memo[brandId]
        val f = file(context, brandId)
        val b = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
        memo[brandId] = b
        b
    }

    fun clearAll(context: Context) {
        synchronized(memo) { memo.clear() }
        File(context.filesDir, "logos").listFiles()?.forEach { it.delete() }
    }
}
