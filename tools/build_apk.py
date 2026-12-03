#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""KSN × 学习通 融合打包器。

输入：
  --src       脱壳重打包基底 APK（qcxs 的 chaoxing-7.0.6-patched.apk）
  --ksndex    KSN 注入 dex（javac+d8 产物，只含 com/ka/ksn/**，不含桩类）
  --manifest  打过补丁的二进制 AndroidManifest.xml（android:name → com.ka.ksn.KsnBoot）
  --appjs     src/assets/app.js（答题引擎脚本）
  --cookiesrc KSN 引擎所需的 webview cookie（来自目标 App 自己登录后的 WebView）
  --out       输出 APK

做四件事：
  1) AndroidManifest.xml 换成补丁版（注入点从官方 AppApplication 挪到 KsnBoot）
  2) 追加 classes15.dex = KSN 注入 dex（classes2..14 已有，紧接其后）
  3) 写入 assets/app.js（KsnInject 里 base64 内联注入的答题引擎）
  4) 保留原包每个条目的压缩方式；resources.arsc 强制 STORED（Android 11+ 安装要求）
"""
import argparse
import os
import struct
import sys
import zipfile

NEW_ENTRY_TIME = (1980, 2, 1, 0, 0, 0)


def apk_looks_whole(data):
    """校验 zip 有 EOCD，避免把截断包打出去。"""
    return data[-22:-18] == b'PK\x05\x06' or data.find(b'PK\x05\x06', max(0, len(data) - 65558)) >= 0


def main():
    ap = argparse.ArgumentParser(description='KSN × 学习通 融合打包器')
    ap.add_argument('--src', required=True)
    ap.add_argument('--out', required=True)
    ap.add_argument('--ksndex', required=True)
    ap.add_argument('--manifest', required=True)
    ap.add_argument('--appjs', required=True)
    ap.add_argument('--appjs-name', default='app.js')
    ap.add_argument('--dex-name', default='classes15.dex')
    ap.add_argument('--replace', nargs='*', default=[], metavar='ENTRY=PATH',
                    help='整条目替换，如 classes8.dex=work/patched/classes8.dex（smali 版回编后放回）')
    ap.add_argument('--lgdex', default=None,
                    help='液态玻璃库 dex → assets/ksn/lg.dex（KsnAttach 运行时抽出来加载）')
    ap.add_argument('--ksdex', default=None,
                    help='kotlin-stdlib dex → assets/ksn/ks-stdlib.dex（玻璃库的运行时依赖）')
    ap.add_argument('--so', nargs='*', default=[], metavar='ABI=PATH',
                    help='追加原生库，如 arm64-v8a=libnativegauss.so')
    args = ap.parse_args()

    man = open(args.manifest, 'rb').read()
    ksndex = open(args.ksndex, 'rb').read()
    appjs = open(args.appjs, 'rb').read()

    if ksndex[:4] != b'dex\n':
        sys.exit('注入 dex 非法（magic 不对）')
    if not apk_looks_whole(open(args.src, 'rb').read()):
        sys.exit('基底 APK 像是被截断的')

    src = zipfile.ZipFile(args.src)
    names = set(src.namelist())
    if args.dex_name in names:
        sys.exit('%s 已存在，拒绝覆盖' % args.dex_name)

    # --replace：整条目替换（smali 版把回编的 classes8/9/10/11 放回原位）
    repl = {}
    for kv in args.replace:
        entry, path = kv.split('=', 1)
        if entry not in names:
            sys.exit('要替换的条目不存在: %s' % entry)
        data = open(path, 'rb').read()
        if entry.endswith('.dex') and data[:4] != b'dex\n':
            sys.exit('%s 不是合法 dex' % path)
        repl[entry] = data
        print('[i] replace %s ← %s (%d B)' % (entry, os.path.basename(path), len(data)))

    asset_entry = 'assets/' + args.appjs_name
    stats = {'entries': 0, 'so': 0}

    with zipfile.ZipFile(args.out, 'w', zipfile.ZIP_DEFLATED, allowZip64=True) as out:
        for info in src.infolist():
            name = info.filename
            if name == 'AndroidManifest.xml':
                data = man
            elif name == asset_entry:
                data = appjs          # 覆盖已有 app.js（基底里一般没有）
            elif name in repl:
                data = repl[name]     # 回编的 dex 放回原位
            else:
                data = src.read(name)

            if name == 'resources.arsc':
                ctype = zipfile.ZIP_STORED
            else:
                ctype = info.compress_type

            zi = zipfile.ZipInfo(name, date_time=info.date_time)
            zi.compress_type = ctype
            zi.external_attr = info.external_attr
            out.writestr(zi, data)
            stats['entries'] += 1
            if name.endswith('.so'):
                stats['so'] += 1

        # 注入 dex：排在现有 classes*.dex 之后
        zi = zipfile.ZipInfo(args.dex_name, date_time=NEW_ENTRY_TIME)
        zi.compress_type = zipfile.ZIP_DEFLATED
        out.writestr(zi, ksndex)
        stats['entries'] += 1

        # assets/app.js（若基底已有该条目，上面循环里已覆盖写入，这里补写会重复，故判重）
        if asset_entry not in names:
            zi = zipfile.ZipInfo(asset_entry, date_time=NEW_ENTRY_TIME)
            zi.compress_type = zipfile.ZIP_DEFLATED
            out.writestr(zi, appjs)
            stats['entries'] += 1

        # 液态玻璃库 + kotlin-stdlib：KsnAttach.ensureGlassLoader 运行时会从
        # assets/ksn/{lg.dex,ks-stdlib.dex} 抽到私有目录，再用 child-first DexClassLoader 加载
        extra_assets = []
        if args.lgdex:
            extra_assets.append(('assets/ksn/lg.dex', args.lgdex))
        if args.ksdex:
            extra_assets.append(('assets/ksn/ks-stdlib.dex', args.ksdex))
        for entry, path in extra_assets:
            data = open(path, 'rb').read()
            if data[:4] != b'dex\n':
                sys.exit('%s 不是合法 dex' % path)
            zi = zipfile.ZipInfo(entry, date_time=NEW_ENTRY_TIME)
            zi.compress_type = zipfile.ZIP_DEFLATED
            out.writestr(zi, data)
            stats['entries'] += 1
            print('[i] %s  %d B' % (entry, len(data)))

        # 液态玻璃的原生加速库（CPU 高斯模糊/色差）：放 lib/<abi>/，KsnAttach 用
        # ctx.getApplicationInfo().nativeLibraryDir 作为 DexClassLoader 的 libPath
        for kv in args.so:
            abi, path = kv.split('=', 1)
            data = open(path, 'rb').read()
            zi = zipfile.ZipInfo('lib/%s/%s' % (abi, os.path.basename(path)),
                                 date_time=NEW_ENTRY_TIME)
            zi.compress_type = zipfile.ZIP_DEFLATED
            out.writestr(zi, data)
            stats['entries'] += 1
            print('[i] lib/%s/%s  %d B' % (abi, os.path.basename(path), len(data)))

    size = os.path.getsize(args.out)
    print('[+] %s  %.1f MB  entries=%d so=%d dex=%s(%dB) appjs=%dB'
          % (args.out, size / 1e6, stats['entries'], stats['so'],
             args.dex_name, len(ksndex), len(appjs)))


if __name__ == '__main__':
    main()
