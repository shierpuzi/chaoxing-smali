# -*- coding: utf-8 -*-
"""去掉「界面文本」里的汉字间多余空格。

范围（按用户要求）：只改用户能看到的文本
  - Toast.makeText
  - KsnNotify.post / Notification 标题正文
  - setText / setHint / setTitle / setMessage / new TextView(...)

**不改**：
  - Log.i / Log.w / Log.e 里的日志（只开发者看，改了没意义还动了大片代码）
  - 代码注释
  - 任何非字符串位置

规则：只在字符串字面量内部，把「汉字 + 一个或多个空格 + 汉字」之间的空格删掉。
标点（，。·、）两侧的空格也一并处理，因为那会让中文排版更怪。

用法：
    python tools/fix_cjk_spacing.py --check   # 只报告
    python tools/fix_cjk_spacing.py           # 就地改写
"""
import glob
import os
import re
import sys

ROOT = r'D:\text\chaoxing-smali\KSNStudy\src\com\ka\ksn'

# 汉字 + 空格 + 汉字（含标点相邻的情况）
CJK = r'\u4e00-\u9fa5'
GAP = re.compile(u'([%s]) +([%s])' % (CJK, CJK))
# 汉字/标点 与中文标点之间的空格
PUNCT_GAP = re.compile(u'([%s，。、；：！？（）「」]) +([%s，。、；：！？（）「」])' % (CJK, CJK))

UI_CALL = re.compile(
    r'Toast\.makeText|KsnNotify\.post|NotificationCompat|'
    r'\.setText\(|\.setHint\(|\.setTitle\(|\.setMessage\(|new TextView\(|'
    r'setPositiveButton|setNegativeButton|setNeutralButton|setSingleChoiceItems'
)


def strip_comments_keep_strings(src):
    """把注释替换成空格（保留换行与列宽），字符串内容原样保留。"""
    out = []
    i, n, state = 0, len(src), 'code'
    while i < n:
        c = src[i]
        if state == 'code':
            if src.startswith('//', i):
                state, out, i = 'line', out + [' ', ' '], i + 2
                continue
            if src.startswith('/*', i):
                state, out, i = 'block', out + [' ', ' '], i + 2
                continue
            if c == '"':
                state = 'str'
            elif c == "'":
                state = 'char'
            out.append(c)
            i += 1
            continue
        if state == 'line':
            if c == '\n':
                state = 'code'
                out.append(c)
            else:
                out.append(' ')
            i += 1
            continue
        if state == 'block':
            if src.startswith('*/', i):
                state, out, i = 'code', out + [' ', ' '], i + 2
                continue
            out.append('\n' if c == '\n' else ' ')
            i += 1
            continue
        if state == 'str':
            if c == '\\':
                out.append(src[i:i + 2])
                i += 2
                continue
            if c == '"':
                state = 'code'
            out.append(c)
            i += 1
            continue
        if state == 'char':
            if c == '\\':
                out.append(src[i:i + 2])
                i += 2
                continue
            if c == "'":
                state = 'code'
            out.append(c)
            i += 1
            continue
    return ''.join(out)


def clean_text(t):
    """去掉中文之间多余的空格。反复替换直到不再变化（处理「已 暂 停 答 题」多点连续）。"""
    prev = None
    while prev != t:
        prev = t
        t = GAP.sub(r'\1\2', t)
        t = PUNCT_GAP.sub(r'\1\2', t)
    return t


def transform_strings(code_line, orig_line):
    """对一行代码：只在「UI 调用涉及的行」上，替换字符串字面量内部的内容。

    code_line 是剥了注释的版本（用于定位字符串），orig_line 是原始行（用于产出）。
    两者列宽一一对应，所以可以按位置对齐。
    """
    if not UI_CALL.search(code_line):
        return orig_line, 0

    # 找出 code_line 里每个字符串字面量的 (start, end)
    spans = []
    i = 0
    while i < len(code_line):
        if code_line[i] == '"':
            j = i + 1
            while j < len(code_line):
                if code_line[j] == '\\':
                    j += 2
                    continue
                if code_line[j] == '"':
                    break
                j += 1
            spans.append((i, j))
            i = j + 1
        else:
            i += 1

    if not spans:
        return orig_line, 0

    count = 0
    out = orig_line
    # 从后往前替换，避免位置漂移
    for s, e in reversed(spans):
        inner = out[s + 1:e]
        new_inner = clean_text(inner)
        if new_inner != inner:
            changed = len(inner) - len(new_inner)
            count += changed
            out = out[:s + 1] + new_inner + out[e:]
    return out, count


def main():
    check = '--check' in sys.argv
    total_sites = 0
    total_chars = 0
    files = 0

    for p in sorted(glob.glob(os.path.join(ROOT, '*.java'))):
        src = open(p, encoding='utf-8').read()
        orig_lines = src.split('\n')
        code_lines = strip_comments_keep_strings(src).split('\n')
        if len(orig_lines) != len(code_lines):
            print('!! 行数不一致，跳过:', os.path.basename(p))
            continue

        new_lines = []
        fcount = 0
        for code_ln, orig_ln in zip(code_lines, orig_lines):
            fixed, n = transform_strings(code_ln, orig_ln)
            new_lines.append(fixed)
            if n:
                fcount += n
        if fcount:
            files += 1
            total_sites += fcount
            print('%-28s 删掉 %d 个多余空格' % (os.path.basename(p), fcount))
            if not check:
                open(p, 'w', encoding='utf-8', newline='').write('\n'.join(new_lines))

    print()
    print('涉及 %d 个文件，共 %d 处空格%s' % (files, total_sites,
                                            '（仅报告，未改动）' if check else '已清理'))


if __name__ == '__main__':
    main()
