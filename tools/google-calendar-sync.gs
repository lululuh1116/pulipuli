/**
 * PuliPuli 預約 → Google 日曆（單向同步）
 *
 * 做什麼：每 15 分鐘讀一次 PuliPuli 的雲端資料庫（Supabase），把兩家店的預約
 *         寫進一個專用的 Google 日曆（只新增、修改、刪除這個日曆裡由本程式建立的活動）。
 * 放哪裡：andyluh831116 的 Google Apps Script（script.google.com）。
 * 登入：用一個只能看、不能改的帳號（CONFIG.CLOUD_EMAIL）。密碼由 LULU 自己填在
 *       「專案設定 → 指令碼屬性」，名稱 PP_PASSWORD；程式只在第一次（或登入失效時）用它換登入憑證，
 *       之後用會自動更新的憑證（存在指令碼屬性 ppRefresh），不把密碼寫進程式。
 * 第一次：填好 PP_PASSWORD，選 setup 按「執行」，照畫面按同意。
 * 退回舊做法：CONFIG.SOURCE 改成 'gist'，填 BACKUP_URL（讀 Gist 備份）。
 * 注意：只會從 App 同步到日曆。在日曆上改的內容，下次同步會被蓋回 App 的樣子。
 */
const CONFIG = {
  SOURCE: 'cloud',     // 'cloud'＝雲端資料庫（2026-12-13 LULU Q41A）；'gist'＝舊的 Gist 備份
  SUPABASE_URL: 'https://ckyabndeyzvyxbuatugg.supabase.co',
  SUPABASE_KEY: 'sb_publishable_M_JSNK7ksnj989CAkJoWPQ_iu92Kp-F',  // 公開金鑰（網頁版也放在 cloud.js），本身讀不到資料，要登入才行
  CLOUD_EMAIL: 'andyluh831116+pulipuli-calendar@gmail.com',        // 日曆專用、只能看的帳號
  BACKUP_URL: '在這裡貼上雲端備份網址',     // 只有 SOURCE='gist' 才用：https://gist.githubusercontent.com/帳號/備份ID/raw/pulipuli-data.json
  CALENDAR_NAME: '恩恩預約表',
  DURATION_MIN: 120,   // 有時間的預約，在日曆上佔多久（分鐘）
  PAST_DAYS: 30,       // 同步範圍：過去幾天
  FUTURE_DAYS: 180,    // 同步範圍：未來幾天
  EVERY_MIN: 15,       // 多久同步一次，只能填 1、5、10、15、30
  STUDIO: {'ouo_fish.nail': 'OUO', 'Pulipuli.studio': 'PULI'}  // 標題裡的工作室簡稱（照 App 裡的店名）；沒列到的店用完整店名
};
const TZ_OFFSET = '+08:00';
const TAG = 'ppKey';
const TAG_HASH = 'ppHash';

/* 第一次執行：建立專用日曆、設定每 15 分鐘自動同步，並馬上同步一次 */
function setup() {
  const cal = getCalendar_();
  ScriptApp.getProjectTriggers()
    .filter(t => t.getHandlerFunction() === 'sync')
    .forEach(t => ScriptApp.deleteTrigger(t));
  ScriptApp.newTrigger('sync').timeBased().everyMinutes(CONFIG.EVERY_MIN).create();
  sync();
  Logger.log('設定完成：日曆「' + cal.getName() + '」，每 ' + CONFIG.EVERY_MIN + ' 分鐘同步一次。');
}

/* 停用自動同步（日曆和裡面的活動都保留） */
function stopSync() {
  ScriptApp.getProjectTriggers()
    .filter(t => t.getHandlerFunction() === 'sync')
    .forEach(t => ScriptApp.deleteTrigger(t));
  Logger.log('已停用自動同步。');
}

function sync() {
  const lock = LockService.getScriptLock();
  if (!lock.tryLock(30000)) return;
  try {
    const now = new Date();
    const from = new Date(now.getTime() - CONFIG.PAST_DAYS * 864e5);
    const to = new Date(now.getTime() + CONFIG.FUTURE_DAYS * 864e5);
    const payload = CONFIG.SOURCE === 'gist' ? fetchBackup_() : fetchCloud_(ymd_(from), ymd_(to));
    const wanted = buildWanted(payload, ymd_(from), ymd_(to));
    const cal = getCalendar_();
    const res = applyToCalendar(cal, wanted, from, to);
    Logger.log('同步完成：新增 ' + res.created + '、更新 ' + res.updated + '、刪除 ' + res.deleted + '、沒變 ' + res.same);
  } finally {
    lock.releaseLock();
  }
}

/* 舊做法：讀 Gist 備份（CONFIG.SOURCE='gist'） */
function fetchBackup_() {
  if (!/^https:\/\//.test(CONFIG.BACKUP_URL)) throw new Error('還沒填 BACKUP_URL');
  const resp = UrlFetchApp.fetch(CONFIG.BACKUP_URL, { muteHttpExceptions: true, headers: { 'Cache-Control': 'no-cache' } });
  if (resp.getResponseCode() !== 200) throw new Error('讀不到雲端備份，HTTP ' + resp.getResponseCode());
  const payload = JSON.parse(resp.getContentText('UTF-8'));
  if (!payload || !Array.isArray(payload.brands) || !payload.data) throw new Error('雲端備份格式不對，這次不同步');
  return payload;
}

/* ===== 雲端資料庫（Supabase） ===== */

/* 讀雲端資料庫，組成跟 Gist 備份一樣的形狀（{brands, data:{品牌id:{records, opts}}}），後面的 buildWanted 不用改。
   只讀同步範圍內、沒刪除的預約和收入；任何一步讀不到就丟錯，這次不同步、不刪日曆。 */
function fetchCloud_(fromYmd, toYmd) {
  const token = cloudToken_();
  const brands = cloudGetAll_(token, 'brands', 'select=id,payload,deleted&order=id');
  const stores = cloudGetAll_(token, 'brand_options', 'select=brand_id,store:payload->store&order=brand_id');
  const recs = cloudGetAll_(token, 'records',
    'select=brand_id,payload&deleted=is.false&type=in.(booking,income)' +
    '&date=gte.' + encodeURIComponent(fromYmd) + '&date=lte.' + encodeURIComponent(toYmd) +
    '&order=brand_id,id');
  return cloudToPayload(brands, stores, recs);
}

/* 純計算：把三張表組成備份的形狀，方便測試 */
function cloudToPayload(brands, stores, recs) {
  if (!Array.isArray(brands) || !brands.length) throw new Error('雲端資料庫讀不到任何品牌，這次不同步');
  const payload = { brands: [], data: {} };
  brands.forEach(b => {
    const p = Object.assign({}, b.payload || {}, { id: b.id });
    if (b.deleted) p.deleted = true; else delete p.deleted;   // 以資料表的刪除欄為準（payload 裡殘留的舊標記不算）
    payload.brands.push(p);
    payload.data[b.id] = { records: [], opts: {} };
  });
  (stores || []).forEach(o => {
    const d = payload.data[o.brand_id];
    if (d && o.store && typeof o.store === 'object') d.opts.store = o.store;
  });
  (recs || []).forEach(r => {
    const d = payload.data[r.brand_id];
    if (d && r.payload && typeof r.payload === 'object') d.records.push(r.payload);
  });
  return payload;
}

/* 分頁讀完一張表（雲端一次最多回 1000 筆）。請雲端一起回總筆數（Content-Range），讀完核對：
   就算雲端的單次上限被調得比 1000 小，也不會把「沒讀完」當成「讀完了」而把日曆上的預約刪掉。 */
function cloudGetAll_(token, table, query) {
  const PAGE = 1000;
  const out = [];
  let total = null;
  for (let offset = 0, guard = 0; offset < 100000 && guard < 1000; offset = out.length, guard++) {
    const resp = UrlFetchApp.fetch(CONFIG.SUPABASE_URL + '/rest/v1/' + table + '?' + safeQuery_(query) +
      '&limit=' + PAGE + '&offset=' + offset, {
      muteHttpExceptions: true,
      headers: { apikey: CONFIG.SUPABASE_KEY, Authorization: 'Bearer ' + token, Prefer: 'count=exact' }
    });
    const code = resp.getResponseCode();
    if (code !== 200 && code !== 206) throw new Error('讀不到雲端資料庫（' + table + '），HTTP ' + code);
    const rows = JSON.parse(resp.getContentText('UTF-8'));
    if (!Array.isArray(rows)) throw new Error('雲端資料庫回傳格式不對（' + table + '），這次不同步');
    const m = /\/(\d+)\s*$/.exec(String(headerOf_(resp, 'Content-Range') || ''));
    if (m) total = Number(m[1]);
    rows.forEach(x => out.push(x));
    if (total !== null ? out.length >= total : rows.length < PAGE) break;
    if (!rows.length) break;
  }
  if (total === null) throw new Error('雲端資料庫沒有回總筆數（' + table + '），這次不同步');
  if (out.length !== total) throw new Error('雲端資料庫（' + table + '）只讀到 ' + out.length + '／' + total + ' 筆，這次不同步');
  return out;
}

/* Apps Script 的 UrlFetchApp 不收網址裡的「>」「(」「)」這類字元（2026-12-13 實跑：「下列引數無效」），先換成 %3E 這種寫法；雲端讀到時會換回來。 */
function safeQuery_(q) {
  return String(q).replace(/[<>()"' ]/g, c => '%' + c.charCodeAt(0).toString(16).toUpperCase().padStart(2, '0'));
}

function headerOf_(resp, name) {
  const h = resp.getHeaders() || {};
  const k = Object.keys(h).filter(x => x.toLowerCase() === name.toLowerCase())[0];
  return k ? h[k] : null;
}

/* 換登入憑證：先用存著的 ppRefresh；雲端明確說它失效才用 PP_PASSWORD 重新登入。
   雲端暫時有問題（429、5xx、連不上）就這次不同步，不丟掉 ppRefresh、也不馬上改用密碼。密碼不寫進記錄。 */
function cloudToken_() {
  const props = PropertiesService.getScriptProperties();
  const rt = props.getProperty('ppRefresh');
  if (rt) {
    const r = cloudAuth_('refresh_token', { refresh_token: rt });
    if (r.ok) { props.setProperty('ppRefresh', r.refresh_token); return r.access_token; }
    if (!r.rejected) throw new Error('雲端暫時換不了登入憑證（HTTP ' + r.code + '），這次不同步');
    props.deleteProperty('ppRefresh');
  }
  const pw = props.getProperty('PP_PASSWORD');
  if (!pw) throw new Error('還沒在「指令碼屬性」填 PP_PASSWORD（日曆帳號的密碼）');
  const r = cloudAuth_('password', { email: CONFIG.CLOUD_EMAIL, password: pw });
  if (r.ok) { props.setProperty('ppRefresh', r.refresh_token); return r.access_token; }
  if (r.rejected) throw new Error('日曆帳號登入失敗（HTTP ' + r.code + '）：檢查 PP_PASSWORD 是不是跟帳號密碼一樣');
  throw new Error('雲端暫時不能登入（HTTP ' + r.code + '），這次不同步');
}

/* 回 {ok, access_token, refresh_token} 或 {ok:false, rejected, code}。rejected＝雲端明確拒絕（400／401／403）。 */
function cloudAuth_(grant, body) {
  let resp;
  try {
    resp = UrlFetchApp.fetch(CONFIG.SUPABASE_URL + '/auth/v1/token?grant_type=' + grant, {
      method: 'post', contentType: 'application/json', muteHttpExceptions: true,
      headers: { apikey: CONFIG.SUPABASE_KEY },
      payload: JSON.stringify(body)
    });
  } catch (e) {
    return { ok: false, rejected: false, code: '連不上' };
  }
  const code = resp.getResponseCode();
  if (code === 200) {
    let j = null;
    try { j = JSON.parse(resp.getContentText('UTF-8')); } catch (e) { j = null; }
    if (j && j.access_token && j.refresh_token) return { ok: true, access_token: j.access_token, refresh_token: j.refresh_token };
    return { ok: false, rejected: false, code: code };
  }
  return { ok: false, rejected: code === 400 || code === 401 || code === 403, code: code };
}

function getCalendar_() {
  const props = PropertiesService.getScriptProperties();
  const id = props.getProperty('calendarId');
  let cal = id ? CalendarApp.getCalendarById(id) : null;
  if (!cal) {
    cal = CalendarApp.createCalendar(CONFIG.CALENDAR_NAME, { timeZone: 'Asia/Taipei' });
    props.setProperty('calendarId', cal.getId());
  }
  return cal;
}

/* 從雲端備份算出「日曆上應該有哪些活動」。純計算，不碰日曆，方便測試 */
function buildWanted(payload, fromYmd, toYmd) {
  const out = {};
  (payload.brands || []).forEach(b => {
    if (!b || b.deleted) return;
    const d = payload.data[b.id];
    if (!d || !Array.isArray(d.records)) throw new Error('雲端備份缺少「' + (b.name || b.id) + '」的資料，這次不同步');
    const store = (d.opts && d.opts.store && d.opts.store.name) || b.name || '店';
    const studio = CONFIG.STUDIO[store] || store;
    d.records.forEach(r => {
      if (!r || r.deleted || !r.date || r.date < fromYmd || r.date > toYmd) return;
      let name, time, paid = false;
      if (r.type === 'booking') { name = r.name; time = r.time; }
      else if (r.type === 'income' && r.bkTime) { name = r.customer || r.bkName; time = r.bkTime; paid = true; }
      else return;
      const ev = {
        key: b.id + ':' + r.id,
        title: '【美甲預約】' + (name || '客人') + '-' + studio,
        date: r.date,
        time: /^\d{1,2}:\d{2}$/.test(time || '') ? (time.length === 4 ? '0' + time : time) : '',
        desc: descOf_(r, store, paid)
      };
      ev.hash = JSON.stringify([ev.title, ev.date, ev.time, ev.desc, CONFIG.DURATION_MIN]);
      out[ev.key] = ev;
    });
  });
  return out;
}

function descOf_(r, store, paid) {
  const lines = ['店家：' + store, '狀態：' + (paid ? '已結帳' : '未結帳')];
  if (paid) {
    const bd = r.breakdown || {};
    const items = [];
    if (bd.base && bd.base.name) items.push(bd.base.name);
    if (bd.removal && bd.removal.name) items.push(bd.removal.name);
    (bd.addons || []).forEach(a => a && a.name && items.push(a.name));
    if (items.length) lines.push('項目：' + items.join('+'));
    if (r.note) lines.push('備註：' + r.note);
  } else {
    if (r.channel) lines.push('管道：' + r.channel);
    const pl = r.plans || (r.plan ? [r.plan] : []);
    if (pl.length) lines.push('項目：' + pl.map(p => p && p.name).filter(Boolean).join('+'));
    if (r.planNote) lines.push('備註：' + r.planNote);
    if (r.deposit > 0) lines.push('訂金：$' + r.deposit);
  }
  lines.push('（由 PuliPuli 自動同步，在這裡修改會被蓋掉）');
  return lines.join('\n');
}

/* 照「應該有的活動」去改日曆；只動帶有本程式標記的活動 */
function applyToCalendar(cal, wanted, from, to) {
  const res = { created: 0, updated: 0, deleted: 0, same: 0 };
  const existing = cal.getEvents(from, to);
  const seen = {};
  const ops = [];
  existing.forEach(e => {
    const key = e.getTag(TAG);
    if (!key) return;                     // 不是本程式建的，不動
    const w = wanted[key];
    if (!w || seen[key]) { ops.push(() => { e.deleteEvent(); res.deleted++; }); return; }
    seen[key] = true;
    if (e.getTag(TAG_HASH) === w.hash) { res.same++; return; }
    ops.push(() => { e.deleteEvent(); createEvent_(cal, w); res.updated++; });
  });
  /* 保險：備份讀到的預約是 0 筆、日曆上卻有，多半是讀錯，這次不刪 */
  const wantedCount = Object.keys(wanted).length;
  const managed = existing.filter(e => e.getTag(TAG)).length;
  if (wantedCount === 0 && managed > 0) throw new Error('讀到的資料裡沒有任何預約，但日曆上有 ' + managed + ' 筆，先不動');
  Object.keys(wanted).forEach(k => { if (!seen[k]) ops.push(() => { createEvent_(cal, wanted[k]); res.created++; }); });
  ops.forEach((op, i) => { op(); if (i % 10 === 9) Utilities.sleep(500); });
  return res;
}

function createEvent_(cal, w) {
  let e;
  if (w.time) {
    const start = new Date(w.date + 'T' + w.time + ':00' + TZ_OFFSET);
    const end = new Date(start.getTime() + CONFIG.DURATION_MIN * 60000);
    e = cal.createEvent(w.title, start, end, { description: w.desc });
  } else {
    e = cal.createAllDayEvent(w.title, new Date(w.date + 'T00:00:00' + TZ_OFFSET), { description: w.desc });
  }
  e.setTag(TAG, w.key);
  e.setTag(TAG_HASH, w.hash);
  return e;
}

function ymd_(d) {
  return Utilities.formatDate(d, 'Asia/Taipei', 'yyyy-MM-dd');
}
