#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""定位 KSN 各注入点类在 7.0.6 的哪个 dex 里。

smali 版方案需要在具体类的具体方法里插 invoke-static，
所以「类 → dex 编号」这张表是必需品（dex 编号变了就改错文件）。

用法：python locate_points.py [dex目录]
"""
import os
import struct
import sys

TARGETS = [
    'Lcom/chaoxing/mobile/AppApplication;',
    'Lcom/chaoxing/mobile/main/ui/MainTabActivity;',
    'Lcom/chaoxing/mobile/main/branch/AppSettingActivity;',
    'Lcom/chaoxing/study/mine/GeneralSettingsActivity;',
    'Lcom/chaoxing/mobile/settings/SettingsActivity;',
    'Lcom/chaoxing/mobile/settings/about/AboutFragment;',
    'Lcom/chaoxing/mobile/webapp/ui/WebAppViewerActivity;',
    'Lcom/chaoxing/mobile/webapp/ui/WebAppCommonViewer;',
    'Lcom/chaoxing/mobile/webapp/ui/WebAppViewerFragment;',
    'Lcom/chaoxing/mobile/webapp/ui/WebAppCommonViewerFragment;',
    'Lcom/chaoxing/study/account/LoginActivity;',
    'Lbin/mt/signature/KillerApplication485;',
]


def read_dex_classes(path):
    """解析 dex header + class_defs，返回 class descriptor 列表。

    注意：class_def_item.class_idx 是 **type_ids 的下标**，不是 string_ids 的。
    要 class_idx → type_ids[class_idx] → string_ids[descriptor_idx] 走两步。
    直接拿 class_idx 当 string 下标会读到不相干的字符串（表现为一堆假重复类）。
    """
    with open(path, 'rb') as f:
        d = f.read()
    if d[:4] != b'dex\n':
        return []
    sids_size, sids_off = struct.unpack_from('<II', d, 0x38)
    tids_size, tids_off = struct.unpack_from('<II', d, 0x40)
    cdefs_size, cdefs_off = struct.unpack_from('<II', d, 0x60)

    def string_at(idx):
        if idx >= sids_size:
            raise IndexError(idx)
        off = struct.unpack_from('<I', d, sids_off + idx * 4)[0]
        p = off
        while d[p] & 0x80:          # uleb128 utf16 长度
            p += 1
        p += 1
        end = d.index(b'\x00', p)
        return d[p:end].decode('utf-8', 'replace')

    out = []
    for i in range(cdefs_size):
        base = cdefs_off + i * 32
        class_idx = struct.unpack_from('<I', d, base)[0]
        if class_idx >= tids_size:
            continue
        desc_idx = struct.unpack_from('<I', d, tids_off + class_idx * 4)[0]
        try:
            out.append(string_at(desc_idx))
        except Exception:
            pass
    return out


def main():
    # 默认指向本工作区自己的 dex 目录（脚本在 tools/ 下，往上两级是工作区根）
    here = os.path.dirname(os.path.abspath(__file__))
    default_dexdir = os.path.join(os.path.dirname(here), 'dumps', '7.0.6', 'dex')
    dexdir = sys.argv[1] if len(sys.argv) > 1 else default_dexdir
    files = [f for f in os.listdir(dexdir) if f.endswith('.dex')]

    def num(f):
        core = f[len('classes'):-len('.dex')]
        return int(core) if core.isdigit() else 1

    files.sort(key=num)

    where = {}
    counts = {}
    for f in files:
        cls = set(read_dex_classes(os.path.join(dexdir, f)))
        counts[f] = len(cls)
        for t in TARGETS:
            if t in cls:
                where.setdefault(t, []).append(f)

    print('== dex class 数 ==')
    for f in files:
        print('  %-16s %6d' % (f, counts[f]))

    print('\n== KSN 注入点 → dex ==')
    for t in TARGETS:
        hit = where.get(t)
        name = t[1:-1].replace('/', '.')
        if hit:
            print('  %-62s %s' % (name, ', '.join(hit)))
        else:
            print('  %-62s <未找到>' % name)

    # 重复类检测（脱壳包不应该有）
    print('\n== 跨 dex 重复类检测 ==')
    seen = {}
    dup = 0
    for f in files:
        for c in read_dex_classes(os.path.join(dexdir, f)):
            if c in seen:
                dup += 1
            else:
                seen[c] = f
    print('  重复类: %d （应为 0）' % dup)


if __name__ == '__main__':
    main()
