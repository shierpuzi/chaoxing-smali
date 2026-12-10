#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""KsnLog 纯函数单测。

策略：用 javac 把 KsnLog.java 单独编到临时目录（classpath = android.jar），
再用一个小 Java 反射驱动类在 JVM 上调用它的包可见 static 方法。
只测不依赖 android.content.Context 的纯函数，依赖 Context 的部分跳过并注明。

用法：
    python tests/test_ksnlog.py
    python tests/test_ksnlog.py -v      # 打印每条断言
"""
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'KSNStudy', 'src')
KSNLOG = os.path.join(SRC, 'com', 'ka', 'ksn', 'KsnLog.java')
SDK_JAR = r'G:\Program Files\Android\Sdk\platforms\android-37.0\android.jar'

VERBOSE = '-v' in sys.argv
_checks = []
_fail = 0


def check(name, cond, detail=''):
    global _fail
    ok = bool(cond)
    _checks.append((name, ok, detail))
    if not ok:
        _fail += 1
    if VERBOSE or not ok:
        print('  %s %s%s' % ('PASS' if ok else 'FAIL', name,
                             ('  ' + detail) if (detail and not ok) else ''))


# ---------------------------------------------------------------- 反射驱动

DRIVER = r'''
import java.lang.reflect.*;

public class KsnLogProbe {
    static Class<?> C;
    static Object call(String name, Class<?>[] sig, Object[] args) throws Exception {
        Method m = C.getDeclaredMethod(name, sig);
        m.setAccessible(true);
        return m.invoke(null, args);
    }
    public static void main(String[] a) throws Exception {
        C = Class.forName("com.ka.ksn.KsnLog");
        java.io.BufferedReader r = new java.io.BufferedReader(
            new java.io.InputStreamReader(System.in, "UTF-8"));
        String line;
        while ((line = r.readLine()) != null) {
            line = line.trim();
            if (line.length() == 0) continue;
            // 协议: CMD<TAB>arg1<TAB>arg2...
            String[] p = line.split("\t", -1);
            Object out;
            try {
                if (p[0].equals("redact")) {
                    out = call("redact", new Class<?>[]{String.class},
                               new Object[]{ p.length > 1 ? p[1] : "" });
                } else if (p[0].equals("tsOf")) {
                    long ms = p.length > 1 ? Long.parseLong(p[1]) : 0L;
                    out = call("tsOf", new Class<?>[]{long.class},
                               new Object[]{ Long.valueOf(ms) });
                } else if (p[0].equals("shouldRotate")) {
                    out = call("shouldRotate",
                               new Class<?>[]{long.class, long.class},
                               new Object[]{ Long.valueOf(p[1]), Long.valueOf(p[2]) });
                } else if (p[0].equals("rotateName")) {
                    out = call("rotateName",
                               new Class<?>[]{String.class, int.class},
                               new Object[]{ p[1], Integer.valueOf(p[2]) });
                } else if (p[0].equals("levelEnabled")) {
                    out = call("levelEnabled",
                               new Class<?>[]{String.class, boolean.class},
                               new Object[]{ p[1], Boolean.valueOf(p[2]) });
                } else if (p[0].equals("exists")) {
                    out = Boolean.valueOf(has(p[1]));
                } else {
                    out = "ERR:unknown-cmd:" + p[0];
                }
            } catch (NoSuchMethodException e) {
                out = "ERR:nosuchmethod:" + e.getMessage();
            } catch (Throwable e) {
                out = "ERR:" + e.getClass().getSimpleName() + ":" + e.getMessage();
            }
            System.out.println("R\t" + esc(String.valueOf(out)));
        }
    }
    static boolean has(String n) {
        for (Method m : C.getDeclaredMethods()) if (m.getName().equals(n)) return true;
        return false;
    }
    static String esc(String s) {
        return s.replace("\\", "\\\\").replace("\n", "\\n").replace("\r", "\\r")
                .replace("\t", "\\t");
    }
}
'''


def build(tmp):
    """javac KsnLog.java + 驱动。失败返回 None。

    注意两个坑（实测）：
    1) 本机 javac 是 JDK 24，默认 target 24；而 -bootclasspath 与 target>=9 互斥，
       不显式给 -source 8 -target 8 会报「目标 24 需要选项 --boot-class-path」。
    2) 不能把 KsnTiku.java / KsnAgnes.java 一起塞进编译源列表 —— javac 会连带编译它们，
       而 KsnAgnes 依赖 KsnInject / KsnConfig，单文件目录里没有，直接找不到符号。
       所以 KsnLog 里 tikukeys 的打码用的是内联 maskKey()，不依赖 KsnTiku。
    """
    cls = os.path.join(tmp, 'classes')
    os.makedirs(cls, exist_ok=True)
    drv = os.path.join(tmp, 'KsnLogProbe.java')
    with open(drv, 'w', encoding='utf-8') as f:
        f.write(DRIVER)
    cmd = ['javac', '-encoding', 'UTF-8', '-source', '8', '-target', '8', '-nowarn',
           '-bootclasspath', SDK_JAR, '-d', cls, KSNLOG, drv]
    r = subprocess.run(cmd, capture_output=True, text=True, errors='replace')
    if r.returncode != 0:
        print('javac 失败:\n' + r.stderr[:3000])
        return None
    return cls


class Probe:
    def __init__(self, cls):
        # 两个运行期坑（实测）：
        # 1) android.jar 只在编译期 bootclasspath 上，运行期也要给 —— KsnLog 静态引用 org.json.*，
        #    否则反射一碰就 NoClassDefFoundError: org/json/JSONArray。
        # 2) JVM 的 System.out 用系统默认编码（Windows 是 cp936），Python 侧 encoding='utf-8' 管不到它，
        #    中文断言会拿到 '??????' —— 必须用 -Dstdout.encoding=UTF-8 让 JVM 侧也说 UTF-8。
        self.p = subprocess.Popen(
            ['java', '-Dstdout.encoding=UTF-8',
             '-cp', cls + os.pathsep + SDK_JAR, 'KsnLogProbe'],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE,
            stderr=subprocess.PIPE, text=True, encoding='utf-8', errors='replace')

    def ask(self, *parts):
        line = '\t'.join(str(x) for x in parts)
        try:
            self.p.stdin.write(line + '\n')
            self.p.stdin.flush()
            out = self.p.stdout.readline()
        except (BrokenPipeError, OSError):
            return None
        if not out:
            return None
        out = out.rstrip('\n')
        if not out.startswith('R\t'):
            return None
        v = out[2:]
        return (v.replace('\\t', '\t').replace('\\r', '\r')
                 .replace('\\n', '\n').replace('\\\\', '\\'))

    def close(self):
        try:
            self.p.stdin.close()
        except Exception:
            pass
        try:
            self.p.wait(timeout=5)
        except Exception:
            self.p.kill()


# ---------------------------------------------------------------- 用例

def run(cls):
    pr = Probe(cls)
    try:
        # ---- 存在性 ----
        for name in ('redact', 'tsOf', 'shouldRotate', 'rotateName', 'levelEnabled'):
            check('KsnLog 有包可见 static %s' % name,
                  pr.ask('exists', name) == 'true')

        # ---- redact 九条规则 ----
        cases = [
            ('sk-abcdefghij0123456789', '[key]', 'sk- 前缀密钥'),
            ('Bearer abcdefghijklmnopqrstuvwx', '[key]', 'Bearer 令牌'),
            ('token=0123456789abcdef0123456789abcdef',
             '<hex32>', '32 位十六进制'),
            ('mail me at someone@example.com', '<email>', '邮箱'),
            ('tel 13812345678', '<phone>', '手机号'),
            ('uid=123456789', '<num>', '长数字'),
            ('/data/user/0/com.chaoxing.mobile/files/x', '~/files/x',
             '应用私有路径'),
            ('/storage/emulated/0/ksn/x.zip', '~/ksn/x.zip', '外部存储路径'),
            ('data:image/png;base64,iVBORw0KGgoAAAANSUhEUg', '[img]', '图片 base64'),
        ]
        for src, want, label in cases:
            got = pr.ask('redact', src)
            if got is None:
                check('redact ' + label, False, 'KsnLog 无 redact 或调用失败')
                continue
            if want.startswith('<') or want == '[img]' or want == '[key]':
                check('redact ' + label, got is not None and want in got,
                      'got=%r want 含 %r' % (got, want))
            else:
                check('redact ' + label, got == want, 'got=%r want=%r' % (got, want))

        # 正常中文不应被破坏
        got = pr.ask('redact', '题库命中 3 题')
        check('redact 保留正常文本', got == '题库命中 3 题', 'got=%r' % got)

        # ---- tsOf 格式（ISO 8601 带时区）----
        import time
        now_ms = int(time.time() * 1000)
        ts = pr.ask('tsOf', now_ms)
        ok_fmt = bool(ts and re.match(
            r'^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}[+-]\d{2}:\d{2}$', ts or ''))
        check('tsOf 产出 ISO8601 带时区', ok_fmt, 'got=%r' % ts)
        if ok_fmt:
            # 与本地时区偏移一致
            off = -time.timezone if not time.daylight else -time.altzone
            want = '%s%02d:%02d' % ('+' if off >= 0 else '-',
                                    abs(off) // 3600, (abs(off) % 3600) // 60)
            check('tsOf 时区偏移正确', ts.endswith(want),
                  'got 尾部=%r want=%r' % (ts[-6:], want))
        # 固定时刻可复现性
        a = pr.ask('tsOf', 1700000000000)
        b = pr.ask('tsOf', 1700000000000)
        check('tsOf 同输入同输出', a == b and a is not None)

        # ---- levelEnabled 级别过滤 ----
        check('D 级默认关', pr.ask('levelEnabled', 'D', 'false') == 'false')
        check('D 级 logDebug 开时放行', pr.ask('levelEnabled', 'D', 'true') == 'true')
        for lv in ('I', 'W', 'E', 'F'):
            check('%s 级始终放行' % lv, pr.ask('levelEnabled', lv, 'false') == 'true')

        # ---- shouldRotate 轮转判定（FILE_CAP = 4MB）----
        CAP = 4 * 1024 * 1024
        check('恰好等于上限不轮转', pr.ask('shouldRotate', CAP, 0) == 'false')
        check('超上限轮转', pr.ask('shouldRotate', CAP + 1, 0) == 'true')
        check('当前+新增超上限轮转', pr.ask('shouldRotate', CAP - 10, 20) == 'true')
        check('当前+新增未超不轮转', pr.ask('shouldRotate', CAP - 10, 5) == 'false')

        # ---- rotateName 命名 ----
        r0 = pr.ask('rotateName', 'ksn-20261209.log', 0)
        r1 = pr.ask('rotateName', 'ksn-20261209.log', 1)
        r2 = pr.ask('rotateName', 'ksn-20261209.log', 2)
        check('rotateName.0 加 .1 后缀',
              r0 == 'ksn-20261209.log.1', 'got=%r' % r0)
        check('rotateName.1 加 .2 后缀',
              r1 == 'ksn-20261209.log.2', 'got=%r' % r1)
        check('rotateName.2 加 .3 后缀',
              r2 == 'ksn-20261209.log.3', 'got=%r' % r2)
    finally:
        pr.close()


def main():
    if not os.path.exists(KSNLOG):
        print('找不到 %s —— KsnLog.java 还没写' % KSNLOG)
        return 2
    if not os.path.exists(SDK_JAR):
        print('找不到 android.jar: %s' % SDK_JAR)
        return 2

    tmp = tempfile.mkdtemp(prefix='ksnlog_')
    try:
        cls = build(tmp)
        if cls is None:
            print('\n编译失败，无法继续')
            return 2
        run(cls)
    finally:
        shutil.rmtree(tmp, ignore_errors=True)

    print('\n' + '=' * 58)
    total = len(_checks)
    print('通过 %d / %d' % (total - _fail, total))
    return 1 if _fail else 0


if __name__ == '__main__':
    sys.exit(main())
