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
  private volatile boolean videoSweepRunning=false; private volatile long videoSweepAt=0, lastAuditAt=0;
  private volatile long lastSignWarnAt=0;   // 签 到 失 败/待 处 理 提 醒 限 频 (防 每 60s 刷 屏)

  public void onCreate(){
    super.onCreate();
    try{
      if(Build.VERSION.SDK_INT>=26){
        NotificationChannel ch=new NotificationChannel(CH,"KSN 常驻 监测",NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false); ch.setSound(null,null); ch.setVibrationPattern(new long[]{0});
        ((NotificationManager)getSystemService(Context.NOTIFICATION_SERVICE)).createNotificationChannel(ch);
      }
      Notification n=fgNotification();
      startForeground(FGID, n);
      scheduleKeepalive();
      acquireWakeLockIfNeeded();
      startSignLoop();
      Log.i(TAG,"monitor service started (常驻)");
    }catch(Throwable t){ Log.i(TAG,"onCreate err "+t); }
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
          String r=com.ka.ksn.KsnSign.signAll(KsnMonitorService.this);
          Log.i(TAG,"bg signAll → "+r);
          if(r!=null&&r.startsWith("signed=")){
            int signed=0,err=0;
            try{
              java.util.regex.Matcher m=java.util.regex.Pattern.compile("signed=(\\d+)").matcher(r); if(m.find()) signed=Integer.parseInt(m.group(1));
              m=java.util.regex.Pattern.compile("err=(\\d+)").matcher(r); if(m.find()) err=Integer.parseInt(m.group(1));
            }catch(Throwable _){}
            if(signed>0){
              com.ka.ksn.KsnNotify.post(KsnMonitorService.this, "KSN 签 到 完 成", "后 台 自 动 签 到 "+signed+" 项 · "+r);
            } else if(err>0){
              // 检 测 到 有 可 签 活 动 但 没 签 成 → 提 醒 (1 小 时 一 次 限 频)
              long now=System.currentTimeMillis();
              if(now-lastSignWarnAt>3600000){ lastSignWarnAt=now;
                com.ka.ksn.KsnNotify.post(KsnMonitorService.this, "KSN 签 到 待 处 理", "检 测 到 "+err+" 项 可 签 没 签 成 (需 签 到 码/定 位/重 登) · "+r);
              }
            }
            // signed=0 且 err=0 (全 都 已 签) → 不 提 醒, 免 刷 屏
          } else if(r!=null&&(r.equals("no-session")||r.equals("html-blocked"))){
            // 会 话 失 效/风 控 拦 → 提 醒 重 登 (10 分 钟 一 次 限 频)
            long now=System.currentTimeMillis();
            if(now-lastSignWarnAt>600000){ lastSignWarnAt=now;
              com.ka.ksn.KsnNotify.post(KsnMonitorService.this, "KSN 签 到 失 败", "会 话 失 效/风 控 拦 → 重 新 登 录 学 习 通 后 自 动 重 签 ("+r+")");
            }
          }
          // 剩 下 签 不 掉 的 (手 势/滑 块 类 需 要 在 页 面 上 画/滑) → KSN 自 带 签 到 页 自 动 代 画 完 成 (3 分 钟 节 流)
          com.ka.ksn.KsnSign.launchSignPage(KsnMonitorService.this);
          // 签 退 (开 了 就 每 轮 试, signOut 内 部 无 可 签 退 活 动 就 直 接 返 回, 不 刷 屏)
          if(c.signOut){ try{ Log.i(TAG,"bg signOut → "+com.ka.ksn.KsnSign.signOut(KsnMonitorService.this)); }catch(Throwable so){} }
          // 课 程 审 计 (开 了 + 1 小 时 一 次): 汇 总 各 课 还 差 什 么
          if(c.videoAudit && System.currentTimeMillis()-lastAuditAt>3600000){ lastAuditAt=System.currentTimeMillis();
            try{ com.ka.ksn.KsnNotify.post(KsnMonitorService.this,"KSN 课 程 审 计", com.ka.ksn.KsnVideo.audit(KsnMonitorService.this)); }catch(Throwable au){} }
          // 视 频 刷 课 (开 了 + 30 分 钟 一 次 + 防 并 行): 后 台 线 程 逐 课 逐 视 频 报 心 跳 到 末 尾
          if(c.autoVideo && !videoSweepRunning && System.currentTimeMillis()-videoSweepAt>1800000){
            videoSweepRunning=true; videoSweepAt=System.currentTimeMillis();
            final com.ka.ksn.KsnAgnes.Cfg vc=c;
            new Thread(new Runnable(){ @Override public void run(){
              try{
                java.util.List<com.ka.ksn.KsnVideo.Course> cs=com.ka.ksn.KsnVideo.listCourses(KsnMonitorService.this);
                StringBuilder rep=new StringBuilder();
                for(int k=0;k<cs.size();k++){ com.ka.ksn.KsnVideo.Course cc=cs.get(k); rep.append(cc.name).append(": ").append(com.ka.ksn.KsnVideo.run(KsnMonitorService.this, vc, cc)).append("\n"); }
                Log.i(TAG,"bg 视 频 刷 课 → "+rep);
                com.ka.ksn.KsnNotify.post(KsnMonitorService.this,"KSN 视 频 刷 课", rep.length()>0?rep.toString():"无 视 频 任 务 点");
              }catch(Throwable t){ Log.i(TAG,"bg 视 频 刷 课 err "+t); }
              finally{ videoSweepRunning=false; }
            }}).start();
          }
        }catch(Throwable t){ Log.i(TAG,"bg signAll err "+t); }
      }
    }});
    signLoopThread.setDaemon(true);
    signLoopThread.start();
    Log.i(TAG,"后 台 自 动 签 到 循 环 已 启 (60s/轮)");
  }
  // 挂 机 保 活: 常 驻 服 务 在 跑 → 一 直 持 有 CPU 唤 起 锁 (CPU 不 睡, 后 台 自 动 答 题/签 到 不 停; 12h 封 顶 防 泄 电 死 锁)。
  private void acquireWakeLockIfNeeded(){
    try{
      if(wakeLock==null){
        PowerManager pm=(PowerManager)getSystemService(Context.POWER_SERVICE);
        if(pm!=null){
          wakeLock=pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KSN_KEEPALIVE");
          wakeLock.acquire(12*60*60*1000L);
          Log.i(TAG,"CPU 唤 起 锁 已 持 有 (挂 机 保 活, 12h 封 顶)");
        }
      }
    }catch(Throwable t){ Log.i(TAG,"wlock err "+t); }
  }
  private void releaseWakeLock(){
    try{ if(wakeLock!=null){ if(wakeLock.isHeld()) wakeLock.release(); wakeLock=null; Log.i(TAG,"CPU 唤 起 锁 已 释 放"); } }catch(Throwable t){}
  }
  private Notification fgNotification(){
    String title="KSN 运 行 中", text="常 驻 监 测 · 签 到/交 卷 提 醒";
    try{
      com.ka.ksn.KsnAgnes.Cfg c=com.ka.ksn.KsnAgnes.load(this);
      if(c!=null){
        if(c.bgAutoSubmit){ title="KSN 运 行 中 · 后 台 自 动 答 题"; text="后 台 自 动 作 答 并 提 交 开 · 学 习 通 退 后 台 也 在 跑"; }
        if(c.bgKeepAwake){ text+=c.bgAutoSubmit?" · CPU 唤 起":" · 熄 屏 保 活"; }
        else if(c.autoSign){ title="KSN 运 行 中"; text="常 驻 监 测 · 自 动 签 到 开"; }
      }
    }catch(Throwable t){}
    try{
      Notification.Builder b=new Notification.Builder(this, CH)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title)
        .setContentText(text)
        .setOngoing(true).setShowWhen(false);
      b.build().flags |= Notification.FLAG_ONGOING_EVENT|Notification.FLAG_NO_CLEAR;
      return b.build();
    }catch(Throwable t){
      return new Notification.Builder(this, CH).setContentTitle("KSN").setContentText("KSN").setOngoing(true).build();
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
    try{
      Notification n=fgNotification();
      startForeground(FGID, n);
      // 定期 自 保 活: 学 习 通 退 后台 也 让 它 留 着 提 醒 (学 微信)
      if(i!=null && ACT_KEEPALIVE.equals(i.getAction())){
        // 到 期 的 提 醒 由 app.js / 通 知 系 统 触 发; 这 里 只 常 驻
        Log.i(TAG,"keepalive re-fg");
      }
      acquireWakeLockIfNeeded();   // 配 置 改 了 (开/关 熄 屏 保 活) 也 同 步 到 唤 起 锁
    }catch(Throwable t){ Log.i(TAG,"onStart err "+t); }
    return START_STICKY;
  }
  public void onDestroy(){
    releaseWakeLock();
    try{ stopForeground(false); }catch(Throwable t){}
    Log.i(TAG,"monitor service destroyed");
    super.onDestroy();
  }
  public IBinder onBind(Intent i){ return null; }

  /** 启动 常驻 服务 (学 习 通 前 台 时 调 一 次 就 够, 之后 自 持) */
  public static void start(Context ctx){
    try{
      Intent i=new Intent(ctx, KsnMonitorService.class);
      i.setAction(ACT_KEEPALIVE);
      if(Build.VERSION.SDK_INT>=26) ctx.startForegroundService(i); else ctx.startService(i);
      Log.i(TAG,"start monitor service");
    }catch(Throwable t){ Log.i(TAG,"start monitor err "+t); }
  }
}
