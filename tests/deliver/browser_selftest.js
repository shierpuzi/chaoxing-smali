/**
 * browser_selftest.js —— 用**真实浏览器引擎**跑仿真页的自检，并抓回结果
 *
 * 为什么还要这一步：
 *   verify_sim.js 用的是手写 DOM 桩。桩再好也只是「我认为浏览器会这样」。
 *   这里让同一个页面在真正的 Blink 里跑一遍 before/after，
 *   如果结论一致，就说明那个结论不是我的桩造出来的。
 *
 * 做法：起 chrome --headless --dump-dom，页面侧 ?selftest=1 会把结果写进
 * <pre id="selftest">，这里把它抠出来。
 *
 * 前提：仿真器已在本机跑着（python tests/deliver/exam_webview_sim.py 8791）
 *
 * 用法：
 *   node tests/deliver/browser_selftest.js
 *   node tests/deliver/browser_selftest.js --port 9000
 */
'use strict';
const { execFileSync } = require('child_process');
const fs = require('fs');
const path = require('path');

const args = process.argv.slice(2);
const portArg = args.indexOf('--port');
const PORT = portArg >= 0 ? args[portArg + 1] : (process.env.SIM_PORT || '8791');

const CHROME_CANDIDATES = [
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe'
];
const chrome = CHROME_CANDIDATES.find(p => { try { return fs.existsSync(p); } catch (_) { return false; } });

if (!chrome) {
  console.error('找不到 Chrome / Edge。本步可跳过，结论仍由 verify_sim.js 提供。');
  process.exit(2);
}

const BINDS = ['touch', 'click', 'both'];

function runOne(bind) {
  const url = 'http://127.0.0.1:' + PORT + '/?bind=' + bind + '&selftest=1';
  const profile = path.join(require('os').tmpdir(), 'ksn-sim-' + process.pid + '-' + bind);
  const out = execFileSync(chrome, [
    '--headless=new',
    '--disable-gpu',
    '--no-first-run',
    '--no-default-browser-check',
    '--virtual-time-budget=4000',
    '--user-data-dir=' + profile,
    '--dump-dom',
    url
  ], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });

  const m = /<pre id="selftest">([\s\S]*?)<\/pre>/.exec(out);
  try { fs.rmSync(profile, { recursive: true, force: true }); } catch (_) {}
  if (!m) {
    // 页面没跑起来（服务没起 / 端口不对）
    return null;
  }
  const text = m[1]
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>')
    .replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&amp;/g, '&');
  return text.trim();
}

const B = '═'.repeat(74);
console.log('\n' + B);
console.log('真实浏览器引擎（Blink）自检 · 同一页面的 before / after');
console.log(B);
console.log('浏览器 : ' + chrome);
console.log('服务   : http://127.0.0.1:' + PORT + '/');
console.log('');

let anyFail = false;
const results = {};
for (const bind of BINDS) {
  const text = runOne(bind);
  if (!text) {
    console.error('bind=' + bind + ' 取不到结果 —— 服务没起？先跑：');
    console.error('  python tests/deliver/exam_webview_sim.py ' + PORT);
    process.exit(2);
  }
  results[bind] = text;
  console.log('【bind=' + bind + '】');
  console.log(text);
  console.log('');
  const bad = text.split('\n').slice(2).filter(l => /✘/.test(l) && /ksnTap/.test(l));
  if (bad.length) anyFail = true;
}

// ---- 断言：这三种绑定的**结果形状**必须符合预期
const wrong = [];
function need(cond, msg) { if (!cond) wrong.push(msg); }

// 解析自检块：前两行是头（bind=… / new Touch() 可用=…），其后是每题一行
function parse(text) {
  const lines = text.split(/\r?\n/);
  const meta = { bind: '', canTouch: null, rows: [] };
  for (const l of lines) {
    const m = /^bind=(\S+)/.exec(l);
    if (m) { meta.bind = m[1]; continue; }
    const t = /^new Touch\(\) 可用=(true|false)/.exec(l);
    if (t) { meta.canTouch = t[1] === 'true'; continue; }
    if (!/^\s*#/.test(l)) continue;
    if (/填空/.test(l)) continue;                  // 填空题不计入选择类断言
    const parts = l.trim().split(/\s{2,}/);
    meta.rows.push({
      num: parts[0], type: parts[1], expect: parts[2],
      click: parts[3] || '', src: parts[4] || '', fix: parts[5] || ''
    });
  }
  return meta;
}

const P = {};
for (const bind of BINDS) P[bind] = parse(results[bind]);

need(P.touch.rows.length === 7, '1. 应有 7 道可测题（填空不计），实际 ' + P.touch.rows.length);
need(P.touch.canTouch === true, '2. Blink 应支持 new Touch() 构造器');

// 1) touch 页面：裸 .click() 全部失败
const tClickOk = P.touch.rows.filter(r => /✔/.test(r.click));
need(tClickOk.length === 0,
  '3. bind=touch 下裸 .click() 应全部失败，实际成功 ' + tClickOk.length);
// 2) touch 页面：ksnTap 源码版也全部失败（TouchEvent 构造抛错 → touch 分支死掉）
const tSrcOk = P.touch.rows.filter(r => /✔/.test(r.src));
need(tSrcOk.length === 0,
  '4. bind=touch 下 ksnTap 源码版应**也全部失败**（普通对象当 Touch → TypeError），实际成功 ' + tSrcOk.length);
// 3) touch 页面：修正版全部成功
const tFixOk = P.touch.rows.filter(r => /✔/.test(r.fix));
need(tFixOk.length === P.touch.rows.length,
  '5. bind=touch 下 ksnTap 修正版应全部成功，实际 ' + tFixOk.length + '/' + P.touch.rows.length);
// 4) click 页面：裸 .click() 全部成功（对照）
const cClickOk = P.click.rows.filter(r => /✔/.test(r.click));
need(cClickOk.length === P.click.rows.length,
  '6. bind=click 下裸 .click() 应全部成功（对照），实际 ' + cClickOk.length + '/' + P.click.rows.length);

console.log(B);
if (wrong.length) {
  console.log('断言失败 ' + wrong.length + ' 条：');
  wrong.forEach(w => console.log('  - ' + w));
  console.log(B);
  process.exit(1);
}
console.log('真实浏览器下断言全部通过：');
console.log('  ✔ bind=touch（真机行为）：裸 .click() 全部 ✘ ——「日志说填了、卷面没选」被复刻');
console.log('  ✔ bind=touch（真机行为）：ksnTap **源码版**同样全部 ✘ ← 关键新发现');
console.log('    原因：源码把普通 JS 对象放进 changedTouches，WebIDL 要求 sequence<Touch>，');
console.log('          new TouchEvent() 直接抛 TypeError，被 try/catch 静默吞掉 → touch 根本没发出去');
console.log('  ✔ bind=touch（真机行为）：ksnTap 修正版（new Touch() + 单次 click）全部 ✔');
console.log('  ✔ bind=click（对照）    ：裸 .click() 全部 ✔ → 桌面复现器测不出这个 bug');
console.log('  → 与 verify_sim.js 的结论一致，说明那不是 DOM 桩的假象。');
console.log(B + '\n');
