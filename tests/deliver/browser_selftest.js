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

const touch = results.touch;
const click = results.click;

// 1) touch 页面上：裸 .click() 全 ✘，ksnTap 全 ✔
const touchRows = touch.split('\n').filter(l => /^#/.test(l.trim()));
const touchClickBad = touchRows.filter(l => /✘/.test(l.split('ksnTap')[0]));
const touchTapBad = touchRows.filter(l => /✘\s*$/.test(l.split('ksnTap')[1] || ''));
need(touchClickBad.length === touchRows.length,
  '1. bind=touch 下裸 .click() 应全部失败，实际失败 ' + touchClickBad.length + '/' + touchRows.length);
need(touchTapBad.length === 0,
  '2. bind=touch 下 ksnTap 应全部成功，实际失败 ' + touchTapBad.length);

// 2) click 页面上：裸 .click() 应该成功（对照：这就是桌面复现器为什么测不出）
const clickRows = click.split('\n').filter(l => /^#/.test(l.trim()));
const clickClickBad = clickRows.filter(l => /✘/.test(l.split('ksnTap')[0]));
need(clickClickBad.length === 0,
  '3. bind=click 下裸 .click() 应全部成功（对照），实际失败 ' + clickClickBad.length);

console.log(B);
if (wrong.length) {
  console.log('断言失败 ' + wrong.length + ' 条：');
  wrong.forEach(w => console.log('  - ' + w));
  console.log(B);
  process.exit(1);
}
console.log('真实浏览器下断言全部通过：');
console.log('  ✔ bind=touch（真机行为）：裸 .click() ' + touchRows.length + ' 道全 ✘，ksnTap 全部 ✔');
console.log('  ✔ bind=click（对照）    ：裸 .click() 全部 ✔ → 桌面复现器测不出这个 bug');
console.log('  → 与 verify_sim.js 的结论一致，说明那不是 DOM 桩的假象。');
console.log(B + '\n');
