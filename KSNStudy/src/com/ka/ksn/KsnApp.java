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

        // ★ 日志内核最先起。放在这里（sBooted 幂等块之后、其他 5 步之前）的理由：
        //   后面每一步都可能失败，而「哪一步失败、为什么」正是要靠日志回答的问题。
        //   如果日志在末尾才 init，前面失败的现场就全丢了。
        //   注意 KsnLog.init() 内部先以「全开 + debug 关」工作，不会去读 KsnConfig ——
        //   读配置本身可能抛异常，而那一刻更需要日志能工作。配置读完后再 setEnabled/setDebug
        //   校正（见下面 cfg 那一段），顺序不能反。
        try { KsnLog.init(app); }
        catch (Throwable t) { Log.w(TAG, "KsnLog.init: " + t); }

        // 早期上下文：KsnBridge 的 mCtx 为 null 时的兜底
        try { KsnInject.appCtx = app.getApplicationContext(); }
        catch (Throwable t) { Log.w(TAG, "appCtx: " + t); }

        // 首启播种 assets/ksn-ai.json（已有配置不动）
        try { KsnConfig.seedFromAssets(app); } catch (Throwable t) { Log.w(TAG, "seed: " + t); }

        // 配置已就绪：把 KsnLog 的开关校正成用户真实设置。
        // init() 时用的是「全开 + debug 关」的安全默认值，这里才可能把它关掉。
        // 整段包 try/catch：读配置失败时保持默认值（继续记日志），绝不让 boot 因它中断。
        try {
            KsnAgnes.Cfg cfg = KsnAgnes.load(app);
            if (cfg != null) {
                KsnLog.setEnabled(cfg.logEnabled);
                KsnLog.setDebug(cfg.logDebug);
            }
        } catch (Throwable t) { Log.w(TAG, "KsnLog cfg: " + t); }

        // 引导页已按需求移除：直接置位，任何残留路径都不会再弹 KsnOnboard
        try { KsnConfig.markOnboarded(app); } catch (Throwable t) { Log.w(TAG, "markOnboarded: " + t); }

        // 常驻服务（前台服务保活 + 签到循环）。KsnAttach 也会拉，这里是更早的兜底。
        try { KsnMonitorService.start(app); } catch (Throwable t) { Log.w(TAG, "monitor: " + t); }

        // ★ 页面生命周期分发必须在这里也注册一次。
        //
        // 踩过的坑：真机 manifest 里的 Application 是
        //   com.chaoxing.mobile.AppApplication
        // （不是 KsnBoot），smali 补丁在它里面直接调的是 KsnApp.boot()。
        // 而 boot() 原先**只**起监控服务 + 播种配置，不注册 ActivityLifecycleCallbacks；
        // 注册写在 attach() 里，attach() 那条路在真机上没被走到。
        // 结果：答题引擎的页面分发完全不存在 ——
        //   logcat 里只有 "boot done"，没有 "lifecycle registered"，
        //   也没有任何 "INJECT start"，考试/作业页都不注入。
        // 这里补上，并且用同一个 sLifecycleRegistered 标志保证幂等
        // （attach() 那条路也调，重复注册不会出问题但也别重复）。
        try { ensureLifecycle(app); } catch (Throwable t) { Log.e(TAG, "boot ensureLifecycle: " + t); }

        // 结构化日志的 boot 收尾行：带耗时，能从日志直接看出启动有没有变慢。
        // 放在 Log.i("boot done") 之前，让文件里的最后一条就是「启动完成」。
        try { KsnLog.i("proc", "proc.boot.done", "boot " + (System.currentTimeMillis() - t0) + "ms"); }
        catch (Throwable t) { /* 日志失败不影响启动 */ }

        Log.i(TAG, "boot done in " + (System.currentTimeMillis() - t0) + "ms (smali 版)");
    }

    /** 页面生命周期分发的唯一注册入口。幂等。
     *
     *  boot() 与 attach() 都要调它 —— 真机上走的是 boot()（manifest 里的
     *  Application 是 com.chaoxing.mobile.AppApplication，smali 补丁调 boot）。
     *  原先只有 attach() 注册，导致答题引擎的页面分发完全不存在。 */
    private static boolean sLifecycleRegistered = false;
    private static void ensureLifecycle(Application app){
        if (app == null) return;
        synchronized (KsnApp.class) {
            if (sLifecycleRegistered) return;
            sLifecycleRegistered = true;
        }
        try {
            app.registerActivityLifecycleCallbacks(new KsnLifecycle());
            Log.i(TAG, "lifecycle registered");
            try { KsnLog.i("proc", "proc.lifecycle.registered", "lifecycle ok"); }
            catch (Throwable x) { /* 日志失败不影响注册 */ }
        } catch (Throwable t) {
            synchronized (KsnApp.class) { sLifecycleRegistered = false; }
            Log.e(TAG, "register lifecycle fail: " + t);
            try { KsnLog.e("proc", "proc.err", t); } catch (Throwable x) { /* ignore */ }
        }
    }

    /**
     * 页面分发的结构化记录。
     *
     * 为什么 kind 是「分发分支名」而不是 JS 的 pageKind()：
     * 原生这边能确定的是**这个 Activity 被哪条分发路径接走了**（首页/设置/登录/H5），
     * 至于 H5 页里到底是考试还是作业，只有 app.js 的 pageKind() 知道 ——
     * 那一边由 page.kind 事件记录（web 模块）。两个 kind 不混用，免得看日志时对不上。
     */
    private static void logPage(String cls, String kind) {
        try {
            org.json.JSONObject d = new org.json.JSONObject();
            d.put("cls", cls == null ? "" : cls);
            d.put("kind", kind == null ? "" : kind);
            KsnLog.mod("page", "page.resume", null, null, d);
        } catch (Throwable t) { /* ignore */ }
    }

    private static void logPageErr(Throwable t) {
        try {
            org.json.JSONObject d = new org.json.JSONObject();
            d.put("err", t == null ? "" : String.valueOf(t));
            KsnLog.mod("page", "page.err", null, null, d);
        } catch (Throwable x) { /* ignore */ }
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
        try { ensureLifecycle(app); } catch (Throwable t) { Log.e(TAG, "register lifecycle fail: " + t); }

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
                if (isMainTab(cn)) { logPage(cn, "maintab"); KsnAttach.attach(a); return; }

                // B) 官方设置页：挂 KSN 设置行
                if (isGeneralSettings(cn)) { logPage(cn, "settings"); KsnAttach.hookSettings(a); return; }

                // C) 登录页：自动重登（配置开 autoRelogin 才动）
                if (isLogin(cn)) { logPage(cn, "login"); KsnInject.reloginPoll(a); return; }

                // D) H5 容器（考试/作业/随堂练习/讨论）：注入答题引擎 + 桥
                if (isWebApp(cn) || hasHttpWebView(a)) { logPage(cn, "web"); KsnInject.start(a); return; }

                // 到这儿说明四条分发都没接（既不是主 Tab/设置/登录，也不是 H5 容器）。
                // 「进考试页却毫无反应」的第一现场就是它：页面进对了、路由没接住。
                logPage(cn, "none");
            } catch (Throwable t) {
                Log.w(TAG, "onActivityResumed " + a.getClass().getName() + ": " + t);
                logPageErr(t);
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
            try {
                org.json.JSONObject d = new org.json.JSONObject();
                d.put("cls", a.getClass().getName());
                KsnLog.mod("page", "page.destroy", null, null, d);
            } catch (Throwable t) { /* ignore */ }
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
