package tw.lulu.pulipuli.widget

/* 固定設定。雲端資料庫的網址和公開金鑰跟網頁版 cloud.js 的 CONFIG 同一組（公開金鑰本身讀不到資料，要登入才行）。 */
object Config {
    const val SUPABASE_URL = "https://ckyabndeyzvyxbuatugg.supabase.co"
    const val SUPABASE_KEY = "sb_publishable_M_JSNK7ksnj989CAkJoWPQ_iu92Kp-F"
    /* 網頁版（點小工具標題、細節小視窗的「在 PuliPuli 打開」）。 */
    const val WEB_URL = "https://lululuh1116.github.io/pulipuli/"
    /* 背景更新的間隔；Android 背景排程最短 15 分鐘。 */
    const val REFRESH_MINUTES = 30L
    const val CONNECT_TIMEOUT_MS = 15_000
    const val READ_TIMEOUT_MS = 30_000
    /* 小工具列出的預約最多讀幾筆（今天起）。 */
    const val UPCOMING_LIMIT = 200
}
