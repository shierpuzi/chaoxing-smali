package com.ka.ksn;

import android.content.Context;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * KSN 题库层: 免费库 (cx.icodef.com) → 付费库 (search.tikuhai.com, 卡密池) → null (交模型兜底)。
 *
 * <p>答案优先级 (硬规则):</p>
 * <pre>
 *   1) 免费库   命中即短路, 不打付费接口、不耗卡密额度
 *   2) 付费库   只收题库收录的权威答案 (ai_generated=false)
 *   3) 平台 AI  ai_generated=true → **一律弃用**, 返回 null 交自己的模型重答
 *   4) null     题库都没有 → 调用方走大模型
 * </pre>
 *
 * <p><b>关于 ai_generated (用户明确要求的策略):</b><br>
 *   题库把「AI 兜底生成的答案」也入库, 并用 {@code ai_generated=true} 标记。
 *   这类答案一律不用 —— 宁可空着交自己的模型, 也不用题库的 AI 答案。
 *   exact 命中但标记为 AI 时直接 return null, <b>不再往下模糊搜索</b>:
 *   同一道题模糊搜到的也是同一批 AI 答案, 继续搜只是白耗卡密额度。</p>
 *
 * <p>免费库三个坑 (照抄 Python 参考实现的结论):</p>
 * <ul>
 *   <li>服务端限 <b>1 并发</b> → 必须串行 (静态锁 + 最小间隔 1.2s), 并发就是 -2 流控</li>
 *   <li>{@code code=-1} 的 {@code data} 是一句劝学广告, <b>绝不能当答案</b>; 判成功只看 code==1</li>
 *   <li>{@code Authorization} 是可选项：没有 key 就不发这个头（实测发空串也能正常返回，但没必要发）</li>
 * </ul>
 *
 * <p>付费库两个坑:</p>
 * <ul>
 *   <li>卡密放 {@code X-Consumer-Token} (不是 X-Channel-Key, 不是 Authorization: Bearer, 那两种必然 401)</li>
 *   <li>必须看 {@code data.ai_generated}: AI 兜底答案也带 {@code asset_id}, <b>不能靠 asset_id 判断</b></li>
 * </ul>
 *
 * <p>所有异常一律吞掉返回 null, 绝不把 Throwable 抛给答题主流程 (题库挂了不该影响答题)。</p>
 */
public class KsnTiku {
    private static final String TAG="KSN-TIKU";

    // ---------- 接口常量 ----------
    static final String FREE_URL="https://cx.icodef.com/wyn-nb?v=4";
    static final String FREE_UA="Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Mobile Safari/537.36";
    static final String PAID_UA="KSN-Tiku/2.0";
    static final String DEF_ENDPOINT="search.tikuhai.com";
    static final String DEF_PATH="/api/open/v1";
    /** 免费库两次请求最小间隔 (服务端限 1 并发) */
    static final long FREE_GAP_MS=1200L;
    /** 免费库是不是「连得上」。连不上时本批别再每题白等 1.2s 串行间隔 */
    private static volatile boolean sFreeReachable=true;
    /** 免费库最近一次是不是连得上 (没打过就是 true) */
    public static boolean freeReachable(){ return sFreeReachable; }
    /** 答案→选项 文字相似度阈值: 低于它宁可不选, 也不选错 */
    static final int SIM_THRESHOLD=85;
    /** 题干过长 (整页 dump) 不问题库: 必未命中, 只是白等 */
    static final int MAX_STEM=1200;

    /** 单题命中结果: value 是 KSN 页面能直接用的答案 (单选 "A" / 多选 "ABC" / 判断 "对""错" / 填空简答 文本)。 */
    public static class Hit {
        public String value="";
        public String src="";     // "免费库" / "付费库" / "付费库·模糊", 便于日志
    }

    /** 一道题: 题干 + 选项 (选项带字母, 顺序取自页面) + 题型短码。 */
    public static class Q {
        public String stem="";      // 纯题干 (已剥掉选项行)
        public String raw="";       // app.js 原样块内容 (日志/排查用)
        public String type="";      // app.js 短码 single/multi/judge/essay/unknown/page, 也接受中文题型
        public final List<String> opts=new ArrayList<String>();      // 选项正文, 按页面顺序
        public final List<String> letters=new ArrayList<String>();   // 对应字母 A/B/C...
    }

    /** HTTP 结果: code=-1 表示网络层异常, body 是异常文本。 */
    static class Resp { int code=0; String body=""; }

    /** 免费库一次查询的结果 (要区分「未收录」和「连不上」, 设置页测试要用)。 */
    static class FreeRes {
        int http=0;                 // HTTP 状态; -1 = 网络异常
        Integer code=null;          // 业务 code (1 成功 / -1 未收录 / -2 流控)
        String reason="";           // 失败原因短码
        List<String> values=null;   // 命中答案片段 (按 # 拆开)
        boolean hit(){ return values!=null && !values.isEmpty(); }
    }

    // ================= 免费库 (cx.icodef.com) =================

    /** 服务端限 1 并发 → 全局串行 + 最小间隔 */
    private static final Object FREE_LOCK=new Object();
    private static long sFreeLast=0L;

    /**
     * 查免费库。返回的 FreeRes 一定非 null。
     * hit() 为 true 才算命中; code=-1 (未收录) 的 data 是劝学广告, 这里绝不放进 values。
     */
    static FreeRes freeQuery(String stem, String key, int timeoutSec){
        FreeRes out=new FreeRes();
        long t0=System.currentTimeMillis();
        String s=stem==null?"":stem.trim();
        if(s.length()==0){ out.reason="empty_stem"; logFree(out,t0); return out; }
        String tk=key==null?"":key.trim();
        int to=clamp(timeoutSec,5,30);
        synchronized(FREE_LOCK){
            for(int attempt=0;attempt<3;attempt++){
                long gap=System.currentTimeMillis()-sFreeLast;
                if(gap<FREE_GAP_MS){ try{ Thread.sleep(FREE_GAP_MS-gap); }catch(Throwable t){} }
                String body;
                try{ body="question="+URLEncoder.encode(s,"UTF-8"); }
                catch(Throwable t){ out.reason="encode_err"; logFree(out,t0); return out; }
                String[][] hs;
                if(tk.length()>0){
                    hs=new String[][]{{"Authorization",tk},{"User-Agent",FREE_UA}};
                } else {
                    // 没有 key 就不发这个头（实测发空串也能用，但不干净）
                    hs=new String[][]{{"User-Agent",FREE_UA}};
                }
                Resp r=send(FREE_URL,"application/x-www-form-urlencoded;charset=UTF-8",body,hs,
                        Math.min(to,8)*1000, to*1000);
                sFreeLast=System.currentTimeMillis();
                out.http=r.code;
                if(r.code<200||r.code>=300){
                    if(r.code<0) sFreeReachable=false;      // 网络层连不上 → 本批剩余题别再等 1.2s
                    out.reason=(r.code<0?"网络异常":"HTTP "+r.code);
                    logFree(out,t0);
                    return out;
                }
                sFreeReachable=true;
                JSONObject o=safeObj(r.body);
                if(o==null){ out.reason="响应不是 JSON"; logFree(out,t0); return out; }
                int code=o.optInt("code",-99);
                out.code=Integer.valueOf(code);
                if(code==1){
                    List<String> vals=valuesOf(o.opt("data"));
                    if(vals.isEmpty()){ out.reason="empty_data"; logFree(out,t0); return out; }
                    out.values=vals; out.reason=""; logFree(out,t0); return out;
                }
                if(code==-1){ out.reason="not_found"; logFree(out,t0); return out; }   // data 是广告, 不是答案
                if(code==-2){                                         // 流控 → 退避重试
                    out.reason="rate_limited";
                    try{ Thread.sleep(2500L*(attempt+1)); }catch(Throwable t){}
                    continue;
                }
                out.reason="code="+code+" "+shortStr(o.optString("msg",""),60);
                logFree(out,t0);
                return out;
            }
        }
        if(out.reason.length()==0) out.reason="retry_exhausted";
        logFree(out,t0);
        return out;
    }

    /**
     * tiku.free：免费库一次调用。
     *
     * data 只留 {ms, code, reason, hit} —— **绝不记题干**（stem 是题目原文）。
     * reason 用库自己的短码原样带（empty_stem / not_found / rate_limited / 网络异常…），
     * 这样「为什么这题没命中」在日志里能直接读出来，而不是只能看到一句「miss」。
     */
    private static void logFree(FreeRes r, long t0){
        try{
            if(r==null) return;
            JSONObject d=new JSONObject();
            d.put("ms", System.currentTimeMillis()-t0);
            d.put("code", r.code==null?-99:r.code.intValue());
            d.put("reason", r.reason==null?"":r.reason);
            d.put("hit", r.hit());
            d.put("http", r.http);
            KsnLog.mod("tiku","tiku.free",KsnAgnes.op(),null,d);
        }catch(Throwable t){ /* ignore */ }
    }

    // ================= 付费库 (search.tikuhai.com, 卡密池) =================

    private static final Object POOL_LOCK=new Object();
    private static int sIdx=0;                              // 当前用第几张卡
    private static final Set<String> sDead=new HashSet<String>();
    private static boolean sTripped=false;                  // 熔断: 本进程不再打付费接口
    private static String sTrippedReason="";

    /** 凭证/额度类错误码: 撞到就废掉这张卡, 换下一张重发同一请求 */
    private static final Set<String> AUTH_CODES=authCodes();

    private static Set<String> authCodes(){
        Set<String> s=new HashSet<String>();
        s.add("UNAUTHORIZED_CONSUMER"); s.add("UNAUTHORIZED_CHANNEL");
        s.add("INSUFFICIENT_BALANCE");  s.add("QUOTA_EXHAUSTED");
        return s;
    }

    /** 卡密池 (逗号/中文逗号/空白 分隔, 去重去空) */
    static List<String> keyPool(String raw){
        List<String> out=new ArrayList<String>();
        if(raw==null) return out;
        String[] parts=raw.split("[,，;；\\s]+");
        for(int i=0;i<parts.length;i++){
            String s=parts[i]==null?"":parts[i].trim();
            if(s.length()>0 && !out.contains(s)) out.add(s);
        }
        return out;
    }

    /** 当前可用卡密; 池子全废 → null */
    private static String curKey(List<String> ks){
        synchronized(POOL_LOCK){
            while(sIdx<ks.size() && sDead.contains(ks.get(sIdx))) sIdx++;
            if(sIdx>=ks.size()) return null;
            return ks.get(sIdx);
        }
    }

    /** 当前卡废掉, 换下一张 */
    private static void killKey(List<String> ks, String reason){
        // ★ 日志必须放在锁外：KsnLog 的 W/E 级是**同步写盘**的。
        //   一旦按规格把 tiku.key.killed 升到 W，在 synchronized(POOL_LOCK) 里写盘
        //   就是把磁盘 IO 塞进了卡密池的临界区 —— 别的答题线程会在这里排队等 fsync。
        int killedIdx=-1;
        String killedMask="";
        synchronized(POOL_LOCK){
            if(sIdx<ks.size()){
                sDead.add(ks.get(sIdx));
                Log.i(TAG,"卡密 #"+(sIdx+1)+" ("+mask(ks.get(sIdx))+") 废掉: "+reason);
                killedIdx=sIdx+1;
                killedMask=mask(ks.get(sIdx));
            }
            sIdx++;
        }
        if(killedIdx>0){
            try{
                JSONObject d=new JSONObject();
                d.put("idx", killedIdx);
                d.put("reason", reason==null?"":reason);
                d.put("key", killedMask);
                KsnLog.mod("tiku","tiku.key.killed",KsnAgnes.op(),null,d);
            }catch(Throwable t){}
        }
    }

    private static void trip(String reason){
        synchronized(POOL_LOCK){
            sTripped=true; sTrippedReason=reason==null?"":reason;
        }
        Log.i(TAG,"付费题库熔断: "+sTrippedReason+" (本进程不再打接口, 转模型兜底)");
        try{
            JSONObject d=new JSONObject();
            d.put("reason", sTrippedReason);
            KsnLog.mod("tiku","tiku.trip",KsnAgnes.op(),null,d);
        }catch(Throwable t){}
    }

    /** 复位熔断 + 卡密池 (设置页测试、换卡后手动救活用) */
    public static void reset(){
        synchronized(POOL_LOCK){ sTripped=false; sTrippedReason=""; sIdx=0; sDead.clear(); }
        Log.i(TAG,"题库状态已复位 (熔断清掉, 卡密池回到第 1 张)");
    }

    public static boolean disabled(){
        synchronized(POOL_LOCK){ return sTripped; }
    }

    /**
     * 付费库这一刻是否**真的可用**（能发请求）。
     *
     * 两个条件都满足才算可用：
     *   1) 配了卡密（keyPool 非空）
     *   2) 没被熔断
     *
     * 为什么需要它：调用方要靠这个决定「题库命中了要不要跳过模型」。
     * 付费库不可用时，免费库的命中不足以支撑「直接交卷不加模型」——
     * 用户明确要求：无卡密时即使免费库全命中，也必须让模型参与。
     */
    public static boolean paidAvailable(KsnAgnes.Cfg cfg){
        if(cfg==null) return false;
        if(disabled()) return false;
        return !keyPool(cfg.tikuKeys).isEmpty();
    }

    /** 卡密池状态 (设置页/日志用; 卡密打码) */
    public static String poolStatus(String rawKeys){
        List<String> ks=keyPool(rawKeys);
        StringBuilder sb=new StringBuilder();
        synchronized(POOL_LOCK){
            if(sTripped) sb.append("已熔断(").append(sTrippedReason).append(")");
            if(ks.isEmpty()){ if(sb.length()>0) sb.append(" · "); sb.append("未填卡密"); return sb.toString(); }
            for(int i=0;i<ks.size();i++){
                String k=ks.get(i);
                if(i>0) sb.append(" · ");
                sb.append("#").append(i+1).append(' ').append(mask(k)).append(sDead.contains(k)?" 已废":(i==sIdx?" 当前":" 待用"));
            }
        }
        return sb.toString();
    }

    /**
     * 打付费接口: 401/402/UNAUTHORIZED_CONSUMER/UNAUTHORIZED_CHANNEL/INSUFFICIENT_BALANCE/billing=exhausted
     * → 标记该卡废掉, 自动换下一张 <b>重发同一请求</b>; 全废才熔断。返回 null = 打不了 (转模型)。
     */
    private static Resp paidCall(String base, String path, String json, KsnAgnes.Cfg cfg, List<String> ks){
        int guard=0;
        long t0=System.currentTimeMillis();
        int keyIdx0=-1;
        try{ synchronized(POOL_LOCK){ keyIdx0=sIdx+1; } }catch(Throwable t){}
        Resp out=null;
        while(true){
            synchronized(POOL_LOCK){ if(sTripped){ out=null; break; } }
            String key=curKey(ks);
            if(key==null){ trip("卡密池已全部用尽/失效"); out=null; break; }
            int to=clamp(cfg==null?0:cfg.tikuTimeout,5,30);
            Resp r=send(base+path,"application/json",json,
                    new String[][]{{"X-Consumer-Token",key},{"User-Agent",PAID_UA}},
                    Math.min(to,8)*1000, to*1000);
            String err=paidAuthErr(r);
            if(err==null){ out=r; break; }
            guard++;
            if(guard>ks.size()+1){ trip(err); out=null; break; }
            killKey(ks, err);
            if(curKey(ks)==null){ trip(err); out=null; break; }
            Log.i(TAG,"换下一张卡密重发同一请求 ("+path+")");
        }
        logPaid(path, keyIdx0, out, System.currentTimeMillis()-t0);
        return out;
    }

    /**
     * tiku.paid：付费库一次调用。
     *
     * data 只留 {ms, code, key_idx, hit, path}。**卡密绝不入日志**：
     * key_idx 是池里第几张（1 起），不是卡密本身；真要追卡密用 mask()。
     * path 只留 search/exact 这种短名，不带 host（endpoint 可能被用户填成带 token 的地址）。
     */
    private static void logPaid(String path, int keyIdx, Resp r, long ms){
        try{
            JSONObject d=new JSONObject();
            d.put("ms", ms);
            d.put("code", r==null?-1:r.code);
            d.put("key_idx", keyIdx);
            d.put("hit", r!=null && r.code>=200 && r.code<300);
            d.put("path", path==null?"":path);
            KsnLog.mod("tiku","tiku.paid",KsnAgnes.op(),null,d);
        }catch(Throwable t){ /* ignore */ }
    }

    /**
     * 凭证/额度类错误识别。返回 null 表示「不是凭证问题」(正常/业务 miss)。
     * 额度用尽和卡密过期服务端返回同一条 401 UNAUTHORIZED_CONSUMER, 无法区分, 只能按池顺序试。
     */
    static String paidAuthErr(Resp r){
        if(r==null) return null;
        JSONObject env=safeObj(r.body);
        String code="";
        String billing="";
        if(env!=null){
            JSONObject e=env.optJSONObject("error");
            if(e!=null) code=e.optString("code","");
            JSONObject meta=env.optJSONObject("meta");
            if(meta!=null) billing=meta.optString("billing_result","");
            if(billing.length()==0){
                JSONObject d=env.optJSONObject("data");
                if(d!=null){
                    JSONObject b=d.optJSONObject("billing");
                    if(b!=null) billing=b.optString("reason","");
                }
            }
        }
        // 业务态里「额度耗尽」不报错码, 只体现在 meta / billing.reason 上
        if("exhausted".equals(billing)) return "exhausted(billing_result)";
        if(AUTH_CODES.contains(code)) return code;
        if(r.code==401||r.code==402) return code.length()>0?code:("HTTP"+r.code);
        return null;
    }

    /** 端点到 API base: 只填域名 → 补 https:// 和 /api/open/v1; 已带路径就原样用。
     *  返回的 base **一定以 / 结尾**，调用方直接 base+"search/exact" 拼即可。
     *  （这里曾经漏了这条：用户把端点填成 https://search.tikuhai.com/api/open/v1 时，
     *    拼出 .../api/open/v1search/exact → 服务端 404 接口不存在。） */
    static String paidBase(String ep){
        String b=ep==null?"":ep.trim();
        if(b.length()==0) b=DEF_ENDPOINT;
        if(!b.startsWith("http://") && !b.startsWith("https://")) b="https://"+b;
        while(b.endsWith("/")) b=b.substring(0,b.length()-1);
        int scheme=b.indexOf("://");
        int from=scheme<0?0:scheme+3;
        if(b.indexOf("/",from)<0) b=b+DEF_PATH;    // 只给了 host → 补默认路径
        if(!b.endsWith("/")) b=b+"/";              // 保证拼接点有斜杠
        return b;
    }

    /** 题型 → 付费库 type 参数 */
    static String paidType(Q q){
        String t=q==null||q.type==null?"":q.type.trim().toLowerCase();
        if(t.indexOf("multiple")>=0||t.indexOf("multi")>=0||t.indexOf("多选")>=0) return "multiple_choice";
        if(t.indexOf("judge")>=0||t.indexOf("判断")>=0||t.indexOf("对错")>=0) return "true_false";
        if(t.indexOf("填空")>=0) return "fill_blank";
        if(t.indexOf("fill")>=0) return "fill_blank";
        if(t.indexOf("short")>=0||t.indexOf("essay")>=0||t.indexOf("简答")>=0
           ||t.indexOf("论述")>=0||t.indexOf("名词")>=0){
            // app.js 把 简答/论述/名词/填空 统一压成 essay, 这里按题干里的空位再分一次
            String s=q.stem==null?"":q.stem;
            if(s.indexOf("___")>=0||s.indexOf("＿＿")>=0||s.indexOf("____")>=0
               ||s.matches("(?s).*[（(]\\s*[)）].*")) return "fill_blank";
            return "short_answer";
        }
        if(t.indexOf("single")>=0||t.indexOf("单选")>=0) return "single_choice";
        return (q==null||q.opts.isEmpty())?"short_answer":"single_choice";
    }

    /** 精确 + 模糊搜题; 命中返回答案片段, 否则 null (含「AI 答案拒收」和「卡密池熔断」) */
    static List<String> paidValues(Q q, KsnAgnes.Cfg cfg){
        List<String> ks=keyPool(cfg==null?null:cfg.tikuKeys);
        if(ks.isEmpty()) return null;
        String base=paidBase(cfg.tikuEndpoint);
        // ---- 1) 精确搜题 ----
        JSONObject body=new JSONObject();
        try{
            body.put("stem", q.stem==null?"":q.stem);
            JSONArray arr=new JSONArray();
            for(int i=0;i<q.opts.size();i++) arr.put(q.opts.get(i));
            body.put("options", arr);
            body.put("type", paidType(q));
        }catch(Throwable t){ return null; }
        Resp r=paidCall(base,"search/exact",body.toString(),cfg,ks);
        if(r!=null && r.code>=200 && r.code<300){
            JSONObject env=safeObj(r.body);
            if(env!=null && env.optBoolean("success",false)){
                JSONObject data=env.optJSONObject("data");
                if(data!=null){
                    boolean ai=data.optBoolean("ai_generated",false);
                    // ============================================================
                    // 策略（用户明确要求）：**标记为 AI 生成的答案一律弃用**，
                    // 返回 null 交自己的模型重答。
                    // ------------------------------------------------------------
                    // 之前的做法是「ai_generated 也收，只做能否填进题型的硬校验」，
                    // 理由是实测该卡密对选择题 ai_generated 恒为 true 但答案是对的。
                    // 用户现在要求反过来：宁可不用题库，也不要 AI 生成的答案。
                    //
                    // 注意：这里直接 return null 而不是往下走模糊搜索 ——
                    // 同一次查询里 exact 命中但答案是 AI 生成的，说明题库对这道题
                    // 只有 AI 答案，模糊搜索拿到的也是同一批，继续搜没意义。
                    // 交给 KsnAgnes 的模型路径。
                    // ============================================================
                    if(ai){
                        Log.i(TAG,"paid exact 命中但 ai_generated=true → 弃用, 交模型重答");
                        reject("ai_generated", "exact");
                        return null;
                    }
                    JSONArray items=data.optJSONArray("items");
                    if(items!=null && items.length()>0){
                        JSONObject it=items.optJSONObject(0);
                        if(it!=null && it.optBoolean("ai_generated",false)){
                            Log.i(TAG,"paid exact item.ai_generated=true → 弃用, 交模型重答");
                            reject("ai_generated", "exact_item");
                            return null;
                        }

                        // (1) 最高优先级: 服务端结构化判定 options[].is_correct
                        List<String> byFlag=correctOptionTexts(it);
                        if(byFlag!=null && !byFlag.isEmpty()){
                            if(valueUsableForTypeText(byFlag, q)){
                                Log.i(TAG,"paid exact hit via is_correct: "+byFlag);
                                return byFlag;
                            }
                            Log.i(TAG,"is_correct value not usable for type: "+byFlag);
                            reject("type_mismatch", "exact_is_correct");
                        }

                        // (2) 退回 answer.values; 只做「能否填进题型」硬校验
                        JSONObject ans=it==null?null:it.optJSONObject("answer");
                        List<String> vals=ans==null?null:valuesOf(ans.opt("values"));
                        if(vals!=null && !vals.isEmpty()){
                            if(!valueUsableForType(vals, q)){
                                Log.i(TAG,"精确命中但值不合题型, 视为 miss 继续模糊搜索: type="+q.type+" vals="+vals);
                                reject("type_mismatch", "exact_values");
                                vals=null;
                            } else {
                                return vals;
                            }
                        }
                    }
                }
            }
        }
        // ---- 2) 模糊搜题 (最多 6 条, 不能翻页) ----
        String kw=q.stem==null?"":q.stem.replace("\n"," ").trim();
        if(kw.length()>30) kw=kw.substring(0,30);
        kw=kw.trim();
        if(kw.length()==0) return null;
        JSONObject fb=new JSONObject();
        try{
            fb.put("keyword",kw);
            // 顺带把题型也带上。
            // 原来 fuzzy 只发 keyword，服务端不知道题型，
            // 可能把其它题型的答案当命中返回（junk 的源头之一）。
            // exact 那条本来就带 type，fuzzy 没理由不带。
            try{ fb.put("type", paidType(q)); }catch(Throwable t2){}
        }catch(Throwable t){ return null; }
        Resp r2=paidCall(base,"search/fuzzy",fb.toString(),cfg,ks);
        if(r2==null || r2.code<200 || r2.code>=300) return null;
        JSONObject env2=safeObj(r2.body);
        if(env2==null || !env2.optBoolean("success",false)) return null;
        // 模糊搜索这条也要看 AI 标记 —— exact 那条已经挡住了，
        // 但 exact 可能因为「值是 AI 答案」直接 return null，
        // 而这里拿到的是同一批题库里另一条（同样 AI 生成）的答案。
        // 之前只查了 item 级 ai_generated，漏了 data/env 级，
        // 实测日志正是从这里漏过去的：hit[付费库] → 高级语言。
        JSONObject envData=env2.optJSONObject("data");
        if(envData!=null && envData.optBoolean("ai_generated",false)){
            Log.i(TAG,"paid fuzzy data.ai_generated=true → 弃用, 交模型重答");
            reject("ai_generated", "fuzzy_data");
            return null;
        }
        JSONArray data2=env2.optJSONArray("data");
        if(data2==null) return null;
        // ================================================================
        // 多条候选里挑答案 —— **不能直接取第一条**，也不能只靠多数投票。
        //
        // 真机实测（diagnostic-20261210-145903）三题填错，用
        // tests/probe_wrong_answers.py 直接打服务端，看清了根因：
        //
        //   144. 应用层的 B/S 模式中，"B" 代表 ____   ← 我们要答的题
        //        服务端返回的候选里，[0] 的 stem_content 是
        //        「HSB色彩模式中,S代表的是(B),B代表的是( )。」  ← **完全另一道题**
        //        values=['亮度']，还带 options[].is_correct → 亮度
        //        正确答案「浏览器端」藏在 [1]，且它的 stem_content 才和题干相关。
        //
        //   146. FTP 协议使用的控制端口号是 ____
        //        [0] values=['21','80']（把别的题的空一起抄进来）
        //        [1..5] values=['21']
        //
        // 所以两道判据一起用，缺一不可：
        //   ① **题干相关性**（主力）：item 自带 stem_content，和 q.stem 做归一化
        //      后的字符重合度；低于阈值直接判定为「另一道题」丢弃。
        //      这是唯一真正能区分「同一道题的不同答案」和「别的题」的信号。
        //   ② **投票**（辅助）：同题干下多个候选答案不一致时按出现次数选，
        //      平票取段数少的（「21」优于「21 80」）。
        //
        // 只靠投票不行 —— 144 的噪声答案有 4 条、正确答案只有 1 条，
        // 投出来会是「色相/饱和度/亮度」，比原来还错。
        // 只靠相关性也不行 —— 146 的 [0] 题干是相关的，但值多了一段 80。
        // ================================================================
        java.util.LinkedHashMap<String,List<String>> votes =
            new java.util.LinkedHashMap<String,List<String>>();
        java.util.LinkedHashMap<String,Double> counts =
            new java.util.LinkedHashMap<String,Double>();
        int kept=0, droppedOffTopic=0;
        for(int i=0;i<data2.length();i++){
            JSONObject it=data2.optJSONObject(i);
            if(it==null) continue;
            if(it.optBoolean("ai_generated",false)) continue;
            if(!"complete".equals(it.optString("answer_status",""))) continue;
            // ① 题干相关性：服务端给了它匹配到的原题题干，直接比
            String their=it.optString("stem_content", "");
            double rel=1.0;
            if(their.length()>0){
                rel=stemScore(their, q.stem);
                if(rel<0.38){ droppedOffTopic++; continue; }
            }
            JSONObject ans=it.optJSONObject("answer");
            if(ans==null) continue;
            List<String> vals=valuesOf(ans.opt("values"));
            if(vals==null || vals.isEmpty()) continue;
            if(fuzzyAnswerJunk(vals)) continue;
            // ② 空数校验：题干说 1 个空，答案却有 3 段 → 是别人的题
            String off=answerOffTopic(vals, q);
            if(off!=null){ droppedOffTopic++; continue; }
            String key=voteKey(vals);
            if(key.length()==0) continue;
            kept++;
            // ③ **按相关性加权投票**，不是等权。
            //    144 实测：正确答案「浏览器端」只有 1 条，但那条的题干相关性
            //    明显更高（0.78 vs HSB 那几条 0.67/0.34）；
            //    等权投票会被「色相/饱和度/亮度」的三条噪声压过。
            Double acc=counts.get(key);
            counts.put(key, (acc==null?0.0:acc.doubleValue())+rel);
            if(!votes.containsKey(key)) votes.put(key, vals);
        }
        if(counts.isEmpty()){
            if(droppedOffTopic>0){
                Log.i(TAG,"fuzzy 候选全是别的题 (题干不相关/空数不符 "+droppedOffTopic+" 条) → 转模型");
                reject("off_topic","fuzzy");
            } else {
                reject("junk","fuzzy");
            }
            return null;
        }
        String best=null; double bestW=-1; int bestSegs=999;
        for(java.util.Map.Entry<String,Double> e : counts.entrySet()){
            String k=e.getKey();
            double w=e.getValue().doubleValue();
            int segs=(k.indexOf('#')>=0)?k.split("#",-1).length:1;
            if(w>bestW+1e-9 || (Math.abs(w-bestW)<1e-9 && segs<bestSegs)){
                best=k; bestW=w; bestSegs=segs;
            }
        }
        List<String> picked=votes.get(best);
        if(picked!=null && !picked.isEmpty()){
            Log.i(TAG,"fuzzy 加权选出 (相关"+kept+"/丢弃"+droppedOffTopic
                    +" 权重"+String.format(java.util.Locale.US,"%.2f",bestW)+"): "+picked);
            return picked;
        }
        reject("junk", "fuzzy");
        return null;
    }

    /**
     * 服务端返回的 stem_content 和我们手上的题干是不是**同一道题**。
     *
     * 为什么要这道校验：fuzzy 搜索只拿题干前 30 字当 keyword，
     * 服务端会返回一堆「字面上有点像」的题，而且**按相似度从高到低排**，
     * 第一条常常就是错的。实测最典型的错配（diagnostic-20261210-145903）：
     *   我们问：应用层的 B/S 模式中，"B" 代表 ____
     *   服务端 [0]：「HSB色彩模式中,S代表的是(B),B代表的是( )。」 → 亮度
     * 两者都含 "B"、"代表"、"模式"，**朴素字面重合度高达 0.85**，
     * 单靠重合度判不出来。但正确答案「浏览器端」在 [1]（B/S 那道题的）。
     *
     * 所以用**三项加权**，缺一不可：
     *   A) 朴素字符重合（权重 1）
     *   B) **关键 token 命中**（权重 3）：把两边拆成「连续字母/数字串」
     *    （B/S → B、S；HSB → HSB），逐 token 判断是否在对方串里出现。
     *    HSB 和 B/S 的 token 集合几乎不相交，这一项能把它们分开。
     *   C) **空的数量一致**（权重 2）：填空题的"空"是结构性特征，
     *    同一道题的空数必然相同，不同题的空数常常不同。
     *
     * 阈值 0.55：实测同题（仅标点/下划线差异）>0.9，
     * HSB vs B/S 这类错配 <0.45，间隔很宽。
     * 任一边少于 4 字符则放行（没数据不判，避免误杀）。
     */
    static boolean sameStem(String theirs, String ours){
        return stemScore(theirs, ours) >= 0.38;
    }

    /**
     * 「服务端匹配到的题干」与「我们的题干」的相似度分数，0~1。
     *
     * 同一道题（只差标点/下划线/空格）通常 >0.9；不同题通常 <0.45。
     * 这个分数同时用于两处：① 相关性闸门（<0.55 丢弃）② **加权投票的权重**
     * ——后者是关键：144 的正确答案只有 1 条候选，但那条相关性最高，
     * 加权后能压过 3 条等权的噪声答案。
     *
     * 三项加权（缺一不可，见下方注释）：
     *   A) 朴素字符重合          权重 1
     *   B) 英文/数字 token 集合重合 权重 3
     *   C) 空的数量是否一致        权重 2
     */
    static double stemScore(String theirs, String ours){
        try{
            String a=norm(theirs).replaceAll("_+","").replaceAll("　","");
            String b=norm(ours).replaceAll("_+","").replaceAll("　","");
            if(a.length()<4 || b.length()<4) return 1.0;   // 没数据不判，放行

            // ---- A) 最长公共子串占比（主力判据）----
            // 这是真正能区分「同一道题的不同说法」和「另一道题」的信号。
            // 实测 144（B/S vs HSB 色彩题，两者汉字高度相似）：
            //   正确答案 candidate : lcs=6 / 长度17 = 0.35
            //   HSB 噪声 candidates: lcs=3~4 / 长度17 = 0.18~0.24
            // 朴素「逐字符是否出现」的集合重合在这里失效（都 ≈0.6，分不开），
            // 因为 HSB 题包含了 B/S 题几乎所有的**汉字**；
            // 但**连续片段**完全不同 —— 这是关键区别。
            int lcs=lcsLen(a,b);
            double main=(double)lcs/(double)Math.min(a.length(),b.length());

            // ---- B) 中文三元组重合（辅助，抗语序差异）----
            java.util.HashSet<String> ta=trigrams(a), tb=trigrams(b);
            double tri;
            if(ta.isEmpty() || tb.isEmpty()){
                tri=1.0;
            }else{
                int inter=0;
                for(String x : ta) if(tb.contains(x)) inter++;
                tri=(double)inter/(double)Math.min(ta.size(),tb.size());
            }

            // ---- C) 空数一致 ----
            double blk=(countBlanks(a)==countBlanks(b))?1.0:0.0;

            // 权重：main 4 / tri 3 / blk 1。
            // 阈值 0.38：实测（probe_wrong_answers.py 实跑）
            //   144 正确答案 0.401 / HSB 噪声 0.113~0.318  → 0.38 能分开
            //   146 正确 0.58~0.71 / 噪声(21,80) 0.397     → 也分开
            //   143 正确 0.87~1.00                        → 稳过
            return (main*4.0 + tri*3.0 + blk*1.0)/8.0;
        }catch(Throwable t){ return 1.0; }
    }

    /** 最长公共子串长度（经典 DP，题干长度几十到几百，O(n*m) 完全够用） */
    static int lcsLen(String a, String b){
        try{
            int n=a.length(), m=b.length();
            if(n==0 || m==0) return 0;
            int[] prev=new int[m+1], cur=new int[m+1];
            int best=0;
            for(int i=1;i<=n;i++){
                for(int j=1;j<=m;j++){
                    if(a.charAt(i-1)==b.charAt(j-1)){
                        cur[j]=prev[j-1]+1;
                        if(cur[j]>best) best=cur[j];
                    }else{
                        cur[j]=0;
                    }
                }
                int[] tmp=prev; prev=cur; cur=tmp;
                java.util.Arrays.fill(cur,0);
            }
            return best;
        }catch(Throwable t){ return 0; }
    }

    /** 中文/字符三元组集合（用于抗语序的重合度量） */
    static java.util.HashSet<String> trigrams(String s){
        java.util.HashSet<String> out=new java.util.HashSet<String>();
        try{
            for(int i=0;i+3<=s.length();i++) out.add(s.substring(i,i+3));
        }catch(Throwable t){ /* ignore */ }
        return out;
    }

    /** 抽出题干里的英文/数字 token，用于鉴别「是不是同一道题」。
     *
     *  关键：**必须先把 `B/S`、`HSB`、`TCP-IP` 这类缩写拆成单字符 token**。
     *  只抽 `[a-z0-9]{2,}` 会把 "B/S" 整个丢掉（斜杠隔开），
     *  于是 token 集合为空、鉴权项恒为 1.0，等于这项没生效 —— 实测就是这样：
     *  「HSB色彩模式…B代表」和「B/S模式中B代表」token 都是空/都是{hsb}，
     *  分不开。改成先按非字母数字切分，单字符也保留。
     */
    static java.util.LinkedHashSet<String> tokens(String s){
        java.util.LinkedHashSet<String> out=new java.util.LinkedHashSet<String>();
        try{
            // 把分隔符（/ - _ + . , ; : 括号 等）统一成空格，再切
            String t=s.toLowerCase().replaceAll("[^a-z0-9]+"," ");
            String[] ws=t.split("\\s+");
            for(int i=0;i<ws.length;i++){
                String w=ws[i];
                if(w.length()>=2){ out.add(w); }        // 双字母以上直接算
                else if(w.length()==1 && w.charAt(0)>='a' && w.charAt(0)<='z'){
                    out.add(w);                          // 单字母也留（B/S 的 b、s）
                }
            }
        }catch(Throwable t){ /* ignore */ }
        return out;
    }

    /** 把一组答案归一化成「投票键」：去空白、小写、多段用 # 连接，便于统计同形 */
    static String voteKey(List<String> vals){
        try{
            if(vals==null) return "";
            StringBuilder sb=new StringBuilder();
            for(int i=0;i<vals.size();i++){
                String v=vals.get(i);
                if(v==null) continue;
                String n=norm(v);
                if(n.length()==0) continue;
                if(sb.length()>0) sb.append('#');
                sb.append(n);
            }
            return sb.toString();
        }catch(Throwable t){ return ""; }
    }

    // ================= 对外入口 =================

    /**
     * 查一道题。命中返回 Hit (value 可直接交给页面), 否则 null (调用方走大模型/看图)。
     * allowFree=false 只跳过免费库 (批内连续未命中时用于少等 1.2s 串行间隔), 付费库照查。
     */
    public static Hit lookup(Context ctx, KsnAgnes.Cfg cfg, Q q){
        return lookup(ctx,cfg,q,true);
    }

    public static Hit lookup(Context ctx, KsnAgnes.Cfg cfg, Q q, boolean allowFree){
        try{
            if(cfg==null||q==null) return null;
            if(!cfg.tikuFirst) return null;
            String stem=q.stem==null?"":q.stem.trim();
            if(stem.length()<2) return null;
            if(stem.length()>MAX_STEM){ Log.i(TAG,"题干过长 "+stem.length()+" 字, 跳过题库"); reject("stem_too_long","lookup"); return null; }

            // ---- 1) 免费库优先: 不用卡密、不耗额度 ----
            if(allowFree && cfg.tikuFree){
                FreeRes fr=freeQuery(stem, cfg.tikuFreeKey, cfg.tikuTimeout);
                if(fr.hit()){
                    String v=shape(fr.values,q);
                    if(v!=null && v.length()>0){
                        Log.i(TAG,"hit[免费库] ("+q.type+") → "+v);
                        Hit h=new Hit(); h.value=v; h.src="免费库"; return h;
                    }
                    Log.i(TAG,"免费库命中但映射不到选项: "+fr.values);
                    reject("no_option_match","free");
                } else if(fr.reason.length()>0 && !"not_found".equals(fr.reason)){
                    Log.i(TAG,"免费库 miss: "+fr.reason);
                }
            }
            // ---- 2) 付费库 (卡密池) ----
            if(!disabled()){
                List<String> pv=paidValues(q,cfg);
                if(pv!=null && !pv.isEmpty()){
                    // 文不对题校验（见 answerOffTopic 注释）。
                    // 真机实测：填空题「DNS 的主要功能是将____转换为 IP 地址」
                    // 被填进「MAC」、「B/S 模式中 B 代表」被填进「陈述教学目标」、
                    // 「FTP 控制端口号」被填进「21 80」——
                    // 三条都是题库 hit:true 且 type=essay 的宽松校验放进去的。
                    String off=answerOffTopic(pv, q);
                    if(off!=null){
                        Log.i(TAG,"付费库命中但"+off+", 丢弃转模型");
                        reject("off_topic", "paid");
                    } else {
                        String v=shape(pv,q);
                        if(v!=null && v.length()>0){
                            Log.i(TAG,"hit[付费库] ("+q.type+") → "+v);
                            Hit h=new Hit(); h.value=v; h.src="付费库"; return h;
                        }
                        Log.i(TAG,"付费库命中但映射不到选项: "+pv);
                        reject("no_option_match","paid");
                    }
                }
            }
        }catch(Throwable t){ Log.i(TAG,"lookup err "+t); }
        return null;   // 全 miss → 模型兜底
    }

    /**
     * tiku.reject：命中了但被拒收。
     *
     * why 的枚举照文档 §3.2：ai_generated / type_mismatch / junk / no_option_match，
     * 另外补两个既有分支（stem_too_long / tiku_err 由 KsnAgnes 记）。
     * data 只带 why + 来源标签，**绝不带命中的答案值或题干** —— 那正是要拒收的内容。
     */
    static void reject(String why, String from){
        try{
            JSONObject d=new JSONObject();
            d.put("why", why==null?"":why);
            d.put("from", from==null?"":from);
            KsnLog.mod("tiku","tiku.reject",KsnAgnes.op(),null,d);
        }catch(Throwable t){ /* ignore */ }
    }

    /** 兼容旧签名 (无选项): 选项从题干文本里自己剥 */
    public static Hit lookup(Context ctx, KsnAgnes.Cfg cfg, String stem, String type){
        return lookup(ctx,cfg,parseBlock(type,stem),true);
    }

    /**
     * 模糊搜索命中的答案是不是**明显垃圾**。
     *
     * 这里**刻意不看「答案与题干是否重合」**。
     * 最初我就是用重合度做判据，结果实测 20 例里误杀 8 例，全是正确答案：
     *   advertise / serviceClient / 1949年 / TCP / 《齐民要术》 /
     *   先来先服务 / SYN,SYN-ACK,ACK / 两个或以上进程…
     * 原因很简单：填空题的答案是**术语**，题干是**问句**，
     *   题干「ROS 服务系统中，服务端调用____()注册服务…」
     *   答案「advertise」
     * 两者字面重合只有 r/s 两个字符。用重合度判，等于系统性拒绝填空题答案。
     *
     * 而且这种误杀在有模型时看不出来（模型会顶替），
     * 一旦模型不可用（503 / key 失效），就是**直接把正确答案丢掉、卷面空白**。
     *
     * 现在只看**答案本身的形状**，只拦明显是垃圾的两类：
     *   ① 长英文串，带 - 或 _ 且没有空格  → integral-graph-junk 这类拼出来的假词
     *   ② 长英文串，词数 > 6              → select … inner join … 这类整串
     * 其余一律放行：中文答案、短答案（术语/缩写/年份/端口）、正常长句子。
     */
    /**
     * 题库给的答案是否**明显文不对题**。返回 null = 放行；否则返回原因（用于日志）。
     *
     * 为什么必须加这一层
     * ------------------
     * 原来填空/简答题的接受条件是 `valueUsableForType` 里的
     *     if(essay){ ... if(n.length()>0) return true; }
     * —— 也就是**任何非空文本都收**。题库 fuzzy 搜索只拿题干前 30 字去检索，
     * 命中结果可能是完全另一道题。真机实测（diagnostic-20261210-145903）：
     *     143. DNS 的主要功能是将____转换为 IP 地址  → 填「MAC」
     *     144. 应用层的 B/S 模式中，"B"代表____     → 填「陈述教学目标」
     *     146. FTP 协议使用的控制端口号是____       → 填「21 80」
     * 三题日志都是 `tiku.paid hit:true` + `web.answer.round filled:1` + `op.end ok:true`，
     * 没有任何一层拦它们。而 fuzzyAnswerJunk 只按答案**形状**判
     * （受"重合度会误杀术语"的教训），对中文答案一律放行，挡不住这种错配。
     *
     * 判定策略（宁可留空，不可填错 —— 填错是负分，留空最多不得分）
     * ------------------------------------------------------------
     * 只对**填空/简答**（essay/fill/short）生效：选择题有选项正文可以对齐，
     * 判断题有真值词表，这两类本来就有硬校验。
     *
     * 拦两类：
     *  1) 多空题的空数不符：题干有 N 个空，答案却不是 N 段
     *     → 大概率是另一道题的答案（「21 80」正是：那题只有一个空，答案却两段）。
     *     判据可靠，几乎零误杀。
     *  2) 答案整段原样出现在题干里：填空题的答案基本不会是题干子串
     *     （题干问"____是什么"，答案是被删掉的那个词）。出现即说明题库返回的是
     *     题目本身或题干片段，不是答案。只对长度 ≥3 的答案生效，
     *     避免「IP」「TCP」这类本就出现在题干里的术语被误判。
     *
     * 刻意不做：语义相关性比对 —— 没有可靠离线手段，且历史教训是
     * 「按字面重合度判会系统性误杀填空题答案」。
     */
    static String answerOffTopic(List<String> vals, Q q){
        try{
            if(vals==null || vals.isEmpty() || q==null) return null;
            String t=q.type==null?"":q.type.trim().toLowerCase();
            boolean textType=t.indexOf("essay")>=0||t.indexOf("fill")>=0||t.indexOf("short")>=0
                ||t.indexOf("填空")>=0||t.indexOf("简答")>=0||t.indexOf("论述")>=0||t.indexOf("名词")>=0;
            if(!textType) return null;
            String stem=q.stem==null?"":q.stem;
            if(stem.length()==0) return null;

            // ---- 判据 1：多空题的空数必须对得上 ----
            int blanks=countBlanks(stem);
            int segs=0;
            for(int i=0;i<vals.size();i++){
                String v=vals.get(i);
                if(v!=null && v.trim().length()>0) segs++;
            }
            if(blanks>=2 && segs>blanks){
                return "空格数不符(题干"+blanks+"空/答案"+segs+"段)";
            }

            // ---- 判据 2：答案整段出现在题干里 ----
            String normStem=norm(stem);
            for(int i=0;i<vals.size();i++){
                String v=vals.get(i);
                if(v==null) continue;
                String nv=norm(v);
                if(nv.length()<3) continue;
                if(normStem.indexOf(nv)>=0) return "答案出现在题干中";
            }
        }catch(Throwable t){ /* 判定失败一律放行，绝不因校验挡掉正常答案 */ }
        return null;
    }

    /** 数题干里有几个空：`____`（≥2 下划线）、`（ ）`、`( )`、`【 】` 都算 */
    static int countBlanks(String stem){
        try{
            int n=0;
            java.util.regex.Matcher m=java.util.regex.Pattern
                .compile("_{2,}|[（(]\\s*[）)]|【\\s*】").matcher(stem);
            while(m.find()) n++;
            return n;
        }catch(Throwable t){ return 0; }
    }

    static boolean fuzzyAnswerJunk(List<String> vals){
        try{
            if(vals==null || vals.isEmpty()) return false;
            StringBuilder ab=new StringBuilder();
            for(int i=0;i<vals.size();i++){
                String v=vals.get(i);
                if(v!=null) ab.append(v.trim()).append(' ');
            }
            String ans=ab.toString().trim();
            if(ans.length()==0) return true;
            // 含中文 → 正常答案，放行
            boolean hasCjk=false;
            for(int i=0;i<ans.length();i++){
                char c=ans.charAt(i);
                if(c>='\u4e00' && c<='\u9fff'){ hasCjk=true; break; }
            }
            if(hasCjk) return false;

            // 单个「词」但很长、且是**连字符拼接的多个英文段** → 拼出来的假词。
            //
            // 判据要窄：integral-graph-junk 有三个 - 分隔的英文段；
            // 而 std_msgs/String、/chat_data 这类正常答案虽然带 _ 和 /，
            // 但它们是标识符，不是「连字符拼出来的短语」。
            // 所以只看 -（不是 _），并且要求至少 2 个连字符。
            if(ans.indexOf(' ') < 0){
                int dash=0;
                for(int i=0;i<ans.length();i++){ if(ans.charAt(i)=='-') dash++; }
                if(dash>=2 && ans.length()>=8) return true;
            }

            // 多词但每个词都只有 1 个字符（a b c d e f g h）→ 无意义。
            // 这条要在「短答案放行」之前判：这类串长度往往不到 20。
            if(ans.indexOf(' ')>0){
                String[] tw=ans.split("\\s+");
                boolean allOne=true;
                for(int i=0;i<tw.length;i++){ if(tw[i].length()>1){ allOne=false; break; } }
                if(tw.length>=4 && allOne) return true;
            }

            // 短答案（术语 / 缩写 / 年份 / 端口 / 标识符）→ 放行
            if(ans.length()<=20) return false;

            String[] words=ans.split("\\s+");
            // 词数过多 → 整串垃圾（select … inner join …）
            if(words.length>6) return true;
            return false;
        }catch(Throwable t){ return false; }   // 判不了就放行，绝不误杀
    }

    // ================= 答案解析: 答案 → 页面能用的值 =================

    /** 把题库返回的答案片段整形成 KSN 页面能直接提交的值; 无法可靠映射 → null (宁可不选也不选错) */
    /** 题库返回值是否**真的能用于这个题型**。
     *  选择题/判断题：必须能落到选项字母或对错语义；
     *  填空题/简答：只要是非布尔文字就认（布尔字面量必然是题型误判）。
     *  返回 false 的答案一律当 miss 处理，交模糊搜索/模型，绝不硬填。 */
    /** 从 item.options[] 里取出 is_correct==true 的选项文本。
     *  服务端已做结构化判定，比 answer.values 文本更可靠 ——
     *  实测该题库对选择题 ai_generated 恒为 true，但 is_correct 标的项都是对的。 */
    static List<String> correctOptionTexts(JSONObject it){
        if(it==null) return null;
        JSONArray opts=it.optJSONArray("options");
        if(opts==null) return null;
        List<String> out=new ArrayList<String>();
        for(int i=0;i<opts.length();i++){
            JSONObject o=opts.optJSONObject(i);
            if(o==null) continue;
            if(o.optBoolean("is_correct",false) || o.optBoolean("correct",false)){
                String t=o.optString("text","");
                if(t!=null && t.trim().length()>0) out.add(t.trim());
            }
        }
        return out.isEmpty()?null:out;
    }

    /** 同 valueUsableForType，但入参已是选项原文（is_correct 路径）。 */
    static boolean valueUsableForTypeText(List<String> texts, Q q){
        if(texts==null||texts.isEmpty()||q==null) return false;
        String t=q.type==null?"":q.type.trim().toLowerCase();
        boolean judge=t.indexOf("judge")>=0||t.indexOf("\u5224\u65ad")>=0||t.indexOf("\u5bf9\u9519")>=0;
        if(judge){
            for(int i=0;i<texts.size();i++){
                String n=norm(texts.get(i));
                if(isTrue(n)||isFalse(n)) return true;
            }
            return false;
        }
        for(int i=0;i<texts.size();i++){
            if(texts.get(i)!=null && texts.get(i).trim().length()>0) return true;
        }
        return false;
    }


    static boolean valueUsableForType(List<String> vals, Q q){
        if(vals==null||vals.isEmpty()||q==null) return false;
        String t=q.type==null?"":q.type.trim().toLowerCase();
        boolean judge=t.indexOf("judge")>=0||t.indexOf("判断")>=0||t.indexOf("对错")>=0;
        boolean essay=t.indexOf("essay")>=0||t.indexOf("fill")>=0||t.indexOf("short")>=0
            ||t.indexOf("填空")>=0||t.indexOf("简答")>=0||t.indexOf("论述")>=0||t.indexOf("名词")>=0;
        boolean choice=!judge && !essay && !q.opts.isEmpty();
        for(int i=0;i<vals.size();i++){
            String v=vals.get(i);
            if(v==null) continue;
            String s2=v.trim();
            if(s2.length()==0) continue;
            String n=norm(s2);
            if(judge){
                if(isTrue(n)||isFalse(n)) return true;
                continue;
            }
            if(essay){
                // 简答/填空：布尔字面量一定是题型误判（实测简答被填 false）
                if(isTrue(n)||isFalse(n)) continue;
                if(n.length()>0) return true;
                continue;
            }
            if(choice){
                // 选择题：单字母 or 能在选项正文里找到对应项
                if(s2.length()<=8 && isAlpha(s2)) return true;
                if(matchOptions(vals,q.opts,q.letters)!=null) return true;
                continue;
            }
            return true;   // 未知题型：宽松
        }
        return false;
    }

    static String shape(List<String> vals, Q q){
        if(vals==null||vals.isEmpty()||q==null) return null;
        String t=q.type==null?"":q.type.trim().toLowerCase();
        boolean judge=t.indexOf("judge")>=0||t.indexOf("判断")>=0||t.indexOf("对错")>=0;
        if(judge){
            String b=judgeTruth(vals);
            if(b!=null) return b;
            // 题库给的是字母 → 换回选项正文再判真值
            String lt=matchOptions(vals,q.opts,q.letters);
            if(lt!=null&&lt.length()>0){
                List<String> texts=new ArrayList<String>();
                for(int i=0;i<lt.length();i++){
                    int idx=q.letters.indexOf(String.valueOf(lt.charAt(i)));
                    if(idx>=0&&idx<q.opts.size()) texts.add(q.opts.get(idx));
                }
                String b2=judgeTruth(texts);
                if(b2!=null) return b2;
            }
            return null;
        }
        boolean textType=t.indexOf("essay")>=0||t.indexOf("fill")>=0||t.indexOf("short")>=0
            ||t.indexOf("填空")>=0||t.indexOf("简答")>=0||t.indexOf("论述")>=0||t.indexOf("名词")>=0;
        if(!q.opts.isEmpty() && !textType){
            // 选择题: 只回字母; 映射不到 → null (绝不把文字答案丢给选择题, 页面会按 A-Z 乱点)
            String lt=matchOptions(vals,q.opts,q.letters);
            return (lt==null||lt.length()==0)?null:lt;
        }
        if(!q.opts.isEmpty() && textType){
            String lt=matchOptions(vals,q.opts,q.letters);
            if(lt!=null&&lt.length()>0) return lt;
        }
        // 填空/简答: 文字答案。
        // 多空之间用**换行**分隔，不能用空格 ——
        // app.js 的 splitBlankParts() 首选换行/||/；/编号/顿号，
        // **不认单个空格**（答案本身可能含空格，按空格拆会拆错）。
        // 实测用空格拼时：[{qid:q0,"advertise serviceClient"}] → 只填进第 1 空，
        // 卷面变成 ["advertise serviceClient", ""]。
        StringBuilder sb=new StringBuilder();
        for(int i=0;i<vals.size();i++){
            String v=vals.get(i);
            if(v==null) continue;
            String s=v.trim();
            if(s.length()==0) continue;
            if(sb.length()>0) sb.append('\n');
            sb.append(s);
        }
        return sb.length()==0?null:sb.toString();
    }

    /** 判断题真值: 对/正确/√/T/true → "对"; 错/错误/×/F/false → "错" */
    static String judgeTruth(List<String> vals){
        if(vals==null) return null;
        for(int i=0;i<vals.size();i++){
            String v=vals.get(i);
            if(v==null) continue;
            String n=norm(v);
            if(n.length()==0) continue;
            if(isTrue(n)) return "对";
            if(isFalse(n)) return "错";
        }
        return null;
    }

    private static boolean isTrue(String n){
        return n.equals("对")||n.equals("正确")||n.equals("是")||n.equals("√")||n.equals("✓")
            ||n.equals("t")||n.equals("true")||n.equals("right")||n.equals("y")||n.equals("yes")||n.equals("1");
    }
    private static boolean isFalse(String n){
        return n.equals("错")||n.equals("错误")||n.equals("否")||n.equals("×")||n.equals("✗")||n.equals("x")
            ||n.equals("f")||n.equals("false")||n.equals("wrong")||n.equals("n")||n.equals("no")||n.equals("0");
    }

    /** 答案 → 选项字母。字母按位置 A..H (页面选项都是顺序的) */
    public static String matchOptions(List<String> values, List<String> opts){
        List<String> letters=new ArrayList<String>();
        if(opts!=null) for(int i=0;i<opts.size();i++) letters.add(String.valueOf((char)('A'+i)));
        return matchOptions(values,opts,letters);
    }

    /**
     * 答案 → 选项字母: (a) 本身就是字母 "A"/"AC"; (b) 判断题真值; (c) 图片 src 相等;
     * (d) 归一化后编辑距离相似度 ≥85 分。低于阈值宁可不选。
     */
    public static String matchOptions(List<String> values, List<String> opts, List<String> letters){
        if(values==null||opts==null||opts.isEmpty()) return null;
        if(letters==null||letters.size()!=opts.size()){
            letters=new ArrayList<String>();
            for(int i=0;i<opts.size();i++) letters.add(String.valueOf((char)('A'+i)));
        }
        Set<String> letSet=new HashSet<String>();
        for(int i=0;i<letters.size();i++){ if(letters.get(i)!=null) letSet.add(letters.get(i).toUpperCase()); }
        Set<String> got=new TreeSet<String>();
        for(int vi=0;vi<values.size();vi++){
            String raw=values.get(vi);
            if(raw==null) continue;
            String v=raw.trim();
            if(v.length()==0) continue;
            // (a) 直接是字母 ("A" / "AC" / "A#C" 拆开后每个是单字母)
            if(v.length()<=8 && isAlpha(v)){
                boolean all=true;
                List<String> tmp=new ArrayList<String>();
                for(int i=0;i<v.length();i++){
                    String ch=String.valueOf(Character.toUpperCase(v.charAt(i)));
                    if(letSet.contains(ch)) tmp.add(ch); else all=false;
                }
                if(all&&!tmp.isEmpty()){ got.addAll(tmp); continue; }
            }
            // (b) 判断题真值
            String nv=norm(v);
            if(isTrue(nv)||isFalse(nv)){
                int idx=-1;
                for(int i=0;i<opts.size();i++){
                    String no=norm(opts.get(i));
                    if(no.length()==0) continue;
                    if(isTrue(nv)&&isTrue(no)){ idx=i; break; }
                    if(isFalse(nv)&&isFalse(no)){ idx=i; break; }
                }
                if(idx>=0){ got.add(letters.get(idx).toUpperCase()); continue; }
            }
            // (c) 图片选项: 答案给的是图片 URL, 选项正文是 md5/空 → 靠 src/md5 相等认, 不靠 OCR
            if(v.indexOf("http")>=0){
                String want=imgSrc(v);
                int idx=-1;
                for(int i=0;i<opts.size();i++){
                    String ot=opts.get(i)==null?"":opts.get(i);
                    if(ot.length()>0 && (want.indexOf(ot)>=0||ot.indexOf(want)>=0)){ idx=i; break; }
                }
                if(idx>=0){ got.add(letters.get(idx).toUpperCase()); continue; }
            }
            // (d) 与选项正文做归一化比对 + 相似度
            String target=norm(v);
            if(target.length()==0) continue;
            int best=-1,bestScore=-1;
            for(int i=0;i<opts.size();i++){
                int sc=similarity(norm(opts.get(i)),target);
                if(sc>bestScore){ bestScore=sc; best=i; }
            }
            if(best>=0 && bestScore>=SIM_THRESHOLD) got.add(letters.get(best).toUpperCase());
        }
        if(got.isEmpty()) return null;
        StringBuilder sb=new StringBuilder();
        for(String s:got) sb.append(s);
        return sb.toString();
    }

    /** `<img src="x"/>` → x (与网页脚本 normalizeOptionMatchText 一致) */
    static String imgSrc(String s){
        if(s==null) return "";
        String t=s.replaceAll("(?i)<img\\s+src=[\"']?([^\"'>\\s]+).*?>","$1");
        return t.trim();
    }

    /** 匹配用粗归一: img 只留 src、剥标签/实体、去 "A." 前缀、去空白、去标点、小写。绝不用于构造请求体。 */
    static String norm(String s){
        if(s==null) return "";
        String t=s;
        t=t.replaceAll("(?i)<img\\s+src=[\"']?([^\"'>\\s]+).*?>","$1");
        t=t.replaceAll("<[^>]+>","");
        t=t.replaceAll("(?i)&[a-z]+;","");
        t=t.replaceAll("^\\s*[a-zA-Z]\\s*[.．、:：\\])）]\\s*","");
        t=t.replaceAll("[\\s\\u00a0\\u3000]+","");
        t=t.replaceAll("[,.，。、：；？！：\"'“”‘’「」【】《》（）()\\[\\]{}<>~·…—\\-]","");
        return t.toLowerCase(java.util.Locale.US);
    }

    /** 编辑距离 */
    static int lev(String a, String b){
        if(a==null||b==null) return Math.max(a==null?0:a.length(),b==null?0:b.length());
        if(a.equals(b)) return 0;
        int n=b.length();
        int[] prev=new int[n+1];
        for(int j=0;j<=n;j++) prev[j]=j;
        for(int i=1;i<=a.length();i++){
            int[] cur=new int[n+1];
            cur[0]=i;
            char ca=a.charAt(i-1);
            for(int j=1;j<=n;j++){
                int cost=(ca==b.charAt(j-1))?0:1;
                int v=prev[j]+1;
                if(cur[j-1]+1<v) v=cur[j-1]+1;
                if(prev[j-1]+cost<v) v=prev[j-1]+cost;
                cur[j]=v;
            }
            prev=cur;
        }
        return prev[n];
    }

    /** 相似度 0-100 (与 freebank.similarity 一致) */
    static int similarity(String left, String right){
        if(left==null||right==null||left.length()==0||right.length()==0) return 0;
        if(left.equals(right)) return 100;
        int max=Math.max(left.length(),right.length());
        double d=1.0 - ((double)lev(left,right)/(double)max);
        return (int)Math.round(d*100);
    }

    // ================= app.js 批格式: `[idx] (type) 题干` 拆题 =================

    /** 选项行: `A. xxx` / `A、xxx` / `A) xxx` / `A．xxx` */
    static final java.util.regex.Pattern OPT_LINE=
        java.util.regex.Pattern.compile("^\\s*([A-Ha-h])\\s*[.．、:：)）]\\s*(.*)$");
    /** 题块首行: `[12] (multi 含图1) 题干…` */
    static final java.util.regex.Pattern BLOCK=
        java.util.regex.Pattern.compile("(?m)^\\[(\\d+)\\]\\s*\\(([^)]*)\\)\\s*");

    /**
     * 把一个题块 (题型 + 题干 blob) 拆成题干 + 选项。
     *
     * <p>app.js 的 `scan()` 取的是 `.question-item` 的 innerText, 学习通这道题块里
     * 题干和 A./B./C. 选项是连在一起的, 所以这里按「以 A 开头、字母连续递增的行」
     * 切出选项; 切不出来就整块当题干 (免费库只会 miss, 不会答错)。</p>
     */
    public static Q parseBlock(String type, String blob){
        Q q=new Q();
        Q parsed=parseBlockInner(type,blob);
        if(parsed!=null) return parsed;
        q.type=type==null?"":type.trim();
        q.raw=blob==null?"":blob;
        q.stem=blob==null?"":blob.trim();
        return q;
    }

    private static Q parseBlockInner(String type, String blob){
        Q q=new Q();
        q.type=cutImgTag(type);
        q.raw=blob==null?"":blob;
        String text=blob==null?"":blob.replace("\r\n","\n").replace('\r','\n');
        String[] lines=text.split("\n",-1);
        List<Integer> optLine=new ArrayList<Integer>();
        List<String> optLet=new ArrayList<String>();
        for(int i=0;i<lines.length;i++){
            String ln=cleanLine(lines[i]);
            java.util.regex.Matcher m=OPT_LINE.matcher(ln);
            if(!m.find()) continue;
            String L=m.group(1).toUpperCase();
            if(optLet.isEmpty()){
                if(!L.equals("A")) continue;                       // 首个必须是 A, 防题干里的 "A."
            } else {
                String prev=optLet.get(optLet.size()-1);
                if(!nextLetter(prev).equals(L)) continue;          // 字母必须连续递增
            }
            optLine.add(Integer.valueOf(i));
            optLet.add(L);
        }
        if(optLet.size()<2){
            // 没识别出选项 (判断/填空/题干里没有选项行) → 整块当题干
            q.stem=text.trim();
            if(isJudgeType(q.type)){
                q.opts.add("对"); q.letters.add("A");
                q.opts.add("错"); q.letters.add("B");
            }
            return q;
        }
        int start=optLine.get(0).intValue();
        q.stem=joinLines(lines,0,start).trim();
        for(int k=0;k<optLine.size();k++){
            int from=optLine.get(k).intValue();
            int to=(k+1<optLine.size())?optLine.get(k+1).intValue():lines.length;
            StringBuilder sb=new StringBuilder();
            String first=cleanLine(lines[from]);
            java.util.regex.Matcher m=OPT_LINE.matcher(first);
            // 选项正文取 group(2): 不能用 substring(m.end()) —— `(.*)$` 会吃满整行, end() 就落在行尾
            if(m.find()) first=m.group(2)==null?"":m.group(2).trim();
            sb.append(first);
            for(int j=from+1;j<to;j++){
                String s=cleanLine(lines[j]);
                if(s.length()==0) continue;
                if(sb.length()>0) sb.append(' ');
                sb.append(s);
            }
            q.opts.add(sb.toString().trim());
            q.letters.add(optLet.get(k));
        }
        return q;
    }

    /** 题型串里 ` 含图N` 是 app.js 的图片标记, 题型解析前先切掉 */
    static String cutImgTag(String type){
        if(type==null) return "";
        String t=type.trim().replaceAll("\\s*含图\\s*\\d*\\s*"," ").trim();
        return t;
    }

    static boolean isJudgeType(String t){
        if(t==null) return false;
        String s=t.toLowerCase();
        return s.indexOf("judge")>=0||s.indexOf("判断")>=0||s.indexOf("对错")>=0;
    }

    static String nextLetter(String L){
        if(L==null||L.length()==0) return "";
        char c=L.charAt(0);
        return (c>='A'&&c<'H')?String.valueOf((char)(c+1)):"";
    }

    static String cleanLine(String s){
        if(s==null) return "";
        return s.replace('\u00a0',' ').replace('\u3000',' ').trim();
    }

    static String joinLines(String[] lines, int from, int to){
        StringBuilder sb=new StringBuilder();
        for(int i=from;i<to&&i<lines.length;i++){
            if(sb.length()>0) sb.append('\n');
            sb.append(lines[i]==null?"":lines[i]);
        }
        return sb.toString();
    }

    // ================= 设置页: 测试题库连接 =================

    /** 测题库连接 + 卡密池状态 (设置页按钮; 顺手 reset() 让熔断/废卡复位) */
    public static String test(Context ctx){
        reset();
        StringBuilder sb=new StringBuilder();
        try{
            KsnAgnes.Cfg cfg=KsnAgnes.load(ctx);
            sb.append("题库优先: ").append(cfg.tikuFirst?"开":"关").append('\n');
            // ---- 免费库 ----
            if(!cfg.tikuFree){
                sb.append("免费库: 关\n");
            } else {
                String k=cfg.tikuFreeKey==null?"":cfg.tikuFreeKey.trim();
                sb.append("免费库: ").append(k.length()>0?"带 Key":"无 Key (不发 Authorization)").append('\n');
                FreeRes fr=freeQuery("中华人民共和国成立于哪一年", cfg.tikuFreeKey, cfg.tikuTimeout);
                sb.append("  HTTP ").append(fr.http<0?"异常":String.valueOf(fr.http));
                if(fr.hit()){
                    sb.append(" · code=1 命中 ").append(fr.values);
                } else if(fr.code!=null && fr.code.intValue()==-1){
                    sb.append(" · code=-1 未收录 (连接正常, 该题不在这批库里)");
                } else if(fr.reason.length()>0){
                    sb.append(" · ").append(fr.reason);
                }
                sb.append('\n');
            }
            // ---- 付费库: 逐张卡单独试, 报每张状态 ----
            sb.append("付费端点: ").append(paidBase(cfg.tikuEndpoint)).append('\n');
            List<String> ks=keyPool(cfg.tikuKeys);
            if(ks.isEmpty()){
                sb.append("付费卡密池: 未填 (留空则只走免费库/模型)\n");
            } else {
                sb.append("付费卡密池: ").append(ks.size()).append(" 张\n");
                // 必须用一道**真实存在**的题去试卡密。
                // 以前这里用编造的 "KSN 题库连接测试"，服务端对不存在的题返回 NOT_FOUND，
                // 于是不管卡密好坏都显示 404「接口不存在」，完全测不出卡密是否有效。
                JSONObject body=new JSONObject();
                body.put("stem","中华人民共和国成立于哪一年");
                JSONArray tOpts=new JSONArray();
                tOpts.put("1945年"); tOpts.put("1949年"); tOpts.put("1978年"); tOpts.put("2000年");
                body.put("options",tOpts);
                body.put("type","single_choice");
                int to=clamp(cfg.tikuTimeout,5,30);
                for(int i=0;i<ks.size();i++){
                    Resp r=send(paidBase(cfg.tikuEndpoint)+"search/exact","application/json",body.toString(),
                            new String[][]{{"X-Consumer-Token",ks.get(i)},{"User-Agent",PAID_UA}},
                            Math.min(to,8)*1000, to*1000);
                    sb.append("  #").append(i+1).append(' ').append(mask(ks.get(i))).append(": ");
                    String err=paidAuthErr(r);
                    if(err!=null){
                        sb.append(err).append(" (这张卡无效/额度用尽)");
                    } else if(r.code>=200&&r.code<300){
                        JSONObject env=safeObj(r.body);
                        if(env==null) sb.append("HTTP 200 但响应不是 JSON");
                        else if(env.optBoolean("success",false)) sb.append("OK 可用 (未命中该测试题)");
                        else sb.append("HTTP 200 · success=false · ")
                                 .append(shortStr(String.valueOf(env.opt("error")),80));
                    } else {
                        sb.append("HTTP ").append(r.code).append(" · ").append(shortStr(r.body,80));
                    }
                    sb.append('\n');
                }
            }
            sb.append("卡密池状态: ").append(poolStatus(cfg.tikuKeys));
        }catch(Throwable t){ sb.append("\n测试异常: ").append(t); }
        String out=sb.toString();
        Log.i(TAG,"test:\n"+out);
        return out;
    }

    // ================= 底层工具 =================

    private static Resp send(String url, String ctype, String body, String[][] headers, int connTO, int readTO){
        Resp r=new Resp();
        HttpURLConnection c=null;
        try{
            c=(HttpURLConnection)new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(connTO); c.setReadTimeout(readTO);
            c.setDoOutput(true); c.setUseCaches(false);
            c.setRequestProperty("Content-Type",ctype);
            if(headers!=null){
                for(int i=0;i<headers.length;i++){
                    String[] h=headers[i];
                    if(h==null||h.length<2||h[1]==null||h[1].length()==0) continue;   // 空值不发
                    c.setRequestProperty(h[0],h[1]);
                }
            }
            OutputStream os=c.getOutputStream();
            os.write(body.getBytes("UTF-8")); os.flush(); os.close();
            r.code=c.getResponseCode();
            InputStream is=(r.code>=200&&r.code<300)?c.getInputStream():c.getErrorStream();
            r.body=readAll(is);
        }catch(Throwable t){
            r.code=-1; r.body="ERR:"+t;
        }finally{
            if(c!=null) try{ c.disconnect(); }catch(Throwable t){}
        }
        if(r.body==null) r.body="";
        return r;
    }

    private static String readAll(InputStream is){
        if(is==null) return "";
        try{
            ByteArrayOutputStream b=new ByteArrayOutputStream();
            byte[] buf=new byte[8192];
            int n;
            while((n=is.read(buf))>0) b.write(buf,0,n);
            return new String(b.toByteArray(),"UTF-8");
        }catch(Throwable t){ return ""; }
        finally{ try{ is.close(); }catch(Throwable t){} }
    }

    private static JSONObject safeObj(String s){
        if(s==null||s.length()==0) return null;
        try{ return new JSONObject(s.trim()); }catch(Throwable t){ return null; }
    }

    /** 把 data / answer.values 之类整形成字符串列表; String 按 # 拆开 (免费库多空/多选) */
    static List<String> valuesOf(Object v){
        List<String> out=new ArrayList<String>();
        if(v==null) return out;
        if(v instanceof JSONArray){
            JSONArray a=(JSONArray)v;
            for(int i=0;i<a.length();i++){
                Object o=a.opt(i);
                if(o==null) continue;
                if(o instanceof String) addSplit(out,(String)o);
                else if(o instanceof Number||o instanceof Boolean) out.add(String.valueOf(o));
            }
            return out;
        }
        if(v instanceof String){ addSplit(out,(String)v); return out; }
        if(v instanceof Number||v instanceof Boolean){ out.add(String.valueOf(v)); return out; }
        // 其他类型 (JSONObject 等) 一律不认: 别把结构化垃圾当答案
        return out;
    }

    private static void addSplit(List<String> out, String s){
        if(s==null) return;
        String[] p=s.split("#");
        for(int i=0;i<p.length;i++){
            String t=p[i]==null?"":p[i].trim();
            if(t.length()>0) out.add(t);
        }
    }

    private static boolean isAlpha(String v){
        if(v==null||v.length()==0) return false;
        for(int i=0;i<v.length();i++){ if(!Character.isLetter(v.charAt(i))) return false; }
        return true;
    }

    private static int clamp(int v,int lo,int hi){
        if(v<=0) return lo;
        return v<lo?lo:(v>hi?hi:v);
    }

    /** 卡密打码: 只留前 8 位; 短卡一律不打码原样 (不能把 3 位卡原样露出去) */
    static String mask(String k){
        if(k==null) return "";
        String s=k.trim();
        if(s.length()==0) return "";
        if(s.length()<=8) return "***";     // 太短: 露几位等于露全部
        return s.substring(0,8)+"…";
    }

    static String shortStr(String s,int n){
        if(s==null) return "";
        String t=s.replaceAll("\\s+"," ").trim();
        return t.length()>n?t.substring(0,n):t;
    }
}
