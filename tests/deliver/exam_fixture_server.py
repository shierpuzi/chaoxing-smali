#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""学习通考试页本地复现器（v4 · 结构待实测）。

═══════════════════════════════════════════════════════════════════
⚠ 先读：这份页面的结构目前**没有可靠依据**
═══════════════════════════════════════════════════════════════════

之前 v3 把「电脑网页版 userscript 的选择器」当成了考试页的高置信依据，
这是错的。用户指出：**电脑网页版 ≠ 手机 App 的 WebView 渲染**。
两者可能来自不同的前端工程 / 不同版本，class 名不一定通用。

所以现在把依据重新分级，只有下面这三类是**能站住的**：

**证据 A（硬证据）：真机 uiautomator 控件树**
   `_skill/chaoxing-exam/testdata/*.xml`，直接观测到的**文字与顺序**：
       标记 / 单选题 （共20题，60.0分） / 4. / （3.0分） / 题干正文
       A / 选项正文 / B / 选项正文 / C / … / 上一题 / 下一题
   → 能确定：「标记 + 题型表头 + 分值」与题干**同屏相邻**，
     这就是题干被污染的来源。**这一条可以放心依赖。**
   → 不能确定：这些东西挂在哪个 class 上。

**证据 B（旁证，仅说明「可能长这样」）：**
   · 真机作业页实测 DOM（ORIGINAL-BUGS.md 附录）：
     DIV.wid750.singleQuesId > FORM#submitTest > DIV.pad30 >
     DIV.Answer.workTextWrap > SPAN.choose.check
     注意这是**作业页**，不是考试页。
   · KSN 原作者在某个版本上用过的选择器集合（QBOX_SEL）。
   → 只能说明「学习通这一族页面用过这些名字」，**不能**证明当前考试页就是。

**证据 C（不可信，已降级）：** 电脑网页版脚本的
   `.questionLi / .answerBg / .answer_p / .check_answer / span[data=true]`
   —— 保留仅作参考，**不作为本复现器的设计依据**。

═══════════════════════════════════════════════════════════════════
结论：本复现器现在只能测「逻辑」，不能测「真机选择器」
═══════════════════════════════════════════════════════════════════

因此 v4 的策略改为：

  1. 页面同时铺 **多套候选结构**，每套用不同命名方案包成独立的 section。
     KSN 的选择器只要命中任意一套，就能验证「命中之后逻辑对不对」。
  2. 顶部显式标出每套结构的来源与置信度。
  3. 页面上放一行**自检结果**：哪些选择器命中了、命中几个 ——
     这样一眼就能看出当前 app.js 的选择器集合能不能吃下这种结构。
  4. 真正的修复依据必须来自 **手机端实测 DOM**（另一个任务在做）。
     拿到之后，用真实结构替换本文件的 `SECTIONS`，并把本段说明改成实测。

换句话说：**这套页面能回答「逻辑对不对」，不能回答「选择器对不对」。**
后者只能靠手机端抓 DOM。

═══════════════════════════════════════════════════════════════════
怎么让学习通客户端自己进入这个页面
═══════════════════════════════════════════════════════════════════

考试页只在 `WebAppCommonViewer` 里跑（KSN 的 ON_EXAM_URL 才命中）。
直接 `am start` 起不来 —— 已核对 AndroidManifest：
`WebAppViewerActivity` / `WebAppCommonViewer` 都是 `exported=false`。

**做法：改 hosts，让考试页的 host 解析到本机**

    adb root
    adb shell 'mount -o rw,remount /system'
    adb shell 'echo "10.0.2.2 mooc1-api.chaoxing.com" >> /system/etc/hosts'

    10.0.2.2 = QEMU 里的宿主机（root 模拟器用这个）
    真机同 Wi-Fi 时填电脑的局域网 IP

然后在学习通里正常点进任何考试。本服务对任何路径都返回同一张卷。

⚠️ 用完删掉 hosts 那行，否则真考试也打不开。

═══════════════════════════════════════════════════════════════════
用法
═══════════════════════════════════════════════════════════════════

    python exam_fixture_server.py 8765
    # 设备侧连通性验证：
    adb shell 'echo -e "GET /x HTTP/1.0\\r\\n\\r\\n" | toybox nc 10.0.2.2 8765 | head -c 200'
    # 看 KSN：
    adb logcat -b all -s KSN
"""
import json
import os
import sys
import http.server
import socketserver

PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
HERE = os.path.dirname(os.path.abspath(__file__))
QUESTIONS = json.load(open(os.path.join(HERE, 'exam_fixture_questions.json'),
                          encoding='utf-8'))

ANSWER_KEY = {'1': 'B', '2': 'B', '3': 'C', '4': 'A', '5': 'B',
              '6': 'D', '7': 'ABCD', '8': 'BD', '9': 'AB', '10': 'ACD'}

# 三套候选结构。每套用不同命名方案，用来验证「app.js 的选择器集合够不够宽」。
# 注意：三套都**不是**从手机考试页实测来的，见文件头说明。
SECTIONS = [
    dict(
        key='A',
        name='作业页实测命名（ORIGINAL-BUGS 附录：.singleQuesId/.wid750/.Answer/.choose.check）',
        conf='中（作业页实测，非考试页）',
        box_cls='wid750 singleQuesId',
        opt_cls='choose check',
        use_orichoice=False,
        use_answer_p=False,
        answer_wrap_cls='Answer workTextWrap',
        type_attrs='outer',
    ),
    dict(
        key='B',
        name='KSN 原作者选择器（.TiMu/.mark_item）',
        conf='低（某版本试出来的）',
        box_cls='TiMu mark_item',
        opt_cls='choose',
        use_orichoice=True,
        use_answer_p=False,
        answer_wrap_cls='Answer',
        type_attrs='outer',
    ),
    dict(
        key='C',
        name='电脑网页版命名（.questionLi/.answerBg/.answer_p）—— 不可信，仅对照',
        conf='低（电脑网页版，手机端未必相同）',
        box_cls='questionLi',
        opt_cls='answerBg',
        use_orichoice=False,
        use_answer_p=True,
        answer_wrap_cls='answerList',
        type_attrs='inner_h3',
    ),
]


def render_question(sec, q, total):
    """按某套候选命名渲染一道题。

    无论哪套，都把「标记 / 题型表头 / 分值」放在**容器内部** ——
    这是证据 A 能确认的事实（它们与题干同屏相邻）。
    区别只在挂法和 class 名。
    """
    hdr = '%s （共%d题，%.1f分）' % (q['type'], total, 100.0 / total)

    opts = []
    for L, T in q['opts']:
        attrs = ''
        if sec['use_orichoice']:
            attrs = ' orichoice="%s"' % L
        if sec['use_answer_p']:
            # 字母在正文前缀里（电脑版的形状）
            inner = '<span class="answer_p">%s. %s</span>' % (L, T)
        else:
            # 字母与正文分开（作业页的形状）
            inner = '<span class="%s"%s>%s</span> <span class="opt-text">%s</span>' % (
                sec['opt_cls'], attrs, L, T)
        opts.append('<div class="%s">%s</div>' % (sec['opt_cls'], inner))

    color_shallow = '<span class="colorShallow">【%s题】</span>' % q['type']
    stem_body = '%s<span class="qnum">%s.</span> %s' % (color_shallow, q['num'], q['stem'])

    if sec['type_attrs'] == 'inner_h3':
        head_html = ('<div class="header-row"><span class="mark-btn">标记</span></div>'
                     '<div class="score-row">（5.0分）</div>'
                     '<h3>%s</h3>' % stem_body)
    else:
        head_html = ('<div class="header-row">'
                     '<span class="mark-btn">标记</span>'
                     '<span class="type-label">%s</span></div>'
                     '<div class="score-row">（5.0分）</div>'
                     '<div class="stem">%s</div>' % (hdr, stem_body))

    return '''
    <div class="%(box)s" data-sec="%(key)s" data-qnum="%(num)s">
      %(head)s
      <div class="%(wrap)s">
        %(opts)s
      </div>
    </div>
    ''' % dict(box=sec['box_cls'], key=sec['key'], num=q['num'],
               head=head_html, wrap=sec['answer_wrap_cls'],
               opts='\n'.join(opts))


def render_page():
    total = len(QUESTIONS)
    blocks = []
    for sec in SECTIONS:
        body = '\n'.join(render_question(sec, q, total) for q in QUESTIONS)
        blocks.append('''
<section class="SEC">
  <h2>结构 %s · %s</h2>
  <p class="conf">置信度：%s</p>
  %s
</section>''' % (sec['key'], sec['name'], sec['conf'], body))

    key_rows = '\n'.join(
        '<tr><td>%s</td><td>%s</td><td>%s</td></tr>'
        % (q['num'], ANSWER_KEY.get(q['num'], ''), q['type'])
        for q in QUESTIONS)

    tpl = '''<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>考试</title>
<style>
  body{margin:0;padding:12px;font:16px/1.6 -apple-system,"PingFang SC",sans-serif;
       background:#f5f5f5;color:#222;}
  h2{font-size:15px;margin:22px 0 4px;color:#1e88e5;}
  .conf{font-size:12px;color:#999;margin:0 0 8px;}
  .SEC{border-top:2px dashed #ccc;padding-top:6px;}
  .wid750,.singleQuesId,.TiMu,.mark_item,.questionLi{
      background:#fff;border-radius:8px;padding:14px;margin-bottom:12px;}
  .header-row{display:flex;justify-content:space-between;font-size:13px;color:#888;}
  .score-row{font-size:13px;color:#aaa;margin:4px 0 8px;}
  .stem,h3{margin:8px 0 14px;font-size:16px;font-weight:500;}
  .colorShallow{color:#1e88e5;font-weight:400;font-size:14px;}
  .choose,.answerBg,.answer_p{display:inline-block;}
  .choose,.answerBg{padding:8px 10px;margin:4px 6px 4px 0;background:#fafafa;
      border:1px solid #eee;border-radius:6px;}
  /* 选中态：作业页用 selected/checked，电脑版用 .check_answer。
     这里两种都挂，让 _isChecked 两条路都能命中。 */
  .selected,.checked,.check_answer,.check_answer_dx{background:#e3f2fd;border-color:#90caf9;}
  .keyinfo{background:#fff;border-radius:8px;padding:12px;margin-bottom:12px;
           font-size:13px;color:#666;}
  .keyinfo table{width:100%;border-collapse:collapse;}
  .keyinfo td{padding:4px 6px;border-bottom:1px solid #f0f0f0;}
  #selfcheck{background:#fffde7;border:1px solid #ffe082;border-radius:8px;
             padding:10px;margin-bottom:12px;font:12px/1.7 monospace;white-space:pre-wrap;}
  .bar{position:fixed;bottom:0;left:0;right:0;display:flex;background:#fff;
       border-top:1px solid #e0e0e0;padding:8px;}
  .bar button{flex:1;margin:0 6px;padding:12px;border:none;border-radius:6px;
              background:#1e88e5;color:#fff;font-size:16px;}
  .pad{height:70px;}
</style>
</head>
<body>

<div class="keyinfo">
  <b>本地复现页 v4 · 结构待实测</b><br>
  这三套结构**都不是**手机考试页实测来的。电脑网页版 ≠ 手机 WebView。<br>
  本页能测「命中之后逻辑对不对」，不能测「选择器对不对」。<br>
  <table>
    <tr><th>题号</th><th>正确</th><th>题型</th></tr>
    __KEYROWS__
  </table>
</div>

<div id="selfcheck">自检中…</div>

__BODY__

<div class="pad"></div>
<div class="bar">
  <button id="preQuestion" onclick="prevQ()">上一题</button>
  <button id="nextQuestion" onclick="nextQ()">下一题</button>
</div>

<script>
// 选中态：真机考试页用 .check_answer（多选 .check_answer_dx），
// 作业页用 aria-checked。这里都挂上，并用 toggle 语义（比真机更严格）。
document.querySelectorAll('.choose,.answerBg').forEach(function(el){
  el.addEventListener('click', function(ev){
    ev.stopPropagation();
    var box = el.closest('[data-sec]');
    if(!box) return;
    var multi = /多选/.test(box.textContent||'');
    if(!multi){
      box.querySelectorAll('.choose,.answerBg').forEach(function(o){
        o.classList.remove('selected','checked','check_answer','check_answer_dx');
        o.setAttribute('aria-checked','false');
      });
    }
    var on = !el.classList.contains('check_answer');
    el.classList.toggle('check_answer', on);
    el.classList.toggle('selected', on);
    el.setAttribute('aria-checked', on ? 'true' : 'false');
  });
});

// 自检：把 app.js 会用到的选择器在这张页面上各命中几个，直接显示出来。
// 这样不用连 logcat 也能一眼看出「当前选择器集合吃不吃得下这种结构」。
(function(){
  var sels = [
    '.questionLi','.TiMu','.singleQuesId','.wid750','.question-item','.exam-question',
    'span[orichoice]','.answerBg','.Answer span.choose','span.check','span.choose'
  ];
  var lines = [];
  sels.forEach(function(s){
    var n = document.querySelectorAll(s).length;
    lines.push((n? '  OK  ' : '  --  ') + s + ' = ' + n);
  });
  document.getElementById('selfcheck').textContent =
    'app.js 选择器在本页的命中数（-- 表示 0）：\n' + lines.join('\n');
})();

var cur = 0;
function allQ(){ return document.querySelectorAll('[data-sec] [data-qnum]'); }
function scrollToQ(i){ var a=allQ(); if(i<0||i>=a.length) return; a[i].scrollIntoView({behavior:'smooth',block:'start'}); }
function nextQ(){ cur=Math.min(cur+1, allQ().length-1); scrollToQ(cur); }
function prevQ(){ cur=Math.max(cur-1, 0); scrollToQ(cur); }
window.getTheNextQuestion = function(){ nextQ(); };

window.examConfig = { endTime: Date.now() + 3600*1000, snapshot:{}, webLifecycle:{} };
window.examEndTime = Date.now() + 3600*1000;

console.log('[FIXTURE v4] 三套结构 · 每套 10 题');
</script>
</body>
</html>'''
    return (tpl.replace('__KEYROWS__', key_rows)
               .replace('__BODY__', '\n'.join(blocks)))


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        html = render_page().encode('utf-8')
        self.send_response(200)
        self.send_header('Content-Type', 'text/html; charset=utf-8')
        self.send_header('Content-Length', str(len(html)))
        self.send_header('Cache-Control', 'no-store')
        self.end_headers()
        self.wfile.write(html)

    def log_message(self, fmt, *args):
        sys.stderr.write('[FIXTURE] %s\n' % (self.path[:110],))


def main():
    # Windows 控制台默认 GBK，打不出 ⚠ 这类字符，直接崩在 print 上。
    # 这里强制 stdout 用 UTF-8，别再依赖环境变量。
    try:
        sys.stdout.reconfigure(encoding='utf-8', errors='replace')
        sys.stderr.reconfigure(encoding='utf-8', errors='replace')
    except Exception:
        pass

    socketserver.TCPServer.allow_reuse_address = True
    with socketserver.ThreadingTCPServer(('0.0.0.0', PORT), Handler) as httpd:
        print('=' * 68)
        print('学习通考试页复现器 v4（结构待实测 · 三套候选命名并存）')
        print('  每题数：%d   三套结构共 %d 个题目块' % (len(QUESTIONS), len(QUESTIONS)*len(SECTIONS)))
        print('  监听 0.0.0.0:%d（任何路径都返回这张卷）' % PORT)
        print()
        print('  [!] 本页不能验证「选择器对不对」，只能验证「命中之后逻辑对不对」')
        print('      真实依据要等手机端 DOM 实测（见 work/REAL_DOM.md）')
        print()
        print('  让客户端自己进来（root 设备）：')
        print("    adb root && adb shell 'mount -o rw,remount /system'")
        print("    adb shell 'echo \"10.0.2.2 mooc1-api.chaoxing.com\" >> /system/etc/hosts'")
        print()
        print('  logcat：adb logcat -b all -s KSN')
        print('=' * 68)
        try:
            httpd.serve_forever()
        except KeyboardInterrupt:
            print('\n已停止')


if __name__ == '__main__':
    main()
