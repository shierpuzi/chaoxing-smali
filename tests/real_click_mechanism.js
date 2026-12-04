/**
 * 验证：选项是否该用「健壮点击」而不是裸 .click()。
 *
 * 背景（源码事实）：
 *   L1607 注释自己写着「学习通按钮常无 inline onclick, 单一 .click() 点不动」，
 *   并为此写了 ksnRobustClick(el)=touchstart/touchend/mousedown/mouseup/click + 父级兜底。
 *   但这个函数只用在**提交/签到**上；
 *   **选项**仍然是裸 .click()：
 *       L1007  grp.spans[c].click()
 *       L1028  grp.spans[bi].click()
 *       L1144  opts[k].click()
 *
 * 本测试用真实考试页 HTML，把选项绑定成「只认真实事件序列」的典型 SPA 写法，
 * 对比裸 .click() 与 ksnRobustClick() 谁能把选中态打上。
 *
 * 用法: node tests/real_click_mechanism.js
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
  var log = [];

  // 把每个选项擦干净，确保初始都未选中
  var opts = Array.prototype.slice.call(doc.querySelectorAll('.answerList'));
  opts.forEach(function(o){ o.classList.remove('check_answer','check_answer_dx','selected','cur'); });

  // 模拟学习通 SPA 的两种绑定方式：
  //   A) 只监听 click（现代 addEventListener）
  //   B) 只监听 touchstart/touchend（移动端常见）
  opts.forEach(function(o, i){
    o.addEventListener('click', function(){ o.classList.add('click_fired'); });
    o.addEventListener('touchstart', function(){ o.classList.add('touch_fired'); });
    o.addEventListener('touchend', function(){ o.classList.add('touchend_fired'); });
  });

  function ksnRobustClick(el){
    if(!el) return;
    try{
      var rc=el.getBoundingClientRect(); var cx=rc.left+rc.width/2, cy=rc.top+rc.height/2;
      var mo={bubbles:true,cancelable:true,view:window,button:0,clientX:cx,clientY:cy,screenX:cx,screenY:cy,pageX:cx,pageY:cy};
      try{ el.dispatchEvent(new TouchEvent('touchstart', Object.assign({bubbles:true,cancelable:true,touches:[],targetTouches:[],changedTouches:[]},mo)));
           el.dispatchEvent(new TouchEvent('touchend',   Object.assign({bubbles:true,cancelable:true,changedTouches:[]},mo))); }catch(e){ log.push('TouchEvent err: '+e.message); }
      el.dispatchEvent(new MouseEvent('mousedown',mo)); el.dispatchEvent(new MouseEvent('mouseup',mo)); el.dispatchEvent(new MouseEvent('click',mo));
    }catch(e){ log.push('robust err: '+e.message); }
    try{ el.click(); }catch(e){}
    if(el.parentElement){ try{ el.parentElement.click(); }catch(e){} }
  }

  // 1) 裸 .click()
  opts[0].click();
  var bare = {
    click_fired: opts[0].classList.contains('click_fired'),
    touch_fired: opts[0].classList.contains('touch_fired')
  };
  opts.forEach(function(o){ o.classList.remove('click_fired','touch_fired','touchend_fired'); });

  // 2) ksnRobustClick()
  ksnRobustClick(opts[1]);
  var robust = {
    click_fired: opts[1].classList.contains('click_fired'),
    touch_fired: opts[1].classList.contains('touch_fired'),
    touchend_fired: opts[1].classList.contains('touchend_fired')
  };

  return JSON.stringify({
    n_options: opts.length,
    bare_click: bare,
    robust_click: robust,
    log: log
  });
})()
`;

function run(htmlFile) {
  const html = fs.readFileSync(htmlFile, 'utf8');
  const tmp = path.join(ROOT, 'work', 'exam_capture', '_mech.html');
  fs.writeFileSync(tmp, html.replace('</body>',
    '<script>document.title="PROBE::"+encodeURIComponent(' + JSON.stringify(PROBE) +
    ');</script></body>'), 'utf8');
  // 上面的写法需要真的执行：用 eval 包一层
  fs.writeFileSync(tmp, html.replace('</body>',
    '<script>try{document.title="PROBE::"+encodeURIComponent(eval(' + JSON.stringify(PROBE) +
    '));}catch(e){document.title="PROBE::"+encodeURIComponent(JSON.stringify({err:String(e)}));}</script></body>'), 'utf8');
  const out = execFileSync(CHROME, ['--headless=new', '--disable-gpu', '--no-sandbox',
    '--virtual-time-budget=3000', '--dump-dom', 'file:///' + tmp.replace(/\\/g, '/')],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 60000 });
  const m = out.match(/PROBE::([^<]+)</);
  if (!m) return { err: 'no result' };
  try { return JSON.parse(decodeURIComponent(m[1].replace(/[\u0000-\u001f]/g, ''))); }
  catch (e) { return { err: e.message.slice(0, 80) }; }
}

function main() {
  const f = fs.readdirSync(REAL).filter(x => x.includes('多选')).sort()[0];
  const r = run(path.join(REAL, f));
  console.log('文件: ' + f);
  console.log(JSON.stringify(r, null, 2));
  if (!r.err) {
    console.log();
    console.log('裸 .click()      触发 click 监听: ' + r.bare_click.click_fired);
    console.log('ksnRobustClick() 触发 click 监听: ' + r.robust_click.click_fired +
                ' / touchstart: ' + r.robust_click.touch_fired);
  }
}
main();
