'use strict';
/* index.html 的 PP_BUILD 要跟內容對得上，不然手機上不會跳「有新版本」（LULU 2026-12-21 Q71A）。
   失敗時跑：node tools/stamp-build.js */
const test = require('node:test');
const assert = require('node:assert');
const fs = require('fs');
const path = require('path');
const { stampOf, RE } = require('../tools/stamp-build.js');

test('index.html 的 PP_BUILD 有照內容蓋章', () => {
  const html = fs.readFileSync(path.join(__dirname, '..', 'index.html'), 'utf8');
  const m = html.match(RE);
  assert.ok(m, '找不到 PP_BUILD');
  assert.strictEqual(m[0], `const PP_BUILD='${stampOf(html)}';`, '版本章過期了，請跑 node tools/stamp-build.js');
});
