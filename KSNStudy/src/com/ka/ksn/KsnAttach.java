package com.ka.ksn;
import android.app.Activity;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.FrameLayout;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 用 QWEA0/Liquid-Glass-Android (真·GPU SDF 折射 + 物理色散 + 传感器高光) 替换 学习通 首页 原生 底栏.
 *  app 的 kotlin 被 R8 重命名过 (Function0→m50/a 等), 和 干净 kotlin 库 身份 冲突 →
 *  所以 液态玻璃 库 + 它自己 的 kotlin-stdlib 走 隔离 的 child-first DexClassLoader, 从 assets 抽 dex,
 *  不 碰 app 的 kotlin. 原生 底栏 4 格 隐藏, 液态玻璃 tab bar 挂 decor 底部, 点击 复用 原生 切换.
 *  smali 在 MainTabActivity.onCreate 调 KsnAttach.attach(this). */
public class KsnAttach {
    private static KsnPanel panel;
    private static View tabBar;               // 液态玻璃 bar (隔离 类加载器 里 的 类型, 只 当 View 用)
    private static Activity lastHost;         // 最 近 一 个 宿 主 Activity (外 观 变 更 后 重 挂 玻 璃 条 用)
    private static boolean cfgCbRegistered=false;
    private static boolean boardTriggered=false;  // 首 启 引 导/检 更 只 触 发 一 次
    private static ClassLoader glassLoader;
    private static volatile boolean sLoaderDead=false;   // 玻璃库永久不可用 (降级锁定, 防 30 次重试空转)
    private static final Object glassLock = new Object();

    public static void attach(final Activity a){
        try{
            if(a==null || a.isFinishing()) return;
            lastHost=a;
            registerAppearanceCb(a.getApplicationContext());
            // 同一个 Activity 只挂一条重试链。
            // 原版在 MainTabActivity.onCreate 调一次；本融合版每次 resume 都会进来，
            // 不拦的话每次回前台都多一条 30×1.5s 的重试链，互相抢着 addView。
            synchronized(sAttachGuard){
                if(tabBar!=null && attachedToWindow(tabBar)) return;   // 已经挂好了
                if(!sAttachGuard.add(a)) return;                       // 这个 Activity 已有重试链
            }
            final Activity act=a;
            final android.os.Handler h=new android.os.Handler(android.os.Looper.getMainLooper());
            final int[] tries={0};
            final Runnable retry=new Runnable(){
                @Override public void run(){
                    tries[0]++;
                    boolean ok=false;
                    try{
                        if(tabBar==null && doAttach(act)){ ok=true; }
                        else if(tabBar!=null) ok=true;
                    }catch(Throwable t){}
                    if(ok){
                        synchronized(sAttachGuard){ sAttachGuard.remove(act); }
                        return;
                    }
                    // 玻璃库已判定永久不可用 → 没必要再跑 30 轮（每轮都会重扫视图树）。
                    // 降级模式下原生底栏本来就正常，直接收链。
                    if(sLoaderDead){
                        synchronized(sAttachGuard){ sAttachGuard.remove(act); }
                        return;
                    }
                    if(tries[0]<30){ h.postDelayed(this, 1500); }
                    else { synchronized(sAttachGuard){ sAttachGuard.remove(act); } }
                }
            };
            h.postDelayed(retry, 800);
        }catch(Throwable t){}
    }

    /** 已经挂了重试链的 Activity（身份比较），防止每次 resume 叠一条 */
    private static final java.util.Set<Activity> sAttachGuard=
        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Activity,Boolean>());

    // 浅 色/深 色 跟 随 系 统 切 换 → 宿 主 Activity 会 重 建/重 绘, 旧 玻 璃 条 随 旧 view 树 丢 失, 静 态 tabBar 变 失效.
    // 注 册 应 用 级 外 观 回 调: 一 变 就 清 掉 静 态 并 在 宿 主 上 重 跑 attach, 玻 璃 条 立 刻 重 挂 回 底 部.
    private static void registerAppearanceCb(android.content.Context ctx){
        try{
            synchronized(glassLock){ if(cfgCbRegistered) return; cfgCbRegistered=true; }
            final android.content.ComponentCallbacks cb=new android.content.ComponentCallbacks(){
                @Override public void onConfigurationChanged(android.content.res.Configuration c){
                    android.util.Log.i("KSN","外 观 变 更 (浅/深 色), 重 挂 玻 璃 条");
                    try{ tabBar=null; }catch(Throwable t){}
                    final Activity hh=lastHost;
                    if(hh==null || hh.isFinishing()) return;
                    hh.runOnUiThread(new Runnable(){ @Override public void run(){
                        if(hh.isFinishing() || hh.isDestroyed()){ android.util.Log.i("KSN","宿 主 已 析 构, 等 下 次 attach"); return; }
                        attach(hh);
                    }});
                }
                @Override public void onLowMemory(){}
            };
            ctx.getApplicationContext().registerComponentCallbacks(cb);
        }catch(Throwable t){ android.util.Log.w("KSN","registerAppearanceCb: "+t); }
    }

    // 判 断 静 态 tabBar 是 否 仍 挂 在 存 活 窗 口 里 (false = 外 观/宿 主 变 更 后 已 丢 失, 需 重 建)
    private static boolean attachedToWindow(View v){
        try{ return v!=null && v.isAttachedToWindow(); }catch(Throwable t){ return v!=null; }
    }

    // @return true 挂 成功
    private static boolean doAttach(Activity a){
        try{
            try{ com.ka.ksn.KsnConfig.seedFromAssets(a.getApplicationContext()); }catch(Throwable t){}   // 首 启 播 种 烧 录 配 置
            // KSN 首 启 引 导 / 自 主 更 新 (只 触 发 一 次): 未 完 成 引 导 → 弹 KsnOnboard; 已 完 成 → 检 测 我 的 GitHub release
            if(!boardTriggered){
                boardTriggered=true;
                final Activity ha=a;
                a.runOnUiThread(new Runnable(){ @Override public void run(){
                    try{
                        if(!com.ka.ksn.KsnUpdater.isOnboarded(ha)){
                            android.content.Intent i=new android.content.Intent(ha, com.ka.ksn.KsnOnboard.class);
                            ha.startActivity(i);
                        } else {
                            com.ka.ksn.KsnUpdater.check(ha);
                        }
                    }catch(Throwable t){ android.util.Log.w("KSN","onboard/update trigger: "+t); }
                }});
            }
            if(tabBar!=null && !attachedToWindow(tabBar)){ android.util.Log.i("KSN","tabBar 已 离 树 (外 观/宿 主 变 更?), 清 除 重 建"); tabBar=null; }
            if(tabBar!=null) return true;
            View decor=a.getWindow().getDecorView();
            if(decor==null || decor.getHeight()<=0){ android.util.Log.i("KSN","doAttach: decor not ready, wait"); return false; }
            ViewGroup root=(ViewGroup)decor;

            // 1) 找 原生 底栏: 优先 锚 TabWidget (id=android:id/tabs), 否则 通用 底部 行
            final int H=root.getHeight();
            final ViewGroup tabRow=findTabRow(root, H);
            if(tabRow==null){ android.util.Log.i("KSN","doAttach: 底栏 行 未 找到, retry"); return false; }
            // 行内 的 tab 格 (按 x 排序, 过滤 掉 非 tab 的 装饰)
            final ArrayList<View> tabs=new ArrayList<View>();
            for(int i=0;i<tabRow.getChildCount();i++){
                View c=tabRow.getChildAt(i);
                if(c!=null && c.getVisibility()==View.VISIBLE && c.getWidth()>0) tabs.add(c);
            }
            Collections.sort(tabs, new java.util.Comparator<View>(){
                @Override public int compare(View x, View y){ return Integer.compare(x.getLeft(), y.getLeft()); }
            });
            if(tabs.size()<2){ android.util.Log.i("KSN","doAttach: 底栏 格="+tabs.size()+" (<2), retry"); return false; }

            // 2) 读 原生 tab 的 文字 标签
            ArrayList<String> labels=new ArrayList<String>();
            for(int i=0;i<tabs.size();i++) labels.add(tabLabel(tabs.get(i)));
            // 玻璃 条 显示 全部 原生 tab (含 "我"/"我的" 切 账号 那 格); KSN 走 官方 设置 页, 不 占 玻璃 槽
            ArrayList<Integer> shownIdx=new ArrayList<Integer>();
            for(int i=0;i<tabs.size();i++){ shownIdx.add(i); }
            android.util.Log.i("KSN","doAttach: native="+labels+" shown="+shownIdx+" (含 我)");

            // 3) 先建玻璃条，**成功之后**才隐藏原生底栏。
            //    顺序很关键：原来先 setVisibility(INVISIBLE) 再建，一旦玻璃条起不来
            //    （液态玻璃库 lg.dex 不在 assets 里 → ClassNotFoundException LiquidGlassTabBar），
            //    原生底栏已经被藏、替代品又没有 → 首页底栏整条消失。真机实测就是这样。
            //    现在改成「建不出来就原样保留原生底栏」，纯降级，绝不让 UI 缺一块。
            if(!ensureGlassLoader(a)){ android.util.Log.i("KSN","doAttach: glass loader 未就绪, 保留原生底栏"); return false; }
            View built=buildGlassTabBar(a, tabs, labels, shownIdx);
            if(built==null){ android.util.Log.i("KSN","doAttach: buildGlassTabBar 失败, 保留原生底栏"); return false; }
            tabBar=built;

            // 3.1) 玻璃条就绪 → 才隐藏原生底栏 (INVISIBLE 保占位, 布局不跳) — 整行藏掉
            tabRow.setVisibility(View.INVISIBLE);

            // 4) 放到 原生 底栏 位置 (底部 居中), 挂到 窗口 根 (全屏 FrameLayout)
            //    高度 = max(原生 底栏 高度, 84dp): 原生 底栏 太矮 会 把 10sp 标签 挤 成 8px 看不见,
            //    84dp 给 图标(26dp)+ 标签(10sp) 留足 空间
            int barH=Math.max((tabRow.getHeight()>0)?tabRow.getHeight():0, dp(a,84));
            // 玻璃条 自身 底 色: 浅 灰 (匹配 页面 底), 不 再 透 黑; pill/玻璃 本体 叠 在 上面
            try{ tabBar.setBackgroundColor(0xFFF5F6F8); }catch(Throwable t){}
            // 原生 底栏 容器 也 设 浅 (不 透 黑)
            try{
                ViewParent pv=tabRow.getParent();
                if(pv instanceof View){ ((View)pv).setBackgroundColor(0xFFF5F6F8); }
            }catch(Throwable t){}
            ViewGroup host=root;
            // 底部要留出「系统导航条/手势条」的高度，否则真机上玻璃条会被导航条压住、点不到。
            // Android 10+ 全面屏手势下这块能到 20~40dp，原来固定 gravity=BOTTOM 正好被吃掉。
            int navH = navBarHeight(a);
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, barH);
            lp.gravity=0x50;          // View.BOTTOM
            lp.bottomMargin = navH;   // 抬到导航条之上，不再被遮
            if(host instanceof FrameLayout){ host.addView(tabBar, lp); }
            else {
                ViewGroup.MarginLayoutParams mlp=new ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, barH);
                mlp.bottomMargin = navH;
                host.addView(tabBar, mlp);
            }
            tabBar.bringToFront();
            // 底部 系统 导航条 (手势 pill) 背景 设 浅 → 最 底 不 再 发黑, 跟 玻璃条 融 合
            try{ a.getWindow().setNavigationBarColor(0xFFF5F6F8); }catch(Throwable t){}
            android.util.Log.i("KSN","doAttach: glass tabBar ADDED host="+host.getClass().getSimpleName()
                    +" barH="+barH+" navH="+navH);
            // 自动 签到: 开 着 就 启动 时 补 签到 (后台 线程 跑, 不 挡 UI)
            try{
                if(com.ka.ksn.KsnAgnes.load(a).autoSign){
                    final android.content.Context cc=a;
                    new Thread(new Runnable(){ public void run(){ com.ka.ksn.KsnSign.signAll(cc); } }).start();
                    android.util.Log.i("KSN","autoSign triggered on launch");
                }
            }catch(Throwable t){}
            // 常驻 监测 服务 (学 微信: 退 后台 也 在, 系统 级 提 醒)
            try{ com.ka.ksn.KsnMonitorService.start(a); }catch(Throwable t){}
            return true;
        }catch(Throwable t){ logChain("doAttach fail", t); return false; }
    }

    // ============ 隔离 类加载器: 真·定义 加载器 自己 就 是 child-first ============
    // (ART 对 dex 内部 类 引用 走 的 是 定义 它 的 加载器; 必须 让 那个 DexClassLoader 本身
    //  对 kotlin/com.example 优先 查 自己 dex, 而不是 先 问 app 的 R8 parent)
    static class OwnDex extends dalvik.system.DexClassLoader{
        OwnDex(String dexPath, String libPath, ClassLoader parent, File tmp){
            super(dexPath, tmp.getAbsolutePath(), libPath, parent);
        }
        private static boolean childFirst(String n){
            return n.startsWith("kotlin") || n.startsWith("com.example") || n.startsWith("kotlinx");
        }
        @Override public synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException{
            Class<?> c=findLoadedClass(name);
            if(c!=null) return c;
            if(childFirst(name)){
                try{ c=findClass(name); }catch(ClassNotFoundException e){}
            }
            if(c==null){
                try{ c=getParent().loadClass(name); }
                catch(ClassNotFoundException e){
                    if(childFirst(name)){ c=findClass(name); }
                    else throw e;
                }
            }
            if(resolve) resolveClass(c);
            return c;
        }
    }

    private static boolean ensureGlassLoader(Context ctx){
        if(glassLoader!=null) return true;
        // BUGFIX(降级空转): 液态玻璃 dex 缺失是**永久性**失败，不是「还没准备好」。
        // 原实现在这里失败后 glassLoader 永远为 null，于是每次 retry 都会重走
        // writeAsset(抛 FNFE) → new DexClassLoader → loadClass 抛 CNFE，30 次全打一遍堆栈
        // （模拟器实测刷了 30 条 buildGlassTabBar 异常栈）。用 sLoaderDead 记住
        // 「本次运行没有玻璃库」，后续 retry 直接短路降级，日志只留一条。
        if(sLoaderDead) return false;
        synchronized(glassLock){
            if(glassLoader!=null) return true;
            if(sLoaderDead) return false;
            try{
                File dir=new File(ctx.getFilesDir(),"ksn"); dir.mkdirs();
                File lgF=new File(dir,"lg.dex");
                File ksF=new File(dir,"ks-stdlib.dex");
                long lgSz=lgF.length(), ksSz=ksF.length();
                if(lgSz<=0 || ksSz<=0){
                    writeAsset(ctx,"ksn/lg.dex", lgF, lgSz>0?lgSz:-1);
                    writeAsset(ctx,"ksn/ks-stdlib.dex", ksF, ksSz>0?ksSz:-1);
                }
                String libPath=ctx.getApplicationInfo().nativeLibraryDir;   // /data/app/.../lib/arm64 (含 libnativegauss.so)
                String dexPath=lgF.getAbsolutePath()+":"+ksF.getAbsolutePath();
                ClassLoader parent=KsnAttach.class.getClassLoader();
                glassLoader=new OwnDex(dexPath, libPath, parent, dir);
                // 冒烟: 关键类 能 解析
                glassLoader.loadClass("kotlin.jvm.internal.Intrinsics");
                glassLoader.loadClass("com.example.liquidglass.LiquidGlassTabBar");
                android.util.Log.i("KSN","glass loader ready: dex="+dexPath+" lib="+libPath);
                return true;
            }catch(Throwable t){
                // 永久失败: 标记死掉，后续 retry 不再重试（否则 30×1.5s 每轮都刷堆栈）
                sLoaderDead=true;
                glassLoader=null;
                android.util.Log.e("KSN","ensureGlassLoader fail (玻璃库不可用 → 本次运行永久降级, 保留原生底栏): "+t);
                return false;
            }
        }
    }

    // ============ 液 态 玻 璃 卡 (GitHub QWEA0/Liquid-Glass-Android 的 LiquidGlassView, 反 射 造) ============
    // heavy=true → hero/品 牌 卡: 全 效 果 (背 景 模 糊 + 色 散 + 边 高 光 + 传 感 器 实 时 反 光)
    // heavy=false → 普通 设 置 卡: 轻 量 玻 璃 (模 糊 + 边 高 光 + 浅 蓝 tint), 保 滑 动 流 畅
    public static View glassCard(Activity a, int radiusPx, boolean heavy){
        if(a==null || !ensureGlassLoader(a)) return null;
        try{
            Class<?> vCls=glassLoader.loadClass("com.example.liquidglass.LiquidGlassView");
            Object v=vCls.getConstructor(Context.class).newInstance(a);
            setM(vCls,v,"setCornerRadius",float.class,(float)radiusPx);
            setM(vCls,v,"setEnableShadow",boolean.class,Boolean.FALSE);
            setM(vCls,v,"setEnableBackdropBlur",boolean.class,Boolean.TRUE);
            setM(vCls,v,"setEnableEdgeHighlight",boolean.class,Boolean.TRUE);
            setM(vCls,v,"setEnableChromaticAberration",boolean.class,Boolean.TRUE);
            setM(vCls,v,"setEnableChromaticDispersion",boolean.class,Boolean.TRUE);
            setM(vCls,v,"setAdaptiveLensScale",boolean.class,Boolean.TRUE);
            setM(vCls,v,"setEnableOptimizedCapture",boolean.class,Boolean.TRUE);
            // 精 髓 参 数 (拉 猛): 强 边 高 光 + 强 色 散 折 射 + 色 像 差
            setM(vCls,v,"setBlurAmount",float.class, heavy?26f:18f);
            setM(vCls,v,"setEdgeHighlightBorderWidth",float.class, heavy?5f:3f);
            setM(vCls,v,"setEdgeHighlightOpacity",float.class, heavy?0.95f:0.8f);
            setM(vCls,v,"setAberrationIntensity",float.class, heavy?1.1f:0.7f);
            setM(vCls,v,"setDispersionStrength",float.class, heavy?22f:14f);
            setM(vCls,v,"setDispersionThickness",float.class, heavy?16f:10f);
            setM(vCls,v,"setDispersionFactor",float.class, heavy?2.5f:1.5f);
            if(heavy){ setM(vCls,v,"setEnableSensorHighlight",boolean.class,Boolean.TRUE); setM(vCls,v,"setEnableAdaptiveTint",boolean.class,Boolean.TRUE); }
            // 浅 蓝 透 明 玻 璃 tint (低 强 度 → 透, 折 射 才 看 得 见)
            try{ vCls.getMethod("setGlassTint",int.class,float.class).invoke(v, 0xFFE4F0FF, heavy?0.5f:0.58f); }
            catch(Throwable t){ try{ vCls.getMethod("setGlassTint",int.class).invoke(v, 0xCCE4F0FF); }catch(Throwable t2){} }
            // 喂 有 层 次 的 浅 蓝 渐 变 背 景 (顶 亮→中 浅 蓝→底 稍 深) → 折 射/光 泽 可 见, 还 是 库 的 渲 染
            try{
                android.graphics.Bitmap bg=lightBlueBackdrop();
                Object cap=newBackdropFn(bg);
                if(cap!=null) vCls.getMethod("setCustomBackdropCapture", glassLoader.loadClass("kotlin.jvm.functions.Function1")).invoke(v, cap);
            }catch(Throwable t){}
            return (View)v;
        }catch(Throwable t){ android.util.Log.w("KSN","glassCard fail: "+t); return null; }
    }
    private static void setM(Class<?> c, Object o, String n, Class<?> p, Object v){
        try{ c.getMethod(n,p).invoke(o,v); }catch(Throwable t){}
    }
    /** 浅 蓝 玻 璃 背 景 图 (浅 蓝 渐 变), 喂 给 LiquidGlassView 代 替 抓 取 的 暗 窗 口 背 景. */
    private static android.graphics.Bitmap lightBlueBackdrop(){
        int s=512; android.graphics.Bitmap b=android.graphics.Bitmap.createBitmap(s,s,android.graphics.Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c=new android.graphics.Canvas(b);
        android.graphics.Paint p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0,0,0,s, new int[]{0xFFF7FBFF, 0xFFCFE4FF, 0xFFA8C6F0}, new float[]{0f,0.55f,1f}, android.graphics.Shader.TileMode.CLAMP));
        c.drawRect(0,0,s,s,p);
        return b;
    }
    /** kotlin Function1<RectF,Bitmap> 代 理 → 恒 返 回 那 张 浅 蓝 图. */
    private static Object newBackdropFn(final android.graphics.Bitmap bmp){
        try{
            Class<?> fn1=glassLoader.loadClass("kotlin.jvm.functions.Function1");
            java.lang.reflect.InvocationHandler h=new java.lang.reflect.InvocationHandler(){
                @Override public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] a){
                    String n=m.getName();
                    if("invoke".equals(n)) return bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, false);   // 每 次 新 副 本 (库 会 回 收 返 回 值)
                    if("hashCode".equals(n)) return System.identityHashCode(proxy);
                    if("equals".equals(n)) return proxy==a[0];
                    if("toString".equals(n)) return "KsnBackdrop";
                    return null;
                }
            };
            return java.lang.reflect.Proxy.newProxyInstance(glassLoader, new Class[]{fn1}, h);
        }catch(Throwable t){ return null; }
    }
    // 只 在 目标 文件 空 时 才 抽 (避免 每次 覆盖)
    private static void writeAsset(Context ctx, String asset, File dst, long need){
        try{
            if(need>0 && dst.length()>=need) return;
            InputStream is=ctx.getAssets().open(asset);
            OutputStream os=new FileOutputStream(dst);
            byte[] buf=new byte[65536]; int r;
            while((r=is.read(buf))>0) os.write(buf,0,r);
            os.close(); is.close();
            android.util.Log.i("KSN","asset "+asset+" → "+dst.getName()+" "+dst.length()+"B");
        }catch(Throwable t){ android.util.Log.e("KSN","writeAsset "+asset+" fail: "+t); }
    }

    // ============ 反射 建 液态玻璃 tab bar (隔离 类 不 能 直接 写 类型, 全 走 反射) ============
    // shownIdx = 要 显示 的 原生 tab 在 tabs 里 的 下标 (已 删 掉 "我"/"我的")
    private static View buildGlassTabBar(final Activity a, final ArrayList<View> tabs, final List<String> labels, final List<Integer> shownIdx){
        try{
            Class<?> tabCls=glassLoader.loadClass("com.example.liquidglass.LiquidGlassTabBar");
            Object tabBarInst=tabCls.getConstructor(Context.class).newInstance(a);

            // TabItem(CharSequence, Drawable) — 建 全部 原生 tab (首页/消息/笔记/我)
            Class<?> itemCls=glassLoader.loadClass("com.example.liquidglass.LiquidGlassTabBar$TabItem");
            java.lang.reflect.Constructor itemCtor=itemCls.getConstructor(CharSequence.class, Drawable.class);
            List<Object> items=new ArrayList<Object>();
            for(int si=0;si<shownIdx.size();si++){
                int ni=shownIdx.get(si);
                items.add(itemCtor.newInstance(labels.get(ni), tabIcon(a,ni)));
            }

            tabCls.getMethod("setTabs", List.class).invoke(tabBarInst, items);
            setInt(tabCls, tabBarInst, "setSelectedTintColor", 0xFF3A86FF);

            // 清 透 不 发 黑: 库 的 玻璃 基 底 + 背 景 捕 获 偏 暗 (decor 挂 法 采 到 黑 底), 低 透 明 会 露 黑。
            // 所以 用 较高 的 浅 白 tint (85%) 盖 住 暗 基 底 → 浅 色 磨砂; 开 折射/色散 保留 "液态" 光 感;
            // 标签 深 色 (overLightAppearance=true) 保 可读; 玻璃 底 色 + 系统 导航条 都 设 浅。
            try{ tabCls.getMethod("setEnableBackdropBlur", boolean.class).invoke(tabBarInst, Boolean.TRUE); }catch(Throwable t){}
            try{ tabCls.getMethod("setEnableChromaticAberration", boolean.class).invoke(tabBarInst, Boolean.TRUE); }catch(Throwable t){}
            try{ tabCls.getMethod("setEnableChromaticDispersion", boolean.class).invoke(tabBarInst, Boolean.TRUE); }catch(Throwable t){}
            try{ tabCls.getMethod("setEnableShadow", boolean.class).invoke(tabBarInst, Boolean.FALSE); }catch(Throwable t){}
            try{ tabCls.getMethod("setEnableEdgeHighlight", boolean.class).invoke(tabBarInst, Boolean.TRUE); }catch(Throwable t){}
            try{ tabCls.getMethod("setGlassTint", int.class, float.class).invoke(tabBarInst, 0xFFFFFFFF, 0.85f); }catch(Throwable t){}
            // 标签 深 色 (浅 玻璃 上 读得 清)
            try{
                java.lang.reflect.Field f=tabCls.getDeclaredField("overLightAppearance");
                f.setAccessible(true); f.set(tabBarInst, true);
                java.lang.reflect.Method m=tabCls.getDeclaredMethod("updateTabStyles");
                m.setAccessible(true); m.invoke(tabBarInst);
            }catch(Throwable t){}

            // 点击 回调: setOnTabSelected(Function1<Integer,Unit>)
            Object unit=null;
            try{ unit=glassLoader.loadClass("kotlin.Unit").getField("INSTANCE").get(null); }catch(Throwable t){}
            final Object unitFinal=unit;
            Class<?> fn1=glassLoader.loadClass("kotlin.jvm.functions.Function1");
            InvocationHandler handler=new InvocationHandler(){
                @Override public Object invoke(Object proxy, Method m, Object[] args){
                    String n=m.getName();
                    if("invoke".equals(n) && args!=null && args.length==1 && args[0] instanceof Integer){
                        int pos=(Integer)args[0];
                        onGlassTab(pos, a, shownIdx);
                        return unitFinal!=null?unitFinal:Boolean.valueOf(false);
                    }
                    if("hashCode".equals(n)) return System.identityHashCode(proxy);
                    if("equals".equals(n)) return proxy==(args!=null?args[0]:null);
                    if("toString".equals(n)) return "KsnGlassTabCallback";
                    return null;
                }
            };
            Object cb=Proxy.newProxyInstance(glassLoader, new Class[]{fn1}, handler);
            tabCls.getMethod("setOnTabSelected", fn1).invoke(tabBarInst, cb);

            setInt(tabCls, tabBarInst, "setSelectedIndex", 0);
            android.util.Log.i("KSN","glass tabBar built: "+shownIdx.size()+" items (含 我)");
            return (View)tabBarInst;
        }catch(Throwable t){ logChain("buildGlassTabBar", t); return null; }
    }

    // pos = 玻璃 条 显示 位 置; shownIdx[pos] = 对应 原生 tab 下标 (全部 原生, 含 我)
    private static void onGlassTab(int pos, Activity a, List<Integer> shownIdx){
        try{
            if(pos>=0 && pos<shownIdx.size()){ switchTab(a, shownIdx.get(pos)); }
        }catch(Throwable t){}
    }

    // KSN 槽 / 设置 行 → 打开 整合 进 官方 设置 的 KSN 智能答题 页
    public static void openSettings(Context c){
        try{
            android.content.Intent i=new android.content.Intent(c, com.ka.ksn.KsnSettingsActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
            android.util.Log.i("KSN","openSettings → KsnSettingsActivity");
        }catch(Throwable t){ android.util.Log.w("KSN","openSettings fail: "+t); }
    }

    // 在 官方 设置 页 (GeneralSettingsActivity) 挂 KSN 行 点击 → KsnSettingsActivity
    public static void hookSettings(Activity a){
        try{
            int id=a.getResources().getIdentifier("item_ksn_ai", "id", a.getPackageName());
            if(id<=0){
                // 本融合包的学通官方设置页没有 item_ksn_ai 这个资源 id（那是原作者在自己 APK 里加的）。
                // 退一步：往页面右下角挂一个小的常驻入口，点它进 KSN 设置。
                injectSettingsEntry(a);
            } else {
                View row=a.findViewById(id);
                if(row!=null){
                    row.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ openSettings(a); } });
                    android.util.Log.i("KSN","hookSettings: KSN 行 已 挂 接");
                } else {
                    injectSettingsEntry(a);
                }
            }
            // 关 于 页 KSN 更 新 面 板: 隐 藏 学 习通 自 带 "更 新 下 载" 卡 (二 维 码+链 接), 同 位 置 插 我 的 一 键 下 载/安 装 面 板
            try{ a.getWindow().getDecorView().post(new Runnable(){ @Override public void run(){ KsnUpdater.aboutPanel(a); } }); }catch(Throwable t){}
        }catch(Throwable t){ android.util.Log.w("KSN","hookSettings fail: "+t); }
    }

    /** 在官方设置页右下角挂一个「KSN」小入口按钮（资源 id 方案不可用时的兜底）。
     *  本融合包的学通设置页没有 item_ksn_ai 这个资源 id（那是原作者在自己 APK 里加的），
     *  所以这里挂一个常驻小按钮，点了进 KSN 设置页。只挂一次，半透明，不挡表单。 */
    private static void injectSettingsEntry(final Activity a){
        try{
            if(a==null) return;
            final ViewGroup root=(ViewGroup)a.getWindow().getDecorView();
            final Object tagKey="ksn_entry_btn";
            if(root.findViewWithTag(tagKey)!=null) return;      // 已挂过
            android.widget.TextView btn=new android.widget.TextView(a);
            btn.setText("KSN");
            btn.setTextSize(13);
            btn.setTextColor(0xFFFFFFFF);
            btn.setGravity(android.view.Gravity.CENTER);
            android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xCC3A86FF);
            bg.setCornerRadius(dp(a,22));
            btn.setBackground(bg);
            btn.setTag(tagKey);
            btn.setOnClickListener(new View.OnClickListener(){
                @Override public void onClick(View v){ openSettings(a); }
            });
            FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(dp(a,58), dp(a,44));
            lp.gravity=android.view.Gravity.BOTTOM|android.view.Gravity.END;
            lp.bottomMargin=dp(a,96);
            lp.rightMargin=dp(a,18);
            root.addView(btn, lp);
            btn.bringToFront();
            android.util.Log.i("KSN","hookSettings: 已挂兜底 KSN 入口按钮(设置页右下角)");
        }catch(Throwable t){ android.util.Log.w("KSN","injectSettingsEntry fail: "+t); }
    }

    // 关 于 页 = AboutFragment (SettingsActivity 里 的 tab) → smali 在 onViewCreated 里 传 片 段 根 视 图 调 这:
    public static void hookAboutView(View v){
        try{
            if(v==null) return;
            final android.content.Context c=v.getContext();
            v.postDelayed(new Runnable(){ @Override public void run(){
                try{
                    android.content.Context cc=v.getContext();
                    Activity act=(cc instanceof Activity)?(Activity)cc:null;
                    if(act!=null) KsnUpdater.aboutPanelOnView(act, v);
                }catch(Throwable t){}
            } }, 300);
            android.util.Log.i("KSN","hookAboutView: 关 于 片 段 根 视 图 已 挂 接 ctx="+(c==null?"?":c.getClass().getName()));
        }catch(Throwable t){ android.util.Log.w("KSN","hookAboutView fail: "+t); }
    }

    // app 的 底栏 是 FragmentTabHost (com.fanzhou.widget, 继承 TabHost) → setCurrentTab(i) 切 页
    private static void switchTab(Activity a, int nativeIdx){
        try{
            View host=a.findViewById(android.R.id.tabhost);
            if(host!=null){
                host.getClass().getMethod("setCurrentTab", int.class).invoke(host, nativeIdx);
                android.util.Log.i("KSN","switchTab → "+nativeIdx+" via "+host.getClass().getName());
                return;
            }
        }catch(Throwable t){ android.util.Log.w("KSN","switchTab tabhost fail: "+t); }
    }

    // 找 int/Integer setter 并 设 值 (Kotlin Int? 可能 是 Integer)
    private static void setInt(Class<?> cls, Object obj, String setter, int val){
        try{
            try{ cls.getMethod(setter, int.class).invoke(obj, val); return; }catch(Throwable t){}
            try{ cls.getMethod(setter, Integer.class).invoke(obj, Integer.valueOf(val)); return; }catch(Throwable t){}
            try{ cls.getMethod(setter, java.lang.Long.class).invoke(obj, Long.valueOf(val)); }catch(Throwable t){}
        }catch(Throwable t){}
    }

    // ============ 原生 tab 工具 ============
    // "我"/"我的"/"Me"/"Profile" → 不 放 进 玻璃 条
    private static boolean isMeTab(String label){
        if(label==null) return false;
        String s=label.trim();
        return s.equals("我")||s.equals("我的")||s.equalsIgnoreCase("me")||s.equalsIgnoreCase("profile")||s.equals("我的页");
    }

    private static String tabLabel(View tab){
        try{
            if(tab instanceof ViewGroup){
                ViewGroup g=(ViewGroup)tab;
                for(int i=0;i<g.getChildCount();i++){
                    View c=g.getChildAt(i);
                    if(c instanceof android.widget.TextView){
                        android.widget.TextView tv=(android.widget.TextView)c;
                        if(tv.getText()!=null && tv.getText().length()>0) return tv.getText().toString();
                    }
                }
            }
            if(tab instanceof android.widget.TextView && ((android.widget.TextView)tab).getText()!=null
               && ((android.widget.TextView)tab).getText().length()>0){
                return ((android.widget.TextView)tab).getText().toString();
            }
        }catch(Throwable t){}
        return "TAB";
    }

    private static Drawable tabIcon(Context c, int idx){
        String[] names={"main_tab_bottom_selected","tab_course_selected","tab_find_normal","ic_tab_my_selected"};
        try{
            if(idx<names.length){
                int id=c.getResources().getIdentifier(names[idx], "drawable", c.getPackageName());
                if(id>0){ Drawable d=c.getResources().getDrawable(id); if(d!=null) return d; }
            }
        }catch(Throwable t){}
        return null;
    }

    private static Drawable ksnIcon(Context c){
        try{
            int s=dp(c,28);
            Bitmap b=Bitmap.createBitmap(s,s,Bitmap.Config.ARGB_8888);
            Canvas cv=new Canvas(b);
            android.graphics.Paint p=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            p.setColor(0x553A86FF); cv.drawCircle(s/2f,s/2f,s/2f-2,p);
            p.setColor(0xFFFFFFFF); p.setTextSize(s*0.6f); p.setTextAlign(android.graphics.Paint.Align.CENTER);
            cv.drawText("K", s/2f, s/2f+s*0.22f, p);
            return new android.graphics.drawable.BitmapDrawable(c.getResources(), b);
        }catch(Throwable t){ return null; }
    }

    private static ViewGroup findTabRow(View root, int H){
        ViewGroup tw=findTabWidget(root);
        if(tw!=null) return tw;
        final int cut=(int)(H*0.84f);
        java.util.Deque<View> q=new java.util.ArrayDeque<View>();
        q.add(root);
        while(!q.isEmpty()){
            View v=q.pop();
            if(v instanceof ViewGroup){
                ViewGroup g=(ViewGroup)v;
                int bottomKids=0, visKids=0;
                for(int i=0;i<g.getChildCount();i++){
                    View c=g.getChildAt(i);
                    if(c==null) continue;
                    if(c.getVisibility()!=View.VISIBLE || c.getWidth()<=0) continue;
                    visKids++;
                    if(c.getTop()>=cut) bottomKids++;
                }
                if(visKids>=3 && bottomKids>=3 && bottomKids==visKids) return g;
                for(int i=0;i<g.getChildCount();i++){
                    View c=g.getChildAt(i);
                    if(c instanceof ViewGroup) q.add(c);
                }
            }
        }
        return null;
    }

    private static ViewGroup findTabWidget(View root){
        java.util.Deque<View> q=new java.util.ArrayDeque<View>();
        q.add(root);
        while(!q.isEmpty()){
            View v=q.pop();
            if(v instanceof ViewGroup){
                ViewGroup g=(ViewGroup)v;
                if(v.getClass().getName().contains("TabWidget") && g.getChildCount()>=3) return g;
                for(int i=0;i<g.getChildCount();i++){
                    View c=g.getChildAt(i);
                    if(c instanceof ViewGroup) q.add(c);
                }
            }
        }
        return null;
    }

    private static void tapView(View v){
        try{
            if(v==null) return;
            View target=findClickable(v);
            if(target!=null && target.isClickable()){ target.performClick(); return; }
            View tv=(target!=null)?target:v;
            float cx=tv.getWidth()/2f, cy=tv.getHeight()/2f;
            long now=android.os.SystemClock.uptimeMillis();
            android.view.MotionEvent down=android.view.MotionEvent.obtain(now,now,android.view.MotionEvent.ACTION_DOWN,cx,cy,0);
            android.view.MotionEvent up=android.view.MotionEvent.obtain(now+80,now+80,android.view.MotionEvent.ACTION_UP,cx,cy,0);
            tv.dispatchTouchEvent(down); tv.dispatchTouchEvent(up);
            down.recycle(); up.recycle();
        }catch(Throwable t){}
    }
    private static View findClickable(View v){
        if(v==null) return null;
        if(v.isClickable()) return v;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++){ View r=findClickable(g.getChildAt(i)); if(r!=null) return r; }
        }
        return null;
    }

    private static int dp(Context c, int v){ return (int)(v*c.getResources().getDisplayMetrics().density); }

    /** 系统导航条/手势条高度(px)。取不到就退回估算值，保证底栏不会被压住。
     *  优先级：WindowInsets 真实值 → 资源 navigation_bar_height → 手势模式下估 24dp。 */
    static int navBarHeight(Activity a){
        try{
            if(android.os.Build.VERSION.SDK_INT>=23){
                android.view.WindowInsets ins=a.getWindow().getDecorView().getRootWindowInsets();
                if(ins!=null){
                    int h=ins.getSystemWindowInsetBottom();
                    if(h>0) return h;
                }
            }
        }catch(Throwable t){}
        try{
            android.content.res.Resources r=a.getResources();
            int id=r.getIdentifier("navigation_bar_height","dimen","android");
            if(id>0){ int h=r.getDimensionPixelSize(id); if(h>0) return h; }
        }catch(Throwable t){}
        // 估计值：三键导航 ~48dp，手势导航 ~24dp
        try{
            boolean gesture = android.os.Build.VERSION.SDK_INT>=29;
            return dp(a, gesture?24:48);
        }catch(Throwable t){ return 0; }
    }

    public static void openPanel(Context c){
        try{
            if(!(c instanceof Activity)) return;
            Activity a=(Activity)c;
            if(panel!=null){
                ViewParent pp=panel.getParent();
                if(pp!=null && pp instanceof ViewGroup) ((ViewGroup)pp).removeView(panel);
                panel=null;
            }
            panel=new KsnPanel(a);
            View content=a.findViewById(android.R.id.content);
            if(content instanceof ViewGroup) ((ViewGroup)content).addView(panel, new FrameLayout.LayoutParams(-1,-1));
        }catch(Throwable t){}
    }
    public static void closePanel(Context c){
        try{
            if(panel==null) return;
            ViewParent pp=panel.getParent();
            if(pp!=null && pp instanceof ViewGroup) ((ViewGroup)pp).removeView(panel);
            panel=null;
        }catch(Throwable t){}
    }

    private static void logChain(String tag, Throwable t){
        try{
            StringBuilder sb=new StringBuilder();
            sb.append(tag).append(": ").append(android.util.Log.getStackTraceString(t));
            for(int i=0;i<2 && t.getCause()!=null;i++){ sb.append(" | cause=").append(t.getCause()); t=t.getCause(); }
            android.util.Log.e("KSN", sb.toString());
        }catch(Throwable x){ android.util.Log.e("KSN", tag+": "+x); }
    }
}
