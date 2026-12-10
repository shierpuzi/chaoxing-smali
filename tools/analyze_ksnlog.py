#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""KSN 日志过滤器 —— 把上 GB 的 JSONL 压成一份几百行、可直接贴给 AI 的诊断报告。

为什么需要它
------------
原始日志一天能到上万行，直接贴给 AI 必然撑爆上下文。这个脚本做三件事：

1. **降噪**：按事件白名单/黑名单过滤，把 `ui.tap`、`net.req`、`bridge.status`
   这种高频低价值事件折叠成计数，不占版面。
2. **归因**：自动识别「失败链」——`web.gate` 的 reason、`*err*`、`*fail*`、
   `crash.uncaught`，按 `op` 分组串成因果链。这才是排障真正要看的东西。
3. **汇总**：按 session / module / event 出分布表，异常值单独列出。

用法
----
    # 最常用：直接喂 zip（自动解压，无需手动解）
    python tools/analyze_ksnlog.py diagnostic-xxx.zip
    python tools/analyze_ksnlog.py diagnostic-xxx.zip --session a3f92c1d
    python tools/analyze_ksnlog.py diagnostic-xxx.zip --op OP-3f81

    # 喂解压后的目录或单个 .jsonl 文件也行
    python tools/analyze_ksnlog.py extracted/
    python tools/analyze_ksnlog.py logs/ksn-20261209.log

    # 控制输出量
    python tools/analyze_ksnlog.py x.zip --max-lines 300   # 默认 400
    python tools/analyze_ksnlog.py x.zip --quiet           # 只出「结论 + 失败链」
    python tools/analyze_ksnlog.py x.zip --md out.md       # 存成 markdown
    python tools/analyze_ksnlog.py x.zip --full            # 不折叠高频事件

输出默认直接打进终端，可 `> report.md` 存盘。目标：**压缩比 50:1 以上**，
且丢掉的信息不影响定位问题。
"""
import argparse
import collections
import io
import json
import os
import re
import sys
import zipfile

# ---------------------------------------------------------------- 事件分级

# 高频低价值：默认只计数，不逐条列（除非 --full 或该条是失败）
NOISY = {
    'ui.tap', 'net.req', 'bridge.status', 'bridge.cmd', 'web.dump',
    'web.js.onerror', 'web.diag', 'page.kind', 'ui.probe',
}

# 关键事件：一定逐条保留（排障主线）
KEY = {
    'proc.init', 'proc.start', 'proc.boot.done', 'proc.shutdown',
    'proc.prev_unclean', 'proc.lifecycle.registered', 'proc.err',
    'proc.service.start',
    'crash.uncaught', 'crash.previous', 'crash.breadcrumb', 'log.drop', 'log.rotate',
    'web.gate', 'web.tap.verify', 'web.wv.found', 'web.wv.none',
    'web.inject.start', 'web.inject.skip',
    'web.answer.round', 'web.answer.round.scan', 'web.err', 'web.js.onerror',
    'web.js.reject', 'web.timer.err',
    'bridge.jsi.attach', 'bridge.msg.attach', 'bridge.msg.no_method',
    'bridge.reload', 'bridge.rebuild',
    'work.chain.next', 'work.chain.done', 'work.page.next',
    'exam.recheck', 'exam.deadline',
    'model.call', 'model.parse_fail', 'model.retry',
    'tiku.free', 'tiku.paid', 'tiku.trip', 'tiku.key.killed', 'tiku.reject',
    'sign.attempt', 'sign.ok', 'sign.fail', 'sign.page.open',
    'upd.check', 'upd.download', 'upd.install',
    'page.resume', 'page.destroy', 'page.err', 'page.relogin',
}

# 失败判据：事件名含这些词，或 level 到 W 及以上
FAIL_PAT = re.compile(r'(?:^|\.)(?:err|fail|trip|killed|reject|gate|uncaught|'
                      r'no_method|none|parse_fail|prev_unclean|unclean)(?:\.|$)')

# web.gate 的 reason → 人话
GATE_MEANING = {
    'no_bridge':     '页面脚本和原生之间的桥没建立（注入没成功/被宿主挡了）',
    'ksnOn_false':   '原生还没放行答题（处于暂停态，或推送状态没到）',
    'page_kind_null':'认不出这是什么页面（选择器不匹配，或不在答题页）',
    'auto_gate_off': '对应题型的开关关着（考试/作业/随堂练习）',
    'already_submitted':'已经交卷了，不再动',
    'scan_zero':     '扫题扫到 0 道（DOM 结构变了，或页面还没渲染完）',
    'answer_invalid':'拿到的答案不可用（模型报错/未配 key）',
    'fill_zero':     '答案是空的，一道都没填上',
    'tiku_miss':     '题库全没命中，转去问模型',
    'model_err':     '模型调用失败（网络/key/额度）',
    'not_valid':     '本轮答案被标为无效，不翻页不交卷',
    'submit_watch':  '提交看门狗已挂起，在等提交按钮',
    'tap_miss':      '点击已提交但页面没选中（选项元素或事件绑定不对）',
}


def gate_meaning(reason):
    return GATE_MEANING.get(reason, reason or '?')


# ---------------------------------------------------------------- 读取

def iter_records(path):
    """产出 (来源名, 记录dict)。支持 zip / 目录 / 单文件。"""
    if zipfile.is_zipfile(path):
        with zipfile.ZipFile(path) as z:
            for n in z.namelist():
                if n.endswith('/'):
                    continue
                if not (n.endswith('.jsonl') or n.endswith('.log')
                        or n.endswith('.json')):
                    continue
                try:
                    raw = z.read(n).decode('utf-8', 'replace')
                except Exception:
                    continue
                for r in _parse_lines(raw):
                    yield n, r
        return

    if os.path.isdir(path):
        for root, _dirs, files in os.walk(path):
            for fn in sorted(files):
                if not (fn.endswith('.jsonl') or fn.endswith('.log')
                        or fn.endswith('.json')):
                    continue
                p = os.path.join(root, fn)
                rel = os.path.relpath(p, path).replace('\\', '/')
                try:
                    raw = open(p, encoding='utf-8', errors='replace').read()
                except Exception:
                    continue
                for r in _parse_lines(raw):
                    yield rel, r
        return

    raw = open(path, encoding='utf-8', errors='replace').read()
    for r in _parse_lines(raw):
        yield os.path.basename(path), r


def _parse_lines(raw):
    for line in raw.split('\n'):
        line = line.strip()
        if not line.startswith('{'):
            continue
        try:
            o = json.loads(line)
        except Exception:
            continue
        if isinstance(o, dict) and 'event' in o:
            yield o


# ---------------------------------------------------------------- 分析

class Report:
    def __init__(self):
        self.total = 0
        self.by_session = collections.Counter()
        self.by_module = collections.Counter()
        self.by_event = collections.Counter()
        self.by_level = collections.Counter()
        self.noisy_count = collections.Counter()
        self.sessions = {}           # session -> {first_ts,last_ts,ver,vc,pid,events:Counter}
        self.failures = []           # (ts, session, op, event, level, reason, msg)
        self.gates = collections.Counter()
        self.gate_examples = {}
        self.ops = collections.defaultdict(list)   # op -> [rec]
        self.ver = set()
        self.pids = set()
        self.first_ts = None
        self.last_ts = None
        self.has_crash = False
        self.crash_info = None
        self.first_proc = []

    def feed(self, rec):
        self.total += 1
        ev = rec.get('event') or '?'
        mod = rec.get('module') or '?'
        lv = rec.get('level') or '?'
        ses = rec.get('session') or '?'
        ts = rec.get('ts') or ''
        op = rec.get('op') or ''

        self.by_event[ev] += 1
        self.by_module[mod] += 1
        self.by_level[lv] += 1
        self.by_session[ses] += 1
        if rec.get('ver'):
            self.ver.add(str(rec['ver']))
        if rec.get('pid'):
            self.pids.add(rec['pid'])
        if ts:
            if self.first_ts is None or ts < self.first_ts:
                self.first_ts = ts
            if self.last_ts is None or ts > self.last_ts:
                self.last_ts = ts

        s = self.sessions.setdefault(ses, {
            'first': ts, 'last': ts, 'events': collections.Counter(),
            'pid': rec.get('pid'), 'ver': rec.get('ver')})
        s['events'][ev] += 1
        if ts and (not s['first'] or ts < s['first']):
            s['first'] = ts
        if ts and (not s['last'] or ts > s['last']):
            s['last'] = ts

        if ev in ('proc.init', 'proc.start', 'proc.boot.done') and len(self.first_proc) < 12:
            self.first_proc.append(rec)

        if ev == 'crash.uncaught':
            self.has_crash = True
            if self.crash_info is None:
                self.crash_info = rec

        if op:
            self.ops[op].append(rec)

        is_fail = (lv in ('W', 'E', 'F')) or bool(FAIL_PAT.search(ev))
        if ev == 'web.gate':
            reason = ''
            d = rec.get('data') or {}
            if isinstance(d, dict):
                reason = d.get('reason') or ''
            if not reason:
                m = re.search(r'reason[=:](\w+)', rec.get('msg') or '')
                reason = m.group(1) if m else '?'
            self.gates[reason] += 1
            self.gate_examples.setdefault(reason, []).append(rec)

        if ev in NOISY and not is_fail:
            self.noisy_count[ev] += 1
            return

        if is_fail:
            reason = ''
            d = rec.get('data') or {}
            if isinstance(d, dict):
                reason = str(d.get('reason') or d.get('why') or
                             d.get('code') or d.get('err') or '')
            self.failures.append((
                ts, ses, op, ev, lv, reason[:80], (rec.get('msg') or '')[:160]))

    # ---------- 输出

    def render(self, max_lines=400, quiet=False, show_noisy=False):
        out = []
        w = out.append

        w('# KSN 诊断报告')
        w('')
        v = ', '.join(sorted(self.ver)) or '?'
        w('| 项 | 值 |')
        w('| --- | --- |')
        w('| 日志记录数 | **%d** |' % self.total)
        w('| 时间跨度 | %s → %s |' % (self.first_ts or '?', self.last_ts or '?'))
        w('| 会话数 | %d |' % len(self.by_session))
        w('| App 版本 | %s |' % v)
        w('| pid | %s |' % (', '.join(str(p) for p in sorted(self.pids)) or '?'))
        w('| 有崩溃记录 | %s |' % ('**是**' if self.has_crash else '否'))
        w('')

        # ---- 一句话结论 ----
        w('## 结论速览')
        w('')
        concl = self._conclusions()
        for c in concl:
            w('- ' + c)
        w('')

        # ---- 崩溃 ----
        if self.crash_info:
            r = self.crash_info
            err = (r.get('data') or {}).get('err') if isinstance(r.get('data'), dict) else None
            if not err:
                err = r.get('err') or {}
            w('## 崩溃')
            w('')
            w('时间：`%s`  会话：`%s`' % (r.get('ts'), r.get('session')))
            if isinstance(err, dict):
                w('')
                w('```')
                w('type: %s' % (err.get('type') or '?'))
                w('msg : %s' % (err.get('msg') or '?'))
                for i, fr in enumerate((err.get('stack') or [])[:12]):
                    w('  at %s' % fr)
                w('```')
            w('')

        # ---- web.gate 归因（核心）----
        if self.gates:
            w('## 为什么没答题（web.gate 归因）')
            w('')
            w('| reason | 次数 | 含义 |')
            w('| --- | --- | --- |')
            for reason, n in self.gates.most_common():
                w('| `%s` | %d | %s |' % (reason, n, gate_meaning(reason)))
            w('')
            if not quiet:
                for reason, _n in self.gates.most_common(3):
                    ex = self.gate_examples.get(reason) or []
                    if not ex:
                        continue
                    w('<details><summary><code>%s</code> 的真实记录（%d 条，显示前 3）</summary>'
                      % (reason, len(ex)))
                    w('')
                    for r in ex[:3]:
                        w('```json')
                        w(json.dumps(r, ensure_ascii=False))
                        w('```')
                    w('</details>')
                    w('')

        # ---- 失败链 ----
        w('## 失败/异常事件（按时间）')
        w('')
        if not self.failures:
            w('无。**这是好消息**——没有任何 W/E/F 级事件，也没有 gate/err/fail 类事件。')
            w('')
        else:
            cap = max(20, max_lines // 3)
            shown = self.failures[:cap]
            w('共 **%d** 条，显示前 %d 条：' % (len(self.failures), len(shown)))
            w('')
            w('| 时间 | 会话 | op | 事件 | 级 | reason | msg |')
            w('| --- | --- | --- | --- | --- | --- | --- |')
            for ts, ses, op, ev, lv, reason, msg in shown:
                w('| %s | `%s` | %s | `%s` | %s | %s | %s |' % (
                    (ts or '')[11:23], ses, op or '-', ev, lv,
                    _esc(reason), _esc(msg)))
            if len(self.failures) > cap:
                w('')
                w('> 其余 %d 条同类型已省略（用 `--max-lines` 调大）。'
                  % (len(self.failures) - cap))
            w('')

        # ---- op 链路（有 op 的）----
        if self.ops and not quiet:
            multi = [(k, v) for k, v in self.ops.items() if len(v) >= 2]
            multi.sort(key=lambda kv: -len(kv[1]))
            if multi:
                w('## 操作链路（按 op 串起来）')
                w('')
                w('共 %d 个 op，显示最长的 %d 个：' % (len(self.ops), min(5, len(multi))))
                w('')
                for op, recs in multi[:5]:
                    w('<details><summary><code>%s</code>  %d 条</summary>' % (op, len(recs)))
                    w('')
                    w('```')
                    for r in recs[:40]:
                        w('%s  %-22s %s' % (
                            (r.get('ts') or '')[11:23], r.get('event'),
                            (r.get('msg') or ''))[:150])
                    if len(recs) > 40:
                        w('... 还有 %d 条' % (len(recs) - 40))
                    w('```')
                    w('</details>')
                    w('')

        # ---- 会话分布 ----
        w('## 会话')
        w('')
        w('| 会话 | 起 | 止 | 条数 | pid | 主要事件 |')
        w('| --- | --- | --- | --- | --- | --- |')
        for ses, s in sorted(self.sessions.items(), key=lambda kv: -self.by_session[kv[0]]):
            top = ', '.join('%s×%d' % (k, v) for k, v in s['events'].most_common(4))
            w('| `%s` | %s | %s | %d | %s | %s |' % (
                ses, (s['first'] or '')[11:19], (s['last'] or '')[11:19],
                self.by_session[ses], s['pid'] or '?', _esc(top, 90)))
        w('')

        # ---- 事件分布 ----
        if not quiet:
            w('## 事件分布')
            w('')
            w('| 模块 | 条数 |')
            w('| --- | --- |')
            for k, v in self.by_module.most_common():
                w('| `%s` | %d |' % (k, v))
            w('')
            w('| 事件 | 条数 | | 事件 | 条数 |')
            w('| --- | --- | --- | --- | --- |')
            items = self.by_event.most_common()
            half = (len(items) + 1) // 2
            for i in range(half):
                a = items[i]
                b = items[i + half] if i + half < len(items) else ('', '')
                w('| `%s` | %d | | `%s` | %s |' % (
                    a[0], a[1], b[0], b[1] if b[1] != '' else ''))
            w('')

        # ---- 降噪统计 ----
        if self.noisy_count and (show_noisy or not quiet):
            w('## 已折叠的高频事件')
            w('')
            w('这些默认不逐条列出（对定位问题无价值），只给计数：')
            w('')
            for k, v in self.noisy_count.most_common():
                w('- `%s` × %d' % (k, v))
            w('')

        # ---- 启动序列 ----
        if self.first_proc and not quiet:
            w('## 启动序列（每个会话开头）')
            w('')
            w('```')
            for r in self.first_proc[:12]:
                w('%s  %-18s %s' % ((r.get('ts') or '')[11:23], r.get('event'),
                                    (r.get('msg') or '')[:110]))
            w('```')
            w('')

        text = '\n'.join(out)
        # 硬上限
        lines = text.split('\n')
        if len(lines) > max_lines:
            lines = lines[:max_lines]
            lines.append('')
            lines.append('> ⚠️ 输出已达 %d 行上限截断。用 `--session`/`--op` 收窄，'
                         '或 `--quiet`、`--max-lines` 调整。' % max_lines)
        return '\n'.join(lines)

    def _conclusions(self):
        c = []
        if self.total == 0:
            return ['日志为空 —— 可能日志开关被关了，或导出时源文件不可读。']

        if self.has_crash:
            c.append('**有崩溃**，已在下面展开堆栈。')
        else:
            c.append('**没有崩溃记录**（`crash.uncaught` 为 0）。')

        clean = self.by_event.get('proc.prev_unclean', 0)
        if clean:
            c.append('有 %d 次「上次未正常收尾」。这是近似信号（Android 不调 onTerminate），'
                     '**不等于崩溃** —— 需结合 `crash.uncaught` 判断。' % clean)

        if self.gates:
            top = self.gates.most_common(1)[0]
            c.append('答题被拦最多的原因：`%s`（%d 次）—— %s'
                     % (top[0], top[1], gate_meaning(top[0])))
            if 'no_bridge' in self.gates:
                c.append('**出现 `no_bridge`**：页面脚本与原生桥未建立，'
                         '这是「注入了但什么都不做」的首要嫌疑。')
            if 'scan_zero' in self.gates:
                c.append('**出现 `scan_zero`**：扫题得到 0 道，'
                         '通常是页面 DOM 结构变了（选择器失配）或渲染未完成。')
            if 'tap_miss' in self.gates:
                c.append('**出现 `tap_miss`**：选项找到了、点击也提交了，'
                         '但卷面没选中 —— 该查选项元素是否可点 / 事件绑定方式。')
            if 'page_kind_null' in self.gates:
                c.append('**出现 `page_kind_null`**：页面类型认不出来，'
                         'URL 规则或 DOM 特征需更新。')

        for ev, label in (('model.parse_fail', '模型响应解析失败（答案拿到了但没读懂）'),
                          ('bridge.msg.no_method', '二路桥不可用（该 ROM 无 addWebMessageListener）'),
                          ('tiku.trip', '题库熔断（卡密池全部失效）'),
                          ('log.drop', '日志队列溢出（写入跟不上，丢弃了部分记录）'),
                          ('web.js.onerror', '页面 JS 报错'),
                          ('web.js.reject', '页面 Promise 未捕获拒绝'),
                          ('web.timer.err', '页面定时器内抛异常'),
                          ('web.err', '注入循环内部异常'),
                          ('proc.err', '进程级异常'),
                          ('page.err', '页面分发异常')):
            n = self.by_event.get(ev, 0)
            if n:
                # 高频出现要提示「可能是持续性问题」，低频就只是记录
                extra = '（**持续高频，值得优先查**）' if n >= 100 else ''
                c.append('%s：%d 次%s。' % (label, n, extra))

        n_fail = len(self.failures)
        if n_fail:
            c.append('W/E/F 及失败类事件共 %d 条。' % n_fail)
        else:
            c.append('无 W/E/F 级事件，也无 gate/err/fail 类事件。')
        return c


def _esc(s, n=80):
    s = (s or '').replace('|', '\\|').replace('\n', ' ')
    return s if len(s) <= n else s[:n] + '…'


def _secs_of(hms):
    """'22:05' / '22:05:30' / '2026-12-09T22:05:30.123+08:00' → 秒数(当天)。
    解析失败返回 None。"""
    if not hms:
        return None
    s = str(hms).strip()
    if 'T' in s:
        s = s.split('T', 1)[1]
    s = s.split('+')[0].split('-')[0].split('.')[0]
    parts = s.split(':')
    if len(parts) < 2:
        return None
    try:
        h = int(parts[0]); m = int(parts[1])
        sec = int(float(parts[2])) if len(parts) > 2 else 0
    except (ValueError, TypeError):
        return None
    return h * 3600 + m * 60 + sec


def _window_of(center, radius):
    """'22:05' + 120 → (22:03:00, 22:07:00) 的秒数区间；跨零点也成立。"""
    c = _secs_of(center)
    if c is None:
        return None, None
    lo = (c - radius) % 86400
    hi = (c + radius) % 86400
    if lo <= hi:
        return lo, hi
    # 跨零点：用 (lo, 86400+hi) 的等价判定，见 main 里的 fallback
    return lo, hi


def _in_window(sec, lo, hi):
    if sec is None:
        return False
    if lo is None and hi is None:
        return True
    if lo is not None and hi is not None:
        if lo <= hi:
            return lo <= sec <= hi
        return sec >= lo or sec <= hi      # 跨零点
    if lo is not None:
        return sec >= lo
    return sec <= hi


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser(
        description='KSN 日志过滤器：把海量 JSONL 压成可贴给 AI 的诊断报告')
    ap.add_argument('path', help='zip / 目录 / 单个 .jsonl 或 .log 文件')
    ap.add_argument('--session', help='只看某个会话（8 位 hex）')
    ap.add_argument('--op', help='只看某个 op（如 OP-3f81）')
    ap.add_argument('--from', dest='t_from', metavar='HH:MM[:SS]',
                    help='只看这个时刻之后（按日志里的本地时间，如 22:05）')
    ap.add_argument('--to', dest='t_to', metavar='HH:MM[:SS]',
                    help='只看这个时刻之前')
    ap.add_argument('--around', metavar='HH:MM[:SS]',
                    help='只看该时刻前后 N 秒（默认 120s，用 --window 调）')
    ap.add_argument('--window', type=int, default=120,
                    help='--around 的时间窗半径（秒），默认 120')
    ap.add_argument('--max-lines', type=int, default=400, help='输出行数上限，默认 400')
    ap.add_argument('--quiet', action='store_true', help='只出结论+失败链+gate 归因')
    ap.add_argument('--full', action='store_true', help='不折叠高频事件')
    ap.add_argument('--md', help='存成 markdown 文件')
    args = ap.parse_args()

    if not os.path.exists(args.path):
        print('找不到: %s' % args.path)
        return 2

    # ---- 时间窗（用户常说「22:05 左右出问题」，直接定位那一段）----
    win_lo = win_hi = None
    if args.around:
        win_lo, win_hi = _window_of(args.around, args.window)
    elif args.t_from or args.t_to:
        win_lo = _secs_of(args.t_from) if args.t_from else None
        win_hi = _secs_of(args.t_to) if args.t_to else None

    rep = Report()
    skipped = 0
    for _src, rec in iter_records(args.path):
        if args.session and rec.get('session') != args.session:
            skipped += 1
            continue
        if args.op and rec.get('op') != args.op:
            skipped += 1
            continue
        if win_lo is not None or win_hi is not None:
            sel = _secs_of((rec.get('ts') or '')[11:19])
            if sel is None or ((win_lo is not None and sel < win_lo) or
                               (win_hi is not None and sel > win_hi)):
                skipped += 1
                continue
        rep.feed(rec)

    text = rep.render(max_lines=args.max_lines, quiet=args.quiet,
                      show_noisy=args.full)
    if args.session or args.op:
        text += '\n\n> 已按过滤条件收窄：跳过 %d 条不匹配记录。' % skipped

    if args.md:
        with open(args.md, 'w', encoding='utf-8') as f:
            f.write(text)
        print('已写入 %s（%d 行，原始 %d 条记录 → 压缩比约 %d:1）'
              % (args.md, len(text.split('\n')), rep.total,
                 max(1, rep.total // max(1, len(text.split('\n'))))))
    else:
        # 注意：报告正文走 stdout，统计信息走 stderr。
        # 终端里两者会交错显示，所以先 flush 正文再打统计，避免插进正文中间。
        sys.stdout.write(text + '\n')
        sys.stdout.flush()
        ratio = max(1, rep.total // max(1, len(text.split('\n'))))
        sys.stderr.write('\n[原始 %d 条 → 输出 %d 行，压缩比约 %d:1]\n'
                         % (rep.total, len(text.split('\n')), ratio))
        sys.stderr.flush()
    return 0


if __name__ == '__main__':
    sys.exit(main())
