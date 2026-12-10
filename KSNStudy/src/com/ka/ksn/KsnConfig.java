package com.ka.ksn;
import android.content.Context;
import android.util.Log;
import java.io.*;

/** KSN 用户配置存取: 手机应用私有目录 ksn_user.json (面板里填的 API/模型/参数). */
public class KsnConfig {
    private static File f(Context c){ return new File(c.getFilesDir(), "ksn_user.json"); }

    public static String load(Context c){
        try{
            File x=f(c); if(!x.exists()) return "";
            BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(x),"UTF-8"));
            StringBuilder b=new StringBuilder(); String l;
            while((l=r.readLine())!=null) b.append(l).append('\n');
            r.close();
            return b.toString();
        }catch(Throwable t){ return ""; }
    }

    public static boolean save(Context c, String json){
        try{
            File x=f(c);
            FileWriter w=new FileWriter(x);
            w.write(json==null?"":json); w.flush(); w.close();
            return true;
        }catch(Throwable t){ return false; }
    }

    /** 首 启 播 种: 把 烧 进 assets/ksn-ai.json 的 KSN 配 置 写 入 应 用 私 有 目 录 (只 在 尚 无 配 置 时, 不 覆 写 现 有).
     *  个 人 版 烧 用 户 配 置 → 新 装 立 即 可 用; 干 净 版 烧 空 模 板 → 无 害. */
    public static void seedFromAssets(Context c){
        try{
            String cur=load(c);
            if(cur!=null && cur.length()>2) return;   // 已 有 配 置 → 不 动
            java.io.InputStream is=c.getAssets().open("ksn-ai.json");
            byte[] buf=new byte[16384]; int n=is.read(buf); is.close();
            String preset=(n>0)?new String(buf,0,n,"UTF-8"):"";
            if(preset.trim().length()>2){ save(c, preset); Log.i("KSN","seed: 播种配置 "+preset.length()+" 字节 (首启)"); }
        }catch(Throwable t){ Log.i("KSN","seed err "+t); }
    }

    /** 标记「首启引导已完成」。
     *  本融合版按需求去掉了 KsnOnboard 引导页，启动时直接置位，
     *  这样任何残留路径（KsnUpdater.isOnboarded / 旧调用点）都不会再把它弹出来。 */
    public static void markOnboarded(Context c){
        try{
            String cur=load(c);
            org.json.JSONObject o=(cur!=null&&cur.length()>2)?new org.json.JSONObject(cur):new org.json.JSONObject();
            if(o.optBoolean("ksn_onboarded", false)) return;   // 已是 true，不重复写盘
            o.put("ksn_onboarded", true);
            save(c, o.toString());
            Log.i("KSN","markOnboarded: 引导页已跳过(置 ksn_onboarded=true)");
        }catch(Throwable t){ Log.w("KSN","markOnboarded err "+t); }
    }

    /** 考试脱控总开关 —— 给 **smali 补丁**调用。
     *
     *  背景：B 组 9 个补丁原本是「编译期把方法体清空成 return-void」，
     *  这样脱控是**永久生效**的，运行时开关管不到。
     *  改成「方法体开头插一段判断」后，这里就是那段判断的入口：
     *    · 返回 true  → 补丁生效（跳过原生逻辑，即原来的脱控行为）
     *    · 返回 false → 补丁不生效（继续执行原生逻辑，等于没打这个补丁）
     *
     *  为了能在 smali 里低成本调用，**结果缓存在静态字段里**（只在首次读盘）：
     *  这些方法在考试页会被高频调用（每次监考指令下发一次），
     *  每次都读 JSON 文件不可接受。
     *
     *  注意：缓存只在进程内有效。用户在设置页改开关后会调 {@link #resetGuardCache()}，
     *  下次判断即生效，不用重启 App。
     */
    private static volatile int sGuardCache = -1;   // -1=未读, 0=关, 1=开

    /** 是否启用考试脱控（B 组补丁）。默认 **false**。 */
    public static boolean examGuardOn() {
        try {
            int c = sGuardCache;
            if (c >= 0) return c == 1;
            boolean on = false;
            try {
                Context ctx = KsnApp.app();
                if (ctx != null) {
                    String raw = load(ctx);
                    if (raw != null && raw.length() > 2) {
                        org.json.JSONObject o = new org.json.JSONObject(raw);
                        on = o.optBoolean("examGuard", false);
                    }
                }
            } catch (Throwable t) { /* 读不到就当关 */ }
            sGuardCache = on ? 1 : 0;
            return on;
        } catch (Throwable t) { return false; }
    }

    /** 设置页改了开关后调它，让下一次 examGuardOn() 重新读盘 */
    public static void resetGuardCache() { sGuardCache = -1; }

    /** 自动答题引擎 dump 尾部 (ksn_dump.jsonl 最后 n 行)。
     *
     *  ksnDump 自 2026-12 起因隐私（含题干/模型原文）改为「默认关」，只在
     *  Cfg.logRawDump 打开时才写。所以这里改成**两路回落**：
     *    1) 若 ksn_dump.jsonl 还在（老用户的历史文件，或刚打开了 logRawDump）→ 用它；
     *    2) 否则回落到 KsnLog 的结构化日志尾部 —— 这样面板不会因为 dump 关了
     *       就恒显示「暂无运行日志」，用户仍然看得到最近发生了什么。
     *  顺序不能反：dump 内容更细（含页面结构），有就优先给。 */
    public static String dumpTail(Context c, int n){
        try{
            File x=new File(c.getFilesDir(), "ksn_dump.jsonl");
            if(x.exists() && x.length()>0){
                String s=tailOf(x, n);
                if(s.length()>0) return s;
            }
        }catch(Throwable t){}
        // 回落：结构化日志的内存环（不读盘，最快且一定有内容）
        try{
            String s=KsnLog.recent(n);
            if(s!=null && s.length()>0) return s;
        }catch(Throwable t){}
        return "";
    }

    /** 读任意文本文件的最后 n 行 */
    private static String tailOf(File x, int n){
        try{
            BufferedReader r=new BufferedReader(new InputStreamReader(new FileInputStream(x),"UTF-8"));
            java.util.LinkedList<String> lines=new java.util.LinkedList<String>();
            String l;
            while((l=r.readLine())!=null){ lines.add(l); if(lines.size()>n) lines.removeFirst(); }
            r.close();
            StringBuilder b=new StringBuilder();
            for(String s:lines) b.append(s).append('\n');
            return b.toString();
        }catch(Throwable t){ return ""; }
    }
}
