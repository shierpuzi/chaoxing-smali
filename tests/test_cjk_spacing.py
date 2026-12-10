# -*- coding: utf-8 -*-
"""fix_cjk_spacing.py v2 的门禁测试。

覆盖 docs/日志开发/4-界面空格清理方案.md §6.2 的 11 条用例 + 9 处功能性正则。
直接 python 跑，不引第三方库。

    python -X utf8 tests/test_cjk_spacing.py
"""
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, os.path.join(ROOT, 'tools'))

import fix_cjk_spacing as F  # noqa: E402

PASS = 0
FAIL = 0
FAILED = []


def check(name, cond, extra=''):
    global PASS, FAIL
    if cond:
        PASS += 1
        print('  PASS %s  %s' % (name, extra))
    else:
        FAIL += 1
        FAILED.append(name)
        print('  FAIL %s  %s' % (name, extra))


def clean_js(src):
    return F.process_text(src, '.js')[0]


def clean_java(src):
    return F.process_text(src, '.java')[0]


def clean_str(t):
    return F.clean_text(t)


# ── 9 处功能性正则 ────────────────────────────────────────────────────────
# (标签, 文件, 行号, 作用对象, 改前字面量, 改后字面量-期望在文件里能搜到, 标志)
#   作用对象 stripped = 传入前已剥空格；raw = 原始文本
# 「改前字面量」= git HEAD 里的原文，用于证明单调性（旧命中 → 新必命中）。
FUNC_REGEX = [
    ('app.js:2279 doable', 'app.js', 2279, 'stripped',
     r'(做 作 业|去 做 作 业|未 做|待 做|未 提 交|未 完 成|重 做|待 完 成|去 答 题)',
     r'(做\s*作\s*业|去\s*做\s*作\s*业|未\s*做|待\s*做|未\s*提\s*交|未\s*完\s*成'
     r'|重\s*做|待\s*完\s*成|去\s*答\s*题)', ''),
    ('app.js:2281 skip', 'app.js', 2281, 'stripped',
     r'(已 完 成|已 交 卷|已 提 交|已 阅|查 看 答 案|已 评)',
     r'(已\s*完\s*成|已\s*交\s*卷|已\s*提\s*交|已\s*阅|查\s*看\s*答\s*案|已\s*评)', ''),
    ('app.js:2593 signGate', 'app.js', 2593, 'raw',
     r'签到 码|签到码|随机 签到|签到 密码',
     r'签\s*到\s*码|随\s*机\s*签\s*到|签\s*到\s*密\s*码', 'i'),
    ('app.js:2623 verifyBtn', 'app.js', 2623, 'stripped',
     r'^(校 验|校 验 签 到 码|签 到|提 交 签 到|Verify)$',
     r'^(校\s*验|校\s*验\s*签\s*到\s*码|签\s*到|提\s*交\s*签\s*到|Verify)$', 'i'),
    ('app.js:2675 makeupGate', 'app.js', 2675, 'raw',
     r'补 ?签|缺 ?签|未 签',
     r'补\s*?签|缺\s*?签|未\s*签', 'i'),
    ('app.js:2680 makeupBtn', 'app.js', 2680, 'stripped',
     r'^(补 签|补签|签 到 补 签|补 签 到)$',
     r'^(补\s*签|签\s*到\s*补\s*签|补\s*签\s*到)$', 'i'),
    ('app.js:2702 signPage', 'app.js', 2702, 'raw',
     r'定位签到|签到 码|签到 活动|sign.?in',
     r'定\s*位\s*签\s*到|签\s*到\s*码|签\s*到\s*活\s*动|sign.?in', 'i'),
    ('KsnSignPage:91 pageBtn', 'KsnSignPage.java', 91, 'stripped',
     r'^(签 到|开 始 签 到|提 交|提 交 签 到|校 验)$',
     r'^(签\s*到|开\s*始\s*签\s*到|提\s*交|提\s*交\s*签\s*到|校\s*验)$', ''),
    ('KsnSignPage:95 pageDone', 'KsnSignPage.java', 95, 'raw',
     r'已 签 到|签 到 成 功|提 交 成 功',
     r'已\s*签\s*到|签\s*到\s*成\s*功|提\s*交\s*成\s*功', ''),
]

# 每条正则的页面文本样本池（含紧凑形 / 原样带空格形 / 不该命中的反例）
POOL = {
    'app.js:2279 doable': (
        # 应当命中
        ['做作业', '去做作业', '未做', '待做', '未提交', '未完成', '重做', '待完成', '去答题',
         '做 作 业', '未 做', '重 做'],
        # 不应命中
        ['已完成', '已交卷', '第一章作业', '作业', '考试']),
    'app.js:2281 skip': (
        ['已完成', '已交卷', '已提交', '已阅', '查看答案', '已评', '已 完 成', '查 看 答 案'],
        ['未做', '未完成', '作业', '待做']),
    'app.js:2593 signGate': (
        ['签到码', '随机签到', '签到密码', '签到 码', '随机 签到', '签到 密码'],
        ['作业', '考试', '签到活动']),
    'app.js:2623 verifyBtn': (
        ['校验', '校验签到码', '签到', '提交签到', 'Verify', '校 验', '提 交 签 到'],
        ['作业', '取消', '校验签到']),
    'app.js:2675 makeupGate': (
        ['补签', '缺签', '未签', '补 签', '缺 签', '未 签'],
        ['已签', '签到', '作业']),
    'app.js:2680 makeupBtn': (
        ['补签', '签到补签', '补签到', '补 签', '签 到 补 签', '补 签 到'],
        ['签到', '作业']),
    'app.js:2702 signPage': (
        ['定位签到', '签到码', '签到活动', 'signin', 'signIn', '签到 码', '签到 活动'],
        ['作业', '考试']),
    'KsnSignPage:91 pageBtn': (
        ['签到', '开始签到', '提交', '提交签到', '校验', '签 到', '提 交 签 到'],
        ['作业', '取消']),
    'KsnSignPage:95 pageDone': (
        ['已签到', '签到成功', '提交成功', '已 签 到', '签 到 成 功', '提 交 成 功'],
        ['未签到', '失败']),
}


def _load(name):
    if name.endswith('.java'):
        p = os.path.join(ROOT, 'KSNStudy', 'src', 'com', 'ka', 'ksn', name)
    else:
        p = os.path.join(ROOT, 'KSNStudy', 'src', 'assets', name)
    with open(p, encoding='utf-8') as f:
        return f.read()


def _comp(body, flags):
    return re.compile(body, re.I if 'i' in flags else 0)


def _src_line(name, lineno):
    lines = _load(name).split('\n')
    if lineno < 1 or lineno > len(lines):
        return None
    return lines[lineno - 1]


def _count(name, literal):
    """统计字面量在文件里的出现次数（反斜杠双写归一化后）。

    这是「无行号耦合」的核心断言：
      · `old`（改前的裸空格写法）出现次数必须是 0 —— 否则说明有地方退回了旧写法
      · `new`（改后的 \\s* 写法）出现次数必须 >= 1 —— 否则说明新写法被删了/改坏了
    用次数而不是「某一行含不含」，天然免疫行号漂移，
    而且重复副本会被抓出来（不会像「全文找第一处」那样被遮蔽）。
    """
    norm = _load(name).replace('\\\\', '\\')
    if literal not in norm:
        return 0
    return norm.count(literal)


def _count_of(name, literal):
    return _load(name).replace('\\\\', '\\').count(literal)


def main():
    print('=' * 58)
    print('=== 1) 规则正确性 ===')
    got = clean_str('重 建 双 桥 (强 制 重 注 册 + 页 面 重 绑)')
    check('重建双桥 主用例', got == '重建双桥 (强制重注册 + 页面重绑)', repr(got))
    check('多点连续收敛到不动点', clean_str('已 暂 停 答 题') == '已暂停答题',
          repr(clean_str('已 暂 停 答 题')))

    print('\n=== 2) 保留中英空格 ===')
    got = clean_str('API 基址 (填 到 /v1)')
    check('API 基址 后的空格保留', got == 'API 基址 (填到 /v1)', repr(got))

    print('\n=== 3) 保留数字/半角空格 ===')
    check('1 张 原样', clean_str('1 张') == '1 张', repr(clean_str('1 张')))
    check('串行 + 1.2 s 原样', clean_str('串行 + 1.2 s') == '串行 + 1.2 s',
          repr(clean_str('串行 + 1.2 s')))

    print('\n=== 4) 标点收敛 ===')
    check('《 三 体 》 → 《三体》', clean_str('《 三 体 》') == '《三体》',
          repr(clean_str('《 三 体 》')))
    check('（ 强 制 ） → （强制）', clean_str('（ 强 制 ）') == '（强制）',
          repr(clean_str('（ 强 制 ）')))

    print('\n=== 4b) 分隔型符号 · … ｜ 惰性（两侧空格不动）===')
    got = clean_str('答 案 · 不 用 模 型')
    check('答 案 · 不 用 → 答案 · 不用', got == '答案 · 不用模型', repr(got))
    got = clean_str('OK: 连接 通 · model=')
    check('英文紧邻 · 也不动', got == 'OK: 连接通 · model=', repr(got))
    got = clean_str('· 自 动 答 题 (考 试/作 业) · 自 动 交 卷')
    check('· 作前缀时其后空格保留', got == '· 自动答题 (考试/作业) · 自动交卷', repr(got))
    got = clean_str('正开签到页 … (自 动 完 成 中)')
    check('… 两侧空格不动', got == '正开签到页 … (自动完成中)', repr(got))
    check('— 仍属收拢型（未 签— → 未签—）', clean_str('未 签—') == '未签—',
          repr(clean_str('未 签—')))
    check('SEP 与 PUNCT 无交集', not (set(F.SEP) & set(F.PUNCT)), 'SEP=%r' % F.SEP)
    for ch in F.SEP:
        t = 'a 甲 %s 乙 b' % ch
        check('%r 两侧空格对称保留' % ch, clean_str(t) == 'a 甲 %s 乙 b' % ch,
              repr(clean_str(t)))

    print('\n=== 5) 不改注释 ===')
    src = '// 答 案 是 不 是 一 个 错 误 响 应\nvar a="真 的 改";\n'
    out = clean_js(src)
    check('JS 注释原样', '// 答 案 是 不 是 一 个 错 误 响 应' in out,
          repr(out.splitlines()[0]))
    check('JS 同文件字符串照改', '"真的改"' in out, repr(out.splitlines()[1]))
    jout = clean_java('// 这 是 注 释\nString s="这 是 字 符 串";\n')
    check('Java 注释原样', '// 这 是 注 释' in jout, repr(jout.splitlines()[0]))
    check('Java 字符串照改', '"这是字符串"' in jout, repr(jout.splitlines()[1]))
    # 真源码锚点：exam_fix_test.js:28 依赖它逐字不变
    app_src = _load('app.js')
    check('app.js:921 注释锚点未被改动',
          '// 答 案 是 不 是 一 个 错 误 响 应' in app_src,
          'exam_fix_test.js 的切片锚点')

    print('\n=== 6) 不改代码结构（非字符串区域）===')
    out = clean_js('var x = a  +  b;\nvar r = /做 作 业|x/;\nvar y="做 作 业";\n')
    check('代码空白原样', 'var x = a  +  b;' in out, repr(out.splitlines()[0]))
    check('正则字面量原样', '/做 作 业|x/' in out, repr(out.splitlines()[1]))
    check('字符串照改', '"做作业"' in out, repr(out.splitlines()[2]))
    out2 = clean_js('// 见 /做 作 业/ 说明\nvar z="好";\n')
    check('注释里的斜杠不误判为正则', '// 见 /做 作 业/ 说明' in out2,
          repr(out2.splitlines()[0]))

    print('\n=== 7) CRLF 保留 ===')
    tmp = os.path.join(ROOT, 'work', '_cjk_crlf_probe.txt')
    os.makedirs(os.path.dirname(tmp), exist_ok=True)
    with open(tmp, 'wb') as f:
        f.write('var a="重 建 双 桥";\r\nvar b="API 基址";\r\n'.encode('utf-8'))
    text, bom, eol = F.read_file(tmp)
    new, changes, skipped = F.process_text(text, '.js')
    F.write_file(tmp, new, bom, eol)
    raw = open(tmp, 'rb').read()
    os.remove(tmp)
    check('CRLF 输入 → CRLF 输出',
          raw.count(b'\r\n') == 2 and raw.count(b'\n') == 2,
          'crlf=%d lf=%d' % (raw.count(b'\r\n'), raw.count(b'\n')))
    check('CRLF 文件内容已清理', '"重建双桥"' in raw.decode('utf-8'))

    print('\n=== 8) 幂等 ===')
    src = 'var a="重 建 双 桥 (强 制)";\nvar b="答 案 · 不 用 模 型";\n'
    once = clean_js(src)
    twice = clean_js(once)
    check('二次清理 0 变化', once == twice, repr(twice))
    check('二次清理 0 处命中', len(F.process_text(once, '.js')[1]) == 0)

    print('\n=== 9) 反向门禁：真实源码 --check 必须 exit 0 ===')
    rc = F.main(['--check'])
    check('fix_cjk_spacing --check exit 0', rc == 0, 'exit=%d' % rc)

    print('\n=== 10) 装饰符号（模式 3）===')
    check('⚡ 测 连 接 → ⚡ 测连接', clean_str('⚡ 测 连 接') == '⚡ 测连接',
          repr(clean_str('⚡ 测 连 接')))
    check('✅ 连 接 → ✅ 连接', clean_str('✓ 连 接') == '✓ 连接',
          repr(clean_str('✓ 连 接')))
    check('⭐ 支 持 → ⭐ 支持', clean_str('⭐ 支 持') == '⭐ 支持',
          repr(clean_str('⭐ 支 持')))

    print('\n=== 11) 9 处功能性正则 ===')
    for label, fname, lineno, mode, old, new, flags in FUNC_REGEX:
        _check_one(label, fname, lineno, mode, old, new, flags)

    print('\n' + '=' * 58)
    if FAIL:
        print('通过 %d / %d   失败 %d' % (PASS, PASS + FAIL, FAIL))
        for n in FAILED:
            print('  - %s' % n)
        return 1
    print('通过 %d / %d' % (PASS, PASS))
    return 0


def _check_one(label, fname, lineno, mode, old, new, flags):
    """单条功能正则：源码形态 + 单调性 + 实命中。

    「形态」这一项**不再按行号取行**（行号会被别的改动冲掉），改成看出现次数：
      · old（改前的裸空格写法）出现 0 次  → 没有地方退回旧写法
      · new（改后的 \\s* 写法）出现 >=1 次 → 新写法确实在
    这两条都是真断言，不会因为「反正能在别处找到」而变成永真式。
    lineno 只保留在 FUNC_REGEX 里当**历史记录**，不再参与判定（保留字段是为了
    让 diff 小、也方便人肉对照）。
    """
    old_n = _count_of(fname, old)
    new_n = _count_of(fname, new)

    # ①-1 旧写法必须彻底消失（出现 0 次）
    check('%s 已无旧裸空格写法' % label, old_n == 0,
          'old×%d  %s' % (old_n, ('（旧写法仍在: ' + old[:60] + '）') if old_n else ''))

    # ①-2 新写法必须存在，且**唯一**（出现 1 次；多于 1 次说明被复制粘贴到别处，需要人看）
    check('%s \\s* 写法存在且唯一' % label, new_n == 1,
          'new×%d  %s' % (new_n, new[:70]))

    o = _comp(old, flags)
    n = _comp(new, flags)
    hit, miss = POOL[label]

    # ② 单调性（安全边界）：旧写法命中 → 新写法必命中
    narrowed = [(s, bool(o.search(s)), bool(n.search(s)))
                for s in hit + miss if o.search(s) and not n.search(s)]
    check('%s 不缩小命中集合' % label, not narrowed, str(narrowed[:3]))

    # ③ 应当命中的都命中
    not_hit = [s for s in hit if not n.search(s)]
    check('%s 正例全命中' % label, not not_hit, str(not_hit[:4]))

    # ④ 反例不命中（防止改宽到误伤）
    bad = [s for s in miss if n.search(s)]
    check('%s 反例不命中' % label, not bad, str(bad[:4]))


if __name__ == '__main__':
    sys.exit(main())
