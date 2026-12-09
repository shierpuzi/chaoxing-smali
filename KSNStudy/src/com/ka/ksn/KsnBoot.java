package com.ka.ksn;

import android.content.Context;
import android.util.Log;

/**
 * 唯一的「注入点」。整个融合只改这一处：
 *   AndroidManifest.xml 里 android:name 由 com.chaoxing.mobile.AppApplication
 *   改成 com.ka.ksn.KsnBoot。
 *
 * 它继承官方 AppApplication，所以：
 *   - 官方 Application 的全部初始化（主题/SharedPreferences/异常处理/SDK）照常跑；
 *   - 父类上的签名校验（bin.mt.signature.KillerApplication485）照常跑；
 *   - 只是多了一层：super 跑完后再调 KsnApp.boot() 起 KSN 的各路能力。
 *
 * 相比官方仓库原来的做法（在 MainTabActivity / GeneralSettingsActivity / AboutFragment /
 * WebAppViewer 里逐个插 smali 调用），这里不需要碰任何学通业务 smali，换版本也不会失联。
 */
public class KsnBoot extends com.chaoxing.mobile.AppApplication {

    private static final String TAG = "KSN-BOOT";

    @Override
    protected void attachBaseContext(Context base) {
        try {
            super.attachBaseContext(base);
        } catch (Throwable t) {
            Log.e(TAG, "super.attachBaseContext: " + t);
            // 结构化日志旁路：logcat 会被系统环形缓冲冲掉，这里落一份到文件。
            // 此刻 KsnLog 可能还没 init（boot 在其后），它自己会退化到只打 logcat，不会崩。
            try { KsnLog.e("proc", "proc.err", t); } catch (Throwable x) {}
        }
        // 记录 Application 级上下文，供早期无 Activity 时使用
        try { if (KsnInject.appCtx == null) KsnInject.appCtx = getApplicationContext(); }
        catch (Throwable t) {}
    }

    @Override
    public void onCreate() {
        long t0 = System.currentTimeMillis();
        try {
            super.onCreate();          // 官方初始化 + 签名校验，原样保留
        } catch (Throwable t) {
            Log.e(TAG, "super.onCreate: " + Log.getStackTraceString(t));
            try { KsnLog.e("proc", "proc.err", t); } catch (Throwable x) {}
        }
        try {
            KsnApp.attach(this);       // 起 KSN
        } catch (Throwable t) {
            Log.e(TAG, "KsnApp.attach: " + Log.getStackTraceString(t));
            try { KsnLog.e("proc", "proc.err", t); } catch (Throwable x) {}
        }
        Log.i(TAG, "onCreate done in " + (System.currentTimeMillis() - t0) + "ms");
    }
}
