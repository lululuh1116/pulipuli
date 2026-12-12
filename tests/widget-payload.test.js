/* 手機小工具（android-widget）新增的預約，網頁版收到時白名單驗證（index.html 的 sanitizeRecord）不能改掉任何欄位，
   不然網頁版會以為內容不一樣、又把它當成新的改動送回雲端。
   fixtures/widget-payload.json 是小工具測試（CodecTest，-PpayloadOut）實際產生的內容；改了小工具的格式要重產這個檔。 */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const vm = require('vm');

function loadSanitize() {
  const html = fs.readFileSync(path.join(__dirname, '..', 'index.html'), 'utf8');
  const pick = (re) => { const m = html.match(re); assert.ok(m, '在 index.html 找不到：' + re); return m[0]; };
  const src = [
    pick(/const REC_TYPES=\[[^\]]*\];/),
    pick(/const uid=\(\)=>[^\n]*/),
    pick(/const UNSAFE_KEYS=[^\n]*/),
    pick(/(?:function cloneJSON|const cloneJSON)[\s\S]*?\n}\n|const cloneJSON=[^\n]*/),
    pick(/const isObj=[^\n]*/),
    pick(/function keepUnknown[\s\S]*?const sanitizeRecords=[^\n]*/)
  ].join('\n');
  const ctx = {};
  vm.createContext(ctx);
  vm.runInContext(src + '\nthis.sanitizeRecord=sanitizeRecord;', ctx);
  return ctx.sanitizeRecord;
}

test('小工具新增的預約，網頁版白名單驗證後完全不變', () => {
  const sanitizeRecord = loadSanitize();
  const list = JSON.parse(fs.readFileSync(path.join(__dirname, 'fixtures', 'widget-payload.json'), 'utf8'));
  assert.ok(list.length >= 2);
  list.forEach(p => {
    const out = sanitizeRecord(JSON.parse(JSON.stringify(p)));
    assert.deepStrictEqual(JSON.parse(JSON.stringify(out)), p);
  });
});
