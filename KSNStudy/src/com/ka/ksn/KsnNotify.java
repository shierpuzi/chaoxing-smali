package com.ka.ksn;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

/** KSN 系统 通知/提醒: 考试/作业/随堂 截止 时间、全部 做完、自动 提交/需 手动 提交、签到 完成、AI 复查 等.
 *  走 系统 通知 (挂 后台 也 能 收 到). Android13+ 需 POST_NOTIFICATIONS (已 加 到 宿主 manifest). */
public class KsnNotify {
  public static final String TAG="KSN-NOTIFY";
  private static final String CH="ksn_reminder";
  private static int id=8100;

  public static void post(Context ctx, String title, String body){
    try{
      NotificationManager nm=(NotificationManager)ctx.getSystemService(Context.NOTIFICATION_SERVICE);
      if(nm==null) return;
      if(Build.VERSION.SDK_INT>=26){
        NotificationChannel ch=new NotificationChannel(CH,"KSN 提醒", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("考试/作业/随堂 截止 · 全部 做完 · 自动/手动 提交 · 签到 完成");
        nm.createNotificationChannel(ch);
      }
      int perm=(Build.VERSION.SDK_INT>=33)?ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS):PackageManager.PERMISSION_GRANTED;
      if(perm!=PackageManager.PERMISSION_GRANTED){ Log.i(TAG,"no POST_NOTIFICATIONS :: "+title); return; }
      int iid=(id++)%100000;
      Notification.Builder b=new Notification.Builder(ctx, CH)
        .setSmallIcon(android.R.drawable.ic_dialog_info)
        .setContentTitle(title==null?"KSN":title)
        .setContentText(body==null?"":body)
        .setWhen(System.currentTimeMillis())
        .setAutoCancel(true);
      b.build().flags |= Notification.FLAG_AUTO_CANCEL;
      nm.notify(iid, b.build());
      Log.i(TAG,"post "+iid+" :: "+title+" :: "+body);
    }catch(Throwable t){ Log.i(TAG,"post err "+t); }
  }
}
