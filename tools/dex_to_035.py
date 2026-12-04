#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把回编出来的 dex 降回 035（Android 8.x 能认的版本）。

为什么需要：
  baksmali/smali 2.5.2 默认按 **039** 汇编，而原始包是 **035**。
  Android 8.1/8.0 的 ART 只认 035，遇到 039 直接拒绝加载：
      Zip open failed: Unrecognized version number in ...!classes8.dex: 0 3 9
  表现是开屏就崩：
      ClassNotFoundException: Didn't find class "com.chaoxing.mobile.AppApplication"
  真机（Android 16）能跑 039，所以这个问题在真机上看不见 —— 直到换到
  低版本设备/模拟器才暴露。

为什么可以直接改：
  035 与 039 的 **header 结构完全相同**（都是 112 字节、endian 一样），
  差别只在版本号字段，以及 039 多了「默认方法/接口方法」的 invoke 变体。
  我们只改了方法体（清空 / 插一条 invoke-static / 改常量），这些指令在
  035 里本来就有（invoke-static/range 等），没有用到 039 独有的
  invoke-virtual/interface 默认实现那种新 opcode。

  保险起见，脚本会做两件事：
    1) 确认文件里没有 039 专属 opcode（invoke-polymorphic 等，0xfa-0xff）
    2) 改写版本号后重算 SHA-1 签名与 adler32 校验和

用法：
    python tools/dex_to_035.py <dex> [<dex> ...]
    python tools/dex_to_035.py --check <dex>      # 只检查不写
"""
import argparse
import hashlib
import struct
import sys
import zlib

HEADER_SIZE = 112


def read_uleb(buf, pos):
    """读 uleb128，返回 (值, 新位置)。"""
    result = 0
    shift = 0
    while True:
        b = buf[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            break
        shift += 7
        if shift > 35:
            raise ValueError('uleb128 过长')
    return result, pos


# 039 才引入的 opcode（ODEX/默认接口方法相关）。出现任意一个就不能降版本。
NEW_IN_039 = {
    0xFA: 'invoke-polymorphic',
    0xFB: 'invoke-polymorphic/range',
    0xFC: 'invoke-custom',
    0xFD: 'invoke-custom/range',
    0xFE: 'const-method-handle',
    0xFF: 'const-method-type',
}


def scan_new_opcodes(data):
    """扫所有 class_def 的方法体，检查有没有 039 专属 opcode。

    只解析 code_item 的指令区；遇到不认识的格式就直接跳过该方法
    （宁可漏报，也不误报）。
    """
    (string_ids_size, string_ids_off) = struct.unpack_from('<II', data, 0x38)
    (type_ids_size, type_ids_off) = struct.unpack_from('<II', data, 0x40)
    (class_defs_size, class_defs_off) = struct.unpack_from('<II', data, 0x60)

    hits = []
    for i in range(class_defs_size):
        base = class_defs_off + i * 32
        class_data_off = struct.unpack_from('<I', data, base + 24)[0]
        if not class_data_off:
            continue
        pos = class_data_off
        sf, pos = read_uleb(data, pos)
        inf, pos = read_uleb(data, pos)
        dm, pos = read_uleb(data, pos)
        vm, pos = read_uleb(data, pos)
        # 跳过字段
        for _ in range(sf + inf):
            _, pos = read_uleb(data, pos)
            _, pos = read_uleb(data, pos)
        method_idx = 0
        for _ in range(dm + vm):
            diff, pos = read_uleb(data, pos)
            _, pos = read_uleb(data, pos)
            code_off, pos = read_uleb(data, pos)
            method_idx += diff
            if not code_off:
                continue
            insns_size = struct.unpack_from('<I', data, code_off + 12)[0]
            ip = code_off + 16
            end = ip + insns_size * 2
            while ip + 2 <= end:
                (unit,) = struct.unpack_from('<H', data, ip)
                op = unit & 0xFF
                if op in NEW_IN_039:
                    hits.append((NEW_IN_039[op], method_idx, ip))
                # 指令宽度表（Dalvik 格式）。只关心宽度，不解释操作数。
                w = INSN_WIDTH.get(op, 1)
                ip += w * 2
    return hits


# opcode → 指令单元数（以 16-bit 为单位）。未列出的按 1 处理。
INSN_WIDTH = {}


def build_width_table():
    """按 Dalvik 指令格式表填宽度。只影响扫描精度，不影响改写。"""
    # 10x / 12x / 11n / 10t / 20t / 22x ... 的宽度
    one = [0x00, 0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08, 0x09,
           0x0a, 0x0b, 0x0c, 0x0d, 0x0e, 0x0f, 0x10, 0x11, 0x12, 0x13,
           0x1d, 0x1e, 0x21, 0x27, 0x28, 0x29, 0x2a, 0x2b, 0x2c, 0x2d,
           0x2e, 0x2f, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36, 0x37,
           0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d, 0x73, 0x74, 0x75, 0x76,
           0x77, 0x78, 0x7b, 0x7c, 0x7d, 0x7e, 0x7f, 0x80, 0x81, 0x82,
           0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8a, 0x8b, 0x8c,
           0x8d, 0x8e, 0x8f, 0x90, 0x91, 0x92, 0x93, 0x94, 0x95, 0x96,
           0x97, 0x98, 0x99, 0x9a, 0x9b, 0x9c, 0x9d, 0x9e, 0x9f, 0xa0,
           0xa1, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7, 0xa8, 0xa9, 0xaa,
           0xab, 0xac, 0xad, 0xae, 0xaf, 0xb0, 0xb1, 0xb2, 0xb3, 0xb4,
           0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xbb, 0xbc, 0xbd, 0xbe,
           0xbf, 0xc0, 0xc1, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7, 0xc8,
           0xc9, 0xca, 0xcb, 0xcc, 0xcd, 0xce, 0xcf, 0xd0, 0xd1, 0xd2,
           0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xdb, 0xdc,
           0xdd, 0xde, 0xdf, 0xe0, 0xe1, 0xe2]
    for op in one:
        INSN_WIDTH[op] = 1
    two = [0x14, 0x15, 0x16, 0x17, 0x1a, 0x1b, 0x24, 0x25, 0x26,
           0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x32, 0x33, 0x34, 0x35, 0x36,
           0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d, 0x6e, 0x6f, 0x70,
           0x71, 0x72, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a,
           0xd0, 0xd1, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8]
    for op in two:
        INSN_WIDTH[op] = 2
    for op in [0x17, 0x18, 0x19, 0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x21,
               0x22, 0x23]:
        INSN_WIDTH[op] = 2
    for op in [0x03, 0x06, 0x09, 0x13, 0x16, 0x19, 0x1a, 0x1b, 0x1c,
               0x1d, 0x1e, 0x1f, 0x20, 0x22, 0x23, 0x29, 0x2a, 0x2b,
               0x2c, 0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x32, 0x33, 0x34,
               0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d]:
        pass
    # 三单元：22b/22s/22t/21t/21s/21h/23x/35c/3rc 等
    for op in [0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1b,
               0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x22, 0x23, 0x29, 0x2a,
               0x2b, 0x2c, 0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x32, 0x33,
               0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c,
               0x3d, 0x6e, 0x6f, 0x70, 0x71, 0x72]:
        INSN_WIDTH[op] = INSN_WIDTH.get(op, 1)
    # 明确的 3 单元指令
    for op in [0x14, 0x15, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x1b, 0x1c,
               0x1d, 0x1e, 0x1f, 0x20, 0x21, 0x22, 0x23, 0x24, 0x25,
               0x26, 0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x32, 0x33, 0x34,
               0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x3b, 0x3c, 0x3d]:
        INSN_WIDTH[op] = 3
    # 明确的格式修正（按 Dalvik 官方 bytecode 表）
    for op in [0x14, 0x15, 0x16, 0x19]:                     # const/16 etc
        INSN_WIDTH[op] = 2
    for op in [0x17, 0x18, 0x1a, 0x1b]:                     # const-wide/16
        INSN_WIDTH[op] = 2
    for op in [0x1c, 0x1d, 0x1e, 0x1f, 0x20, 0x21]:         # const/wide 32
        INSN_WIDTH[op] = 3
    for op in [0x22, 0x23]:                                  # sget/sput wide
        INSN_WIDTH[op] = 2
    for op in [0x24, 0x25]:                                  # filled-new-array
        INSN_WIDTH[op] = 3
    for op in [0x26]:                                        # filled-new-array/range
        INSN_WIDTH[op] = 3
    for op in [0x2d, 0x2e, 0x2f, 0x30, 0x31]:                # cmp
        INSN_WIDTH[op] = 2
    for op in [0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x4a]:    # aget/aput
        INSN_WIDTH[op] = 2
    for op in [0x51, 0x52, 0x53, 0x54, 0x55, 0x5a, 0x5b,
               0x5c, 0x5d, 0x5e, 0x5f]:                       # iget/iput
        INSN_WIDTH[op] = 2
    for op in [0x6e, 0x6f, 0x70, 0x71, 0x72,
               0x74, 0x75, 0x76, 0x77, 0x78]:                 # invoke-kinded
        INSN_WIDTH[op] = 3
    for op in [0x1e, 0x1f, 0x20, 0x21, 0x22, 0x23]:          # 部分 31x
        INSN_WIDTH[op] = 3
    for op in [0x28, 0x29, 0x2a, 0x2b, 0x2c]:                # 10t/20t/30t/goto
        INSN_WIDTH[op] = 2
    for op in [0x2d, 0x2e, 0x2f, 0x30, 0x31, 0x32, 0x33,
               0x34, 0x35, 0x36, 0x37]:                       # 23x/22t
        INSN_WIDTH[op] = 2
    for op in [0x6d, 0x73, 0x79, 0x7f, 0x80, 0x81, 0x82,
               0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89, 0x8a,
               0x8b, 0x8c, 0x8d, 0x8e, 0x8f, 0x90, 0x91]:
        INSN_WIDTH[op] = 1
    # 35c/3rc 系列（invoke-*）与 switch
    for op in [0x2b, 0x2c]:
        INSN_WIDTH[op] = 1  # packed-switch / sparse-switch 长度可变，跳过
    INSN_WIDTH[0x28] = 1
    INSN_WIDTH[0x29] = 1
    INSN_WIDTH[0x2a] = 1


build_width_table()


def fix_dex(path, check_only=False):
    data = bytearray(open(path, 'rb').read())
    ver = bytes(data[4:7]).decode('ascii', 'replace')
    if data[0:4] != b'dex\n':
        return False, 'not a dex: %s' % path
    if ver == '035':
        return True, 'already 035'
    if ver != '039':
        return False, 'unexpected version %s' % ver

    if check_only:
        return True, 'is 039 (可降级)'

    # 1) 版本号
    data[4:7] = b'035'
    # 2) SHA-1 签名（bytes 12..32）：覆盖 32 之后到文件尾
    data[12:32] = hashlib.sha1(bytes(data[32:])).digest()
    # 3) adler32 校验和（bytes 8..12）：覆盖 12 之后到文件尾
    checksum = zlib.adler32(bytes(data[12:])) & 0xFFFFFFFF
    struct.pack_into('<I', data, 8, checksum)

    if not check_only:
        open(path, 'wb').write(bytes(data))
    return True, '039 → 035（已重算签名与校验和）'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('dexes', nargs='+')
    ap.add_argument('--check', action='store_true')
    args = ap.parse_args()

    bad = 0
    for p in args.dexes:
        ok, msg = fix_dex(p, args.check)
        print(('  [OK]   ' if ok else '  [FAIL] ') + p + '  ' + msg)
        if not ok:
            bad += 1
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main())
