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
  private static final String SYS="\u4f60\u662f\u8d85\u7ea7\u8f85\u5bfc,\u7528\u7528\u6237\u7684\u8bed\u8a00\u7b80\u77ed\u56de\u7b54:\u5355\u9009/\u591a\u9009\u8f93\u51fa\u9009\u9879\u5b57\u6bcd(\u5982 C \u6216 ABC),\u5224\u65ad\u9898\u8f93\u51fa \u5bf9/\u9519,\u586b\u7a9f/\u7b80\u7b54\u8f93\u51fa\u7b80\u7701\u7b54\u6848\u3002\u4e0d\u8981\u590d\u8ff0\u9898\u76ee\u3002";

  /** 读 用户 配置 → 一个 结构 (缺 字段 给 默认) */
  public static class Cfg {
    String api=DEF_API, key=DEF_KEY, model=DEF_MODEL, visionModel="";
    String mode="chat";   // 接 入 模 式: chat=/chat/completions (OpenAI 标 准) | responses=/responses (AI Responses)
    boolean vision=false, deepThink=false, elementAutoAnswer=true, focusPin=true;
    double temperature=0; String reasoning="none";
    String reasoningLevels="none,low,medium,high,max";
    int contextWindow=128000, maxTokens=4096, maxBatch=80;
    boolean autoExam=true, autoWork=true, autoQuiz=true, autoSubmit=false;  // 自动 交 卷 默 认 关, 需 用 户 在 设 置 显 式 打 开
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
    // 题 库 (xxt 思 路: 题 库 优 先, 大 模 型 兜 底) — 公 网 题 库, 无 需 学 通 登 录
    String tikuSource="auto";       // auto=内 置 柠 蒙 | lemon | yanxi | tikuadapter | off
    String tikuEndpoint="", tikuToken="";
    boolean tikuFirst=false;       // 题 库 命 中 直 接 用, 没 命 中 才 走 AI (默 认 关; 开=题 库 优 先, 省 AI/可 离 线)
    // 视 频 刷 课 + 课 程 审 计 (默 认 全 关, 不 影 响 现 有 答 题/签 到)
    boolean autoVideo=false, videoAudit=false;
    int videoConcur=1; float videoSpeed=1.0f;
    // 签 到 增 强: 二 维 码 / 拍 照 云 盘 / 签 退 (默 认 全 关)
    boolean qrSign=false, photoSign=false, signOut=false;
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
          x.focusPin=o.optBoolean("focusPin",true);
          if(o.has("temperature")) x.temperature=o.getDouble("temperature");
          x.reasoning=o.optString("reasoning","none");
          x.reasoningLevels=o.optString("reasoningLevels", x.reasoningLevels);
          if(o.has("contextWindow")) x.contextWindow=o.getInt("contextWindow");
          if(o.has("maxTokens")) x.maxTokens=o.getInt("maxTokens");
          if(o.has("maxBatch")) x.maxBatch=o.getInt("maxBatch");
          JSONObject a=o.optJSONObject("auto");
          if(a!=null){ x.autoExam=a.optBoolean("exam",true); x.autoWork=a.optBoolean("work",true);
            x.autoQuiz=a.optBoolean("quiz",true); x.autoSubmit=a.optBoolean("submit",false);
            x.chainWork=a.optBoolean("chain",false); }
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
          x.tikuSource=o.optString("tikuSource","auto");
          x.tikuEndpoint=o.optString("tikuEndpoint",""); x.tikuToken=o.optString("tikuToken","");
          x.tikuFirst=o.optBoolean("tikuFirst",true);
          x.autoVideo=o.optBoolean("autoVideo",false); x.videoAudit=o.optBoolean("videoAudit",false);
          if(o.has("videoConcur")) x.videoConcur=o.getInt("videoConcur");
          if(o.has("videoSpeed")) x.videoSpeed=(float)o.optDouble("videoSpeed",1.0);
          x.qrSign=o.optBoolean("qrSign",false); x.photoSign=o.optBoolean("photoSign",false); x.signOut=o.optBoolean("signOut",false);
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

  /** 内置 answer (无 Context): 走 默认 配置 */
  public static String answer(String questionsText){ return answer(null, questionsText); }

  /** 纯 文本 答题 (题 库 优 先 + 大 模 型 兜 底; 题 库 关/没 命 中 时 行 为 与 原 来 完 全 一 样) */
  public static String answer(Context ctx, String questionsText){
    Cfg x=load(ctx);
    if(x.tikuFirst && x.tikuSource!=null && !"off".equalsIgnoreCase(x.tikuSource.trim())){
      String t=tikuAnswer(ctx, x, questionsText);
      if(t!=null) return t;   // 题 库 覆 盖 (全 命 中, 或 部 分 命 中 已 合 并 AI)
    }
    return ask(ctx, questionsText, null);
  }

  /** 题库优先 + AI 兜底: 全命中→只用题库(省AI); 部分命中→AI补+题库覆盖; 0命中/关/格式不符→null(走纯AI) */
  private static String tikuAnswer(Context ctx, Cfg x, String questionsText){
    String txt=questionsText==null?"":questionsText.trim();
    if(!txt.startsWith("[")) return null;   // 带上下文前缀/非批格式 → 跳过题库, 走AI (不改变行为)
    String[] qs=parseBatch(txt);
    if(qs.length==0) return null;
    String[] tikuVals=new String[qs.length]; int hits=0;
    for(int i=0;i<qs.length;i++){
      String[] p=qs[i].split("\u0001",2);
      String type=p[0]; String stem=p.length>1?p[1]:p[0];
      KsnTiku.Hit h=KsnTiku.lookup(ctx, x, stem, type);
      if(h!=null){ tikuVals[i]=h.value; hits++; }
    }
    if(hits==0) return null;
    if(hits<qs.length){
      String ai=ask(ctx, questionsText, null);
      java.util.Map<Integer,String> amap=aiAnswerMap(ai);
      String[] merged=new String[qs.length];
      for(int i=0;i<qs.length;i++) merged[i]=(tikuVals[i]!=null)? tikuVals[i] : (amap.containsKey(i)? amap.get(i): "");
      Log.i("KSN-AGNES","题库 "+hits+"/"+qs.length+" 命中, 其余 AI");
      return buildAnswersJson(merged);
    }
    Log.i("KSN-AGNES","题库 全命中 "+qs.length+" 题, 跳过 AI");
    return buildAnswersJson(tikuVals);
  }
  /** 拆批: "[idx] (type) stem" 按 \n\n 分, 每行 → "type\u0001stem" */
  private static String[] parseBatch(String text){
    String[] chunks=text.split("\n\n+"); String[] out=new String[chunks.length];
    for(int i=0;i<chunks.length;i++){
      String c=chunks[i].trim(); String type="", stem=c;
      java.util.regex.Matcher m=java.util.regex.Pattern.compile("^\\[\\d+\\]\\s*\\(([^)]*)\\)\\s*(.*)$").matcher(c);
      if(m.find()){ type=m.group(1).trim(); stem=m.group(2).trim(); }
      out[i]=type+"\u0001"+stem;
    }
    return out;
  }
  /** 解析 AI 返回 {"answers":[{"qid":"q0","value":"A"}]} → pos→value (qid "q"+pos 或按序) */
  private static java.util.Map<Integer,String> aiAnswerMap(String aiResult){
    java.util.Map<Integer,String> m=new java.util.HashMap<>();
    try{
      String s=aiResult==null?"":aiResult; int bs=s.indexOf("{"), be=s.lastIndexOf("}");
      if(bs>=0&&be>bs) s=s.substring(bs,be+1);
      JSONObject o=new JSONObject(s); JSONArray a=o.optJSONArray("answers");
      if(a!=null){ for(int i=0;i<a.length();i++){ JSONObject q=a.optJSONObject(i); if(q==null) continue;
        int pos=i; String qid=q.optString("qid","");
        if(qid.startsWith("q")&&qid.length()>1){ try{ pos=Integer.parseInt(qid.substring(1)); }catch(Throwable t){} }
        m.put(pos, q.optString("value",""));
      }}
    }catch(Throwable t){}
    return m;
  }
  /** 按 pos 拼 {"answers":[{"qid":"q0","value":..},..]} (空=该题留白) */
  private static String buildAnswersJson(String[] vals){
    try{
      JSONArray a=new JSONArray();
      for(int i=0;i<vals.length;i++){ JSONObject q=new JSONObject(); q.put("qid","q"+i); q.put("value", vals[i]==null?"":vals[i]); a.put(q); }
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
    Log.i("KSN-AGNES","ask apiLen="+(x.api==null?-1:x.api.length())+" keyLen="+(x.key==null?-1:x.key.length())+" model="+(model==null?"":model)+
      " url="+(url.length()>0?(url.substring(0,Math.min(50,url.length()))):"<EMPTY>")+" ctx="+(ctx==null?"null":ctx.getClass().getSimpleName()));
    String body;
    if(isResponses(x)){
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature+",\"max_output_tokens\":"+x.maxTokens
        +",\"input\":[{\"role\":\"system\",\"content\":"+json(SYS)+"},"
        +"{\"role\":\"user\",\"content\":"+json(text)+"}]}";
    } else {
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature
        +",\"max_tokens\":"+x.maxTokens+",\"reasoning_effort\":\""+esc(reason)+"\""
        +",\"messages\":[{\"role\":\"system\",\"content\":"+json(SYS)+"},"
        +"{\"role\":\"user\",\"content\":"+json(text)+"}]}";
    }
    String r=doPost(url, x.key, body, 60000);
    return isResponses(x)? parseResponses(r) : extract(r);
  }

  private static String askWithImage(Context ctx, String text, String b64, String model){
    Cfg x=load(ctx);
    String reason=effReasoning(x);
    String url=fullApi(x);
    String body;
    if(isResponses(x)){
      // AI Responses: 图 走 input_image
      body="{\"model\":\""+esc(model)+"\",\"temperature\":"+x.temperature+",\"max_output_tokens\":"+x.maxTokens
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
    try{
      c=(HttpURLConnection)new URL(api).openConnection();
      c.setRequestMethod("POST"); c.setConnectTimeout(connTO); c.setReadTimeout(readTO);
      c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json"); c.setRequestProperty("Authorization","Bearer "+key);
      try(OutputStream os=c.getOutputStream()){ os.write(body.getBytes("UTF-8")); }
      int code=c.getResponseCode();
      InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
      String resp=readAll(is); Log.i("KSN-AGNES","code="+code+" len="+(resp==null?-1:resp.length()));
      return resp==null?"":resp;
    }catch(Exception e){ Log.i("KSN-AGNES","err="+e.getMessage()); return "{\"error\":\""+e.getMessage()+"\"}"; }
    finally{ if(c!=null)c.disconnect(); }
  }
  /** 解 析 AI Responses (output_text / output[].content[].text). */
  private static String parseResponses(String resp){
    try{
      JSONObject o=new JSONObject(resp);
      if(o.has("output_text")) return o.optString("output_text","");
      JSONArray out=o.optJSONArray("output");
      if(out!=null){ StringBuilder sb=new StringBuilder();
        for(int i=0;i<out.length();i++){ JSONObject it=out.optJSONObject(i); if(it==null)continue;
          if(it.has("text")){ sb.append(it.optString("text","")); continue; }
          JSONArray cont=it.optJSONArray("content");
          if(cont!=null){ for(int j=0;j<cont.length();j++){ JSONObject p=cont.optJSONObject(j);
            if(p!=null) sb.append(p.optString("text","")); } } }
        if(sb.length()>0) return sb.toString(); }
    }catch(Throwable t){}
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
    if(!safeHost(x.api)) return "FAIL: 非 合法/私有 地址 "+x.api;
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
      if(code>=200&&code<300) return "OK: 连接 通 · model="+x.model+" · "+(isResponses(x)?"AI Responses":"Chat Completions")+" · HTTP "+code;
      return "FAIL: HTTP "+code+" · "+(resp==null?"":(resp.length()>220?resp.substring(0,220):resp));
    }catch(Exception e){ return "FAIL: "+e.getMessage(); }
    finally{ if(c!=null)c.disconnect(); }
  }
  /** 拉 模型 列表 (GET /models, 用 当前 key). 返回 可 选 模型 id (换行 分 隔) 或 FAIL. */
  public static String listModels(Context ctx){
    Cfg x=load(ctx);
    String mu=modelsUrl(x.api);
    if(!safeHost(mu)) return "FAIL: 非 合法/私有 地址 "+mu;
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
    if(!safeHost(x.api)) return "FAIL: 非 合法/私有 地址 "+x.api;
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
    if(!safeHost(x.api)) return "FAIL: 非 合法/私有 地址 "+x.api;
    if(imageB64==null||imageB64.length()==0) return "FAIL: 没有 测试 图 (先 拍/选 一 张)";
    String vm=x.visionModel.length()>0?x.visionModel:x.model;
    String reason=effReasoning(x);
    String body;
    if(isResponses(x)){
      body="{\"model\":\""+esc(vm)+"\",\"max_output_tokens\":48,\"input\":[{\"role\":\"user\",\"content\":[{\"type\":\"input_text\",\"text\":\"这是 什么 图标/应用/图片? 一 句 话 说 你 认 出 了 什 么\"},"
        +"{\"type\":\"input_image\",\"image_url\":\"data:image/png;base64,"+esc(imageB64)+"\"}]}]}";
    } else {
      body="{\"model\":\""+esc(vm)+"\",\"max_tokens\":48,\"reasoning_effort\":\""+esc(reason)+"\",\"messages\":[{\"role\":\"user\",\"content\":[{\"type\":\"text\",\"text\":\"这是 什么 图标/应用/图片? 一 句 话 说 你 认 出 了 什 么 (能 说 出 一 个 名 称 即 为 识别 成 功, 不 强 求 准 确)\"},"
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
      if(code>=200&&code<300) return "OK: 视觉 可 用 · model="+vm+" · HTTP "+code+" · "+(resp==null?"":resp.length()+"B");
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
  private static String extract(String resp){
    try{
      int i=resp.indexOf("\"content\""); if(i<0)return resp;
      i=resp.indexOf(':',i); int j=resp.indexOf('"',i+1); int k=resp.indexOf('"',j+1);
      String c0=resp.substring(j+1,k); StringBuilder o=new StringBuilder(); int m=0;
      while(m<c0.length()){ char ch=c0.charAt(m);
        if(ch=='\\'&&m+1<c0.length()){ char nx=c0.charAt(m+1);
          switch(nx){ case 'n':o.append('\n');break; case 't':o.append('\t');break; case '"':o.append('"');break; case '\\':o.append('\\');break;
            case 'u': o.append((char)Integer.parseInt(c0.substring(m+2,m+6),16)); m+=4; break; default:o.append(nx); } m+=2; continue; }
        o.append(ch); m++; }
      return o.toString();
    }catch(Exception e){ return resp; }
  }
  private static String readAll(InputStream is)throws IOException{ if(is==null)return "";
    BufferedReader r=new BufferedReader(new InputStreamReader(is,"UTF-8")); StringBuilder b=new StringBuilder(); String l;
    while((l=r.readLine())!=null) b.append(l).append('\n'); r.close(); return b.toString(); }
}
