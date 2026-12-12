// cloud.js 純函式測試：node --test tests/
'use strict';
const test = require('node:test');
const assert = require('node:assert/strict');
const C = require('../cloud.js');

let seq = 0;
const newId = () => 'm' + (++seq);

/* 模擬資料庫的 apply_mutation：照 migration 的規則（版本不符就衝突、mutation_id 重送回傳同結果） */
function fakeServer() {
  const rows = {}; const applied = {}; let rev = 0;
  return {
    rows,
    apply(s) {
      if (applied[s.mid]) return applied[s.mid];
      const cur = rows[s.key];
      let res;
      if ((!cur && s.base !== 0) || (cur && cur.rev !== s.base)) {
        res = { status: 'conflict', current: cur ? { payload: cur.payload, deleted: cur.deleted, revision: cur.rev } : null };
      } else {
        rev++;
        rows[s.key] = { kind: s.kind, brandId: s.brandId, id: s.id, payload: JSON.parse(JSON.stringify(s.payload)), deleted: s.payload.deleted === true, rev };
        res = { status: 'ok', revision: rev };
      }
      applied[s.mid] = res;
      return res;
    },
    cloud() { const o = {}; for (const k in rows) o[k] = JSON.parse(JSON.stringify(rows[k])); return o; }
  };
}

/* 一台裝置：本機資料用 snapshot 格式存 */
function device(snapshot, role = 'owner') {
  const st = C.newState();
  const dev = {
    st, role, snap: JSON.parse(JSON.stringify(snapshot)),
    local() { return C.collectEntities(dev.snap); },
    applyEnt(e) {
      if (e.kind === 'brand') {
        const i = dev.snap.brands.findIndex(b => b.id === e.id);
        if (i >= 0) dev.snap.brands[i] = e.payload; else dev.snap.brands.push(e.payload);
        return;
      }
      const d = dev.snap.data[e.brandId] || (dev.snap.data[e.brandId] = { records: [], opts: null });
      if (e.kind === 'options') { d.opts = e.payload; return; }
      const i = d.records.findIndex(r => r.id === e.id);
      if (i >= 0) d.records[i] = e.payload; else d.records.push(e.payload);
    },
    /* 模擬 App 的 adapter.apply：寫進本機（可用 transform 模擬白名單驗證改了內容），回傳實際寫入的內容 */
    transform: null,
    write(items, remove) {
      const written = {};
      items.forEach(e => { const pl = dev.transform ? dev.transform(e.payload) : e.payload; dev.applyEnt(Object.assign({}, e, { payload: pl })); written[e.key] = pl; });
      (remove || []).forEach(r => {
        if (r.kind === 'brand') dev.snap.brands = dev.snap.brands.filter(b => b.id !== r.id);
        else if (r.kind === 'record' && dev.snap.data[r.brandId]) dev.snap.data[r.brandId].records = dev.snap.data[r.brandId].records.filter(x => x.id !== r.id);
      });
      C.commitApplied(st, items, written);
    },
    pull(server) {
      const p = C.planPull(st, dev.local(), server.cloud(), role, newId);
      dev.write(p.apply, p.remove);
      st.lastPull = Date.now();     /* App 的 syncCycle 也是抓完就記 */
      return p;
    },
    push(server) {
      if (role !== 'owner') return [];
      const sends = C.planPush(st, dev.local(), newId);
      return sends.map(s => C.handleResult(st, s, server.apply(s), newId));
    },
    sync(server) { const p = dev.pull(server); const r = dev.push(server); return { pull: p, push: r }; },
    rec(bid, id) { return dev.snap.data[bid].records.find(r => r.id === id); }
  };
  return dev;
}

const base = () => ({
  brands: [{ id: 'b1', name: 'PULI', updatedAt: 1 }, { id: 'bOld', name: '舊', deleted: true, updatedAt: 1 }],
  data: { b1: { opts: { store: { name: 'PULI' } }, records: [
    { id: 'r1', type: 'income', date: '2026-12-01', amount: 800, updatedAt: 1 },
    { id: 'r2', type: 'expense', date: '2026-12-02', amount: 100, updatedAt: 1 }
  ] } }
});

test('canon：欄位順序不同視為相同', () => {
  assert.equal(C.canon({ b: 1, a: [1, { y: 2, x: undefined }] }), C.canon({ a: [1, { y: 2 }], b: 1 }));
  assert.equal(C.hashOf({ a: 1, b: 2 }), C.hashOf({ b: 2, a: 1 }));
  assert.notEqual(C.hashOf({ a: 1 }), C.hashOf({ a: 2 }));
});

test('第一次送出：品牌先送，再送設定和紀錄，新資料 base 是 0', () => {
  const st = C.newState();
  const sends = C.planPush(st, C.collectEntities(base()), newId);
  assert.deepEqual(sends.map(s => s.kind), ['brand', 'brand', 'options', 'record', 'record']);
  assert.ok(sends.every(s => s.base === 0));
  assert.equal(Object.keys(st.outbox).length, 5);
});

test('送成功後沒有改動就不再送；送出前又改：同一個 base、換新 mutation_id', () => {
  const srv = fakeServer(); const a = device(base());
  a.sync(srv);
  assert.equal(C.planPush(a.st, a.local(), newId).length, 0);
  a.rec('b1', 'r1').amount = 900;
  const s1 = C.planPush(a.st, a.local(), newId);
  a.rec('b1', 'r1').amount = 950;            /* 還沒送出又改 */
  const s2 = C.planPush(a.st, a.local(), newId);
  assert.equal(s1.length, 1); assert.equal(s2.length, 1);
  assert.equal(s1[0].base, s2[0].base);
  assert.notEqual(s1[0].mid, s2[0].mid);
  assert.deepEqual(a.st.outbox[s2[0].key].old, [s1[0].h]);
  assert.equal(C.handleResult(a.st, s2[0], srv.apply(s2[0]), newId), 'ok');
  assert.equal(srv.rows[s2[0].key].payload.amount, 950);
});

test('送出成功但回覆遺失：之後再改，衝突內容是自己的舊版 → 自動換版本重送，不算衝突', () => {
  const srv = fakeServer(); const a = device(base());
  a.sync(srv);
  a.rec('b1', 'r1').amount = 900;
  const [s] = C.planPush(a.st, a.local(), newId);
  srv.apply(s);                                /* 伺服器寫入了，但手機沒收到回覆 */
  a.rec('b1', 'r1').amount = 1000;
  const [s2] = C.planPush(a.st, a.local(), newId);
  assert.equal(C.handleResult(a.st, s2, srv.apply(s2), newId), 'retry');
  assert.equal(Object.keys(a.st.conflicts).length, 0);
  const r = a.push(srv);
  assert.deepEqual(r, ['ok']);
  assert.equal(srv.rows[s2.key].payload.amount, 1000);
});

test('同一個 mutation_id 重送不會多寫一次', () => {
  const srv = fakeServer(); const a = device(base());
  const sends = C.planPush(a.st, a.local(), newId);
  const r1 = srv.apply(sends[0]); const r2 = srv.apply(sends[0]);
  assert.deepEqual(r1, r2);
});

test('兩台手機：一台改、另一台沒改 → 抓回來直接更新', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device({ brands: [], data: {} }); b.sync(srv);
  assert.equal(b.rec('b1', 'r1').amount, 800);   /* 空手機從雲端重建 */
  a.rec('b1', 'r1').amount = 1200; a.sync(srv);
  const p = b.sync(srv);
  assert.equal(b.rec('b1', 'r1').amount, 1200);
  assert.equal(p.pull.newConflicts, 0);
});

test('兩台同時改同一筆 → 衝突，其他資料照常送；選完才送', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device(base()); b.sync(srv);         /* 內容一樣 → 直接對齊，不算衝突 */
  assert.equal(Object.keys(b.st.conflicts).length, 0);
  a.rec('b1', 'r1').amount = 1111; a.sync(srv);
  b.rec('b1', 'r1').amount = 2222;
  b.rec('b1', 'r2').amount = 333;                /* 另一筆不受影響 */
  const out = b.sync(srv);
  const key = C.keyOf('record', 'b1', 'r1');
  assert.ok(b.st.conflicts[key]);
  assert.equal(out.pull.newConflicts, 1);
  assert.equal(srv.rows[C.keyOf('record', 'b1', 'r2')].payload.amount, 333);
  assert.equal(srv.rows[key].payload.amount, 1111);   /* 衝突那筆還沒送 */
  /* 選「留這台的」 */
  assert.equal(C.resolveConflict(b.st, key, 'local', newId), null);
  b.sync(srv);
  assert.equal(srv.rows[key].payload.amount, 2222);
  a.sync(srv);
  assert.equal(a.rec('b1', 'r1').amount, 2222);
});

test('衝突選「留雲端的」：本機改成雲端版本，不送出', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device(base()); b.sync(srv);
  a.rec('b1', 'r1').amount = 1111; a.sync(srv);
  b.rec('b1', 'r1').amount = 2222; b.sync(srv);
  const key = C.keyOf('record', 'b1', 'r1');
  const ent = C.resolveConflict(b.st, key, 'cloud', newId);
  b.write([ent]);
  assert.equal(b.rec('b1', 'r1').amount, 1111);
  b.sync(srv);
  assert.equal(srv.rows[key].payload.amount, 1111);
  assert.equal(Object.keys(b.st.outbox).length, 0);
});

test('刪除優先：一台刪掉、另一台離線改 → 衝突且標明雲端已刪除', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device(base()); b.sync(srv);
  a.rec('b1', 'r1').deleted = true; a.rec('b1', 'r1').updatedAt = 5; a.sync(srv);
  b.rec('b1', 'r1').amount = 999; b.rec('b1', 'r1').updatedAt = 6;
  b.sync(srv);
  const key = C.keyOf('record', 'b1', 'r1');
  assert.equal(b.st.conflicts[key].cloud.deleted, true);
  assert.equal(srv.rows[key].deleted, true);
});

test('手機時間調錯也不影響：判斷只看資料庫版本，不看 updatedAt', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device(base()); b.sync(srv);
  a.rec('b1', 'r1').amount = 1; a.rec('b1', 'r1').updatedAt = 1; a.sync(srv);     /* 時間很舊 */
  b.sync(srv);
  assert.equal(b.rec('b1', 'r1').amount, 1);
});

test('唯讀帳號：雲端為準，本機改的不送出', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const v = device({ brands: [], data: {} }, 'viewer'); v.sync(srv);
  v.rec('b1', 'r1').amount = 5;
  assert.deepEqual(v.push(srv), []);
  a.rec('b1', 'r1').amount = 777; a.sync(srv);
  v.sync(srv);
  assert.equal(v.rec('b1', 'r1').amount, 777);
});

test('已刪除品牌底下的資料不寫回本機', () => {
  const srv = fakeServer();
  const snap = base(); snap.data.bOld = { opts: {}, records: [{ id: 'o1', type: 'booking' }] };
  const a = device(snap); a.sync(srv);
  const b = device({ brands: [], data: {} }); b.sync(srv);
  assert.equal(b.snap.data.bOld, undefined);
  assert.ok(b.snap.brands.find(x => x.id === 'bOld' && x.deleted));
});

test('本機被清空：不會被當成全部刪除，也不會送出刪除', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  a.snap = { brands: [], data: {} };
  assert.equal(C.planPush(a.st, a.local(), newId).length, 0);
  a.st.lastPull = 0;
  /* 對齊紀錄還在時，版本相同的不會重抓；換手機（對齊紀錄也清空）才會整包重建 */
  const fresh = device({ brands: [], data: {} }); fresh.sync(srv);
  assert.equal(fresh.rec('b1', 'r2').amount, 100);
});

test('手動比對：一致、少一筆、內容不同、月份金額不同', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  let cmp = C.compareEntities(a.local(), srv.cloud());
  assert.equal(cmp.same, true);
  a.rec('b1', 'r1').amount = 1;
  a.snap.data.b1.records.push({ id: 'r3', type: 'income', date: '2026-11-01', amount: 5 });
  cmp = C.compareEntities(a.local(), srv.cloud());
  assert.equal(cmp.same, false);
  assert.deepEqual(cmp.onlyLocal, [C.keyOf('record', 'b1', 'r3')]);
  assert.deepEqual(cmp.differ, [C.keyOf('record', 'b1', 'r1')]);
  assert.ok(cmp.months['b1 2026-12'] && cmp.months['b1 2026-11']);
});

test('衝突說明文字', () => {
  assert.match(C.describe('record', { date: '2026-12-01', type: 'income', amount: 800, customer: '小美' }), /2026-12-01 收入 \$800 小美/);
  assert.match(C.describe('brand', { name: 'PULI', deleted: true }), /已刪除/);
});

test('新手機第一次對齊：雲端為準、自動建的空白品牌不送上雲端', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const fresh = device({ brands: [{ id: 'b_auto', name: 'PuliPuli.Studio' }], data: { b_auto: { opts: { store: { name: 'x' } }, records: [] } } });
  const p = C.planPull(fresh.st, fresh.local(), srv.cloud(), 'owner');
  assert.deepEqual(p.dropBrands, ['b_auto']);
  /* 同 id 但內容不同（舊資料）→ 第一次對齊用雲端的，並回報筆數讓 App 先備份 */
  const stale = device(base()); stale.rec('b1', 'r1').amount = 1;
  const p2 = C.planPull(stale.st, stale.local(), srv.cloud(), 'owner');
  assert.equal(p2.overwritten, 1);
  assert.equal(Object.keys(stale.st.conflicts).length, 0);
});

test('回覆遺失後又改：抓資料時就認出雲端那版是自己的，不判衝突、不蓋掉本機', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  a.rec('b1', 'r1').amount = 900;
  const [s1] = C.planPush(a.st, a.local(), newId);
  srv.apply(s1);                                  /* 雲端寫了，手機沒收到回覆 */
  a.rec('b1', 'r1').amount = 1000;                /* 連網前又改 */
  const p = a.pull(srv);
  assert.equal(p.newConflicts, 0);
  assert.equal(a.rec('b1', 'r1').amount, 1000);
  a.push(srv);
  assert.equal(srv.rows[s1.key].payload.amount, 1000);
});

test('回覆遺失後改回原值：送出的是原值，不會被雲端那版蓋掉', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  a.rec('b1', 'r1').amount = 900;
  const [s1] = C.planPush(a.st, a.local(), newId);
  srv.apply(s1);
  a.rec('b1', 'r1').amount = 800;                 /* 改回原本的 */
  a.sync(srv);
  assert.equal(a.rec('b1', 'r1').amount, 800);
  assert.equal(srv.rows[s1.key].payload.amount, 800);
});

test('白名單驗證改了內容：記本機實際內容，不會把驗證後的版本當成修改送上去', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device({ brands: [], data: {} });
  b.transform = pl => Object.assign({}, pl, { note: pl.note || '' });   /* 像 sanitize 補預設值 */
  b.sync(srv);
  assert.equal(C.planPush(b.st, b.local(), newId).length, 0);
});

test('寫入失敗（被拒收）的那筆不記對齊，也不會送出舊資料蓋雲端', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device(base()); b.sync(srv);
  a.rec('b1', 'r1').amount = 1234; a.sync(srv);
  const p = C.planPull(b.st, b.local(), srv.cloud(), 'owner', newId);
  C.commitApplied(b.st, p.apply, {});            /* 全部沒寫進去 */
  assert.equal(C.planPush(b.st, b.local(), newId).length, 0);
  assert.equal(srv.rows[C.keyOf('record', 'b1', 'r1')].payload.amount, 1234);
});

test('唯讀帳號：本機改的就算雲端沒變也會蓋回；本機多出來的拿掉', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const v = device({ brands: [], data: {} }, 'viewer'); v.sync(srv);
  v.rec('b1', 'r1').amount = 5;
  v.snap.data.b1.records.push({ id: 'extra', type: 'income', amount: 1 });
  v.sync(srv);
  assert.equal(v.rec('b1', 'r1').amount, 800);
  assert.equal(v.rec('b1', 'extra'), undefined);
});

test('品牌在別台被刪：這個品牌底下的排隊、衝突、對齊狀態一起清掉', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const b = device(base()); b.sync(srv);
  b.rec('b1', 'r1').amount = 1;
  C.planPush(b.st, b.local(), newId);            /* 排進待送出，還沒送 */
  a.snap.brands[0] = Object.assign({}, a.snap.brands[0], { deleted: true }); a.sync(srv);
  const p = C.planPull(b.st, b.local(), srv.cloud(), 'owner', newId);
  b.write(p.apply);
  assert.ok(!Object.keys(b.st.outbox).some(k => k.includes('|b1|') && !k.startsWith('brand')));
  assert.ok(!Object.keys(b.st.shadow).some(k => k.startsWith('record|b1|')));
});

test('只抓有變動的：拿到的只有新版本，其他資料不受影響；唯讀帳號也不會被誤刪', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const v = device({ brands: [], data: {} }, 'viewer'); v.sync(srv);
  const since = C.maxRevision(srv.cloud());   /* 測試裡直接用目前最大值當起點 */
  a.rec('b1', 'r1').amount = 4321; a.sync(srv);
  const all = srv.cloud();
  const inc = {}; Object.keys(all).forEach(k => { if (all[k].rev > since) inc[k] = all[k]; });
  assert.equal(Object.keys(inc).length, 1);
  const p = C.planPull(v.st, v.local(), inc, 'viewer', newId, { full: false });
  assert.deepEqual(p.remove, []);
  v.write(p.apply, p.remove);
  assert.equal(v.rec('b1', 'r1').amount, 4321);
  assert.equal(v.rec('b1', 'r2').amount, 100);
  assert.equal(C.maxRevision(inc), C.maxRevision(all));
});

test('只抓有變動的起點：多抓一輪的重疊、品牌還沒到時不往前推、每種資料各自一組', () => {
  const st = C.newState();
  const ents = r => ({ k: { kind: 'record', rev: r } });
  C.advanceWatermarks(st, { a: { kind: 'brand', rev: 5 }, b: { kind: 'record', rev: '9' } }, false);
  assert.equal(C.sinceFor(st, 'record'), 0);          /* 第一輪之後仍從 0 抓（重疊一輪） */
  C.advanceWatermarks(st, ents(12), false);
  assert.equal(C.sinceFor(st, 'record'), 9);          /* 上一輪看過的最大值 */
  assert.equal(C.sinceFor(st, 'brand'), 5);
  C.advanceWatermarks(st, ents(20), true);             /* 有紀錄在等品牌：不推進 */
  assert.equal(C.sinceFor(st, 'record'), 9);
  assert.equal(C.maxRevision({ x: { kind: 'record', rev: '10' }, y: { kind: 'record', rev: 9 } }), 10);
});

test('第一次對齊一定整包，就算呼叫的人說只抓有變動', () => {
  const srv = fakeServer(); const a = device(base()); a.sync(srv);
  const fresh = device({ brands: [{ id: 'b_auto', name: 'x' }], data: { b_auto: { opts: {}, records: [] } } });
  const p = C.planPull(fresh.st, fresh.local(), srv.cloud(), 'owner', newId, { full: false });
  assert.deepEqual(p.dropBrands, ['b_auto']);
});
