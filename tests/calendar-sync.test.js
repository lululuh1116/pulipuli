/* 日曆同步腳本（tools/google-calendar-sync.gs）的純計算部分：雲端資料庫三張表 → 備份形狀 → 日曆活動。
   Apps Script 的服務（UrlFetchApp、CalendarApp…）用假的，只測不碰外部的函式。 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

function load(props) {
  const store = Object.assign({}, props || {});
  const calls = [];
  const ctx = {
    Logger: { log() {} },
    Utilities: { formatDate: (d) => d.toISOString().slice(0, 10), sleep() {} },
    PropertiesService: { getScriptProperties: () => ({
      getProperty: k => (k in store ? store[k] : null),
      setProperty: (k, v) => { store[k] = v; },
      deleteProperty: k => { delete store[k]; }
    }) },
    UrlFetchApp: { fetch: (url, opt) => { calls.push({ url, opt }); return ctx.__respond(url, opt); } },
    __respond: () => ({ getResponseCode: () => 500, getContentText: () => '', getHeaders: () => ({}) })
  };
  vm.createContext(ctx);
  const src = fs.readFileSync(path.join(__dirname, '..', 'tools', 'google-calendar-sync.gs'), 'utf8');
  vm.runInContext(src + '\nthis.CONFIG=CONFIG;', ctx);
  return { ctx, store, calls };
}
const resp = (code, body, headers) => ({ getResponseCode: () => code, getContentText: () => JSON.stringify(body), getHeaders: () => headers || {} });

const brands = [
  { id: 'b_main', payload: { id: 'b_main', name: 'Pulipuli.studio', updatedAt: 1 }, deleted: false },
  { id: 'b_ouo', payload: { id: 'b_ouo', name: 'ouo_fish.nail', updatedAt: 1 }, deleted: false },
  { id: 'b_old', payload: { id: 'b_old', name: '舊店', updatedAt: 1, deleted: true }, deleted: true }
];
const stores = [
  { brand_id: 'b_main', store: { name: 'Pulipuli.studio', logo: '' } },
  { brand_id: 'b_ouo', store: { name: 'ouo_fish.nail', logo: '' } }
];
const recs = [
  { brand_id: 'b_main', payload: { id: 'r1', type: 'booking', date: '2026-12-20', name: '布丁狗', time: '15:00', channel: 'LINE', plans: [{ name: '單色', price: 800 }], planNote: '', deposit: 200, updatedAt: 5 } },
  { brand_id: 'b_ouo', payload: { id: 'r2', type: 'income', date: '2026-12-14', customer: '小美', bkTime: '9:30', amount: 1200, items: ['造型'], breakdown: { base: { name: '造型', price: 1200 }, addons: [], removal: null }, note: '', updatedAt: 5 } },
  { brand_id: 'b_ouo', payload: { id: 'r3', type: 'income', date: '2026-12-14', customer: '路人', amount: 500, items: [], updatedAt: 5 } }
];

test('三張表組成備份形狀：已刪品牌保留、店名放進 opts.store', () => {
  const { ctx } = load();
  const p = ctx.cloudToPayload(brands, stores, recs);
  assert.deepStrictEqual(JSON.parse(JSON.stringify(p.brands.map(b => [b.id, !!b.deleted]))), [['b_main', false], ['b_ouo', false], ['b_old', true]]);
  // payload 裡殘留的舊刪除標記，以資料表的刪除欄為準
  const p2 = ctx.cloudToPayload([{ id: 'b_x', payload: { id: 'b_x', name: 'x', deleted: true }, deleted: false }], [], []);
  assert.strictEqual(p2.brands[0].deleted, undefined);
  assert.strictEqual(p.data.b_main.opts.store.name, 'Pulipuli.studio');
  assert.strictEqual(p.data.b_ouo.records.length, 2);
  assert.strictEqual(p.data.b_old.records.length, 0);
});

test('雲端組出來的跟 Gist 備份算出的日曆活動一樣', () => {
  const { ctx } = load();
  const fromCloud = ctx.buildWanted(ctx.cloudToPayload(brands, stores, recs), '2026-11-13', '2027-06-11');
  const gist = {
    brands: brands.map(b => b.payload),
    data: {
      b_main: { records: [recs[0].payload], opts: { store: stores[0].store } },
      b_ouo: { records: [recs[1].payload, recs[2].payload], opts: { store: stores[1].store } },
      b_old: { records: [], opts: {} }
    }
  };
  const fromGist = ctx.buildWanted(gist, '2026-11-13', '2027-06-11');
  assert.deepStrictEqual(JSON.parse(JSON.stringify(fromCloud)), JSON.parse(JSON.stringify(fromGist)));
  assert.deepStrictEqual(JSON.parse(JSON.stringify(Object.keys(fromCloud).sort())), ['b_main:r1', 'b_ouo:r2']);
  assert.strictEqual(fromCloud['b_main:r1'].title, '【美甲預約】布丁狗-PULI');
  assert.strictEqual(fromCloud['b_ouo:r2'].time, '09:30');
});

test('讀不到任何品牌就丟錯，不會把日曆清空', () => {
  const { ctx } = load();
  assert.throws(() => ctx.cloudToPayload([], [], []), /讀不到任何品牌/);
});

test('登入：有 ppRefresh 用它換，新的憑證存回去；不碰密碼', () => {
  const { ctx, store, calls } = load({ ppRefresh: 'old', PP_PASSWORD: 'pw' });
  ctx.__respond = (url) => /grant_type=refresh_token/.test(url) ? resp(200, { access_token: 'A', refresh_token: 'new' }) : resp(400, {});
  assert.strictEqual(ctx.cloudToken_(), 'A');
  assert.strictEqual(store.ppRefresh, 'new');
  assert.strictEqual(calls.length, 1);
  assert.ok(!calls[0].opt.payload.includes('pw'));
});

test('登入：ppRefresh 失效就用 PP_PASSWORD 重新登入', () => {
  const { ctx, store, calls } = load({ ppRefresh: 'dead', PP_PASSWORD: 'pw' });
  ctx.__respond = (url) => /grant_type=password/.test(url) ? resp(200, { access_token: 'B', refresh_token: 'r2' }) : resp(400, {});
  assert.strictEqual(ctx.cloudToken_(), 'B');
  assert.strictEqual(store.ppRefresh, 'r2');
  assert.strictEqual(JSON.parse(calls[1].opt.payload).email, ctx.CONFIG.CLOUD_EMAIL);
});

test('登入：沒填密碼、密碼錯都丟錯', () => {
  let { ctx } = load({});
  assert.throws(() => ctx.cloudToken_(), /PP_PASSWORD/);
  ({ ctx } = load({ PP_PASSWORD: 'bad' }));
  ctx.__respond = () => resp(400, { error: 'invalid_grant' });
  assert.throws(() => ctx.cloudToken_(), /登入失敗（HTTP 400）/);
});

test('登入：雲端暫時有問題（429／5xx）不丟掉 ppRefresh、不改用密碼', () => {
  for (const code of [429, 500, 503]) {
    const { ctx, store, calls } = load({ ppRefresh: 'keep', PP_PASSWORD: 'pw' });
    ctx.__respond = () => resp(code, {});
    assert.throws(() => ctx.cloudToken_(), new RegExp('暫時換不了登入憑證（HTTP ' + code + '）'));
    assert.strictEqual(store.ppRefresh, 'keep');
    assert.strictEqual(calls.length, 1);
  }
});

test('分頁：照總筆數讀到齊；讀不齊、沒回總筆數、HTTP 錯誤都丟錯', () => {
  let { ctx, calls } = load();
  let n = 0;
  ctx.__respond = () => { n++; return resp(200, new Array(n === 1 ? 1000 : 3).fill({ x: 1 }), { 'Content-Range': (n === 1 ? '0-999' : '1000-1002') + '/1003' }); };
  assert.strictEqual(ctx.cloudGetAll_('t', 'records', 'select=x').length, 1003);
  assert.match(calls[0].url, /limit=1000&offset=0$/);
  assert.match(calls[1].url, /limit=1000&offset=1000$/);
  assert.strictEqual(calls[0].opt.headers.Authorization, 'Bearer t');
  assert.strictEqual(calls[0].opt.headers.Prefer, 'count=exact');
  // 網址裡的 > ( ) 要先換掉，Apps Script 才收（實跑遇到「下列引數無效」）
  ({ ctx, calls } = load());
  ctx.__respond = () => resp(200, [{ x: 1 }], { 'Content-Range': '0-0/1' });
  ctx.cloudGetAll_('t', 'brand_options', 'select=brand_id,store:payload->store&type=in.(booking,income)');
  assert.match(calls[0].url, /select=brand_id,store:payload-%3Estore&type=in\.%28booking,income%29&limit=1000&offset=0$/);
  assert.ok(!/[<>()]/.test(calls[0].url));
  // 雲端單次上限被調小（每頁只回 500）：照總筆數繼續讀，不會當成讀完
  ({ ctx, calls } = load());
  n = 0;
  ctx.__respond = () => { n++; return resp(200, new Array(n < 3 ? 500 : 200).fill({ x: 1 }), { 'content-range': 'x/1200' }); };
  assert.strictEqual(ctx.cloudGetAll_('t', 'records', 'select=x').length, 1200);
  assert.deepStrictEqual(calls.map(c => c.url.match(/offset=(\d+)/)[1]), ['0', '500', '1000']);
  // 總筆數對不上
  ({ ctx } = load());
  n = 0;
  ctx.__respond = () => { n++; return resp(200, n === 1 ? [{ x: 1 }] : [], { 'Content-Range': '0-0/5' }); };
  assert.throws(() => ctx.cloudGetAll_('t', 'records', 'select=x'), /只讀到 1／5 筆/);
  ({ ctx } = load());
  ctx.__respond = () => resp(200, [{ x: 1 }], {});
  assert.throws(() => ctx.cloudGetAll_('t', 'records', 'select=x'), /沒有回總筆數/);
  ({ ctx } = load());
  ctx.__respond = () => resp(401, {});
  assert.throws(() => ctx.cloudGetAll_('t', 'records', 'select=x'), /HTTP 401/);
});
