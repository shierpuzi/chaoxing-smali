/**
 * 验证「选项点击机制」是否就是选择题/多选题点不动的原因。
 *
 * 源码事实：
 *   L1607 注释：「学习通按钮常无 inline onclick, 单一 .click() 点不动」
 *   → 为此写了 ksnRobustClick()：touchstart/touchend/mousedown/mouseup/click + 父级兜底
 *   但它只用在提交/签到；**选项仍是裸 .click()**：
 *       L1007 grp.spans[c].click()
 *       L1028 grp.spans[bi].click()
 *       L1144 opts[k].click()
 *
 * 本测试用真实考试页的选项 DOM，分别按三种典型绑定方式模拟页面的处理器，
 * 看裸 .click() 和 ksnRobustClick() 各自能不能触发选中：
 *   绑定 A：addEventListener('click')          ← 桌面式
 *   绑定 B：addEventListener('touchend')        ← 移动端 H5 常见
 *   绑定 C：onclick 属性                        ← 老式
 *
 * 用法: node tests/real_click_binding.js
 */
'use strict';
const fs = require('fs');
const path = require('path');
const { execFileSync } = require('child_process');

const ROOT = path.resolve(__dirname, '..');
const REAL = path.join(ROOT, 'work', 'exam_capture', 'real');
const CHROME = 'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe';

const PROBE = `
(function(){
  var doc = window.document;
  var res = {};

  function ksnRobustClick(el){
    if(!el) return;
    try{
      var rc=el.getBoundingClientRect(); var cx=rc.left+rc.width/2, cy=rc.top+rc.height/2;
      var mo={bubbles:true,cancelable:true,view:window,button:0,clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
      try{ el.dispatchEvent(new TouchEvent('touchstart', Object.assign({bubbles:true,cancelable:true,touches:[],targetTouches:[],changedTouches:[]},mo)));
           el.dispatchEvent(new TouchEvent('touchend',   Object.assign({bubbles:true,cancelable:true,changedTouches:[]},mo))); }catch(e){}
      el.dispatchEvent(new MouseEvent('mousedown',mo)); el.dispatchEvent(new MouseEvent('mouseup',mo)); el.dispatchEvent(new MouseEvent('click',mo));
    }catch(e){}
    try{ el.click(); }catch(e){}
    if(el.parentElement){ try{ el.parentElement.click(); }catch(e){} }
  }

  function fresh(n){
    // 重建干净的选项列表：克隆原始 4 个选项
    var orig = Array.prototype.slice.call(doc.querySelectorAll('.answerList'));
    orig.forEach(function(o){ o.parentNode.removeChild(o); });
    var host = doc.querySelector('.pad30') || doc.body;
    var made = [];
    for(var i=0;i<Math.min(n,4);i++){
      var d = doc.createElement('div');
      d.className = 'mulChoice answerList radioList';
      d.setAttribute('name', 'ABCD'.charAt(i));
      d.innerHTML = '<span class="No">' + 'ABCD'.charAt(i) + '</span><div class="answerInfo"><cc><p>opt' + i + '</p></cc></div>';
      host.appendChild(d);
      made.push(d);
    }
    return made;
  }

  // ---- 绑定 A：click ----
  var els = fresh(4);
  els.forEach(function(e){ e.addEventListener('click', function(){ e.classList.add('SEL'); }); });
  els[0].click();
  res.bind_click = { bare: els[0].classList.contains('SEL') };
  els = fresh(4);
  els.forEach(function(e){ e.addEventListener('click', function(){ e.classList.add('SEL'); }); });
  ksnRobustClick(els[0]);
  res.bind_click.robust = els[0].classList.contains('SEL');

  // ---- 绑定 B：touchend（移动端） ----
  els = fresh(4);
  els.forEach(function(e){ e.addEventListener('touchend', function(){ e.classList.add('SEL'); }); });
  els[0].click();
  res.bind_touchend = { bare: els[0].classList.contains('SEL') };
  els = fresh(4);
  els.forEach(function(e){ e.addEventListener('touchend', function(){ e.classList.add('SEL'); }); });
  ksnRobustClick(els[0]);
  res.bind_touchend.robust = els[0].classList.contains('SEL');

  // ---- 绑定 C：ontouchstart ----
  els = fresh(4);
  els.forEach(function(e){ e.ontouchstart = function(){ e.classList.add('SEL'); }; });
  els[0].click();
  res.bind_ontouchstart = { bare: els[0].classList.contains('SEL') };
  els = fresh(4);
  els.forEach(function(e){ e.ontouchstart = function(){ e.classList.add('SEL'); }; });
  ksnRobustClick(els[0]);
  res.bind_ontouchstart.robust = els[0].classList.contains('SEL');

  // ---- 绑定 D：pointerdown/pointerup（现代 H5 常见） ----
  els = fresh(4);
  els.forEach(function(e){
    e.addEventListener('pointerdown', function(){ e.classList.add('SEL'); });
  });
  els[0].click();
  res.bind_pointerdown = { bare: els[0].classList.contains('SEL') };
  els = fresh(4);
  els.forEach(function(e){
    e.addEventListener('pointerdown', function(){ e.classList.add('SEL'); });
  });
  ksnRobustClick(els[0]);
  res.bind_pointerdown.robust = els[0].classList.contains('SEL');

  // ---- 绑定 E：mousedown+mouseup 配对才生效 ----
  els = fresh(4);
  els.forEach(function(e){
    var dn=false;
    e.addEventListener('mousedown', function(){ dn=true; });
    e.addEventListener('mouseup', function(){ if(dn){ e.classList.add('SEL'); } });
  });
  els[0].click();
  res.bind_mousedown_up = { bare: els[0].classList.contains('SEL') };
  els = fresh(4);
  els.forEach(function(e){
    var dn=false;
    e.addEventListener('mousedown', function(){ dn=true; });
    e.addEventListener('mouseup', function(){ if(dn){ e.classList.add('SEL'); } });
  });
  ksnRobustClick(els[0]);
  res.bind_mousedown_up.robust = els[0].classList.contains('SEL');

  return JSON.stringify(res);
})()
`;

function main() {
  const f = fs.readdirSync(REAL).filter(x => x.includes('多选')).sort()[0];
  const html = fs.readFileSync(path.join(REAL, f), 'utf8');
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_binding.html');
  fs.writeFileSync(tmp, html.replace('</body>',
    '<script>try{document.title="PROBE::"+encodeURIComponent(eval(' + JSON.stringify(PROBE) +
    '));}catch(e){document.title="PROBE::"+encodeURIComponent(JSON.stringify({err:String(e).slice(0,200)}));}</script></body>'), 'utf8');
  const out = execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--no-sandbox',
    '--virtual-time-budget=3000', '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/')],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });
  const m = out.match(/PROBE::([^<]+)</);
  if (!m) { console.log('无结果'); return; }
  const r = JSON.parse(decodeURIComponent(m[1].replace(/[\u0000-\u001f]/g, '')));
  console.log('样本: ' + f + '\n');
  console.log('页面绑定方式            裸 .click()    ksnRobustClick()');
  console.log('-'.repeat(58));
  const keys = Object.keys(r).filter(k => k.startsWith('bind_'));
  for (const k of keys) {
    const label = k.replace('bind_', '');
    const a = r[k].bare ? '✔ 生效' : '✘ 不生效';
    const b = r[k].robust ? '✔ 生效' : '✘ 不生效';
    console.log(label.padEnd(24) + a.padEnd(14) + b);
  }
  console.log();
  const fails = keys.filter(k => !r[k].bare && r[k].robust).map(k => k.replace('bind_', ''));
  const bothFail = keys.filter(k => !r[k].bare && !r[k].robust).map(k => k.replace('bind_', ''));
  if (fails.length) {
    console.log('==> 裸 .click() 在这些绑定下点不动，ksnRobustClick 能救: ' + fails.join(', '));
  }
  if (bothFail.length) {
    console.log('==> 两种点法都不行（需要 PointerEvent）: ' + bothFail.join(', '));
  }
  if (!fails.length && !bothFail.length) {
    console.log('==> 所有测过的绑定下裸 .click() 都能触发');
  }
}
main();
