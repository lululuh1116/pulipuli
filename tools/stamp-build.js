#!/usr/bin/env node
/* 幫 index.html 蓋版本章（LULU 2026-12-21 Q71A）：PP_BUILD＝把這一行換成固定字之後，整份檔案的 SHA-256 前 12 碼。
   每次改完 index.html 跑一次：node tools/stamp-build.js。tests/build-stamp.test.js 會檢查有沒有蓋對。 */
const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const file = path.join(__dirname, '..', 'index.html');
const RE = /const PP_BUILD='[^']*';/;
function stampOf(html) {
  return crypto.createHash('sha256').update(html.replace(RE, "const PP_BUILD='';")).digest('hex').slice(0, 12);
}
module.exports = { stampOf, RE };
if (require.main === module) {
  const html = fs.readFileSync(file, 'utf8');
  if (!RE.test(html)) { console.error('index.html 裡找不到 PP_BUILD'); process.exit(1); }
  const stamp = stampOf(html);
  fs.writeFileSync(file, html.replace(RE, `const PP_BUILD='${stamp}';`));
  console.log('PP_BUILD =', stamp);
}
