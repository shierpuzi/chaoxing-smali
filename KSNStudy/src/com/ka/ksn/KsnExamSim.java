package com.ka.ksn;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.widget.Toast;

/**
 * 模拟进入考试页 —— 在没有真实考试可用时，也要能测考试页。
 *
 * 为什么需要它
 * ------------
 * 真实考试一场就没了，考完或被测试消耗掉之后，就没有「考试页」可测。
 * 但 KSN 的答题逻辑必须能在考试页上验证，不能等老师下发新考试。
 *
 * 三条路，从稳到野
 * ----------------
 * 1) jumpViewer —— **最接近真实**。
 *    App 里所有 H5 页都跑在 WebAppViewerActivity / WebAppCommonViewer 里。
 *    这两个 Activity 在 AndroidManifest 里是 exported=false，`am start` 从
 *    shell 起不来；但 KSN 与 App 同进程、同 UID，**在进程内 startActivity
 *    不受 exported 限制**。所以这里直接把「考试页 URL」塞进客户端自己的
 *    WebView 容器，走的正是真实考试页那条渲染路径。
 *
 * 2) jumpBrowser —— 用系统浏览器打开。
 *    只验证「页面本身长什么样」，不经过学习通的 WebView，所以 KSN 不会注入。
 *    适合肉眼比对结构，不适合验证自动答题。
 *
 * 3) 配合 hosts —— 让真考试 URL 落到本地页面。
 *    考试页 URL 的 host 是 mooc1-api.chaoxing.com。改 hosts 指到本机后，
 *    在 App 里正常点进考试，加载的就是本地复现页。这条最真实（客户端完全
 *    走自己的流程），但需要 root。
 *    → 见 {@link #hostsHint()}
 *
 * 注意
 * ----
 * 注入条件是 WebView URL 以 http 开头（KsnInject.processWebView 里的硬判断），
 * 所以本地复现页必须走 http，不能用 file://。
 */
public final class KsnExamSim {

    private static final String TAG = "KSN-SIM";

    /** 系统浏览器里能打开的入口（也是 hosts 方案下真考试 URL 的形状）。 */
    public static final String EXAM_URL =
            "http://127.0.0.1:8791/exam-ans/exam/test/reVersionTestStartNew?bind=touch";

    private KsnExamSim(){}

    /**
     * 在进程内启动客户端自己的 WebView 容器去加载 url。
     *
     * 依次尝试几个已知的 H5 容器。哪个能起来用哪个 —— 不同版本里
     * 这几个 Activity 的可见性和 extra 约定不完全一样，所以做成链式尝试，
     * 每一步失败就换下一个，最后才报错。
     *
     * @return 成功启动的 Activity 简单名；全失败返回 null
     */
    public static String jumpViewer(Activity act, String url){
        if(act==null || url==null || url.length()==0) return null;
        if(!url.startsWith("http")){
            // 注入硬判断要求 http(s)，file:// 注不进去，直接挡掉省得白测
            Log.i(TAG,"refuse non-http url: "+url);
            return null;
        }

        // 候选 1：WebAppViewerActivity，读 "url"/"extras"/"title"
        if(tryStart(act, url,
                "com.chaoxing.mobile.webapp.ui.WebAppViewerActivity",
                new String[]{"url","extras","title"},
                new String[]{"title"})) return "WebAppViewerActivity";

        // 候选 2：WebAppCommonViewer（作业/考试实际用的那个）
        if(tryStart(act, url,
                "com.chaoxing.mobile.webapp.ui.WebAppCommonViewer",
                new String[]{"url","title","extras"},
                new String[]{"title"})) return "WebAppCommonViewer";

        // 候选 3：WebAppWebViewer
        if(tryStart(act, url,
                "com.chaoxing.mobile.webapp.ui.WebAppWebViewer",
                new String[]{"url","title"},
                new String[]{"title"})) return "WebAppWebViewer";

        // 候选 4：交给系统去挑（能起就说明有 Activity 认这个 URL）
        try{
            Intent i=new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            act.startActivity(i);
            Log.i(TAG,"jumpViewer fallback ACTION_VIEW ok");
            return "ACTION_VIEW";
        }catch(Throwable t){ Log.i(TAG,"ACTION_VIEW err "+t); }

        return null;
    }

    /**
     * 试着用指定 Activity 起页面。成功返回 true。
     *
     * 会先做一次 resolveActivity 探测：如果这个 Activity 在当前版本里不存在
     * （不同版本改名很常见），直接跳过，不去 startActivity 撞 ActivityNotFound。
     */
    private static boolean tryStart(Activity act, String url,
                                    String cls, String[] strKeys, String[] titleKeys){
        try{
            Intent i=new Intent();
            i.setClassName(act, cls);
            i.putExtra("url", url);                       // 主键固定叫 url
            for(int k=0;k<strKeys.length;k++){
                String key=strKeys[k];
                if("url".equals(key)) continue;
                if("title".equals(key)) i.putExtra("title","模拟考试页");
                else i.putExtra(key, "");                 // extras 给空串，避免 NPE
            }
            // 先探测能不能解析，不能就别 start
            if(i.resolveActivity(act.getPackageManager())==null){
                Log.i(TAG,"no activity "+cls);
                return false;
            }
            act.startActivity(i);
            Log.i(TAG,"jumpViewer "+cls+" → "+url);
            return true;
        }catch(Throwable t){
            Log.i(TAG,"tryStart "+cls+" err "+t);
            return false;
        }
    }

    /** 用系统浏览器打开，只用于肉眼比对页面结构。 */
    public static boolean jumpBrowser(Context ctx, String url){
        try{
            Intent i=new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            Log.i(TAG,"jumpBrowser "+url);
            return true;
        }catch(Throwable t){ Log.i(TAG,"jumpBrowser err "+t); return false; }
    }

    /**
     * 当前环境跑不跑得起来「真实路径」的说明。
     *
     * 关键点：本地复现页默认监听电脑的 8765，但设备上的 127.0.0.1 是设备自己。
     * 所以 URL 里的 host 必须是设备能访问到的地址：
     *   · root 模拟器（QEMU）→ 10.0.2.2 就是宿主机
     *   · 真机同 Wi-Fi    → 电脑的局域网 IP
     */
    public static String hostsHint(){
        boolean emu = Build.FINGERPRINT!=null && Build.FINGERPRINT.contains("generic");
        String host = emu ? "10.0.2.2" : "<电脑局域网IP>";
        StringBuilder sb=new StringBuilder();
        sb.append("设备: ").append(emu ? "模拟器 → 用 10.0.2.2" : "真机 → 用电脑局域网IP");
        sb.append("\n\n推荐 URL:\n  http://").append(host)
          .append(":8765/exam-ans/exam/test/reVersionTestStartNew");
        sb.append("\n\n还要让 hosts 生效（需 root）:");
        sb.append("\n  adb root");
        sb.append("\n  adb shell 'mount -o rw,remount /system'");
        sb.append("\n  adb shell 'echo \"")
          .append(host)
          .append(" mooc1-api.chaoxing.com\" >> /system/etc/hosts'");
        sb.append("\n然后在本 App 里正常点进考试 → 加载的就是本地复现页。");
        sb.append("\n（用完删掉 hosts 那行，否则真考试也打不开）");
        return sb.toString();
    }

    /** 供设置页一键调用：尝试进入，并给出结果提示。 */
    public static void run(Activity act, String url, boolean useBrowser){
        String target = (url==null||url.trim().length()==0) ? EXAM_URL : url.trim();
        if(useBrowser){
            boolean ok=jumpBrowser(act, target);
            Toast.makeText(act, ok? "已用浏览器打开（KSN 不会注入）" : "打开失败", Toast.LENGTH_LONG).show();
            return;
        }
        String used=jumpViewer(act, target);
        if(used!=null){
            Toast.makeText(act, "已进入客户端 WebView（"+used+"）\nKSN 应在此页面注入", Toast.LENGTH_LONG).show();
        }else{
            Toast.makeText(act,
                    "客户端容器没起来。\n请先确认本地复现页已启动，\n或改用 hosts 方案。",
                    Toast.LENGTH_LONG).show();
            Log.i(TAG,"jumpViewer all failed for "+target);
        }
    }
}
