# -*- coding: utf-8 -*-
"""去掉「界面文本」里汉字之间被硬塞的空格（v2）。

规则见 docs/日志开发/4-界面空格清理方案.md §2。

核心原则
--------
1. **只在字符串字面量内部替换**；注释与代码结构一律不动。
2. 反复替换到不动点（处理 `已 暂 停 答 题` 这种多点连续）。
3. 只删「汉字—空格—汉字」里的空格；汉字与英文/数字/半角符号之间的空格保留
   （`API 基址`、`1 张`、`串行 + 1.2 s` 原样）。
4. 行尾风格（CRLF / LF）与 BOM 原样保留。
5. `.js` 走保守策略：只改字符串字面量；非字符串区域（含正则字面量）只报告不改。
6. 分隔型符号（`·` `…` `｜` `•`）**惰性**：它们两侧的空格是分隔符空格，
   不删，避免「左删右留」的不对称（详见下方 SEP 的注释）。

用法
----
    python tools/fix_cjk_spacing.py --check        # 只报告；有命中 → exit 1（CI 门禁）
    python tools/fix_cjk_spacing.py --diff         # 逐条 file:line 前后对照，不写盘
    python tools/fix_cjk_spacing.py                # 就地改写（写前生成 <file>.bak）
    python tools/fix_cjk_spacing.py --only KSNStudy/src/com/ka/ksn
    python tools/fix_cjk_spacing.py --verbose      # --diff 时连非字符串命中一起打印
"""
import argparse
import os
import re
import sys

# ── 规则 ────────────────────────────────────────────────────────────────────
CJK = '\u4e00-\u9fa5'

# 紧贴汉字的「收拢型」中文标点：它们与汉字之间不该有空格，所以进 GAP。
# `（ 强 制 ）` → `（强制）`、`《 三 体 》` → `《三体》`、`未 签—` → `未签—`。
PUNCT = '，。、；：！？（）「」【】《》‘’“”—'

# 「分隔型」符号：两侧的空格是分隔符空格，不是汉字之间的空格，**完全惰性**。
# 实测依据（基线 15 个文件）：
#   · 若把 `·` 放进 PUNCT，会因为 PUNCT 同时出现在 GAP 左右两侧，导致
#     `连接 通 · model=` → `连接通· model=`（左删右留），全仓新造 54 处不对称；
#     `…` 同理（`正开签到页 … (` → 1 处）。
#   · 基线原文里这两类空格本来就是对称的（`a · b`、`a … b`）。
#   所以移出 PUNCT：`答 案 · 不 用` → `答案 · 不用模型`，`·` 两侧空格原样保留。
#   `｜` / `•` 同理（基线里 0 处，一并惰性以防将来踩坑）。
SEP = '·…｜•'
assert not (set(SEP) & set(PUNCT)), '分隔型符号不得混进 PUNCT：%r' % (set(SEP) & set(PUNCT))

# 两侧集合都是「汉字 ∪ 收拢型标点」，这样 `（ 强 制 ）` → `（强制）` 也能收敛。
GAP = re.compile('([%s%s]) +([%s%s])' % (CJK, PUNCT, CJK, PUNCT))

# 装饰符号：不进 GAP，只作为「只报告 / 手改」的信号。
SYM = '⚡✓☐⭐→'

# 全仓扫描的默认范围（相对仓库根）
DEFAULT_TARGETS = [
    'KSNStudy/src/com/ka/ksn',
    'KSNStudy/src/assets/app.js',
]

# 明确排除（文档 §3 C 类）
EXCLUDE_DIR_NAMES = {'KSN_deploy', '.git', 'node_modules', '__pycache__', 'work', 'build'}
EXCLUDE_SUFFIXES = ('.bak', '.orig', '.dex', '.apk', '.jar', '.png', '.jpg', '.zip', '.so')

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


# ── 文本清理 ────────────────────────────────────────────────────────────────
def clean_text(t):
    """把 T 里「汉字/中文标点」之间的空格删掉，反复替换到不动点。"""
    prev = None
    while prev != t:
        prev = t
        t = GAP.sub(r'\1\2', t)
    return t


def count_gaps(t):
    """T 里还有多少处 GAP 命中（不动点后可判断是否干净）。"""
    n = 0
    prev = None
    while prev != t:
        prev = t
        t, k = GAP.subn(r'\1\2', t)
        n += k
    return n


# ── 词法扫描：把源码切成 code / comment / string 段 ────────────────────────
# 返回 [(kind, start, end)]，kind ∈ {'code','comment','string'}
# 字符串段在 Java 里含引号（" 或 '），JS 里含引号或反引号；替换时只动内部。
def _scan_java(src):
    segs = []
    i, n = 0, len(src)
    code_start = 0
    while i < n:
        c = src[i]
        if src.startswith('//', i):
            if code_start < i:
                segs.append(('code', code_start, i))
            j = src.find('\n', i)
            j = n if j < 0 else j
            segs.append(('comment', i, j))
            i = code_start = j
            continue
        if src.startswith('/*', i):
            if code_start < i:
                segs.append(('code', code_start, i))
            j = src.find('*/', i + 2)
            j = n if j < 0 else j + 2
            segs.append(('comment', i, j))
            i = code_start = j
            continue
        if c == '"' or c == "'":
            if code_start < i:
                segs.append(('code', code_start, i))
            j = _skip_quoted(src, i, c, allow_multiline=(c == '"'))
            segs.append(('string', i, j))
            i = code_start = j
            continue
        i += 1
    if code_start < n:
        segs.append(('code', code_start, n))
    return segs


def _skip_quoted(src, i, q, allow_multiline=False):
    """I 指向开引号；返回闭引号之后的位置。未闭合则到行尾/文件尾。"""
    n = len(src)
    j = i + 1
    limit = src.find('\n', j) if not allow_multiline else -1
    if limit < 0:
        limit = n
    while j < limit:
        if src[j] == '\\':
            j += 2
            continue
        if src[j] == q:
            return j + 1
        j += 1
    return min(limit, n)


# JS 里 `/` 既可能是除号也可能是正则起点。为了「绝不误改正则」，这里只做
# 注释 + 字符串的识别，正则字面量整体留在 code 段里 → 不会被改，只会被报告。
_REGEX_PRECEDERS = set('(,=:[!&|?{};+-*%~^<>')
_REGEX_KEYWORDS = {
    'return', 'typeof', 'instanceof', 'in', 'of', 'new', 'delete', 'void',
    'throw', 'case', 'do', 'else', 'yield', 'await',
}
_NAME_CHARS = set('abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789_$')


def _prev_significant(src, i):
    """I 之前第一个非空白字符（跳过不跨行的空白）。"""
    j = i - 1
    while j >= 0 and src[j] in ' \t\r':
        j -= 1
    return src[j] if j >= 0 else ''


def _looks_like_regex_start(src, i):
    p = _prev_significant(src, i)
    if p == '' or p in _REGEX_PRECEDERS:
        return True
    if p in _NAME_CHARS:
        # 退整一个标识符，看是不是 return / typeof 之类的关键字
        j = i - 1
        while j >= 0 and src[j] in ' \t\r':
            j -= 1
        end = j + 1
        while j >= 0 and src[j] in _NAME_CHARS:
            j -= 1
        word = src[j + 1:end]
        return word in _REGEX_KEYWORDS
    return False


def _skip_regex(src, i):
    """I 指向起始 `/`；返回结束 `/flags` 之后的位置。失败返回 None。"""
    n = len(src)
    j = i + 1
    in_class = False
    while j < n:
        c = src[j]
        if c == '\n':
            return None
        if c == '\\':
            j += 2
            continue
        if in_class:
            if c == ']':
                in_class = False
        elif c == '[':
            in_class = True
        elif c == '/':
            j += 1
            while j < n and (src[j].isalpha()):
                j += 1
            return j
        j += 1
    return None


def _scan_js(src):
    segs = []
    i, n = 0, len(src)
    code_start = 0
    while i < n:
        c = src[i]
        if src.startswith('//', i):
            if code_start < i:
                segs.append(('code', code_start, i))
            j = src.find('\n', i)
            j = n if j < 0 else j
            segs.append(('comment', i, j))
            i = code_start = j
            continue
        if src.startswith('/*', i):
            if code_start < i:
                segs.append(('code', code_start, i))
            j = src.find('*/', i + 2)
            j = n if j < 0 else j + 2
            segs.append(('comment', i, j))
            i = code_start = j
            continue
        if c in '"\'`':
            if code_start < i:
                segs.append(('code', code_start, i))
            j = _skip_quoted(src, i, c, allow_multiline=(c == '`'))
            segs.append(('string', i, j))
            i = code_start = j
            continue
        if c == '/':
            # 先试正则；能扫完就当正则（留在 code 段里，不改只报告）
            if _looks_like_regex_start(src, i):
                j = _skip_regex(src, i)
                if j is not None:
                    if code_start < i:
                        segs.append(('code', code_start, i))
                    segs.append(('regex', i, j))
                    i = code_start = j
                    continue
            i += 1
            continue
        i += 1
    if code_start < n:
        segs.append(('code', code_start, n))
    return segs


def scan(src, ext):
    if ext == '.js':
        return _scan_js(src)
    return _scan_java(src)


# ── 单文件处理 ──────────────────────────────────────────────────────────────
def _line_of(src, pos):
    return src.count('\n', 0, pos) + 1


def process_text(src, ext):
    """返回 (new_src, changes, skipped)。

    changes: [{'line','before','after','removed'}]  —— 字符串内部的替换
    skipped: [{'line','text','kind'}]                —— 非字符串区域命中（只报告）
    """
    changes, skipped = [], []
    out = []
    last = 0
    for kind, s, e in scan(src, ext):
        if kind == 'string':
            body = src[s:e]
            # 引号本身不参与：去掉首尾引号再清理
            qlen = 1
            if len(body) >= 2 and body[-1] == body[0]:
                inner, tail = body[qlen:-1], body[-1]
            else:  # 未闭合（例如跨行的 '+' 拼接续行中断）
                inner, tail = body[qlen:], ''
            new_inner = clean_text(inner)
            if new_inner != inner:
                removed = len(inner) - len(new_inner)
                changes.append({
                    'line': _line_of(src, s),
                    'before': inner,
                    'after': new_inner,
                    'removed': removed,
                })
                out.append(src[last:s])
                out.append(body[0] + new_inner + tail)
                last = e
        elif kind in ('code', 'regex', 'comment'):
            if kind == 'comment':
                continue  # 注释整段不动、也不报告
            if GAP.search(src[s:e]):
                # 按行拆开，逐行报告
                pos = s
                for ln in src[s:e].split('\n'):
                    if GAP.search(ln):
                        skipped.append({
                            'line': _line_of(src, pos),
                            'text': ln.strip()[:160],
                            'kind': kind,
                        })
                    pos += len(ln) + 1
    out.append(src[last:])
    return ''.join(out), changes, skipped


def read_file(path):
    raw = open(path, 'rb').read()
    bom = raw[:3] == b'\xef\xbb\xbf'
    if bom:
        raw = raw[3:]
    text = raw.decode('utf-8')
    # 行尾风格
    if '\r\n' in text:
        eol = '\r\n'
    else:
        eol = '\n'
    return text, bom, eol


def write_file(path, text, bom, eol):
    data = text.encode('utf-8')
    if bom:
        data = b'\xef\xbb\xbf' + data
    with open(path, 'wb') as f:
        f.write(data)


def collect_files(targets):
    files = []
    for t in targets:
        p = t if os.path.isabs(t) else os.path.join(ROOT, t)
        if os.path.isfile(p):
            files.append(p)
            continue
        for dirpath, dirnames, filenames in os.walk(p):
            dirnames[:] = sorted(d for d in dirnames if d not in EXCLUDE_DIR_NAMES)
            for fn in sorted(filenames):
                if fn.endswith(EXCLUDE_SUFFIXES):
                    continue
                if fn.endswith('.java') or fn.endswith('.js'):
                    files.append(os.path.join(dirpath, fn))
    # 去重 + 稳定顺序
    seen, out = set(), []
    for f in files:
        k = os.path.normcase(os.path.abspath(f))
        if k in seen:
            continue
        seen.add(k)
        out.append(f)
    return out


def rel(p):
    try:
        return os.path.relpath(p, ROOT).replace('\\', '/')
    except ValueError:
        return p


# ── 主流程 ──────────────────────────────────────────────────────────────────
def main(argv=None):
    ap = argparse.ArgumentParser(
        description='删掉界面文本里汉字之间的多余空格（只在字符串字面量内）。')
    ap.add_argument('--check', action='store_true', help='只报告；有命中 → exit 1（CI 门禁）')
    ap.add_argument('--diff', action='store_true', help='逐条 file:line 前后对照，不写盘')
    ap.add_argument('--only', action='append', default=None,
                    help='只处理这些路径（相对仓库根，可多次给）')
    ap.add_argument('--verbose', action='store_true',
                    help='连带打印非字符串区域（正则/代码）的命中')
    ap.add_argument('--no-backup', action='store_true', help='不生成 .bak')
    args = ap.parse_args(argv)

    targets = args.only if args.only else DEFAULT_TARGETS
    files = collect_files(targets)
    if not files:
        print('!! 没找到任何 .java / .js 文件（targets=%r）' % (targets,))
        return 2

    dry = args.check or args.diff
    total_removed = 0
    changed_files = 0
    skipped_all = []

    for p in files:
        src, bom, eol = read_file(p)
        new, changes, skipped = process_text(src, os.path.splitext(p)[1])
        rp = rel(p)
        if skipped:
            for s in skipped:
                s['file'] = rp
                skipped_all.append(s)
        if not changes:
            continue
        removed = sum(c['removed'] for c in changes)
        total_removed += removed
        changed_files += 1
        print('%-38s %3d 处  删 %4d 个空格' % (rp, len(changes), removed))
        if args.diff or args.verbose:
            for c in changes:
                print('   %s:%d' % (rp, c['line']))
                print('     - %s' % c['before'])
                print('     + %s' % c['after'])
        if not dry:
            if not args.no_backup and not os.path.exists(p + '.bak'):
                with open(p + '.bak', 'wb') as f:
                    f.write(open(p, 'rb').read())
            write_file(p, new, bom, eol)

    if skipped_all:
        print()
        print('非字符串区域命中 %d 行（正则/代码，脚本不改，需人工确认）：' % len(skipped_all))
        for s in skipped_all:
            print('   %s:%d [%s] %s' % (s['file'], s['line'], s['kind'], s['text']))

    print()
    mode = '（仅报告，未改动）' if dry else '已清理'
    print('涉及 %d 个文件，共删 %d 个空格%s' % (changed_files, total_removed, mode))

    if args.check:
        return 1 if (total_removed or skipped_all) else 0
    return 0


if __name__ == '__main__':
    sys.exit(main())
