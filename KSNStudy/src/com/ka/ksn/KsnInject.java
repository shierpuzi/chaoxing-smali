package com.ka.ksn;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.Toast;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileWriter;
import org.json.JSONObject;
public class KsnInject {
  public static final String TAG="KSN";
  // 每个 Activity 只允许起一个注入循环。
  // 原仓库是在学通 smali 的 onCreate 里调 start()，一个页面只调一次；
  // 本融合版改成 ActivityLifecycleCallbacks 的 onActivityResumed 分发，同一个 Activity
  // 每次回到前台都会再进一次 start()。如果不拦，每 resume 一次就多一个 Handler 循环，
  // 最终 N 个循环同时 evaluateJavascript / 抢着注入，把页面拖死。
  // 这里用 IdentityHashMap 记「这个 Activity 已经起过循环」，并在 destroy 时移除。
  private static final java.util.Set<android.app.Activity> sStartedActivities=
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<android.app.Activity,Boolean>());

  /** Activity 销毁时清掉标记，下次进来还能重新起循环。由 KsnApp 的生命周期分发调用。 */
  public static void forget(android.app.Activity a){
    if(a==null) return;
    try{ sStartedActivities.remove(a); }catch(Throwable t){}
    // 标题控件与 Activity 同生命周期，一并清掉缓存，避免长期持引用泄漏
    try{
      View root=a.getWindow()!=null?a.getWindow().getDecorView():null;
      if(root!=null){
        synchronized(sTitleCache){ sTitleCache.remove(root); }
        synchronized(sPausedRoots){ sPausedRoots.remove(root); }
        View title=findTitleIn(root);
        if(title!=null) synchronized(sTitled){ sTitled.remove(title); }
      }
    }catch(Throwable t){}
  }

  public static void start(final Context ctx){
    if(ctx!=null){ try{ if(appCtx==null) appCtx=ctx.getApplicationContext(); }catch(Throwable t){} if(ctx instanceof android.app.Activity) curActivity=(android.app.Activity)ctx; }
    // 同一个 Activity 只起一个循环（幂等）
    if(ctx instanceof android.app.Activity){
      final android.app.Activity act=(android.app.Activity)ctx;
      synchronized(sStartedActivities){
        if(!sStartedActivities.add(act)){
          Log.i(TAG,"INJECT start 跳过: 该 Activity 已有注入循环 "+act.getClass().getName());
          try{ org.json.JSONObject d=new org.json.JSONObject(); d.put("act", act.getClass().getName());
            KsnLog.mod("web","web.inject.skip",null,null,d); }catch(Throwable t){}
          return;
        }
      }
    }
    Log.i(TAG,"INJECT start ctx="+(ctx==null?"null":ctx.getClass().getName())+" isAct="+(ctx instanceof android.app.Activity));
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("act", ctx==null?"":ctx.getClass().getSimpleName());
      d.put("has_wv", (ctx instanceof android.app.Activity) && countHttpWebViews((android.app.Activity)ctx)>0);
      KsnLog.mod("web","web.inject.start",null,null,d);
    }catch(Throwable t){}
    final Handler h=new Handler(Looper.getMainLooper());
    final boolean isAct = ctx instanceof android.app.Activity;
    // app.js 走 内联 base64 注入 (不 依赖 WebView file-access 设置; <script src=file://> 常 被 宿主 禁用)
    final String boot = buildBoot(ctx);
    final Runnable r=new Runnable(){
      int n=0;
      public void run(){
        try{
          // 屏 幕 常 亮 (keepScreenOn 开): webview JS 永 不 挂 起 → 挂 机 100% 可 靠; 每 10 tick 重 读 配 置
          if(isAct && n%10==0){
            com.ka.ksn.KsnAgnes.Cfg kc=com.ka.ksn.KsnAgnes.load(appCtx!=null?appCtx:ctx);
            if(kc!=null && kc.keepScreenOn){
              ((android.app.Activity)ctx).getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
          }
          View root = isAct? ((android.app.Activity)ctx).getWindow().getDecorView() : null;
          if(root!=null){
            WebView wv=find(root);
            if(wv!=null){ String u=wv.getUrl();
              if(u!=null && u.startsWith("http")){
                if(n==0) Log.i(TAG,"INJECT wv found url="+KsnLog.urlHostPath(u));
                if(n==0) logWvFound(u, 0);
                processWebView(wv, ctx, boot, n);
              } else { if(n<4) Log.i(TAG,"INJECT wv url non-http ="+KsnLog.urlHostPath(u)); if(n<4) logWvNone(n, -1, "non_http"); }
            } else { if(n<4) Log.i(TAG,"INJECT no webview yet (root childCount="+((android.view.ViewGroup)root).getChildCount()+")");
                     if(n<4) logWvNone(n, ((android.view.ViewGroup)root).getChildCount(), null); }
            hookTitleDoubleTap(root);
            // 每个 tick 都推真实状态（不只是暂停时）。
            // app.js 现在的默认值是「暂停」，靠这里放行；换页/刷新后新 WebView 也是靠它恢复。
            pushPausedToAll(root, !isPaused(root), true);
          } else { if(n<4) Log.i(TAG,"INJECT root null"); if(n<4) logWvNone(n, -1, "root_null"); }
        }catch(Throwable t){
          Log.i(TAG,"INJECT err "+t);
          // 注入循环每 1.5s 一圈，异常可能每圈都抛。**只在第 1 圈和第 40 圈各记一条**，
          // 避免一个持续性的异常把日志文件刷爆（40 圈 ≈ 1 分钟，足够看出「还在错」）。
          if(n==0 || n==40) logWebErr(n, t);
        }
        n++;
        // 不再设 600 次上限：app.js 的 ksnOn 默认是「暂停」，靠这个循环放行。
        // 循环一停就等于把答题一起停了（原来 15 分钟就停，实测暂停态也会一起失效）。
        // 代价是每 1.5s 一次遍历，很轻；Activity 销毁时 forget() 会释放。
        h.postDelayed(this,1500);   // 1.5s 循 环
      }
    };
    h.postDelayed(r,2000);   // 2000ms 首 次
  }

  // ================= 注入循环的结构化埋点（web.*） =================
  //
  // 限频纪律（这几条是本次改造最容易搞砸的地方）：
  //   · 注入循环 1.5s 一圈 → 这里的每一条都**只在 n<4 或 n==0 时**才可能落地，
  //     也就是一次注入的生命周期里最多 4 条，不会随循环刷屏。
  //   · 相对地，PROBE 那条（每 4 tick）改走 bridge.status，另有 10s 硬限频（见 processWebView）。

  /** 池里 http WebView 的个数（只数，不做任何副作用） */
  private static int countHttpWebViews(android.app.Activity a){
    try{
      View d=a.getWindow()!=null?a.getWindow().getDecorView():null;
      if(d==null) return 0;
      java.util.List<WebView> all=findAll(d);
      int k=0;
      for(int i=0;i<all.size();i++){
        String u=all.get(i).getUrl();
        if(u!=null && u.startsWith("http")) k++;
      }
      return k;
    }catch(Throwable t){ return 0; }
  }

  /** web.wv.found：首次找到 http WebView。URL 只留 host+path（query 里有 uid/rcode）。 */
  private static void logWvFound(String url, int n){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("n", n);
      d.put("url", url==null?"":url);
      KsnLog.mod("web","web.wv.found",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /**
   * web.wv.none：前 4 tick 都没找到可用 WebView。
   *
   * @param childCount 根视图子节点数；-1 表示「连根视图都没有/URL 不是 http」这类拿不到计数的情形
   * @param why        why 只在非标准情形带：null（真的没有）、"non_http"、"root_null"
   */
  private static void logWvNone(int n, int childCount, String why){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("n", n);
      d.put("child_count", childCount);
      if(why!=null) d.put("why", why);
      KsnLog.mod("web","web.wv.none",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** web.err：注入循环里抛异常。异常对象走 KsnLog.e，额外带 tick 号便于判断是否持续性故障。 */
  private static void logWebErr(int n, Throwable t){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("n", n);
      d.put("err", t==null?"":t.getClass().getSimpleName());
      KsnLog.mod("web","web.err",null,null,d);
    }catch(Throwable x){ /* ignore */ }
  }

  /**
   * 账号类别位。只回答「像什么」，不回显账号本身。
   * 为什么需要：手机号登录和学号登录走的是不同风控策略，排障时这个区别有意义。
   */
  private static String accKind(String a){
    try{
      if(a==null || a.length()==0) return "none";
      if(a.indexOf('@')>0) return "email";
      boolean allDigit=true;
      for(int i=0;i<a.length();i++){ if(!Character.isDigit(a.charAt(i))){ allDigit=false; break; } }
      if(allDigit) return a.length()==11 ? "phone" : "digits";
      return "text";
    }catch(Throwable t){ return "?"; }
  }
  /** 隐蔽 白 开关 (答题/考试 界面 右上 角 一 小 白 点): 点 一下 暂停/恢复 自动 答题. 视觉 尽量 淡 到 不 易 被 发现. */  public static boolean ksnOn=true;
  public static Context appCtx;   // app 级 兜 底 上 下 文 (KsnBridge 的 mCtx 偶 为 null 时 用 它 读 配 置/发 通 知)
  public static android.app.Activity curActivity;   // 最 近 活 动 Activity (自 动 重 登 用)

  // ================= 标题双击 暂停/继续 =================
  // 作业/考试页的标题（如「作业2 <作业名>」）是原生 WebToolbar 的
  // getTitleView()，不在 WebView 里，所以只能从原生侧挂手势。
  // 双击切换 app.js 里那个总开关 __KSN_SET，并用 Toast 报当前状态。
  // 用双击而不是按钮：标题栏是学通自己的，双击不改外观、不占位。
  // 暂停态按 Activity 记，不能用单个静态布尔：多个作业页/考试页同时存在时，
  // 一处暂停会串到另一处（实测状态错乱）。键是当前 Activity 的 DecorView。
  private static final java.util.Set<View> sPausedRoots=
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<View,Boolean>());
  private static boolean isPaused(View root){ synchronized(sPausedRoots){ return sPausedRoots.contains(root); } }
  private static void setPaused(View root, boolean v){
    synchronized(sPausedRoots){ if(v) sPausedRoots.add(root); else sPausedRoots.remove(root); }
  }
  private static final java.util.Set<View> sTitled=
      java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<View,Boolean>());

  /** 在窗口根里找 WebToolbar 的标题控件（只读；找不到返回 null）。
   *  shortcut: 每个 Activity 只扫一次就记住结果。学通的 WebToolbar 是页面级常驻的，
   *  不会在同一个 Activity 里换掉；真需要换（如动态改标题栏）时再改成按需重扫。 */
  private static View findTitleIn(View v){
    if(v==null) return null;
    synchronized(sTitleCache){
      if(sTitleCache.containsKey(v)) return sTitleCache.get(v);
    }
    View found=_findTitleIn(v);
    synchronized(sTitleCache){ sTitleCache.put(v, found); }
    return found;
  }
  private static final java.util.Map<View,View> sTitleCache=
      new java.util.IdentityHashMap<View,View>();

  private static View _findTitleIn(View v){
    if(v==null) return null;
    if(v.getClass().getName().endsWith("WebToolbar")){
      try{
        Object tv=v.getClass().getMethod("getTitleView").invoke(v);
        if(tv instanceof View) return (View)tv;
      }catch(Throwable t){}
    }
    if(v instanceof ViewGroup){
      ViewGroup g=(ViewGroup)v;
      for(int i=0;i<g.getChildCount();i++){ View r=_findTitleIn(g.getChildAt(i)); if(r!=null) return r; }
    }
    return null;
  }

  /** 给标题挂「双击暂停/继续」。注入循环每 1.5s 会重复调，必须幂等。 */
  private static void hookTitleDoubleTap(View root){
    final View title=findTitleIn(root);
    if(title==null) return;
    // 幂等：同一个标题控件只挂一次手势。注入循环每 1.5s 都会进来，
    // 用 IdentityHashMap 记住挂过的控件，否则会不停叠 OnTouchListener。
    synchronized(sTitled){ if(!sTitled.add(title)) return; }
    try{
      final android.content.Context ctx=title.getContext();
      final android.view.GestureDetector gd=new android.view.GestureDetector(ctx,
          new android.view.GestureDetector.SimpleOnGestureListener(){
            @Override public boolean onDown(android.view.MotionEvent e){ return true; }  // 必须 true，否则收不到后续事件
            @Override public boolean onDoubleTap(android.view.MotionEvent e){ togglePause(root, title, ctx); return true; }
          });
      title.setOnTouchListener(new View.OnTouchListener(){
        @Override public boolean onTouch(View v, android.view.MotionEvent ev){
          return gd.onTouchEvent(ev);   // 只消费双击，单击仍交给原控件
        }
      });
      Log.i(TAG,"标题双击已挂: "+title.getClass().getName());
      // 页面刷新后 app.js 的 ksnOn 会重置成 true，这里把原生侧的暂停态补推回去
      if(isPaused(root)) syncPaused(root, title);
    }catch(Throwable t){ Log.w(TAG,"hookTitleDoubleTap: "+t); }
  }

  /** 把暂停态推给**所有** WebView。
   *  不能用 find()：学通把 WebView 池化，树里可能有多个，find 只返回第一个，
   *  而正在答题的那个往往不是它 —— 实测漏推过一次（原生日志打了、页面照答）。
   *  quiet=true 时成功不打日志（1.5s 循环里用，避免刷屏）。 */
  private static void pushPausedToAll(View root, boolean on){
    pushPausedToAll(root, on, false);
  }
  private static void pushPausedToAll(View root, boolean on, boolean quiet){
    try{
      final java.util.List<WebView> all=findAll(root);
      final String js="try{window.__KSN_SET&&window.__KSN_SET("+on+");}catch(e){}";
      for(int i=0;i<all.size();i++){
        try{ all.get(i).evaluateJavascript(js, null); }catch(Throwable t){}
      }
      if(!quiet) Log.i(TAG,"推送暂停态 "+on+" → "+all.size()+" 个 WebView");
    }catch(Throwable t){ Log.w(TAG,"pushPausedToAll: "+t); }
  }

  /** 把原生侧暂停态同步给页面（挂手势时补推一次）。 */
  private static void syncPaused(View root, View title){
    try{ pushPausedToAll(root, !isPaused(root)); }catch(Throwable t){}
  }

  /** 切一次暂停/继续，并把状态推给当前 WebView 的 app.js。 */
  private static void togglePause(View root, View title, android.content.Context ctx){
    final boolean on=isPaused(root);      // 原来是暂停 → 这次变继续
    setPaused(root, !on);
    final String msg=on?"继续":"暂停";
    try{ Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show(); }catch(Throwable t){}
    Log.i(TAG,"标题双击 → "+(on?"继续":"暂停"));
    // 必须推给所有 WebView（池化），见 pushPausedToAll 注释
    try{ pushPausedToAll(((View)title.getRootView()), on); }catch(Throwable t){}
  }

  private static boolean reloginTried=false;
  private static boolean sReloginLogged=false;   // 登录页命中日志只打一次 (诊断用)
  /** 被 踢 到 登 录 页 时 自 动 填 账 号/密 码 + 点 登 录 (设 置 里 预 填, 只 存 本 地 ksn_user.json).
   *  在 登 录 页 onResume 由 smali 调 用. 按 资 源 id et_account/et_password/btn_login 精 确 填. */
  public static void reloginTick(android.app.Activity a){
    if(a==null) return;
    curActivity=a;
    try{
      com.ka.ksn.KsnAgnes.Cfg c=com.ka.ksn.KsnAgnes.load(appCtx!=null?appCtx:a);
      // 诊断: 登录页命中分支 C 必须留痕，否则「自动重登没生效」无法判断是
      //   (a) 分发器没命中 isLogin 还是 (b) 命中了但 autoRelogin 关着。
      // 只在轮询首轮打一次，避免 20 轮刷屏。
      if(!sReloginLogged){
        sReloginLogged=true;
        Log.i(TAG,"自动重登: 命中登录页 "+a.getClass().getName()
            +" autoRelogin="+c.autoRelogin+" 账号已填="+(c.loginAccount!=null && c.loginAccount.length()>0));
      }
      if(!c.autoRelogin || c.loginAccount==null || c.loginAccount.length()==0){ reloginTried=false; return; }
      if(reloginTried) return;   // 一 次 只 试 一 轮, 防 重 复 填
      reloginTried=true;
      android.content.Context app=appCtx!=null?appCtx:a.getApplicationContext();
      String pkg=app.getPackageName();
      int idA=app.getResources().getIdentifier("et_account","id",pkg);
      int idP=app.getResources().getIdentifier("et_password","id",pkg);
      int idB=app.getResources().getIdentifier("btn_login","id",pkg);
      android.view.View root=a.getWindow().getDecorView();
      android.widget.EditText acc=(idA!=0)?(android.widget.EditText)root.findViewById(idA):null;
      android.widget.EditText pwd=(idP!=0)?(android.widget.EditText)root.findViewById(idP):null;
      if(acc==null && pwd==null){ // 未 到 登 录 表 单 → 放 下 次
        reloginTried=false; return; }
      if(acc!=null){ acc.setText(c.loginAccount); }
      if(pwd!=null){ pwd.setText(c.loginPassword==null?"":c.loginPassword); }
      // §5.4 泄漏修复：原来这里明文打完整账号，logcat 抓到就是一条可用的登录名。
      // 现在只留「有没有填」+ 打码后的账号（形如 138****1234），诊断够用、凭据不外泄。
      Log.i("KSN","自动重登: 填账号 "+(c.loginAccount==null||c.loginAccount.length()==0?"(空)":"已填/长度"+c.loginAccount.length())+" …");
      try{
        org.json.JSONObject d=new org.json.JSONObject();
        // ★ 这里**不能**直接放 account 值。KsnLog.redact() 只匹配手机号/邮箱/长数字，
        //   像 zhangsan / teacher_li 这种纯字母账号一条规则都不中，会原文落盘。
        //   改成「长度 + 类别位」，既能区分「填的是手机号还是用户名」，又不留账号本身。
        d.put("acc_len", c.loginAccount==null?0:c.loginAccount.length());
        d.put("acc_kind", accKind(c.loginAccount));
        d.put("has_pwd", c.loginPassword!=null && c.loginPassword.length()>0);
        KsnLog.mod("page","page.relogin",null,null,d);
      }catch(Throwable t){}
      if(idB!=0){ android.view.View b=root.findViewById(idB); if(b!=null){ b.setEnabled(true); b.performClick(); Log.i("KSN","自动重登: 点登录"); } }
      // 点 完 后 允 许 下 一 次 被 踢 再 试
      new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable(){ public void run(){ reloginTried=false; } }, 6000);
    }catch(Throwable t){ Log.i("KSN","relogin err "+t); reloginTried=false; }
  }
  /** 跳 登 录 页 后 轮 询 自 动 重 登: 每 1.5s 试 一 次 reloginTick, 共 ~30s (表 单 一 上 来 就 填 好 点 登 录)
   *
   *  BUGFIX: 原实现是 this.run() 同步自递归 —— 20 轮在 UI 线程上一次性跑完，
   *  而 reloginTick 里会做 getIdentifier/网络调用，等于把主线程卡死（登录页白屏/ANR 风险）。
   *  文档写的是「每 1.5s 试一次」，实现却没延迟。改成 postDelayed 真异步轮询。 */
  public static void reloginPoll(final android.app.Activity a){
    if(a==null) return;
    sReloginLogged=false;   // 每次新进登录页都重新打一次诊断
    final android.os.Handler h=new android.os.Handler(android.os.Looper.getMainLooper());
    h.post(new Runnable(){
      int n=0;
      @Override public void run(){
        try{
          if(a.isFinishing()) return;
          reloginTick(a);
          n++;
        }catch(Throwable t){}
        if(n<20 && !a.isFinishing()) h.postDelayed(this, 1500);
      }
    });
  }
  // (暂 停/继 续 按 钮 与 隐 蔽 白 点 已 删: KSN 恒 开 ksnOn=true; app.js 的 __KSN_SET 仍 保 留 但 无 UI 触 发)
  /** 读 assets/app.js → base64 → 一段 自 解码 运行 的 启动 脚本 (UTF-8 安全); 重复 注入 用 __KSN_INJ 去 重 */
  private static String buildBoot(Context ctx){
    try{
      java.io.InputStream is=ctx.getAssets().open("app.js");
      byte[] buf=new byte[is.available()]; int read=0;
      while(read<buf.length){ int r=is.read(buf,read,buf.length-read); if(r<0)break; read+=r; }
      is.close();
      String b64=android.util.Base64.encodeToString(buf, android.util.Base64.NO_WRAP);
      // 配 置 也 随 boot 塞 进 页 面 (base64): 网 页 端 不 依 赖 桥 / 不 依 赖 file:// 跨 域 就 能 拿 到 端 点+key
      String cfgRaw=KsnConfig.load(ctx);
      String cfgB64=(cfgRaw!=null&&cfgRaw.length()>2)?android.util.Base64.encodeToString(cfgRaw.getBytes("UTF-8"),android.util.Base64.NO_WRAP):"";
      Log.i(TAG,"INJECT boot built appjs len="+buf.length+" b64="+b64.length()+" cfgB64="+cfgB64.length());
      return "window.__KSN_CFG_B64='"+cfgB64+"';(function(){if(window.__KSN_INJ)return 'dup';window.__KSN_INJ=1;var b='"+b64+"';b=b.replace(/=+$/,'');var bin=atob(b);var utf=decodeURIComponent(escape(bin));try{eval(utf);return 'ok len='+utf.length;}catch(e){return 'evalerr '+e;}})();";
    }catch(Throwable t){
      Log.i(TAG,"INJECT boot build err "+t);
      return "(function(){if(window.__KSN_INJ)return;window.__KSN_INJ=1;var s=document.createElement('script');s.src='file:///android_asset/app.js';(document.head||document.body).appendChild(s);})()";
    }
  }
  private static WebView find(View v){
    if(v instanceof WebView) return (WebView)v;
    if(v instanceof ViewGroup){ ViewGroup g=(ViewGroup)v; for(int i=0;i<g.getChildCount();i++){ WebView w=find(g.getChildAt(i)); if(w!=null)return w; } }
    return null;
  }
  // 池 全 部 webview (学 习通 池 化: 可 见 页 面 可 能 不 是 第 一 个) → 全 挂 桥
  private static java.util.List<WebView> findAll(View v){
    final java.util.List<WebView> out=new java.util.ArrayList<WebView>();
    findAll(v, out);
    return out;
  }
  private static void findAll(View v, java.util.List<WebView> out){
    if(v instanceof WebView){ out.add((WebView)v); }
    if(v instanceof ViewGroup){ ViewGroup g=(ViewGroup)v; for(int i=0;i<g.getChildCount();i++){ findAll(g.getChildAt(i), out); } }
  }
  // 单 个 webview 的 挂 桥/注 入/自 救 (3s 循 环 对 池 里 每 一 个 都 跑; 守 卫 去 重)
  private static void processWebView(WebView wv, Context ctx, String boot, int n){
    try{
      String u=wv.getUrl();
      if(u==null || !u.startsWith("http")) return;
      if(n==0) Log.i(TAG,"INJECT wv found url="+KsnLog.urlHostPath(u));
      try{ wv.getSettings().setJavaScriptEnabled(true); wv.getSettings().setAllowFileAccess(true);
        try{ wv.getSettings().setAllowFileAccessFromFileURLs(true); }catch(Throwable _){}
        try{ wv.getSettings().getClass().getMethod("setAllowUniversalFileAccess", boolean.class).invoke(wv.getSettings(), true); }catch(Throwable _){} }catch(Throwable t){}
      // 桥 名 必 须 唯 一: 学 习通 自 己 的 webview 也 注 册 "androidjsbridge" → 同 名 注 册 被 静 默 忽 略, 改 独 占 名 kaKsnBridge.
      //
      // ★ 关键：addJavascriptInterface 的注册会被**页面导航清掉**。
      //   学习通是 WebView 池 + 频繁换页，注册早了等于没注册。
      //   实测 PROBE 拿到 "bridge=undefined inj=1" —— 脚本都在跑，桥却不存在，
      //   导致所有 ksnDump / ksnNativeTap 调用全部失效（这也是一整天
      //   「日志为空、诊断静默」的真正原因）。
      //   所以不能只注一次：每 tick 都探一次，缺了就重注。
      try{
        final WebView wvFinal=wv;
        wv.evaluateJavascript("(function(){try{return (typeof window.kaKsnBridge);}catch(e){return 'err';}})()",
          new android.webkit.ValueCallback<String>(){
            public void onReceiveValue(String v){
              try{
                boolean missing = (v==null) || v.contains("undefined") || v.contains("err");
                if(missing){
                  try{
                    wvFinal.addJavascriptInterface(new KsnBridge(ctx), "kaKsnBridge");
                    sJsAttached.add(wvFinal);
                    Log.i(TAG,"JSI 桥缺失 → 重新注册 kaKsnBridge (n="+n+")");
                    // ★ 限频：这段在 processWebView 里，每 1.5s tick 对池里每个 WebView 都跑。
                    //   桥一直探不到（本文件 :388 注释描述的那个故障）时，
                    //   没有门就是 1.5s 一条 → 57600 行/天。用 10s 门，与 bridge.status 同口径。
                    if((System.currentTimeMillis() - sJsiAttachAt) >= JSI_ATTACH_GAP_MS){
                      sJsiAttachAt = System.currentTimeMillis();
                      logJsiAttach(u, n);
                    }
                  }catch(Throwable t){ Log.i(TAG,"JSI 重注册失败 "+t); }
                }
              }catch(Throwable t){}
            }
          });
      }catch(Throwable t){ if(n<5) Log.i(TAG,"JSI probe err "+t); }
      try{ attachWebMsg(wv, ctx); }catch(Throwable t){}      // 二 路 桥 (本 机 无 此 法 时 静 默 跳 过)
      try{ ensurePageBridge(wv); }catch(Throwable t){}         // 接 桥: 桥 在 就 不 刷 (不 转 圈); 桥 缺 才 原 地 刷 一 次
      // 后 台 挂 机 保 活: 每 tick 强 制 一 次 onResume, 学 习通 退 后 台 时 它 会 把 webview 置 paused (JS 挂 起 → 答 题/签 到 停),
      // 这 里 拉 回 resumed → webview JS 继 续 跑 (配 合 常 驻 服 务 保 进 程 + 唤 起 锁 保 CPU = 后 台 自 动 操 作 不 停)
      try{ wv.onResume(); }catch(Throwable t){}
      wv.evaluateJavascript(boot,new android.webkit.ValueCallback<String>(){ public void onReceiveValue(String v){ if(n<3) Log.i(TAG,"INJECT boot -> "+v+" "+KsnLog.urlHostPath(u)); }});
      // 每 tick 探一次页面内真实状态。
      // 之前只能靠页面自己调桥打日志，桥一哑就完全看不见；
      // 这里由**原生主动问**，不依赖页面是否愿意上报。
      //
      // ★ 限频：原来这里每 4 tick（≈6s）无条件 Log.i 一条 PROBE，一天挂在作业页就是几千行。
      //   现在探针照发（自愈判定要用它），但**落盘走 bridge.status 且 10s 内最多一条**；
      //   logcat 那条 Log.i 也一并降频（它同理会把 `adb logcat -s KSN` 刷满）。
      if(n%4==0){
        wv.evaluateJavascript(
          "(function(){try{return 'PROBE bridge='+(typeof window.kaKsnBridge)+' inj='+(window.__KSN_INJ||0)+' bridgeKind='+(window.__ksnBridgeKind||'-');}catch(e){return 'PROBE err '+e;}})()",
          new android.webkit.ValueCallback<String>(){ public void onReceiveValue(String v){
            logBridgeStatus(u, v);
          }});
      }
    }catch(Throwable t){ Log.i(TAG,"processWebView err "+t); }
  }

  // ================= bridge.* 埋点 =================
  //
  // bridge.status 的 10s 限频：设置页轮询是 1s 一次，PROBE 是 6s 一次，两个源都往这里打。
  // 用一个静态时间戳做**全进程级**硬限流 —— 无论多少 WebView、多少调用源，
  // 10s 窗口内只允许一条落地。不加这个门，光 PROBE 就能让日志文件一天涨几十 MB。
  private static volatile long sBridgeStatusAt = 0L;
  private static final long BRIDGE_STATUS_GAP_MS = 10000L;
  /** JSI 重注日志的 10s 门（同样被 1.5s 注入循环驱动，必须有门） */
  private static volatile long sJsiAttachAt = 0L;
  private static final long JSI_ATTACH_GAP_MS = 10000L;
  /** bridge.status 的状态快照：稳态（桥一直好着）不写文件，只在变化时留痕 */
  private static volatile String sBridgeSnap = "";

  private static void logJsiAttach(String url, int n){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("wv", KsnLog.urlHostPath(url==null?"":url));
      d.put("n", n);
      KsnLog.mod("bridge","bridge.jsi.attach",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /**
   * 从 PROBE 的返回串里抠出桥/注入状态。返回串是页面来的**不可信数据**，
   * 只做模式匹配，绝不原样入日志。
   *
   * <p>两级限频（缺一不可）：
   * <ol>
   *   <li>10s 时间门 —— 挡住 1.5s 注入循环驱动的 PROBE（每 4 tick 一次）。</li>
   *   <li><b>状态变化才记</b> —— 桥稳定接上后，{jsi,msg,page,inj,pool} 这些位会长时间完全不变。
   *       只靠 10s 门的话，光这一个事件就是 6 条/分 = <b>8640 行/天</b>（约 2.2MB），
   *       挂一天就把单文件 4MB 上限顶掉一半，而 99% 的行内容逐字相同。
   *       所以再比一次状态快照：没变就不写，只在「桥掉了 / 桥回来了 / 池子变了」时留痕。</li>
   * </ol>
   */
  private static void logBridgeStatus(String url, String probe){
    try{
      long now=System.currentTimeMillis();
      if(now - sBridgeStatusAt < BRIDGE_STATUS_GAP_MS) return;
      sBridgeStatusAt = now;
      String s = probe == null ? "" : probe;
      boolean jsi = s.indexOf("bridge=undefined")<0 && s.indexOf("PROBE err")<0;
      int pool = countHttpWebViews(curActivity);
      int msg = sMsgAttached.size();
      boolean inj = s.indexOf("inj=1")>=0;
      String page = sPageJsIVisible ? "bridge_on" : "bridge_off";
      // 状态快照（不含 host_path —— 换页本身不算桥状态变化）
      String snap = jsi + "|" + pool + "|" + msg + "|" + page + "|" + inj;
      boolean changed = !snap.equals(sBridgeSnap);
      sBridgeSnap = snap;
      // logcat 旁路照旧限到 10s（它不受「变化才记」约束：人盯 logcat 时希望看到心跳）
      if(s.length()>0) Log.i(TAG,"PROBE -> "+s);
      if(!changed) return;                 // 稳态：不写文件
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("jsi", jsi);
      d.put("pool", pool);
      d.put("http", s.indexOf("PROBE err")<0);
      d.put("msg", msg);
      d.put("page", page);
      d.put("inj", inj);
      d.put("host_path", KsnLog.urlHostPath(url==null?"":url));
      KsnLog.mod("bridge","bridge.status",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** bridge.reload：接桥时原地刷新。这是「页面在转圈/被反复刷新」的第一现场，必须留痕。 */
  private static void logBridgeReload(String url, String why){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("url", url==null?"":url);
      d.put("why", why==null?"":why);
      KsnLog.mod("bridge","bridge.reload",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** bridge.msg.no_method：本机 WebView 没有 addWebMessageListener。之前只记一次 I 就永久放弃，必须 W。 */
  private static void logMsgNoMethod(){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("sdk", android.os.Build.VERSION.SDK_INT);
      d.put("rom", android.os.Build.MANUFACTURER==null?"":android.os.Build.MANUFACTURER);
      KsnLog.mod("bridge","bridge.msg.no_method",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }

  /** bridge.msg.attach：二路桥（WebMessageListener）注册成功 / 失败。 */
  private static void logMsgAttach(int tryN, boolean ok, Throwable err){
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("try_n", tryN);
      d.put("ok", ok);
      if(err!=null) d.put("err", err.getClass().getSimpleName());
      KsnLog.mod("bridge","bridge.msg.attach",null,null,d);
    }catch(Throwable t){ /* ignore */ }
  }
  public static class KsnBridge{
    final Context mCtx;
    KsnBridge(Context c){ mCtx=c; }
    // mCtx 偶 为 null (某 webview 注 入 时 ctx 空) → 用 app 级 兜 底, 配 置/通 知/签 到 才 不 会 读 空
    private Context ctx(){ Context c=(mCtx!=null)?mCtx:KsnInject.appCtx; return c; }
    // 答 题: 120 同 步 版 — 直 接 等 AI 结 果 返 回 (本 机 只 有 JSI 一 路 桥, 同 步 才 稳; 异 步 回 调 会 断 自 动 翻 页)
    @JavascriptInterface
    public String ksnAnswer(String p){
      try{ return KsnAgnes.answer(ctx(), p==null?"":p); }catch(Throwable t){ return "ERR:"+t; }
    }
    // 视 觉 答 题: 题 目 文 本 + 图 片 base64 → 走 visionModel (未 开 视 觉 退 文 本), 同 步 返 回
    @JavascriptInterface
    public String ksnAnswerImage(String p, String imageBase64){
      try{ return KsnAgnes.answerImage(ctx(), p==null?"":p, imageBase64==null?"":imageBase64); }catch(Throwable t){ return "ERR:"+t; }
    }
    // 签到 触发 标志 (设置 页 「立即 签到」 置 1; app.js 跑 完 调 0 清 掉): 写 回 ksn_user.json
    @JavascriptInterface
    public void ksnSetSignNow(int v){
      try{
        String raw=KsnConfig.load(ctx());
        org.json.JSONObject o=(raw!=null&&raw.length()>2)?new org.json.JSONObject(raw):new org.json.JSONObject();
        o.put("signNow", v);
        KsnConfig.save(ctx(), o.toString());
        Log.i(TAG,"ksnSetSignNow "+v);
      }catch(Throwable t){}
    }
    // 人脸 签到: 取 已 存 人脸 照 (最 新 一 张) 的 base64 → 页面 自动 上 传. 没 存 返回 ""
    @JavascriptInterface
    public String ksnGetFace(){ try{ return com.ka.ksn.KsnFace.getDefaultB64(ctx()); }catch(Throwable t){ return ""; } }
    // 系统 通知/提醒 (挂 后台 也 收 到): 截止 时间/全部 做完/自动 或 手动 提交/签到 完成/AI 复查
    @JavascriptInterface
    public void ksnNotify(String title, String body){ try{ com.ka.ksn.KsnNotify.post(ctx(), title, body); }catch(Throwable t){} }
    // 手势 签到: 读/写 已 记住 的 手势 轨迹 (JSON 点 列 表) → ksn_user.json.gesture
    // 签到 码 后 台 获 取/缓 存/自 动 填: 页 面 (老 师 签 到 后 台) 捕 获 到 签 到 码 → 原 生 缓 存 → 学 生 签 到 页 自 动 填
    @JavascriptInterface
    public void ksnCacheSignCode(String code, String src){ try{ com.ka.ksn.KsnSign.cacheSignCode(ctx(), code, src); }catch(Throwable t){} }
    @JavascriptInterface
    public String ksnLoadSignCode(){ try{ return com.ka.ksn.KsnSign.loadSignCode(ctx()); }catch(Throwable t){ return ""; } }
    @JavascriptInterface
    public String ksnSignCodeInfo(){ try{ return com.ka.ksn.KsnSign.signCodeLine(ctx()); }catch(Throwable t){ return ""; } }
    // 双 桥 实 时 状 态 / 手 动 重 建 (设 置 页 「重 建 桥」 也 直 调 KsnInject.rebuildBridges; 这 里 给 页 面 内 自 救 用)
    @JavascriptInterface
    public String ksnBridgeStatus(){ try{ return KsnInject.bridgeStatus(); }catch(Throwable t){ return "ERR:"+t; } }
    @JavascriptInterface
    public String ksnRebuildBridge(){ try{ return KsnInject.rebuildBridges(); }catch(Throwable t){ return "ERR:"+t; } }
    /**
     * app.js 的结构化上报入口（JSI 这一路）。
     *
     * 与 WebMessage 分发表里的 case "log" 是同一件事的两条通道：
     * 本机往往只有 JSI 一路桥可用（二路要 API26+ 且 ROM 保留 addWebMessageListener），
     * 所以两路都必须是**幂等、必回、不回显入参**的实现。
     * 返回 "OK" / "ERR:parse" / "ERR:empty"，JS 侧据此决定要不要退 console。
     */
    @JavascriptInterface
    public String ksnLog(String json){ try{ return KsnLog.jsBridge(json); }catch(Throwable t){ return "ERR"; } }
    @JavascriptInterface
    public String ksnGetGesture(){
      try{ String raw=KsnConfig.load(ctx()); if(raw==null||raw.length()<3) return "";
        org.json.JSONObject o=new org.json.JSONObject(raw); return o.optString("gesture",""); }catch(Throwable t){ return ""; }
    }
    @JavascriptInterface
    public void ksnSaveGesture(String json){
      try{ String raw=KsnConfig.load(ctx()); org.json.JSONObject o=(raw!=null&&raw.length()>2)?new org.json.JSONObject(raw):new org.json.JSONObject();
        o.put("gesture", json==null?"":json); KsnConfig.save(ctx(), o.toString()); Log.i(TAG,"ksnSaveGesture len="+(json==null?0:json.length())); }catch(Throwable t){}
    }
    @JavascriptInterface
    public String ksnCopy(String p){
      try{
        android.content.ClipData cd=android.content.ClipData.newPlainText("ksn",p);
        android.content.ClipboardManager cm=(android.content.ClipboardManager)ctx().getSystemService(Context.CLIPBOARD_SERVICE);
        if(cm!=null){ cm.setPrimaryClip(cd); return "OK"; }
      }catch(Throwable t){}
      return "ERR";
    }
    // 爬取到后端: app.js 把 题目+答案 JSON 发过来 → 追加写 应用私有目录 ksn_dump.jsonl, 同时 logcat 出 KSN/DUMP
    //
    // ★ 这是 §5.4 的泄漏点之一：原来无条件 `Log.i(TAG,"DUMP "+json)`，
    //   把**整页题目+答案 JSON** 明文写进 logcat，任何能跑 `adb logcat` 的人都能抓到。
    //   现在：
    //     1) 默认关（Cfg.logRawDump=false 时直接 return，连 logcat 都不打）；
    //     2) 打开时也只写**长度**，不写原文；
    //     3) 结构化记录走 KsnLog 的 web.dump 事件，data 里只有长度，原文进不了日志文件。
    //   为什么仍保留文件落盘：这是用户自己排障用的原始通道，ksnDumpTail 桥指令还在读它。
    //
    // ★ 限频（重要）：app.js 有两处在**高频路径**上调这个桥 ——
    //     app.js:2242 是心跳（默认 5s 一条）、app.js:959 是 ksnDiag。
    //   如果 ksnDump 每次都记一条 web.dump，光是挂机心跳就能一天写一万七千行。
    //   所以这里按「条数 + 时间」双门限流：60s 窗口内最多 1 条。落盘不受影响。
    private static volatile long sDumpLogAt = 0L;
    private static final long DUMP_LOG_GAP_MS = 60000L;
    @JavascriptInterface
    public void ksnDump(String json){
      try{
        Context cc=ctx();
        boolean raw=false;
        try{ com.ka.ksn.KsnAgnes.Cfg c=com.ka.ksn.KsnAgnes.load(cc); raw = c!=null && c.logRawDump; }catch(Throwable t){}
        int len = json==null ? 0 : json.length();
        long now=System.currentTimeMillis();
        boolean logThis = (now - sDumpLogAt) >= DUMP_LOG_GAP_MS;
        if(logThis){
          sDumpLogAt = now;
          try{
            org.json.JSONObject d=new org.json.JSONObject();
            d.put("len", len);
            // ★ 键名不能叫 "raw"：KsnLog 的 K_CONTENT 会把 raw 整键丢弃（连同占位符都没有），
            //   于是「dump 关着所以没落盘」和「开着但也只有长度」在日志里就分不出来。
            d.put("raw_on", raw);
            KsnLog.mod("web","web.dump",null,null,d);
          }catch(Throwable t){}
        }
        if(!raw) return;                       // 默认关：不落盘、不打 logcat
        if(cc==null) return;
        if(logThis) Log.i(TAG,"DUMP len="+len);   // logcat 也只留长度且限频（心跳会调这个桥）
        File f=new File(cc.getFilesDir(),"ksn_dump.jsonl");
        BufferedWriter w=new BufferedWriter(new FileWriter(f,true));
        w.write(json.replace("\n"," ")); w.newLine(); w.flush(); w.close();
      }catch(Throwable t){ Log.e(TAG,"dump fail "+t); }
    }
    // 用户配置 (KSN 面板 保存的 ksn_user.json): 引擎 优先读它 填 API/模型/参数
    @JavascriptInterface
    public String ksnLoadConfig(){ try{ return KsnConfig.load(ctx()); }catch(Throwable t){ return ""; } }
    @JavascriptInterface
    public void ksnSaveConfig(String json){ try{ KsnConfig.save(ctx(), json); }catch(Throwable t){} }
    @JavascriptInterface
    public String ksnDumpTail(String n){ try{ Context cc=ctx(); return cc==null?"":KsnConfig.dumpTail(cc, Integer.parseInt(n==null?"5":n)); }catch(Throwable t){ return ""; } }
    // 当 前 webview 截 图 (View.draw → PNG base64): 公 式/图 片 题 文 本 读 不 出 → 走 视 觉 兜 底
    @JavascriptInterface
    public String ksnShot(){ try{ return KsnInject.shotB64(curActivity!=null?curActivity:KsnInject.appCtx); }catch(Throwable t){ return ""; } }

    // ===== 原生点击注入 =====
    /**
     * 在**原生层**给 WebView 内容区的某个点注入一次真实触摸。
     *
     * 为什么必须走原生：
     *   页面里的选项绑的是 touchend，而且用的是「可信事件」判断
     *   （event.isTrusted）。JS 里 dispatchEvent 造出来的合成事件
     *   isTrusted 恒为 false，页面直接忽略 —— 实测：
     *       afterTap C checked=false
     *   即点完回读还是没选中。只有从系统侧注入 MotionEvent 才被当成真手指。
     *
     * 参数用**页面坐标**（clientX/clientY），这里换算成屏幕坐标。
     * 换算方式：遍历 Activity 里的 WebView，取其屏幕位置 + 页面滚动量。
     *
     * @return "ok" 或 "ERR:..."；调用方应回读选中态自己确认
     */
    @JavascriptInterface
    public String ksnNativeTap(final float px, final float py){
      return ksnNativeTapQueued(px, py, 0);
    }

    /**
     * 带排队的原生点击。
     *
     * 为什么要排队而不是立刻发：
     *   多选题要连点 A/B/D。如果三次几乎同时发出（哪怕时间戳递增 40ms），
     *   页面自己的点击节流、或者 WebView 的手势识别会把中间那次当成抖动丢掉
     *   —— 实测「答案 ABD，只选中了 AB」。
     *   这里改成**真正的串行**：每次点击排到 1 秒之后，保证每一次都是
     *   独立、完整、不重叠的手势。
     *
     * @param delayMs 相对「上一个排队点击」的额外延迟；0 表示用默认间隔
     */
    @JavascriptInterface
    public String ksnNativeTapQueued(final float px, final float py, final int delayMs){
      try{
        final android.app.Activity act = (curActivity!=null)? curActivity
            : (KsnInject.appCtx instanceof android.app.Activity ? (android.app.Activity)KsnInject.appCtx : null);
        if(act==null) return "ERR:no-activity";
        final int gap = delayMs>0 ? delayMs : TAP_GAP_MS;
        // 串行队列：下一次点击的时间 = 上一次 + gap
        synchronized(sTapLock){
          long now=android.os.SystemClock.uptimeMillis();
          if(sTapNextAt < now) sTapNextAt = now;
          sTapNextAt += gap;
          final long when = sTapNextAt;
          sTapSeq++;
          final int seq=sTapSeq;
          final Handler h=new Handler(android.os.Looper.getMainLooper());
          h.postDelayed(new Runnable(){ public void run(){
            doNativeTap(act, px, py, seq);
          }}, Math.max(0, when-now));
        }
        return "ok";
      }catch(Throwable t){ return "ERR:"+t; }
    }

    /**
     * 延迟点击：JS 只登记一个 token，真正执行时**再向页面要一次坐标**。
     *
     * 为什么必须这样：JS 提交那一刻算的 getBoundingClientRect，
     * 到原生队列真正执行（1 秒后）时可能已经不准 —— 页面重排、
     * 图片加载完、选项展开都会让位置移动。
     * 实测「多选题乱选」就是这个：点 A 对、点 C 落到 B 上，偏移正好一个行高。
     */
    @JavascriptInterface
    public String ksnNativeTapDeferred(final String token){
      try{
        final android.app.Activity act = (curActivity!=null)? curActivity
            : (KsnInject.appCtx instanceof android.app.Activity ? (android.app.Activity)KsnInject.appCtx : null);
        if(act==null) return "ERR:no-activity";
        synchronized(sTapLock){
          long now=android.os.SystemClock.uptimeMillis();
          if(sTapNextAt < now) sTapNextAt = now;
          sTapNextAt += TAP_GAP_MS;
          final long when = sTapNextAt;
          sTapSeq++;
          final int seq=sTapSeq;
          final Handler h=new Handler(android.os.Looper.getMainLooper());
          h.postDelayed(new Runnable(){ public void run(){
            requestPointThenTap(act, token, seq);
          }}, Math.max(0, when-now));
        }
        return "ok";
      }catch(Throwable t){ return "ERR:"+t; }
    }

    /** 到点执行时先问页面「这个 token 现在在屏幕哪」，拿到再注入。 */
    private static void requestPointThenTap(final android.app.Activity act, final String token, final int seq){
      try{
        java.util.List<WebView> wvs=new java.util.ArrayList<WebView>();
        findAll(act.getWindow().getDecorView(), wvs);
        if(wvs.isEmpty()){ Log.i(TAG,"deferTap seq="+seq+" 无 WebView"); return; }
        final WebView wv=wvs.get(0);
        String js="(function(){try{return (window.__ksnTapPoint&&window.__ksnTapPoint('"+token+"'))||'';}catch(e){return '';}})()";
        wv.evaluateJavascript(js, new android.webkit.ValueCallback<String>(){
          public void onReceiveValue(String v){
            try{
              // evaluateJavascript 返回的是 JSON 字符串，形如 "{\"x\":1,\"y\":2}"
              String raw=v==null?"":v.trim();
              if(raw.startsWith("\"") && raw.endsWith("\"") && raw.length()>2){
                raw=raw.substring(1, raw.length()-1).replace("\\\"","\"");
              }
              if(raw.length()<5 || "null".equals(raw)){
                Log.i(TAG,"deferTap seq="+seq+" token="+token+" 坐标失效, 放弃");
                return;
              }
              org.json.JSONObject o=new org.json.JSONObject(raw);
              float x=(float)o.optDouble("x",-1), y=(float)o.optDouble("y",-1);
              if(x<0||y<0){ Log.i(TAG,"deferTap seq="+seq+" 坐标非法"); return; }
              Log.i(TAG,"deferTap seq="+seq+" token="+token+" 实时坐标=("+x+","+y+")");
              doNativeTap(act, x, y, seq);
              try{ wv.evaluateJavascript("try{window.__ksnTapDone&&window.__ksnTapDone('"+token+"')}catch(e){}", null); }catch(Throwable t2){}
            }catch(Throwable t){ Log.i(TAG,"deferTap seq="+seq+" err "+t); }
          }
        });
      }catch(Throwable t){ Log.i(TAG,"deferTap err "+t); }
    }

    private static final Object sTapLock=new Object();
    private static long sTapNextAt=0;
    private static int sTapSeq=0;
    /** 两次点击之间的最小间隔。1 秒足够慢，不会被任何节流吃掉。 */
    private static final int TAP_GAP_MS = 1000;

    /** 真正把 MotionEvent 注入 WebView。必须在主线程调用。 */
    private static void doNativeTap(android.app.Activity act, float px, float py, int seq){
      try{
        java.util.List<WebView> wvs=new java.util.ArrayList<WebView>();
        findAll(act.getWindow().getDecorView(), wvs);
        if(wvs.isEmpty()){ Log.i(TAG,"nativeTap seq="+seq+" 无 WebView"); return; }
        WebView wv=wvs.get(0);
        int[] loc=new int[2]; wv.getLocationOnScreen(loc);
        float scale=wv.getScale();

        // 坐标换算：**只做 缩放 + WebView 屏幕位置，不减 scroll**。
        //
        // 为什么不能减 scrollY：
        //   el.getBoundingClientRect() 返回的已经是「相对 WebView 可视区」的
        //   CSS 坐标（页面滚动已被浏览器扣掉），把它再减一次 wv.getScrollY()
        //   会双重扣减。
        //   实测后果非常明显：
        //     实时坐标=(180.57, 457.89) → 换算后 (632.00, -5309.89)
        //   y 变成负数，触摸落到屏幕外 —— 于是「点 A 对了、点 C 落到 B 上」。
        float sx = loc[0] + px * scale;
        float sy = loc[1] + py * scale;

        long t0=android.os.SystemClock.uptimeMillis();
        android.view.MotionEvent down=android.view.MotionEvent.obtain(
            t0,t0,android.view.MotionEvent.ACTION_DOWN, sx, sy, 0);
        // 补 ACTION_MOVE：有些 WebView 实现要有 move 才算一次完整手势
        android.view.MotionEvent move=android.view.MotionEvent.obtain(
            t0,t0+30,android.view.MotionEvent.ACTION_MOVE, sx, sy, 0);
        android.view.MotionEvent up=android.view.MotionEvent.obtain(
            t0,t0+90,android.view.MotionEvent.ACTION_UP, sx, sy, 0);
        down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        move.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
        wv.dispatchTouchEvent(down);
        wv.dispatchTouchEvent(move);
        wv.dispatchTouchEvent(up);
        down.recycle(); move.recycle(); up.recycle();
        Log.i(TAG,"nativeTap seq="+seq+" ("+px+","+py+") → ("+sx+","+sy+")");
      }catch(Throwable t){ Log.i(TAG,"nativeTap seq="+seq+" err "+t); }
    }

    // 后 退 一 层: 交 卷 完 成 自 动 退 出 作 业 webview → 回 学 习通 列 表/上 一 页
    @JavascriptInterface
    public void ksnBack(){ try{ KsnInject.backTop(); }catch(Throwable t){} }
    // ===== KSN 更 新 (关 于 页 面 板): 页 面 下 载 → 分 片 交 原 生 落 盘 → 校 验 → 一 键 安 装 =====
    @JavascriptInterface
    public void ksnUpdBegin(String tag, long total){ try{ KsnUpdater.updBegin(ctx(), tag, total); }catch(Throwable t){} }
    @JavascriptInterface
    public long ksnUpdChunk(String b64){ try{ return KsnUpdater.updChunk(ctx(), b64); }catch(Throwable t){ return -1; } }
    @JavascriptInterface
    public String ksnUpdFinish(){ try{ android.app.Activity a=KsnInject.curActivity!=null?KsnInject.curActivity:(android.app.Activity)ctx(); return KsnUpdater.updFinish(a); }catch(Throwable t){ return "err:"+t; } }
    @JavascriptInterface
    public String ksnUpdLatest(){ try{ return KsnUpdater.updLatestInfo(ctx()); }catch(Throwable t){ return ""; } }
    @JavascriptInterface
    public void ksnUpdProgress(String info){ try{ KsnNotify.post(ctx(), "KSN 更新", info); }catch(Throwable t){} }
  }
  /** webview 截 图 → PNG base64 (UI 线 程 draw, 等 6s 封 顶). 空 串 = 截 不 到 */
  public static String shotB64(Context c){
    final android.app.Activity a=curActivity!=null?curActivity:(c instanceof android.app.Activity?(android.app.Activity)c:null);
    if(a==null||a.isFinishing()) return "";
    final WebView wv=find(a.getWindow().getDecorView()); if(wv==null) return "";
    final String[] out=new String[1]; final java.util.concurrent.CountDownLatch l=new java.util.concurrent.CountDownLatch(1);
    new Handler(Looper.getMainLooper()).post(new Runnable(){ @Override public void run(){
      try{
        int w=Math.max(wv.getWidth(),320), h=Math.max(wv.getHeight(),480);
        android.graphics.Bitmap b=android.graphics.Bitmap.createBitmap(w,h,android.graphics.Bitmap.Config.ARGB_8888);
        wv.draw(new android.graphics.Canvas(b));
        java.io.ByteArrayOutputStream bos=new java.io.ByteArrayOutputStream();
        b.compress(android.graphics.Bitmap.CompressFormat.PNG,80,bos);
        out[0]=android.util.Base64.encodeToString(bos.toByteArray(),android.util.Base64.NO_WRAP);
      }catch(Throwable t){ out[0]=""; }
      l.countDown();
    }});
    try{ l.await(6,java.util.concurrent.TimeUnit.SECONDS); }catch(Throwable t){}
    Log.i(TAG,"ksnShot b64 len="+(out[0]==null?0:out[0].length()));
    return out[0]==null?"":out[0];
  }
  /** 当 前 顶 部 活 动 后 退 一 层 (onBackPressed; API33+ 弃 用 但 宿主 targetSdk 30 仍 生 效) */
  public static void backTop(){
    final android.app.Activity a=curActivity; if(a==null||a.isFinishing()) return;
    new Handler(Looper.getMainLooper()).post(new Runnable(){ @Override public void run(){
      try{ a.onBackPressed(); Log.i(TAG,"ksnBack: onBackPressed → 退回学习通上一页"); }
      catch(Throwable t){ try{ a.finish(); Log.i(TAG,"ksnBack: finish 兜底 "+t); }catch(Throwable _){} }
    }});
  }
  // ===== 二 路 桥: WebMessageListener (API26+, 页 面 加 载 后 也 能 注 册; JSI 时 序 失 效 时 的 兜 底).
  //      stub android.jar 缺 这 套 类 → 全 走 反 射 + 动 态 Proxy 实 现 WebMessageListener =====
  private static final java.util.Set<WebView> sMsgAttached=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<WebView,Boolean>());
  private static final java.util.Set<WebView> sJsAttached=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<WebView,Boolean>());
  private static final java.util.Set<WebView> sMsgNoMethod=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<WebView,Boolean>());
  // 三 路 自 救 (120 语 义 + JSON 修 正 + 限 频 重 试): 每 tick 探 桥。
  //   桥 在 → 标 sBridgeOk, 永 不 再 刷 (这 就 是 不 转 圈 的 关 键: 接 上 后 不 添 加 任 何 额 外 重 载);
  //   桥 缺 + 页 面 已 加 载 → 原 地 刷 一 次 接 上, 重 试 到 接 上 为 止 (3s 限 频 防 重 载 风 暴) → 保 证 答 得 上、不 会 断。
  // 120 老 版 「重 试 到 接 上」 保 了 能 答 题; 以 前 坏 在 JSON 探 错 (桥 在 也 判 没 有 → 连 刷 3 次 = 转 3 圈)。
  // 这 里 只 把 JSON 探 对 + 加 限 频, 语 义 还 是 120 的: 接 上 就 停, 没 接 上 才 重 试。
  private static final java.util.Set<WebView> sBridgeOk=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<WebView,Boolean>());
  private static final java.util.Map<WebView,Long> sBridgeReloadAt=java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<WebView,Long>());
  private static volatile boolean sPageJsIVisible=false;
  static void ensurePageBridge(final WebView wv){
    final String u=wv.getUrl()==null?"":wv.getUrl();
    // 只对「学习通 + 本地复现页」接桥。
    //
    // 原来这里只认 contains("chaoxing")，于是本地仿真页（127.0.0.1 / 局域网 IP）
    // 整条接桥逻辑被直接跳过 —— 表现就是 PROBE 一直 bridge=undefined，
    // 而脚本 inj=1 明明在跑，所有 ksnDump / ksnNativeTap 全部调不到。
    // 一整天「日志为空、诊断静默」的根就在这一行。
    boolean okHost = u.contains("chaoxing")
        || u.contains("127.0.0.1") || u.contains("localhost")
        || u.contains("10.0.2.2") || u.contains("192.168.") || u.contains("10.");
    if(!okHost) return;
    if(sBridgeOk.contains(wv)) return;          // 桥 已 稳 定 接 上 → 一 点 都 不 碰 (不 转 圈)
    // 数 字 探 测: 桥 可 见 =2, 页 面 已 加 载 =1, 返 回 0-3. 纯 数 字 回 调 不 带 JSON 引 号,
    // 避 开 「JSON.stringify 回 调 值 带 引 号 → new JSONArray 解 析 失 败 → 永 远 判 不 出 桥 不 在 → 不 刷 新 → 答 不 了」 的 坑。
    wv.evaluateJavascript("(function(){var s=0;var b=window.kaKsnBridge;if(b&&(typeof b==='object'||typeof b==='function'))s|=2;if(document.readyState==='complete'||document.readyState==='interactive')s|=1;return s;})()", new android.webkit.ValueCallback<String>(){
      @Override public void onReceiveValue(String v){
        if(sBridgeOk.contains(wv)) return;
        int s=0; try{ s=Integer.parseInt(v==null?"0":v.trim()); }catch(Throwable t){ return; }
        boolean vis=(s&2)!=0, loaded=(s&1)!=0;
        sPageJsIVisible=vis;
        if(vis){ sBridgeOk.add(wv); sBridgeReloadAt.remove(wv); return; }   // 桥 在 → 标 记 已 接, 停 止 刷 新 (不 转 圈)
        if(!loaded) return;                     // 还 在 加 载 → 下 个 tick 再 看
        long now=System.currentTimeMillis();
        Long last=sBridgeReloadAt.get(wv);
        if(last==null || now-last>=3000){        // 3s 限 频: 桥 缺 且 页 面 已 加 载 → 刷 新 重 连, 重 试 到 接 上 为 止
          sBridgeReloadAt.put(wv,now);
          Log.i(TAG,"接桥: 桥缺 → 原地刷新接上 (3s 限频) "+u.substring(0,Math.min(60,u.length())));
          logBridgeReload(u, "bridge_missing");
          try{ wv.reload(); }catch(Throwable t2){ try{ wv.loadUrl(u); }catch(Throwable _){} }
        }
      }});
  }
  // 设 置 页 「重 建 双 桥」 手 动 触 发: 清 掉 已 接 标 记, 允 许 重 新 走 接 桥 流 程
  static void allowReReload(WebView wv){ sBridgeOk.remove(wv); sBridgeReloadAt.remove(wv); }
  // 桥 状 态 实 时 行 (设 置 页 轮 询 显 示): 全 池 统 计 (学 习通 webview 池 化, 不 能 只 看 第 一 个)
  public static String bridgeStatus(){
    int total=0,http=0,jsi=0;
    android.app.Activity a=curActivity;
    if(a!=null){
      try{ View d=a.getWindow().getDecorView();
        for(WebView wv:findAll(d)){ total++; String u=wv.getUrl()==null?"":wv.getUrl();
          if(u.startsWith("http"))http++; if(sJsAttached.contains(wv))jsi++; } }catch(Throwable t){}
    }
    return "池 "+total+" http "+http+" jsi "+jsi+" msg "+sMsgAttached.size()+" pg="+(sPageJsIVisible?"桥在":"桥断");
  }
  private static WebView curWebView(){
    android.app.Activity a=curActivity; if(a==null) return null;
    try{ View d=a.getWindow().getDecorView(); return find(d); }catch(Throwable t){ return null; }
  }
  // 手 动/自 动 重 建 双 桥 (设 置 页 「重 建 桥」 按 钮, 以 及 3s 循 环 失 败 后 自 救):
  //   强 重 注 JSI + 清 掉 msg 守 卫 重 注 WebMessageListener + 页 面 内 调 __ksnBridgeRebind 重 绑 JS BRIDGE
  public static String rebuildBridges(){
    android.app.Activity a=curActivity; if(a==null) return "无活动 Activity";
    View d;
    try{ d=a.getWindow().getDecorView(); }catch(Throwable t){ return "读不到视图树"; }
    java.util.List<WebView> wvs=findAll(d);
    int j=0,m=0,http=0;
    Context cx=appCtx!=null?appCtx:a;
    for(WebView wv:wvs){
      String u=wv.getUrl()==null?"":wv.getUrl(); if(!u.startsWith("http")) continue;
      http++;
      try{ sJsAttached.remove(wv); wv.addJavascriptInterface(new KsnBridge(cx),"kaKsnBridge"); sJsAttached.add(wv); j++; }catch(Throwable t){}
      sMsgAttached.remove(wv); sMsgNoMethod.remove(wv);
      try{ attachWebMsgTry(wv, cx, 0); if(sMsgAttached.contains(wv)) m++; }catch(Throwable t){}
      try{ wv.evaluateJavascript("try{window.__ksnBridgeRebind&&window.__ksnBridgeRebind();}catch(e){}", null); }catch(Throwable t){}
      allowReReload(wv); try{ ensurePageBridge(wv); }catch(Throwable t){}   // 手 动 重 建: 允 许 再 走 一 次 接 桥 刷 新
    }
    try{
      org.json.JSONObject bd=new org.json.JSONObject();
      bd.put("jsi", j>0 ? "ok" : "fail");
      bd.put("msg", m>0 ? "ok" : "none");
      bd.put("pg", sPageJsIVisible ? "on" : "off");
      bd.put("n", wvs.size());
      KsnLog.mod("bridge","bridge.rebuild",null,null,bd);
    }catch(Throwable t){}
    return "重建 (全池 "+wvs.size()+" 个 webview, http "+http+"): jsi="+(j>0?"ok":"fail")+" msg="+(m>0?"ok":"(此机无二路, 靠 JSI)")
        +" pg="+(sPageJsIVisible?"桥在":"将自动刷新接桥");
  }
  // 注 册 失 败 不 是 终 局: 3s 循 环 每 tick 会 再 调 attachWebMsg (未 附 上 才 试) + 这 里 另 排 postDelayed 重 试 → 永 不 挂
  private static void attachWebMsg(WebView wv, final Context ctx){
    if(sMsgAttached.contains(wv)||sMsgNoMethod.contains(wv)) return;
    attachWebMsgTry(wv, ctx, 0);
  }
  private static void attachWebMsgTry(final WebView wv, final Context ctx, final int n){
    try{
      if(android.os.Build.VERSION.SDK_INT<26) return;
      // 不 用 Class.forName 猜 接 口 名 (VIVO ROM 上 偶 发 CNFE 直 接 挂 死 二 路 桥) →
      // 从 WebView.addWebMessageListener 的 方 法 签 名 上 读 它 真 实 期 望 的 WebMessageListener Class (100% 可 用)
      java.lang.reflect.Method addM=null; Class<?> wlIface=null;
      for(java.lang.reflect.Method m:wv.getClass().getMethods()){
        if("addWebMessageListener".equals(m.getName()) && m.getParameterTypes().length==4){ addM=m; wlIface=m.getParameterTypes()[3]; break; }
      }
      if(addM==null){ sMsgNoMethod.add(wv); if(n==0) Log.i(TAG,"attachWebMsg: 无 addWebMessageListener (此机二路桥不可用) → 靠 JSI+三路自救"); if(n==0) logMsgNoMethod(); return; }
      Class<?> cbIface=null;
      for(java.lang.reflect.Method m:wlIface.getMethods()){
        if("onMessage".equals(m.getName()) && m.getParameterTypes().length==3){ cbIface=m.getParameterTypes()[2]; break; }
      }
      ClassLoader cl=wlIface.getClassLoader();
      if(cl==null) cl=KsnInject.class.getClassLoader();
      final Class<?> cbIfaceF=cbIface;
      Object proxy=java.lang.reflect.Proxy.newProxyInstance(cl, new Class[]{wlIface},
        new java.lang.reflect.InvocationHandler(){
          @Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] args){
            if("onMessage".equals(m.getName())){
              String data=(args!=null&&args.length>1&&args[1]instanceof String)?(String)args[1]:"";
              final Object cb=(args!=null&&args.length>2)?args[2]:null;
              Thread th=new Thread(new Runnable(){ @Override public void run(){
                String c="",a="",b="";
                try{ JSONObject m2=new JSONObject(data==null?"{}":data); c=m2.optString("c",""); a=m2.optString("a",""); b=m2.optString("b",""); }catch(Throwable t){}
                String ret="";
                switch(c){
                  case "ans":    ret=KsnAgnes.answer(ctx, a); break;
                  case "ansimg": ret=KsnAgnes.answerImage(ctx, a, b); break;
                  case "shot":   ret=KsnInject.shotB64(ctx); break;
                  case "cfg":    ret=KsnConfig.load(ctx); break;
                  case "savecfg": KsnConfig.save(ctx, a); ret="ok"; break;
                  case "back":   KsnInject.backTop(); ret="ok"; break;
                  case "face":   ret=com.ka.ksn.KsnFace.getDefaultB64(ctx); break;
                  case "dump":   new KsnBridge(ctx).ksnDump(a); ret="ok"; break;
                  case "notify": KsnNotify.post(ctx, a, b); ret="ok"; break;
                  case "updbegin": KsnUpdater.updBegin(ctx, a, b==null?0:Long.parseLong(b)); ret="ok"; break;
                  case "updchunk": { long w=KsnUpdater.updChunk(ctx, a); ret=String.valueOf(w); break; }
                  case "updfinish": { android.app.Activity fa=KsnInject.curActivity!=null?KsnInject.curActivity:null; ret=KsnUpdater.updFinish(fa!=null?fa:(android.app.Activity)ctx); break; }
                  case "updlatest": ret=KsnUpdater.updLatestInfo(ctx); break;
                  case "bridge": ret=KsnInject.bridgeStatus(); break;
                  case "rebuild": ret=KsnInject.rebuildBridges(); break;
                  // app.js 的结构化上报入口（web.gate / web.answer.round 等）。
                  // 入参是不可信 JSON，KsnLog.jsBridge 内部已做「解析失败静默丢弃 + 键级脱敏」，
                  // 这里绝不让它把异常回抛到 JS 层（否则答题引擎会停摆）。
                  case "log":    ret=KsnLog.jsBridge(a); break;
                  default: ret=""; break;
                }
                try{
                  JSONObject o=new JSONObject(); o.put("c",c); o.put("r",ret==null?"":ret);
                  String js=o.toString();
                  if(cb!=null && cbIfaceF!=null){
                    try{ cbIfaceF.getMethod("reply", String.class).invoke(cb, js); }
                    catch(Throwable t){ Log.i(TAG,"wml reply err "+t); }
                  }
                }catch(Throwable t){ Log.i(TAG,"msg reply err "+t); }
              }});
              th.start();
              return null;
            }
            if("hashCode".equals(m.getName())) return System.identityHashCode(p);
            if("equals".equals(m.getName())) return p==(args!=null?args[0]:null);
            if("toString".equals(m.getName())) return "KsnWML";
            return null;
          }});
      addM.invoke(wv, "ksnmsg", null, false, proxy);
      sMsgAttached.add(wv);
      Log.i(TAG,"ksnmsg 二路桥 "+(n>0?("第 "+(n+1)+" 次重建成功"):"注册成功 (签名探测 · "+wlIface.getName()+")"));
      logMsgAttach(n+1, true, null);
    }catch(Throwable t){
      Log.i(TAG,"attachWebMsg try#"+(n+1)+" err "+t);
      logMsgAttach(n+1, false, t);
      // 挂 了 不 放 过: 2s 后 自 动 再 试 (最 多 5 次); 3s 循 环 每 tick 也 会 补 试 → 桥 掉 了 自 己 长 回 来
      if(n<4){
        final int nn=n+1;
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable(){
          @Override public void run(){ if(!sMsgAttached.contains(wv)) attachWebMsgTry(wv, ctx, nn); } }, 2000);
      }
    }
  }
}
