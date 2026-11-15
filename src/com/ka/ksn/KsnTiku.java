package com.ka.ksn;

import android.content.Context;
import android.util.Log;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * KSN 题库层 (参考 oines/xxt-sign-android 的 AnswerProvider): 公网题库, 无需学通登录态。
 *  - 柠檬 (lemon, 内置默认):  https://api.lemtk.xyz/api/v1/cx?question=&options=&type=
 *  - 言溪 (yanxi):            https://tk.enncy.cn/query?question=&options=&type=
 *  - tikuadapter (用户填 base + token): POST {base}/adapter-service/search
 * 命中 → 直接给答案 (快/省/可离线); 没命中/出错 → 返回 null, 由调用方走大模型兜底。
 * 所有异常一律吞掉返回 null, 绝不把 Throwable 抛给答题主流程 (题库挂了不该影响答题)。
 */
public class KsnTiku {
    private static final String TAG="KSN-TIKU";

    public static class Hit{
        public String value="";   // 归一化后的答案 (单选 "A" / 多选 "ABC" / 判断 "对"或"错" / 简答 短文本)
        public String src="";     // "题库·柠檬" 等, 便于日志
    }

    /** 归一化 + 命中判定: 成功 且 有答案 → 返回 Hit; 否则 null (调用方走 AI 兜底) */
    public static Hit lookup(Context ctx, KsnAgnes.Cfg cfg, String stem, String type){
        try{
            if(cfg==null) return null;
            String src=normSource(cfg.tikuSource);           // auto→lemon
            if(src.equals("off") || stem==null || stem.trim().length()<4) return null;
            String base=(cfg.tikuEndpoint==null?"":cfg.tikuEndpoint.trim());
            String token=(cfg.tikuToken==null?"":cfg.tikuToken.trim());
            String text;
            if(src.equals("tikuadapter")){
                if(base.length()==0) return null;
                text=tikuAdapter(base, token, stem, type);
            } else {
                // lemon(默认) / yanxi: GET 公网
                String host=base.length()>0 ? hostOnly(base) : (src.equals("yanxi")?"tk.enncy.cn":"api.lemtk.xyz");
                String url=(src.equals("yanxi")?("https://"+host+"/query"):"https://"+host+"/api/v1/cx");
                text=getStyle(url, stem, type, token);
            }
            if(text==null || text.trim().length()==0) return null;
            String ans=parseAnswer(text);
            if(ans==null || ans.trim().length()==0) return null;
            String norm=normalize(ans, stem, type);
            if(norm==null || norm.trim().length()==0) return null;
            Hit h=new Hit(); h.value=norm; h.src="题库·"+src;
            Log.i(TAG,"hit ["+type+"] → '"+norm+"' ("+h.src+")");
            return h;
        }catch(Throwable t){ Log.i(TAG,"lookup err "+t); return null; }
    }

    /** 去掉协议前缀 + 尾斜杠, 只留 host (用户可能填 https://api.lemtk.xyz/xxx, 这里只取 host) */
    private static String hostOnly(String raw){
        String s=raw.trim(); s=s.replaceFirst("^https?://",""); int sl=s.indexOf('/'); if(sl>=0) s=s.substring(0,sl);
        return s.trim().length()>0? s.trim() : "";
    }
    private static String normSource(String s){
        if(s==null || s.trim().length()==0 || s.equals("auto")) return "lemon";
        String x=s.trim().toLowerCase();
        if(x.equals("lemon")||x.equals("yanxi")||x.equals("tikuadapter")||x.equals("off")) return x;
        return "lemon";
    }

    /** 柠檬/言溪 GET 公网题库 */
    private static String getStyle(String url, String stem, String type, String token) throws Exception{
        String q=url+(url.contains("?")?"&":"?");
        q+="question="+URLEncoder.encode(stem,"UTF-8");
        if(type!=null && type.length()>0) q+="&type="+URLEncoder.encode(type,"UTF-8");
        if(token.length()>0) q+="&token="+URLEncoder.encode(token,"UTF-8");
        return httpGet(q);
    }

    /** tikuadapter: POST JSON {question, options, type} + Bearer token */
    private static String tikuAdapter(String base, String token, String stem, String type) throws Exception{
        String b=base.trim(); b=b.replaceFirst("^https?://",""); int sl=b.indexOf('/');
        String root=sl>=0?("https://"+b.substring(0,sl)):"https://"+b;
        String path=(sl>=0 && b.substring(sl).contains("adapter-service")) ? b.substring(sl)+"search" : "/adapter-service/search";
        // 简化: 用 /adapter-service/search (题库按 question+type 查; options 可选, 缺省不影响)
        JSONObject body=new JSONObject();
        body.put("question", stem==null?"":stem);
        if(type!=null) body.put("type", type);
        HttpURLConnection c=null;
        try{
            c=(HttpURLConnection)new URL(root+path).openConnection();
            c.setConnectTimeout(20000); c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent","KSN-Tiku/1.0");
            c.setRequestProperty("Content-Type","application/json");
            if(token.length()>0) c.setRequestProperty("Authorization","Bearer "+token);
            c.setDoOutput(true);
            c.getOutputStream().write(body.toString().getBytes("UTF-8"));
            return readAll(c.getInputStream());
        }finally{ if(c!=null) c.disconnect(); }
    }

    /** 宽松解析: 在 JSON 里找第一个像答案的内容 (answerKey/answerText/answer/result; 或 options[].isCorrect → key; 或 data 递归) */
    private static String parseAnswer(String text){
        try{
            Object root;
            try{ root=new JSONObject(text); }catch(Throwable t1){ try{ root=new JSONArray(text); }catch(Throwable t2){ return null; } }
            return findAnswerString(root, 0);
        }catch(Throwable t){ return null; }
    }
    private static String findAnswerString(Object node, int depth){
        if(depth>6) return null;
        if(node instanceof JSONObject){
            JSONObject o=(JSONObject)node;
            String[] keys={"answerKey","answerText","answer","result","ans","value"};
            for(String k:keys){ String s=scalar(o.opt(k)); if(s!=null && s.trim().length()>0) return s; }
            Object nested=o.opt("answer");
            if(nested instanceof JSONObject){ String r=findAnswerString(nested, depth+1); if(r!=null) return r; }
            Object arr=o.opt("options");
            if(arr instanceof JSONArray){
                JSONArray a=(JSONArray)arr;
                for(int i=0;i<a.length();i++){ JSONObject oo=a.optJSONObject(i);
                    if(oo!=null && (oo.optBoolean("isCorrect", false)||oo.optBoolean("correct", false))){
                        String s=scalar(oo.opt("key")); if(s!=null) return s;
                    } }
            }
            Object data=o.opt("data");
            if(data!=null && !(data instanceof String)){ String r=findAnswerString(data, depth+1); if(r!=null) return r; }
            return null;
        }
        if(node instanceof JSONArray){
            JSONArray a=(JSONArray)node;
            for(int i=0;i<a.length();i++){ String r=findAnswerString(a.opt(i), depth+1); if(r!=null) return r; }
            return null;
        }
        if(node instanceof String){ String s=(String)node; return s.trim().length()>0?s:null; }
        return null;
    }
    private static String scalar(Object v){
        if(v instanceof String) return (String)v;
        if(v instanceof Number || v instanceof Boolean) return String.valueOf(v);
        return null;
    }

    /** 归一化成 KSN 页面提交要的格式: 单选 "A"; 多选 "ABC"(排序); 判断 "对"/"错"; 其余原样(简答短文本) */
    private static String normalize(String raw, String stem, String type){
        if(raw==null) return null;
        String r=raw.trim();
        if(type!=null && type.contains("判断")){
            if(r.equalsIgnoreCase("true")||r.equals("对")||r.equals("正确")||r.equals("√")||r.equals("V")||r.equals("v")||r.equalsIgnoreCase("right")) return "对";
            if(r.equalsIgnoreCase("false")||r.equals("错")||r.equals("错误")||r.equals("×")||r.equals("✕")||r.equals("X")||r.equals("x")||r.equalsIgnoreCase("wrong")) return "错";
            if(r.contains("对")||r.contains("正确")) return "对";   // 兜 底
            if(r.contains("错")||r.contains("错误")) return "错";
            return null;
        }
        if(type!=null && type.contains("多选")){
            java.util.TreeSet<Character> set=new java.util.TreeSet<>();
            for(char ch:r.toCharArray()){ if((ch>='A'&&ch<='Z')||(ch>='a'&&ch<='z')) set.add(Character.toUpperCase(ch)); }
            StringBuilder sb=new StringBuilder(); for(char c:set) sb.append(c);
            return sb.length()>0? sb.toString(): null;
        }
        // 单选: 单 个 字 母 (含 小 写) → 大 写
        if(r.length()==1){ char c=r.charAt(0); if((c>='A'&&c<='Z')||(c>='a'&&c<='z')) return String.valueOf(Character.toUpperCase(c)); }
        // 从 文 本 里 提 第 一 个 字 母 (大/小 写) → 大 写 ("选 b" → B)
        for(int i=0;i<r.length();i++){ char ch=r.charAt(i); if((ch>='A'&&ch<='Z')||(ch>='a'&&ch<='z')) return String.valueOf(Character.toUpperCase(ch)); }
        return r.length()>0 ? (r.length()>50? r.substring(0,50): r) : null;   // 简答截断
    }

    private static String httpGet(String url){
        HttpURLConnection c=null;
        try{
            c=(HttpURLConnection)new URL(url).openConnection();
            c.setConnectTimeout(20000); c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent","KSN-Tiku/1.0");
            int code=c.getResponseCode();
            InputStream is=(code>=200&&code<300)? c.getInputStream() : c.getErrorStream();
            return readAll(is);
        }catch(Throwable t){ return null; }
        finally{ if(c!=null) c.disconnect(); }
    }
    private static String readAll(InputStream is){
        if(is==null) return null;
        java.io.ByteArrayOutputStream b=new java.io.ByteArrayOutputStream();
        byte[] buf=new byte[8192]; int n;
        try{ while((n=is.read(buf))>0) b.write(buf,0,n); return new String(b.toByteArray(),"UTF-8"); }
        catch(Throwable t){ return null; }
        finally{ try{ is.close(); }catch(Throwable _){} }
    }
}
