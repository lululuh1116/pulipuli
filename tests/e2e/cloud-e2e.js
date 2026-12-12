// 雲端同步的瀏覽器整合測試：用假的 Supabase（攔截網路請求）跑登入、第一次搬資料、修改送出、衝突、改密碼、Gist 只備份。
// 不連任何真的服務。執行：node tests/e2e/cloud-e2e.js（需要 playwright 和 chromium）
'use strict';
const path = require('path');
const fs = require('fs');
const assert = require('assert/strict');
let chromium;
try { ({ chromium } = require('playwright')); } catch (e) { ({ chromium } = require('/opt/npm-tools/node_modules/playwright')); }

const ROOT = path.resolve(__dirname, '../..');
const FAKE = 'https://fake-project.supabase.co';
const SHOT_DIR = process.env.SHOT_DIR || path.join(ROOT, 'tests/e2e/out');

function fakeSupabase() {
  const db = { brands: {}, brand_options: {}, records: {}, applied: {}, rev: 0, imported: false, calls: [], password: 'temp-pass-123', role: 'owner' };
  const key = (k, b, i) => k + '|' + b + '|' + i;
  function table(kind) { return kind === 'brand' ? db.brands : kind === 'options' ? db.brand_options : db.records; }
  function apply(a) {
    if (db.role !== 'owner') return { status: 403, body: { message: 'not_owner' } };
    if (db.applied[a.p_mutation_id]) return { status: 200, body: db.applied[a.p_mutation_id] };
    if (a.p_kind !== 'brand' && !db.brands[key('brand', a.p_brand_id, a.p_brand_id)]) return { status: 400, body: { message: 'brand_missing' } };
    const k = key(a.p_kind, a.p_brand_id, a.p_id), t = table(a.p_kind), cur = t[k];
    let res;
    if ((!cur && a.p_base_revision !== 0) || (cur && cur.revision !== a.p_base_revision)) {
      res = { status: 'conflict', current: cur ? { payload: cur.payload, deleted: cur.deleted, revision: cur.revision } : null };
    } else {
      db.rev++;
      t[k] = { brand_id: a.p_brand_id, id: a.p_id, payload: a.p_payload, deleted: a.p_payload.deleted === true, revision: db.rev };
      res = { status: 'ok', revision: db.rev };
    }
    db.applied[a.p_mutation_id] = res;
    return { status: 200, body: res };
  }
  function importSnap(snap) {
    if (db.imported) return { status: 400, body: { message: 'already_imported' } };
    snap.brands.forEach(b => { db.rev++; db.brands[key('brand', b.id, b.id)] = { id: b.id, payload: b, deleted: !!b.deleted, revision: db.rev }; });
    let nr = 0;
    Object.keys(snap.data).forEach(bid => {
      const d = snap.data[bid];
      if (d.opts) { db.rev++; db.brand_options[key('options', bid, bid)] = { brand_id: bid, payload: d.opts, deleted: false, revision: db.rev }; }
      (d.records || []).forEach(r => { db.rev++; nr++; db.records[key('record', bid, r.id)] = { brand_id: bid, id: r.id, payload: r, deleted: !!r.deleted, revision: db.rev }; });
    });
    db.imported = true;
    return { status: 200, body: { status: 'ok', brands: snap.brands.length, options: Object.keys(db.brand_options).length, records: nr } };
  }
  async function handle(route) {
    const req = route.request();
    const url = new URL(req.url());
    const body = req.postData() ? JSON.parse(req.postData()) : null;
    db.calls.push(req.method() + ' ' + url.pathname + url.search);
    const json = (status, b) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(b) });
    if (req.headers()['apikey'] !== 'sb_publishable_test') return json(401, { message: 'no apikey' });
    const p = url.pathname;
    if (p === '/auth/v1/token') {
      if (url.searchParams.get('grant_type') === 'password') {
        if (body.password !== db.password) return json(400, { error_description: 'Invalid login credentials' });
        return json(200, { access_token: 'acc1', refresh_token: 'ref1', expires_in: 3600, user: { id: 'u1', email: body.email } });
      }
      return json(200, { access_token: 'acc2', refresh_token: 'ref2', expires_in: 3600, user: { id: 'u1', email: 'enen@test' } });
    }
    if (req.headers()['authorization'] !== 'Bearer acc1' && req.headers()['authorization'] !== 'Bearer acc2') return json(401, { message: 'jwt' });
    if (p === '/auth/v1/user' && req.method() === 'PUT') { db.password = body.password; return json(200, { id: 'u1' }); }
    if (p === '/auth/v1/logout') return route.fulfill({ status: 204, body: '' });
    if (p === '/rest/v1/rpc/my_membership') return json(200, { store_id: 's1', store_name: '恩恩', role: db.role, imported: db.imported });
    if (p === '/rest/v1/rpc/apply_mutation') { const r = apply(body); return json(r.status, r.body); }
    if (p === '/rest/v1/rpc/import_snapshot') { const r = importSnap(body.p_snapshot); return json(r.status, r.body); }
    const m = p.match(/^\/rest\/v1\/(brands|brand_options|records)$/);
    if (m && req.method() === 'GET') {
      const off = Number(url.searchParams.get('offset') || 0), lim = Number(url.searchParams.get('limit') || 1000);
      const gt = url.searchParams.get('revision');
      const since = gt && gt.startsWith('gt.') ? Number(gt.slice(3)) : -1;
      if (since >= 0) db.incremental = (db.incremental || 0) + 1;
      return json(200, Object.values(db[m[1]]).filter(r => r.revision > since).slice(off, off + lim));
    }
    return json(404, { message: 'not found ' + p });
  }
  return { db, handle };
}

const seed = {
  pp_brands: [{ id: 'b_main', name: 'Pulipuli.studio', updatedAt: 1 }, { id: 'b_ouo', name: 'ouo_fish.nail', updatedAt: 1 }, { id: 'b_old', name: '舊品牌', deleted: true, updatedAt: 1 }],
  pp_curBrand: 'b_main',
  'pp_records__b_main': [
    { id: 'r1', type: 'income', date: '2026-12-01', amount: 800, items: ['單色'], customer: '小美', updatedAt: 1 },
    { id: 'r2', type: 'expense', date: '2026-12-02', amount: 120, category: '耗材', items: ['棉片'], updatedAt: 1 },
    { id: 'r3', type: 'income', date: '2026-11-20', amount: 500, items: ['單色'], deleted: true, updatedAt: 1 }
  ],
  'pp_records__b_ouo': [{ id: 'o1', type: 'income', date: '2026-12-03', amount: 1500, items: ['造型'], customer: '阿花', updatedAt: 1 }],
  pp_sync: { token: 'ghp_fake_for_test', gistId: 'g1', last: 1, syncedGist: 'g1' }
};

async function waitUntil(fn, ms = 6000) {
  const t0 = Date.now();
  while (!fn()) { if (Date.now() - t0 > ms) throw new Error('等太久：' + fn); await new Promise(r => setTimeout(r, 100)); }
}

(async () => {
  fs.mkdirSync(SHOT_DIR, { recursive: true });
  const fake = fakeSupabase();
  /* 0. 沒填 CONFIG：雲端功能完全不出現，App 跟以前一樣 */
  {
    const b0 = await chromium.launch();
    const p0 = await b0.newPage();
    const errs0 = [];
    p0.on('pageerror', e => errs0.push(String(e)));
    await p0.route('https://app.test/**', route => {
      const u = new URL(route.request().url());
      const f = u.pathname === '/' ? 'index.html' : u.pathname.slice(1);
      let body0 = fs.readFileSync(path.join(ROOT, f), 'utf8');
      if (f === 'cloud.js') body0 = body0.replace(/var CONFIG = \{[^}]*\};/, "var CONFIG = { url: '', key: '' };");   /* 模擬沒填設定的版本 */
      route.fulfill({ status: 200, contentType: f.endsWith('.js') ? 'application/javascript' : 'text/html', body: body0 });
    });
    await p0.route(/^(?!https:\/\/app\.test).*/, r => r.abort());
    await p0.goto('https://app.test/');
    await p0.click('#gearBtn');
    await p0.click('text=☁️ 雲端同步');
    assert.equal(await p0.evaluate(() => PPCloud.enabled), false);
    assert.equal(await p0.locator('text=雲端資料庫').count(), 0);
    assert.deepEqual(errs0, []);
    await b0.close();
  }
  const gist = { patches: 0, gets: 0 };
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 390, height: 844 } });
  const errors = [];
  page.on('pageerror', e => errors.push(String(e)));
  page.on('dialog', d => d.accept());
  await page.route('https://app.test/**', route => {
    const u = new URL(route.request().url());
    const f = u.pathname === '/' ? 'index.html' : u.pathname.slice(1);
    let body = fs.readFileSync(path.join(ROOT, f), 'utf8');
    if (f === 'cloud.js') body = body.replace(/var CONFIG = \{[^}]*\};/, "var CONFIG = { url: '" + FAKE + "', key: 'sb_publishable_test' };");
    route.fulfill({ status: 200, contentType: f.endsWith('.js') ? 'application/javascript' : 'text/html', body });
  });
  await page.route(FAKE + '/**', r => fake.handle(r));
  await page.route('https://api.github.com/**', route => {
    const req = route.request();
    if (req.method() === 'PATCH') gist.patches++; else gist.gets++;
    route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify({ id: 'g1', updated_at: 'x', files: { 'pulipuli-data.json': { content: JSON.stringify({ brands: [], data: {} }) } } }) });
  });
  await page.route(/^(?!https:\/\/(app\.test|fake-project\.supabase\.co|api\.github\.com)).*/, r => r.abort());

  await page.goto('https://app.test/');
  await page.evaluate(s => { localStorage.clear(); for (const k in s) localStorage.setItem(k, JSON.stringify(s[k])); }, seed);
  await page.reload();
  await page.waitForTimeout(500);

  // 1. 登入（先錯密碼）
  await page.click('#gearBtn');
  await page.click('text=☁️ 雲端同步');
  await page.screenshot({ path: path.join(SHOT_DIR, '1-login.png') });
  await page.fill('#setBody input[type=email]', 'enen@test');
  await page.fill('#setBody input[type=password]', 'wrong');
  await page.click('#setBody button:has-text("登入")');
  await page.waitForTimeout(300);
  assert.equal(await page.evaluate(() => PPCloud.signedIn()), false, '錯密碼不能登入');
  await page.fill('#setBody input[type=password]', 'temp-pass-123');
  await page.click('#setBody button:has-text("登入")');
  await page.waitForSelector('button:has-text("第一次搬資料到雲端")');
  assert.equal(await page.evaluate(() => PPCloud.isActive()), false);

  // 2. 第一次搬資料（會先下載備份檔）
  const dl = page.waitForEvent('download');
  await page.click('button:has-text("第一次搬資料到雲端")');
  const file = await dl;
  assert.match(file.suggestedFilename(), /^pulipuli-before-cloud-/);
  await page.waitForFunction(() => PPCloud.isActive());
  await page.waitForTimeout(500);
  assert.equal(Object.keys(fake.db.brands).length, 3, '三個品牌（含已刪除）');
  assert.equal(Object.keys(fake.db.records).length, 4, '四筆紀錄（含刪除標記）');
  assert.equal(await page.evaluate(() => PPCloud.status().kind), 'synced');
  await page.screenshot({ path: path.join(SHOT_DIR, '2-after-import.png') });

  // 3. 手動比對一致
  await page.click('button:has-text("手動比對")');
  await page.waitForSelector('text=完全一致');

  // 4. 本機改一筆 → 自動送出，base 是搬資料時的版本
  const before = fake.db.records['record|b_main|r1'].revision;
  await page.evaluate(() => { records.find(r => r.id === 'r1').amount = 900; records.find(r => r.id === 'r1').updatedAt = Date.now(); saveRecords(); });
  await waitUntil(() => fake.db.records['record|b_main|r1'].payload.amount === 900);
  await page.waitForFunction(() => PPCloud.status().kind === 'synced' && Object.keys(JSON.parse(localStorage.getItem('pp_cloud_state')).outbox).length === 0, null, { timeout: 5000 });
  assert.ok(fake.db.records['record|b_main|r1'].revision > before);

  // 5. 另一台改了另一筆 → 抓回來更新畫面資料
  fake.db.rev++; fake.db.records['record|b_ouo|o1'] = Object.assign({}, fake.db.records['record|b_ouo|o1'], { payload: Object.assign({}, fake.db.records['record|b_ouo|o1'].payload, { amount: 1600 }), revision: fake.db.rev });
  const incBefore = fake.db.incremental || 0;
  await page.evaluate(() => PPCloud.schedule());
  await waitUntil(() => (fake.db.incremental || 0) > incBefore);
  await page.waitForFunction(() => JSON.parse(localStorage.getItem('pp_records__b_ouo')).find(r => r.id === 'o1').amount === 1600, null, { timeout: 5000 });

  // 6. 兩邊同時改同一筆 → 衝突畫面 → 留這台的
  fake.db.rev++; fake.db.records['record|b_main|r2'] = Object.assign({}, fake.db.records['record|b_main|r2'], { payload: Object.assign({}, fake.db.records['record|b_main|r2'].payload, { amount: 200 }), revision: fake.db.rev });
  await page.evaluate(() => { const r = records.find(x => x.id === 'r2'); r.amount = 300; r.updatedAt = Date.now(); localStorage.setItem(K_REC(), JSON.stringify(records)); });
  await page.evaluate(() => PPCloud.syncNow());
  assert.equal(await page.evaluate(() => PPCloud.conflicts().length), 1);
  assert.equal(fake.db.records['record|b_main|r2'].payload.amount, 200, '衝突時不送出');
  await page.evaluate(() => openSettings('sync'));
  await page.waitForSelector('text=兩邊都改過的資料');
  await page.screenshot({ path: path.join(SHOT_DIR, '3-conflict.png'), fullPage: true });
  await page.click('#cloudConflicts button:has-text("留這台的")');
  await waitUntil(() => fake.db.records['record|b_main|r2'].payload.amount === 300);
  await page.waitForFunction(() => PPCloud.conflicts().length === 0 && PPCloud.status().kind === 'synced', null, { timeout: 5000 });

  // 7. 另一台刪掉、這台離線改 → 衝突，按「保留刪除」
  fake.db.rev++; fake.db.records['record|b_main|r1'] = Object.assign({}, fake.db.records['record|b_main|r1'], { payload: Object.assign({}, fake.db.records['record|b_main|r1'].payload, { deleted: true }), deleted: true, revision: fake.db.rev });
  await page.evaluate(() => { const r = records.find(x => x.id === 'r1'); r.amount = 999; localStorage.setItem(K_REC(), JSON.stringify(records)); });
  await page.evaluate(() => PPCloud.syncNow());
  await page.evaluate(() => openSettings('sync'));
  await page.click('#cloudConflicts button:has-text("保留刪除")');
  await page.waitForFunction(() => PPCloud.conflicts().length === 0);
  assert.equal(await page.evaluate(() => records.find(x => x.id === 'r1').deleted), true);

  // 8. Gist：雲端啟用後只上傳，不合併
  const gp = gist.patches;
  await page.evaluate(() => syncNow(true));
  assert.ok(gist.patches > gp, 'Gist 有備份上傳');

  // 8b. 開著記帳畫面時，背景同步先不抓資料
  assert.equal(await page.evaluate(() => { document.getElementById('entrySheet').classList.add('show'); const b = cloudAdapter().busy(); document.getElementById('entrySheet').classList.remove('show'); return b; }), true);

  // 9. 改密碼（同時登出其他裝置）
  await page.evaluate(() => openSettings('sync'));
  await page.click('button:has-text("改密碼")');
  const pws = await page.$$('#setBody input[autocomplete=new-password]');
  await pws[0].fill('new-pass-456'); await pws[1].fill('new-pass-456');
  await page.click('button:has-text("確定改密碼")');
  await page.waitForTimeout(400);
  assert.equal(fake.db.password, 'new-pass-456');
  assert.ok(fake.db.calls.some(c => c.startsWith('POST /auth/v1/logout?scope=others')));

  // 10. 第二台新手機（本機是空的）登入 → 整包從雲端重建
  const ctx2 = await browser.newContext({ viewport: { width: 390, height: 844 } });
  const p2 = await ctx2.newPage();
  p2.on('pageerror', e => errors.push('p2 ' + e));
  await p2.route('https://app.test/**', route => {
    const u = new URL(route.request().url());
    const f = u.pathname === '/' ? 'index.html' : u.pathname.slice(1);
    let body = fs.readFileSync(path.join(ROOT, f), 'utf8');
    if (f === 'cloud.js') body = body.replace(/var CONFIG = \{[^}]*\};/, "var CONFIG = { url: '" + FAKE + "', key: 'sb_publishable_test' };");
    route.fulfill({ status: 200, contentType: f.endsWith('.js') ? 'application/javascript' : 'text/html', body });
  });
  await p2.route(FAKE + '/**', r => fake.handle(r));
  await p2.route(/^(?!https:\/\/(app\.test|fake-project\.supabase\.co)).*/, r => r.abort());
  await p2.goto('https://app.test/');
  /* 新手機打開時自動建了一個空白品牌（id 跟雲端不同） */
  await p2.evaluate(() => { localStorage.setItem('pp_brands', JSON.stringify([{ id: 'b_auto', name: 'PuliPuli.Studio', updatedAt: 1 }])); localStorage.setItem('pp_curBrand', 'b_auto'); localStorage.setItem('pp_records__b_auto', '[]'); });
  await p2.reload();
  await p2.evaluate(() => PPCloud.signIn('enen@test', 'new-pass-456'));
  await p2.waitForTimeout(500);
  const rebuilt = await p2.evaluate(() => ({ brands: JSON.parse(localStorage.getItem('pp_brands')).length, r2: JSON.parse(localStorage.getItem('pp_records__b_main')).find(r => r.id === 'r2').amount, ouo: JSON.parse(localStorage.getItem('pp_records__b_ouo')).length }));
  assert.equal(rebuilt.r2, 300);
  assert.equal(rebuilt.ouo, 1);
  assert.equal(await p2.evaluate(() => curBrand), 'b_main', '新手機換到雲端的品牌');
  assert.equal(await p2.evaluate(() => document.getElementById('noticeBanner').textContent.includes('已在其他裝置刪除')), false, '不該跳刪除通知');
  assert.equal(Object.keys(fake.db.brands).length, 3, '新手機自動建的空白品牌沒有送上雲端');
  const cmp2 = await p2.evaluate(() => PPCloud.compare());
  assert.equal(cmp2.same, true, '新手機重建後和雲端一致：' + JSON.stringify(cmp2));

  // 11. 唯讀帳號：改的不送
  fake.db.role = 'viewer';
  await p2.evaluate(() => PPCloud.signOut());
  await p2.evaluate(() => PPCloud.signIn('lulu@test', 'new-pass-456'));
  const callsBefore = fake.db.calls.filter(c => c.includes('apply_mutation')).length;
  await p2.evaluate(() => { const r = records.find(x => x.id === 'r2'); if (r) { r.amount = 1; saveRecords(); } });
  await p2.waitForTimeout(2500);
  assert.equal(fake.db.calls.filter(c => c.includes('apply_mutation')).length, callsBefore, '唯讀帳號不送出');
  await p2.evaluate(() => PPCloud.syncNow());
  assert.equal(await p2.evaluate(() => records.find(x => x.id === 'r2').amount), 300, '唯讀帳號改的會被雲端蓋回');
  assert.equal(await p2.evaluate(() => PPCloud.gistMode()), 'off', '唯讀帳號不用 Gist');
  await p2.evaluate(() => openSettings('sync'));
  await p2.screenshot({ path: path.join(SHOT_DIR, '4-viewer.png'), fullPage: true });

  assert.deepEqual(errors, [], '頁面不能有錯誤');
  await browser.close();
  console.log('雲端同步整合測試全部通過');
})().catch(e => { console.error(e); process.exit(1); });
