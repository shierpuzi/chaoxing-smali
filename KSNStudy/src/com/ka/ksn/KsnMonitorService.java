package com.ka.ksn;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.util.Log;

/** KSN 常驻 监测 服务 (学 微信: 挂 后台 也 在, 系统 级 提醒).
 *  前 台 服务 常驻 → 定期 提醒 (签到 窗口/截止/全部 做完/自动 或 手动 提交). 学 习 通 退 后台 也 收 到.
 *  实际 签到/答题 在 页面 (app.js) 里 跑; 这 服务 只 负责 常驻 + 系统 级 通知 兜 底. */
public class KsnMonitorService extends Service {
  public static final String TAG="KSN-MON";
  private static final String CH="ksn_resident";
  private static final int FGID=8200;
  public static final String ACT_KEEPALIVE="com.ka.ksn.KEEPALIVE";
  private PowerManager.WakeLock wakeLock=null;
  private Thread signLoopThread=null; private volatile boolean signLooping=false;
  private volatile long lastSignWarnAt=0;   // 签 到 失 败/待 处 理 提 醒 限 频 (防 每 60s 刷 屏)

  // ===== ANR 修 复 说 明 =====
  // 老 写 法: onCreate 里 先 createNotificationChannel → fgNotification() → startForeground().
  //   fgNotification() 会 调 KsnAgnes.load() 读 SharedPreferences, 还 要 先 加 载 KsnAgnes 这 个 类.
  //   在 慢 机 / 冷 启 动 首 次 打 开 时, 这 段 磁 盘 IO + 类 初 始 化 就 把 服 务 启 动 的
  //   5s (ANR) / 10s (RemoteServiceException) 窗 口 耗 光, 于是:
  //     Timeout executing service: .../com.chaoxing.monitor.service.MonitorService
  //     android.app.RemoteServiceException: Context.startForegroundService() did not then call Service.startForeground()
  //   系 统 直 接 杀 整 个 app.
  // 新 写 法: onCreate **第 一 行** 就 startForeground(), 而 且 用 的是 只 由 常 量 拼 出 的
  //   通 知 (zero IO / zero 其 它 类 依 赖), 5s/10s 窗 口 内 绝 对 来 得 及.
  //   配 置 相 关 的 好 看 通 知 之 后 再 刷 新 一 次 (startForeground 可 重 复 调 用, 幂 等).

  public void onCreate(){
    super.onCreate();
    // 1) 先 建 通 道 (只 是 系 统 调 用, 不 碰 磁 盘), 失败 也 不 影 响 前 台 化
    try{ ensureChannel(); }catch(Throwable t){ Log.i(TAG,"channel err "+t); }
    // 2) 立 刻 前 台 化 —— 保 证 在 任 何 重 活 之 前 完 成, 窗 口 不 可 能 错 过
    goForeground(basicNotification());
    Log.i(TAG,"foreground posted (early)");

    // 3) 之 后 才 干 别 的, 每 件 独 立 try/catch, 任 何 一 件 失 败 都 不 能 拖 垮 服 务
    try{ scheduleKeepalive(); }catch(Throwable t){ Log.i(TAG,"keepalive err "+t); }
    try{ acquireWakeLockIfNeeded(); }catch(Throwable t){ Log.i(TAG,"wlock err "+t); }
    try{ startSignLoop(); }catch(Throwable t){ Log.i(TAG,"signloop err "+t); }

    // 4) 前 台 已 稳, 再 用 配 置 里 的 文 案 刷 新 通 知 (读 SharedPreferences 现 在 慢 也 无 所 谓)
    try{ goForeground(richNotification()); }catch(Throwable t){ Log.i(TAG,"fg refresh err "+t); }
    Log.i(TAG,"monitor service started (常驻)");
    // 服务侧存活记录。事件名用 §3.2 表里的 `proc.start`（文档 :458「onCreate → proc.start（服务侧，{fg_ok}）」），
    // 用 data 里的 src 与进程级那条（KsnLog.init 发的）区分开，而不是自造一个新事件名。
    try{
      org.json.JSONObject d=new org.json.JSONObject();
      d.put("src", "service");
      d.put("fg_ok", true);
      d.put("sign_loop", signLooping);
      KsnLog.mod("proc","proc.start",null,null,d);
    }catch(Throwable t){}
  }

  /** 建 通 知 通 道. API 26 以 下 没 这 概 念, 直 接 返 回. */
  private void ensureChannel(){
    if(Build.VERSION.SDK_INT<26) return;
    NotificationManager nm=(NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE);
    if(nm==null) return;
    NotificationChannel ch=new NotificationChannel(CH,"KSN 常驻监测",NotificationManager.IMPORTANCE_LOW);
    ch.setShowBadge(false); ch.setSound(null,null); ch.setVibrationPattern(new long[]{0});
    nm.createNotificationChannel(ch);
  }

  /**
   * 唯 一 的 前 台 化 入 口: 幂 等 + 绝 不 抛 异 常.
   * 重 复 调 用 只 会 更 新 通 知 (startForeground 本 身 就 是 幂 等 的),
   * 即 便 连 续 调 也 不 会 抛 / 崩.
   */
  private void goForeground(Notification n){
    try{
      if(n==null) n=basicNotification();
      startForeground(FGID, n);
    }catch(Throwable t){
      Log.i(TAG,"startForeground err "+t);
      // 前台化失败会被系统当成 RemoteServiceException 直接杀进程，
      // 这条必须是 E（且同步落盘），否则「App 自己没了」查不出原因。
      KsnLog.e("proc","proc.err",t);
      // 最 后 兜 底: 极 简 通 知 再 试 一 次, 宁 可 丑 也 不 能 让 系 统 杀 掉 app
      try{ startForeground(FGID, basicNotification()); }
      catch(Throwable t2){ Log.i(TAG,"startForeground fallback err "+t2); KsnLog.e("proc","proc.err",t2); }
    }
  }

  // 后 台 自 动 签 到 循 环: 不 打 开 学 习通 也 签 — 每 60s 查 一 次 可 签 到 活 动 (自 带 锁 定 坐 标 + 签 前 重 取 签 到 码),
  //  签 成 功 弹 通 知. 只 在 「自 动 签 到」 开 着 时 跑; 已 签 的 会 被 signAll 自 己 跳 过, 不 重 复 提 交.
  private void startSignLoop(){
    if(signLooping) return; signLooping=true;
    signLoopThread=new Thread(new Runnable(){ @Override public void run(){
      while(!Thread.currentThread().isInterrupted()){
        try{ Thread.sleep(60000); }catch(Throwable t){ break; }
        try{
          com.ka.ksn.KsnAgnes.Cfg c=com.ka.ksn.KsnAgnes.load(KsnMonitorService.this);
          if(c==null||!c.autoSign) continue;
          // 这里**不**再单独发 sign.attempt：signAll() 内部开头已经记了一条
          // （KsnSign.java 的 logSign("sign.attempt")），而后台这条链路就是调 signAll。
          // 两处都记等于每次签到写两条 attempt，且 data 内容还不一样，读日志时像两个不同事件。
          String r=com.ka.ksn.KsnSign.signAll(KsnMonitorService.this);
          Log.i(TAG,"bg signAll → "+r);
          try{
            int[] cnt=parseSignCounts(r);
            org.json.JSONObject d=new org.json.JSONObject();
            d.put("method","signAll");
            d.put("code", signCode(r));
            d.put("signed", cnt[0]);
            d.put("err", cnt[1]);
            d.put("already", cnt[2]);
            if(cnt[1]>0) KsnLog.mod("sign","sign.fail",null,null,d);
            else KsnLog.mod("sign","sign.ok",null,null,d);
          }catch(Throwable t){}
          if(r!=null&&r.startsWith("signed=")){
            int signed=0,err=0;
            try{
              java.util.regex.Matcher m=java.util.regex.Pattern.compile("signed=(\\d+)").matcher(r); if(m.find()) signed=Integer.parseInt(m.group(1));
              m=java.util.regex.Pattern.compile("err=(\\d+)").matcher(r); if(m.find()) err=Integer.parseInt(m.group(1));
            }catch(Throwable _){
              // ★ 原来这里是空 catch：解析失败时 signed/err 保持 0，
              //   于是「明明签失败」却被当成「全都已签」静默掉。补一条 W。
              KsnLog.w("sign","sign.fail","计数解析失败 (summary 长度="+(r==null?0:r.length())+")");
            }
            if(signed>0){
              com.ka.ksn.KsnNotify.post(KsnMonitorService.this, "KSN 签到完成", "后台自动签到 "+signed+" 项 · "+r);
            } else if(err>0){
              // 检 测 到 有 可 签 活 动 但 没 签 成 → 提 醒 (1 小 时 一 次 限 频)
              long now=System.currentTimeMillis();
              if(now-lastSignWarnAt>3600000){ lastSignWarnAt=now;
                com.ka.ksn.KsnNotify.post(KsnMonitorService.this, "KSN 签到待处理", "检测到 "+err+" 项可签没签成 (需签到码/定位/重登) · "+r);
              }
            }
            // signed=0 且 err=0 (全 都 已 签) → 不 提 醒, 免 刷 屏
          } else if(r!=null&&(r.equals("no-session")||r.equals("html-blocked"))){
            // 会 话 失 效/风 控 拦 → 提 醒 重 登 (10 分 钟 一 次 限 频)
            long now=System.currentTimeMillis();
            if(now-lastSignWarnAt>600000){ lastSignWarnAt=now;
              com.ka.ksn.KsnNotify.post(KsnMonitorService.this, "KSN 签到失败", "会话失效/风控拦 → 重新登录学习通后自动重签 ("+r+")");
            }
          }
          // 剩 下 签 不 掉 的 (手 势/滑 块 类 需 要 在 页 面 上 画/滑) → KSN 自 带 签 到 页 自 动 代 画 完 成 (3 分 钟 节 流)
          com.ka.ksn.KsnSign.launchSignPage(KsnMonitorService.this);
          // 签 退 (开 了 就 每 轮 试, signOut 内 部 无 可 签 退 活 动 就 直 接 返 回, 不 刷 屏)
          if(c.signOut){ try{ Log.i(TAG,"bg signOut → "+com.ka.ksn.KsnSign.signOut(KsnMonitorService.this)); }
            catch(Throwable so){
              // ★ 原来这里是空的 catch(Throwable so){}：签退失败完全无声
              KsnLog.w("sign","sign.fail","signOut: "+so.getClass().getSimpleName());
            } }
        }catch(Throwable t){ Log.i(TAG,"bg signAll err "+t); KsnLog.e("sign","sign.fail",t); }
      }
    }});
    signLoopThread.setDaemon(true);
    signLoopThread.start();
    Log.i(TAG,"后台自动签到循环已启 (60s/轮)");
  }

  /**
   * 从 signAll 的摘要串里抠 signed/err/already 三个计数。
   * 摘要形如 {@code "signed=1 already=2 err=0 loc=..."}，解析不出来就全是 0。
   */
  private static int[] parseSignCounts(String r){
    int[] out=new int[]{0,0,0};
    try{
      if(r==null) return out;
      String[] keys={"signed=","err=","already="};
      for(int i=0;i<keys.length;i++){
        int p=r.indexOf(keys[i]);
        if(p<0) continue;
        int s=p+keys[i].length(), e=s;
        while(e<r.length() && Character.isDigit(r.charAt(e))) e++;
        if(e>s) out[i]=Integer.parseInt(r.substring(s,e));
      }
    }catch(Throwable t){ /* ignore */ }
    return out;
  }

  /**
   * signAll 的「结论短码」。**整串 summary 不能进日志**：
   * 它带 loc=（签到坐标），而坐标是能定位到人的信息。
   */
  private static String signCode(String r){
    try{
      if(r==null) return "null";
      if(r.startsWith("signed=")) return "signed";
      if("no-session".equals(r)) return "no_session";
      if("html-blocked".equals(r)) return "html_blocked";
      if("no-actives".equals(r)) return "no_actives";
      if(r.startsWith("err:")) return "err";
      return "other";
    }catch(Throwable t){ return "other"; }
  }
  // 挂 机 保 活: 常 驻 服 务 在 跑 → 一 直 持 有 CPU 唤 起 锁 (CPU 不 睡, 后 台 自 动 答 题/签 到 不 停; 12h 封 顶 防 泄 电 死 锁)。
  private void acquireWakeLockIfNeeded(){
    try{
      if(wakeLock==null){
        PowerManager pm=(PowerManager)getSystemService(Context.POWER_SERVICE);
        if(pm!=null){
          wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KSN_KEEPALIVE");
          wakeLock.acquire(12*60*60*1000L);
          Log.i(TAG,"CPU 唤起锁已持有 (挂机保活, 12h 封顶)");
        }
      }
    }catch(Throwable t){ Log.i(TAG,"wlock err "+t); }
  }
  private void releaseWakeLock(){
    try{ if(wakeLock!=null){ if(wakeLock.isHeld()) wakeLock.release(); wakeLock=null; Log.i(TAG,"CPU 唤起锁已释放"); } }catch(Throwable t){}
  }

  /** API 26+ 用 带 通 道 的 构造 器. 单 独 一 个 方法 是 为 了 让 API 23-25 不 去 解 析 这 个 方法 引用. */
  private Notification.Builder newBuilderWithChannel(){ return new Notification.Builder(this, CH); }
  /** API 23-25 用 弃 用 构造 器 (没 通 道 参 数), 保 证 minSdk 23 能 跑. */
  private Notification.Builder newBuilderLegacy(){ return new Notification.Builder(this); }
  private Notification.Builder newBuilder(){
    return (Build.VERSION.SDK_INT>=26) ? newBuilderWithChannel() : newBuilderLegacy();
  }

  /**
   * 只 用 常 量 拼 的 通 知 —— 不 读 配 置, 不 加 载 其 它 类.
   * 这 是 onCreate 里 第 一 个 被 用 的 通 知, 保 证 前 台 化 零 IO、零 依 赖、永 远 来 得 及.
   */
  private Notification basicNotification(){
    try{
      Notification.Builder b=newBuilder()
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle("KSN 运行中")
        .setContentText("常驻监测 · 签到/交卷提醒")
        .setOngoing(true).setShowWhen(false);
      return b.build();
    }catch(Throwable t){
      Log.i(TAG,"basic notif err "+t);
      try{ return newBuilder().setContentTitle("KSN").setContentText("KSN").setOngoing(true).build(); }
      catch(Throwable t2){ return null; }
    }
  }

  /** 配 置 相 关 的 好 看 通 知 (原 来 的 文 案/行 为 原 样 保 留). 前 台 化 已 经 稳 了 才 会 调 它. */
  private Notification richNotification(){
    String title="KSN 运行中", text="常驻监测 · 签到/交卷提醒";
    try{
      com.ka.ksn.KsnAgnes.Cfg c=com.ka.ksn.KsnAgnes.load(this);
      if(c!=null){
        if(c.bgAutoSubmit){ title="KSN 运行中 · 后台自动答题"; text="后台自动作答并提交开 · 学习通退后台也在跑"; }
        if(c.bgKeepAwake){ text+=c.bgAutoSubmit?" · CPU 唤起":" · 熄屏保活"; }
        else if(c.autoSign){ title="KSN 运行中"; text="常驻监测 · 自动签到开"; }
      }
    }catch(Throwable t){}
    try{
      Notification.Builder b=newBuilder()
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title)
        .setContentText(text)
        .setOngoing(true).setShowWhen(false);
      return b.build();
    }catch(Throwable t){
      Log.i(TAG,"rich notif err "+t);
      return basicNotification();
    }
  }
  // 超 强 后 台 保 活: 每 10 分 钟 一 次 周 期 AlarmManager 重 拉 服 务 (被 杀 也 回 来), 学 微信.
  private void scheduleKeepalive(){
    try{
      android.app.AlarmManager am=(android.app.AlarmManager)getSystemService(Context.ALARM_SERVICE);
      Intent i=new Intent(this, KsnMonitorService.class); i.setAction(ACT_KEEPALIVE);
      int flags= android.os.Build.VERSION.SDK_INT>=31
        ? (android.app.PendingIntent.FLAG_NO_CREATE|android.app.PendingIntent.FLAG_IMMUTABLE)
        : android.app.PendingIntent.FLAG_NO_CREATE;
      android.app.PendingIntent pi=android.app.PendingIntent.getService(this, 8201, i, flags);
      if(pi!=null) am.setRepeating(android.app.AlarmManager.RTC_WAKEUP, System.currentTimeMillis()+60000, 10*60*1000, pi);
      Log.i(TAG,"keepalive scheduled (10min)");
    }catch(Throwable t){ Log.i(TAG,"keepalive err "+t); }
  }
  public int onStartCommand(Intent i, int f, long id){
    // 被 系统/学 习 通 杀 了 也 尽量 拉 起
    // 前 台 化 放 在 最 前: 这 里 是 系 统 计 时 的 起 点, 先 满 足 它
    goForeground(basicNotification());
    try{
      if(i!=null && ACT_KEEPALIVE.equals(i.getAction())){
        // 到 期 的 提 醒 由 app.js / 通 知 系 统 触 发; 这 里 只 常 驻
        Log.i(TAG,"keepalive re-fg");
      }
      acquireWakeLockIfNeeded();   // 配 置 改 了 (开/关 熄 屏 保 活) 也 同 步 到 唤 起 锁
    }catch(Throwable t){ Log.i(TAG,"onStart err "+t); }
    // 配 置 变 了 就 把 通 知 文 案 也 刷 一 下 (前 台 已 稳, 幂 等)
    try{ goForeground(richNotification()); }catch(Throwable t){ Log.i(TAG,"onStart fg refresh err "+t); }
    return START_STICKY;
  }
  public void onDestroy(){
    releaseWakeLock();
    try{ stopForeground(false); }catch(Throwable t){}
    Log.i(TAG,"monitor service destroyed");
    super.onDestroy();
  }
  public IBinder onBind(Intent i){ return null; }

  /** 启动 常 驻 服务 (学 习 通 前 台 时 调 一 次 就 够, 之后 自 持) */
  public static void start(Context ctx){
    Intent i=new Intent(ctx, KsnMonitorService.class);
    i.setAction(ACT_KEEPALIVE);
    if(Build.VERSION.SDK_INT>=26){
      try{
        ctx.startForegroundService(i);
      }catch(Throwable fgErr){
        // 新 版 Android 后 台 限 制 / 别 的 原 因 抛 了 → 退 回 startService, 记 一 笔, 别 崩
        Log.i(TAG,"startForegroundService failed ("+fgErr+") → fallback startService");
        try{ ctx.startService(i); }
        catch(Throwable t2){ Log.i(TAG,"startService fallback err "+t2); }
      }
    }else{
      try{ ctx.startService(i); }
      catch(Throwable t){ Log.i(TAG,"startService err "+t); }
    }
    Log.i(TAG,"start monitor service");
  }
}
