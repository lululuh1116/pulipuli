/* PuliPuli 雲端資料庫同步（計畫 v0.4，2026-12-12）
 *
 * 做法：畫面照舊讀寫 localStorage；這支程式在背景比對「本機資料」和「上次跟雲端對齊的狀態」，
 * 有差的才送到雲端；雲端有新版本才抓回本機。兩邊都改過同一筆時，不自動決定，交給使用者選。
 *
 * - CONFIG 的 url、key 沒填時，整個雲端功能不出現，App 跟以前完全一樣。
 * - 寫入只走資料庫函式 apply_mutation（帶改之前看到的版本＋一次性的 mutation_id）。
 * - 不用第三方套件：登入和資料都直接呼叫 Supabase 的 HTTP 介面。
 * - 畫面上的文字一律用 textContent，不拼進 innerHTML。
 */
(function (global) {
  'use strict';

  /* 填入 Supabase 專案網址與公開金鑰（publishable key，本來就會放在網頁裡，不是機密）後才會啟用 */
  var CONFIG = { url: 'https://ckyabndeyzvyxbuatugg.supabase.co', key: 'sb_publishable_M_JSNK7ksnj989CAkJoWPQ_iu92Kp-F' };

  var LS_STATE = 'pp_cloud_state';
  var LS_SESS = 'pp_cloud_session';
  var KIND_ORDER = { brand: 0, options: 1, record: 2 };
  var KIND_NAME = { brand: '品牌', options: '品牌設定', record: '紀錄' };
  var PAGE = 1000;
  /* 平常每輪只抓版本號比上次大的資料；打開 App、手動同步、距離上次整包超過這個時間才整包抓一次
   * （整包可以補回極少數「先拿到小版本號、比較晚才寫完」而被跳過的資料） */
  var FULL_EVERY_MS = 2 * 60 * 60 * 1000;

  /* ========== 純函式（瀏覽器和 node 測試共用） ========== */

  function isObj(v) { return v !== null && typeof v === 'object' && !Array.isArray(v); }

  /* 固定格式的 JSON：鍵排序、undefined 當 null。雜湊和比對都用這個，避免欄位順序造成假差異 */
  function canon(v) {
    if (Array.isArray(v)) return '[' + v.map(canon).join(',') + ']';
    if (isObj(v)) {
      return '{' + Object.keys(v).sort().filter(function (k) { return v[k] !== undefined; })
        .map(function (k) { return JSON.stringify(k) + ':' + canon(v[k]); }).join(',') + '}';
    }
    if (v === undefined) return 'null';
    if (typeof v === 'number' && !isFinite(v)) return 'null';
    return JSON.stringify(v);
  }

  /* cyrb53：53 位元雜湊，夠用來判斷「內容有沒有變」 */
  function hashStr(str) {
    var h1 = 0xdeadbeef, h2 = 0x41c6ce57;
    for (var i = 0; i < str.length; i++) {
      var ch = str.charCodeAt(i);
      h1 = Math.imul(h1 ^ ch, 2654435761);
      h2 = Math.imul(h2 ^ ch, 1597334677);
    }
    h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507) ^ Math.imul(h2 ^ (h2 >>> 13), 3266489909);
    h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507) ^ Math.imul(h1 ^ (h1 >>> 13), 3266489909);
    return (4294967296 * (2097151 & h2) + (h1 >>> 0)).toString(16);
  }
  function hashOf(payload) { return hashStr(canon(payload)); }

  function keyOf(kind, brandId, id) { return kind + '|' + brandId + '|' + id; }

  function newState() { return { v: 1, storeId: '', role: '', imported: false, shadow: {}, outbox: {}, conflicts: {}, lastPull: 0, lastFull: 0, wm: {} }; }

  /* 本機資料 → 一筆一筆的項目。snapshot 格式同 App 的匯出 JSON：{brands:[...], data:{品牌id:{records,opts}}} */
  function collectEntities(snapshot) {
    var out = {};
    var brands = (snapshot && Array.isArray(snapshot.brands)) ? snapshot.brands : [];
    var data = (snapshot && isObj(snapshot.data)) ? snapshot.data : {};
    brands.forEach(function (b) {
      if (!isObj(b) || !b.id) return;
      var bid = String(b.id);
      out[keyOf('brand', bid, bid)] = { kind: 'brand', brandId: bid, id: bid, payload: b };
    });
    Object.keys(data).forEach(function (bid) {
      var d = data[bid];
      if (!isObj(d)) return;
      if (isObj(d.opts)) out[keyOf('options', bid, bid)] = { kind: 'options', brandId: bid, id: bid, payload: d.opts };
      (Array.isArray(d.records) ? d.records : []).forEach(function (r) {
        if (!isObj(r) || !r.id) return;
        out[keyOf('record', bid, String(r.id))] = { kind: 'record', brandId: bid, id: String(r.id), payload: r };
      });
    });
    return out;
  }

  /* 雲端資料列 → 項目（每筆多帶 rev、deleted） */
  function rowsToEntities(brandRows, optionRows, recordRows) {
    var out = {};
    (brandRows || []).forEach(function (r) {
      out[keyOf('brand', r.id, r.id)] = { kind: 'brand', brandId: r.id, id: r.id, payload: r.payload, deleted: !!r.deleted, rev: Number(r.revision) };
    });
    (optionRows || []).forEach(function (r) {
      out[keyOf('options', r.brand_id, r.brand_id)] = { kind: 'options', brandId: r.brand_id, id: r.brand_id, payload: r.payload, deleted: !!r.deleted, rev: Number(r.revision) };
    });
    (recordRows || []).forEach(function (r) {
      out[keyOf('record', r.brand_id, r.id)] = { kind: 'record', brandId: r.brand_id, id: r.id, payload: r.payload, deleted: !!r.deleted, rev: Number(r.revision) };
    });
    return out;
  }

  /* 這批雲端資料裡最大的版本號；給 kind 就只算那一種（brand、options、record） */
  function maxRevision(ents, kind) {
    var m = 0;
    Object.keys(ents).forEach(function (k) {
      if (kind && ents[k].kind !== kind) return;
      var r = Number(ents[k].rev) || 0;
      if (r > m) m = r;
    });
    return m;
  }

  /* 只抓有變動的起點（每種資料各自一組）：
   * seen 是目前看過的最大版本號；safe 是「上一輪的 seen」，下次從 safe 之後抓。
   * 多抓一輪的重疊，用來補「先拿到小版本號、比較晚才寫完」的資料；重複抓到的會因為版本相同直接略過。
   * hold 為 true（這輪有資料因為品牌還沒到而沒寫進本機）時不往前推，下一輪會再抓到。 */
  var KINDS = ['brand', 'options', 'record'];
  function advanceWatermarks(state, cloud, hold) {
    if (!isObj(state.wm)) state.wm = {};
    if (hold) return;
    KINDS.forEach(function (kind) {
      var w = state.wm[kind] || { safe: 0, seen: 0 };
      var m = Math.max(w.seen || 0, maxRevision(cloud, kind));
      state.wm[kind] = { safe: w.seen || 0, seen: m };
    });
  }
  function sinceFor(state, kind) {
    var w = isObj(state.wm) && state.wm[kind];
    return w ? (w.safe || 0) : 0;
  }

  function sortedKeys(obj) {
    return Object.keys(obj).sort(function (a, b) {
      var ka = KIND_ORDER[a.split('|')[0]], kb = KIND_ORDER[b.split('|')[0]];
      return ka !== kb ? ka - kb : (a < b ? -1 : a > b ? 1 : 0);
    });
  }

  function brandDeletedIn(ents, bid) {
    var b = ents[keyOf('brand', bid, bid)];
    return !!(b && b.payload && b.payload.deleted === true);
  }

  /* 抓回雲端資料後要怎麼處理（會改 state 的 outbox、conflicts；要寫回本機的項目，等寫成功才由 commitApplied 更新 shadow）
   * - 雲端那版其實是這台先前送成功、沒收到回覆的版本：認領下來，不算衝突，也不蓋掉本機之後的修改。
   * - 這台第一次跟這家店的雲端對齊（state.lastPull 是 0）：雲端有的一律以雲端為準，
   *   本機跟雲端不同的筆數記在 overwritten；雲端沒有的照常當新資料送出。
   * - 唯讀帳號：本機跟雲端只要內容不同就用雲端的（就算雲端版本沒變），本機多出來的放進 remove。
   * - 新手機自動建的空白品牌（雲端沒有、底下沒紀錄）：第一次對齊時從本機拿掉，不送上雲端。
   * 呼叫的人在寫入本機前，overwritten 或 dropBrands 不是 0 就要先下載本機備份。 */
  function planPull(state, local, cloud, role, newId, opts) {
    /* opts.full === false：cloud 只有「版本號比上次大」的那幾筆（只抓有變動的），
     * 這時不能把「雲端沒有」當成「雲端沒這筆」，所以不做唯讀帳號的清除和空白品牌拿掉 */
    var first = !state.lastPull;
    var full = first || !(opts && opts.full === false);
    var apply = [], remove = [], newConflicts = 0, overwritten = 0;
    var viewer = role !== 'owner';
    sortedKeys(cloud).forEach(function (key) {
      var c = cloud[key];
      var sh = state.shadow[key];
      var l = local[key];
      var ch = hashOf(c.payload);
      var lh = l ? hashOf(l.payload) : null;
      if (sh && sh.rev === c.rev && !(viewer && l && lh !== ch)) return;
      if (state.conflicts[key]) {
        state.conflicts[key].cloud = { payload: c.payload, deleted: c.deleted, revision: c.rev };
        return;
      }
      /* 品牌已刪除：它的設定和紀錄不寫回本機（本機也已清掉） */
      if (c.kind !== 'brand' && (brandDeletedIn(cloud, c.brandId) || brandDeletedIn(local, c.brandId))) return;
      var ob = state.outbox[key];
      if (!viewer && ob && (ob.h === ch || (ob.old || []).indexOf(ch) >= 0)) {
        /* 這台先前送成功、但沒收到回覆的版本 */
        state.shadow[key] = { rev: c.rev, h: ch };
        if (lh === ch) delete state.outbox[key];
        else { ob.base = c.rev; ob.mid = newId(); ob.old = []; }
        return;
      }
      var localChanged = !!l && (!!ob || !sh || lh !== sh.h);
      if (l && lh === ch) {
        state.shadow[key] = { rev: c.rev, h: ch };
        delete state.outbox[key];
      } else if (viewer || !l || !localChanged || first) {
        if (l && first && !viewer) overwritten++;
        apply.push({ key: key, kind: c.kind, brandId: c.brandId, id: c.id, payload: c.payload, deleted: c.deleted, rev: c.rev });
      } else {
        state.conflicts[key] = { cloud: { payload: c.payload, deleted: c.deleted, revision: c.rev }, at: Date.now() };
        newConflicts++;
      }
    });
    var dropBrands = [];
    if (full) Object.keys(local).forEach(function (k) {
      if (cloud[k]) return;
      var e = local[k];
      if (viewer) {
        remove.push({ key: k, kind: e.kind, brandId: e.brandId, id: e.id });
        return;
      }
      if (first && e.kind === 'brand') {
        var hasRec = Object.keys(local).some(function (k2) { return local[k2].kind === 'record' && local[k2].brandId === e.brandId; });
        if (!hasRec) { dropBrands.push(e.brandId); delete state.outbox[k]; delete state.outbox[keyOf('options', e.brandId, e.brandId)]; }
      }
    });
    return { apply: apply, remove: remove, newConflicts: newConflicts, overwritten: overwritten, dropBrands: dropBrands };
  }

  /* 寫回本機之後：written 是「實際寫進本機的內容」（被白名單驗證拒收的不在裡面）。
   * shadow 記的是本機實際內容的雜湊：驗證後內容跟雲端原文不同，也不會被當成本機修改再送上去。
   * 品牌被刪除時，把這個品牌底下的設定、紀錄的對齊狀態一起清掉（不會卡住排隊、留下幽靈衝突）。 */
  function commitApplied(state, items, written) {
    items.forEach(function (it) {
      if (!Object.prototype.hasOwnProperty.call(written, it.key)) return;
      state.shadow[it.key] = { rev: it.rev, h: hashOf(written[it.key]) };
      delete state.outbox[it.key];
      if (it.kind === 'brand' && it.payload && it.payload.deleted === true) {
        var prefix = ['options|' + it.brandId + '|', 'record|' + it.brandId + '|'];
        ['shadow', 'outbox', 'conflicts'].forEach(function (part) {
          Object.keys(state[part]).forEach(function (k) {
            if (k.indexOf(prefix[0]) === 0 || k.indexOf(prefix[1]) === 0) delete state[part][k];
          });
        });
      }
    });
  }

  /* 本機有改、要送出的項目（會改 state.outbox；送出前要先存 state）
   * 同一筆還沒送成功又改：保留原本的 base，換新的 mutation_id，舊內容的雜湊記在 old */
  function planPush(state, local, newId) {
    var sends = [];
    sortedKeys(local).forEach(function (key) {
      if (state.conflicts[key]) return;
      var l = local[key];
      var h = hashOf(l.payload);
      var sh = state.shadow[key];
      var ob = state.outbox[key];
      if (sh && sh.h === h) { if (ob) delete state.outbox[key]; return; }
      if (ob) {
        if (ob.h !== h) {
          ob.old = (ob.old || []).concat([ob.h]).slice(-20);
          ob.h = h;
          ob.mid = newId();
        }
      } else {
        ob = state.outbox[key] = { mid: newId(), base: sh ? sh.rev : 0, h: h, old: [] };
      }
      sends.push({ key: key, kind: l.kind, brandId: l.brandId, id: l.id, payload: l.payload, base: ob.base, mid: ob.mid, h: h });
    });
    return sends;
  }

  /* 送出結果 → 更新 state。回傳 'ok'、'retry'（是自己先前送過的內容，換版本重送）、'conflict' */
  function handleResult(state, send, res, newId) {
    var key = send.key;
    var ob = state.outbox[key];
    if (res && res.status === 'ok') {
      state.shadow[key] = { rev: Number(res.revision), h: send.h };
      if (ob && ob.mid === send.mid) delete state.outbox[key];
      return 'ok';
    }
    var cur = res && res.current;
    if (cur) {
      var curH = hashOf(cur.payload);
      var mine = curH === send.h || (ob && (ob.h === curH || (ob.old || []).indexOf(curH) >= 0));
      if (mine) {
        /* 雲端上的其實是這台先前送成功、但沒收到回覆的版本 */
        state.shadow[key] = { rev: Number(cur.revision), h: curH };
        if (ob) {
          if (ob.h === curH) { delete state.outbox[key]; return 'ok'; }
          ob.base = Number(cur.revision); ob.mid = newId(); ob.old = [];
        }
        return 'retry';
      }
    }
    state.conflicts[key] = { cloud: cur ? { payload: cur.payload, deleted: !!cur.deleted, revision: Number(cur.revision) } : null, at: Date.now() };
    return 'conflict';
  }

  /* 使用者選完：keep='local' 留這台的（用雲端最新版本當 base 重送）；
   * keep='cloud' 改用雲端的：回傳要寫進本機的項目，寫好後由 commitApplied 記對齊狀態 */
  function resolveConflict(state, key, keep, newId) {
    var cf = state.conflicts[key];
    if (!cf) return null;
    delete state.conflicts[key];
    var parts = key.split('|');
    var cloud = cf.cloud;
    if (keep === 'local') {
      if (cloud) state.shadow[key] = { rev: Number(cloud.revision), h: hashOf(cloud.payload) };
      else delete state.shadow[key];
      var ob = state.outbox[key];
      var base = cloud ? Number(cloud.revision) : 0;
      if (ob) { ob.base = base; ob.mid = newId(); ob.old = []; }
      return null;
    }
    delete state.outbox[key];
    if (!cloud) return null;
    return { key: key, kind: parts[0], brandId: parts[1], id: parts.slice(2).join('|'), payload: cloud.payload, deleted: cloud.deleted, rev: Number(cloud.revision) };
  }

  /* 每個品牌每個月的收入、支出（不含刪除標記），比對用 */
  function monthlyTotals(ents) {
    var t = {};
    Object.keys(ents).forEach(function (k) {
      var e = ents[k];
      if (e.kind !== 'record') return;
      var r = e.payload || {};
      if (r.deleted === true || (r.type !== 'income' && r.type !== 'expense')) return;
      var m = String(r.date || '').slice(0, 7) || '無日期';
      var key = e.brandId + ' ' + m;
      var x = t[key] || (t[key] = { income: 0, expense: 0, n: 0 });
      var amt = Number(r.amount) || 0;
      if (r.type === 'income') x.income += amt; else x.expense += amt;
      x.n++;
    });
    return t;
  }

  /* 手動比對：只比本機還在用的品牌（本機已刪除的品牌，本機沒有它的資料）。
   * normalize（可省略）：比之前兩邊都先整理成同一個樣子（App 傳入白名單驗證），避免補預設值造成假差異 */
  function compareEntities(local, cloud, normalize) {
    if (normalize) {
      var norm = function (ents) {
        var o = {};
        Object.keys(ents).forEach(function (k) {
          var e = ents[k]; var p = normalize(e.kind, e.payload);
          o[k] = Object.assign({}, e, { payload: p == null ? e.payload : p });
        });
        return o;
      };
      local = norm(local); cloud = norm(cloud);
    }
    var liveBrand = {};
    Object.keys(local).forEach(function (k) {
      var e = local[k];
      if (e.kind === 'brand' && !(e.payload && e.payload.deleted === true)) liveBrand[e.brandId] = true;
    });
    function inScope(e) { return e.kind === 'brand' || liveBrand[e.brandId]; }
    var onlyLocal = [], onlyCloud = [], differ = [];
    Object.keys(local).forEach(function (k) {
      if (!inScope(local[k])) return;
      if (!cloud[k]) onlyLocal.push(k);
      else if (hashOf(local[k].payload) !== hashOf(cloud[k].payload)) differ.push(k);
    });
    Object.keys(cloud).forEach(function (k) {
      if (!inScope(cloud[k])) return;
      if (!local[k]) onlyCloud.push(k);
    });
    function scoped(ents) {
      var o = {};
      Object.keys(ents).forEach(function (k) { if (inScope(ents[k])) o[k] = ents[k]; });
      return o;
    }
    var lt = monthlyTotals(scoped(local)), ct = monthlyTotals(scoped(cloud));
    var months = {};
    Object.keys(lt).concat(Object.keys(ct)).forEach(function (m) {
      var a = lt[m] || { income: 0, expense: 0, n: 0 }, b = ct[m] || { income: 0, expense: 0, n: 0 };
      if (a.income !== b.income || a.expense !== b.expense || a.n !== b.n) months[m] = { local: a, cloud: b };
    });
    return {
      same: !onlyLocal.length && !onlyCloud.length && !differ.length && !Object.keys(months).length,
      onlyLocal: onlyLocal, onlyCloud: onlyCloud, differ: differ, months: months,
      counted: Object.keys(scoped(local)).length
    };
  }

  /* 衝突／比對清單上給人看的一行字 */
  function describe(kind, payload) {
    var p = payload || {};
    if (kind === 'brand') return '品牌「' + (p.name || p.id || '') + '」' + (p.deleted ? '（已刪除）' : '');
    if (kind === 'options') return '品牌設定' + (p.store && p.store.name ? '「' + p.store.name + '」' : '');
    var t = p.type === 'income' ? '收入' : p.type === 'expense' ? '支出' : p.type === 'booking' ? '預約' : '紀錄';
    var who = p.customer || p.name || p.category || p.note || '';
    return (p.date || '') + ' ' + t + (p.amount != null ? ' $' + p.amount : '') + (who ? ' ' + String(who).slice(0, 20) : '') + (p.deleted ? '（已刪除）' : '');
  }

  var core = {
    canon: canon, hashStr: hashStr, hashOf: hashOf, keyOf: keyOf, newState: newState,
    collectEntities: collectEntities, rowsToEntities: rowsToEntities, maxRevision: maxRevision,
    advanceWatermarks: advanceWatermarks, sinceFor: sinceFor, planPull: planPull, commitApplied: commitApplied, planPush: planPush,
    handleResult: handleResult, resolveConflict: resolveConflict, compareEntities: compareEntities,
    monthlyTotals: monthlyTotals, describe: describe
  };
  if (typeof module !== 'undefined' && module.exports) { module.exports = core; }
  if (typeof document === 'undefined') return;

  /* ========== 瀏覽器端 ========== */

  var enabled = !!(CONFIG.url && CONFIG.key);
  var adapter = null;
  var state = loadState();
  var sess = loadJSON(LS_SESS, null);
  var member = null;          /* {store_id, store_name, role, imported} */
  var running = false, pending = false, timer = null;
  var openedFull = true;      /* 這次打開 App 的第一輪整包抓 */
  var refreshing = null;      /* 同一個分頁同時要換 token 時，共用同一次請求 */
  var status = { kind: 'local', text: '' };
  var backupFailed = false;
  var lastError = '';
  var listeners = [];

  function loadJSON(k, fb) { try { var v = localStorage.getItem(k); return v ? JSON.parse(v) : fb; } catch (e) { return fb; } }
  function loadState() {
    var s = loadJSON(LS_STATE, null);
    if (!s || s.v !== 1) s = newState();
    ['shadow', 'outbox', 'conflicts'].forEach(function (k) { if (!isObj(s[k])) s[k] = {}; });
    return s;
  }
  function saveState() {
    try { localStorage.setItem(LS_STATE, JSON.stringify(state)); return true; }
    catch (e) { lastError = '這台手機的儲存空間已滿，雲端同步的進度存不進去。請先移除背景圖。'; refreshStatus(); return false; }
  }
  function saveSess() { try { if (sess) localStorage.setItem(LS_SESS, JSON.stringify(sess)); else localStorage.removeItem(LS_SESS); } catch (e) {} }
  /* 多分頁：每次動手前重讀 localStorage，別的分頁剛存的進度和 token 才不會被蓋掉 */
  function reload() { state = loadState(); sess = loadJSON(LS_SESS, null); }
  /* 跨分頁鎖：瀏覽器支援 navigator.locks 就用，同一時間只有一個分頁在同步或換 token */
  function withLock(name, fn) {
    if (global.navigator && navigator.locks && navigator.locks.request) return navigator.locks.request(name, fn);
    return fn();
  }
  function newId() {
    if (global.crypto && global.crypto.randomUUID) return global.crypto.randomUUID();
    var b = new Uint8Array(16); global.crypto.getRandomValues(b);
    b[6] = (b[6] & 15) | 64; b[8] = (b[8] & 63) | 128;
    var h = Array.prototype.map.call(b, function (x) { return (x + 256).toString(16).slice(1); }).join('');
    return h.slice(0, 8) + '-' + h.slice(8, 12) + '-' + h.slice(12, 16) + '-' + h.slice(16, 20) + '-' + h.slice(20);
  }

  function setStatus(kind, text) {
    status = { kind: kind, text: text || '' };
    listeners.forEach(function (fn) { try { fn(status); } catch (e) {} });
  }
  function refreshStatus() {
    var nc = Object.keys(state.conflicts).length;
    var nq = Object.keys(state.outbox).filter(function (k) { return !state.conflicts[k]; }).length;
    if (!sess) return setStatus('local', state.imported ? '雲端登入已登出或過期，請重新登入；在那之前這台的修改只存在手機裡。' : '沒有登入雲端，資料只存在這台手機。');
    if (lastError) return setStatus('error', lastError);
    if (nc) return setStatus('error', '有 ' + nc + ' 筆資料兩邊都改過，請在下方選要留哪一個。');
    if (backupFailed) return setStatus('error', '雲端資料庫已同步，但 Gist 備份失敗。');
    if (member && !member.imported) return setStatus('local', member.role === 'owner' ? '雲端還沒有資料，請在下方第一次搬資料。' : '雲端還沒有資料，等店家第一次搬資料。');
    if (nq > 0) return setStatus('queued', '有 ' + nq + ' 筆排隊中，連上網路後會自動送出。');
    if (!state.lastPull) return setStatus('local', '本機已存，還沒跟雲端同步。');
    return setStatus('synced', '已同步：' + new Date(state.lastPull).toLocaleString('zh-TW', { hour12: false }));
  }

  /* ----- 連線 ----- */
  function authFetch(path, body) {
    return fetch(CONFIG.url + '/auth/v1' + path, {
      method: 'POST',
      headers: { apikey: CONFIG.key, 'Content-Type': 'application/json' },
      body: JSON.stringify(body)
    });
  }
  function keepSession(j) {
    sess = {
      access: j.access_token, refresh: j.refresh_token,
      exp: j.expires_at ? j.expires_at * 1000 : Date.now() + (Number(j.expires_in) || 3600) * 1000,
      email: (j.user && j.user.email) || (sess && sess.email) || '',
      uid: (j.user && j.user.id) || (sess && sess.uid) || ''
    };
    saveSess();
  }
  function refreshSession() {
    if (refreshing) return refreshing;
    var used = sess && sess.refresh;
    refreshing = withLock('pp-cloud-auth', async function () {
      /* 別的分頁可能剛換過：先重讀，已經換好的就直接用，不拿舊的 refresh token 再換一次 */
      var latest = loadJSON(LS_SESS, null);
      if (latest && latest.refresh && latest.refresh !== used && Date.now() < latest.exp - 60000) { sess = latest; return; }
      if (latest) sess = latest;
      if (!sess || !sess.refresh) throw new Error('請重新登入');
      var r = await authFetch('/token?grant_type=refresh_token', { refresh_token: sess.refresh });
      if (r.status === 400 || r.status === 401) { sess = null; saveSess(); member = null; throw new Error('登入已過期，請重新登入'); }
      if (!r.ok) throw new Error('連不上雲端（' + r.status + '）');
      keepSession(await r.json());
    });
    refreshing.then(function () { refreshing = null; }, function () { refreshing = null; });
    return refreshing;
  }
  async function api(method, path, body, retried) {
    if (!sess) throw new Error('請先登入');
    if (Date.now() > sess.exp - 60000) await refreshSession();
    if (!sess) throw new Error('請先登入');
    var r = await fetch(CONFIG.url + path, {
      method: method,
      headers: { apikey: CONFIG.key, Authorization: 'Bearer ' + sess.access, 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body)
    });
    if (r.status === 401 && !retried) { await refreshSession(); return api(method, path, body, true); }
    var text = await r.text();
    var j = null;
    try { j = text ? JSON.parse(text) : null; } catch (e) { j = null; }
    if (!r.ok) {
      var msg = (j && (j.message || j.msg || j.error_description)) || ('HTTP ' + r.status);
      var err = new Error(msg); err.status = r.status; err.code = j && j.code; throw err;
    }
    return j;
  }
  function rpc(name, args) { return api('POST', '/rest/v1/rpc/' + name, args || {}); }
  async function selectAll(table, cols, order) {
    var out = [];
    for (var off = 0; ; off += PAGE) {
      var rows = await api('GET', '/rest/v1/' + table + '?select=' + cols + '&order=' + order + '&limit=' + PAGE + '&offset=' + off);
      out = out.concat(rows || []);
      if (!rows || rows.length < PAGE) return out;
    }
  }
  /* since 是 {brand, options, record} 各自的起點；省略或 0 就整包抓那一種 */
  async function fetchCloud(since) {
    var f = function (kind) { var n = since ? Number(since[kind]) || 0 : 0; return n > 0 ? '&revision=gt.' + n : ''; };
    var b = await selectAll('brands', 'id,payload,deleted,revision' + f('brand'), 'id');
    var o = await selectAll('brand_options', 'brand_id,payload,revision' + f('options'), 'brand_id');
    var r = await selectAll('records', 'brand_id,id,payload,deleted,revision' + f('record'), 'brand_id,id');
    return rowsToEntities(b, o, r);
  }
  async function loadMember() {
    var m = await rpc('my_membership');
    if (!m || !m.role) { member = null; throw new Error('這個帳號還沒加入店家，請聯絡 LULU。'); }
    member = m;
    var uid = sess ? sess.uid : '';
    if (state.storeId !== m.store_id || state.role !== m.role || (state.uid && uid && state.uid !== uid)) {
      /* 換了帳號或店：對齊紀錄重來（本機資料不動） */
      state = newState(); state.storeId = m.store_id; state.role = m.role;
    }
    state.uid = uid;
    state.imported = !!m.imported;
    saveState();
    return m;
  }
  function localEntities() { return collectEntities(adapter.snapshot()); }
  function applyAndCommit(items, extra) {
    var res = adapter.apply(items, extra || {}) || { written: {}, failed: false };
    commitApplied(state, items, res.written || {});
    saveState();
    if (res.failed) throw new Error('這台手機的儲存空間已滿，雲端的資料寫不進來。請先移除背景圖。');
    return res;
  }

  /* ----- 同步一輪 ----- */
  function syncCycle(manual) {
    if (!enabled || !adapter) { refreshStatus(); return Promise.resolve(); }
    if (running) { pending = true; return Promise.resolve(); }
    /* 正在填記帳或預約的畫面：先不抓，免得畫面底下的資料被換掉；關掉之後再同步 */
    if (!manual && adapter.busy && adapter.busy()) { schedule(5000); return Promise.resolve(); }
    running = true; pending = false;
    return withLock('pp-cloud-sync', async function () {
      reload();
      if (!sess) return;
      setStatus('queued', '同步中…');
      if (!member || !member.imported) await loadMember();
      if (!member.imported) return;
      var now0 = Date.now();
      /* 手機時間被往回調（現在比上次整包還早）也當成要整包 */
      var full = manual || openedFull || !state.lastFull || now0 < state.lastFull || now0 - state.lastFull > FULL_EVERY_MS;
      var cloud = await fetchCloud(full ? null : { brand: sinceFor(state, 'brand'), options: sinceFor(state, 'options'), record: sinceFor(state, 'record') });
      var before = adapter.snapshot();
      var plan = planPull(state, collectEntities(before), cloud, member.role, newId, { full: full });
      saveState();
      if ((plan.overwritten || plan.dropBrands.length) && member.role === 'owner') {
        /* 第一次對齊會用雲端資料取代這台不同的部分、拿掉這台自己建的空白品牌：先把這台原本的資料存一份 */
        adapter.download(JSON.stringify(before, null, 2), 'pulipuli-this-phone-before-cloud-' + new Date().toISOString().slice(0, 10) + '.json');
        adapter.notify('這台手機第一次連上雲端，有 ' + (plan.overwritten + plan.dropBrands.length) + ' 筆跟雲端不同，已改用雲端的資料；這台原本的資料已先下載成備份檔。');
      }
      var changed = plan.apply.length || plan.remove.length || plan.dropBrands.length;
      var res = changed ? applyAndCommit(plan.apply, { remove: plan.remove, dropBrands: plan.dropBrands }) : null;
      state.lastPull = Date.now();
      advanceWatermarks(state, cloud, !!(res && res.orphans));
      if (full) { state.lastFull = state.lastPull; openedFull = false; }
      saveState();
      if (plan.newConflicts) adapter.notify('有 ' + plan.newConflicts + ' 筆資料這台和雲端都改過，請到設定 → 雲端同步選要留哪一個。');
      if (member.role === 'owner') await pushAll();
      lastError = '';
      if (changed && adapter.afterPull) adapter.afterPull();
    }).catch(function (e) {
      lastError = '同步失敗：' + (e && e.message ? e.message : '網路問題');
    }).then(function () {
      running = false;
      refreshStatus();
      if (pending) schedule(800);
    });
  }
  async function pushAll() {
    var sends = planPush(state, localEntities(), newId);
    if (!sends.length) return;
    if (!saveState()) return;     /* 待送出清單存不進去就不送，避免送了卻記不住 */
    var retry = false, conflicts = 0;
    for (var i = 0; i < sends.length; i++) {
      var s = sends[i], res;
      try {
        res = await rpc('apply_mutation', {
          p_kind: s.kind, p_brand_id: s.brandId, p_id: s.id, p_payload: s.payload,
          p_base_revision: s.base, p_mutation_id: s.mid
        });
      } catch (e) {
        if (e && e.message && /brand_missing/.test(e.message)) continue;   /* 品牌還沒送成功，下一輪再送 */
        throw e;
      }
      var out = handleResult(state, s, res, newId);
      if (out === 'retry') retry = true;
      if (out === 'conflict') conflicts++;
      saveState();
    }
    if (conflicts) adapter.notify('有 ' + conflicts + ' 筆資料這台和雲端都改過，請到設定 → 雲端同步選要留哪一個。');
    if (retry) pending = true;
  }
  function schedule(ms) {
    if (!enabled || !sess) return;
    clearTimeout(timer);
    timer = setTimeout(function () { syncCycle(false); }, ms == null ? 1500 : ms);
  }
  /* 選擇衝突要等這一輪同步結束、拿到鎖之後才改，免得跟正在跑的同步互相蓋掉 */
  function withState(fn) {
    return withLock('pp-cloud-sync', async function () {
      reload();
      var items = fn();
      if (items && items.length) applyAndCommit(items);
      saveState();
    }).catch(function (e) { lastError = e.message || String(e); }).then(function () { refreshStatus(); schedule(300); });
  }

  /* ----- 對外 ----- */
  var api_ = {
    enabled: enabled,
    core: core,
    init: function (a) {
      adapter = a;
      if (!enabled) return;
      if (sess) { schedule(300); }
      refreshStatus();
      setInterval(function () { if (!document.hidden) syncCycle(false); }, 3 * 60 * 1000);
      var hiddenAt = 0;
      document.addEventListener('visibilitychange', function () {
        if (document.hidden) { hiddenAt = Date.now(); return; }
        /* 切到別的 App 超過 10 分鐘再回來：當成重新打開，整包抓一次 */
        if (hiddenAt && Date.now() - hiddenAt > 10 * 60 * 1000) openedFull = true;
        schedule(500);
      });
      global.addEventListener('online', function () { schedule(500); });
      global.addEventListener('storage', function (e) {
        if (e.key === LS_SESS || e.key === LS_STATE) { reload(); if (!sess) member = null; refreshStatus(); }
      });
    },
    schedule: function () { schedule(); },
    syncNow: function () { return syncCycle(true); },
    /* 這台的 Gist 要怎麼用：
     *   off：唯讀帳號，不碰 Gist；
     *   backup：店家帳號、這家店已經搬上雲端（就算現在登出或過期也一樣），Gist 只上傳備份、不下載合併；
     *   normal：還沒用雲端，照舊同步 */
    gistMode: function () {
      if (!enabled) return 'normal';
      if (state.role === 'viewer') return 'off';
      if (state.imported && state.role === 'owner') return 'backup';
      return 'normal';
    },
    isActive: function () { return !!(enabled && sess && (member ? member.imported : state.imported)); },
    role: function () { return member ? member.role : (sess ? state.role : ''); },
    email: function () { return sess ? sess.email : ''; },
    signedIn: function () { return !!sess; },
    member: function () { return member; },
    status: function () { return status; },
    onStatus: function (fn) { listeners.push(fn); },
    noteBackup: function (ok) { backupFailed = !ok; refreshStatus(); },
    conflicts: function () {
      var locals = adapter ? localEntities() : {};
      return Object.keys(state.conflicts).map(function (key) {
        var parts = key.split('|'), kind = parts[0];
        var local = locals[key];
        var cf = state.conflicts[key];
        return {
          key: key, kind: kind, kindName: KIND_NAME[kind],
          local: local ? describe(kind, local.payload) : '（這台沒有這筆）',
          cloud: cf.cloud ? describe(kind, cf.cloud.payload) : '（雲端沒有這筆）',
          cloudDeleted: !!(cf.cloud && cf.cloud.deleted)
        };
      });
    },
    resolve: function (key, keep) {
      return withState(function () { var e = resolveConflict(state, key, keep, newId); return e ? [e] : []; });
    },
    resolveAll: function (keep) {
      return withState(function () {
        var ents = [];
        Object.keys(state.conflicts).forEach(function (key) { var e = resolveConflict(state, key, keep, newId); if (e) ents.push(e); });
        return ents;
      });
    },
    signIn: async function (email, password) {
      var r = await authFetch('/token?grant_type=password', { email: email, password: password });
      if (!r.ok) throw new Error(r.status === 400 ? 'email 或密碼不對' : '連不上雲端（' + r.status + '）');
      keepSession(await r.json());
      member = null; lastError = '';
      try { await loadMember(); }
      catch (e) { await api_.signOut(); throw e; }   /* 不是成員：不留半套登入狀態 */
      await syncCycle(true);
      return member;
    },
    signOut: async function () {
      reload();
      if (sess) {
        try {
          if (Date.now() > sess.exp - 60000) await refreshSession();   /* token 過期的話先換新的，伺服器端才撤銷得掉 */
          if (sess) await fetch(CONFIG.url + '/auth/v1/logout?scope=local', { method: 'POST', headers: { apikey: CONFIG.key, Authorization: 'Bearer ' + sess.access } });
        } catch (e) {}
      }
      sess = null; member = null; saveSess(); lastError = ''; refreshStatus();
    },
    /* 回傳 {ok:true, othersSignedOut:true|false}；第一步失敗才丟錯 */
    changePassword: async function (pw, signOutOthers) {
      await api('PUT', '/auth/v1/user', { password: pw });
      if (!signOutOthers) return { ok: true, othersSignedOut: false };
      try { await api('POST', '/auth/v1/logout?scope=others', {}); return { ok: true, othersSignedOut: true }; }
      catch (e) { return { ok: true, othersSignedOut: false, error: e.message || '' }; }
    },
    /* 第一次搬資料：只有 owner、雲端還沒資料時。先下載一份快照檔，再整批送上去 */
    importSnapshot: async function () {
      if (!member || member.role !== 'owner') throw new Error('只有店家帳號可以搬資料');
      if (member.imported) throw new Error('雲端已經有資料了，不能再搬一次');
      var snap = adapter.snapshot();
      adapter.download(JSON.stringify(snap, null, 2), 'pulipuli-before-cloud-' + new Date().toISOString().slice(0, 10) + '.json');
      var res = await rpc('import_snapshot', { p_snapshot: snap });
      state = newState(); state.storeId = member.store_id; state.role = member.role; state.uid = sess ? sess.uid : ''; saveState();
      await loadMember();
      await syncCycle(true);
      return res;
    },
    compare: async function () {
      var cloud = await fetchCloud();
      return compareEntities(localEntities(), cloud, adapter.normalize);
    }
  };
  global.PPCloud = api_;
})(typeof window !== 'undefined' ? window : globalThis);
