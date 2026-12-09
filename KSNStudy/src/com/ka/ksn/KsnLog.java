package com.ka.ksn;

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipOutputStream;

/**
 * KSN 结构化日志内核（JSONL + 轮转 + 崩溃链 + 存活标记 + 脱敏 + 诊断包）。
 *
 * <h3>为什么不用 logcat</h3>
 * logcat 是环形缓冲，进程一死就没了，手机不 root 也带不出来。用户报「没答上」，
 * 我们只能看到「没答上」这个结果，看不到过程。这里把过程落到自己的文件里：
 * 每行一条 JSONL，字段固定、可 grep、可打包回传。
 *
 * <h3>设计约束（都是踩过的坑）</h3>
 * <ul>
 *   <li><b>绝不递归</b>：日志系统自己出错时只能走 {@link android.util.Log#i}，
 *       绝不能反过来调 KsnLog 的任何方法 —— 否则一个写盘失败就会递归爆栈把进程带走。</li>
 *   <li><b>不拖宿主</b>：所有对外方法内部全包 try/catch(Throwable)，失败就静默降级；
 *       写盘失败只置 sDisabled 并打一条 logcat，下次 init() 可恢复。</li>
 *   <li><b>min-api 23</b>：禁用 java.time / java.util.function / java.util.Base64 /
 *       androidx。用 java.io + java.util + 手写拼接。</li>
 *   <li><b>不泄漏敏感数据</b>：卡密、token、签到码、坐标、题干/选项/答案原文一律不落盘，
 *       见 {@link #redact(String)} 与 {@link #redactData(JSONObject)}。</li>
 * </ul>
 *
 * <h3>日志级别</h3>
 * D（调试，默认关）/ I（信息）/ W（告警，另写 .warn.log）/ E（错误，同步写）/ F（致命，同步 + fsync）。
 *
 * <h3>线程模型</h3>
 * 生产者直接入窗（D/I 走队列，W 走队列但消费端双写，E/F 同步），单一消费线程
 * HandlerThread("ksn-log") 每 200ms drain 一次，攒到 64 条立即 flush。
 */
public final class KsnLog {

    private KsnLog() {}

    // ================================================================ 常量

    public static final String TAG = "KSN-LOG";
    public static final String SCHEMA = "1";
    public static final String DIR = "ksn/logs";

    // 常量按规格保持包可见（而非 private）：单测/同包工具要能直接引用，
    // 也让「4MB 上限」「保留 3 份」这些策略值在代码之外可查。

    static final int MB = 1024 * 1024;

    /** 单个日志文件上限 4MB，超了就地轮转 */
    static final long FILE_CAP = 4L * MB;
    /** 主文件保留份数（含当前文件）：ksn-DATE.log / .1 / .2，.3 起删除 */
    static final int FILE_KEEP = 3;
    /** 按天保留 */
    static final int DAY_KEEP = 7;
    /** 整个日志目录上限 24MB */
    static final long DIR_CAP = 24L * MB;

    /** 异步队列容量 */
    static final int Q_CAP = 2000;
    /** 单行上限（含 data/err） */
    static final int LINE_CAP = 8192;
    /** msg 上限 */
    static final int MSG_CAP = 512;
    /** 崩溃堆栈保留行数 */
    static final int BT_CAP = 64;
    /** 面包屑条数 */
    static final int BREADCRUMB_CAP = 200;
    /** 内存环条数（recent() 用） */
    static final int RECENT_CAP = 200;

    /** 消费线程轮询间隔 */
    static final long DRAIN_MS = 200L;
    /** 攒够这么多条立即 flush */
    static final int FLUSH_EVERY = 64;
    /** 修剪周期 6 小时 */
    static final long TRIM_MS = 6L * 60 * 60 * 1000;

    static final String F_CURRENT_TAIL = "current-tail.jsonl";
    static final String F_RUNNING = ".running";
    static final String F_PREV_UNCLEAN = ".prev_unclean";
    static final String F_CRASH = ".crash";

    // ================================================================ 纯函数区
    // 这一区的成员全部是包可见 static、且**不碰任何 Android 类**，
    // 便于 tests/test_ksnlog.py 在纯 JVM 上用反射单测（android.jar 只做编译期桩）。

    /**
     * 时间戳格式化：{@code yyyy-MM-dd'T'HH:mm:ss.SSS+08:00}。
     *
     * <p><b>为什么不用 SimpleDateFormat 的 "XXX"</b>：ISO-8601 带冒号的时区偏移
     * 在 SimpleDateFormat 里是 "XXX" 模式，而该模式**从 API 24（Android 7.0）才有**。
     * 本项目 min-api 23，真机上直接用 "XXX" 会输出字面量 "XXX" 或者整段格式错乱
     * （不同 ROM 行为不一致，且不会抛异常，只会静默产出坏时间戳）。
     * 所以这里分两步：先用不含时区的安全模式拿本地时间，再自己算偏移拼出来。
     *
     * <p><b>为什么不能用固定 8 小时</b>：用户可能在印度（+05:30）、尼泊尔（+05:45）、
     * 纽芬兰（-03:30）等半小时/45 分钟时区，也可能在夏令时区间。偏移必须从
     * {@link TimeZone#getOffset(long)} 现算，且**可能为负**，所以取绝对值算 hh:mm 再补符号。
     *
     * @param millis 毫秒时间戳（UTC）
     * @return 本地时间 ISO-8601 字符串；异常时返回 "1970-01-01T00:00:00.000+00:00"
     */
    static String tsOf(long millis) {
        String base;
        TimeZone tz;
        try {
            // 先取时区，格式化器和偏移量都用同一个实例，保证两者不会互相打架
            tz = TimeZone.getDefault();
        } catch (Throwable t) {
            tz = TimeZone.getTimeZone("UTC");
        }
        try {
            SimpleDateFormat f = TS_FMT.get();
            if (f == null) {
                f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US);
                TS_FMT.set(f);
            }
            // **必须每次重设时区**：SimpleDateFormat 在构造时就把 TimeZone 抓了进去，
            // 而用户可能在 App 运行期间到系统设置里改时区（出国自动切、手动切）。
            // 只靠 ThreadLocal 缓存的话，本地时间会一直停在上次创建时的时区，
            // 而下面的偏移量却是现算的 —— 拼出来就是自相矛盾的时间戳。
            f.setTimeZone(tz);
            base = f.format(new Date(millis));
        } catch (Throwable t) {
            // 格式化永不向上抛：日志自己不能因为时间戳而崩
            base = "1970-01-01T00:00:00.000";
        }

        // 注意 sign 必须是 char 不能是 int —— 写成 int 再 append 会追加它的码位数值
        // （'+' 是 43），拼出来就成了 "…4308:00" 这种鬼东西。
        char sign;
        int absMin;
        try {
            // getOffset 返回的是「本地时间相对 UTC 的偏移毫秒数」，东八区是 +28800000
            int offMs = tz.getOffset(millis);
            // 四舍五入到分钟：历史时区里存在带秒的偏移，直接整除会少一分钟
            int totalMin = (int) Math.round(offMs / 60000.0);
            if (totalMin < 0) {
                sign = '-';
                absMin = -totalMin;
            } else {
                sign = '+';
                absMin = totalMin;
            }
        } catch (Throwable t) {
            sign = '+';
            absMin = 0;
        }
        int hh = absMin / 60;
        int mm = absMin % 60;
        StringBuilder sb = new StringBuilder(base.length() + 6);
        sb.append(base).append(sign);
        if (hh < 10) sb.append('0');
        sb.append(hh).append(':');
        if (mm < 10) sb.append('0');
        sb.append(mm);
        return sb.toString();
    }

    private static final ThreadLocal<SimpleDateFormat> TS_FMT = new ThreadLocal<SimpleDateFormat>() {
        @Override
        protected SimpleDateFormat initialValue() {
            // Locale.US 保证数字/分隔符形态与地区无关（阿拉伯语环境下不会变成本地数字）
            return new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.US);
        }
    };

    // --- 脱敏规则（顺序敏感，见 redact 的注释） ---

    /** 规则 1：sk- / Bearer 后面跟 ≥16 位密钥 */
    private static final Pattern RE_KEY = Pattern.compile(
            "(?i)(?:sk-|bearer\\s+)[A-Za-z0-9_\\-]{16,}");
    /** 规则 2：32 位十六进制（md5/sessionId/traceId 的常见形态） */
    private static final Pattern RE_HEX32 = Pattern.compile("\\b[0-9a-fA-F]{32}\\b");
    /** 规则 3：邮箱 */
    private static final Pattern RE_EMAIL = Pattern.compile(
            "[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}");
    /**
     * 规则 4：中国大陆手机号。必须排在 <num> 之前，否则 11 位会被 \d{6,} 先吃掉。
     *
     * <p>用 {@code (?<!\d)…(?!\d)} 而<b>不是</b> {@code \b…\b}：{@code \b} 要求两侧是
     * 「非单词字符」，而字母和 {@code _} 都算单词字符，于是拼接形态会整个漏掉 ——
     * {@code uid13812345678}、{@code user_13812345678} 都会原样落盘。
     * 这里只防「紧邻数字」（避免从更长的数字串中间挖一段出来），不防字母邻接。
     */
    private static final Pattern RE_PHONE = Pattern.compile("(?<!\\d)1[3-9]\\d{9}(?!\\d)");
    /** 规则 5：6 位以上纯数字（uid / 学号 / 自增 id / 毫秒时间戳） */
    private static final Pattern RE_LONGNUM = Pattern.compile("\\b\\d{6,}\\b");
    /** 规则 6a：应用私有目录 /data/user/0/<pkg> 与 /data/data/<pkg> */
    private static final Pattern RE_APP_DIR = Pattern.compile(
            "/data/(?:user/\\d+|data)/[A-Za-z0-9_.]+");
    /** 规则 6b：外部存储根 /storage/emulated/0 */
    private static final Pattern RE_SDCARD = Pattern.compile("/storage/emulated/\\d+");
    /** 规则 7：绝对路径里的用户名段（/home/<user>、/Users/<user>、C:\Users\<user>） */
    private static final Pattern RE_USERPATH = Pattern.compile(
            "(?i)(/home/|/users/|/var/users/|[a-z]:\\\\users\\\\)([^/\\\\\\s:]+)");
    /** 规则 8：data:image/...;base64,<payload> —— 人脸照/截图的内联形态 */
    private static final Pattern RE_DATAURI = Pattern.compile(
            "data:image/[A-Za-z0-9.\\-+]+;base64,[A-Za-z0-9+/=]*");
    /** 规则 9：>200 字符的 base64 长串（响应体/二进制被 toString 化后的形态） */
    private static final Pattern RE_BLOB = Pattern.compile("[A-Za-z0-9+/=]{200,}");

    /**
     * 文本脱敏。按固定顺序逐条应用，顺序本身是正确性的一部分：
     *
     * <ol>
     *   <li>密钥（sk-/Bearer）→ {@code [key]}。必须最先，否则密钥里的 32 位十六进制
     *       会先被规则 2 拆成 {@code <hex32>}，虽然也安全但语义丢了。</li>
     *   <li>32 位十六进制 → {@code <hex32>}</li>
     *   <li>邮箱 → {@code <email>}</li>
     *   <li>手机号 → {@code <phone>}。<b>必须早于规则 5</b>，否则 11 位手机号会被
     *       {@code \d{6,}} 当成长数字整个替换成 {@code <num>}，丢掉了「这是手机号」的信息。</li>
     *   <li>6 位以上数字 → {@code <num>}</li>
     *   <li>应用私有目录 / 外部存储根 → {@code ~}</li>
     *   <li>绝对路径里的用户名段 → {@code <user>}</li>
     *   <li>data:image base64 → {@code [img]}</li>
     *   <li>超长 base64 串 → {@code [blob:N]}（N = 原长度，便于判断是响应体还是图片）</li>
     * </ol>
     *
     * <p>纯 ASCII 规则，中文不会被碰（"题库命中 3 题" 原样返回）。
     * 任何一步抛异常都返回已处理的中间结果，绝不向上抛。
     *
     * @param s 原始文本，可为 null
     * @return 脱敏后的文本；入参 null 返回 ""
     */
    static String redact(String s) {
        if (s == null) return "";
        String r = s;
        try { r = RE_KEY.matcher(r).replaceAll("[key]"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_HEX32.matcher(r).replaceAll("<hex32>"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_EMAIL.matcher(r).replaceAll("<email>"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_PHONE.matcher(r).replaceAll("<phone>"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_LONGNUM.matcher(r).replaceAll("<num>"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_APP_DIR.matcher(r).replaceAll("~"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_SDCARD.matcher(r).replaceAll("~"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_USERPATH.matcher(r).replaceAll("$1<user>"); } catch (Throwable t) { /* ignore */ }
        try { r = RE_DATAURI.matcher(r).replaceAll("[img]"); } catch (Throwable t) { /* ignore */ }
        try {
            Matcher m = RE_BLOB.matcher(r);
            if (m.find()) {
                StringBuffer sb = new StringBuffer(r.length());
                do {
                    // 长度放在占位符里：既能看出「这是一大坨」，又不泄漏内容
                    m.appendReplacement(sb, "[blob:" + (m.end() - m.start()) + "]");
                } while (m.find());
                m.appendTail(sb);
                r = sb.toString();
            }
        } catch (Throwable t) { /* ignore */ }
        return r;
    }

    /**
     * 级别过滤。D 级只在 sDebug（配置里的 logDebug）打开时放行；
     * I/W/E/F 永远放行（日志总开关关闭时压根不会走到这里，见 {@link #d}）。
     *
     * @param level 单字母级别，大小写不敏感
     * @param debug 是否处于调试模式
     */
    static boolean levelEnabled(String level, boolean debug) {
        if (level == null || level.length() == 0) return false;
        char c = Character.toUpperCase(level.charAt(0));
        if (c == 'D') return debug;
        return c == 'I' || c == 'W' || c == 'E' || c == 'F';
    }

    /** {@link #levelEnabled} 的别名，对齐方案文档里的 {@code filter()} 叫法。 */
    static boolean filter(String lv, boolean debug) {
        return levelEnabled(lv, debug);
    }

    /**
     * 轮转判定：写入后是否超过单文件上限。
     * <b>恰好等于上限不轮转</b>（上限是「允许达到」而不是「必须小于」），
     * 这样 4MB 的边界行为是确定的，改上限时不会因差一字节反复轮转。
     *
     * <p>写成 {@code addLen > FILE_CAP - curSize} 而不是 {@code curSize + addLen > FILE_CAP}：
     * 后者在 addLen 极大时会 long 溢出成负数，反而判定「不用轮转」。
     * 实际调用里 addLen 就是一行日志（≤ LINE_CAP），但代价为零，不如写对。
     */
    static boolean shouldRotate(long curSize, long addLen) {
        if (addLen < 0) addLen = 0;
        if (curSize < 0) curSize = 0;
        if (curSize > FILE_CAP) return true;    // 已经超了（比如外部手动塞了大文件）
        return addLen > FILE_CAP - curSize;
    }

    /**
     * 轮转后的文件名：base 原样保留（含扩展名），后缀 .1/.2/.3。
     * {@code rotateName("ksn-20261209.log", 0)} → {@code "ksn-20261209.log.1"}。
     * 之所以把后缀加在扩展名后面而不是替换扩展名，是为了让 `ls ksn-*.log*` 能一次列全。
     */
    static String rotateName(String base, int idx) {
        if (base == null) return "";
        if (idx < 0) return base;
        return base + "." + (idx + 1);
    }

    /**
     * 卡密打码，行为与 {@link KsnTiku#mask(String)} 完全一致：
     * null/空 → ""，≤8 位 → "***"（太短，露几位等于露全部），否则前 8 位 + "…"。
     *
     * <p>为什么不直接调 KsnTiku.mask()：KsnTiku 有 1150 行且依赖 KsnAgnes，
     * 直接引用会把它整个拖进单测的编译单元（javac 会连带解析 KsnAgnes → KsnInject → ...），
     * 一个纯函数单测不该有这种传递依赖。所以这里内联一份，两处行为必须保持一致 ——
     * 改这里就要同步改 KsnTiku.mask()。
     */
    static String maskKey(String k) {
        if (k == null) return "";
        String s = k.trim();
        if (s.length() == 0) return "";
        if (s.length() <= 8) return "***";
        return s.substring(0, 8) + "…";
    }

    // ================================================================ 脱敏：键级规则

    /** 这些键的值一律替换成 [redacted]，不做任何保留（键名比较忽略大小写） */
    private static final String[] K_SECRET = {
            "apikey", "key", "token", "cookie", "password", "pwd", "secret", "authorization"
    };
    /** 签到码 / 手势 / 坐标类：属于「能不能签到成功」的直接凭据，一律不留 */
    private static final String[] K_SIGN = {
            "signcode", "rcode", "gesture", "signlocation", "loc", "lat", "lng"
    };
    /**
     * 内容类键：题干 / 选项 / 答案 / 整页文本。**直接丢弃该键**，不写占位符 ——
     * 写 "[redacted]" 会让人以为「有值但被藏了」，而实际上我们连长度都不该记；
     * 真的需要定位时由调用方另外放一个 {@code <key>_len} 整数。
     */
    private static final String[] K_CONTENT = {
            "stem", "question", "answer", "options", "body", "html", "text", "raw"
    };

    private static boolean keyIn(String key, String[] set) {
        if (key == null) return false;
        for (int i = 0; i < set.length; i++) {
            if (set[i].equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    /**
     * 文件名类键：只留 basename，且**不过** {@link #redact(String)} 的规则 5
     * （{@code \b\d{6,}\b} → {@code <num>}）。
     *
     * <p>为什么需要豁免：日志自己的文件名是 {@code ksn-20261209.log}，里面的 8 位日期
     * 会被规则 5 打成 {@code ksn-<num>.log}，于是「哪天的日志轮转了」这个信息就没了 ——
     * 而 log.rotate / log.export 这类事件的全部价值就是那个日期。
     *
     * <p>安全性：文件名不是凭据。仍然保留目录分离与规则 1/2/3/4（密钥/哈希/邮箱/手机号），
     * 只跳过「长数字」这一条 —— 日期、序号本来就该看得见。
     */
    private static String redactFileName(String s) {
        if (s == null) return "";
        String v = s.trim();
        // 只取 basename：完整路径会把用户名、应用私有目录结构带进来
        int a = Math.max(v.lastIndexOf('/'), v.lastIndexOf('\\'));
        if (a >= 0) v = v.substring(a + 1);
        if (v.length() == 0) return "";
        try {
            // 顺序与 redact 一致，唯独跳过规则 5
            v = RE_KEY.matcher(v).replaceAll("[key]");
            v = RE_HEX32.matcher(v).replaceAll("<hex32>");
            v = RE_EMAIL.matcher(v).replaceAll("<email>");
            v = RE_PHONE.matcher(v).replaceAll("<phone>");
        } catch (Throwable t) { /* ignore */ }
        return clip(v, 128);
    }

    /**
     * 对 data 这个 JSONObject 做键级脱敏，返回一个新对象（不改入参，调用方可能还在用）。
     *
     * <p>规则：
     * <ul>
     *   <li>apikey/key/token/cookie/password/pwd/secret/authorization → "[redacted]"</li>
     *   <li>tikukeys → {@link #maskKey(String)} 打码（可能有多张，逗号分隔，逐张打）</li>
     *   <li>signcode/rcode/gesture/signlocation/loc/lat/lng → "[redacted]"</li>
     *   <li>stem/question/answer/options/body/html/text/raw → <b>整键丢弃</b></li>
     *   <li>url → 只留 host + path（去掉 scheme/query/fragment，query 里常有 rcode/uid）</li>
     *   <li>其它 → 值过 {@link #redact(String)}</li>
     * </ul>
     * 任何异常都返回已处理的部分，绝不向上抛。
     */
    static JSONObject redactData(JSONObject data) {
        JSONObject out = new JSONObject();
        if (data == null) return out;
        try {
            java.util.Iterator<?> it = data.keys();
            while (it.hasNext()) {
                Object ko = it.next();
                if (!(ko instanceof String)) continue;
                String k = (String) ko;
                try {
                    if (keyIn(k, K_CONTENT)) {
                        // 内容类：整键丢弃
                        continue;
                    }
                    if (keyIn(k, K_SECRET) || keyIn(k, K_SIGN)) {
                        out.put(k, "[redacted]");
                        continue;
                    }
                    if ("tikukeys".equalsIgnoreCase(k)) {
                        out.put(k, maskKeyList(data.optString(k, "")));
                        continue;
                    }
                    if ("url".equalsIgnoreCase(k)) {
                        out.put(k, urlHostPath(data.optString(k, "")));
                        continue;
                    }
                    if ("file".equalsIgnoreCase(k)) {
                        // 见 redactFileName 的注释：文件名豁免「长数字」规则，
                        // 否则 ksn-20261209.log 会变成 ksn-<num>.log，日志价值直接归零
                        out.put(k, redactFileName(data.optString(k, "")));
                        continue;
                    }
                    Object v = data.opt(k);
                    if (v == null || v == JSONObject.NULL) {
                        out.put(k, JSONObject.NULL);
                    } else if (v instanceof Number || v instanceof Boolean) {
                        out.put(k, v);
                    } else if (v instanceof JSONObject) {
                        // 嵌套对象递归处理：一层就够，再深说明埋点写错了
                        out.put(k, redactData((JSONObject) v));
                    } else if (v instanceof JSONArray) {
                        out.put(k, redactArray((JSONArray) v));
                    } else {
                        out.put(k, clip(redact(String.valueOf(v)), MSG_CAP));
                    }
                } catch (Throwable t) {
                    // 单个键出错不影响其它键
                }
            }
        } catch (Throwable t) {
            // ignore
        }
        return out;
    }

    private static JSONArray redactArray(JSONArray arr) {
        JSONArray out = new JSONArray();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            try {
                Object v = arr.opt(i);
                if (v == null || v == JSONObject.NULL) out.put(JSONObject.NULL);
                else if (v instanceof Number || v instanceof Boolean) out.put(v);
                else if (v instanceof JSONObject) out.put(redactData((JSONObject) v));
                else if (v instanceof JSONArray) out.put(redactArray((JSONArray) v));
                else out.put(clip(redact(String.valueOf(v)), MSG_CAP));
            } catch (Throwable t) {
                // ignore
            }
        }
        return out;
    }

    /** 逗号分隔的卡密池，逐张打码后再拼回 */
    private static String maskKeyList(String s) {
        if (s == null || s.length() == 0) return "";
        String[] parts = s.split(",");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(maskKey(parts[i]));
        }
        return sb.toString();
    }

    /**
     * URL 只留 host + path。query 里经常带 rcode（签到码）、uid、signcode，
     * 整条 URL 落盘等于把凭据写进日志，所以一律截断。
     */
    static String urlHostPath(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.length() == 0) return "";
        try {
            Uri p = Uri.parse(u);
            String host = p.getHost();
            String path = p.getPath();
            if (host == null) {
                // 解析不出 host（相对路径/畸形串）：回退到手工按 ? 和 # 截断
                int q = u.indexOf('?');
                if (q >= 0) u = u.substring(0, q);
                int h = u.indexOf('#');
                if (h >= 0) u = u.substring(0, h);
                // 再砍 userinfo（scheme://user:pass@host 这种自建网关的常见写法）
                u = stripUserInfo(u);
                return redact(clip(u, MSG_CAP));
            }
            StringBuilder sb = new StringBuilder(host);
            if (path != null && path.length() > 0) sb.append(path);
            return redact(clip(sb.toString(), MSG_CAP));
        } catch (Throwable t) {
            return "[url]";
        }
    }

    /**
     * 去掉 URL 里的 userinfo（{@code scheme://user:pass@host} → {@code scheme://host}）。
     * 只在解析不出 host 的兜底分支里用；正常分支走 {@link Uri#getHost()}，本来就不含 userinfo。
     */
    private static String stripUserInfo(String u) {
        if (u == null) return "";
        try {
            int sep = u.indexOf("://");
            if (sep < 0) return u;
            int at = u.indexOf('@', sep + 3);
            if (at < 0) return u;
            int slash = u.indexOf('/', sep + 3);
            // @ 必须出现在第一个路径分隔符之前，否则它属于 path 而不是 userinfo
            if (slash >= 0 && at > slash) return u;
            return u.substring(0, sep + 3) + u.substring(at + 1);
        } catch (Throwable t) {
            return u;
        }
    }

    // ================================================================ 小工具

    /** 按字符（不是字节）截断，避免把中文/表情切一半 */
    static String clip(String s, int cap) {
        if (s == null) return "";
        if (cap <= 0 || s.length() <= cap) return s;
        return s.substring(0, cap);
    }

    /** 当前线程名；Anonymous/无名字的线程补助记 */
    static String threadName() {
        try {
            String n = Thread.currentThread().getName();
            if (n == null || n.length() == 0) return "?";
            return clip(n, 40);
        } catch (Throwable t) {
            return "?";
        }
    }

    // ================================================================ 行构造（纯函数）

    /**
     * 拼一行 JSONL。字段顺序固定，便于 grep / awk / 人眼扫：
     * <pre>
     * {"ts":"...","up_ms":123,"pid":1234,"tid":"main","session":"4f1c9a2e",
     *  "ver":"1.2.3","vc":42,"level":"I","module":"web","event":"web.gate",
     *  "op":"OP-3f2a","page":"exam","msg":"...","data":{...},"err":{...}}
     * </pre>
     *
     * <p><b>为什么不直接 JSONObject.toString()</b>：android 的 org.json 内部是
     * LinkedHashMap，顺序「通常」是插入序，但那属于实现细节，跨 ROM/跨版本不保证；
     * 而且嵌套对象一多，字段顺序就随对象构造顺序漂移了。日志要能被脚本按列切，
     * 顺序必须是我们自己钉死的。所以这里手写拼接，只用 {@link JSONObject#quote}
     * 做字符串转义（它保证控制字符/引号/反斜杠被正确 escape）。
     *
     * <p>可选字段（op/page/msg/data/err）为 null 或空时**整字段省略**，不出 "":"" 这种噪音。
     *
     * <p>超长处理：整行超过 {@link #LINE_CAP} 时先截 data 到一半，还超就整个丢 data
     * （msg/err 是排障主证据，优先保）。
     *
     * <p>本方法是纯函数、不碰任何 Android 类（data/err 传入的是**已渲染好的 JSON 串**），
     * 便于在纯 JVM 上单测。
     */
    static String buildLine(long nowMs, long upMs, int pid, String tid, String session,
                            String ver, int vc, String level, String module, String event,
                            String op, String page, String msg,
                            String dataJson, String errJson) {
        String sMsg = msg;
        String sData = dataJson;
        String line = renderLine(nowMs, upMs, pid, tid, session, ver, vc, level, module, event,
                op, page, sMsg, sData, errJson);

        // ---- 超长处理：**只做整字段丢弃，绝不对已渲染的 JSON 砍字节**
        //
        // 反例（曾经的写法）：把 dataJson 截一半再拼回去 → {"a":1,"b":"xxxxxxxx
        // 这不是「行太长」，而是**坏行**：整份日志用 jq / grep -c 一读就报错，
        // 而日志工具链最怕的就是「有一条行不是合法 JSON」。所以这里只允许
        // 整个 data / 整个 err 消失，字段边界永远完整。

        String sErr = errJson;
        if (line.length() > LINE_CAP && sData != null && sData.length() > 0) {
            // 第一步：丢 data（msg/err 是排障主证据，优先保）
            sData = null;
            line = renderLine(nowMs, upMs, pid, tid, session, ver, vc, level, module, event,
                    op, page, sMsg, sData, sErr);
        }
        if (line.length() > LINE_CAP && sErr != null && sErr.length() > 0) {
            // 第二步：丢 err 的 stack 只留 type/msg（仍是合法 JSON）
            sErr = errBrief(errJson);
            line = renderLine(nowMs, upMs, pid, tid, session, ver, vc, level, module, event,
                    op, page, sMsg, sData, sErr);
        }
        if (line.length() > LINE_CAP && sMsg != null && sMsg.length() > 0) {
            // 第三步：msg 实在太长（多半是调用方把响应体塞进 msg 了）
            sMsg = clip(sMsg, Math.max(64, MSG_CAP / 2)) + "…";
            line = renderLine(nowMs, upMs, pid, tid, session, ver, vc, level, module, event,
                    op, page, sMsg, sData, sErr);
        }
        if (line.length() > LINE_CAP) {
            // 第四步：兜底 —— 只留固定字段，依然是一个合法的 JSON 对象
            sMsg = clip(sMsg, 64);
            line = renderLine(nowMs, upMs, pid, tid, session, ver, vc, level, module, event,
                    op, null, sMsg, null, null);
        }
        return line;
    }

    /**
     * 从 errJson 里摘出 type / msg，丢掉 stack。用于超长时降级。
     * 自己重新拼一个合法的小对象，而不是去截原串。
     */
    static String errBrief(String errJson) {
        if (errJson == null || errJson.length() == 0) return "";
        try {
            JSONObject o = new JSONObject(errJson);
            JSONObject small = new JSONObject();
            small.put("type", o.optString("type", ""));
            small.put("msg", clip(o.optString("msg", ""), 128));
            return small.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static String renderLine(long nowMs, long upMs, int pid, String tid, String session,
                                     String ver, int vc, String level, String module, String event,
                                     String op, String page, String msg,
                                     String dataJson, String errJson) {
        StringBuilder sb = new StringBuilder(256);
        sb.append('{');
        // ---- 固定前 10 个字段，顺序不可改（脚本按位置切列）
        // 第一个字段自己写，不能用 kv()：kv 总是先补逗号，放在开头会拼出 "{," 非法 JSON
        sb.append("\"ts\":").append(JSONObject.quote(tsOf(nowMs)));
        sb.append(",\"up_ms\":").append(upMs);
        sb.append(",\"pid\":").append(pid);
        kv(sb, "tid", clip(tid, 40), true);
        kv(sb, "session", session, true);
        kv(sb, "ver", ver, true);
        sb.append(",\"vc\":").append(vc);
        kv(sb, "level", level, true);
        kv(sb, "module", clip(module, 32), true);
        kv(sb, "event", clip(event, 64), true);
        // ---- 可选字段
        if (op != null && op.length() > 0) kv(sb, "op", clip(op, 16), true);
        if (page != null && page.length() > 0) kv(sb, "page", clip(page, 32), true);
        if (msg != null && msg.length() > 0) kv(sb, "msg", clip(msg, MSG_CAP), true);
        if (dataJson != null && dataJson.length() > 0) sb.append(",\"data\":").append(dataJson);
        if (errJson != null && errJson.length() > 0) sb.append(",\"err\":").append(errJson);
        sb.append('}');
        return sb.toString();
    }

    /** 写一个字符串键值对；quote=true 时用 JSONObject.quote 做转义。总是先补一个逗号。 */
    private static void kv(StringBuilder sb, String key, String val, boolean quote) {
        sb.append(',').append('"').append(key).append('"').append(':');
        if (quote) sb.append(JSONObject.quote(val == null ? "" : val));
        else sb.append(val == null ? "null" : val);
    }

    /**
     * 把 Throwable 渲染成 {@code {"type":"...","msg":"...","stack":["...", ...]}}，
     * 堆栈最多 {@link #BT_CAP} 行。绝对路径与密钥在 {@link #redact(String)} 里洗过。
     *
     * <p>这里刻意不渲染 cause 链的完整结构：Android 的 {@code Log.getStackTraceString}
     * 会把 cause 展开成一长串，行数不可控。我们只要「谁抛的、什么消息、在哪几行」。
     */
    static String errJson(Throwable t) {
        if (t == null) return "";
        JSONObject o = new JSONObject();
        try {
            o.put("type", t.getClass().getName());
            o.put("msg", clip(redact(String.valueOf(t.getMessage())), MSG_CAP));
            JSONArray st = new JSONArray();
            StackTraceElement[] es = t.getStackTrace();
            int n = es == null ? 0 : Math.min(es.length, BT_CAP);
            for (int i = 0; i < n; i++) {
                StackTraceElement e = es[i];
                if (e == null) continue;
                // 只留 类名.方法(文件:行)，去掉包路径前缀以免行太长
                String cn = e.getClassName();
                int dot = cn == null ? -1 : cn.lastIndexOf('.');
                if (dot >= 0) cn = cn.substring(dot + 1);
                st.put(redact(cn + "." + e.getMethodName()
                        + "(" + e.getFileName() + ":" + e.getLineNumber() + ")"));
            }
            o.put("stack", st);
        } catch (Throwable x) {
            return "";
        }
        return o.toString();
    }

    // ================================================================ 运行时状态

    private static volatile boolean sEnabled = true;    // 总开关（配置校正后可能为 false）
    private static volatile boolean sDebug = false;     // D 级开关
    private static volatile boolean sDisabled = false;  // 写盘失败熔断，init() 可恢复
    private static volatile boolean sInited = false;

    private static Context sCtx;
    private static String sSession = "00000000";
    private static String sVer = "";
    private static int sVc = 0;
    private static long sStartMs = 0;
    private static int sPid = 0;

    /** 已落盘行数（含被丢弃前写的），stats 用 */
    private static long sLines = 0;
    /** 因队列满丢弃的条数 */
    private static volatile long sDropped = 0;
    /** 已写字节数（近似，用于 stats 的 MB 显示） */
    private static long sBytes = 0;

    /**
     * 异步队列。<b>ArrayBlockingQueue 而不是链表</b>：容量上限必须硬，
     * 宁可丢最旧的也不能让日志把内存吃掉（用户手机可能只剩几十 MB 可用）。
     */
    private static ArrayBlockingQueue<String> sQueue;

    /**
     * recent() 用的内存环。存的是**已经渲染好并脱敏过的整行**，
     * 所以 recent() 拿到的和文件里的一模一样，不会漏网敏感数据。
     */
    private static final ArrayDeque<String> sRecent = new ArrayDeque<String>();
    /** 面包屑：只收 I 及以上，崩溃时 dump 出来当「最后几步在干什么」 */
    private static final ArrayDeque<String> sBread = new ArrayDeque<String>();
    private static final Object sRingLock = new Object();

    // ---- IO 状态
    private static final Object sIoLock = new Object();
    private static File sDir;
    private static File sCur;          // 当前主文件
    private static File sWarn;         // 当前 warn 文件
    private static FileOutputStream sOut;
    private static FileOutputStream sWOut;
    private static String sDayTag = "";   // yyyyMMdd
    private static long sCurSize = 0;
    private static long sWarnSize = 0;

    // ---- 消费线程
    private static HandlerThread sThread;
    private static Handler sHandler;
    private static final Runnable sDrain = new Runnable() {
        @Override
        public void run() {
            try {
                drainQueue();
            } catch (Throwable t) {
                // 绝不递归：只走 logcat
                Log.i(TAG, "drain: " + t);
            }
            // 重新排下一轮。用 postDelayed 而不是自己 loop，这样 quitSafely 能干净退出
            Handler h = sHandler;
            if (h != null && sInited && !sDisabled) {
                try {
                    h.postDelayed(this, DRAIN_MS);
                } catch (Throwable t) {
                    Log.i(TAG, "reschedule: " + t);
                }
            }
        }
    };

    // ================================================================ 队列 / 环

    private static ArrayBlockingQueue<String> queue() {
        ArrayBlockingQueue<String> q = sQueue;
        if (q == null) {
            synchronized (KsnLog.class) {
                if (sQueue == null) sQueue = new ArrayBlockingQueue<String>(Q_CAP);
                q = sQueue;
            }
        }
        return q;
    }

    /**
     * 入队。满了就 poll 掉最旧的一条再放 —— 日志的正确语义是「留最近的」，
     * 最早的几条丢了对排障几乎无害，但卡住生产者会拖死宿主线程，那是不能接受的。
     *
     * @param level 级别，用于决定要不要进面包屑（D 不进）
     */
    private static void enqueue(String line, String level) {
        ArrayBlockingQueue<String> q = queue();
        if (!q.offer(line)) {
            q.poll();
            sDropped++;
            if (!q.offer(line)) {
                // 连 poll 之后都塞不进去：只可能是别的线程刚又塞满了，直接放弃这条
                return;
            }
        }
        // 注意 line 可能是带 "W\u0001" 前缀的原始入队形态，内存环里必须存干净的那份，
        // 否则 recent() 会把控制字符和前缀吐给用户看。
        ringAdd(stripLevelPrefix(line), level);
    }

    /** 去掉 W 行入队时加的 "W\u0001" 前缀，还原成干净 JSONL */
    private static String stripLevelPrefix(String line) {
        if (line != null && line.length() > 1
                && line.charAt(0) == 'W' && line.charAt(1) == '\u0001') {
            return line.substring(2);
        }
        return line;
    }

    /** 写内存环：sRecent 收所有级别，sBread 只收 I 及以上 */
    private static void ringAdd(String line, String level) {
        if (line == null) return;
        boolean isD = "D".equals(level);
        synchronized (sRingLock) {
            sRecent.addLast(line);
            while (sRecent.size() > RECENT_CAP) sRecent.removeFirst();
            // 面包屑只收 I 及以上：D 是高频噪音，塞进面包屑会把「最后几步」挤出窗口
            if (!isD) {
                sBread.addLast(line);
                while (sBread.size() > BREADCRUMB_CAP) sBread.removeFirst();
            }
        }
    }

    /** 消费端：一次把队列抽干，攒够 FLUSH_EVERY 条就 flush 一次 */
    private static void drainQueue() {
        ArrayBlockingQueue<String> q = sQueue;
        if (q == null) return;
        List<String> batch = new ArrayList<String>(FLUSH_EVERY);
        int unflushed = 0;
        boolean dirty = false;
        while (true) {
            batch.clear();
            int n = q.drainTo(batch, FLUSH_EVERY);
            if (n <= 0) break;
            for (int i = 0; i < batch.size(); i++) {
                String line = batch.get(i);
                // W 在入队时带着级别标记（前缀 "W\u0001"），消费端据此双写
                boolean isWarn = line.length() > 0 && line.charAt(0) == 'W'
                        && line.length() > 1 && line.charAt(1) == '\u0001';
                if (isWarn) line = line.substring(2);
                if (writeLine(line, isWarn)) dirty = true;
                unflushed++;
            }
            if (unflushed >= FLUSH_EVERY) {
                flushLocked(false);
                unflushed = 0;
                dirty = false;
            }
        }
        if (dirty || unflushed > 0) flushLocked(false);
        maybeTrim();
    }

    /** 上次修剪时间。修剪本身要 listFiles + stat 一堆文件，不能每 200ms 干一次。 */
    private static volatile long sLastTrim = 0L;

    /**
     * 定期修剪：init 时做一次，之后每 {@link #TRIM_MS}（6 小时）一次。
     * 挂在消费线程上，永远不占主线程 —— 用户不会因为「日志满了要删文件」而看到卡顿。
     */
    private static void maybeTrim() {
        try {
            long now = System.currentTimeMillis();
            if (now - sLastTrim < TRIM_MS) return;
            sLastTrim = now;
            trim();
        } catch (Throwable t) {
            Log.i(TAG, "maybeTrim: " + t);
        }
    }

    // ================================================================ 文件 / 轮转 IO

    /** 主文件写一行；isWarn 时同时写 .warn.log */
    private static boolean writeLine(String line, boolean isWarn) {
        if (sDisabled) return false;
        synchronized (sIoLock) {
            try {
                if (sOut == null) return false;
                String day = dayTag(System.currentTimeMillis());
                if (!day.equals(sDayTag)) reopenForDayLocked(day);
                if (sOut == null) return false;
                byte[] b = (line + "\n").getBytes("UTF-8");
                // 先判轮转再写：轮转后 sOut 指向新文件
                if (shouldRotate(sCurSize, b.length)) {
                    rollLocked();
                    if (sOut == null) return false;
                }
                sOut.write(b);
                sCurSize += b.length;
                sBytes += b.length;
                sLines++;
                if (isWarn) {
                    if (sWOut != null) {
                        if (shouldRotate(sWarnSize, b.length)) rollWarnLocked();
                        if (sWOut != null) {
                            sWOut.write(b);
                            sWarnSize += b.length;
                        }
                    }
                }
                return true;
            } catch (Throwable t) {
                failOnce(t);
                return false;
            }
        }
    }

    /** 写盘失败：熔断 + 只在 logcat 留一条。下次 init() 会重置 sDisabled。 */
    private static void failOnce(Throwable t) {
        boolean first = !sDisabled;
        sDisabled = true;
        closeIoLocked();
        if (first) {
            Log.i(TAG, "log write failed, disabled until next init(): " + t);
        }
    }

    private static void flushLocked(boolean sync) {
        synchronized (sIoLock) {
            try { if (sOut != null) sOut.flush(); } catch (Throwable t) { failOnce(t); }
            try { if (sWOut != null) sWOut.flush(); } catch (Throwable t) { failOnce(t); }
            if (sync) {
                try {
                    if (sOut != null) sOut.getFD().sync();
                } catch (Throwable t) {
                    // fd.sync 在部分 ROM 上对 /data 上的普通文件会抛 EINVAL，忽略即可
                    Log.i(TAG, "fd.sync: " + t);
                }
            }
        }
    }

    /**
     * 单文件轮转：当前 → .1，.1 → .2，.2 → .3（.3 起直接删）。
     * FILE_KEEP=3 意味着保留「当前 + .1 + .2」三份。
     */
    private static void rollLocked() {
        try {
            if (sOut != null) { try { sOut.flush(); } catch (Throwable t) {} sOut.close(); }
        } catch (Throwable t) { /* ignore */ }
        sOut = null;
        try {
            if (sCur == null) return;
            // 从最老的开始挪，避免覆盖
            for (int i = FILE_KEEP - 1; i >= 1; i--) {
                File from = new File(rotateName(sCur.getAbsolutePath(), i - 1));
                File to = new File(rotateName(sCur.getAbsolutePath(), i));
                if (!from.exists()) continue;
                if (to.exists()) { try { to.delete(); } catch (Throwable t) {} }
                try { from.renameTo(to); } catch (Throwable t) {}
            }
            // .3 及更老的一律清掉
            for (int i = FILE_KEEP; i < FILE_KEEP + 4; i++) {
                File f = new File(rotateName(sCur.getAbsolutePath(), i));
                if (f.exists()) { try { f.delete(); } catch (Throwable t) {} }
            }
            try { if (sCur.exists()) sCur.delete(); } catch (Throwable t) {}
            openMainLocked();
        } catch (Throwable t) {
            failOnce(t);
        }
    }

    private static void rollWarnLocked() {
        try {
            if (sWOut != null) { try { sWOut.flush(); } catch (Throwable t) {} sWOut.close(); }
        } catch (Throwable t) { /* ignore */ }
        sWOut = null;
        try {
            if (sWarn != null) {
                File one = new File(rotateName(sWarn.getAbsolutePath(), 0));
                if (one.exists()) { try { one.delete(); } catch (Throwable t) {} }
                if (sWarn.exists()) sWarn.renameTo(one);
            }
        } catch (Throwable t) { /* ignore */ }
        openWarnLocked();
    }

    private static void openMainLocked() {
        try {
            sOut = new FileOutputStream(sCur, true);
            sCurSize = sCur.length();
        } catch (Throwable t) {
            sOut = null;
            failOnce(t);
        }
    }

    private static void openWarnLocked() {
        try {
            sWOut = new FileOutputStream(sWarn, true);
            sWarnSize = sWarn.length();
        } catch (Throwable t) {
            sWOut = null;
            // warn 文件打不开不算致命：主文件还能写，只是少了告警副本
            Log.i(TAG, "open warn: " + t);
        }
    }

    /** 跨天：关旧文件、开新的一对 */
    private static void reopenForDayLocked(String day) {
        closeIoLocked();
        try {
            sDayTag = day;
            sCur = new File(sDir, "ksn-" + day + ".log");
            sWarn = new File(sDir, "ksn-" + day + ".warn.log");
            openMainLocked();
            openWarnLocked();
        } catch (Throwable t) {
            failOnce(t);
        }
    }

    private static void closeIoLocked() {
        synchronized (sIoLock) {
            try { if (sOut != null) sOut.close(); } catch (Throwable t) {}
            try { if (sWOut != null) sWOut.close(); } catch (Throwable t) {}
            sOut = null;
            sWOut = null;
        }
    }

    private static String dayTag(long ms) {
        try {
            SimpleDateFormat f = DAY_FMT.get();
            return f.format(new Date(ms));
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static final ThreadLocal<SimpleDateFormat> DAY_FMT = new ThreadLocal<SimpleDateFormat>() {
        @Override
        protected SimpleDateFormat initialValue() {
            return new SimpleDateFormat("yyyyMMdd", Locale.US);
        }
    };

    /**
     * 修剪。两条规则：
     * <ol>
     *   <li>文件名里带的日期超过 {@link #DAY_KEEP} 天的，删；</li>
     *   <li>目录总量超 {@link #DIR_CAP} 时按 mtime 从旧到新删，<b>但不删当天的文件</b>
     *       —— 用户刚复现完问题，正要看今天的日志，绝不能因为总量超了把它删掉。</li>
     * </ol>
     */
    private static void trim() {
        try {
            File d = sDir;
            if (d == null || !d.isDirectory()) return;
            String today = dayTag(System.currentTimeMillis());
            long cutoff = System.currentTimeMillis() - DAY_KEEP * 24L * 60 * 60 * 1000;
            File[] fs = d.listFiles();
            if (fs == null) return;
            List<File> alive = new ArrayList<File>();
            for (int i = 0; i < fs.length; i++) {
                File f = fs[i];
                if (f == null || !f.isFile()) continue;
                String n = f.getName();
                if (F_RUNNING.equals(n) || F_PREV_UNCLEAN.equals(n)) { alive.add(f); continue; }
                // 按 mtime 判老；文件名日期只做辅助（跨时区/时钟回拨时不至于误删）
                if (f.lastModified() < cutoff && !n.contains(today)) {
                    try { f.delete(); } catch (Throwable t) {}
                    continue;
                }
                alive.add(f);
            }
            // 总量修剪
            long total = 0;
            for (int i = 0; i < alive.size(); i++) total += alive.get(i).length();
            if (total <= DIR_CAP) return;
            Collections.sort(alive, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    long x = a.lastModified(), y = b.lastModified();
                    return x < y ? -1 : (x > y ? 1 : 0);
                }
            });
            for (int i = 0; i < alive.size() && total > DIR_CAP; i++) {
                File f = alive.get(i);
                if (f == null) continue;
                String n = f.getName();
                if (F_RUNNING.equals(n) || F_PREV_UNCLEAN.equals(n)) continue;
                if (n.contains(today)) continue;   // 不删当天
                if (f.equals(sCur) || f.equals(sWarn)) continue;
                long len = f.length();
                try {
                    if (f.delete()) total -= len;
                } catch (Throwable t) { /* ignore */ }
            }
        } catch (Throwable t) {
            Log.i(TAG, "trim: " + t);
        }
    }

    // ================================================================ 生命周期

    /**
     * 初始化。幂等，重复调用只是校正开关。
     *
     * <p><b>顺序很重要</b>：这里先以「默认全开、debug 关」工作，把目录/文件/消费线程
     * 全建起来，**之后**才由调用方（KsnApp.boot）读完 {@link KsnAgnes.Cfg} 再调
     * {@link #setEnabled(boolean)} / {@link #setDebug(boolean)} 校正。
     * 为什么不能反过来：读配置本身就可能失败（KsnConfig 解析异常），而此时我们正需要
     * 一条日志把失败记下来。若日志要等配置读成功才能工作，那恰恰是「最需要日志的时刻」
     * 用不了日志。所以日志系统必须能在「配置未知」的状态下先跑起来。
     *
     * <p>还会做三件事：把上次的 {@code current-tail.jsonl} 归档到 prev/、检查
     * {@code .running} 残留、修剪过期文件。
     */
    public static void init(Context ctx) {
        if (ctx == null) return;
        synchronized (KsnLog.class) {
            sCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            sDisabled = false;      // 重试可恢复（上一次可能是磁盘满/IO 抖动）
            sStartMs = System.currentTimeMillis();
            sPid = android.os.Process.myPid();
            sSession = newSession();
            try {
                sVer = versionName(sCtx);
                sVc = versionCode(sCtx);
            } catch (Throwable t) {
                // 版本号拿不到不影响日志本身
            }
            sDir = pickDir(sCtx);
            if (sDir == null) {
                sDisabled = true;
                Log.i(TAG, "init: no writable log dir, disabled");
                return;
            }
            sInited = true;
        }

        // ---- 以下在锁外做，避免 IO 期间阻塞别的线程调 i()/w()
        try { archivePrevTail(); } catch (Throwable t) { Log.i(TAG, "archivePrev: " + t); }
        try { checkPrevUnclean(); } catch (Throwable t) { Log.i(TAG, "prevUnclean: " + t); }
        try { openToday(); } catch (Throwable t) { Log.i(TAG, "openToday: " + t); }
        try { writeRunning(); } catch (Throwable t) { Log.i(TAG, "running: " + t); }
        try { installCrashHandler(); } catch (Throwable t) { Log.i(TAG, "crashhandler: " + t); }
        try { startConsumer(); } catch (Throwable t) { Log.i(TAG, "consumer: " + t); }
        try { trim(); } catch (Throwable t) { Log.i(TAG, "trim: " + t); }
        try {
            // 会话头：一行说明「这次日志从哪来」，排障第一眼要看的就是它
            i("proc", "proc.init", "session " + sSession + " pid " + sPid
                    + " schema " + SCHEMA + " ver " + sVer + "(" + sVc + ")");
        } catch (Throwable t) { /* ignore */ }
    }

    /** 8 位十六进制会话号。用 Random 不用 SecureRandom —— 它不是安全凭据，只要不撞就行。 */
    private static String newSession() {
        try {
            int v = new Random().nextInt();
            String s = Integer.toHexString(v);
            while (s.length() < 8) s = "0" + s;
            return s.substring(s.length() - 8);
        } catch (Throwable t) {
            return "00000000";
        }
    }

    private static String versionName(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
        } catch (Throwable t) {
            return "";
        }
    }

    private static int versionCode(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionCode;
        } catch (Throwable t) {
            return 0;
        }
    }

    /**
     * 选日志目录：优先 files（不会被系统"清理缓存"顺手删掉，用户报障前日志还在），
     * 失败退 cache（可能被系统回收，但聊胜于无），两者都不行就只能关掉日志。
     */
    private static File pickDir(Context c) {
        File f = null;
        try {
            f = new File(c.getFilesDir(), DIR);
            if (f.isDirectory() || f.mkdirs()) {
                // 探一下是否真可写：mkdirs 成功不代表能创建文件（有些 ROM 的 SELinux 会拦）
                File probe = new File(f, ".w");
                if (probe.exists() || probe.createNewFile()) {
                    try { probe.delete(); } catch (Throwable t) {}
                    return f;
                }
            }
        } catch (Throwable t) {
            Log.i(TAG, "filesDir unusable: " + t);
        }
        try {
            f = new File(c.getCacheDir(), DIR);
            if (f.isDirectory() || f.mkdirs()) return f;
        } catch (Throwable t) {
            Log.i(TAG, "cacheDir unusable: " + t);
        }
        return null;
    }

    private static void openToday() {
        synchronized (sIoLock) {
            if (sDir == null) return;
            String today = dayTag(System.currentTimeMillis());
            sDayTag = today;
            sCur = new File(sDir, "ksn-" + today + ".log");
            sWarn = new File(sDir, "ksn-" + today + ".warn.log");
            openMainLocked();
            openWarnLocked();
        }
    }

    /**
     * 上次的 current-tail.jsonl 归档到 prev/。
     * 这份文件是「导出诊断包时临时拼的当前日志尾部」，正常收尾会删掉；
     * 出现了说明上次没走完导出流程，留着给下次打包用。
     */
    private static void archivePrevTail() {
        if (sDir == null) return;
        File tail = new File(sDir, F_CURRENT_TAIL);
        if (!tail.exists()) return;
        File prevDir = new File(sDir, "prev");
        try {
            if (!prevDir.isDirectory() && !prevDir.mkdirs()) return;
            File dst = new File(prevDir, "previous-tail.jsonl");
            if (dst.exists()) { try { dst.delete(); } catch (Throwable t) {} }
            if (!tail.renameTo(dst)) {
                // renameTo 跨文件系统会失败，退化到删除（内容已经没用了）
                try { tail.delete(); } catch (Throwable t) {}
            }
        } catch (Throwable t) {
            Log.i(TAG, "archivePrevTail: " + t);
        }
    }

    /**
     * 检查 {@code .running} 残留 —— <b>这是一个近似信号，不是权威信号</b>。
     *
     * <p>init 时写 .running，shutdown 时删。但 Android 真机上：
     * <ul>
     *   <li>正常情况下进程是「被系统回收」的，<b>根本不调 Application.onTerminate()</b>
     *       （onTerminate 只在模拟器/极少数情形下被调），所以 KSN 永远等不到
     *       shutdown()，.running 必然残留；</li>
     *   <li>用户在设置里「强行停止」，进程被 SIGKILL，走不到任何 Java 收尾；</li>
     *   <li>LMK 低内存杀进程，同样是 SIGKILL。</li>
     * </ul>
     * 因此「发现残留」只能说明「上次没正常收尾」，<b>不能据此断定上次崩了</b>。
     * 真正权威的崩溃信号是日志里的 {@code crash.uncaught} 记录（由 UncaughtExceptionHandler 写）。
     * 这里只做一件有用的事：把上次的 pid 记下来，如果和这次的 pid 不同，
     * 说明是「上一个进程留下的」，写一条 W 供参考，然后把文件改名留档。
     *
     * <p>（如果 pid 相同，说明是我们自己重复 init 了，不算残留。）
     */
    private static void checkPrevUnclean() {
        if (sDir == null) return;
        File f = new File(sDir, F_RUNNING);
        if (!f.exists()) return;
        String raw = null;
        try {
            raw = readSmall(f, 512);
        } catch (Throwable t) { /* ignore */ }
        try { f.renameTo(new File(sDir, F_PREV_UNCLEAN)); } catch (Throwable t) {}
        if (raw == null || raw.length() == 0) return;
        int prevPid = -1;
        String prevSess = "";
        long prevStart = 0L;
        try {
            JSONObject o = new JSONObject(raw);
            prevPid = o.optInt("pid", -1);
            prevSess = o.optString("session", "");
            prevStart = o.optLong("startTs", 0L);
        } catch (Throwable t) { /* 内容坏了就只报"有残留" */ }
        if (prevPid == sPid) return;   // 同进程重复 init，不是残留
        w("proc", "proc.prev_unclean",
                "上次未正常收尾（近似信号，非崩溃证据） prev_session=" + prevSess
                        + " prev_pid=" + prevPid + " prev_start=" + prevStart);
    }

    /** 读小文件为 UTF-8 串；超 limit 字节截断 */
    private static String readSmall(File f, int limit) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long len = raf.length();
            int n = (int) Math.min(len, limit);
            byte[] b = new byte[n];
            raf.readFully(b);
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (raf != null) raf.close(); } catch (Throwable t) {}
        }
    }

    /** 写 .running 存活标记 */
    private static void writeRunning() {
        if (sDir == null) return;
        JSONObject o = new JSONObject();
        try {
            o.put("session", sSession);
            o.put("pid", sPid);
            o.put("startTs", sStartMs);
            o.put("ver", sVer);
        } catch (Throwable t) { /* ignore */ }
        writeSmallLocked(new File(sDir, F_RUNNING), o.toString());
    }

    /** 覆盖写小文件（.running / .crash 这类单行状态文件） */
    private static void writeSmallLocked(File f, String content) {
        FileOutputStream fo = null;
        try {
            fo = new FileOutputStream(f, false);
            fo.write(content.getBytes("UTF-8"));
            fo.flush();
        } catch (Throwable t) {
            Log.i(TAG, "writeSmall " + f.getName() + ": " + t);
        } finally {
            try { if (fo != null) fo.close(); } catch (Throwable t) {}
        }
    }

    /** 起消费线程。HandlerThread 自带 Looper，比裸 Thread + sleep 省电也更守规矩。 */
    private static void startConsumer() {
        if (sThread != null) return;
        HandlerThread t = new HandlerThread("ksn-log");
        t.start();
        sThread = t;
        sHandler = new Handler(t.getLooper());
        sHandler.postDelayed(sDrain, DRAIN_MS);
    }

    /**
     * 收尾。删 .running，等队列抽干，停消费线程。
     *
     * <p>注意：Android 真机上这个方法<b>大概率不会被调用</b>（见 {@link #checkPrevUnclean()}），
     * 所以不能把「必须落盘」的东西托付给它。它的主要用途是显式退出/测试。
     */
    public static void shutdown() {
        try { i("proc", "proc.shutdown", "shutdown session " + sSession); } catch (Throwable t) {}
        sInited = false;
        try {
            // 尽力抽干：给消费线程一点时间把剩下的写完
            ArrayBlockingQueue<String> q = sQueue;
            if (q != null) {
                List<String> rest = new ArrayList<String>();
                q.drainTo(rest);
                for (int i = 0; i < rest.size(); i++) {
                    String line = rest.get(i);
                    boolean isWarn = line.length() > 1 && line.charAt(0) == 'W' && line.charAt(1) == '\u0001';
                    if (isWarn) line = line.substring(2);
                    writeLine(line, isWarn);
                }
            }
        } catch (Throwable t) {
            Log.i(TAG, "shutdown drain: " + t);
        }
        try { flushLocked(true); } catch (Throwable t) {}
        try {
            HandlerThread t = sThread;
            sThread = null;
            sHandler = null;
            if (t != null) t.quitSafely();
        } catch (Throwable t) { /* ignore */ }
        try {
            if (sDir != null) {
                File f = new File(sDir, F_RUNNING);
                if (f.exists()) f.delete();
            }
        } catch (Throwable t) {}
        synchronized (sIoLock) { closeIoLocked(); }
    }

    /**
     * 标记「正常退出」。与 shutdown 的区别：不拆 IO、不停线程，只删 .running，
     * 用于「我们确实知道自己要退出了」的场合（例如更新器自杀重启）。
     */
    public static void markCleanExit() {
        try {
            i("proc", "proc.clean_exit", "clean exit session " + sSession);
            flushLocked(true);
        } catch (Throwable t) {}
        try {
            if (sDir != null) {
                File f = new File(sDir, F_RUNNING);
                if (f.exists()) f.delete();
            }
        } catch (Throwable t) {}
    }

    // ================================================================ 崩溃链

    /**
     * 挂 UncaughtExceptionHandler。<b>关键约束</b>：
     * <ol>
     *   <li>先落盘（fatalSync + 面包屑 + 崩溃标记），<b>再</b>透传给原来的 handler ——
     *       透传之后进程随时可能被系统干掉，此时再想写文件就来不及了；</li>
     *   <li>透传写在 finally 里，且 {@code if(prev!=null)} 判断 —— 绝不能吞掉宿主的
     *       崩溃处理（学通自己的 handler 要上报/弹窗，吞了会改变线上行为）；</li>
     *   <li>整段包 try/catch(Throwable)：日志系统在这里抛异常，等于把用户的崩溃现场
     *       彻底毁掉，比不记日志还糟。</li>
     * </ol>
     */
    private static void installCrashHandler() {
        final Thread.UncaughtExceptionHandler prev = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread t, Throwable e) {
                try {
                    fatalSync(t, e);
                    dumpBreadcrumbs();
                    writeCrashMarker(t, e);
                } catch (Throwable x) {
                    // 这里只能走 logcat：再调 KsnLog 就递归了
                    Log.i(TAG, "crash handler failed: " + x);
                } finally {
                    if (prev != null) prev.uncaughtException(t, e);
                }
            }
        });
    }

    /** F 级：同步写 + flush + fsync。崩溃现场必须真正落到磁盘，不能留在页缓存里。 */
    private static void fatalSync(Thread t, Throwable e) {
        try {
            if (sDisabled || sDir == null) {
                Log.i(TAG, "fatal: " + (e == null ? "?" : e.toString()));
                return;
            }
            String line = buildLine(System.currentTimeMillis(),
                    uptimeMs(), sPid, t == null ? "?" : clip(t.getName(), 40),
                    sSession, sVer, sVc, "F", "crash", "crash.uncaught",
                    null, null,
                    "未捕获异常 thread=" + (t == null ? "?" : t.getName()),
                    null, errJson(e));
            writeLine(line, true);   // F 也进 warn 文件
            flushLocked(true);       // fsync
            ringAdd(line, "F");
        } catch (Throwable x) {
            Log.i(TAG, "fatalSync: " + x);
        }
    }

    /** 把面包屑作为独立一段追加到主文件 + warn 文件，便于事后还原「崩溃前最后几步」 */
    private static void dumpBreadcrumbs() {
        try {
            if (sDisabled) return;
            List<String> lines = breadcrumbLines();
            for (int i = 0; i < lines.size(); i++) {
                writeLine(lines.get(i), true);
            }
            flushLocked(false);
        } catch (Throwable t) {
            Log.i(TAG, "dumpBreadcrumbs: " + t);
        }
    }

    /**
     * 面包屑渲染成 JSONL 行（一条记一行，不塞进一个巨大对象里 ——
     * 崩溃时我们要的是能直接 grep 的独立行，不是嵌套结构）。
     */
    private static List<String> breadcrumbLines() {
        List<String> out = new ArrayList<String>();
        List<String> snap;
        synchronized (sRingLock) {
            snap = new ArrayList<String>(sBread);
        }
        for (int i = 0; i < snap.size(); i++) {
            out.add(buildLine(System.currentTimeMillis(), uptimeMs(), sPid,
                    "ksn-log", sSession, sVer, sVc, "I", "crash", "crash.breadcrumb",
                    null, null, snap.get(i), null, null));
        }
        return out;
    }

    /** 写崩溃标记 logs/.crash，内容 {ts,session,type,msg,thread} */
    private static void writeCrashMarker(Thread t, Throwable e) {
        if (sDir == null) return;
        JSONObject o = new JSONObject();
        try {
            o.put("ts", tsOf(System.currentTimeMillis()));
            o.put("session", sSession);
            o.put("type", e == null ? "" : e.getClass().getName());
            o.put("msg", clip(redact(e == null ? "" : String.valueOf(e.getMessage())), MSG_CAP));
            o.put("thread", t == null ? "?" : clip(t.getName(), 40));
        } catch (Throwable x) { /* ignore */ }
        writeSmallLocked(new File(sDir, F_CRASH), o.toString());
    }

    // ================================================================ 对外日志接口

    /**
     * 日志总开关。关闭后 D/I/W/E/F 全部直接 return（连队列都不进，零开销）。
     * 但 F 级崩溃链**不受此开关影响** —— 用户关掉日志也可能崩，崩溃现场永远要留证据。
     */
    public static void setEnabled(boolean on) {
        sEnabled = on;
    }

    /** D 级开关。默认关：注入循环/心跳这类高频点都打 D，默认打开会把文件刷爆。 */
    public static void setDebug(boolean on) {
        sDebug = on;
    }

    public static boolean enabled() {
        return sEnabled && !sDisabled && sInited;
    }

    public static void d(String module, String event, String msg) {
        log("D", module, event, null, null, msg, null, null);
    }

    public static void i(String module, String event, String msg) {
        log("I", module, event, null, null, msg, null, null);
    }

    public static void w(String module, String event, String msg) {
        log("W", module, event, null, null, msg, null, null);
    }

    public static void e(String module, String event, Throwable t) {
        log("E", module, event, null, null, t == null ? "" : String.valueOf(t.getMessage()),
                null, t);
    }

    /**
     * 主入口：带 data 的结构化日志。
     *
     * @param module 模块名（proc / web / exam / work / tiku / model / sign / upd / ui）
     * @param event  事件名（点分，如 web.gate）；事件名不要自己发明，用方案表里的
     * @param op     关联的操作号，可为 null
     * @param msg    人类可读短消息，可为 null；会过 redact
     * @param data   结构化数据，可为 null；会过 {@link #redactData(JSONObject)}
     */
    public static void mod(String module, String event, String op, String msg, JSONObject data) {
        log("I", module, event, op, null, msg, data, null);
    }

    /**
     * 内部统一入口。所有级别都从这里走，保证字段拼装只有一处、脱敏不会漏。
     *
     * <p>分流策略：
     * <ul>
     *   <li>F：同步写 + fsync</li>
     *   <li>E：同步写主文件 + warn 文件</li>
     *   <li>W：入队（带 "W\u0001" 前缀），消费端双写</li>
     *   <li>I / D：入队</li>
     * </ul>
     * 入队的行**在入队前就已渲染并脱敏完毕**，所以内存环里存的和文件里的一模一样。
     */
    private static void log(String level, String module, String event, String op, String page,
                            String msg, JSONObject data, Throwable err) {
        // 总开关 + 熔断 + 级别过滤，全部在拼字符串之前判掉（省一次 redact 的正则开销）
        if (sDisabled) return;
        if (level == null) return;
        boolean fatal = "F".equals(level);
        if (!fatal && !sEnabled) return;
        if (!levelEnabled(level, sDebug)) return;

        try {
            if (!sInited && sDir == null) {
                // 还没 init：只留 logcat，别把宿主卡住
                Log.i(TAG, level + " " + module + "/" + event + " " + msg);
                return;
            }
            JSONObject safe = data == null ? null : redactData(data);
            String dataJson = safe == null || safe.length() == 0 ? null : safe.toString();
            String errJson = err == null ? null : errJson(err);
            String sMsg = msg == null ? null : clip(redact(msg), MSG_CAP);
            String line = buildLine(System.currentTimeMillis(), uptimeMs(), sPid,
                    threadName(), sSession, sVer, sVc, level, module, event,
                    op, page, sMsg, dataJson, errJson);

            if (fatal) {
                writeLine(line, true);
                flushLocked(true);
                ringAdd(line, level);
                return;
            }
            if ("E".equals(level)) {
                writeLine(line, true);   // 同步写，保证崩溃前错误已在盘上
                flushLocked(false);
                ringAdd(line, level);
                return;
            }
            if ("W".equals(level)) {
                enqueue("W\u0001" + line, level);
                return;
            }
            enqueue(line, level);
        } catch (Throwable t) {
            // 绝不递归
            Log.i(TAG, "log failed: " + t);
        }
    }

    /** 进程已运行毫秒数（不含深睡）；拿不到就退化成 0 */
    private static long uptimeMs() {
        try {
            return android.os.SystemClock.elapsedRealtime();
        } catch (Throwable t) {
            return 0L;
        }
    }

    // ================================================================ 操作号

    /**
     * 开一个操作号，形如 {@code OP-3f2a}。用于把一次「答一道题」「签一次到」的
     * 跨模块日志串起来：同一个 op 值出现在 tiku.* / model.* / web.* 里，
     * grep 一个 op 就能看到全链路。
     *
     * <p>只 4 位十六进制（65536 个值）：日志里同时存在的操作不会多到这个量级，
     * 短一点人眼也好认。
     */
    public static String newOp(String kind) {
        String op;
        try {
            int v = new Random().nextInt(0x10000);
            String s = Integer.toHexString(v);
            while (s.length() < 4) s = "0" + s;
            op = "OP-" + s.substring(s.length() - 4);
        } catch (Throwable t) {
            op = "OP-0000";
        }
        try {
            mod(kind == null ? "op" : kind, "op.open", op, null, null);
        } catch (Throwable t) { /* ignore */ }
        return op;
    }

    /** 关一个操作号。why 只在失败时有意义，成功时传 null 即可。 */
    public static void endOp(String op, boolean ok, String why) {
        try {
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            if (why != null && why.length() > 0) o.put("why", why);
            mod("op", "op.end", op, null, o);
        } catch (Throwable t) { /* ignore */ }
    }

    // ================================================================ 查询接口

    /**
     * 最近 n 行（内存环）。给设置页「查看最近日志」用。
     * 返回的是**已脱敏**的行，可以直接展示，不会漏敏感数据。
     */
    public static String recent(int n) {
        if (n <= 0) return "";
        StringBuilder sb = new StringBuilder(1024);
        List<String> snap;
        synchronized (sRingLock) {
            snap = new ArrayList<String>(sRecent);
        }
        int from = Math.max(0, snap.size() - n);
        for (int i = from; i < snap.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(snap.get(i));
        }
        return sb.toString();
    }

    /** 面包屑快照（I 及以上），导出诊断包用 */
    public static JSONArray breadcrumbs() {
        JSONArray arr = new JSONArray();
        try {
            List<String> snap;
            synchronized (sRingLock) {
                snap = new ArrayList<String>(sBread);
            }
            for (int i = 0; i < snap.size(); i++) {
                try { arr.put(snap.get(i)); } catch (Throwable t) {}
            }
        } catch (Throwable t) { /* ignore */ }
        return arr;
    }

    /**
     * app.js 的上报入口。入参是一段 JSON 串：{@code {"mod":"web","event":"web.gate","data":{...}}}。
     *
     * <p>这是**不可信输入**：来自 WebView 里的 JS，可能是任意串。所以：
     * 解析失败静默丢弃、字段做长度裁剪、data 走完整键级脱敏。
     * 绝不能因为一段坏 JSON 而抛异常回到 JS 层（那会让答题引擎停摆）。
     */
    public static String jsBridge(String json) {
        if (json == null || json.length() == 0) return "ERR:empty";
        try {
            JSONObject o = new JSONObject(json);
            String m = clip(o.optString("mod", "web"), 32);
            String ev = clip(o.optString("event", "web.unknown"), 64);
            JSONObject data = o.optJSONObject("data");
            String msg = null;
            if (data != null) msg = clip(data.optString("msg", ""), MSG_CAP);
            mod(m, ev, null, msg, data);
            return "OK";
        } catch (Throwable t) {
            // 坏输入只记一条 D（默认关，不刷屏），且**不**把原文回显
            try { d("web", "web.js.bad", "jsBridge parse fail: " + t.getClass().getSimpleName()); }
            catch (Throwable x) { /* ignore */ }
            return "ERR:parse";
        }
    }

    // ================================================================ 状态 / 诊断

    /**
     * 一行状态摘要，给设置页状态行用。形如：
     * {@code 会话 4f1c9a2e · 3421 行 · 1.2 MB · 丢弃 0}
     */
    public static String stats() {
        StringBuilder sb = new StringBuilder(96);
        try {
            sb.append("会话 ").append(sSession);
            sb.append(" · ").append(sLines).append(" 行");
            long bytes = sBytes > 0 ? sBytes : fileSize();
            sb.append(" · ").append(mbText(bytes));
            sb.append(" · 丢弃 ").append(sDropped);
            if (sDisabled) sb.append(" · 已停写");
            else if (!sEnabled) sb.append(" · 已关闭");
        } catch (Throwable t) {
            return "会话 " + sSession;
        }
        return sb.toString();
    }

    /** 当前文件实际大小（sBytes 只是本进程写的量，跨进程重启后要读盘） */
    private static long fileSize() {
        try {
            return sCur == null ? 0L : sCur.length();
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String mbText(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < MB) return (bytes / 1024) + " KB";
        // 保留一位小数：一屏里 1.2MB / 12.4MB 的可读性比 1MB / 12MB 好
        long tenth = bytes * 10 / MB;
        return (tenth / 10) + "." + (tenth % 10) + " MB";
    }

    /** 日志目录（给「打开日志目录」按钮显示绝对路径） */
    public static File logDir(Context ctx) {
        try {
            if (sDir != null) return sDir;
            if (ctx == null) return null;
            Context c = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            return new File(c.getFilesDir(), DIR);
        } catch (Throwable t) {
            return null;
        }
    }

    // ================================================================ 诊断包导出

    /** 导出目录：日志目录下的 export/ */
    static final String EXPORT_SUB = "export";
    /** 诊断包未压缩总量上限 8MB（超了按「最新优先」保留） */
    static final long EXPORT_TOTAL_CAP = 8L * MB;
    /** 包内单个日志文件上限 4MB（从尾部截，保证留最近记录） */
    static final long EXPORT_FILE_CAP = 4L * MB;
    /** export/ 只留最近 3 个 zip */
    static final int EXPORT_KEEP = 3;
    /** 给 manifest/environment/config/user_description 四个小文件预留的字节数 */
    static final long EXPORT_META_RESERVE = 64L * 1024;

    /** URI 三级降级的实际级别：1 = androidx FileProvider，2 = 手工拼 content://，3 = file:// */
    public static final int URI_FILEPROVIDER = 1;
    public static final int URI_MANUAL = 2;
    public static final int URI_FILE = 3;
    private static volatile int sLastUriLevel = 0;

    /** 上一次分享实际走的 URI 级别（设置页/验收脚本可据此判断降级结果） */
    public static int lastUriLevel() {
        return sLastUriLevel;
    }

    /** 打包字段说明，随包带一份，省得收到包的人来问每个字段什么意思 */
    static final String SCHEMA_MD =
            "# KSN 日志字段说明 (schema " + SCHEMA + ")\n"
          + "\n"
          + "每行一条 JSONL，一个对象。字段：\n"
          + "\n"
          + "- ts：本地时间 ISO-8601，带时区偏移\n"
          + "- up_ms：进程已运行毫秒数（不含深睡），对齐时间线用\n"
          + "- pid / tid：进程号 / 线程名\n"
          + "- session：本次进程的会话号，同一进程内所有行相同\n"
          + "- ver / vc：宿主 versionName / versionCode\n"
          + "- level：D 调试 / I 信息 / W 告警 / E 错误 / F 致命\n"
          + "- module：模块名，如 web / exam / tiku / model / sign / log\n"
          + "- event：点分事件名，如 web.gate\n"
          + "- op：操作号，同一道题的跨模块日志共用一个\n"
          + "- msg：人类可读短消息（已脱敏，上限 512 字）\n"
          + "- data：结构化数据（已做键级脱敏；题干/选项/答案整键丢弃）\n"
          + "- err：异常对象（type / msg / stack，堆栈最多 64 行）\n"
          + "\n"
          + "包内布局：\n"
          + "\n"
          + "- manifest.json：报告号、版本、会话、创建时间、截断标记与文件清单\n"
          + "- environment.json：系统/机型/ABI/语言/包名版本/屏幕/内存\n"
          + "- config.redacted.json：用户配置，卡密已打码、密码与密钥已置 [redacted]\n"
          + "- user_description.txt：用户自述的三段（做了什么 / 原本期待 / 实际出现）\n"
          + "- logs/current.jsonl：当前会话日志\n"
          + "- logs/current.warn.log：当前会话的 W 及以上\n"
          + "- logs/previous-tail.jsonl：上一次会话的尾部\n"
          + "- crashes/crash.json：最近一次未捕获异常的记录（没有就不带）\n"
          + "- crashes/breadcrumbs.jsonl：崩溃前最后 200 条 I 及以上\n"
          + "\n"
          + "有界规则：未压缩总量不超过 8MB，单文件最多留最新 4MB（从尾部截）；\n"
          + "任何源文件读失败会在包内留 <名字>.FAILED.txt 并写明原因，不影响打包。\n";

    /**
     * 导出诊断包。
     *
     * <p>流程（3-适配方案.md §7.1）：
     * <ol>
     *   <li>把队列里攒的日志落盘，包内才看得见「刚才发生的事」；</li>
     *   <li>建临时目录 {@code getCacheDir()/ksn-export-<ts>-<id>/}；</li>
     *   <li>拷日志（单文件最多留最新 4MB，从尾部截，切点对齐换行）；</li>
     *   <li>写 manifest.json / environment.json / config.redacted.json / user_description.txt；</li>
     *   <li>有崩溃产物就拷 crashes/（crash.json + breadcrumbs.jsonl）；</li>
     *   <li>ZipOutputStream 打包到 {@code logs/export/diagnostic-<ts>-<id>.zip}；</li>
     *   <li>清临时目录，修剪 export/ 只留最近 3 个，返回 zip 绝对路径。</li>
     * </ol>
     *
     * <p>不打包：人脸照、ksn_update.apk、lg.dex、数据库、截图 —— 这里只按名字挑固定几个
     * 日志/元数据文件，其余文件天然进不了包。
     *
     * @return 成功返回 zip 的绝对路径；失败返回 {@code "ERR:<原因>"}，绝不抛异常
     */
    public static String exportBundle(Context ctx, String what, String expect, String actual) {
        if (ctx == null) return "ERR:无 context";
        File tmp = null;
        try {
            Context c = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            File logs = logDir(c);
            if (logs == null) return "ERR:日志目录不可用";
            // 队列里可能还攒着几百毫秒内的行，先落盘；失败也不影响后面
            try { flushLocked(false); } catch (Throwable t) { /* ignore */ }
            try { drainQueue(); } catch (Throwable t) { /* ignore */ }

            long now = System.currentTimeMillis();
            String stamp = fmtTime(now, "yyyyMMdd-HHmmss");
            String id = hexId();
            if (stamp == null) stamp = "00000000-000000";

            File cache = c.getCacheDir();
            if (cache == null) return "ERR:缓存目录不可用";
            tmp = new File(cache, "ksn-export-" + stamp + "-" + id);
            File logsOut = new File(tmp, "logs");
            File crashOut = new File(tmp, "crashes");
            if (!logsOut.isDirectory() && !logsOut.mkdirs()) return "ERR:临时目录建不出来";

            long[] dropped = new long[] { 0L };
            boolean[] anyTrunc = new boolean[] { false };
            List<String> cutNames = new ArrayList<String>();

            // ---- 1) 拷日志：当前 / warn / 上次 tail（单文件 4MB 上限，从尾部截） ----
            File cur = sCur != null && sCur.isFile() ? sCur : newest(logs, ".log", ".warn.log");
            File warn = sWarn != null && sWarn.isFile() ? sWarn : newest(logs, ".warn.log", null);
            File prev = new File(new File(logs, "prev"), "previous-tail.jsonl");

            copyInto(cur, new File(logsOut, "current.jsonl"), EXPORT_FILE_CAP,
                    dropped, anyTrunc, cutNames, "current.jsonl");
            copyInto(warn, new File(logsOut, "current.warn.log"), EXPORT_FILE_CAP,
                    dropped, anyTrunc, cutNames, "current.warn.log");
            copyInto(prev, new File(logsOut, "previous-tail.jsonl"), EXPORT_FILE_CAP,
                    dropped, anyTrunc, cutNames, "previous-tail.jsonl");
            try { writeTextFile(new File(logsOut, "SCHEMA.md"), SCHEMA_MD); }
            catch (Throwable t) { /* 说明文件丢了不影响日志本体 */ }
            // TEMP-PROBE: 三个日志源的选取结果（哪个文件、多大、是否为空）
            Log.i(TAG, "TEMP-PROBE step1 logs src cur=" + (cur == null ? "null" : cur.getName() + "/" + cur.length())
                    + " warn=" + (warn == null ? "null" : warn.getName() + "/" + warn.length())
                    + " prev=" + (prev.isFile() ? "yes/" + prev.length() : "no")
                    + " tmp=" + tmp.getAbsolutePath());

            // ---- 2) 崩溃产物（有才带） ----
            File crashMarker = new File(logs, F_CRASH);
            boolean hasCrash = false;
            if (crashMarker.isFile()) {
                String raw = readSmall(crashMarker, 32 * 1024);
                if (raw != null && raw.length() > 0) {
                    JSONObject co;
                    try { co = new JSONObject(raw); }
                    catch (Throwable t) { co = new JSONObject(); co.put("_raw", clip(redact(raw), MSG_CAP)); }
                    if (crashOut.mkdirs() || crashOut.isDirectory()) {
                        try { writeTextFile(new File(crashOut, "crash.json"), co.toString(2)); hasCrash = true; }
                        catch (Throwable t) { /* ignore */ }
                    }
                }
            }
            try {
                JSONArray bc = breadcrumbs();
                if (bc != null && bc.length() > 0) {
                    if (crashOut.isDirectory() || crashOut.mkdirs()) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < bc.length(); i++) {
                            sb.append(bc.optString(i, "")).append('\n');
                        }
                        writeTextFile(new File(crashOut, "breadcrumbs.jsonl"), sb.toString());
                        hasCrash = true;
                    }
                }
            } catch (Throwable t) { /* ignore */ }
            if (!hasCrash) { try { deleteTree(crashOut); } catch (Throwable t) {} }

            // ---- 3) 有界：总量超 8MB 时按「最新优先」丢 ----
            long budget = EXPORT_TOTAL_CAP - EXPORT_META_RESERVE;
            long total = dirSize(tmp);
            if (total > budget) {
                anyTrunc[0] = true;
                // 顺序就是「从最旧到最新」：上次 tail → warn → 当前
                File[] order = new File[] {
                        new File(logsOut, "previous-tail.jsonl"),
                        new File(logsOut, "current.warn.log"),
                        new File(logsOut, "current.jsonl")
                };
                for (int i = 0; i < order.length && total > budget; i++) {
                    File f = order[i];
                    if (f == null || !f.isFile()) continue;
                    long len = f.length();
                    long keep = budget - (total - len);
                    if (keep >= len) continue;
                    if (keep <= 0) {
                        if (f.delete()) { total -= len; dropped[0] += len; }
                        continue;
                    }
                    if (shrinkTailTo(f, keep, dropped)) {
                        anyTrunc[0] = true;
                        total = dirSize(tmp);
                    }
                }
            }

            // ---- 4) 四个元数据文件 ----
            String configRedacted;
            try { configRedacted = redactConfig(readConfigRaw(c)).toString(2); }
            catch (Throwable t) { configRedacted = "{\"_error\":\"" + clip(redact(String.valueOf(t.getMessage())), 200) + "\"}"; }
            try { writeTextFile(new File(tmp, "config.redacted.json"), configRedacted); }
            catch (Throwable t) { /* ignore */ }

            try { writeTextFile(new File(tmp, "environment.json"), buildEnvironment(c).toString(2)); }
            catch (Throwable t) { /* ignore */ }

            // 描述三段是可选加分项：全空（一键导出的常态）时整个文件不写，
            // 免得包里多一个只写着占位符的空壳。有内容才落盘。
            try {
                String desc = buildUserDesc(what, expect, actual);
                if (desc != null && desc.trim().length() > 0) {
                    writeTextFile(new File(tmp, "user_description.txt"), desc);
                }
            }
            catch(Throwable t) { /* ignore */ }
            // TEMP-PROBE: 脱敏后的关键字段（不含任何原文；验收时对照 config.redacted.json 看是否一致）
            try {
                JSONObject cf = new JSONObject(configRedacted);
                StringBuilder cb = new StringBuilder();
                java.util.Iterator<?> it = cf.keys();
                while (it.hasNext()) {
                    String k = String.valueOf(it.next());
                    String lk = k.toLowerCase(Locale.US);
                    if (lk.indexOf("key") >= 0 || lk.indexOf("password") >= 0
                            || lk.indexOf("token") >= 0 || lk.indexOf("secret") >= 0) {
                        if (cb.length() > 0) cb.append(", ");
                        cb.append(k).append('=').append(cf.opt(k));
                    }
                }
                Log.i(TAG, "TEMP-PROBE step4 config.redacted 凭据字段: " + cb);
            } catch (Throwable t) {
                Log.i(TAG, "TEMP-PROBE step4 config parse fail: " + t);
            }

            // ---- 5) 打包 ----
            File exportDir = new File(logs, EXPORT_SUB);
            if (!exportDir.isDirectory() && !exportDir.mkdirs()) return "ERR:导出目录建不出来";
            File zip = new File(exportDir, "diagnostic-" + stamp + "-" + id + ".zip");
            try { if (zip.exists()) zip.delete(); } catch (Throwable t) {}
            // TEMP-PROBE: 打包前临时目录里的条目（zip 布局就是这些的相对路径）
            try {
                List<File> pl = new ArrayList<File>();
                collectFiles(tmp, "", pl);
                StringBuilder pb = new StringBuilder();
                for (int i = 0; i < pl.size(); i++) {
                    if (i > 0) pb.append(", ");
                    pb.append(relName(tmp, pl.get(i))).append('(').append(pl.get(i).length()).append(')');
                }
                Log.i(TAG, "TEMP-PROBE step5 pre-zip files: " + pb);
            } catch (Throwable t) { /* ignore */ }
            if (!zipDir(tmp, zip, cutNames, dropped, anyTrunc)) {
                try { if (zip.exists()) zip.delete(); } catch (Throwable t) {}
                return "ERR:打包失败";
            }
            // TEMP-PROBE: zip 落了没有、多大、截断情况
            Log.i(TAG, "TEMP-PROBE step5 zip=" + zip.getAbsolutePath()
                    + " exists=" + zip.isFile() + " bytes=" + zip.length()
                    + " truncated=" + anyTrunc[0] + " dropped=" + dropped[0]
                    + " cut=" + cutNames);

            // ---- 6) 清理临时目录 + 修剪 export/ ----
            try { deleteTree(tmp); } catch (Throwable t) { /* ignore */ }
            tmp = null;
            try { pruneExport(exportDir); } catch (Throwable t) { /* ignore */ }

            try {
                JSONObject o = new JSONObject();
                o.put("zip", zip.getName());
                o.put("bytes", zip.length());
                o.put("truncated", anyTrunc[0]);
                o.put("dropped_bytes", dropped[0]);
                i("log", "log.export", zip.getName() + " " + zip.length() + "B truncated="
                        + anyTrunc[0] + " dropped=" + dropped[0]);
            } catch (Throwable t) { /* ignore */ }

            return zip.getAbsolutePath();
        } catch (Throwable t) {
            try { if (tmp != null) deleteTree(tmp); } catch (Throwable x) { /* ignore */ }
            return "ERR:" + clip(redact(String.valueOf(t)), 200);
        }
    }

    /**
     * 分享诊断包（§7.4）：ACTION_SEND + EXTRA_STREAM + setClipData + 读权限 + createChooser。
     *
     * <p>URI 走三级降级，与 {@code KsnUpdater.installUri} 同一套做法：
     * <ol>
     *   <li>先拷一份到 {@code getExternalFilesDir(null)} —— 厂商标安装器/微信对
     *       {@code /data/data} 下的 {@code content://} 常读不到（KsnUpdater.java:627 踩过）；</li>
     *   <li>反射 androidx.core.content.FileProvider + 宿主已有 authority（不新增 provider）；</li>
     *   <li>反射失败就手工拼 {@code content://<authority>/<绝对路径去首斜杠>}；</li>
     *   <li>再失败退 {@code file://}（会抛 FileUriExposedException，但至少留个明确的异常）。</li>
     * </ol>
     *
     * @return {@code "OK:<级别说明>"} 或 {@code "ERR:<原因>"}
     */
    public static String shareBundle(Context ctx, String zipPath) {
        if (ctx == null) return "ERR:无 context";
        if (zipPath == null || zipPath.length() == 0) return "ERR:没有诊断包路径";
        try {
            File zip = new File(zipPath);
            if (!zip.isFile()) return "ERR:诊断包不存在";

            // 1) 先拷到外部私有目录：厂商 ROM 的分享目标读 /data/data 常失败
            File share = zip;
            try {
                File ed = ctx.getExternalFilesDir(null);
                if (ed != null && (ed.isDirectory() || ed.mkdirs())) {
                    File ex = new File(ed, zip.getName());
                    if (copyFile(zip, ex) && ex.length() == zip.length()) share = ex;
                }
            } catch (Throwable t) { Log.i(TAG, "share: 外部拷贝失败 " + t); }
            // TEMP-PROBE: 验收时要看出「分享用的是外部副本还是 /data/data 原件」
            Log.i(TAG, "TEMP-PROBE share-file=" + share.getAbsolutePath()
                    + " external=" + (share != zip) + " len=" + share.length());

            String auth = providerAuthority(ctx);
            Uri u = null;
            int level = URI_FILE;
            try {
                Class<?> fc = Class.forName("androidx.core.content.FileProvider");
                Method m = fc.getMethod("getUriForFile", Context.class, String.class, File.class);
                Object obj = m.invoke(null, ctx, auth, share);
                if (obj instanceof Uri) { u = (Uri) obj; level = URI_FILEPROVIDER; }
            } catch (Throwable t) {
                // TEMP-PROBE: 这一行出现就说明第 1 级（FileProvider 反射）挂了，会降到第 2 级
                Log.i(TAG, "TEMP-PROBE level1-failed=" + t);
            }
            if (u == null) {
                try {
                    u = Uri.parse("content://" + auth + "/" + share.getAbsolutePath().substring(1));
                    if (u != null) level = URI_MANUAL;
                } catch (Throwable t) { u = null; }
            }
            if (u == null) { u = Uri.fromFile(share); level = URI_FILE; }
            sLastUriLevel = level;
            // TEMP-PROBE: 三级降级的最终判定，验收时以这一行为准
            Log.i(TAG, "TEMP-PROBE uri-level=" + level + " (" + uriLevelText(level) + ") uri=" + u);
            // 外部目录里的副本也要修剪：否则每导一次就多一个 ≤8MB 的文件，永不回收
            try { pruneExport(share.getParentFile()); } catch (Throwable t) { /* ignore */ }

            Intent i = new Intent(Intent.ACTION_SEND);
            i.setType("application/zip");
            i.putExtra(Intent.EXTRA_STREAM, u);
            i.putExtra(Intent.EXTRA_SUBJECT, "KSN 诊断包 " + zip.getName());
            // setClipData 必须：部分 ROM 只认 ClipData 里带的 URI，否则拒读
            try {
                ClipData cd = ClipData.newRawUri("ksn-diag", u);
                i.setClipData(cd);
            } catch (Throwable t) { Log.i(TAG, "share: setClipData 失败 " + t); }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            boolean isAct = (ctx instanceof android.app.Activity);
            if (!isAct) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            Intent chooser = Intent.createChooser(i, "发送诊断包");
            if (!isAct) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(chooser);

            try { i("log", "log.export.share", "uri_level=" + level + " " + uriLevelText(level)); }
            catch (Throwable t) { /* ignore */ }
            return "OK:" + uriLevelText(level);
        } catch (Throwable t) {
            return "ERR:" + clip(redact(String.valueOf(t)), 200);
        }
    }

    /** URI 降级级别的中文说明，给 Toast 与日志用 */
    public static String uriLevelText(int level) {
        if (level == URI_FILEPROVIDER) return "FileProvider 直读";
        if (level == URI_MANUAL) return "手工 content:// 兜底";
        if (level == URI_FILE) return "file:// 兜底";
        return "未分享";
    }

    /**
     * 清空日志目录里的 *.log（保留 .running 存活标记）。
     * 删完立刻重开文件句柄 —— 否则继续往已 unlink 的 inode 里写，用户会以为「日志没恢复」。
     *
     * @return 删掉的文件数
     */
    public static int clearLogs(Context ctx) {
        int n = 0;
        try {
            File d = logDir(ctx);
            if (d == null) return 0;
            File[] fs = d.listFiles();
            if (fs != null) {
                for (int i = 0; i < fs.length; i++) {
                    File f = fs[i];
                    if (f == null || !f.isFile()) continue;
                    String nm = f.getName();
                    if (F_RUNNING.equals(nm)) continue;          // 存活标记必须留
                    if (nm.indexOf(".log") < 0) continue;
                    try { if (f.delete()) n++; } catch (Throwable t) { /* ignore */ }
                }
            }
            synchronized (sIoLock) { closeIoLocked(); }
            try { if (sDir != null) openToday(); } catch (Throwable t) { /* ignore */ }
        } catch (Throwable t) {
            Log.i(TAG, "clearLogs: " + t);
        }
        return n;
    }

    // ---- 导出用私有工具（全部自带 try/catch，绝不外抛） ----

    /** 用宿主的 authority 推导逻辑：反射 KsnSettingsActivity.fileProviderAuthority（不新增 provider） */
    private static String providerAuthority(Context ctx) {
        try {
            Class<?> c = Class.forName("com.ka.ksn.KsnSettingsActivity");
            Method m = c.getDeclaredMethod("fileProviderAuthority", Context.class);
            m.setAccessible(true);
            Object v = m.invoke(null, ctx);
            if (v instanceof String && ((String) v).length() > 0) {
                // TEMP-PROBE: 验收时确认 authority 来源是「反射 KsnSettingsActivity」
                Log.i(TAG, "TEMP-PROBE authority=reflect:" + v);
                return (String) v;
            }
        } catch (Throwable t) {
            // TEMP-PROBE: 反射失败会落到按包名推导
            Log.i(TAG, "TEMP-PROBE authority=reflect-failed:" + t);
        }
        try {
            String p = ctx.getPackageName();
            if (p != null && p.length() > 0) {
                Log.i(TAG, "TEMP-PROBE authority=pkgname:" + p + ".appFileProvider");
                return p + ".appFileProvider";
            }
        } catch (Throwable t) { /* ignore */ }
        return "com.chaoxing.mobile.appFileProvider";
    }

    private static String fmtTime(long ms, String pat) {
        try {
            return new SimpleDateFormat(pat, Locale.US).format(new Date(ms));
        } catch (Throwable t) {
            return null;
        }
    }

    /** 4 位十六进制报告号 */
    private static String hexId() {
        try {
            int v = new Random().nextInt(0x10000);
            String s = Integer.toHexString(v);
            while (s.length() < 4) s = "0" + s;
            return s.substring(s.length() - 4);
        } catch (Throwable t) {
            return "0000";
        }
    }

    /** 目录里最新的匹配文件（suffix 必填，exclude 可空） */
    private static File newest(File dir, String suffix, String exclude) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return null;
            File best = null;
            for (int i = 0; i < fs.length; i++) {
                File f = fs[i];
                if (f == null || !f.isFile()) continue;
                String n = f.getName();
                if (suffix != null && !n.endsWith(suffix)) continue;
                if (exclude != null && n.endsWith(exclude)) continue;
                if (best == null || f.lastModified() > best.lastModified()) best = f;
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 拷一个源文件到包内，超 cap 从尾部截；读失败留 .FAILED.txt（缺文件只留空占位） */
    private static void copyInto(File src, File dst, long cap, long[] dropped,
                                 boolean[] anyTrunc, List<String> cutNames, String label) {
        if (src == null || !src.isFile()) {
            // 源不存在 ≠ 读失败：新装机器本来就没有上一次会话的 tail。
            // 留一个空文件保住 §7.2 的布局，让收包的人一眼看出「这一项这次是空的」。
            try { writeTextFile(dst, ""); } catch (Throwable t) { /* ignore */ }
            return;
        }
        String[] fail = new String[1];
        if (copyTailFile(src, dst, cap, dropped, fail)) {
            try {
                if (dst.length() < src.length()) {
                    anyTrunc[0] = true;
                    if (cutNames != null) cutNames.add(label);
                }
            } catch (Throwable t) { /* ignore */ }
        } else {
            // §7.3 要求「写明原因」，所以把真实异常一起落进 .FAILED.txt
            String why = (fail[0] != null && fail[0].length() > 0) ? fail[0] : "未知原因";
            try {
                writeTextFile(new File(dst.getParentFile(), label + ".FAILED.txt"),
                        "源文件: " + src.getAbsolutePath() + "\n"
                      + "大小: " + src.length() + " 字节\n"
                      + "失败原因: " + clip(redact(why), 500) + "\n"
                      + "（其余内容不受影响，见同目录其它日志文件）\n");
            } catch (Throwable t) { /* ignore */ }
        }
    }

    /**
     * 从尾部拷 src 到 dst，最多 cap 字节。
     * 截断点对齐到换行（保证不切坏 JSONL 行，也天然躲开 UTF-8 多字节被切开）。
     *
     * @param dropped 累加被丢掉的字节数（可为 null）
     */
    private static boolean copyTailFile(File src, File dst, long cap, long[] dropped) {
        return copyTailFile(src, dst, cap, dropped, null);
    }

    /**
     * @param failReason 出参（可为 null）：失败时写入一条人类可读的原因，
     *                   供调用方落 {@code <name>.FAILED.txt}（§7.3 要求「写明原因」）
     */
    private static boolean copyTailFile(File src, File dst, long cap, long[] dropped,
                                        String[] failReason) {
        RandomAccessFile raf = null;
        FileOutputStream out = null;
        try {
            long len = src.length();
            long skip = len > cap ? len - cap : 0;
            raf = new RandomAccessFile(src, "r");
            long pos = skip;
            if (skip > 0) {
                // 从截断点往后找第一个换行：JSONL 一行可能上千字节，扫 64KB 足够
                raf.seek(skip);
                long scanned = 0;
                int b;
                while (scanned < 65536 && (b = raf.read()) >= 0) {
                    scanned++;
                    if (b == '\n') { pos = skip + scanned; break; }
                }
                if (pos == skip) {
                    // 整段 64KB 内没有换行（超长单行）：退化成按 UTF-8 首字节对齐。
                    // 从 skip 处往后扫过所有「续字节」(10xxxxxx)，停在第一个前导字节上。
                    // 注意 pos 必须停在**前导字节**处（不能多 +1），否则会把前导字节丢掉、
                    // 只留一串续字节 —— 那样切出来的就是非法 UTF-8。
                    raf.seek(skip);
                    long aligned = 0;
                    while ((b = raf.read()) >= 0) {
                        if ((b & 0xC0) != 0x80) break;   // 前导字节：停在这
                        aligned++;
                    }
                    pos = skip + aligned;
                }
            }
            if (dropped != null) dropped[0] += pos;
            raf.seek(pos);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = raf.read(buf)) > 0) out.write(buf, 0, r);
            out.flush();
            return true;
        } catch (Throwable t) {
            Log.i(TAG, "copyTail " + src + ": " + t);
            if (failReason != null && failReason.length > 0) failReason[0] = String.valueOf(t);
            return false;
        } finally {
            try { if (out != null) out.close(); } catch (Throwable t) { /* ignore */ }
            try { if (raf != null) raf.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** 把一个包内文件从头部再削掉一部分，只留最新 keep 字节 */
    private static boolean shrinkTailTo(File f, long keep, long[] dropped) {
        File cut = null;
        try {
            long len = f.length();
            if (keep >= len) return true;
            cut = new File(f.getParentFile(), f.getName() + ".cut");
            if (!copyTailFile(f, cut, keep, dropped)) return false;
            if (!f.delete()) return false;
            return cut.renameTo(f);
        } catch (Throwable t) {
            Log.i(TAG, "shrinkTail " + f + ": " + t);
            return false;
        } finally {
            try { if (cut != null && cut.exists()) cut.delete(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** 目录（递归）总字节数 */
    private static long dirSize(File d) {
        long n = 0;
        try {
            if (d == null) return 0;
            if (d.isFile()) return d.length();
            File[] fs = d.listFiles();
            if (fs == null) return 0;
            for (int i = 0; i < fs.length; i++) {
                if (fs[i] == null) continue;
                n += fs[i].isDirectory() ? dirSize(fs[i]) : fs[i].length();
            }
        } catch (Throwable t) { /* ignore */ }
        return n;
    }

    /** 写文本文件（覆盖，UTF-8） */
    private static void writeTextFile(File f, String s) {
        FileOutputStream out = null;
        try {
            if (s == null) s = "";
            out = new FileOutputStream(f, false);
            out.write(s.getBytes("UTF-8"));
            out.flush();
        } catch (Throwable t) {
            Log.i(TAG, "writeText " + f + ": " + t);
        } finally {
            try { if (out != null) out.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** 整文件拷贝 */
    private static boolean copyFile(File src, File dst) {
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst, false);
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
            out.flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (in != null) in.close(); } catch (Throwable t) { /* ignore */ }
            try { if (out != null) out.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    /** 递归删目录（只用于导出临时目录） */
    private static void deleteTree(File f) {
        try {
            if (f == null || !f.exists()) return;
            if (f.isDirectory()) {
                File[] fs = f.listFiles();
                if (fs != null) for (int i = 0; i < fs.length; i++) deleteTree(fs[i]);
            }
            f.delete();
        } catch (Throwable t) { /* ignore */ }
    }

    /** 目录 → zip。manifest 最后写，好把最终文件清单与截断标记一起放进去。 */
    private static boolean zipDir(File dir, File zip, List<String> cutNames,
                                  long[] dropped, boolean[] anyTrunc) {
        ZipOutputStream zos = null;
        try {
            // 先算 manifest：这时 logs/ 与 crashes/ 已经定稿
            JSONArray files = new JSONArray();
            List<File> all = new ArrayList<File>();
            collectFiles(dir, "", all);
            for (int i = 0; i < all.size(); i++) {
                File f = all.get(i);
                String rel = relName(dir, f);
                if ("manifest.json".equals(rel)) continue;
                JSONObject e = new JSONObject();
                try {
                    e.put("name", rel);
                    e.put("size", f.length());
                    if (cutNames != null && cutNames.contains(baseName(rel))) e.put("truncated", true);
                } catch (Throwable t) { /* ignore */ }
                files.put(e);
            }
            JSONObject mf = new JSONObject();
            try {
                mf.put("report_id", zip.getName());
                mf.put("schema", SCHEMA);
                mf.put("ver", sVer);
                mf.put("vc", sVc);
                mf.put("session", sSession);
                mf.put("created", tsOf(System.currentTimeMillis()));
                mf.put("truncated", anyTrunc != null && anyTrunc[0]);
                mf.put("dropped_bytes", dropped == null ? 0L : dropped[0]);
                mf.put("files", files);
            } catch (Throwable t) { /* ignore */ }
            writeTextFile(new File(dir, "manifest.json"), mf.toString(2));

            // 再收一遍（把刚写的 manifest.json 也算进来）
            all.clear();
            collectFiles(dir, "", all);

            zos = new ZipOutputStream(new java.io.BufferedOutputStream(
                    new FileOutputStream(zip, false), 64 * 1024));
            byte[] buf = new byte[64 * 1024];
            for (int i = 0; i < all.size(); i++) {
                File f = all.get(i);
                String rel = relName(dir, f);
                if (rel.length() == 0) continue;
                FileInputStream in = null;
                try {
                    zos.putNextEntry(new java.util.zip.ZipEntry(rel));
                    in = new FileInputStream(f);
                    int r;
                    while ((r = in.read(buf)) > 0) zos.write(buf, 0, r);
                    zos.closeEntry();
                } catch (Throwable t) {
                    Log.i(TAG, "zip entry " + rel + ": " + t);
                } finally {
                    try { if (in != null) in.close(); } catch (Throwable t) { /* ignore */ }
                }
            }
            zos.finish();
            zos.flush();
            return true;
        } catch (Throwable t) {
            Log.i(TAG, "zipDir: " + t);
            return false;
        } finally {
            try { if (zos != null) zos.close(); } catch (Throwable t) { /* ignore */ }
        }
    }

    private static void collectFiles(File dir, String prefix, List<File> out) {
        try {
            File[] fs = dir.listFiles();
            if (fs == null) return;
            for (int i = 0; i < fs.length; i++) {
                File f = fs[i];
                if (f == null) continue;
                if (f.isDirectory()) collectFiles(f, prefix + f.getName() + "/", out);
                else out.add(f);
            }
        } catch (Throwable t) { /* ignore */ }
    }

    /** 相对 zip 根的路径（用正斜杠，zip 规范要求） */
    private static String relName(File root, File f) {
        try {
            String r = root.getAbsolutePath();
            String a = f.getAbsolutePath();
            if (a.startsWith(r)) {
                a = a.substring(r.length());
                while (a.startsWith("/") || a.startsWith("\\")) a = a.substring(1);
            }
            return a.replace('\\', '/');
        } catch (Throwable t) {
            return "";
        }
    }

    private static String baseName(String rel) {
        if (rel == null) return "";
        int i = Math.max(rel.lastIndexOf('/'), rel.lastIndexOf('\\'));
        return i >= 0 ? rel.substring(i + 1) : rel;
    }

    /**
     * 一个目录里只留最近 {@link #EXPORT_KEEP} 个 <b>诊断包</b>（按 mtime 新的留）。
     *
     * <p>两处复用：{@code logs/export/} 和分享用的外部私有目录（那里还可能躺着
     * {@code ksn_update.apk} 之类的无关文件）。所以**只认 {@code diagnostic-*.zip}** ——
     * 不能按裸 {@code .zip} 匹配，否则会顺手删掉别人的文件。
     */
    private static void pruneExport(File dir) {
        try {
            if (dir == null || !dir.isDirectory()) return;
            File[] fs = dir.listFiles();
            if (fs == null || fs.length <= EXPORT_KEEP) return;
            List<File> zips = new ArrayList<File>();
            for (int i = 0; i < fs.length; i++) {
                File f = fs[i];
                if (f == null || !f.isFile()) continue;
                String n = f.getName();
                if (n.startsWith("diagnostic-") && n.endsWith(".zip")) zips.add(f);
            }
            if (zips.size() <= EXPORT_KEEP) return;
            Collections.sort(zips, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    long x = a.lastModified(), y = b.lastModified();
                    return x < y ? 1 : (x > y ? -1 : 0);   // 新的在前
                }
            });
            for (int i = EXPORT_KEEP; i < zips.size(); i++) {
                try { zips.get(i).delete(); } catch (Throwable t) { /* ignore */ }
            }
        } catch (Throwable t) {
            Log.i(TAG, "pruneExport: " + t);
        }
    }

    /** 读 ksn_user.json 原文（不引 KsnConfig，保持本类可单文件编译） */
    private static String readConfigRaw(Context c) {
        try {
            File f = new File(c.getFilesDir(), "ksn_user.json");
            if (!f.isFile()) return "";
            String s = readSmall(f, 256 * 1024);
            return s == null ? "" : s;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 配置脱敏：先过 {@link #redactData(JSONObject)}（卡密打码、内容键丢弃、url 只留 host+path），
     * 再补一道导出专用的键级规则 —— 名字里带 password/secret/token/key 的一律置 [redacted]。
     * 后者是为了兜住 tikuFreeKey / loginPassword 这种「不是标准键名但确实是凭据」的字段。
     *
     * <p><b>URL 类字段单独走 {@link #urlHostPath}</b>：{@code endpoint} / {@code tikuEndpoint}
     * 是「填到 /v1 的基址」，键名里没有 key/token/password，会被当成普通文本原样带出去；
     * 而用户完全可能在基址后面挂 {@code ?token=...}（自建网关常见）。这类字段只留
     * host + path，query 一律砍掉 —— 与 {@code redactData} 里对 {@code url} 的处理保持一致。
     */
    private static JSONObject redactConfig(String raw) {
        JSONObject out = new JSONObject();
        if (raw == null || raw.trim().length() == 0) return out;
        JSONObject src;
        try {
            src = new JSONObject(raw);
        } catch (Throwable t) {
            // 解析失败（多半是 KsnConfig.save() 写到一半被 SIGKILL —— 正是「崩了来导包」的场景）
            // **绝不能**退化成「整份过 redact 当文本」：redact 的 9 条正则全是 sk-/hex/邮箱/手机号
            // 这类模式，对 "tikuKeys":"AAAABBBB..." 一条都不命中，卡密/密码会原文进包。
            // 所以这里只留「有过这份配置、大概多长」这两个无信息量的提示，正文一概不带。
            try {
                out.put("_parse_error", true);
                out.put("_raw_len", raw.length());
            } catch (Throwable x) { /* ignore */ }
            return out;
        }
        JSONObject rd = redactData(src);
        try {
            java.util.Iterator<?> it = rd.keys();
            while (it.hasNext()) {
                Object ko = it.next();
                if (!(ko instanceof String)) continue;
                String k = (String) ko;
                String lk = k.toLowerCase(Locale.US);
                try {
                    if (isKeyPoolKey(lk)) {
                        // 卡密池：已由 redactData 逐张 maskKey，保留打码后的样子（用户要能看出填了几张）
                        out.put(k, maskKeyList(rd.optString(k, "")));
                    } else if (lk.contains("password") || lk.contains("secret")
                            || lk.contains("token") || lk.contains("cookie")
                            || lk.contains("key")) {
                        // 用 contains 而不是 endsWith：老配置里的 TIKUHAI_KEYS 是复数（"keys"），
                        // endsWith("key") 漏它；而 KsnAgnes.load() 至今仍把 TIKUHAI_KEYS 当 tikuKeys
                        // 的 fallback 读（KsnAgnes.java:104），漏掉就是卡密池明文进包。
                        out.put(k, "[redacted]");
                    } else if (lk.contains("url") || lk.contains("endpoint") || lk.contains("uri")
                            || lk.contains("host")) {
                        // 见上面的注释：endpoint 这类「基址」字段必须砍 query
                        out.put(k, urlHostPath(rd.optString(k, "")));
                    } else {
                        out.put(k, rd.opt(k));
                    }
                } catch (Throwable t) { /* 单个键出错不影响其它键 */ }
            }
        } catch (Throwable t) { /* ignore */ }
        return out;
    }

    /**
     * 是不是「卡密池」键名。命中就按 {@link #maskKeyList} 逐张打码（而不是整体 [redacted]）——
     * 保留张数对排障有用（「用户填了 3 张但全废了」和「用户一张没填」是完全不同的问题）。
     *
     * <p>必须覆盖老键名 {@code TIKUHAI_KEYS}：{@code KsnAgnes.load()} 至今把它当
     * {@code tikuKeys} 的 fallback 读，老用户配置里存的就这个。
     */
    private static boolean isKeyPoolKey(String lk) {
        if (lk == null) return false;
        return lk.equals("tikukeys") || lk.equals("tikuhai_keys")
                || lk.equals("tikuhai-keys") || lk.equals("tikukey");
    }

    /** environment.json：系统 / 机型 / ABI / 语言 / 包名版本 / 屏幕 / 内存 */
    private static JSONObject buildEnvironment(Context c) {
        JSONObject o = new JSONObject();
        try { o.put("sdk", android.os.Build.VERSION.SDK_INT); } catch (Throwable t) {}
        try { o.put("release", android.os.Build.VERSION.RELEASE); } catch (Throwable t) {}
        try { o.put("model", android.os.Build.MODEL); } catch (Throwable t) {}
        try { o.put("abi", abiText()); } catch (Throwable t) {}
        try { o.put("locale", Locale.getDefault().toString()); } catch (Throwable t) {}
        try { o.put("app_pkg", c.getPackageName()); } catch (Throwable t) {}
        try { o.put("app_ver", sVer + "(" + sVc + ")"); } catch (Throwable t) {}
        try {
            android.util.DisplayMetrics dm = c.getResources().getDisplayMetrics();
            o.put("screen", dm.widthPixels + "x" + dm.heightPixels + "@" + dm.densityDpi + "dpi");
        } catch (Throwable t) {}
        try {
            Runtime rt = Runtime.getRuntime();
            o.put("mem", (rt.maxMemory() / MB) + "MB max / " + (rt.totalMemory() / MB) + "MB total");
        } catch (Throwable t) {}
        try { o.put("log_session", sSession); } catch (Throwable t) {}
        try { o.put("log_dir", sDir == null ? "" : "~"); } catch (Throwable t) {}
        return o;
    }

    private static String abiText() {
        try {
            String[] a = android.os.Build.SUPPORTED_ABIS;
            if (a != null && a.length > 0) return a[0];
        } catch (Throwable t) { /* 老 API 走下面 */ }
        try { return android.os.Build.CPU_ABI; } catch (Throwable t) { return ""; }
    }

    /** user_description.txt：用户自述三段，逐段过 redact 并限长。
     *
     *  三段都是**可选**的（一键导出时全为空）。这种情况下不再输出三行
     *  「(未填写)」占位 —— 那会让包里多出一个只有噪声的文件，看的人还得
     *  先判断「是他没填还是填了个空」。空就整个不出文件（见 exportBundle 的调用点），
     *  有内容才写，且只写真正填了的那几段。 */
    private static String buildUserDesc(String what, String expect, String actual) {
        StringBuilder sb = new StringBuilder(512);
        appendSection(sb, "你刚才做了什么", what);
        appendSection(sb, "原本期待", expect);
        appendSection(sb, "实际出现", actual);
        return sb.toString();
    }

    /** 只写非空段；全空时 buildUserDesc 返回空串 */
    private static void appendSection(StringBuilder sb, String label, String v) {
        if (v == null) return;
        String t = v.trim();
        if (t.length() == 0) return;
        if (sb.length() > 0) sb.append('\n');
        sb.append('[').append(label).append(']').append('\n');
        sb.append(safeText(t)).append('\n');
    }

    private static String safeText(String s) {
        try {
            if (s == null || s.trim().length() == 0) return "";
            return clip(redact(s.trim()), 2000);
        } catch (Throwable t) {
            return "";
        }
    }
}
