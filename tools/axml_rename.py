#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""AXML 精确改写器 —— 只改「指定的那几个属性值」，不碰类名、不碰资源表。

为什么不能用简单字符串替换：
  学通 manifest 里 `com.chaoxing.mobile.` 出现 700+ 次，其中 99% 是**类名**
  （com.chaoxing.mobile.activity.SplashActivity 之类）。全局替换会把类名一起改掉，
  App 起来就是 ClassNotFoundException。真正需要改的只有：
    - <manifest package="...">
    - android:authorities（Provider 的唯一标识，同证书应用装两个才不冲突）
    - 自定义 <permission android:name="...">、对应 uses-permission
    - android:taskAffinity
    - 少数 SDK 用包名做 key 的 meta-data

做法：解析 AXML → 找到这些属性 → 只改它指向的 string pool 条目 →
重建 string pool（AXML 内部用 string index 引用，重建后其它 chunk 顺移是安全的）。

用法：
  python axml_rename.py --src in.xml --out out.xml --old com.chaoxing.mobile --new com.chaoxing.mobile.ksn
  python axml_rename.py --src in.xml --out out.xml --list     # 只列出将被修改的字符串
"""
import argparse
import struct
import sys

RES_STRING_POOL_TYPE = 0x0001
RES_XML_TYPE = 0x0003
RES_XML_RESOURCE_MAP_TYPE = 0x0180
RES_XML_START_ELEMENT_TYPE = 0x0102
RES_XML_END_ELEMENT_TYPE = 0x0103

ATTR_AUTHORITIES = 'authorities'
ATTR_NAME = 'name'
ATTR_TASK_AFFINITY = 'taskAffinity'
ATTR_ID = 'id'
ATTR_TARGET_PACKAGE = 'targetPackage'

# 这些元素上的 android:name 是「自定义权限」，需要跟着包名改
PERMISSION_ELEMS = ('permission', 'permission-tree', 'permission-group',
                    'uses-permission', 'uses-permission-sdk-23')


def u16(d, o):
    return struct.unpack_from('<H', d, o)[0]


def u32(d, o):
    return struct.unpack_from('<I', d, o)[0]


def read_pool(d, off):
    hsize = u16(d, off + 2)
    size = u32(d, off + 4)
    count = u32(d, off + 8)
    flags = u32(d, off + 16)
    strings_start = u32(d, off + 20)
    utf8 = bool(flags & 0x100)
    offsets = struct.unpack_from('<%dI' % count, d, off + hsize)
    base = off + strings_start
    out = []
    for so in offsets:
        p = base + so
        if utf8:
            # utf8: 先一个/两个字节的 utf16 长度，再 utf8 长度，再数据
            n16 = d[p]
            p += 2 if n16 & 0x80 else 1
            n8 = d[p]
            if n8 & 0x80:
                n8 = ((n8 & 0x7f) << 8) | d[p + 1]
                p += 2
            else:
                p += 1
            out.append(d[p:p + n8].decode('utf-8', 'replace'))
        else:
            n = u16(d, p)
            p += 2
            if n & 0x8000:
                n = ((n & 0x7fff) << 16) | u16(d, p)
                p += 2
            out.append(d[p:p + n * 2].decode('utf-16-le', 'replace'))
    return {'strings': out, 'size': size, 'utf8': utf8}


def build_pool(strings, utf8):
    data = bytearray()
    offsets = []
    for s in strings:
        offsets.append(len(data))
        if utf8:
            b = s.encode('utf-8')
            n16 = len(s)
            n8 = len(b)
            if n16 > 0x7f:
                data += struct.pack('<BB', (n16 >> 8) | 0x80, n16 & 0xff)
            else:
                data += struct.pack('<B', n16)
            if n8 > 0x7f:
                data += struct.pack('<BB', (n8 >> 8) | 0x80, n8 & 0xff)
            else:
                data += struct.pack('<B', n8)
            data += b + b'\x00'
        else:
            b = s.encode('utf-16-le')
            n = len(b) // 2
            if n > 0x7fff:
                data += struct.pack('<HH', ((n >> 16) & 0x7fff) | 0x8000, n & 0xffff)
            else:
                data += struct.pack('<H', n)
            data += b + b'\x00\x00'
    while len(data) % 4:
        data += b'\x00'
    hsize = 28
    strings_start = hsize + 4 * len(strings)
    total = strings_start + len(data)
    flags = 0x100 if utf8 else 0x000
    hdr = struct.pack('<HHIIIIII', RES_STRING_POOL_TYPE, hsize, total,
                      len(strings), 0, flags, strings_start, 0)
    return hdr + b''.join(struct.pack('<I', o) for o in offsets) + bytes(data)


def chunk_list(d, start, end):
    out = []
    off = start
    while off + 8 <= end:
        t = u16(d, off)
        sz = u32(d, off + 4)
        if sz < 8 or off + sz > end:
            break
        out.append((off, sz, t))
        off += sz
    return out


def elem(d, off, strings):
    """解析一个 START_ELEMENT，返回 (元素名, [(属性名, raw_idx, type, data)])"""
    hs = u16(d, off + 2)
    ext = off + hs
    name_idx = u32(d, ext + 4)
    a_start = u16(d, ext + 8)
    a_size = u16(d, ext + 10)
    a_count = u16(d, ext + 12)
    attrs = []
    for i in range(a_count):
        a = ext + a_start + i * a_size
        an = u32(d, a + 4)
        raw = u32(d, a + 8)
        dtype = d[a + 15]
        dat = u32(d, a + 16)
        aname = strings[an] if an < len(strings) else ''
        attrs.append((aname, raw if raw != 0xFFFFFFFF else None, dtype, dat))
    return (strings[name_idx] if name_idx < len(strings) else ''), attrs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--src', required=True)
    ap.add_argument('--out')
    ap.add_argument('--old', default='com.chaoxing.mobile')
    ap.add_argument('--new', default='com.chaoxing.mobile.ksn')
    ap.add_argument('--list', action='store_true')
    ap.add_argument('--no-permissions', action='store_true',
                    help='不改自定义权限（权限名沿用原包，避免与已安装的官方包声明冲突）')
    args = ap.parse_args()

    d = open(args.src, 'rb').read()
    if u16(d, 0) != RES_XML_TYPE:
        sys.exit('不是 AXML')
    pool_off = 8
    pool = read_pool(d, pool_off)
    strings = pool['strings']
    rest_start = pool_off + pool['size']
    rest = bytearray(d[rest_start:])

    # 先收集 resource-map（属性名用的是 res id 时，池里是空串或有名字）
    chunks = chunk_list(d, rest_start, len(d))

    targets = set()      # 要改写的 string index
    report = []

    # 1) <manifest package="...">
    for off, sz, t in chunks:
        if t != RES_XML_START_ELEMENT_TYPE:
            continue
        nm, attrs = elem(d, off, strings)
        if nm == 'manifest':
            for aname, raw, dtype, dat in attrs:
                # package 属性没有命名空间前缀，属性名就是 "package"
                if aname == 'package' and raw is not None and raw < len(strings):
                    targets.add(raw)
                    report.append(('manifest@package', strings[raw]))
            break

    # 2) 逐个元素找 authorities / taskAffinity / 自定义权限 name
    for off, sz, t in chunks:
        if t != RES_XML_START_ELEMENT_TYPE:
            continue
        nm, attrs = elem(d, off, strings)
        for aname, raw, dtype, dat in attrs:
            if raw is None or raw >= len(strings):
                continue
            val = strings[raw]
            if aname == ATTR_AUTHORITIES:
                if val == args.old or val.startswith(args.old + '.'):
                    targets.add(raw)
                    report.append(('<%s> authorities' % nm, val))
            elif aname == ATTR_TASK_AFFINITY:
                if val == args.old or val.startswith(args.old + '.'):
                    targets.add(raw)
                    report.append(('<%s> taskAffinity' % nm, val))
            elif aname == ATTR_NAME and nm in PERMISSION_ELEMS and not args.no_permissions:
                if val == args.old or val.startswith(args.old + '.'):
                    targets.add(raw)
                    report.append(('<%s> permission' % nm, val))

    # 3) 已有字符串里「恰好等于包名」的那些（provider authorities 常复用同一条）
    for i, s in enumerate(strings):
        if s == args.old:
            targets.add(i)

    if args.list:
        for i in sorted(targets):
            print('%5d  %s' % (i, strings[i]))
        print('--- total %d strings will be rewritten ---' % len(targets))
        return

    if not args.out:
        sys.exit('需要 --out')

    for i in sorted(targets):
        s = strings[i]
        if s == args.old:
            strings[i] = args.new
        elif s.startswith(args.old + '.'):
            strings[i] = args.new + s[len(args.old):]

    new_pool = build_pool(strings, pool['utf8'])
    header = bytearray(d[:8])
    body = new_pool + bytes(rest)
    struct.pack_into('<I', header, 4, 8 + len(body))
    open(args.out, 'wb').write(bytes(header) + body)

    print('[i] 改写 %d 条字符串' % len(targets))
    for tag, v in report[:40]:
        print('    %-24s %s' % (tag, v))
    if len(report) > 40:
        print('    … 其余 %d 条' % (len(report) - 40))
    print('[+] %s  %d bytes' % (args.out, len(header) + len(body)))


if __name__ == '__main__':
    main()
