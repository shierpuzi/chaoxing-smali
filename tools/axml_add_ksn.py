#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""往二进制 AndroidManifest.xml 的 <application> 里追加 KSN 自己的组件。

学通官方 manifest 不会声明 com.ka.ksn.* 的 Activity/Service，
KSN 设置页、引导页、定位选点、签到页、常驻服务就起不来。

qcxs 那套脚本只能「替换字符串 / 删除 provider」，不会新增元素。
这里按 AXML 规范从头重组整个文档：
  1) 解析所有 chunk（保留 namespace / 元素 / 文本顺序）
  2) 在 </application> 之前插入新组件（START+END 成对）
  3) 统一重建 string pool 与 resource-map
  4) node / parent 用自增 id（AXML 里只要求唯一，不要求等于偏移）

自检：输出后一定用 aapt2 dump xmltree 验一遍再打包。
"""
import argparse
import struct
import sys

T_STRING_POOL = 0x0001
T_XML = 0x0003
T_RESMAP = 0x0180
T_START_NS = 0x0100
T_END_NS = 0x0101
T_START_EL = 0x0102
T_END_EL = 0x0103
T_CDATA = 0x0104

NONE = 0xFFFFFFFF
ANDROID_NS = 'http://schemas.android.com/apk/res/android'

# android: 属性固定 res id（frameworks/base/core/res/res/values/public.xml）
A_NAME = 0x01010003
A_EXPORTED = 0x01010010
A_CONFIG_CHANGES = 0x0101001F
A_LABEL = 0x01010001
A_PROCESS = 0x01010011
A_THEME = 0x01010000
A_LAUNCH_MODE = 0x0101001D
A_DIRECT_BOOT = 0x0101053B

ATTR_ID = {
    'name': A_NAME, 'exported': A_EXPORTED, 'configChanges': A_CONFIG_CHANGES,
    'label': A_LABEL, 'process': A_PROCESS, 'theme': A_THEME,
    'launchMode': A_LAUNCH_MODE, 'directBootAware': A_DIRECT_BOOT,
}

CONFIG_ALL = 0xFFFFFFFF
TYPE_REF = 0x01
TYPE_STRING = 0x03
TYPE_INT_DEC = 0x10
TYPE_INT_HEX = 0x11
TYPE_INT_BOOLEAN = 0x12

# (标签, 类名, [(属性名, 类型, 值)])
COMPONENTS = [
    ('activity', 'com.ka.ksn.KsnOnboard', [
        ('exported', TYPE_INT_BOOLEAN, 0),
        ('configChanges', TYPE_INT_HEX, CONFIG_ALL),
    ]),
    ('activity', 'com.ka.ksn.KsnSettingsActivity', [
        ('exported', TYPE_INT_BOOLEAN, 0),
        ('configChanges', TYPE_INT_HEX, CONFIG_ALL),
    ]),
    ('activity', 'com.ka.ksn.KsnLocPicker', [
        ('exported', TYPE_INT_BOOLEAN, 0),
        ('configChanges', TYPE_INT_HEX, CONFIG_ALL),
    ]),
    ('activity', 'com.ka.ksn.KsnSignPage', [
        ('exported', TYPE_INT_BOOLEAN, 0),
        ('configChanges', TYPE_INT_HEX, CONFIG_ALL),
    ]),
    ('service', 'com.ka.ksn.KsnMonitorService', [
        ('exported', TYPE_INT_BOOLEAN, 0),
    ]),
]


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
            n = d[p]
            p += 2 if n & 0x80 else 1
            n = d[p]
            if n & 0x80:
                n = ((n & 0x7f) << 8) | d[p + 1]
                p += 2
            else:
                p += 1
            out.append(d[p:p + n].decode('utf-8', 'replace'))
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
            n16, n8 = len(s), len(b)
            data += struct.pack('<BB', (n16 >> 8) | 0x80, n16 & 0xff) if n16 > 0x7f \
                else struct.pack('<B', n16)
            data += struct.pack('<BB', (n8 >> 8) | 0x80, n8 & 0xff) if n8 > 0x7f \
                else struct.pack('<B', n8)
            data += b + b'\x00'
        else:
            b = s.encode('utf-16-le')
            n = len(b) // 2
            data += struct.pack('<HH', ((n >> 16) & 0x7fff) | 0x8000, n & 0xffff) if n > 0x7fff \
                else struct.pack('<H', n)
            data += b + b'\x00\x00'
    while len(data) % 4:
        data += b'\x00'
    hsize = 28
    strings_start = hsize + 4 * len(strings)
    total = strings_start + len(data)
    flags = 0x100 if utf8 else 0x000
    hdr = struct.pack('<HHIIIIII', T_STRING_POOL, hsize, total,
                      len(strings), 0, flags, strings_start, 0)
    return hdr + b''.join(struct.pack('<I', o) for o in offsets) + bytes(data)


def build_resmap(ids):
    if not ids:
        return b''
    return struct.pack('<HHI', T_RESMAP, 8, 8 + 4 * len(ids)) + \
        b''.join(struct.pack('<I', i) for i in ids)


class Doc:
    """把整个 AXML 解析成「字符串索引 + 元素树」，全部用索引操作，重建时统一映射。"""

    def __init__(self, src):
        self.raw = open(src, 'rb').read()
        if u16(self.raw, 0) != T_XML:
            sys.exit('不是 AXML')
        self.pool = read_pool(self.raw, 8)
        self.strings = list(self.pool['strings'])
        rest_start = 8 + self.pool['size']
        self.chunks = []          # [(type, payload_struct)]
        self.old_ids = []
        off = rest_start
        while off + 8 <= len(self.raw):
            t = u16(self.raw, off)
            sz = u32(self.raw, off + 4)
            if sz < 8 or off + sz > len(self.raw):
                break
            blob = self.raw[off:off + sz]
            if t == T_RESMAP:
                n = (sz - 8) // 4
                self.old_ids = list(struct.unpack_from('<%dI' % n, self.raw, off + 8))
            else:
                self.chunks.append((t, blob))
            off += sz

    def sidx(self, s):
        try:
            return self.strings.index(s)
        except ValueError:
            self.strings.append(s)
            return len(self.strings) - 1

    # ---------- 解析 START_ELEMENT 便于定位 ----------
    @staticmethod
    def start_info(blob, strings):
        hs = u16(blob, 2)
        ext = hs
        ns = u32(blob, ext)
        name = u32(blob, ext + 4)
        a_start = u16(blob, ext + 8)
        a_size = u16(blob, ext + 10)
        a_count = u16(blob, ext + 12)
        attrs = []
        for i in range(a_count):
            a = ext + a_start + i * a_size
            an = u32(blob, a + 4)
            raw = u32(blob, a + 8)
            dtype = blob[a + 15]
            dat = u32(blob, a + 16)
            attrs.append((u32(blob, a), an, raw, dtype, dat))
        return (strings[name] if name < len(strings) else ''), attrs


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--src', required=True)
    ap.add_argument('--out', required=True)
    args = ap.parse_args()

    doc = Doc(args.src)
    S = doc.strings

    # 1) 先把所有要用的字符串登记好（在重建 pool 之前）
    ns_uri = doc.sidx(ANDROID_NS)
    elem_tag = {}
    cls_idx = {}
    attr_name = {}
    for tag, cls, extra in COMPONENTS:
        elem_tag[tag] = doc.sidx(tag)
        cls_idx[cls] = doc.sidx(cls)
        attr_name[cls] = doc.sidx('name')
        for an, at, av in extra:
            doc.sidx(an)

    # 2) 定位 </application>
    depth = 0
    app_depth = None
    app_end_pos = None
    for i, (t, blob) in enumerate(doc.chunks):
        if t == T_START_EL:
            nm, _ = Doc.start_info(blob, S)
            if nm == 'application' and app_depth is None:
                app_depth = depth
            depth += 1
        elif t == T_END_EL:
            depth -= 1
            if app_depth is not None and depth == app_depth and app_end_pos is None:
                app_end_pos = i
                break
    if app_end_pos is None:
        sys.exit('找不到 </application>')

    # 3) 造新组件的 chunk（node/parent 用自增 id，AXML 只要求唯一）
    #    注意 AXML 的 ResXMLTree_node 头固定 16 字节：
    #      [0:2]type [2:4]headerSize(=16) [4:8]size [8:12]lineNumber [12:16]comment
    #    元素自身的 ns/name/属性表从 headerSize 之后开始。
    #    写 headerSize=20 会让 parse 把 ns 字段当 size 区，整段错位（实测直接丢元素）。
    new_chunks = []
    next_node = 1
    for tag, cls, extra in COMPONENTS:
        parent = next_node
        child = next_node + 1
        next_node += 2

        attrs = []
        # android:name = 类名（type=STRING，data/raw 都指向同一个 string）
        attrs.append((ns_uri, attr_name[cls], cls_idx[cls], TYPE_STRING, cls_idx[cls]))
        for an, at, av in extra:
            attrs.append((ns_uri, doc.sidx(an), NONE, at, av))

        # START_ELEMENT
        # 正确的 ResXMLTree_attrExt 布局（相对 chunk 起点）：
        #   +0 type(2) +2 headerSize(2)=16 +4 size(4) +8 lineNumber(4) +12 comment(4)
        #   +16 ns(4) +20 name(4)
        #   +24 attributeStart(2) +26 attributeSize(2) +28 attributeCount(2)
        #   +30 idIndex(2) +32 classIndex(2) +34 styleIndex(2)
        #   +36 属性表（每项 20 字节：ns(4) name(4) rawValue(4) valueSize(2) res0(1) type(1) data(4)）
        # 注意 START_ELEMENT 没有 child/parent 字段（那是 END_ELEMENT / node 头的概念），
        # 早先在这里塞 child+parent 会把 ns/name 整体顶偏，aapt 直接丢元素。
        ext = bytearray()
        # 元素自身的 ns 必须是 NONE —— 只有「属性」才带命名空间。
        # 填 android uri 会让元素变成 <android:activity>，系统按无前缀标签匹配就找不到。
        ext += struct.pack('<II', NONE, elem_tag[tag])                       # ns, name
        ext += struct.pack('<HHHHHH', 20, 20, len(attrs), 0, 0, 0)           # attrStart,attrSize,count,id,class,style
        for ns, nm, raw, dt, dat in attrs:
            ext += struct.pack('<III', ns, nm, raw)
            ext += struct.pack('<HB', 8, 0)
            ext += struct.pack('<B', dt)
            ext += struct.pack('<I', dat)
        body = bytes(ext)
        total = 16 + len(body)
        new_chunks.append((T_START_EL,
                           struct.pack('<HHIII', T_START_EL, 16, total, 1, NONE) + body))

        # END_ELEMENT：+16 ns(4) +20 name(4)
        body = struct.pack('<II', NONE, elem_tag[tag])
        total = 16 + len(body)
        new_chunks.append((T_END_EL,
                           struct.pack('<HHIII', T_END_EL, 16, total, 1, NONE) + body))

    # 4) 重建 resmap：保留原有映射 + 给新用到的 android 属性补 res id
    ids = [0] * len(S)
    for i, v in enumerate(doc.old_ids):
        if i < len(ids):
            ids[i] = v
    for i, s in enumerate(S):
        if ids[i] == 0 and s in ATTR_ID:
            ids[i] = ATTR_ID[s]
    while ids and ids[-1] == 0:
        ids.pop()
    resmap = build_resmap(ids)

    # 5) 组装：pool + resmap + 原有 chunk（在 </application> 前插入新组件）
    body = bytearray(resmap)
    for i, (t, blob) in enumerate(doc.chunks):
        if i == app_end_pos:
            for _, nb in new_chunks:
                body += nb
        body += blob

    new_pool = build_pool(S, doc.pool['utf8'])
    header = bytearray(8)
    struct.pack_into('<HH', header, 0, T_XML, 8)
    struct.pack_into('<I', header, 4, 8 + len(new_pool) + len(body))
    open(args.out, 'wb').write(bytes(header) + new_pool + bytes(body))
    print('[+] %s  %d bytes  +%d 组件  pool=%d resmap=%d'
          % (args.out, 8 + len(new_pool) + len(body), len(COMPONENTS),
             len(S), len(ids)))


if __name__ == '__main__':
    main()
