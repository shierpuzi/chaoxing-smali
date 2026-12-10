#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""真实考试页抓取器 —— 用户打开页面后立刻跑，越快越好。

为什么单独写一个：
  考试页是有时效的，用户在等，不能现场调试脚本。这个脚本一次跑完：
    1) 立刻连续 dump 控件树（uiautomator），把结构留档
    2) 同时抓 KSN logcat
    3) 抓前台 Activity / URL 线索
    4) 抓 WebView 调试 socket 是否存在

uiautomator 的已知局限（real-dom 已证实）：
  它**看不到 HTML 的 class 名**，只能看到渲染后的原生节点。
  所以本脚本的价值是：
    · 确认题目/选项的**结构和坐标关系**（哪个是容器、字母和正文是否同一节点）
    · 确认题型/标记/分值**在 WebView 里还是原生工具栏里**
    · 确认页面上到底有几个可点选项、它们的可见性
  DOM 的 class 名要靠 WebView 调试（CDP）。本脚本会顺带探测 socket 在不在，
  在就直接提示可走 CDP。

用法：
    python tools/capture_exam.py            # 默认 12 次 × 2s
    python tools/capture_exam.py 20 1.5     # 次数 间隔
"""
import os
import re
import subprocess
import sys
import time

ADB = r'G:\Program Files\REA\arm64-root-emulator\platform-tools\adb.exe'
SERIAL = os.environ.get('KSN_SERIAL', '')   # 用 KSN_SERIAL 指定设备；留空=只连一台时自动选
PKG = 'com.chaoxing.mobile'
OUT = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))),
                   'work', 'exam_capture')


def adb(*args, **kw):
    cmd = [ADB] + (['-s', SERIAL] if SERIAL else []) + list(args)
    try:
        r = subprocess.run(cmd, capture_output=True, timeout=kw.get('timeout', 60))
        return r.stdout.decode('utf-8', 'replace'), r.stderr.decode('utf-8', 'replace')
    except subprocess.TimeoutExpired:
        return '', 'TIMEOUT'


def main():
    n = int(sys.argv[1]) if len(sys.argv) > 1 else 12
    gap = float(sys.argv[2]) if len(sys.argv) > 2 else 2.0
    os.makedirs(OUT, exist_ok=True)

    print('=' * 60)
    print('真实考试页抓取  serial=%s' % (SERIAL or '(默认设备)'))
    print('输出目录: %s' % OUT)
    print('=' * 60)

    # ---- 0) 环境速查 ----
    out, _ = adb('shell', 'dumpsys window | grep -E "mCurrentFocus|mFocusedApp"')
    print('\n[前台窗口]\n' + out.strip())

    out, _ = adb('shell', 'cat /proc/net/unix | grep -i webview')
    print('\n[WebView 调试 socket]')
    if out.strip():
        print(out.strip()[:1500])
        print('  >>> socket 在！可以用 CDP 拿真实 DOM（class 名）')
    else:
        print('  (无) —— 说明 setWebContentsDebuggingEnabled 没生效，只能靠 uiautomator')

    pid = ''
    out, _ = adb('shell', 'pidof ' + PKG)
    pid = out.strip()
    print('\n[pid] %s' % (pid or '(未运行)'))

    # ---- 1) 连续 dump ----
    print('\n[连续 dump 控件树 %d 次，间隔 %.1fs]' % (n, gap))
    dumps = []
    for i in range(n):
        ts = time.strftime('%H%M%S')
        # dump 到设备再 pull（直接 stdout 会被 uiautomator 的进度信息污染）
        adb('shell', 'uiautomator dump /sdcard/_cap_%s.xml >/dev/null 2>&1' % ts,
            timeout=40)
        raw, _ = adb('shell', 'cat /sdcard/_cap_%s.xml' % ts, timeout=40)
        if raw and '<hierarchy' in raw:
            p = os.path.join(OUT, 'dump_%s.xml' % ts)
            with open(p, 'w', encoding='utf-8') as f:
                f.write(raw)
            dumps.append((ts, raw))
            print('  %s  %d bytes' % (ts, len(raw)))
        else:
            print('  %s  空（页面可能没变化或切走了）' % ts)
        time.sleep(gap)

    # ---- 2) logcat ----
    raw, _ = adb('shell', 'logcat -b all -d -s KSN:V KSN-APP:V KSN-TIKU:V KSN-AGNES:V KSN-SIM:V',
                 timeout=60)
    with open(os.path.join(OUT, 'logcat.txt'), 'w', encoding='utf-8') as f:
        f.write(raw)
    print('\n[logcat] %d bytes → logcat.txt' % len(raw))

    # ---- 3) 结构分析 ----
    if dumps:
        ts, raw = dumps[-1]
        report = analyze(raw)
        p = os.path.join(OUT, 'ANALYSIS.txt')
        with open(p, 'w', encoding='utf-8') as f:
            f.write(report)
        print('\n' + '=' * 60)
        print(report)
        print('=' * 60)
        print('\n[+] 已写: %s' % p)


def analyze(xml):
    """从控件树里把题目/选项的结构关系找出来。

    关注三件事（都是 real-dom 提出的、决定选择器能不能命中的问题）：
      1) 选项的字母和正文是不是两个节点
      2) 承载选项的那个容器的 class 是什么
      3) 题型/标记/分值在 WebView 内还是外
    """
    lines = []
    nodes = re.findall(r'<node[^>]*/?>', xml)
    lines.append('节点总数: %d' % len(nodes))

    def attr(s, k):
        m = re.search(k + r'="([^"]*)"', s)
        return m.group(1) if m else ''

    # 字母节点：文本就是单个 A-H（可带点/括号）
    letters = []
    for s in nodes:
        t = attr(s, 'text').strip()
        if re.match(r'^[A-H]\s*[.．、:：)）]?$', t):
            letters.append((t, attr(s, 'class'), attr(s, 'bounds'),
                            attr(s, 'resource-id')))
    lines.append('\n[纯字母节点] 共 %d 个' % len(letters))
    for t, c, b, r in letters[:12]:
        lines.append('  %-4r class=%-24s bounds=%-24s id=%s' % (t, c, b, r))

    # orichoice 属性（老结构的关键）
    oc = [s for s in nodes if 'orichoice' in s]
    lines.append('\n[带 orichoice 属性的节点] %d 个' % len(oc))

    # 选项常见 class / View 容器
    classes = {}
    for s in nodes:
        c = attr(s, 'class')
        if c:
            classes[c] = classes.get(c, 0) + 1
    lines.append('\n[class 频次 top15]')
    for c, k in sorted(classes.items(), key=lambda x: -x[1])[:15]:
        lines.append('  %-40s %d' % (c, k))

    # 关键字定位
    lines.append('\n[关键字所在节点]')
    for kw in ('标记', '单选题', '多选题', '判断题', '填空题', '简答题', '分）', '分)',
               '上一题', '下一题', '提交'):
        hit = [s for s in nodes if kw in attr(s, 'text')]
        if hit:
            for s in hit[:3]:
                lines.append('  %-6s class=%-22s bounds=%s' %
                             (kw, attr(s, 'class'), attr(s, 'bounds')))

    # WebView 边界
    wv = [s for s in nodes if 'WebView' in attr(s, 'class')]
    lines.append('\n[WebView 节点] %d 个' % len(wv))
    for s in wv[:3]:
        lines.append('  bounds=%s' % attr(s, 'bounds'))

    return '\n'.join(lines)


if __name__ == '__main__':
    main()
