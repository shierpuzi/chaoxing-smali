/**
 * 在**真实考试页 HTML** 上跑完整 __ksnAutoFill，并记录真实点击。
 *
 * 修了两个上一版的自测 bug：
 *   1. 之前挂 Element.prototype.click —— click() 实际定义在 HTMLElement 上，
 *      挂钩不生效，导致「点 0 次」是测量错误（假阴性）。
 *   2. 只报返回值，看不到内部走了哪个分支 → 这里把分支探针也带出来。
 *
 * 用法: node tests/real_click_probe.js [答案...]
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const REAL = path.join(ROOT, 'work', 'exam_capture', 'real');
const APPJS = path.join(ROOT, 'KSNStudy', 'src', 'assets', 'app.js');
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';

function sliceRaw(src, startRe) {
  const m = new RegExp(startRe, 'g').exec(src);
  if (!m) throw new Error('not found: ' + startRe);
  let i = src.indexOf('{', m.index + m[0].length - 1);
  let depth = 0;
  for (let j = i; j < src.length; j++) {
    if (src[j] === '{') depth++;
    else if (src[j] === '}') { depth--; if (depth === 0) return src.slice(m.index, j + 1); }
  }
  throw new Error('unbalanced: ' + startRe);
}
function sliceVar(src, name) {
  const m = new RegExp('\\n\\s*var\\s+' + name + '\\s*=', 'g').exec(src);
  if (!m) throw new Error('no var ' + name);
  let i = src.indexOf('[', m.index);
  let depth = 0;
  for (let j = i; j < src.length; j++) {
    if (src[j] === '[') depth++;
    else if (src[j] === ']') { depth--; if (depth === 0) return src.slice(m.index, j + 1) + '.join(",");'; }
  }
  throw new Error('unbalanced var ' + name);
}

function buildProbe(answerValue) {
  const src = fs.readFileSync(APPJS, 'utf8');
  const parts = [
    sliceVar(src, 'QBOX_SEL'),
    sliceRaw(src, '\\n\\s*function\\s+qtype\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionElsByStructure\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionEls\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionLetter\\s*\\('),
    sliceRaw(src, '\\n\\s*function\\s+qOptionText\\s*\\('),
    sliceRaw(src, '\\n\\s*window\\.__ksnAutoFill\\s*=\\s*function\\s*\\('),
  ];
  const stub = `
    var ksnLastAnswerValid=false;
    function setMsg(){}
    function setNativeValue(el,v){ if(el){ el.value=v; } }
    function _lettersOf(a){ var v=''+(a&&a.value||''); var o=[]; v=v.toUpperCase();
      for(var i=0;i<v.length;i++){ if(v[i]>='A'&&v[i]<='H'&&o.indexOf(v[i])<0) o.push(v[i]); } return o; }
    function _boolOf(a){ var v=''+(a==null?'':a).trim();
      if(/^(对|正确|是|√|✓|true|t)$/i.test(v)) return true;
      if(/^(错|错误|否|×|✗|✘|false|f)$/i.test(v)) return false; return null; }
  `;
  return `
(function(){
  var document = window.document;
  var clicked=[];
  // click() 在 HTMLElement.prototype 上
  var proto = HTMLElement.prototype;
  var orig = proto.click;
  proto.click = function(){
    clicked.push({ cls: this.className||'', tag: this.tagName,
                   text: (this.textContent||'').replace(/\\s+/g,' ').trim().slice(0,30) });
    if (orig) { try { orig.call(this); } catch(e){} }
  };
  ${stub}
  ${parts.join('\n')}
  var diag={};
  var am=document.querySelector('.answerMain');
  diag.hasAnswerMain = !!am;
  diag.qOptionEls = am ? qOptionEls(am).length : -1;
  diag.letters = am ? qOptionEls(am).map(function(e){ try{return qOptionLetter(e);}catch(x){return 'ERR';} }) : [];
  var n = window.__ksnAutoFill([{ qid:'0', value: ${JSON.stringify(answerValue)} }]);
  proto.click = orig;
  return JSON.stringify({ n: (typeof n==='number'? n : String(n)), clicked: clicked, diag: diag });
})()
`;
}

function runOne(htmlFile, answer) {
  const html = fs.readFileSync(htmlFile, 'utf8');
  const script = buildProbe(answer);
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_click_probe.html');
  const injected = html.replace('</body>',
    '<script>window.__R=' + JSON.stringify(script) + ';' +
    'try{var r=eval(window.__R);document.title="PROBE::"+encodeURIComponent(r);}' +
    'catch(e){document.title="PROBE::"+encodeURIComponent(JSON.stringify({err:String(e).slice(0,300)}));}</script></body>');
  fs.writeFileSync(tmp, injected, 'utf8');
  const out = execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--no-sandbox',
    '--virtual-time-budget=3000', '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/')],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });
  const m = out.match(/PROBE::([^<]+)</);
  if (!m) return { err: 'no probe result' };
  try { return JSON.parse(decodeURIComponent(m[1].replace(/[\u0000-\u001f]/g, ''))); }
  catch (e) { return { err: 'parse: ' + e.message.slice(0, 90) }; }
}

function main() {
  if (!fs.existsSync(CHROME)) { console.log('找不到 Chrome'); return 0; }
  const files = fs.readdirSync(REAL).filter(f => f.endsWith('.html')).sort();
  const answers = process.argv.slice(2).length ? process.argv.slice(2) : ['A'];
  let bad = 0;
  for (const f of files) {
    const isChoice = !/填空|简答/.test(f);
    for (const ans of answers) {
      const r = runOne(path.join(REAL, f), ans);
      console.log('=== ' + f + '  答案="' + ans + '" ===');
      if (r.err) { console.log('   ERROR: ' + r.err); bad++; continue; }
      console.log('   .answerMain=' + r.diag.hasAnswerMain +
        '  qOptionEls=' + r.diag.qOptionEls +
        '  letters=[' + (r.diag.letters || []).join(',') + ']');
      console.log('   __ksnAutoFill 返回=' + r.n + '   实际点击=' + r.clicked.length);
      r.clicked.forEach(c => console.log('     click ' + JSON.stringify(c.cls) + ' -> "' + c.text + '"'));
      if (isChoice && r.clicked.length === 0) { console.log('   !! 选择题但一次都没点'); bad++; }
    }
    console.log();
  }
  console.log('='.repeat(55));
  console.log(bad === 0 ? '所有选择题样本都点到了' : bad + ' 处仍点不动');
  return bad ? 1 : 0;
}

process.exit(main());
