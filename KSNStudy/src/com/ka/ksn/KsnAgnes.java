package com.ka.ksn;
import android.content.Context;
import android.util.Log;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;

/** KSN Agnes 答题桥: 优先用 用户 配置 (ksn_user.json, 设置 页 里 填 的), 没有 则 内置 默认.
 *  新增 字段: contextWindow(上下文 容量) / maxTokens(单次 最大 输出) / vision(是否 支持 视觉) /
 *            deepThink(深度 思考 开关, 关=reasoning none=更 快) / elementAutoAnswer(识别 元素 自动 答题). */
public class KsnAgnes {
  // 不 预 置 任 何 凭 据/模 型 名 (免 得 发 布 的 APK 里 带 走 用 户 的 key): 全 部 用 户 在 设 置 里 自 填 (ksn_user.json)
  private static final String DEF_API="";
  private static final String DEF_KEY="";
  private static final String DEF_MODEL="";
  private static final String SYS="\u4f60\u662f\u8d85\u7ea7\u8f85\u5bfc\u3002\u7528\u6237\u6309\u6279\u6b21\u7ed9\u4f60\u7f16\u53f7\u9898\u76ee\uff0c\u6bcf\u884c\u4ee5 [\u5e8f\u53f7] (\u9898\u578b) \u5f00\u5934\uff0c\u9898\u578b\u662f single/multi/judge/essay/page \u4e4b\u4e00\uff08\u53ef\u80fd\u5e26\u300c\u542b\u56feN\u300d\uff09\u3002\u4e25\u683c\u6309\u9898\u578b\u7ed9\u7b54\u6848\uff0c\u4e0d\u8981\u8de8\u9898\u578b\uff1asingle \u53ea\u8f93\u51fa\u4e00\u4e2a\u9009\u9879\u5b57\u6bcd(\u5982 B)\uff1bmulti \u53ea\u8f93\u51fa\u591a\u4e2a\u9009\u9879\u5b57\u6bcd\u4e14\u6309\u5b57\u6bcd\u5e8f(\u5982 ABD)\uff1bjudge \u53ea\u8f93\u51fa\u300c\u5bf9\u300d\u6216\u300c\u9519\u300d\u4e24\u4e2a\u5b57\uff0c\u7edd\u4e0d\u8f93\u51fa true/false\uff1bessay \u662f\u586b\u7a7a/\u7b80\u7b54/\u8bba\u8ff0\uff0c\u8f93\u51fa\u7b54\u6848\u6b63\u6587\uff0c\u7edd\u4e0d\u8f93\u51fa true/false/\u5bf9/\u9519 \u8fd9\u7c7b\u5224\u65ad\u8bcd\uff1bpage \u662f\u6574\u9875\u8bf4\u660e\u4e0d\u662f\u9898\u76ee\uff0cvalue \u7559\u7a7a\u3002\u7edd\u4e0d\u590d\u8ff0\u9898\u76ee\u3002\u53ea\u8f93\u51fa JSON: {\"answers\":[{\"qid\":\"q0\",\"value\":\"...\"}]}";

  /** 读 用户 配置 → 一个 结构 (缺 字段 给 默认) */
  public static class Cfg {
    String api=DEF_API, key=DEF_KEY, model=DEF_MODEL, visionModel="";
    String mode="chat";   // 接 入 模 式: chat=/chat/completions (OpenAI 标 准) | responses=/responses (AI Responses)
    boolean vision=false, deepThink=false, elementAutoAnswer=true;
  /** 切屏脱敏（钉死 focus/visibility，让 H5 认为一直聚焦）——默认关，与图片里其余脱控项一致 */
  boolean focusPin=false;
  /** 答题时在卷面右下角显示答案浮层（默认关：不想在卷面/监考截图里留痕迹就关着） */
  boolean answerOverlay=false;
  /** 考试页抹掉自己的水印（姓名+学号）——默认关。开=隐藏水印层 */
  boolean examNoWatermark=false;
  /** 考试页拦监考轮询/上报（CLIENT_* 指令下发、ChaoxingMonitor.stop）——默认关 */
  boolean examBlockMonitor=false;
  /** 考试页隐藏"异常脚本/检测异常/切屏"提示弹窗——默认关 */
  boolean examHidePopup=false;
  /** 考试脱控总开关（B 组 smali 补丁：截屏/切屏取证/人脸抓拍/键盘锁等）——默认关。
   *  注意它和上面三项的区别：上面三项是**页内 JS**，这一项是**原生层**（smali 补丁）。
   *  smali 里通过 KsnConfig.examGuardOn() 读取，改动后要调 resetGuardCache()。 */
  boolean examGuard=false;
    double temperature=0; String reasoning="none";
    String reasoningLevels="none,low,medium,high,max";
    int contextWindow=128000, maxTokens=4096, maxBatch=80;
    boolean autoExam=true, autoWork=true, autoQuiz=true, autoSubmit=false;  // 自动 交 卷 默 认 关, 需 用 户 在 设 置 显 式 打 开
    // 自动翻到下一题。**默认关**：
    // 一屏多题的卷子上，翻页会把还没填的题跳过去；
    // 而且翻页后页面重排，正在排队的点击会落到新页面的选项上，把下一题也点乱。
    // 让用户自己决定要不要开。
    boolean autoNext=false;
    boolean chainWork=false;   // 串 联 作 业: 一 套 交 完 自 动 回 列 表 开 下 一 套 未 做 的 继 续 答 (默 认 关)
    boolean autoSign=false, faceSign=false, signMock=true, signGesture=false, aiRecheck=false;
    boolean signUseLockLoc=false;   // 定 位 签 到 走 KSN 锁 定 坐 标 (开=屏蔽 真 实 定 位 注 入 锁 定 坐 标; 关=学 习通 真 实 定 位)
    boolean signCodeAuto=true;      // 签 到 码 自 动: 后 台 捕 获/获 取 签 到 码 → 签 到 页 自 动 填 写
    boolean signAutoMakeup=true;    // 过 期/缺 签 自 动 补 签 (课 程 后 台 自 动 点 补 签 入 口)
    String contextMode="independent";  // independent=每 题 独 立 不 看 上 下 文(默 认) | continuous=连 贯 带 上 下 文
    String answerSpeed="normal";       // 答 题 速 度 档: slow≈5s/题(防 感 知) | normal≈2s/题 | fast≈1s/题(最 快, 一 秒 一 道 题)
    String loginAccount="", loginPassword="";
    boolean autoRelogin=false, keepSession=true;  // 被 踢 后 自 动 重 登 / 更 新 保 留 登 录+配 置
    boolean bgAutoSubmit=false;   // 后 台 自 动 作 答 并 提 交: 学 习 通 退 后 台 也 继 续 答+交 (监 测 服 务 激 进 保 活)
    boolean autoBack=false;      // 交 卷 完 成 后 自 动 后 退 一 层 (回 学 习通 列 表, 免 手 动 找 退 出)
    boolean keepScreenOn=false;  // KSN 运 行 时 屏 幕 常 亮 (webview JS 永 不 挂 起, 100% 可 靠 的 挂 机 模 式)
    boolean bgKeepAwake=false;   // 熄 屏 保 活: CPU 唤 起 锁 + 尽 力 防 杀 (VIVO 等 激 进 系 统 不 保 证 webview 不 挂 起)
    // 签 到 增 强: 二 维 码 / 拍 照 云 盘 / 签 退 (默 认 全 关)
    boolean qrSign=false, photoSign=false, signOut=false;
    // 题 库 (免 费 库 + 付 费 库 卡 密 池; 题 库 优 先, 大 模 型 兜 底) — 公 网 题 库, 无 需 学 通 登 录 态
    boolean tikuFirst=true;      // 答 题 时 先 查 题 库, 命 中 直 接 用; 全 miss 才 走 模 型 (关 = 行 为 与 无 题 库 时 完 全 一 致)
    boolean tikuFree=true;       // 免 费 库 (cx.icodef.com) 开 关: 不 用 卡 密、不 耗 额 度, 服 务 端 限 1 并 发 (已 串 行)
    String tikuFreeKey="";       // 免 费 库 的 Go题 key (可 选; 空 串 不 发 Authorization, 服 务 端 会 拒)
    String tikuKeys="";          // 付 费 库 卡 密 池 (逗 号 分 隔, 从 前 往 后 用, 废 一 张 换 下 一 张)
    String tikuEndpoint="search.tikuhai.com";  // 付 费 库 端 点 (只 填 域 名 会 自 动 补 /api/open/v1)
    int tikuTimeout=20;          // 题 库 单 次 请 求 超 时 (秒; 5~30)

    // 日 志 开 关 (KsnLog)。注 意: KsnApp.boot 里 KsnLog.init() 早 于 本 load(),
    // init 先 以「全 开 + debug 关」的 默 认 值 工 作, 读 到 这 里 的 配 置 后 再 回 写 校 正。
    boolean logEnabled=true;     // 总 开 关: 关 掉 后 D/I/W/E 不 落 盘 (崩 溃 链 F 始 终 保 留)
    boolean logDebug=false;      // D 级: 注 入 循 环/心 跳 这 类 高 频 点, 默 认 关, 复 现 问 题 时 才 开
    boolean logRawDump=false;    // 原 始 页 面 dump (含 题 干): 仅 自 己 排 障 时 开, 默 认 关
  }

  public static Cfg load(Context c){
    if(c==null){ try{ c=com.ka.ksn.KsnInject.appCtx; }catch(Throwable t){} }
    Cfg x=new Cfg();
    if(c!=null){
      try{
        String raw=KsnConfig.load(c);
        if(raw!=null && raw.length()>2){
          JSONObject o=new JSONObject(raw);
          x.api=o.optString("endpoint",x.api); x.key=o.optString("apiKey",x.key);
          x.model=o.optString("model",x.model); x.visionModel=o.optString("visionModel",x.visionModel);
          x.mode=o.optString("mode","chat");
          x.vision=o.optBoolean("vision",false);
          x.deepThink=o.optBoolean("deepThink",false);
          x.elementAutoAnswer=o.optBoolean("elementAutoAnswer",true);
          x.focusPin=o.optBoolean("focusPin",false);
          x.answerOverlay=o.optBoolean("answerOverlay",false);
          x.examNoWatermark=o.optBoolean("examNoWatermark",false);
          x.examBlockMonitor=o.optBoolean("examBlockMonitor",false);
          x.examHidePopup=o.optBoolean("examHidePopup",false);
          x.examGuard=o.optBoolean("examGuard",false);
          if(o.has("temperature")) x.temperature=o.getDouble("temperature");
          x.reasoning=o.optString("reasoning","none");
          x.reasoningLevels=o.optString("reasoningLevels", x.reasoningLevels);
          if(o.has("contextWindow")) x.contextWindow=o.getInt("contextWindow");
          if(o.has("maxTokens")) x.maxTokens=o.getInt("maxTokens");
          if(o.has("maxBatch")) x.maxBatch=o.getInt("maxBatch");
          JSONObject a=o.optJSONObject("auto");
          if(a!=null){ x.autoExam=a.optBoolean("exam",true); x.autoWork=a.optBoolean("work",true);
            x.autoQuiz=a.optBoolean("quiz",true); x.autoSubmit=a.optBoolean("submit",false);
            x.chainWork=a.optBoolean("chain",false);
            x.autoNext=a.optBoolean("next",false); }
          x.autoSign=o.optBoolean("autoSign",false); x.faceSign=o.optBoolean("faceSign",false); x.signMock=o.optBoolean("signMock",true); x.signGesture=o.optBoolean("signGesture",false); x.aiRecheck=o.optBoolean("aiRecheck",false);
          x.signUseLockLoc=o.optBoolean("signUseLockLoc",false); x.signCodeAuto=o.optBoolean("signCodeAuto",true); x.signAutoMakeup=o.optBoolean("signAutoMakeup",true);
          x.contextMode=o.optString("contextMode","independent");
          x.answerSpeed=o.optString("answerSpeed","normal");
          x.loginAccount=o.optString("loginAccount",""); x.loginPassword=o.optString("loginPassword","");
          x.autoRelogin=o.optBoolean("autoRelogin",false); x.keepSession=o.optBoolean("keepSession",true);
          x.bgAutoSubmit=o.optBoolean("bgAutoSubmit",false);
          x.autoBack=o.optBoolean("autoBack",false);
          x.keepScreenOn=o.optBoolean("keepScreenOn",false);
          x.bgKeepAwake=o.optBoolean("bgKeepAwake",false);
          x.qrSign=o.optBoolean("qrSign",false); x.photoSign=o.optBoolean("photoSign",false); x.signOut=o.optBoolean("signOut",false);
          x.tikuFirst=o.optBoolean("tikuFirst",true);
          x.tikuFree=o.optBoolean("tikuFree",true);
          x.tikuFreeKey=o.optString("tikuFreeKey","");
          x.tikuKeys=o.optString("tikuKeys", o.optString("TIKUHAI_KEYS",""));
          x.tikuEndpoint=o.optString("tikuEndpoint",x.tikuEndpoint);
          if(o.has("tikuTimeout")) x.tikuTimeout=o.optInt("tikuTimeout",x.tikuTimeout);
          // 日志开关。注意 KsnApp.boot 里 KsnLog.init() 早于本函数，init 先以「全开 + debug 关」
          // 的默认值工作，这里读到配置后再回写校正 —— 顺序不能反：读配置本身可能失败，
          // 而那一刻正是最需要日志的时候。
          x.logEnabled=o.optBoolean("logEnabled",true);
          x.logDebug=o.optBoolean("logDebug",false);
          x.logRawDump=o.optBoolean("logRawDump",false);
        }
      }catch(Throwable t){ Log.i("KSN-AGNES","cfg err="+t.getMessage()); }
    }
    return x;
  }

  /** 实际 reasoning_effort: 深度 思考 关 → none (最 快); 开 → 用 配置 reasoning (或 high) */
  static String effReasoning(Cfg x){ return x.deepThink ? (x.reasoning==null||x.reasoning.length()==0?"high":x.reasoning) : "none"; }

  /** 接 入 模 式 → OpenAI 标 准 后 缀. 用户 只 填 到 /v1, 后 缀 由 这 里 拼. */
  static String modeSuffix(Cfg x){ return (x.mode!=null&&x.mode.equals("responses"))?"/responses":"/chat/completions"; }
  /** 组 出 最 终 请 求 URL: 先 剥 掉 已 有 后 缀 取 到 基 址, 再 拼 当 前 模 式 后 缀. 存 的 是 全 chat 地 址 也 能 切 responses. */
  static String fullApi(Cfg x){
    String b=x.api==null?"":x.api.trim();
    b=b.replaceFirst("/chat/completions$","");
    b=b.replaceFirst("/responses$","");
    b=b.replaceFirst("/completions$","");
    while(b.endsWith("/")) b=b.substring(0,b.length()-1);
    if(b.length()==0) return "";   // 用 户 未 填 基 址 → 空 (不 预 置 任 何 提 供 方)
    return b+modeSuffix(x);
  }
  static boolean isResponses(Cfg x){ return x.mode!=null&&x.mode.equals("responses"); }

  // ================= 结构化埋点（model.* / net.req / tiku.reject / web.gate）=================
  //
  // 每个 helper 都自带 try/catch(Throwable)：答题主链路上的日志绝不能把答题带崩。
  // data 里**永不出现**题干、选项、答案原文、响应体、key —— 只留长度/计数/短码/题型。

  /** 从 URL 里取 host（不记 query：model 端点 query 里常有 key/apikey） */
  static String hostOf(String url){
    try{
      if(url==null||url.length()==0) return "";
      java.net.URL u=new java.net.URL(url);
      String h=u.getHost();
      String p=u.getPath();
      return (h==null?"":h)+((p==null||p.length()==0)?"":"/"+ (p.startsWith("/")?p.substring(1):p));
    }catch(Throwable t){ return ""; }
  }

  /** model.call：一次模型调用的结果。msg_len 是**请求文本长度**，不含内容。 */
  private static void logModelCall(String op, String mode, String model, int msgLen, long ms, String code){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("op", op==null?"":op);
      d.put("mode", mode==null?"":mode);
      d.put("model", model==null?"":model);
      d.put("msg_len", msgLen);
      d.put("ms", ms);
      d.put("code", code==null?"":code);
      KsnLog.mod("model","model.call",op,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** model.retry：因 response_format 被端点拒而退成不带它的请求。 */
  private static void logModelRetry(String op, int n, String why){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("n", n);
      d.put("why", why==null?"":why);
      KsnLog.mod("model","model.retry",op,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /**
   * model.parse_fail ★ —— 本次改造最值钱的一条。
   *
   * 原来 extract() 的 org.json 解析失败被空 catch 吞掉、parseResponses() 同理，
   * 于是「模型明明答了、我们却解析不出来」这种故障在日志里**一个字都没有**，
   * 只能靠猜。
   *
   * <p>★ 为什么不记 head（曾经按文档 §3.2 记过前 120 字，那是错的）：
   * {@code KsnLog.redact()} 是**模式匹配**（sk-/32 位 hex/邮箱/手机号/长数字/路径/base64），
   * 它不认识「这是什么内容」。而模型响应前 120 字典型长这样：
   * <pre>{"answers":[{"qid":"q0","value":"B"},{"qid":"q1","value":"ACD"}...</pre>
   * 一条规则都匹配不上 → 答案原文原样落盘。这正是本次改造的红线。
   * 改记「形态位」，足够判断故障类型，且不落任何正文。
   */
  private static void logParseFail(String op, String where, String resp, Throwable err){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("op", op==null?"":op);
      d.put("where", where==null?"":where);
      d.put("len", resp==null?-1:resp.length());
      // ★ 为什么这里**不记 head**（文档 §3.2 写「head 截 120，走 redact」，那是错的）：
      //   KsnLog.redact() 是**模式匹配**（sk-/32 位 hex/邮箱/手机号/长数字/路径/base64），
      //   它不认识「这是什么内容」。而模型响应前 120 字典型长这样：
      //     {"answers":[{"qid":"q0","value":"B"},{"qid":"q1","value":"ACD"}...
      //   一条规则都匹配不上 → 答案原文原样落盘。这正是本次改造的红线。
      //   改记「形态位」：足够判断是 JSON/SSE/HTML、是不是空 answers，
      //   而这恰好就是修 parse_fail 需要的全部信息，一个字的正文都不需要。
      d.put("is_json", looksJson(resp));
      d.put("is_html", looksHtml(resp));
      d.put("has_answers", resp!=null && resp.indexOf("\"answers\"")>=0);
      if(err!=null) d.put("err", err.getClass().getSimpleName());
      KsnLog.mod("model","model.parse_fail",op,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** 只看首字符，不读内容：模型正常应答是 JSON 对象/数组 */
  private static boolean looksJson(String s){
    try{
      if(s==null) return false;
      String t=s.trim();
      if(t.length()==0) return false;
      char c=t.charAt(0);
      return c=='{' || c=='[';
    }catch(Throwable t){ return false; }
  }

  /** 端点被风控/代理拦时会回 HTML 登录页，这是另一类故障，值得单独区分 */
  private static boolean looksHtml(String s){
    try{
      if(s==null) return false;
      String t=s.trim();
      return t.length()>0 && t.charAt(0)=='<';
    }catch(Throwable t){ return false; }
  }

  /**
   * net.req：规格是 **D 级（默认关）**。
   *
   * <p>为什么不能直接 `KsnLog.mod("net","net.req",...)`：`KsnLog.mod()` 内部恒用 I 级
   * （`KsnLog.java` 的 `log("I", ...)`），I 级永远开，于是每次模型 HTTP 请求都会写一行 ——
   * 与「D 级默认关」正好相反。而 `KsnLog` 是别的任务的文件，这里不越界去加 API，
   * 改成自己按 cfg.logDebug 判一次：开关值在每轮答题入口读一次缓存（见 sNetLogOn），
   * 本方法只读一个 volatile 布尔，零额外 IO。
   */
  private static void logNetReq(String op, String method, String url, int code, long ms){
    try{
      if(!sNetLogOn) return;                     // D 级默认关
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("method", method==null?"":method);
      d.put("url", url==null?"":url);            // 过 KsnLog.urlHostPath → host+path
      d.put("code", code);
      d.put("ms", ms);
      KsnLog.mod("net","net.req",op,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** net.req 的 D 级开关镜像。由 {@link #answer(Context,String)} 在每轮入口按 cfg.logDebug 刷新。 */
  private static volatile boolean sNetLogOn = false;

  /**
   * web.gate 的**原生侧**落点（reason=tiku_miss / model_err）。
   *
   * 这两个原因只有原生知道（题库全 miss 之后才轮到模型；模型调用失败在原生 catch 里）。
   * JS 侧只知道「没拿到可填的答案」，认不出是题库没命中还是模型挂了。
   * 同一个 reason 用 answeredKey 去重（一次答题流程只记一次），避免一轮 1.5s 循环里刷屏。
   */
  static void gate(String op, String reason, String detail){
    try{
      String key=(op==null?"-":op)+"|"+reason;
      synchronized(GATE_SEEN){
        if(GATE_SEEN.contains(key)) return;
        GATE_SEEN.add(key);
        if(GATE_SEEN.size()>64) GATE_SEEN.clear();
      }
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("op", op==null?"":op);
      d.put("reason", reason==null?"":reason);
      if(detail!=null) d.put("detail", detail);
      KsnLog.mod("web","web.gate",op,null,d);
    }catch(Throwable t){ /* ignore */ }
  }
  private static final java.util.Set<String> GATE_SEEN=
      java.util.Collections.synchronizedSet(new java.util.LinkedHashSet<String>());

  /** 内置 answer (无 Context): 走 默认 配置 */
  public static String answer(String questionsText){ return answer(null, questionsText); }

  /** 纯 文 本 答 题: 题 库 优 先 (免 费 库 → 付 费 卡 密 池), 全 miss 时 纯 模 型 (与 无 题 库 时 完 全 一 致) */
  public static String answer(Context ctx, String questionsText){
    // 操作号贯穿「题库 → 模型」整条链: 同一轮的 tiku.* / model.* / web.gate 都能 grep 到同一个 OP-xxxx。
    // 用 ThreadLocal 而不是改签名: 这条链上的方法（tikuAnswer/ask/postRaw/extract）被设置页探测、
    // 视觉答题等多处复用，加参数会牵动一大片无关代码。答题是同步调用，ThreadLocal 语义正好。
    String op=KsnLog.newOp("work");
    OP.set(op);
    try{
      Cfg x=load(ctx);
      // net.req 的 D 级开关：每轮读一次即可（不按每次 HTTP 请求去读配置）
      try{ sNetLogOn = x!=null && x.logDebug; }catch(Throwable t){ sNetLogOn = false; }
      if(x.tikuFirst && questionsText!=null && questionsText.length()>0){
        try{
          String t=tikuAnswer(ctx, x, questionsText);
          if(t!=null) return t;   // 题 库 全 覆 盖 (全 命 中) 或 部 分 命 中 已 与 模 型 合 并
        }catch(Throwable t){
          Log.i("KSN-AGNES","tiku err="+t);   // 题 库 挂 了 绝 不 影 响 答 题
          try{ org.json.JSONObject d=new org.json.JSONObject(); d.put("op", op); d.put("why","tiku_err");
            KsnLog.mod("tiku","tiku.reject",op,null,d); }catch(Throwable z){}
        }
      }
      // 走到这里说明题库没交出答案（全 miss / 题库关 / 非批格式）→ 交模型。
      // 注意：**不在这里记 gate**。web.gate 的语义是「本轮没答」，
      // 题库没命中但模型答上来，这一轮是成功的，记 gate 会把日志变成噪音。
      String r=ask(ctx, questionsText, null);
      if(r==null || r.length()==0 || r.startsWith("ERR:") || r.indexOf("\"answers\":[]")>=0){
        // 这一轮确实没答出来。两条事实都记下来，并列解释「为什么没答」：
        //   tiku_miss = 题库这条路也没给答案（只是没给，不一定是错）
        //   model_err = 模型这条路失败/空答 —— 这才是直接原因
        if(x.tikuFirst && questionsText!=null && questionsText.length()>0){
          gate(op, "tiku_miss", "no_hit_then_model_fail");
        }
        gate(op, "model_err", r==null?"null":("len="+r.length()));
      }
      return r;
    }finally{
      try{ KsnLog.endOp(op, true, null); }catch(Throwable t){}
      OP.remove();
    }
  }

  /** 当前操作号（每轮答题一个）。null = 不在答题链上（设置页探测等），埋点照记但不挂 op。 */
  private static final ThreadLocal<String> OP = new ThreadLocal<String>();
  static String op(){ try{ return OP.get(); }catch(Throwable t){ return null; } }


  /** 题 库 编 排: 全 命 中 → 只 用 题 库 (省 模 型); 部 分 命 中 → 剩 余 题 交 模 型, 合 并 后 返 回;
   *  0 命 中 / 题 库 关 / 不 是 批 格 式 → null (调 用 方 回 落 纯 模 型, 行 为 不 变)。 */
  private static String tikuAnswer(Context ctx, Cfg x, String questionsText){
    String txt=questionsText==null?"":questionsText.trim();
    if(txt.length()==0 || txt.charAt(0)!='[') return null;  // 带 上 下 文 前 缀 / 非 批 格 式 → 跳 过 题 库, 走 模 型
    String[] blocks=splitBatch(txt);
    if(blocks==null || blocks.length==0) return null;
    // 题 块 [idx] → 答案槽 位. app.js 的 scan() 让 idx 从 0 连 续, 而 __ksnAutoFill 用 "q"+位置 取答案,
    // 所以 槽 位 就 是 题 块 序 号; 万一 索引 跳 号/不 从 0 起, 回 退 成 按 出 现 顺 序 (老实 按 位置 交)。
    String[] tikuVals=new String[blocks.length];
    String[] stems=new String[blocks.length];   // 题干预留: 前端按题干把答案对齐到具体那一道题
    int[] idxs=new int[blocks.length];
    boolean contiguous=true;
    int hits=0;
    String op=op();   // 本轮答题的操作号（answer() 设的）；null 时埋点照记，只是不挂 op
    // 免 费 库 串 行 (服务端限 1 并发) 且 有 1.2s 最 小 间 隔: 整 批 都 连 不 上 时 每 题 白 等 会 拖 慢 答 题,
    // 所 以 只 给 第 一 题 一 次 探 路 机 会, 连 不 上 则 本 批 剩 下 的 题 直 接 走 付 费库/模 型。
    boolean freeOk=true;
    for(int i=0;i<blocks.length;i++){
      java.util.regex.Matcher m=BATCH_LINE.matcher(blocks[i]);
      if(!m.find()){ idxs[i]=i; contiguous=false; continue; }
      idxs[i]=parseIntSafe(m.group(1),i);
      if(idxs[i]!=i) contiguous=false;
      String type=m.group(2)==null?"":m.group(2).trim();
      String body=m.group(3)==null?"":m.group(3);
      stems[i]=body==null?"":body;
      KsnTiku.Q q=KsnTiku.parseBlock(type, body);
      KsnTiku.Hit h=KsnTiku.lookup(ctx, x, q, freeOk);
      if(i==0) freeOk=KsnTiku.freeReachable();   // 第 一 题 判 断 免 费 库 还 通 不 通
      if(h==null) continue;
      // 题库答案要按题型校验：选择题必须能落到 A/B/C/D，否则这个值填不进去
      // （实测付费库对「单选题」返回了布尔 true —— 页面上 letters 为空 → 一个都不选，
      //  随后 app.js 的兜底又把每题点成 A，整份作业全 A）。这类值丢弃，交模型重答。
      if(!tikuValueFitsType(type, h.value)){
        Log.i("KSN-AGNES","题库答案与题型不符, 丢弃转模型: type="+type+" value="+h.value);
        // tiku.reject {why:"type_mismatch"}：只记题型，**不记 value**（那是答案原文）
        try{
          org.json.JSONObject d=new org.json.JSONObject();
          d.put("why","type_mismatch");
          d.put("type", type==null?"":type);
          KsnLog.mod("tiku","tiku.reject",op,null,d);
        }catch(Throwable z){}
        continue;
      }
      hits++;
      int slot=contiguous?i:indexOf(idxs,idxs[i],i);
      if(slot<0 || slot>=tikuVals.length) slot=i;
      tikuVals[slot]=h.value;
    }
    if(hits==0) return null;                    // 全 miss → 纯 模 型

    // ============================================================
    // 付费库不可用（没填卡密 / 已熔断）时，**不许走「全命中跳过模型」这条捷径**。
    //
    // 用户明确要求：免费库即使全命中，只要付费库不可用，模型也必须参与。
    // 理由很实际：免费库对填空/简答的判定是「有文字就算命中」
    // （tikuValueFitsType 对 essay 只挡 true/false，「shape」也只是把 vals 拼起来），
    // 所以它很容易在没有付费库兜底的情况下，用一段不相干的文字把整题占掉，
    // 模型一次都不跑 —— 表现就是「配了模型却还是用题库」。
    //
    // 正常顺序应当是：免费 → 付费 → 模型，前两者都拿不到可信答案才用模型。
    // ============================================================
    boolean paidOk = false;
    try{ paidOk = KsnTiku.paidAvailable(x); }catch(Throwable t){ paidOk = false; }

    if(hits<blocks.length || !paidOk){
      // 部分命中 → 剩余题交模型；
      // 全命中但付费库不可用 → 也让模型跑一轮，用它的结果覆盖/补齐。
      String ai=ask(ctx, questionsText, null);
      java.util.Map<Integer,String> amap=aiAnswerMap(ai);
      String[] merged=new String[blocks.length];
      for(int i=0;i<blocks.length;i++){
        // 付费库可用时：题库优先（权威数据优先）；
        // 付费库不可用时：**模型优先** —— 因为此时题库只剩免费库，
        // 它对 essay 的「有文字就算命中」不可信。
        String tv=(tikuVals[i]!=null && tikuVals[i].length()>0)? tikuVals[i] : null;
        String mv=amap.containsKey(Integer.valueOf(i))? amap.get(Integer.valueOf(i)) : null;
        if(tv==null){ merged[i]=mv==null?"":mv; continue; }
        if(mv==null || mv.length()==0){ merged[i]=tv; continue; }
        merged[i]= paidOk ? tv : mv;
      }
      Log.i("KSN-AGNES","题库 "+hits+"/"+blocks.length+" 命中, 付费库"
            +(paidOk?"可用→题库优先":"不可用→模型优先")+", 已合并");
      return buildAnswersJson(merged);
    }
    Log.i("KSN-AGNES","题库全命中 "+blocks.length+" 题, 付费库可用 → 跳过模型");
    return buildAnswersJson(tikuVals, stems);
  }
  private static int indexOf(int[] arr,int v,int def){
    for(int i=0;i<arr.length;i++) if(arr[i]==v) return i;
    return def;
  }
  /**
   * 题库返回的值能不能直接填进这种题。
   *
   * 实测坑：付费库对「单选题」返回 value="true"（它内部把对错存成了布尔），
   * app.js 走 `val.toUpperCase().replace(/[^A-Z]/g,"")` 得到 ""，一个选项都不点；
   * 紧接着 app.js 的填充兜底又按旧逻辑点了第一项 → 整份作业全选 A。
   *
   * 这里按题型把明显不合格的值挡掉，让它回落模型重答（模型答不出就留空）。
   *  - 选择/判断类：必须含有 A-H 字母，或对错语义（对/错/√/×/true/false/正确/错误）
   *  - 填空/简答类：只要有非空文字就认
   */
  private static boolean tikuValueFitsType(String type,String value){
    String v=value==null?"":value.trim();
    if(v.length()==0) return false;
    String t=type==null?"":type.toLowerCase();
    boolean choice = t.contains("single")||t.contains("单选")||t.contains("multiple")||t.contains("multi")
                   ||t.contains("多选")||t.contains("judge")||t.contains("判断")||t.contains("对错")
                   ||t.contains("choice");
    if(!choice){
      // 填空/简答/论述(essay)：有文字就认，但**布尔字面量不算答案**。
      // 实测踩过：某次简答题被模型判成判断题，回了 "false"，一路放行填进了简答框。
      // 简答框里出现 true/false 必然是题型误判，宁可留空让模型重答。
      String low=v.toLowerCase();
      if(low.equals("true")||low.equals("false")||v.equals("对")||v.equals("错")) return false;
      return true;
    }
    if(t.contains("judge")||t.contains("判断")||t.contains("对错")) return true;  // 判断题任何值都交给 app.js 判对错
    // 选择题：答案必须是**纯字母串**（允许常见分隔符），否则就是废值。
    //
    // 旧实现是「文本里含任意一个 A-H 字母就 return true」，太宽了：
    // 实测题库返回 "Int32 String" 和 "select student ... inner join ..." 都通过了
    // —— 因为里面随便就带个 c/d/e。这些值一路放行到 app.js，再被
    // _ansUsableForChoice 拒掉，结果就是「已取到答案但未填进去」，卷面全空。
    //
    // 正确判据：剥掉分隔符和常见前缀后，剩下的必须全由 A-H 组成。
    String s=v;
    // 去掉「答案：」「选」这类前缀
    s=s.replaceAll("^(?i)(?:正确)?(?:答案|选项)\\s*[:：]?\\s*","");
    s=s.replaceAll("^(?i)选\\s*","");
    // 去掉包裹括号
    s=s.replaceAll("^[（(【\\[]\\s*","").replaceAll("\\s*[）)】\\]]$","");
    if(s.length()==0) return false;
    int letters=0, others=0;
    for(int i=0;i<s.length();i++){
      char c=s.charAt(i);
      if(c>='A' && c<='H'){ letters++; continue; }
      if(c>='a' && c<='h'){ letters++; continue; }
      // 分隔符：逗号/顿号/分号/斜杠/竖线/空格/加号
      if(c==','||c=='，'||c=='、'||c==';'||c=='；'||c=='/'||c=='|'||c=='+'||c=='＋'
         ||c==' '||c=='\t'){ continue; }
      others++;
    }
    // 必须至少一个字母，且**不允许任何非字母其它字符**
    return letters>0 && others==0;
  }
  /** 拆 批: app.js 的 batchText() 用 "\n\n" 连 题 块, 每 块 形 如 "[idx] (type) 题干" (不可变 宽 度) */
  private static String[] splitBatch(String text){
    String[] parts=text.split("\n\\s*\n+");
    java.util.List<String> out=new java.util.ArrayList<String>();
    for(int i=0;i<parts.length;i++){
      String s=parts[i]==null?"":parts[i].trim();
      if(s.length()>0) out.add(s);
    }
    return out.toArray(new String[0]);
  }
  /** app.js 批 格 式 行 头: "[12] (multi 含图1) 题干…" (题型 里 可 能 带 " 含图N") */
  private static final java.util.regex.Pattern BATCH_LINE=
    java.util.regex.Pattern.compile("(?s)^\\[(\\d+)\\]\\s*\\(([^)]*)\\)\\s*(.*)$");
  private static int parseIntSafe(String s,int def){
    try{ return Integer.parseInt(s.trim()); }catch(Throwable t){ return def; }
  }
  /** 解 析 模 型 返 回 {"answers":[{"qid":"q0","value":"A"}]} → pos→value (qid "q"+pos 或按 序) */
  private static java.util.Map<Integer,String> aiAnswerMap(String aiResult){
    java.util.Map<Integer,String> m=new java.util.HashMap<>();
    try{
      String s=aiResult==null?"":aiResult; int bs=s.indexOf("{"), be=s.lastIndexOf("}");
      if(bs>=0&&be>bs) s=s.substring(bs,be+1);
      JSONObject o=new JSONObject(s); JSONArray a=o.optJSONArray("answers");
      if(a!=null){ for(int i=0;i<a.length();i++){ JSONObject q=a.optJSONObject(i); if(q==null) continue;
        int pos=i; String qid=q.optString("qid","");
        if(qid.startsWith("q")&&qid.length()>1){ try{ pos=Integer.parseInt(qid.substring(1)); }catch(Throwable t){} }
        m.put(Integer.valueOf(pos), q.optString("value",""));
      }}
    }catch(Throwable t){}
    return m;
  }
  /** 按 pos 拼 {"answers":[{"qid":"q0","value":..},..]} (空=该题留白) */
  private static String buildAnswersJson(String[] vals){
    return buildAnswersJson(vals, null);
  }
  /** 带题干的版本。前端 __ksnAutoFill 收到整批答案时，靠 stem 把每条答案
   *  对齐到页面上具体那一道题——不带 stem 只能按下标猜，一屏多题时会错位。 */
  private static String buildAnswersJson(String[] vals, String[] stems){
    try{
      JSONArray a=new JSONArray();
      for(int i=0;i<vals.length;i++){
        JSONObject q=new JSONObject();
        q.put("qid","q"+i);
        q.put("value", vals[i]==null?"":vals[i]);
        if(stems!=null && i<stems.length && stems[i]!=null && stems[i].length()>0){
          String st=stems[i];
          if(st.length()>300) st=st.substring(0,300);   // 题干只用于对齐，不必全带上
          q.put("stem", st);
        }
        a.put(q);
      }
      JSONObject o=new JSONObject(); o.put("answers", a); return o.toString();
    }catch(Throwable t){ return "{\"answers\":[]}"; }
  }

  /** 视觉 答题 (图片 base64, 走 visionModel; 未 开 视觉 则 退 文本) */
  public static String answerImage(Context ctx, String questionsText, String imageBase64){
    Cfg x=load(ctx);
    if(!x.vision || imageBase64==null || imageBase64.length()==0) return ask(ctx, questionsText, null);
    return askWithImage(ctx, questionsText, imageBase64, x.visionModel.length()>0?x.visionModel:x.model);
  }

  private static String ask(Context ctx, String text, String modelOverride){
    Cfg x=load(ctx);
    String model=modelOverride!=null?modelOverride:x.model;
    String reason=effReasoning(x);
    String url=fullApi(x);
    // §5.4 泄漏修复：原来这里打 url 前 50 字。用户常把 key 拼在 query 上
    // （?key=sk-xxx），前 50 字足够把一个可用的 key 带进 logcat。改成只留 host+path。
    Log.i("KSN-AGNES","ask apiLen="+(x.api==null?-1:x.api.length())+" keyLen="+(x.key==null?-1:x.key.length())+" model="+(model==null?"":model)+
      " url="+(url.length()>0?hostOf(url):"<EMPTY>")+" ctx="+(ctx==null?"null":ctx.getClass().getSimpleName()));
    String op=op();
    long t0=System.currentTimeMillis();
    // 再压一句到 user 消息末尾。
    // 只靠 system prompt 约束不住：实测模型会回整段解释性英文
    // （"We need answer Chinese multi. Need know ROS? ..."），
    // app.js 的 tryParseAnswers 拿不到 JSON → 一题都填不进去。
    // 模型对「最后一条消息的最后一句」最敏感，所以补在这里。
    String tail="\n\n只回 JSON，不要解释、不要代码块、不要复述题目：{\"answers\":[{\"qid\":\"q0\",\"value\":\"...\"}]}";
    String userText=text+tail;
    String body;
    if(isResponses(x)){
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature+",\"max_output_tokens\":"+x.maxTokens
        +",\"input\":[{\"role\":\"system\",\"content\":"+json(SYS)+"}"
        +",{\"role\":\"user\",\"content\":"+json(userText)+"}]}";
    } else {
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature
        +",\"max_tokens\":"+x.maxTokens+",\"reasoning_effort\":\""+esc(reason)+"\""
        +",\"response_format\":{\"type\":\"json_object\"}"
        +",\"messages\":[{\"role\":\"system\",\"content\":"+json(SYS)+"}"
        +",{\"role\":\"user\",\"content\":"+json(userText)+"}]}";
    }
    String r=doPost(url, x.key, body, 60000);
    // response_format 不是所有端点都支持（有的返回 400 unsupported parameter）。
    // 失败就退成不带它的请求，绝不因为一个可选参数把整题丢掉。
    if(!isResponses(x) && needRetryWithoutFormat(r)){
      Log.i("KSN-AGNES","response_format 被拒, 去掉重试");
      logModelRetry(op, 1, "response_format");
      String body2="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature
        +",\"max_tokens\":"+x.maxTokens+",\"reasoning_effort\":\""+esc(reason)+"\""
        +",\"messages\":[{\"role\":\"system\",\"content\":"+json(SYS)+"}"
        +",{\"role\":\"user\",\"content\":"+json(userText)+"}]}";
      r=doPost(url, x.key, body2, 60000);
    }
    String out=isResponses(x)? parseResponses(r) : extract(r);
    // model.call：msg_len 是**请求正文长度**（不是题干、不是内容本身）；code 是「有没有拿到可用答案」
    logModelCall(op, isResponses(x)?"responses":"chat", model,
        text==null?0:text.length(), System.currentTimeMillis()-t0,
        (out==null||out.length()==0)?"empty":"ok");
    return out;
  }

  /** 判断是不是「因为 response_format 被拒」而失败。
   *  只在明确的参数错误上重试，网络/鉴权错误不重试（重试也没用，还多花钱）。 */
  private static boolean needRetryWithoutFormat(String r){
    if(r==null) return false;
    String s=r;
    if(s.startsWith("ERR:")) return false;
    String low=s.toLowerCase();
    // 典型的参数不支持
    return (low.contains("response_format")||low.contains("unsupported")||low.contains("invalid_request"))
           && s.length()<2000;   // 正常答案不会含这些词，且不会这么短
  }

  private static String askWithImage(Context ctx, String text, String b64, String model){
    Cfg x=load(ctx);
    String reason=effReasoning(x);
    String url=fullApi(x);
    String body;
    if(isResponses(x)){
      // AI Responses: 内容块类型必须是 input_text / input_image。
      // 混用 chat 的 "text" / "image_url" 会被服务端拒：
      //   unknown variant `text`, expected one of `input_text`, `output_text`, `input_image`, ...
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature
        +",\"max_output_tokens\":"+x.maxTokens
        +",\"input\":[{\"role\":\"system\",\"content\":"+json(SYS)+"},"
        +"{\"role\":\"user\",\"content\":[{\"type\":\"input_text\",\"text\":"+json(text)+"},"
        +"{\"type\":\"input_image\",\"image_url\":\"data:image/png;base64,"+esc(b64)+"\"}]}]}";
    } else {
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature
        +",\"max_tokens\":"+x.maxTokens+",\"reasoning_effort\":\""+esc(reason)+"\""
        +",\"messages\":[{\"role\":\"system\",\"content\":"+json(SYS)+"},"
        +"{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":"+json(text)+"},"
        +"{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/png;base64,"+esc(b64)+"\"}}]}]}";
    }
    String r=doPost(url, x.key, body, 90000);
    return isResponses(x)? parseResponses(r) : extract(r);
  }

  /** POST, 网 络 抖 动 重 试 一 次, 返 回 原 始 响 应. */
  private static String doPost(String url, String key, String body, int readTO){
    String r=postRaw(url, key, body, 20000, readTO);
    if(isNetErr(r)) r=postRaw(url, key, body, 20000, readTO);
    return r;
  }
  private static String postRaw(String api, String key, String body, int connTO, int readTO){
    HttpURLConnection c=null;
    long t0=System.currentTimeMillis();
    try{
      c=(HttpURLConnection)new URL(api).openConnection();
      c.setRequestMethod("POST"); c.setConnectTimeout(connTO); c.setReadTimeout(readTO);
      c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+key);
      try(OutputStream os=c.getOutputStream()){ os.write(body.getBytes("UTF-8")); }
      int code=c.getResponseCode();
      InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
      String resp=readAll(is); Log.i("KSN-AGNES","code="+code+" len="+(resp==null?-1:resp.length()));
      logNetReq(op(), "POST", api, code, System.currentTimeMillis()-t0);
      return resp==null?"":resp;
    }catch(Exception e){
      Log.i("KSN-AGNES","err="+e.getMessage());
      logNetReq(op(), "POST", api, -1, System.currentTimeMillis()-t0);
      return "{\"error\":\""+e.getMessage()+"\"}";
    }
    finally{ if(c!=null)c.disconnect(); }
  }
  /** 解 析 AI Responses (output_text / output[].content[].text). */
  private static String parseResponses(String resp){
    try{
      JSONObject o=new JSONObject(resp);
      // output_text 是服务端拼好的最终文本，优先用；为空则继续往下找
      String ot=o.optString("output_text","");
      if(ot!=null && ot.trim().length()>0) return ot;

      JSONArray out=o.optJSONArray("output");
      if(out!=null){
        StringBuilder answer=new StringBuilder();
        StringBuilder reasoning=new StringBuilder();
        for(int i=0;i<out.length();i++){
          JSONObject it=out.optJSONObject(i);
          if(it==null) continue;
          String type=it.optString("type","");

          // ============================================================
          // 必须**按条目类型分流**，不能把 output 里的文本全拼一起。
          //
          // 推理模型的 output 长这样：
          //   [ {type:"reasoning", content:[{type:"reasoning_text", text:"思考过程…"}]},
          //     {type:"message",   content:[{type:"output_text",   text:"{\"answers\":…}"}]} ]
          // 之前不分类型全拼，思考内容排在前面 → tryParseAnswers 从思考过程里
          // 抓到的第一段 JSON 被当成答案，表现就是「把模型思考内容当输出」。
          // ============================================================
          boolean isReasoning = type.contains("reasoning");
          if(it.has("text")){
            (isReasoning?reasoning:answer).append(it.optString("text",""));
            continue;
          }
          JSONArray cont=it.optJSONArray("content");
          if(cont!=null){
            for(int j=0;j<cont.length();j++){
              JSONObject p=cont.optJSONObject(j);
              if(p==null) continue;
              String pt=p.optString("type","");
              boolean partReasoning = pt.contains("reasoning") || isReasoning;
              (partReasoning?reasoning:answer).append(p.optString("text",""));
            }
          }
        }
        if(answer.length()>0) return answer.toString();
        // 没有正式答案才退回思考内容 —— 至少比返回整段原始 JSON 有用
        if(reasoning.length()>0) return reasoning.toString();
      }
      // 走到这里：合法 JSON，但一个可用文本都没抠出来。这也算解析失败 ——
      // 原来这段是**静默**下来的，模型答了却解析不出时日志里一个字都没有。
      logParseFail(op(), "responses_empty", resp, null);
    }catch(Throwable t){
      // ★ 原来这里是空 catch(Throwable t){}，模型答了但解析失败时完全无声。
      logParseFail(op(), "responses_json", resp, t);
    }
    return resp;
  }

  // ===== 设置 页 探测/测试 (全部 读 用户 配置, 不 写 新 凭据; 发 请求 前 校验 host) =====
  private static boolean safeHost(String url){
    try{
      URL u=new URL(url);
      String scheme=u.getProtocol()==null?"":u.getProtocol().toLowerCase();
      if(!scheme.equals("http")&&!scheme.equals("https")) return false;
      String host=u.getHost()==null?"":u.getHost().toLowerCase();
      if(host.equals("localhost")||host.equals("0.0.0.0")||host.equals("[::1]")) return false;
      if(host.startsWith("127.")) return false;
      if(host.startsWith("10.")||host.startsWith("192.168.")||host.startsWith("169.254.")
        ||host.startsWith("172.16.")||host.startsWith("172.17.")||host.startsWith("172.18.")||host.startsWith("172.19.")
        ||host.startsWith("172.20.")||host.startsWith("172.21.")||host.startsWith("172.22.")||host.startsWith("172.23.")
        ||host.startsWith("172.24.")||host.startsWith("172.25.")||host.startsWith("172.26.")||host.startsWith("172.27.")
        ||host.startsWith("172.28.")||host.startsWith("172.29.")||host.startsWith("172.30.")||host.startsWith("172.31.")) return false;
      if(host.startsWith("fc00")||host.startsWith("fe80")) return false;
      return true;
    }catch(Throwable t){ return false; }
  }
  private static String modelsUrl(String api){
    String u=api==null?"":api;
    if(u.contains("/chat/completions")) u=u.replace("/chat/completions","/models");
    else if(u.endsWith("/completions")) u=u.substring(0,u.length()-"/completions".length())+"/models";
    else if(!u.endsWith("/models")) u=u+"/models";
    return u;
  }
  /** 测 模型 连接: 发 一 条 最 小 请求 (按 模 式). OK / FAIL. */
  public static String testConnection(Context ctx){
    Cfg x=load(ctx);
    if(!safeHost(x.api)) return "FAIL: 非合法/私有地址 "+x.api;
    String body=isResponses(x)
      ? "{\"model\":\""+esc(x.model)+"\",\"max_output_tokens\":1,\"input\":[{\"role\":\"user\",\"content\":\"ping\"}]}"
      : "{\"model\":\""+esc(x.model)+"\",\"max_tokens\":1,\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}";
    String r=tcOnce(x, body);
    if(isNetErr(r)) r=tcOnce(x, body);   // 模拟 器 SSL reset/抖 动 → 重 试 一 次
    return r;
  }
  private static String tcOnce(Cfg x, String body){
    HttpURLConnection c=null;
    try{
      c=(HttpURLConnection)new URL(fullApi(x)).openConnection();
      c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(30000);
      c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+x.key);
      try(OutputStream os=c.getOutputStream()){ os.write(body.getBytes("UTF-8")); }
      int code=c.getResponseCode();
      InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
      String resp=readAll(is);
      if(code>=200&&code<300) return "OK: 连接通 · model="+x.model+" · "+(isResponses(x)?"AI Responses":"Chat Completions")+" · HTTP "+code;
      return "FAIL: HTTP "+code+" · "+(resp==null?"":(resp.length()>220?resp.substring(0,220):resp));
    }catch(Exception e){ return "FAIL: "+e.getMessage(); }
    finally{ if(c!=null)c.disconnect(); }
  }
  /** 拉 模型 列表 (GET /models, 用 当前 key). 返回 可 选 模型 id (换行 分 隔) 或 FAIL. */
  public static String listModels(Context ctx){
    Cfg x=load(ctx);
    String mu=modelsUrl(x.api);
    if(!safeHost(mu)) return "FAIL: 非合法/私有地址 "+mu;
    HttpURLConnection c=null;
    try{
      c=(HttpURLConnection)new URL(mu).openConnection();
      c.setRequestMethod("GET"); c.setConnectTimeout(15000); c.setReadTimeout(30000);
      c.setRequestProperty("Authorization","Bearer "+x.key);
      int code=c.getResponseCode();
      InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
      String resp=readAll(is);
      if(code>=200&&code<300){
        try{
          JSONObject o=new JSONObject(resp); JSONArray arr=o.optJSONArray("data");
          if(arr!=null){ StringBuilder b=new StringBuilder();
            for(int i=0;i<arr.length();i++){ JSONObject m=arr.optJSONObject(i); if(m!=null&&m.has("id")) b.append(m.optString("id")).append('\n'); }
            if(b.length()>0) return b.toString(); }
        }catch(Throwable t){}
        return resp;
      }
      return "FAIL: HTTP "+code+" · "+(resp==null?"":(resp.length()>220?resp.substring(0,220):resp));
    }catch(Exception e){ return "FAIL: "+e.getMessage(); }
    finally{ if(c!=null)c.disconnect(); }
  }
  /** 探 该 模型 支持 的 思考 档位: none 恒 有; low/medium/high/max 各 发 最 小 请求 试 探 是 否 被 接 受. 回 逗号 分 隔 可 用 档位. */
  public static String probeThinking(Context ctx){
    Cfg x=load(ctx);
    if(!safeHost(x.api)) return "FAIL: 非合法/私有地址 "+x.api;
    String url=fullApi(x);
    String[] cand={"none","low","medium","high","max"};
    StringBuilder ok=new StringBuilder("none");
    for(int i=1;i<cand.length;i++){
      String r=cand[i];
      String body=isResponses(x)
        ? "{\"model\":\""+esc(x.model)+"\",\"max_output_tokens\":1,\"reasoning\":{\"effort\":\""+r+"\"},\"input\":[{\"role\":\"user\",\"content\":\"ping\"}]}"
        : "{\"model\":\""+esc(x.model)+"\",\"max_tokens\":1,\"reasoning_effort\":\""+r+"\",\"messages\":[{\"role\":\"user\",\"content\":\"ping\"}]}";
      HttpURLConnection c=null;
      try{
        c=(HttpURLConnection)new URL(url).openConnection();
        c.setRequestMethod("POST"); c.setConnectTimeout(10000); c.setReadTimeout(20000);
        c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+x.key);
        try(OutputStream os=c.getOutputStream()){ os.write(body.getBytes("UTF-8")); }
        int code=c.getResponseCode();
        InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
        readAll(is);
        if(code>=200&&code<300) ok.append(",").append(r);
      }catch(Throwable t){ }
      finally{ if(c!=null)c.disconnect(); }
    }
    return "OK: "+ok.toString();
  }
  /** 测 视觉 分析: 用 一 张 图 base64 发 视觉 请求. OK / FAIL. */
  public static String testVision(Context ctx, String imageB64){
    Cfg x=load(ctx);
    if(!safeHost(x.api)) return "FAIL: 非合法/私有地址 "+x.api;
    if(imageB64==null||imageB64.length()==0) return "FAIL: 没有测试图 (先拍/选一张)";
    String vm=x.visionModel.length()>0?x.visionModel:x.model;
    String reason=effReasoning(x);
    String body;
    if(isResponses(x)){
      body="{\"model\":\""+esc(vm)+"\",\"max_output_tokens\":48,\"input\":[{\"role\":\"user\",\"content\":[{\"type\":\"input_text\",\"text\":\"这是什么图标/应用/图片? 一句话说你认出了什么\"},"
        +"{\"type\":\"input_image\",\"image_url\":\"data:image/png;base64,"+esc(imageB64)+"\"}]}]}";
    } else {
      body="{\"model\":\""+esc(vm)+"\",\"max_tokens\":48,\"reasoning_effort\":\""+esc(reason)+"\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"这是什么图标/应用/图片? 一句话说你认出了什么 (能说出一个名称即为识别成功, 不强求准确)\"},"
        +"{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/png;base64,"+esc(imageB64)+"\"}}]}]}";
    }
    String r=tvOnce(x, vm, body);
    if(isNetErr(r)) r=tvOnce(x, vm, body);   // SSL reset/抖 动 → 重 试
    return r;
  }
  private static String tvOnce(Cfg x, String vm, String body){
    HttpURLConnection c=null;
    try{ c=(HttpURLConnection)new URL(fullApi(x)).openConnection();
      c.setRequestMethod("POST"); c.setConnectTimeout(15000); c.setReadTimeout(60000);
      c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+x.key);
      try(OutputStream os=c.getOutputStream()){ os.write(body.getBytes("UTF-8")); }
      int code=c.getResponseCode();
      InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
      String resp=readAll(is);
      if(code>=200&&code<300) return "OK: 视觉可用 · model="+vm+" · HTTP "+code+" · "+(resp==null?"":resp.length()+"B");
      return "FAIL: HTTP "+code+" · "+(resp==null?"":(resp.length()>220?resp.substring(0,220):resp));
    }catch(Exception e){ return "FAIL: "+e.getMessage(); }
    finally{ if(c!=null)c.disconnect(); }
  }

  private static String post(Context ctx, String api, String key, String body){
    // 网络 抖 动 (SSL reset/超时) 重试 一 次; 4xx/5xx 业务 错 不 重 试
    String r=postOnce(api, key, body, 20000, 60000);
    if(isNetErr(r)) r=postOnce(api, key, body, 20000, 60000);
    return r;
  }
  private static String postOnce(String api, String key, String body, int connTO, int readTO){
    HttpURLConnection c=null;
    try{
      c=(HttpURLConnection)new URL(api).openConnection();
      c.setRequestMethod("POST"); c.setConnectTimeout(connTO); c.setReadTimeout(readTO);
      c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+key);
      try(OutputStream os=c.getOutputStream()){ os.write(body.getBytes("UTF-8")); }
      int code=c.getResponseCode();
      InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
      String resp=readAll(is); Log.i("KSN-AGNES","code="+code+" len="+(resp==null?-1:resp.length()));
      return extract(resp);
    }catch(Exception e){ Log.i("KSN-AGNES","err="+e.getMessage()); return "{\"error\":\""+e.getMessage()+"\"}"; }
    finally{ if(c!=null)c.disconnect(); }
  }
  /** 是 不 是 网络 层 错 (SSL reset/超 时/连 不 上) → 值 得 重 试; 模 型 业 务 错 不 重 试 */
  private static boolean isNetErr(String r){
    if(r==null) return false;
    return r.contains("SSL")||r.contains("Read error")||r.contains("SocketTimeout")||r.contains("SocketTimeoutException")
      ||r.contains("reset")||r.contains("refused")||r.contains("Failed to connect")||r.contains("UnknownHost")||r.contains("connect timed out");
  }

  private static String esc(String s){ return s==null?"":s.replace("\"","\\\""); }
  private static String json(String s){ StringBuilder b=new StringBuilder("\"");
    for(int i=0;i<s.length();i++){ char ch=s.charAt(i);
      switch(ch){ case '"': b.append("\\\""); break; case '\\': b.append("\\\\"); break;
        case '\n': b.append("\\n"); break; case '\r': b.append("\\r"); break; case '\t': b.append("\\t"); break;
        default: if(ch<32) b.append(String.format("\\u%04x",(int)ch)); else b.append(ch); } }
    return b.append('"').toString(); }
  /**
   * 从 chat/completions 响应里取出 content。
   *
   * 旧实现是手写扫字符串找 `"content"` 后面第一对引号：
   *     int j=resp.indexOf('"',i+1); int k=resp.indexOf('"',j+1);
   * 这是**错的**：content 本身是 JSON 字符串，里面全是 \" 转义引号，
   * 下一个引号往往就是那个转义引号 —— 于是答案被截成两个字符 "{\"。
   *
   * 后果非常隐蔽：
   *   · 选择题答案是纯字母（无引号）→ 碰巧正确，看起来一切正常
   *   · 填空/简答的文字答案必然带 JSON 引号 → 必然被截断
   *     → tryParseAnswers 拿不到 JSON → 兜底把 "{\" 写进第一个空
   *   · 表面上像「模型没参与、题库在兜」，其实模型答了、答案在落地前碎掉
   *
   * 现在直接用 org.json 正规解析，不再手写转义处理。
   */
  private static String extract(String resp){
    if(resp==null) return "";
    // 1) 正规解析（快且正确）
    try{
      JSONObject o=new JSONObject(resp);
      JSONArray ch=o.optJSONArray("choices");
      if(ch!=null && ch.length()>0){
        JSONObject c0=ch.optJSONObject(0);
        if(c0!=null){
          JSONObject msg=c0.optJSONObject("message");
          if(msg!=null){
            String ct=msg.optString("content","");
            if(ct!=null && ct.length()>0) return ct;
            // 推理模型可能把答案放 reasoning_content / 只有 tool_calls
            String rc=msg.optString("reasoning_content","");
            if(rc!=null && rc.length()>0) return rc;
          }
          String txt=c0.optString("text","");
          if(txt!=null && txt.length()>0) return txt;
        }
      }
      // 有些端点直接给 content
      String direct=o.optString("content","");
      if(direct!=null && direct.length()>0) return direct;
    }catch(Throwable t){
      // ★ 原来这里是空 catch，响应不是标准 JSON 时（有的端点会回 SSE / 纯文本）
      //   走下面的手写兜底，但**失败原因一点不剩**。留一条 model.parse_fail 再往下走。
      logParseFail(op(), "chat_json", resp, t);
    }

    // 2) 兜底：老办法（有些端点的响应不是标准 JSON）
    try{
      int i=resp.indexOf("\"content\""); if(i<0) return resp;
      i=resp.indexOf(':',i);
      int j=resp.indexOf('"',i+1); if(j<0) return resp;
      // 这里必须处理转义：从 j+1 开始扫到**未转义**的收尾引号
      StringBuilder sb=new StringBuilder();
      int m=j+1;
      while(m<resp.length()){
        char ch=resp.charAt(m);
        if(ch=='\\'){
          if(m+1>=resp.length()) break;
          char nx=resp.charAt(m+1);
          switch(nx){
            case 'n': sb.append('\n'); break;
            case 't': sb.append('\t'); break;
            case 'r': sb.append('\r'); break;
            case '"': sb.append('"'); break;
            case '\\': sb.append('\\'); break;
            case '/': sb.append('/'); break;
            case 'u':
              try{ sb.append((char)Integer.parseInt(resp.substring(m+2,m+6),16)); m+=4; }
              catch(Throwable t2){ sb.append(nx); }
              break;
            default: sb.append(nx);
          }
          m+=2; continue;
        }
        if(ch=='"') break;          // 未转义的收尾引号 → content 结束
        sb.append(ch); m++;
      }
      String out=sb.toString();
      return out.length()>0? out : resp;
    }catch(Exception e){ return resp; }
  }
  private static String readAll(InputStream is)throws IOException{ if(is==null)return "";
    BufferedReader r=new BufferedReader(new InputStreamReader(is,"UTF-8")); StringBuilder b=new StringBuilder(); String l;
    while((l=r.readLine())!=null) b.append(l).append('\n'); r.close(); return b.toString(); }
}
