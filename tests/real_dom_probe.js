/**
 * 用**真实考试页 HTML** 验证当前 app.js 里的选项识别/点击逻辑。
 *
 * 为什么要这个：选择题/多选题在真机上不能自动选，而 app.js 已经有「按结构反推」
 * 的新版实现（qOptionElsByStructure）。光看代码猜没用 —— 这里把真实 HTML
 * 丢进 headless Chrome（真实 DOM 引擎），把 app.js 里**原封不动**的函数切出来跑，
 * 看它到底命中什么、点得动点不动。
 *
 * 用法: node tests/real_dom_probe.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const REAL = path.join(ROOT, 'work', 'exam_capture', 'real');
const APPJS = path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js');
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';

// ---------- 1) 从 app.js 里切出要测的函数（原封不动，不重写） ----------
function sliceFn(src, name) {
  const sig = new RegExp('\\n\\s*function\\s+' + name + '\\s*\\(', 'g');
  const m = sig.exec(src);
  if (!m) throw new Error('找不到函数 ' + name);
  let i = src.indexOf('{', m.index + m[0].length - 1);
  let depth = 0;
  for (let j = i; j < src.length; j++) {
    if (src[j] === '{') depth++;
    else if (src[j] === '}') {
      depth--;
      if (depth === 0) return src.slice(m.index, j + 1);
    }
  }
  throw new Error('函数 ' + name + ' 括号不闭合');
}

function buildProbe(html) {
  const src = fs.readFileSync(APPJS, 'utf8');
  const parts = [
    sliceFn(src, 'qOptionElsByStructure'),
    sliceFn(src, 'qOptionEls'),
    sliceFn(src, 'qOptionLetter'),
    sliceFn(src, 'qOptionText'),
  ];
  return `
(function(){
  var document = window.document;
  ${parts.join('\n')}
  var box = document.querySelector('.answerMain') || document.body;
  var els = qOptionEls(box);
  var hit = els.map(function(el){
    var t = (el.textContent||'').replace(/\\s+/g,' ').trim();
    return {
      cls: el.className || '',
      letter: (function(){ try{ return qOptionLetter(el); }catch(e){ return 'ERR'; } })(),
      text: (function(){ try{ return (qOptionText(el)||'').replace(/\\s+/g,' ').trim(); }catch(e){ return 'ERR'; } })(),
      full: t.slice(0,60)
    };
  });
  return JSON.stringify({
    qbox: !!document.querySelector('.answerMain'),
    n: els.length,
    hit: hit
  });
})()
`;
}

// ---------- 2) 用 headless chrome 跑真实 HTML ----------
function runInChrome(htmlFile) {
  const html = fs.readFileSync(htmlFile, 'utf8');
  const script = buildProbe(html);
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_probe.html');
  // 把探针脚本直接拼进页面，结果编码后放进 title（避免 DOM 转义/截断干扰）
  const injected = html.replace('</body>',
    '<script>window.__R=' + JSON.stringify(script) + ';' +
    'var r=eval(window.__R);document.title="PROBE::"+encodeURIComponent(r);</script></body>');
  fs.writeFileSync(tmp, injected, 'utf8');

  const out = execFileSync(CHROME, [
    '--headless=new', '--disable-gpu', '--no-sandbox',
    '--virtual-time-budget=3000',
    '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/'),
  ], { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });

  const m = out.match(/PROBE::([^<]+)</);
  if (!m) throw new Error('没拿到探针结果');
  let s = m[1].trim();
  // 填空题样本是被 ksnDumpRealDom 截断在 3000 字的（HTML 不闭合），
  // 可能带控制字符 → 先剥掉再解析
  s = s.replace(/[\u0000-\u001f\u007f]/g, '');
  try {
    return JSON.parse(decodeURIComponent(s));
  } catch (e) {
    return { qbox: null, n: -1, hit: [], parseError: String(e.message).slice(0, 60) };
  }
}

// ---------- 3) 主流程 ----------
function main() {
  if (!fs.existsSync(CHROME)) {
    console.log('找不到 Chrome，跳过 DOM 级测试: ' + CHROME);
    return 0;
  }
  const files = fs.readdirSync(REAL).filter(f => f.endsWith('.html')).sort();
  if (!files.length) {
    console.log('先跑 python tools/dump_real_html.py 生成真实 HTML');
    return 1;
  }
  let bad = 0;
  for (const f of files) {
    const r = runInChrome(path.join(REAL, f));
    const isChoice = !/填空|简答/.test(f);
    let verdict = 'OK';
    if (!r.qbox) { verdict = '题目容器没命中'; bad++; }
    else if (isChoice && r.n < 2) { verdict = '选项数 < 2（点不动）'; bad++; }
    console.log('=== ' + f + ' ===');
    console.log('  .answerMain 命中: ' + r.qbox + '   qOptionEls 得到: ' + r.n);
    console.log('  判定: ' + verdict);
    r.hit.forEach((h, i) => {
      console.log('    [' + i + '] letter=' + JSON.stringify(h.letter) +
        '  cls=' + JSON.stringify(h.cls) +
        '  text=' + JSON.stringify((h.text || '').slice(0, 30)));
    });
    console.log();
  }
  console.log('='.repeat(55));
  console.log(bad === 0 ? '全部通过' : bad + ' 份有问题');
  return bad ? 1 : 0;
}

process.exit(main());
