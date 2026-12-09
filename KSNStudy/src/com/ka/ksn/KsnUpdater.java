package com.ka.ksn;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;

/** KSN 自 主 更 新: 检 测 "我 的" GitHub release (走 国 内 镜 像, 国 内 访 不 了 GitHub 原 站),
 *  有 新 版 → 好看 的 "更 新 内 容" 弹 窗 (可 选 更 新/暂 不, 每 版 只 弹 一 次 不 乱 弹), 应 用 内 下 载 → 自 动 安 装.
 *  学 习通 自 身 的 强制 检 更 已 在 smali 关 掉; 这 里 换 成 检 测 我 的 release. */
public class KsnUpdater {
    private static final String TAG="KSN-UPD";
    private static final boolean KSN_FORCE=false;   // 生 产: 关 (showTest 仍 可 手 动 预 览)
    // 强 制 更 新 旗 标 (编 译 期): 你 在 对 话 里 说 「强 制 更 新」 → 翻 成 true 重 打 包 → 更 新 弹 窗 无 「暂 不」; 默 认 包 保 留 「暂 不」
    private static final boolean KSN_FORCE_UPDATE=false;
    // 我 的 仓 库 (owner/repo). 可 被 ksn_user.json ksnRepo 覆 盖.
    private static final String DEF_REPO="phamcucpqrwbbnposhmn96-ui/KSNStudy";
    // 下 载 优 先 走 GitHub 官 网 直 连; 国 内 5G/宽 直 连 GitHub 大 文 件 (CDN) 经 常 挂 住
    // (API 小 请 求 能 过, 246MB 传 不 动), 直 连 60s 无 数 据 才 自 动 切 备 用 源 (绝 不 优 先 走 镜 像), 保 证 能 下 完.
    private static final String[] FALLBACK={"https://gh-proxy.com/","https://ghproxy.com/","https://kkgithub.com/","https://ghps.cc/"};
    private static boolean checking=false;
    // 强 制 更 新 兜 底: 本 机 版 本 落 后 于 我 的 最 新 release → 弹 不 可 关 闭 的 更 新 窗 (只 有 「更 新/忽 略」)
    private static boolean forceShown=false;

    /** 版 本 比 较: "6.7.2.109" vs "6.7.2.108" → 按 数 字 段 比 (避 免 字 符 串 比 10<9 坑). 缺 段 当 0. */
    public static int cmpVer(String a, String b){
        String[] A=(a==null?"":a).replace("v","").replace(" ","").split("\\.");
        String[] B=(b==null?"":b).replace("v","").replace(" ","").split("\\.");
        int n=Math.max(A.length,B.length);
        for(int i=0;i<n;i++){
            int x=(i<A.length)?parseIntSeg(A[i]):0; int y=(i<B.length)?parseIntSeg(B[i]):0;
            if(x!=y) return Integer.compare(x,y);
        }
        return 0;
    }
    private static int parseIntSeg(String s){ try{ return Integer.parseInt(s); }catch(Throwable t){ return 0; } }
    /** 本 机 versionName (形 如 6.7.2.109) */
    public static String localVersion(Context c){ try{ return c.getPackageManager().getPackageInfo(c.getPackageName(),0).versionName; }catch(Throwable t){ return ""; } }
    /** 最 新 tag 规 范 化 (v6.7.2.109 → 6.7.2.109) */
    private static String normTag(String tag){ return tag==null?"":tag.replace("v","").replace(" ",""); }

    public static boolean isOnboarded(Context ctx){
        try{ String raw=KsnConfig.load(ctx); if(raw!=null&&raw.length()>2) return new JSONObject(raw).optBoolean("ksn_onboarded",false); }catch(Throwable t){}
        return false;
    }
    /** 每 次 启 动 调 (onboarded 后): 检 测 新 版, 有 则 弹 一 次. 只 弹 一 次 不 乱 弹:
     *  ① 本 机 实 际 版 本 号 已 == 最 新 tag → 不 弹 (治 「明 明 是 新 版 还 弹」)
     *  ② 该 tag 已 弹 过 (ksnLastUpdateTag) → 不 再 弹 (治 反 复 弹)
     *  ③ 首 次 检 测 只 记 录 不 弹. 弹 窗 前 先 记 住 tag, 点 「暂 不/更 新/关 掉」 都 不 再 重 弹 同 一 版. */
    public static void check(Activity host){
        if(checking||host==null||host.isFinishing()) return;
        try{ String raw=KsnConfig.load(host); JSONObject o=(raw!=null&&raw.length()>2)?new JSONObject(raw):new JSONObject();
          if(!o.optBoolean("ksn_onboarded",false) && !KSN_FORCE){
            // upd.check：未 onboard 就不查版本。这条必须留，否则「为什么从没弹过更新」
            // 会被误判成网络问题。
            try{ JSONObject d=new JSONObject(); d.put("ok",false); d.put("why","not_onboarded");
              KsnLog.mod("upd","upd.check",null,null,d); }catch(Throwable t){}
            return;   // 未 完 成 引 导 不 检 更
          }
          final String lastSeen=o.optString("ksnLastUpdateTag","");
          final String localV=localVersionName(host);
          checking=true;
          final String repo=o.optString("ksnRepo",DEF_REPO);
          final JSONObject cfg=o;
          Thread th=new Thread(new Runnable(){
            @Override public void run(){
              final Release r0=fetchLatest(repo);
              final Release r;
              if(KSN_FORCE && r0==null){ // 临 时 测 试: 网 络 拉 不 到 就 造 一 个 长 说 明 假 release 验 布 局
                Release f=new Release(); f.tag="v6.7.2.99"; f.apkUrl=""; StringBuilder sb=new StringBuilder("更新说明 (测试长文本): ");
                for(int i=0;i<24;i++){ sb.append("· 修复项 ").append(i).append(" 优化性能与稳定性兼容更多机型修改已知问题提升相题速度与准确率兼容更多系统版本 "); }
                f.notes=sb.toString(); r=f;
              } else { r=r0; }
              host.runOnUiThread(new Runnable(){
                @Override public void run(){
                  checking=false;
                  if(r==null) return;
                  if(KSN_FORCE){ showUpdate(host, r, cfg, true); return; }
                  final String tagNorm=r.tag.startsWith("v")?r.tag.substring(1):r.tag;
                  // 一次 check 的三条出路各留一条：已最新 / 已记过 / 新版可弹。
                  // 「从没弹过更新」绝大多数就是前两条之一，不记就只能猜。
                  try{
                    JSONObject d=new JSONObject();
                    d.put("tag", r.tag==null?"":r.tag);
                    d.put("local", localV==null?"":localV);
                    boolean same = localV.length()>0 && localV.equals(tagNorm);
                    d.put("same", same);
                    d.put("seen", r.tag!=null && r.tag.equals(lastSeen));
                    d.put("first_seen", lastSeen.length()==0);
                    KsnLog.mod("upd","upd.check",null,null,d);
                  }catch(Throwable t){}
                  // ① 本 机 已 是 该 版 本 (或 更 高) → 不 弹, 只 同 步 记 住
                  if(localV.length()>0 && localV.equals(tagNorm)){
                    if(!r.tag.equals(lastSeen)) saveTag(host, r.tag);
                    Log.i(TAG,"本机 "+localV+" 已是最新 "+r.tag+" → 不弹");
                    return;
                  }
                  // ② 该 tag 已 弹 过 / 已 见 过 → 不 再 弹
                  if(r.tag.equals(lastSeen)){ Log.i(TAG,"tag "+r.tag+" 已记过 → 不弹"); return; }
                  // ③ 首 次 检 测 → 只 记 录 不 弹
                  if(lastSeen.length()==0){ saveTag(host, r.tag); Log.i(TAG,"首次记录最新 release "+r.tag+" (不弹)"); return; }
                  // ④ 有 新 版 且 未 弹 过 → 弹 一 次; 弹 前 先 记 住, 之 后 不 管 点 什 么 都 不 重 弹 同 版
                  saveTag(host, r.tag);
                  Log.i(TAG,"新版 "+r.tag+" (本机 "+(localV.length()>0?localV:"?")+") → 弹一次");
                  showUpdate(host, r, cfg, KSN_FORCE_UPDATE);
                }
              });
            }
          });
          th.start();
        }catch(Throwable t){ checking=false; }
    }
    /** 本 机 实 际 安 装 版 本 号 (versionName, 形 如 6.7.2.99) */
    private static String localVersionName(Context ctx){
      try{ android.content.pm.PackageInfo pi=ctx.getPackageManager().getPackageInfo(ctx.getPackageName(),0); return pi.versionName==null?"":pi.versionName; }
      catch(Throwable t){ return ""; }
    }
    // ===== 分 片 写 入 / 校 验 / 一 键 安 装 (关 于 页 KSN 更 新 面 板 用; 页 面 下 载 → 逐 片 交 原 生 落 盘) =====
    private static File updFile=null; private static java.io.RandomAccessFile updRaf=null;
    private static long updTotal=0, updWritten=0; private static String updTag="";
    public static void updBegin(Context ctx, String tag, long totalBytes){
        // 先清状态：失败时也必须是「没有半成品」的确定状态。
        // 原来 catch 里只 Log.w，updFile/updRaf 可能停在上一次的旧文件上（或 null），
        // 紧接着的 updChunk 直接 updRaf.write(...) → NPE 被外层 catch 吞成 "-1"，
        // 表现就是「下载卡住但日志只有一句 err」。
        updFile=null;
        try{
            updFile=new File(ctx.getFilesDir(),"ksn_update.apk");
            try{ if(updRaf!=null) updRaf.close(); }catch(Throwable t){}
            updRaf=null;
            updRaf=new java.io.RandomAccessFile(updFile,"rw"); updRaf.setLength(0);
            updTotal=totalBytes; updWritten=0; updTag=tag==null?"":tag;
            Log.i(TAG,"updBegin "+updTag+" total="+totalBytes+" → "+updFile);
            logUpd("updBegin", "web", updTag, totalBytes, true, null);
        }catch(Throwable t){
            Log.w(TAG,"updBegin err "+t);
            updRaf=null;                       // 关键: 别留一个「文件开了但状态不对」的引用给 updChunk
            KsnLog.e("upd","upd.download",t);  // 补 E: 这里是后续 NPE 的源头，必须是错误级
            logUpd("updBegin", "web", updTag, totalBytes, false, t);
        }
    }
    /** 分片写入链路 / 下载 / 安装的结构化埋点。全部走 upd.* 事件，data 只留 tag/size/src/ok。 */
    private static void logUpd(String what, String src, String tag, long size, boolean ok, Throwable err){
        try{
            org.json.JSONObject d=new org.json.JSONObject();
            d.put("tag", tag==null?"":tag);
            d.put("size", size);
            d.put("src", src==null?"":src);
            d.put("ok", ok);
            d.put("what", what==null?"":what);
            if(err!=null) d.put("err", err.getClass().getSimpleName());
            String ev = "updBegin".equals(what) ? "upd.download" : what;
            KsnLog.mod("upd", ev, null, null, d);
        }catch(Throwable t){ /* ignore */ }
    }
    /** 写 一 片 base64 (解 码 后 追 加 落 盘). 返 回 已 写 字 节 数. */
    public static long updChunk(Context ctx, String b64Chunk){
        try{
            if(updRaf==null){
                // updBegin 失败留下的洞: 明确记一条，别让它变成永久的 "-1" 静默
                KsnLog.w("upd","upd.download","updChunk 但 updRaf=null (updBegin 未成功)");
                return -1;
            }
            byte[] b=android.util.Base64.decode(b64Chunk==null?"":b64Chunk, android.util.Base64.NO_WRAP|android.util.Base64.DEFAULT);
            updRaf.write(b); updWritten+=b.length;
            if((updWritten&0x3FFFFL)==0){ System.gc(); }   // 周 期 释 放, 防 长 时 间 下 载 OOM
            return updWritten;
        }catch(Throwable t){ Log.w(TAG,"updChunk err "+t); KsnLog.e("upd","upd.download",t); return -1; }
    }
    /** 收 尾: 关 文 件 + 校 验 尺 寸 + 跳 安 装 器 (含 未 知 应 源 引 导). 返 回 状 态 文 本. */
    public static String updFinish(final Activity host){
        try{
            if(updRaf!=null){ updRaf.close(); updRaf=null; }
            long len=updFile==null?0:updFile.length();
            if(len<100_000){
                logUpd("upd.download", "web", updTag, len, false, null);
                return "校验失败: 文件不完整 ("+(len/1024)+"KB, 需 >100MB) · 请重新下载";
            }
            Log.i(TAG,"updFinish 校验通过 len="+len+" tag="+updTag+" → 跳安装器");
            logUpd("upd.download", "web", updTag, len, true, null);
            String uri=installUri(host);
            host.runOnUiThread(new Runnable(){ @Override public void run(){
                try{
                    Intent i=new Intent(Intent.ACTION_VIEW);
                    i.setDataAndType(Uri.parse(uri),"application/vnd.android.package-archive");
                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
                    host.startActivity(i);
                }catch(Throwable t){
                    try{ Intent pm=new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:"+host.getPackageName()));
                        pm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); host.startActivity(pm); }catch(Throwable x){}
                }
            }});
            return "校验通过 · "+(len/1048576)+" MB · 已跳转安装器 · 完成后配置自动保留";
        }catch(Throwable t){ return "校验/安装失败: "+t; }
    }
    /** 给 关 于 页 拉 最 新 release (tag/apkUrl/notes) */
    public static String updLatestInfo(Context ctx){
        try{
            Release r=fetchLatest(ctx==null?"":DEF_REPO);
            if(r==null) return "";
            org.json.JSONObject o=new org.json.JSONObject();
            o.put("tag", r.tag); o.put("apkUrl", r.apkUrl); o.put("notes", r.notes==null?"":r.notes);
            o.put("local", localVersion(ctx));
            return o.toString();
        }catch(Throwable t){ return ""; }
    }

    /** 手 动 「检 测 KSN 更 新」: 与 官 方 强 更 无 关, 走 国 内 镜 像 拉 我 的 GitHub release, 总 是 回 报 结 果
     *  (已 最 新 / 可 更 新 / 拉 不 到), 让 用 户 看 得 见 检 到 的 是 我 的 版 本 而 非 学 习通 官 方 版. */
    public static void checkReport(final Activity host){
        if(host==null||host.isFinishing()) return;
        try{
            String raw=KsnConfig.load(host); JSONObject o=(raw!=null&&raw.length()>2)?new JSONObject(raw):new JSONObject();
            final String repo=o.optString("ksnRepo",DEF_REPO);
            final String lastSeen=o.optString("ksnLastUpdateTag","");
            Thread th=new Thread(new Runnable(){
                @Override public void run(){
                    final Release r=fetchLatest(repo);
                    host.runOnUiThread(new Runnable(){
                        @Override public void run(){
                            String msg;
                            if(r==null){ msg="KSN 更新检测: 拉不到更新 · 稍后再试"; }
                            else if(lastSeen.length()==0){ msg="我的 GitHub 最新 "+r.tag+" · 首次检测 (点右下更新即可安装)"; }
                            else if(r.tag.equals(lastSeen)){ msg="我的 GitHub 最新 "+r.tag+" · 已是最新 (非官方更新)"; }
                            else { msg="我的 GitHub 最新 "+r.tag+" · 新于本地 "+lastSeen+" · 可更新"; }
                            Log.i(TAG,"checkReport → "+msg);
                            android.widget.Toast.makeText(host,msg,android.widget.Toast.LENGTH_LONG).show();
                        }});
                }});
            th.start();
        }catch(Throwable t){ Log.w(TAG,"checkReport err "+t); }
    }
    private static void showUpdate(final Activity host, final Release r, JSONObject cfg, boolean force){
        try{
            LinearLayout body=new LinearLayout(host); body.setOrientation(LinearLayout.VERTICAL);
            body.setPadding(dp(host,22),dp(host,18),dp(host,22),dp(host,6));
            body.setBackgroundColor(0x00000000);
            TextView t=new TextView(host); t.setText("KSN 有新版本 · "+r.tag); t.setTextColor(0xFF10203A);
            t.setTextSize(20); t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            body.addView(t, lp(host,-1,-2,0));
            TextView note=new TextView(host); note.setText(r.notes==null||r.notes.length()==0?"优化与修复":r.notes);
            note.setTextColor(0xFF33445A); note.setTextSize(15); note.setLineSpacing(dp(host,4),1f);
            // 更 新 说 明 可 能 很 长 → 包 进 有 最 大 高 度 的 ScrollView (可 上 下 滑), 按 钮 固 定 底 部 不 被 顶 出 屏
            int realH=host.getWindowManager().getDefaultDisplay().getHeight();
            if(realH<=0) realH=1800;
            SoftScroll scroll=new SoftScroll(host);
            LinearLayout.LayoutParams nl=new LinearLayout.LayoutParams(-1, Math.round(realH*0.46f));
            nl.topMargin=dp(host,8);
            scroll.setVerticalScrollBarEnabled(true);
            scroll.setPadding(0,0,dp(host,4),0);
            scroll.setFocusable(false); scroll.setFocusableInTouchMode(false);   // 滚 动 区 不 抢 焦 点 → 不 自 动 跳
            scroll.addView(note, new ScrollView.LayoutParams(-1,-2));
            note.setFocusable(false); note.setFocusableInTouchMode(false);
            body.addView(scroll, nl);
            TextView status=new TextView(host); status.setTextColor(0xFF5A7396); status.setTextSize(13); status.setPadding(0,dp(host,10),0,0);
            status.setText("就绪 · 点「更新」开始下载");
            body.addView(status, lp(host,-1,-2,0));
            // 实 时 下 载 进 度 0→100% (默 认 隐 藏, 下 载 时 显 示)
            final android.widget.ProgressBar pbar=new android.widget.ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal);
            pbar.setMax(100); pbar.setVisibility(View.GONE);
            body.addView(pbar, new LinearLayout.LayoutParams(-1, dp(host,8)));
            final TextView pct=new TextView(host); pct.setTextColor(0xFF5A7396); pct.setTextSize(12); pct.setPadding(0,dp(host,6),0,0); pct.setVisibility(View.GONE);
            body.addView(pct, lp(host,-1,-2,0));
            final TextView st=status;
            final Button ok=new Button(host); ok.setText("更新"); ok.setBackgroundColor(0xFF1F4E8A);
            final Button skip=new Button(host); skip.setText("暂不"); skip.setBackgroundColor(0x00000000); skip.setTextColor(0xFF8899AA);
            // 按 钮 不 抢 焦 点 → 防 止 弹 窗 里 的 按 钮 让 ScrollView 自 动 上 下 抖 (同 设 置 页 那 个 自 动 滚 的 根 因)
            ok.setFocusable(false); ok.setFocusableInTouchMode(false);
            skip.setFocusable(false); skip.setFocusableInTouchMode(false);
            scroll.setFocusable(true); scroll.setFocusableInTouchMode(true);
            LinearLayout row=new LinearLayout(host); row.setOrientation(LinearLayout.HORIZONTAL); row.setGravity(android.view.Gravity.CENTER);
            row.setPadding(0,dp(host,8),0,dp(host,14));
            LinearLayout.LayoutParams okLp=lp(host,0,-2,1f); okLp.rightMargin=dp(host,10); row.addView(ok, okLp);
            // 默 认 有 「暂 不」; 强 制 更 新 包 (你 在 对 话 里 说 「强 制 更 新」 时 我 编 译 打 入) → 只 有 「更 新」, 不 可 取 消
            if(force){ okLp.rightMargin=0; }
            else { row.addView(skip, lp(host,0,-2,1f)); }
            body.addView(row, lp(host,-1,-2,0));

            // 弹 窗 也 走 液 态 玻 璃 (复 用 KsnAttach.glassCard), 透 明 窗 底
            View glass=KsnAttach.glassCard(host, dp(host,24), true);
            View viewHost=body;
            if(glass!=null){ ((android.view.ViewGroup)glass).addView(body, new android.widget.FrameLayout.LayoutParams(-1, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)); viewHost=glass; }
            final AlertDialog dlg=new AlertDialog.Builder(host).setView(viewHost).create();
            try{ dlg.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0x00000000)); }catch(Throwable tt){}
            ok.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
                ok.setEnabled(false); pbar.setVisibility(View.VISIBLE); pct.setVisibility(View.VISIBLE);
                st.setText("下载中 …");
                Thread th=new Thread(new Runnable(){
                    @Override public void run(){
                        final String err=download(r.apkUrl, new File(host.getFilesDir(),"ksn_update.apk"), new Prog(){
                            @Override public void on(final long done, final long total, final String via){
                                host.runOnUiThread(new Runnable(){ @Override public void run(){
                                    long t=total>0?total:r.size;   // 源 没 报 总 大 小 → 用 API 的 asset size, 让 百 分 比 能 动
                                    int p= t>0?(int)(100L*done/t):0; pbar.setProgress(p);
                                    pct.setText("下载中 "+p+"% · "+(done/1048576)+" MB");
                                }});
                            }
                        });
                        final String okUri=installUri(host);
                        host.runOnUiThread(new Runnable(){
                            @Override public void run(){
                                pbar.setProgress(100); pct.setText("下载完成 100%");
                                if(err!=null){ st.setText("下载失败: "+err); ok.setEnabled(true); return; }
                                File fU=new File(host.getFilesDir(),"ksn_update.apk");
                                if(!apkLooksWhole(fU)){ st.setText("安装包不完整 ("+(fU.length()/1048576)+" MB, 网络中途断了) · 请重新下载"); ok.setEnabled(true); return; }
                                st.setText("100% · 自动安装中");
                                try{
                                    Intent i=new Intent(Intent.ACTION_VIEW);
                                    i.setDataAndType(Uri.parse(okUri),"application/vnd.android.package-archive");
                                    i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
                                    host.startActivity(i);
                                    st.setText("已跳转安装 · 完成后自动保留登录/配置");
                                }catch(Throwable t){
                                    // 安 装 被 拦 → 引 导 开 「允 许 安 装 应 用」 权 限 (REQUEST_INSTALL_PACKAGES)
                                    try{ Intent pm=new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:"+host.getPackageName())); pm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); host.startActivity(pm); }catch(Throwable x){}
                                    st.setText("需打开「允许安装应用」再点一次 · 已带你到设置");
                                }
                            }
                        });
                    }
                });
                th.start();
            }});
            skip.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ saveTag(host, r.tag); dlg.dismiss(); }});
            dlg.setCancelable(!force);
            dlg.setOnCancelListener(new android.content.DialogInterface.OnCancelListener(){ @Override public void onCancel(android.content.DialogInterface d){ saveTag(host, r.tag); } });
            dlg.show();
            // 钉 焦 点 + 挡 子 控 件 抢 焦 点 → 弹 窗 内 ScrollView 不 会 自 动 上 下 抖 (同 设 置 页 修 法)
            try{
              body.setFocusable(true); body.setFocusableInTouchMode(true);
              if(viewHost instanceof android.view.ViewGroup){ ((android.view.ViewGroup)viewHost).setDescendantFocusability(android.view.ViewGroup.FOCUS_BEFORE_DESCENDANTS); }
              body.requestFocus();
            }catch(Throwable tt){}
        }catch(Throwable t){ Log.w(TAG,"showUpdate err "+t); }
    }

    // ===== 关 于 页 KSN 更 新 面 板: 隐 藏 学 习通 自 带 的 "更 新 下 载" 卡 (二 维 码+链 接),
    // 在 同 位 置 插 我 的 面 板: 检 出 更 新 (镜 像 拉 release, 比 对 本 机 版 本) / 一 键 下 载 (实 时 进 度) /
    // 下 载 完 校 验 (大 小 校 验) / 一 键 安 装 (跳 安 装 器, 含 未 知 来 源 引 导). =====
    public static void aboutPanel(final Activity a){
        try{
            if(a==null||a.isFinishing()) return;
            panelTick(a, a.getWindow().getDecorView(), 0, true);
        }catch(Throwable t){ Log.w(TAG,"aboutPanel err "+t); }
    }
    /** 片 段 版 入 口: 关 于 页 是 AboutFragment (SettingsActivity 里 的 tab) → 在 片 段 自 身 视 图 树 里 隐 藏 更 新 卡 + 插 面 板 */
    public static void aboutPanelOnView(final Activity a, final View scope){
        try{
            if(a==null||a.isFinishing()||scope==null) return;
            scope.postDelayed(new Runnable(){ @Override public void run(){ panelTick(a, scope, 0, false); } }, 300);
        }catch(Throwable t){ Log.w(TAG,"aboutPanelOnView err "+t); }
    }
    private static boolean panelTick(final Activity a, final View root, int tick, boolean allowContentFallback){
        try{
            if(a==null||a.isFinishing()) return false;
            if(tick>=12) { Log.i(TAG,"aboutPanel 12 次没找到更新卡 → 放弃"); return false; }
            final View[] slot=new View[1];
            // 精 准 路: 按 id 找 二 维 码 (ivQrcode) → GONE 它 所 在 的 整 张 卡 (cvDownload), 不 动 别 的 卡
            slot[0]=findQrCard(a, root);
            if(slot[0]==null){
                // 兜 底 路: 文 本 匹 配 (只 攀 含 图 容 器, 防 误 伤 上 方 卡 片)
                final boolean[] any=new boolean[1];
                probeRoot(root, any, new CardHit(){ @Override public void hit(View tv){ slot[0]=goneCard(tv); any[0]=true; }});
            }
            if(slot[0]==null){
                root.postDelayed(new Runnable(){ @Override public void run(){ panelTick(a, root, tick+1, allowContentFallback); } }, 3000);
                return false;
            }
            panelInsert(a, slot[0], allowContentFallback, root);
            return true;
        }catch(Throwable t){ Log.w(TAG,"panelTick err "+t); return false; }
    }
    /** 按 id 找 二 维 码 图 → 上 攀 到 含 它 的 CardView (cvDownload) 整 张 GONE */
    private static View findQrCard(Activity a, View scope){
        try{
            int id=a.getResources().getIdentifier("ivQrcode", "id", a.getPackageName());
            View qr=(id>0&&scope!=null)?scope.findViewById(id):null;
            if(qr==null) return null;
            View g=goneQrCard(qr);
            Log.i(TAG,"findQrCard → GONE "+(g.getClass().getName()));
            return g;
        }catch(Throwable t){ return null; }
    }
    private static View goneQrCard(View qr){
        View cur=qr; View imgLevel=null;
        for(int i=0;i<7&&cur!=null;i++){
            if(cur.getParent() instanceof android.view.ViewGroup){
                android.view.ViewGroup p=(android.view.ViewGroup)cur.getParent();
                boolean img=false;
                for(int j=0;j<p.getChildCount();j++) if(p.getChildAt(j) instanceof android.widget.ImageView) img=true;
                if(img&&imgLevel==null) imgLevel=p;
                if(p.getClass().getName().contains("CardView")){ p.setVisibility(View.GONE); return p; }
                cur=p;
            } else break;
        }
        if(imgLevel!=null){ imgLevel.setVisibility(View.GONE); return imgLevel; }
        qr.setVisibility(View.GONE); return qr;
    }
    private interface CardHit{ void hit(View tv); }
    private static void probeRoot(View v, boolean[] any, CardHit hit){
        if(any[0]) return;
        if(v instanceof TextView){
            String tx=((TextView)v).getText().toString();
            if(tx!=null){
                String s=tx.trim();
                if(upgCardText(s)){ hit.hit(v); any[0]=true; return; }
            }
        }
        if(v instanceof android.view.ViewGroup){
            android.view.ViewGroup g=(android.view.ViewGroup)v;
            for(int i=0;i<g.getChildCount()&&!any[0];i++) probeRoot(g.getChildAt(i), any, hit);
        }
    }
    private static boolean upgCardText(String s){
        // 只 匹 配 "更 新 下 载" 家 族 + 官 网 链 接; 不 匹 配 "正 式 版 / 内 测 版" 单 独 行 (那 是 版 本 卡 标 签, 不 能 误 伤)
        return s.equals("更新下载")||s.equals("更新下载")||s.equals("内测版更新下载")||s.equals("内测版更新下载")
          ||s.equals("正式版更新下载")||s.equals("正式版更新下载")||s.contains("app.chaoxing.com");
    }
    /** 面 板 本 体 构 建 + 挂 载: 优 先 把 原 "更 新 下 载" 卡 片 (cvDownload/MaterialCardView) 的 内 容 整 个 换 成 我 的 面 板
     *  (卡 片 壳 保 留 → 原 位 置 原 白 底, 不 会 乱 跑 位 置); 卡 片 找 不 到 且 允 许 兜 底 → 内 容 区 顶 部. 同 树 已 挂 过 就 跳 过. */
    private static void panelInsert(final Activity a, View slotView, boolean allowContentFallback, View scope){
            // 去 重: 同 一 视 图 树 只 挂 一 次
            if(scope instanceof android.view.ViewGroup && hasKsnPanel((android.view.ViewGroup)scope)){ Log.i(TAG,"aboutPanel 已挂过 → 跳过重复"); return; }
            final TextView title=new TextView(a); title.setText("KSN · 更新下载");
            title.setTextColor(0xFF10203A); title.setTextSize(18); title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            title.setPadding(0,0,0,dp(a,4));
            final TextView st=new TextView(a); st.setTextColor(0xFF5A7396); st.setTextSize(13); st.setPadding(0,dp(a,6),0,0);
            st.setText("本机 "+(localVersion(a).length()>0?localVersion(a):"?")+" · 点「检出」比对我的 GitHub 最新版");
            final android.widget.ProgressBar pbar=new android.widget.ProgressBar(a,null,android.R.attr.progressBarStyleHorizontal);
            pbar.setMax(100); pbar.setVisibility(View.GONE);
            final TextView pct=new TextView(a); pct.setTextColor(0xFF5A7396); pct.setTextSize(12); pct.setPadding(0,dp(a,4),0,0); pct.setVisibility(View.GONE);
            LinearLayout row=new LinearLayout(a); row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER); row.setPadding(0,dp(a,8),0,dp(a,4));
            final Button chk=new Button(a); chk.setText("检出"); chk.setBackgroundColor(0xFF1F4E8A);
            final Button dl=new Button(a); dl.setText("一键下载"); dl.setEnabled(false); dl.setBackgroundColor(0x6699AABB);
            chk.setFocusable(false); chk.setFocusableInTouchMode(false);
            dl.setFocusable(false); dl.setFocusableInTouchMode(false);
            LinearLayout.LayoutParams chkLp=lp(a,0,-2,1f); chkLp.rightMargin=dp(a,10);
            row.addView(chk, chkLp); row.addView(dl, lp(a,0,-2,1f));
            // 选 挂 载 点: 卡 片 内 部 竖 排 列 表 (cvDownload 的 独 一 内 容 子 级)
            android.view.ViewGroup host=null;
            if(slotView instanceof android.view.ViewGroup){
                android.view.ViewGroup sv=(android.view.ViewGroup)slotView;
                if(sv.getChildCount()==1 && sv.getChildAt(0) instanceof android.view.ViewGroup) host=(android.view.ViewGroup)sv.getChildAt(0);
            }
            if(host!=null){
                while(host.getChildCount()>0) host.removeViewAt(0);
                host.addView(title, new android.widget.LinearLayout.LayoutParams(-1, -2));
                host.addView(st, new android.widget.LinearLayout.LayoutParams(-1, -2));
                host.addView(pbar, new android.widget.LinearLayout.LayoutParams(-1, dp(a,8)));
                host.addView(pct, new android.widget.LinearLayout.LayoutParams(-1, -2));
                host.addView(row, new android.widget.LinearLayout.LayoutParams(-1, -2));
                slotView.setVisibility(View.VISIBLE);   // 卡 片 壳 恢 复 显 示 → 白 底 卡 里 装 我 的 面 板
                slotView.setTag("KSN_UPD_PANEL");
                Log.i(TAG,"aboutPanel 已替换更新下载卡内容 → "+slotView.getClass().getSimpleName());
            } else if(allowContentFallback){
                try{
                    View content=a.findViewById(android.R.id.content);
                    if(content instanceof android.view.ViewGroup){
                        LinearLayout panel=new LinearLayout(a); panel.setOrientation(LinearLayout.VERTICAL);
                        panel.setPadding(dp(a,18),dp(a,14),dp(a,18),dp(a,14));
                        panel.addView(title, lp(a,-1,-2,0)); panel.addView(st, lp(a,-1,-2,0));
                        panel.addView(pbar, new LinearLayout.LayoutParams(-1, dp(a,8))); panel.addView(pct, lp(a,-1,-2,0));
                        panel.addView(row, lp(a,-1,-2,0));
                        panel.setTag("KSN_UPD_PANEL");
                        ((android.view.ViewGroup)content).addView(panel, new android.widget.FrameLayout.LayoutParams(-1, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
                    }
                    Log.i(TAG,"aboutPanel 原卡未找到 → 放 content 区");
                }catch(Throwable x){}
            }
            final Release[] rr=new Release[1];
            chk.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
                chk.setEnabled(false); st.setText("检出中 …");
                Thread th=new Thread(new Runnable(){ @Override public void run(){
                    final Release r=fetchLatest(DEF_REPO);
                    a.runOnUiThread(new Runnable(){ @Override public void run(){
                        chk.setEnabled(true);
                        if(r==null){ st.setText("检出失败 · 稍后再试"); return; }
                        rr[0]=r;
                        String tagN=r.tag.startsWith("v")?r.tag.substring(1):r.tag;
                        int cmp=KsnUpdater.cmpVer(tagN, localVersion(a));
                        if(cmp<=0){ st.setText("已是最新版 · "+tagN+" ✓ (我的 GitHub, 非学习通官方)"); dl.setEnabled(false); dl.setText("一键下载"); }
                        else { st.setText("发现新版 "+tagN+" (本机 "+localVersion(a)+") · "+(r.notes==null||r.notes.length()==0?"更新说明见 GitHub":r.notes.split("\\n")[0])); dl.setEnabled(true); dl.setText("一键下载 + 安装"); }
                    }});
                }});
                th.start();
            }});
            dl.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
                Release r=rr[0];
                if(r==null){ st.setText("先点「检出」拉到最新版再下载"); return; }
                dl.setEnabled(false); chk.setEnabled(false); pbar.setVisibility(View.VISIBLE); pct.setVisibility(View.VISIBLE);
                st.setText("下载中 …");
                Thread th=new Thread(new Runnable(){ @Override public void run(){
                    final String err=download(r.apkUrl, new File(a.getFilesDir(),"ksn_update.apk"), new Prog(){
                        @Override public void on(final long done, final long total, final String via){
                            a.runOnUiThread(new Runnable(){ @Override public void run(){
                                long t=total>0?total:r.size;   // 源 没 报 总 大 小 → 用 API 的 asset size, 让 百 分 比 能 动
                                int p= t>0?(int)(100L*done/t):0; pbar.setProgress(p);
                                pct.setText("下载中 "+p+"% · "+(done/1048576)+" MB");
                            }});
                        }
                    });
                    a.runOnUiThread(new Runnable(){ @Override public void run(){
                        if(err!=null){ st.setText("下载失败: "+err); dl.setEnabled(true); chk.setEnabled(true); return; }
                        File f=new File(a.getFilesDir(),"ksn_update.apk");
                        long len=f.length();
                        if(len<100_000 || !apkLooksWhole(f)){ st.setText("校验失败: 安装包不完整 ("+(len/1048576)+" MB, 网络中途断了) · 请重新下载"); dl.setEnabled(true); chk.setEnabled(true); return; }
                        pbar.setProgress(100); pct.setText("校验通过 · "+(len/1048576)+" MB");
                        st.setText("校验通过 · 正跳转安装器 …");
                        try{
                            Intent i=new Intent(Intent.ACTION_VIEW);
                            i.setDataAndType(Uri.parse(installUri(a)),"application/vnd.android.package-archive");
                            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_ACTIVITY_NEW_TASK);
                            a.startActivity(i);
                            st.setText("已跳转一键安装 · 完成后配置自动保留");
                        }catch(Throwable t){
                            try{ Intent pm=new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:"+a.getPackageName()));
                                pm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); a.startActivity(pm); }catch(Throwable x){}
                            st.setText("需开「允许安装应用」 · 已带你到设置");
                        }
                        dl.setEnabled(true); chk.setEnabled(true);
                    }});
                }});
                th.start();
            }});
    }
    /** 树 里 是 否 已 插 过 KSN 面 板 (防 重 复 插 入: tab 切 回 片 段 重 建 时 老 树 会 丢 新 树 不 带 → 不 影 响) */
    private static boolean hasKsnPanel(android.view.ViewGroup p){
        for(int i=0;i<p.getChildCount();i++){
            View c=p.getChildAt(i);
            if("KSN_UPD_PANEL".equals(c.getTag())) return true;
            if(c instanceof android.view.ViewGroup && hasKsnPanel((android.view.ViewGroup)c)) return true;
        }
        return false;
    }
    /** 兜 底: 从 命 中 的 文 本 上 攀, 只 GONE 含 二 维 码 的 容 器 (防 误 伤 无 图 卡 片); 没 图 就 只 GONE 本 行. */
    private static View goneCard(View leaf){
        View cur=leaf;
        for(int i=0;i<6&&cur!=null;i++){
            if(cur.getParent() instanceof android.view.ViewGroup){
                android.view.ViewGroup p=(android.view.ViewGroup)cur.getParent();
                boolean hasImg=false;
                for(int j=0;j<p.getChildCount();j++) if(p.getChildAt(j) instanceof android.widget.ImageView) hasImg=true;
                if(hasImg){ p.setVisibility(View.GONE); return p; }
                cur=p;
            } else break;
        }
        leaf.setVisibility(View.GONE); return leaf;
    }

    // 诊 断/预 览: 造 一 个 长 说 明 假 release 直 接 弹 更 新 窗 (设 置 页 可 一 键 触 发, 验 滚 动/按 钮)
    public static void showTest(Activity host){
        try{
            Release f=new Release(); f.tag="v测试"; f.apkUrl="";
            StringBuilder sb=new StringBuilder("更新说明 (测试长文本):\n");
            for(int i=0;i<40;i++){ sb.append("· 修复项 ").append(i+1).append(" · 优化性能与稳定性 · 兼容更多机型与系统版本 · 修改已知问题提升相题速度与准确率\n"); }
            f.notes=sb.toString();
            showUpdate(host, f, new JSONObject(), false);
        }catch(Throwable t){ Log.w(TAG,"showTest err "+t); }
    }

    // 慢 滚 动 区: 降 低 fling 惯 性, 轻 滑 不 会 "一 下 子 全 滑 完"; 也不 抢 焦 点
    static class SoftScroll extends ScrollView {
        SoftScroll(Context c){ super(c); }
        @Override public void fling(int velocity){ super.fling(velocity/8); }
        @Override public boolean isFocused(){ return false; }
    }

    // ===== GitHub release 拉 取 (官 方 API 直 连, 断 连 重 试, 不 走 镜 像) =====
    private static class Release{ String tag="", notes="", apkUrl=""; long size=0; }
    private static Release fetchLatest(String repo){
        String api="https://api.github.com/repos/"+repo+"/releases/latest";
        for(int attempt=1; attempt<=3; attempt++){
            try{
                String json=httpGet(api, 25000);
                if(json==null||json.length()<10) continue;
                JSONObject o=new JSONObject(json);
                Release r=new Release();
                r.tag=o.optString("tag_name", o.optString("name","v?"));
                r.notes=o.optString("body","");
                if((r.notes==null||r.notes.trim().length()==0)){
                  try{
                    String listJson=httpGet("https://api.github.com/repos/"+repo+"/releases?per_page=5", 15000);
                    if(listJson!=null&&listJson.length()>10){
                      JSONArray la=new JSONArray(listJson);
                      for(int i=0;i<la.length();i++){ JSONObject x=la.optJSONObject(i);
                        if(x!=null&&r.tag.equals(x.optString("tag_name",""))){ String b=x.optString("body",""); if(b!=null&&b.trim().length()>0){ r.notes=b; break; } } }
                    }
                  }catch(Throwable x){}
                }
                if(r.notes==null||r.notes.trim().length()==0){
                  r.notes="更新到 "+r.tag+"\n· 自动答题 / 签到 / 后台保活稳定性优化\n· 完整更新日志见 GitHub release 页面";
                }
                JSONArray a=o.optJSONArray("assets");
                if(a!=null){ for(int i=0;i<a.length();i++){ JSONObject x=a.optJSONObject(i);
                    if(x!=null){ String d=x.optString("browser_download_url",""); if(d.toLowerCase().endsWith(".apk")){ r.apkUrl=d; r.size=x.optLong("size",0); break; } } } }
                if(r.apkUrl.length()==0){ String dl="https://github.com/"+repo+"/releases/download/"+r.tag+"/StudyKSN.apk"; r.apkUrl=dl; }
                Log.i(TAG,"latest → "+r.tag);
                return r;
            }catch(Throwable t){ Log.i(TAG,"api attempt "+attempt+" fail "+t.getMessage()); }
        }
        return null;
    }

    private static String httpGet(String url, int to){
        if(!safeHost(url)) return "";
        HttpURLConnection c=null;
        try{ c=(HttpURLConnection)new URL(url).openConnection(); c.setConnectTimeout(to); c.setReadTimeout(to);
            c.setRequestProperty("User-Agent","KSN-Update/1.0");
            int code=c.getResponseCode(); InputStream is=code>=200&&code<300?c.getInputStream():c.getErrorStream();
            return readAll(is);
        }catch(Exception e){ return ""; }
        finally{ if(c!=null)c.disconnect(); }
    }
    private static String download(String rawUrl, File dst){ return download(rawUrl, dst, null); }
    /** 下 载: 优 先 GitHub 官 网 直 连; 60s 无 数 据/断 流/截 断 就 自 动 切 备 用 源 下 一 个, 不 干 卡. prog 实 时 回 调 进 度 */
    private static String download(String rawUrl, File dst, final Prog prog){
        // rawUrl 规 整 成 github.com 官 方 asset 地 址
        String base="https://github.com/"; int idx=rawUrl.indexOf(base); if(idx>=0) rawUrl=rawUrl.substring(idx);
        if(!rawUrl.startsWith(base)) rawUrl=base+rawUrl;
        // 源 顺 序: 先 直 连 GitHub, 再 各 备 用 源 (只 在 前 面 失 败 时 才 用)
        String[] urls=new String[1+FALLBACK.length];
        urls[0]=rawUrl; for(int i=0;i<FALLBACK.length;i++) urls[i+1]=FALLBACK[i]+rawUrl;
        for(int si=0; si<urls.length; si++){
            String u=urls[si];
            if(!safeHost(u)) continue;
            for(int attempt=1; attempt<=2; attempt++){
                HttpURLConnection c=null;
                try{
                    c=(HttpURLConnection)new URL(u).openConnection();
                    c.setConnectTimeout(20000); c.setReadTimeout(60000);   // 60s 无 数 据 → 换 源, 不 干 卡
                    c.setRequestProperty("User-Agent","KSN-Update/1.0");
                    int code=c.getResponseCode();
                    if(code>=200&&code<300){
                        long total=c.getContentLength();
                        InputStream is=c.getInputStream(); FileOutputStream os=new FileOutputStream(dst);
                        byte[] b=new byte[1<<16]; int r; long tot=0;
                        while((r=is.read(b))>0){ os.write(b,0,r); tot+=r; if(prog!=null) prog.on(tot, total, u); }
                        os.close(); is.close(); c.disconnect();
                        if(prog!=null) prog.on(tot, tot, u);
                        // 完整性: 总大小已知就必须下满，否则中途断流 → 换源
                        if(total>0 && tot!=total){
                            Log.w(TAG,"下载不完整 "+tot+"/"+total+" src#"+si+" → 换源");
                            logUpd("upd.download", "src"+si, null, tot, false, null);
                            continue;
                        }
                        if(tot>100_000){
                            logUpd("upd.download", "src"+si, null, tot, true, null);
                            return null;   // 成 功
                        }
                    }
                    c.disconnect();
                }catch(Throwable t){ Log.w(TAG,"下载 src#"+si+" 断/慢: "+t+" → 换源"); logUpd("upd.download","src"+si,null,0,false,t); try{ if(c!=null)c.disconnect(); }catch(Throwable x){} }
            }
        }
        return "下载失败 (网络不稳, 请稍后重试)";
    }
    private interface Prog{ void on(long done, long total, String via); }
    // APK 就 是 ZIP, 正 常 包 尾 部 有 「中 央 目 录 尾」(EOCD, 魔 数 50 4B 05 06, 最 多 64KB 注 释 域).
    // 下 载 中 途 断 了 → 尾 部 缺 失 → 系 统 安 装 器 解 析 不 了, 提 示 "安 装 包 不 存 在". 扫 最 后 64KB+ 找 EOCD.
    private static boolean apkLooksWhole(File f){
        try{
            long len=f.length(); if(len<44) return false;
            int scan=(int)Math.min(len, 65536+22);
            RandomAccessFile raf=new RandomAccessFile(f,"r");
            byte[] buf=new byte[scan]; raf.seek(len-scan); int rd=raf.read(buf,0,scan); raf.close();
            for(int i=rd-22;i>=0;i--){
                if(buf[i]==(byte)0x50 && buf[i+1]==(byte)0x4b && buf[i+2]==(byte)0x05 && buf[i+3]==(byte)0x06) return true;
            }
            return false;
        }catch(Throwable t){ return false; }
    }
    /** upd.install：三级降级实际走了哪一级。路径只记 basename，不记 /data/data 全路径。 */
    private static void logUpdInstall(String tier, boolean ok, long bytes){
        try{
            org.json.JSONObject d=new org.json.JSONObject();
            d.put("src", tier==null?"":tier);
            d.put("ok", ok);
            d.put("size", bytes);
            KsnLog.mod("upd","upd.install",null,null,d);
        }catch(Throwable t){ /* ignore */ }
    }
    private static String installUri(Context ctx){
        File f=new File(ctx.getFilesDir(),"ksn_update.apk");
        // 厂 商 安 装 器 (VIVO 等) 常 读 不 到 /data/data 的 content://. 同 步 拷 一 份 到 外 部 区, 优 先 分 享 外 部 版.
        File share=f;
        try{
            java.io.File ed=ctx.getExternalFilesDir(null);
            if(ed!=null){
                File ex=new File(ed,"ksn_update.apk");
                java.io.FileInputStream ins=new java.io.FileInputStream(f); java.io.FileOutputStream outs=new java.io.FileOutputStream(ex);
                byte[] buf=new byte[1<<20]; int r; while((r=ins.read(buf))>0) outs.write(buf,0,r); outs.close(); ins.close();
                if(ex.length()==f.length()) share=ex;
            }
        }catch(Throwable t){ Log.w(TAG,"installUri 外部拷贝失败: "+t); }
        Log.i(TAG,"installUri 分享文件 ="+share.getAbsolutePath()+" ("+(share.length()/1048576)+" MB)");
        try{
            Class<?> c=Class.forName("androidx.core.content.FileProvider");
            java.lang.reflect.Method m=c.getMethod("getUriForFile", Context.class, String.class, File.class);
            Object uriObj=m.invoke(null, ctx, KsnSettingsActivity.fileProviderAuthority(ctx), share);   // 返 回 android.net.Uri, 不 能 强 转 String
            String uri=(uriObj==null)?"":String.valueOf(uriObj);
            Log.i(TAG,"installUri FileProvider → "+uri);
            if(uri!=null&&uri.startsWith("content://")){ logUpdInstall("fileprovider", true, share.length()); return uri; }
        }catch(Throwable t){ Log.w(TAG,"installUri FileProvider 挂: "+t); }
        // 备 选: 手 工 构 造 root-path 的 content URI (跟 FileProvider 一 致, 根 / 下 的 相 对 路 径)
        try{
            String u="content://"+KsnSettingsActivity.fileProviderAuthority(ctx)+"/"+share.getAbsolutePath().substring(1);
            logUpdInstall("content_manual", true, share.length());
            return u;
        }catch(Throwable t){}
        logUpdInstall("file", true, share.length());
        return "file://"+share.getAbsolutePath();
    }
    private static boolean safeHost(String url){
        try{ URL u=new URL(url); String h=u.getHost()==null?"":u.getHost().toLowerCase();
            String s=u.getProtocol(); if(!"http".equals(s)&&!"https".equals(s)) return false;
            if(h.equals("localhost")||h.equals("0.0.0.0")||h.startsWith("127.")||h.startsWith("10.")||h.startsWith("192.168.")
              ||h.startsWith("169.254.")||(h.startsWith("172.16")||h.startsWith("172.17")||h.startsWith("172.18")||h.startsWith("172.19"))) return false;
            return true;
        }catch(Throwable t){ return false; }
    }
    private static void saveTag(Context ctx, String tag){
        try{ String raw=KsnConfig.load(ctx); JSONObject o=(raw!=null&&raw.length()>2)?new JSONObject(raw):new JSONObject(); o.put("ksnLastUpdateTag",tag); KsnConfig.save(ctx,o.toString()); }catch(Throwable t){}
    }
    private static String readAll(InputStream is)throws IOException{ if(is==null)return "";
        BufferedReader r=new BufferedReader(new InputStreamReader(is,"UTF-8")); StringBuilder b=new StringBuilder(); String l;
        while((l=r.readLine())!=null) b.append(l).append('\n'); r.close(); return b.toString(); }
    private static int dp(Context c, int v){ return (int)(v*c.getResources().getDisplayMetrics().density); }
    private static LinearLayout.LayoutParams lp(Context c, int w, int h, float weight){ LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(w,h); if(weight>0)p.weight=weight; return p; }
}
