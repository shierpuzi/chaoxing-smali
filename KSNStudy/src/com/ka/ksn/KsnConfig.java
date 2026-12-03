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
            if(preset.trim().length()>2){ save(c, preset); Log.i("KSN","seed: 播 种 配 置 "+preset.length()+" 字 节 (首 启)"); }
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

    /** 自动答题引擎 dump 尾部 (ksn_dump.jsonl 最后 n 行) */
    public static String dumpTail(Context c, int n){
        try{
            File x=new File(c.getFilesDir(), "ksn_dump.jsonl");
            if(!x.exists()) return "";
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
