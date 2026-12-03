package com.ka.ksn;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;

/**
 * KSN 融合入口 (零 smali 改动版)。
 *
 * 设计动机：官方仓库原本靠在学通 smali 里逐个插入调用点（MainTabActivity.onCreate /
 * GeneralSettingsActivity / AboutFragment / WebAppViewer ...）。那种做法一换版本就得
 * 重新定位每一个类、每一个方法，dex 编号也会变，非常脆。
 *
 * 这里改成「只挂一个 Application 子类」(见 KsnBoot)：
 *   Manifest 的 android:name 从 com.chaoxing.mobile.AppApplication 改成 com.ka.ksn.KsnBoot；
 *   KsnBoot 继承官方 AppApplication —— 官方父类链（含签名校验 Killer）全部保留、照常生效，
 *   onCreate 里跑完官方初始化后调 KsnApp.boot()，注册 ActivityLifecycleCallbacks。
 *
 * 于是「注入点」从硬编码的 smali 位置变成运行时分发：学通改版、类改名、dex 重排都不影响。
 * 所有入口都包在 try/catch 里，注入模块自身出错绝不把 App 带崩。
 */
public final class KsnApp {

    private static final String TAG = "KSN-APP";

    private static Application sApp;
    private static boolean sInited;
    private static boolean sBooted;

    private KsnApp() {}

    /** 官方 Application 实例（= KsnBoot 自身），桥/签到/更新器需要 Application 时用这个 */
    public static Application app() { return sApp; }

    /**
     * smali 版入口：**只做进程级一次性初始化**，不注册 ActivityLifecycleCallbacks。
     *
     * 与 {@link #attach(Application)} 的区别：
     *   attach()  是「零 smali 改动版」的入口，靠生命周期分发把页面找出来；
     *   boot()    是「改 smali 版」的入口，页面由 smali 在各自 onCreate 里逐个调
     *             KsnAttach / KsnInject —— 与官方仓库原做法一致，注入时机更早也更确定。
     *
     * 所以这里只做那些**必须早于任何页面**的事：上下文、配置播种、跳过引导、常驻服务。
     * 幂等，只跑一次。
     */
    public static void boot(Application app) {
        if (app == null) return;
        synchronized (KsnApp.class) {
            if (sBooted) return;
            sBooted = true;
        }
        sApp = app;
        long t0 = System.currentTimeMillis();

        // 早期上下文：KsnBridge 的 mCtx 为 null 时的兜底
        try { KsnInject.appCtx = app.getApplicationContext(); }
        catch (Throwable t) { Log.w(TAG, "appCtx: " + t); }

        // 首启播种 assets/ksn-ai.json（已有配置不动）
        try { KsnConfig.seedFromAssets(app); } catch (Throwable t) { Log.w(TAG, "seed: " + t); }

        // 引导页已按需求移除：直接置位，任何残留路径都不会再弹 KsnOnboard
        try { KsnConfig.markOnboarded(app); } catch (Throwable t) { Log.w(TAG, "markOnboarded: " + t); }

        // 常驻服务（前台服务保活 + 签到循环）。KsnAttach 也会拉，这里是更早的兜底。
        try { KsnMonitorService.start(app); } catch (Throwable t) { Log.w(TAG, "monitor: " + t); }

        Log.i(TAG, "boot done in " + (System.currentTimeMillis() - t0) + "ms (smali 版)");
    }

    /** 进程级初始化。幂等，只跑一次。由 KsnBoot.onCreate 调用。 */
    public static void attach(Application app) {
        synchronized (KsnApp.class) {
            if (sInited) return;
            sInited = true;
        }
        sApp = app;
        long t0 = System.currentTimeMillis();

        // 1) 首启把 assets/ksn-ai.json 播种成 ksn_user.json（已有配置则不动）
        try { KsnConfig.seedFromAssets(app); } catch (Throwable t) { Log.w(TAG, "seed: " + t); }
        // 1.1) 首启引导页已按需求移除：直接写 onboarded=true，任何路径都不会再弹 KsnOnboard
        try { KsnConfig.markOnboarded(app); } catch (Throwable t) { Log.w(TAG, "markOnboarded: " + t); }

        // 2) 页面生命周期分发（替代原来的逐个 smali 注入点）
        try {
            app.registerActivityLifecycleCallbacks(new KsnLifecycle());
            Log.i(TAG, "lifecycle registered");
        } catch (Throwable t) { Log.e(TAG, "register lifecycle fail: " + t); }

        // 3) 自更新检查（延迟 3s 等首个 Activity 起来再弹，Application 里 startActivity 会被拒）
        //    首启引导页已按需求去掉：不弹 KsnOnboard，配置走设置页里改。
        try {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() {
                    try {
                        Activity a = KsnInject.curActivity;
                        if (a == null || a.isFinishing()) return;
                        KsnUpdater.check(a);
                    } catch (Throwable t) { Log.w(TAG, "update check: " + t); }
                }
            }, 8000);
        } catch (Throwable t) { Log.w(TAG, "postDelayed: " + t); }

        Log.i(TAG, "attach done in " + (System.currentTimeMillis() - t0) + "ms");
    }

    /**
     * 页面分发：Activity 一 resume → 判断是哪个页面 → 调对应能力。
     * 一律「类名 contains」宽松匹配 + 视图结构兜底，某版本改名也不至于全废。
     */
    static class KsnLifecycle implements Application.ActivityLifecycleCallbacks {

        @Override public void onActivityResumed(final Activity a) {
            if (a == null) return;
            try {
                final String cn = a.getClass().getName();
                KsnInject.curActivity = a;
                if (KsnInject.appCtx == null) KsnInject.appCtx = a.getApplicationContext();

                // A) 首页/主 Tab：挂液态玻璃底栏 + 启动常驻服务
                if (isMainTab(cn)) { KsnAttach.attach(a); return; }

                // B) 官方设置页：挂 KSN 设置行
                if (isGeneralSettings(cn)) { KsnAttach.hookSettings(a); return; }

                // C) 登录页：自动重登（配置开 autoRelogin 才动）
                if (isLogin(cn)) { KsnInject.reloginPoll(a); return; }

                // D) H5 容器（考试/作业/随堂练习/讨论）：注入答题引擎 + 桥
                if (isWebApp(cn) || hasHttpWebView(a)) { KsnInject.start(a); return; }
            } catch (Throwable t) {
                Log.w(TAG, "onActivityResumed " + a.getClass().getName() + ": " + t);
            }
        }

        @Override public void onActivityCreated(Activity a, Bundle b) {}
        @Override public void onActivityStarted(Activity a) {}
        @Override public void onActivityPaused(Activity a) {}
        @Override public void onActivityStopped(Activity a) {}
        @Override public void onActivitySaveInstanceState(Activity a, Bundle b) {}
        @Override public void onActivityDestroyed(Activity a) {
            if (a == null) return;
            KsnInject.forget(a);                 // 允许下次重新起注入循环
            if (a == KsnInject.curActivity) KsnInject.curActivity = null;
        }

        // ---------- 页面识别（宽松匹配，兼容各版本改名） ----------

        private boolean isMainTab(String cn) {
            return cn.contains("MainTabActivity")
                || (cn.contains(".main.") && cn.endsWith("MainActivity"));
        }

        private boolean isGeneralSettings(String cn) {
            // 学通各版本「设置」页的类名不一样，实测 7.0.6 从「我 → 设置」进的是
            // com.chaoxing.mobile.main.branch.AppSettingActivity，而 GeneralSettingsActivity
            // 是另一个入口。这里一并认，避免换个入口就挂不上 KSN。
            return cn.contains("GeneralSettingsActivity")
                || cn.contains("AppSettingActivity")
                || (cn.contains("SettingsActivity") && cn.contains("study.mine"))
                || cn.endsWith(".settings.SettingsActivity");
        }

        private boolean isLogin(String cn) {
            return cn.contains("LoginActivity") || cn.contains("AccountLogin");
        }

        private boolean isWebApp(String cn) {
            return cn.contains("WebAppViewer") || cn.contains("WebAppCommonViewer");
        }

        /** 兜底：类名没命中，但页面里确有 WebView 且 URL 是 http(s) → 也当 H5 容器处理 */
        private boolean hasHttpWebView(Activity a) {
            try {
                if (a.getWindow() == null) return false;
                android.view.View root = a.getWindow().peekDecorView();
                if (root == null) return false;
                android.webkit.WebView wv = findWebView(root);
                if (wv == null) return false;
                String u = wv.getUrl();
                return u != null && u.startsWith("http");
            } catch (Throwable t) { return false; }
        }

        private android.webkit.WebView findWebView(android.view.View v) {
            if (v instanceof android.webkit.WebView) return (android.webkit.WebView) v;
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    android.webkit.WebView w = findWebView(g.getChildAt(i));
                    if (w != null) return w;
                }
            }
            return null;
        }
    }

    /** 供 KsnBoot（唯一注入点）调用 */
    static void bootFromBoot(Context c) {
        if (c instanceof Application) attach((Application) c);
    }
}
