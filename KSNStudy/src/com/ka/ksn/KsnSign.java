package com.ka.ksn;
import android.content.Context;
import android.util.Log;
import org.json.JSONObject;
import org.json.JSONArray;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;

/** KSN 签到引擎 (基于 逆 向 "随地大小签" chaoxingsignfaker 的 学习通 PPT 签到 协议):
 *  - listActives: v2/apis/active/student/activelist?fid=0 → 可 签到 PPT 活动
 *  - sign:        pptSign/stuSignajax (courseId/classId/activePrimaryId/uid + 纬度/经度/地址 [+mockData])
 *  - checkSignCode: widget/sign/pcStuSignController/checkSignCode (签到 码)
 *  - uploadFace:  v2/apis/sign/collectionfilephotoEnc + pptSign/check-face-result (人脸 签到)
 *  会话 cookie 走 宿主 学习通 的 CookieManager (已 登录). 位置 存 ksn_user.json signLocation. */
public class KsnSign {
  public static final String TAG="KSN-SIGN";
  private static final String BASE="https://mobilelearn.chaoxing.com";
  private static final String UA="Mozilla/5.0 (Linux; Android 16) chaoxing KSN/1";
  /** 地图 选点器 暂存 的 选中 坐标 [lat,lng] (KsnLocPicker JS 桥 回 传) */
  public static volatile double[] lastPicked=null;

  /** 锁定 坐标: 存 signLocation + 标记 signLocked=true (签到 永远 用 它 + mockData 绕 距离) */
  public static String saveLockedLocation(Context ctx, double lat, double lng){
    String r=saveLocation(ctx, lat, lng, "锁定");
    markLocked(ctx, true);
    return r;
  }
  /** 是否 已 锁定 坐标 */
  public static boolean markLocked(Context ctx, boolean locked){
    try{
      String raw=KsnConfig.load(ctx); JSONObject o=raw!=null&&raw.length()>2?new JSONObject(raw):new JSONObject();
      o.put("signLocked", locked);
      return KsnConfig.save(ctx, o.toString());
    }catch(Throwable t){ return false; }
  }
  public static boolean isLocked(Context ctx){
    try{
      String raw=KsnConfig.load(ctx); if(raw==null||raw.length()<3) return false;
      return new JSONObject(raw).optBoolean("signLocked", false);
    }catch(Throwable t){ return false; }
  }

  /** 保存/读 签到 位置 (纬度,经度,地址 字符串) → ksn_user.json.signLocation */
  public static String saveLocation(Context ctx, double lat, double lng, String addr){
    try{
      String raw=KsnConfig.load(ctx); JSONObject o=raw!=null&&raw.length()>2?new JSONObject(raw):new JSONObject();
      o.put("signLocation", String.format(java.util.Locale.US,"%.6f,%.6f,",lat,lng)+(addr==null?"":addr));
      KsnConfig.save(ctx,o.toString()); Log.i(TAG,"saveLocation "+lat+","+lng+" "+addr);
      return "ok";
    }catch(Throwable t){ Log.i(TAG,"saveLocation err "+t); return "err:"+t; }
  }
  public static String loadLocation(Context ctx){
    try{
      String raw=KsnConfig.load(ctx); if(raw==null||raw.length()<3) return "";
      JSONObject o=new JSONObject(raw);
      if(o.has("signLocation")){
        Object v=o.get("signLocation");
        if(v instanceof String){ String s=(String)v; if(s.length()>0) return s; }
        JSONObject loc=o.optJSONObject("signLocation");
        if(loc!=null) return String.format(java.util.Locale.US,"%.6f,%.6f,",loc.optDouble("lat"),loc.optDouble("lng"))+loc.optString("addr","");
      }
      return "";
    }catch(Throwable t){ return ""; }
  }

  /** 宿主 学习通 会话 cookie. 反射 getCookies 覆盖 多个 chaoxing 域, 合并 (抓 齐 _uid/__cnv/__cvid 等). */
  private static String cookieHeader(Context ctx){
    try{
      android.webkit.CookieManager cm=android.webkit.CookieManager.getInstance();
      java.lang.reflect.Method m=null;
      try{ m=cm.getClass().getMethod("getCookies", String.class); }catch(Throwable t){}
      java.util.LinkedHashSet<String> toks=new java.util.LinkedHashSet<String>();
      String[] hosts={"https://mobilelearn.chaoxing.com/","https://i.chaoxing.com/","https://passport2.chaoxing.com/","https://chaoxing.com/"};
      for(int i=0;i<hosts.length;i++){
        String c=null;
        if(m!=null){ try{ c=(String)m.invoke(cm, hosts[i]); }catch(Throwable t){} }
        if(c==null||c.length()==0){ try{ c=cm.getCookie(hosts[i]); }catch(Throwable t){} if(c==null)c=""; }
        if(c!=null && c.length()>0) for(String kv:c.split(";")){ String t=kv.trim(); if(t.length()>0) toks.add(t); }
      }
      StringBuilder sb=new StringBuilder();
      for(String t:toks){ if(sb.length()>0) sb.append("; "); sb.append(t); }
      return sb.length()>0?sb.toString():(cm.getCookie(hosts[0])==null?"":cm.getCookie(hosts[0]));
    }catch(Throwable t){ return ""; }
  }
  /** 取 _uid (会话 用户 id) */
  private static long sessionUid(){
    try{
      String c=cookieHeader(null);
      java.util.regex.Matcher mm=java.util.regex.Pattern.compile("_uid=(\\d+)").matcher(c==null?"":c);
      if(mm.find()) return Long.parseLong(mm.group(1));
    }catch(Throwable t){}
    return -1;
  }

  /** 列 可 签到 PPT 活动 (fid=0) */
  public static String listActives(Context ctx){
    String ck=cookieHeader(ctx);
    Log.i(TAG,"listActives cookie len="+(ck==null?-1:ck.length())+" hasUid="+(ck!=null&&ck.contains("_uid"))+" hasCnv="+(ck!=null&&ck.contains("__cnv")));
    String resp=http(ctx,"GET",BASE+"/v2/apis/active/student/activelist?fid=0&showNotStartedActive=0",null,ck);
    Log.i(TAG,"activelist len="+(resp==null?-1:resp.length())+" body="+(resp==null?"":resp.length()>240?resp.substring(0,240):resp));
    return resp==null?"":resp;
  }

  /** 单 条 PPT 签到 提交 (字 段 对 齐 逆 向 "随 地 大 小 签" 的 headless 表 单):
   *  latitude/longitude/address + location/locationResult (JSON, mock 时 内 嵌 mockData) + signCode + name/deviceCode.
   *  loc="lat,lng,addr" (可 空); mock=绕 距 离; code=签 到 码; name/dev=活 动 名/设 备 码. */
  public static String sign(Context ctx, long activePrimaryId, long courseId, long classId, long uid, String loc, boolean mock, String code, String name, String dev){
    String ck=cookieHeader(ctx);
    StringBuilder form=new StringBuilder();
    form.append("courseId=").append(courseId).append("&classId=").append(classId);
    form.append("&activePrimaryId=").append(activePrimaryId);
    form.append("&uid=").append(uid);
    form.append("&general=6&sys=6&ls=6");
    form.append("&appType=15&isTeacherViewOpen=0");
    form.append("&clientip=&vpProbability=-1&vpStrategy=");
    form.append("&faceCode=&faceEncAid=");
    if(code!=null && code.length()>0) form.append("&signCode=").append(urlenc(code));
    if(name!=null && name.length()>0) form.append("&name=").append(urlenc(name));
    if(dev!=null && dev.length()>0) form.append("&deviceCode=").append(urlenc(dev));
    if(loc!=null && loc.length()>0){
      String[] p=loc.split(",");
      String lat=p[0].trim(), lng=(p.length>1?p[1].trim():""), addr=(p.length>2?p[2].trim():"");
      form.append("&latitude=").append(lat);
      form.append("&longitude=").append(lng);
      form.append("&address=").append(urlenc(addr));
      // 参 考 软 件 关 键 字 段: location / locationResult = 定 位 结 果 JSON (服 务 端 认 这 俩)
      String aEsc=addr.replace("\"","\\\"");
      String locJson="{\"result\":1,\"latitude\":"+lat+",\"longitude\":"+lng+",\"address\":\""+aEsc+"\"}";
      String locResJson=locJson;
      if(mock){
        int cb=locJson.lastIndexOf("}");
        locResJson=locJson.substring(0,cb)+",\"mockData\":\"{\\\"strategy\\\":0,\\\"probability\\\":-1}\"}";
      }
      form.append("&location=").append(urlenc(locJson));
      form.append("&locationResult=").append(urlenc(locResJson));
    }
    if(mock) form.append("&mockData=").append(urlenc("{\"strategy\":0,\"probability\":-1}"));
    String url=BASE+"/pptSign/stuSignajax?&clientip=&appType=15&ifTiJiao=1&vpProbability=-1&vpStrategy=";
    String resp=http(ctx,"POST",url,form.toString(),ck);
    Log.i(TAG,"sign active="+activePrimaryId+" code="+(code==null||code.length()==0?"-":code)+" mock="+mock+" loc="+(loc==null||loc.length()==0?"none":loc.split(",")[0])+" resp="+(resp==null?"null":resp.length()));
    return resp==null?"":resp;
  }
  /** 旧 签 名 兼 容 封 装 */
  public static String sign(Context ctx, long activePrimaryId, long courseId, long classId, long uid, String loc, boolean mock){
    return sign(ctx, activePrimaryId, courseId, classId, uid, loc, mock, null, null, null);
  }

  /** 手 势 签 到 页 URL: 学 习通 内 置 H5 (smali 逆 出) → KSN 自 带 webview 直 开 代 画 */
  public static String signPageUrl(Context ctx, String rcode){
    long uid=sessionUid();
    return BASE+"/newsign/studentSign?rcode="+urlenc(rcode==null?"":rcode)+"&uid="+(uid>0?uid:"");
  }
  /** 读 已 学 手 势 (ksn_user.json.gesture, JSON {t,p}); 空 串 = 没 学 */
  public static String loadGesture(Context ctx){
    try{
      String raw=KsnConfig.load(ctx); if(raw==null||raw.length()<3) return "";
      JSONObject o=new JSONObject(raw); String g=o.optString("gesture","");
      return g.length()>2?g:"";
    }catch(Throwable t){ return ""; }
  }

  // ===== 自 带 签 到 页 自 动 开 (手 势/滑 块 类 签 到 需 在 页 面 上 代 画/代 滑; KSN 自 己 的 webview 完 成, 3 分 钟 节 流) =====
  private static long lastPageLaunch=0;
  public static boolean launchSignPage(Context ctx){
    try{
      long now=System.currentTimeMillis();
      if(now-lastPageLaunch<180000) return false;
      String resp=listActives(ctx);
      if(resp==null||resp.trim().startsWith("<")) return false;
      JSONObject root=new JSONObject(resp);
      JSONArray recs=root.optJSONArray("records");
      if(recs==null) recs=root.optJSONArray("list");
      if(recs==null){ JSONObject d=root.optJSONObject("data"); if(d!=null){ recs=d.optJSONArray("records"); if(recs==null) recs=d.optJSONArray("list"); } }
      if(recs==null||recs.length()==0) return false;
      for(int i=0;i<recs.length();i++){
        JSONObject r=recs.optJSONObject(i); if(r==null) continue;
        long apid=r.optLong("activePrimaryId", r.optLong("id",-1));
        int status=r.optInt("signStatus", r.optInt("status",-1));
        boolean pending=(r.optInt("signable",1)==1) && status!=1;
        if(!pending||apid<=0) continue;
        String code=fetchSignCodeByDetail(ctx, apid);
        if(code.length()==0) code=loadSignCode(ctx);
        android.content.Intent in=new android.content.Intent(ctx, com.ka.ksn.KsnSignPage.class);
        in.putExtra("rcode", code==null?"":code);
        in.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        lastPageLaunch=now;
        ctx.startActivity(in);
        Log.i(TAG,"launchSignPage apid="+apid+" rcode="+(code==null||code.length()==0?"-":code));
        return true;
      }
      return false;
    }catch(Throwable t){ Log.i(TAG,"launchSignPage err "+t.getMessage()); return false; }
  }

  /** 签到 码 校验 */
  public static String checkSignCode(Context ctx, String code){
    String form="code="+urlenc(code==null?"":code)+"&clientip=&appType=15";
    String url=BASE+"/widget/sign/pcStuSignController/checkSignCode";
    String r=http(ctx,"POST",url,form,cookieHeader(ctx));
    if(r==null||r.length()==0) return "接 口 无 返 回 · 用 「重 取 签 到 码」 或 等 自 动 捕 获";
    String t=r.trim();
    if(t.startsWith("<")){
      // 500 HTML (tengine) → 不 把 HTML 吐 给 用 户, 给 可 操 作 提 示
      String cached=loadSignCode(ctx);
      return "校 验 接 口 返 回 错 误 (500 HTML) · "+(cached.length()>0?"已 有 缓 存 签 到 码, 签 到 页 会 自 动 填":"点 「重 取 签 到 码」 或 打 开 课 程 后 台 让 KSN 自 动 捕 获");
    }
    return r.length()>160?r.substring(0,160):r;
  }

  // ===== 签 到 码: 后 台 获 取 → 缓 存 (ksn_user.json ksnSignCode) → 签 到 页 自 动 填 =====
  /** 缓 存 签 到 码 (来 源: page=页 面 捕 获 / api=接 口 取 的) */
  public static void cacheSignCode(Context ctx, String code, String src){
    try{
      if(code==null) return; code=code.trim(); if(code.length()<1||code.length()>32) return;
      String raw=KsnConfig.load(ctx); JSONObject o=raw!=null&&raw.length()>2?new JSONObject(raw):new JSONObject();
      o.put("ksnSignCode", code); o.put("ksnSignCodeAt", String.valueOf(System.currentTimeMillis()/1000L));
      o.put("ksnSignCodeSrc", src==null?"":src);
      KsnConfig.save(ctx, o.toString()); Log.i(TAG,"cacheSignCode '"+code+"' src="+src);
    }catch(Throwable t){ Log.i(TAG,"cacheSignCode err "+t); }
  }
  /** 读 缓 存 签 到 码; 空 串 = 没 有 */
  public static String loadSignCode(Context ctx){
    try{
      String raw=KsnConfig.load(ctx); if(raw==null||raw.length()<3) return "";
      JSONObject o=new JSONObject(raw); return o.optString("ksnSignCode","");
    }catch(Throwable t){ return ""; }
  }
  /** 设 置 页 展 示 行: "码 · 来 源 · 时 间" */
  public static String signCodeLine(Context ctx){
    try{
      String code=loadSignCode(ctx);
      if(code.length()==0) return "未 捕 获 · 打 开 课 程 签 到 后 台 KSN 自 动 获 取, 或 点 「重 取 签 到 码」";
      String raw=KsnConfig.load(ctx); JSONObject o=new JSONObject(raw);
      String src=o.optString("ksnSignCodeSrc",""); long at=o.optLong("ksnSignCodeAt",0);
      String ts="";
      if(at>0){ java.text.SimpleDateFormat f=new java.text.SimpleDateFormat("MM-dd HH:mm"); ts=" · "+f.format(new java.util.Date(at*1000L)); }
      return code+" · "+(src.length()>0?src:"缓 存")+ts;
    }catch(Throwable t){ return loadSignCode(ctx); }
  }
  /** signDetail 单 条 取 码: POST /newsign/signDetail (逆 向 "随 地 大 小 签" ChaoxingQRCodeSigner).
   *  服 务 端 响 应 里 带 signCode 字 段 = 老 师 设 的 签 到 码 (不 需 要 先 知 道 码 也 能 取 回 来). */
  public static String fetchSignCodeByDetail(Context ctx, long activePrimaryId){
    try{
      String ck=cookieHeader(ctx);
      if(activePrimaryId<=0) return "";
      String form="activePrimaryId="+activePrimaryId+"&appType=15&msg=";
      String resp=http(ctx,"POST",BASE+"/newsign/signDetail?clientip=&appType=15",form,ck);
      if(resp==null||resp.length()==0||resp.trim().startsWith("<")){ Log.i(TAG,"signDetail apid="+activePrimaryId+" 无 效 返 回"); return ""; }
      JSONObject root=new JSONObject(resp);
      String[] paths={null,"data","result"};
      for(int i=0;i<paths.length;i++){
        JSONObject o=root;
        if(paths[i]!=null){ o=root.optJSONObject(paths[i]); if(o==null) continue; }
        String c=o.optString("signCode","");
        if(c.length()>=1){
          String old=loadSignCode(ctx);
          cacheSignCode(ctx, c, "api-signDetail"); Log.i(TAG,"signDetail apid="+activePrimaryId+" → 签 到 码 '"+c+"'");
          if(!c.equals(old)){
            // 码 变 了 (老 师 每 次 重 设) → 弹 通 知, 通 知 里 就 写 这 个 码 (挂 后 台 也 收 到, 灵 活 不 阻 塞)
            try{ com.ka.ksn.KsnNotify.post(ctx, "KSN 签 到 码", "当 前 签 到 码: "+c+" · 后 台 已 自 动 用 它 签 到"); }catch(Throwable t){}
          }
          return c;
        }
      }
      Log.i(TAG,"signDetail apid="+activePrimaryId+" 响 应 无 signCode ("+resp.length()+")");
      return "";
    }catch(Throwable t){ Log.i(TAG,"signDetail err "+t.getMessage()); return ""; }
  }

  /** 从 签 到 活 动 列 表 里 扫 签 到 码 字 段 (randomCode/signCode/signCodeText…) → 缓 存 + 返 回; 扫 不 到 再 逐 条 signDetail 取 */
  public static String fetchSignCodeFromList(Context ctx){
    try{
      String resp=listActives(ctx);
      if(resp==null||resp.length()==0||resp.trim().startsWith("<")) return "";
      JSONObject root=new JSONObject(resp);
      JSONArray recs=root.optJSONArray("records");
      if(recs==null) recs=root.optJSONArray("list");
      if(recs==null){ JSONObject d=root.optJSONObject("data"); if(d!=null){ recs=d.optJSONArray("records"); if(recs==null) recs=d.optJSONArray("list"); } }
      if(recs==null) return "";
      String[] keys={"randomCode","signCode","signCodeText","code","checkCode","signCheckCode"};
      for(int i=0;i<recs.length();i++){
        JSONObject r=recs.optJSONObject(i); if(r==null) continue;
        for(int k=0;k<keys.length;k++){
          String v=r.optString(keys[k],"");
          if(v.length()>=2 && v.length()<=32){ cacheSignCode(ctx, v, "api"); return v; }
        }
      }
      // 列 表 里 没 带 码 → 逐 条 signDetail 取 (最 多 前 3 条 未 结 束 的)
      int tried=0;
      for(int i=0;i<recs.length()&&tried<3;i++){
        JSONObject r=recs.optJSONObject(i); if(r==null) continue;
        long apid=r.optLong("activePrimaryId", r.optLong("id",-1));
        int st=r.optInt("signStatus", r.optInt("status",-1));
        if(apid<=0) continue;
        if(st==1&&tried>0) continue;   // 已 签 完 的 放 后 面
        tried++;
        String c=fetchSignCodeByDetail(ctx, apid);
        if(c.length()>0) return c;
      }
      return "";
    }catch(Throwable t){ Log.i(TAG,"fetchSignCodeFromList err "+t.getMessage()); return ""; }
  }

  /** 人脸 签到: 上传 人脸 照片 (base64) → 再 校验 结果. */
  public static String uploadFace(Context ctx, String activePrimaryId, String courseId, String b64){
    String ck=cookieHeader(ctx);
    String up=BASE+"/v2/apis/sign/collectionfilephotoEnc?DB_STRATEGY=DEFAULT";
    // 简化: 直接 把 图片 作为 表单单 字节 提交 (chaoxing 收 base64/photo); 返回 faceEncAid
    String resp=http(ctx,"POST",up,"courseId="+courseId+"&activePrimaryId="+activePrimaryId+"&faceBase64="+urlenc(b64),ck);
    Log.i(TAG,"face upload resp="+(resp==null?"null":resp.length()));
    return resp==null?"":resp;
  }

  /** 一键 自动 签到: 列 可 签到 PPT 活动 → 逐个 提交 (带 保存 位置 + mock). 返回 摘要 文本. */
  public static String signAll(Context ctx){
    String loc=loadLocation(ctx);
    boolean useLock=KsnAgnes.load(ctx).signUseLockLoc;   // 开 关: 定 位 签 到 走 不 走 KSN 锁 定 坐 标
    if(!useLock) loc="";
    boolean mock=useLock;
    Log.i(TAG,"signAll: useLockLoc="+useLock+" 坐 标 '"+(loc.length()>0?loc:"(真 实 定 位, 不 注 入)")+"' · mock=" + mock);
    String ck=cookieHeader(ctx);
    if(ck.length()==0){ Log.i(TAG,"signAll: 无 会话 cookie (未 登录 学习通?)"); return "no-session"; }
    String listResp=listActives(ctx);
    if(listResp==null || listResp.length()==0 || listResp.trim().startsWith("<")){
      Log.i(TAG,"signAll: 活 动 列 表 接 口 返 回 非 JSON (前 80: "+(listResp==null?"null":listResp.substring(0,Math.min(80,listResp.length())))+") → 会 话 失 效/登 录 态 不 足/风 控 拦");
      return "html-blocked";
    }
    int signed=0, already=0, err=0;
    try{
      JSONObject root=new JSONObject(listResp);
      JSONArray recs=root.optJSONArray("records");
      if(recs==null) recs=root.optJSONArray("list");
      if(recs==null){ JSONObject d=root.optJSONObject("data"); if(d!=null) recs=d.optJSONArray("records"); if(recs==null&&d!=null) recs=d.optJSONArray("list"); }
      if(recs==null){ Log.i(TAG,"signAll: 未 解析 到 活动 列表 resp="+listResp.length()); return "no-actives"; }
      long uid=sessionUid();
      for(int i=0;i<recs.length();i++){
        JSONObject r=recs.getJSONObject(i);
        long apid=r.optLong("activePrimaryId", r.optLong("id",-1));
        long cid=r.optLong("courseId", r.optLong("cid",-1));
        long clid=r.optLong("classId", r.optLong("classid",-1));
        if(apid<=0||cid<=0) continue;
        // 已 签到 跳过
        int status=r.optInt("signStatus", r.optInt("status",-1));
        boolean signable=(r.optInt("signable",1)==1) && status!=1;
        if(!signable){ already++; continue; }
        // 签 到 码 每 次 都 可 能 不 一 样 → 签 前 重 取 该 活 动 最 新 码 (signDetail), 取 不 到 才 用 缓 存
        String codeNow=fetchSignCodeByDetail(ctx, apid);
        if(codeNow.length()==0) codeNow=loadSignCode(ctx);
        String resp=sign(ctx,apid,cid,clid,uid,loc,loc!=null&&loc.length()>0,
          codeNow,
          r.optString("name",""), r.optString("deviceCode",""));
        String low=resp==null?"":resp.toLowerCase();
        if(low.contains("\"success\"")||low.contains("success")&&!low.contains("fail")){ signed++; }
        else if(low.contains("已签到")||low.contains("signed")){ already++; }
        else { err++; Log.i(TAG,"sign apid="+apid+" resp="+resp.length()); }
      }
      String s="signed="+signed+" already="+already+" err="+err+" loc="+(loc==null?"none":loc.split(",")[0]);
      Log.i(TAG,"signAll "+s);
      return s;
    }catch(Throwable t){ Log.i(TAG,"signAll err "+t); return "err:"+t; }
  }

  // ---------- http 工具 ----------
  private static String http(Context ctx, String method, String url, String form, String cookie){
    HttpURLConnection c=null;
    try{
      c=(HttpURLConnection)new URL(url).openConnection();
      c.setRequestMethod(method);
      c.setConnectTimeout(20000); c.setReadTimeout(60000);
      c.setRequestProperty("User-Agent",UA);
      c.setRequestProperty("Referer",BASE+"/");
      c.setRequestProperty("X-Requested-With","XMLHttpRequest");
      c.setRequestProperty("Origin",BASE);
      if(cookie!=null && cookie.length()>0) c.setRequestProperty("Cookie",cookie);
      if(method.equals("POST")){
        c.setDoOutput(true); c.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");
        try(OutputStream os=c.getOutputStream()){ os.write((form==null?"":form).getBytes("UTF-8")); }
      }
      int code=c.getResponseCode();
      InputStream is=(code>=200&&code<300)?c.getInputStream():c.getErrorStream();
      String resp=readAll(is);
      Log.i(TAG,method+" "+(code)+" len="+(resp==null?-1:resp.length()));
      return resp==null?"":resp;
    }catch(Exception e){ Log.i(TAG,method+" err "+e.getMessage()); return "{\"error\":\""+e.getMessage()+"\"}"; }
    finally{ if(c!=null)c.disconnect(); }
  }
  private static String urlenc(String s){ try{ return java.net.URLEncoder.encode(s==null?"":s,"UTF-8"); }catch(Throwable t){ return ""; } }

  /** 二 维 码 签 到: refreshQRCode 拿 enc (签 到 码 只 存 在 二 维 码 里, 不 知 码 也 能 刷 新 取 回). 失 败 返 "" */
  public static String qrEnc(Context ctx, long activePrimaryId){
    try{
      String r=http(ctx,"GET",BASE+"/v2/apis/sign/refreshQRCode?activeId="+activePrimaryId,null,cookieHeader(ctx));
      if(r==null||r.trim().length()==0||r.trim().startsWith("<")) return "";
      JSONObject j=new JSONObject(r); JSONObject d=j.optJSONObject("data"); if(d!=null) j=d;
      String enc=j.optString("enc", j.optString("code",""));
      Log.i(TAG,"qrEnc apid="+activePrimaryId+" → "+(enc.length()>0?"有 enc":"无"));
      return enc;
    }catch(Throwable t){ Log.i(TAG,"qrEnc err "+t); return ""; }
  }

  /** 拍 照 签 到 (超 星 云 盘): 拿 token; 完 整 多 部 件 上 传 需 真 机 确 认 字 段, 这 里 做 到 token + 骨 架, 不 伪 装 成 功 */
  /** 拍 照 签 到: 超 星 云 盘 上 传 → objectId. token 接 口 返 JSON { "_token":... }, 必 须 取 _token 字 段 (不 是 整 串). */
  public static String uploadPhoto(Context ctx, byte[] photo){
    try{
      String ck=cookieHeader(ctx);
      String raw=http(ctx,"GET","https://pan-yz.chaoxing.com/api/token/uservalid",null,ck);
      String token="";
      try{ token=new JSONObject(raw).optString("_token",""); if(token.length()==0) token=raw==null?"":raw.trim().replace("\"",""); }catch(Throwable t){ token=""; }
      if(token.length()==0){ Log.i(TAG,"uploadPhoto 无 _token"); return ""; }
      long uid=sessionUid(); if(uid<0) uid=0;
      String boundary="----ksn"+System.currentTimeMillis();
      HttpURLConnection c=(HttpURLConnection)new URL("https://pan-yz.chaoxing.com/upload?_from=mobilelearn&_token="+urlenc(token)).openConnection();
      c.setDoOutput(true); c.setRequestMethod("POST"); c.setRequestProperty("User-Agent",UA);
      c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
      if(ck.length()>0) c.setRequestProperty("Cookie",ck);
      c.setConnectTimeout(20000); c.setReadTimeout(60000);
      OutputStream os=c.getOutputStream();
      os.write(("--"+boundary+"\r\n").getBytes("UTF-8"));
      os.write(("Content-Disposition: form-data; name=\"file\"; filename=\"1.png\"\r\n").getBytes("UTF-8"));
      os.write("Content-Type: image/png\r\n\r\n".getBytes("UTF-8"));
      os.write(photo);
      os.write(("\r\n--"+boundary+"\r\nContent-Disposition: form-data; name=\"puid\"\r\n\r\n"+uid+"\r\n").getBytes("UTF-8"));
      os.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"_token\"\r\n\r\n"+token+"\r\n--"+boundary+"--\r\n").getBytes("UTF-8"));
      os.flush(); os.close();
      int code=c.getResponseCode();
      InputStream is=(code>=200&&code<300)?c.getInputStream():c.getErrorStream();
      String resp=readAll(is); c.disconnect();
      String oid=""; try{ oid=new JSONObject(resp).optString("objectId",""); }catch(Throwable t){}
      Log.i(TAG,"uploadPhoto code="+code+" bytes="+(photo==null?0:photo.length)+" objectId="+(oid.length()>0?"有":"无"));
      return oid;
    }catch(Throwable t){ Log.i(TAG,"uploadPhoto err "+t); return ""; }
  }

  /** 签 退: 找 activeType==74 的 活 动, 走 同 一 条 stuSignajax 提 交 (只 差 活 动 类 型) */
  public static String signOut(Context ctx){
    try{
      String r=http(ctx,"GET",BASE+"/v2/apis/active/student/activelist?fid=0&showNotStartedActive=1",null,cookieHeader(ctx));
      if(r==null||r.trim().startsWith("<")) return "无 签 退 活 动 或 会 话 失 效";
      JSONObject root=new JSONObject(r); JSONObject d=root.optJSONObject("data"); if(d!=null) root=d;
      JSONArray list=root.optJSONArray("activeList"); if(list==null) list=root.optJSONArray("records"); if(list==null) return "无 签 退 活 动";
      StringBuilder s=new StringBuilder();
      for(int i=0;i<list.length();i++){
        JSONObject a=list.optJSONObject(i); if(a==null) continue;
        int at=a.optInt("activeType",2); if(at!=74) continue;   // 只 签 退
        long apid=a.optLong("activePrimaryId", a.optLong("id",0));
        long cid=a.optLong("courseId",0), clid=a.optLong("classId",0), uid=a.optLong("uid",0);
        String res=sign(ctx,apid,cid,clid,uid,loadLocation(ctx),true,null,null,null);
        s.append(a.optString("activeName","")).append(" → ").append(res).append(" | ");
      }
      if(s.length()==0) return "无 可 签 退 活 动";
      Log.i(TAG,"signOut "+s);
      return s.toString();
    }catch(Throwable t){ return "签 退 err:"+t; }
  }
  private static String readAll(InputStream is){ if(is==null) return "";
    try{ BufferedReader r=new BufferedReader(new InputStreamReader(is,"UTF-8")); StringBuilder b=new StringBuilder(); String l;
      while((l=r.readLine())!=null) b.append(l).append('\n'); r.close(); return b.toString(); }
    catch(Throwable t){ return ""; } }
}
