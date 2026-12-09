package com.ka.ksn;
import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONObject;

/** KSN 自 带 签 到 页: 学 习通 后 台 自 动 开 (newsign/studentSign?rcode=码&uid=uid) 手 势 签 到 H5,
 *  页 内 自 动 代 画 已 学 手 势 / 点 签 到 按 钮 / 监 测 成 功 → 通 知 + 自 动 关 闭.
 *  学 "随 地 大 小 签" 的 GestureSignDestination: 不 需 打 开 学 习通 主 界 面, KSN 自 己 的 webview 就 完 成. */
public class KsnSignPage extends Activity {
    private WebView web;
    private TextView status;
    private boolean done=false;
    private static final String TAG="KSN-SIGNP";

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        String rcode=getIntent()!=null?getIntent().getStringExtra("rcode"):"";
        final String url=KsnSign.signPageUrl(this, rcode);
        // §5.4 泄漏修复：原来打**完整 URL** —— 它长这样
        //   .../newsign/studentSign?rcode=<签到码>&uid=<学号uid>
        // 一条 logcat 就能把「签到码 + 学号」一起带走，而这两样正好是替人签到的全部凭据。
        // 现在只留 host+path（URL 的形状不变，凭据全在 query，被砍掉了）。
        android.util.Log.i(TAG,"open "+KsnSign.hostPath(url)+" rcode="+KsnSign.mask(rcode));
        try{
            JSONObject d=new JSONObject();
            d.put("url", url);                       // 值过 KsnLog.urlHostPath → host+path
            d.put("code", KsnSign.mask(rcode));
            d.put("has_code", rcode!=null && rcode.length()>0);
            KsnLog.mod("sign","sign.page.open",null,null,d);
        }catch(Throwable t){}
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);
        LinearLayout bar=new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBackgroundColor(0xFF1F4E8A); bar.setPadding(dp(6),dp(10),dp(6),dp(10));
        TextView back=new TextView(this); back.setText("✕"); back.setTextSize(TypedValue.COMPLEX_UNIT_SP,18);
        back.setTextColor(Color.WHITE); back.setGravity(Gravity.CENTER); back.setPadding(dp(10),0,dp(10),0);
        back.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ finish(); } });
        bar.addView(back, new LinearLayout.LayoutParams(-2,-2));
        TextView t=new TextView(this); t.setText("KSN 签到页 · 自动代画/代签"); t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(0,-2,1f); tp.leftMargin=dp(8);
        bar.addView(t, tp);
        root.addView(bar, new LinearLayout.LayoutParams(-1,-2));
        status=new TextView(this); status.setTextColor(0xFF444444); status.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        status.setPadding(dp(12),dp(6),dp(12),dp(6));
        status.setText("正开签到页 … (自动完成中, 可直接离开本页)");
        root.addView(status, new LinearLayout.LayoutParams(-1,-2));
        web=new WebView(this);
        WebSettings ws=web.getSettings();
        ws.setJavaScriptEnabled(true); ws.setDomStorageEnabled(true);
        ws.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setBackgroundColor(0xFFF5F6F8);
        web.addJavascriptInterface(new PageBridge(),"kaKsnSign");
        root.addView(web, new LinearLayout.LayoutParams(-1,0,1f));
        setContentView(root);
        web.loadUrl(url);
        // 页 面 就 绪 后 注 入 自 动 完 成 JS (2s/5s 各 一 次, 失 败 重 试)
        for(final long dms : new long[]{2000,5000}){
            web.postDelayed(new Runnable(){ @Override public void run(){ injectAuto(); } }, dms);
        }
        // 90s 封 顶 自 关 (成 功/失 败 都 不 留 住 用 户)
        web.postDelayed(new Runnable(){ @Override public void run(){ if(!done){ setStatus("时间到 · 自动关闭"); finish(); } } }, 90000);
    }
    private void injectAuto(){
        try{
            String fn=
 "if(!window.__ksnAutoSign){window.__ksnAutoSign=function(){"
 // 1) 手 势 代 画: KSN 学 会 的 轨 迹 → 画 区 回 放; 没 学 过 → 挂 学 习 捕 获 (你 手 画 一 遍 就 记 住)
 + "try{var g=null;try{g=kaKsnSign.ksnGetGesture();}catch(e){}"
 + "var cv=document.querySelector('canvas')||document.querySelector('[class*=gesture],[class*=pattern],[class*=draw],[class*=swipe]');"
 + "if(cv){var r=cv.getBoundingClientRect();"
 + "if(g){var d=JSON.parse(g);if(d&&d.p&&d.p.length&&r.width>40){var pts=[];for(var i=0;i<d.p.length;i++){pts.push([r.left+d.p[i][0]/1000*r.width, r.top+d.p[i][1]/1000*r.height]);}"
 + "function pev(type,x,y){try{cv.dispatchEvent(new PointerEvent(type,{clientX:x,clientY:y,bubbles:true,cancelable:true}));}catch(e){}}"
 + "setTimeout(function(){pev('pointerdown',pts[0][0],pts[0][1]);var qi=1;(function step(){if(qi>=pts.length){pev('pointerup',pts[pts.length-1][0],pts[pts.length-1][1]);kaKsnSign.ksnMsg('gesture 已代画');return;}"
 + "pev('pointermove',pts[qi][0],pts[qi][1]);qi++;setTimeout(step,Math.max(8,(d.t||600)/pts.length));});},1500);}}"
 + "if(!g){var cap=[];cv.addEventListener('pointerdown',function(e){cap.length=0;cap.push([e.clientX-r.left,e.clientY-r.top]);},{capture:true,once:false});"
 + "cv.addEventListener('pointermove',function(e){if(cap.length)cap.push([e.clientX-r.left,e.clientY-r.top]);},{capture:true});"
 + "cv.addEventListener('pointerup',function(e){if(cap.length>5){var nrm=[];for(var ci=0;ci<cap.length;ci+=Math.max(1,Math.floor(cap.length/40))){nrm.push([Math.round(cap[ci][0]/r.width*1000),Math.round(cap[ci][1]/r.height*1000)]);}"
 + "kaKsnSign.ksnSaveGesture(JSON.stringify({t:600,p:nrm}));}},{capture:true});}"
 + "}catch(e){}"
 // 2) 签 到 码 输 入 框 自 动 填 (URL 里 的 rcode 就 是 码)
 + ";try{var inp=document.querySelector('input[type=text],input:not([type])');if(inp&&!inp.value){var m=(location.search.match(/[?&]rcode=([^&]+)/)||[])[1];if(m){inp.value=decodeURIComponent(m);inp.dispatchEvent(new Event('input',{bubbles:true}));inp.dispatchEvent(new Event('change',{bubbles:true}));kaKsnSign.ksnMsg('签到码已自动填');}}"
 + "catch(e){}"
 // 3) 滑 块 自 动 拖 (滑 动 签 到: 找 滑 钮 拖 到 最 右)
 + ";try{var sl=document.querySelector('[class*=slide] button,[class*=slider],.btn-slide,[class*=drag]');if(sl){var sr=sl.getBoundingClientRect();if(sr.width>10&&sr.height>10){var track=sl.parentElement;var tr=track?track.getBoundingClientRect():sr;"
 + "function se(type,x,y){sl.dispatchEvent(new PointerEvent(type,{clientX:x,clientY:y,bubbles:true,cancelable:true}));}"
 + "se('pointerdown',sr.left+sr.width/2,sr.top+sr.height/2);var sk=0;var sx=sr.left+sr.width/2, sy=sr.top+sr.height/2, ex=tr.right-sr.width/2;"
 + "(function slstep(){sk++;var x=sx+(ex-sx)*Math.min(1,sk/20);se('pointermove',x,sy);if(sk<20){setTimeout(slstep,30);}else{se('pointerup',ex,sy);kaKsnSign.ksnMsg('滑块已拖完');}});}}"
 + "catch(e){}"
 // 4) 点 签 到/提 交 按 钮
 + ";try{var bs=document.querySelectorAll('a,button,span,div,li');for(var bi=0;bi<bs.length;bi++){var t=(bs[bi].textContent||'').trim();"
 + "if(/^(签\\s*到|开\\s*始\\s*签\\s*到|提\\s*交|提\\s*交\\s*签\\s*到|校\\s*验)$/.test(t.replace(/\\s+/g,''))&&t.length<10&&bs[bi].offsetParent!==null){"
 + "bs[bi].click();kaKsnSign.ksnMsg('已点「'+t+'」');break;}}"
 + "catch(e){}"
 // 5) 成 功 监 测 → 通 知 + 自 关
 + ";try{var b=document.body?document.body.innerText:'';if(/已\\s*签\\s*到|签\\s*到\\s*成\\s*功|提\\s*交\\s*成\\s*功/.test(b.slice(0,400))){kaKsnSign.ksnDone();}}"
 + "catch(e){}"
 + "};}"
 +";window.__ksnAutoSign();";
            web.loadUrl("javascript:"+fn.replace("\n",""));
            web.evaluateJavascript("window.__ksnAutoSign && __ksnAutoSign();", null);
        }catch(Throwable t){ android.util.Log.w(TAG,"inject err "+t); }
    }
    private void setStatus(String s){ runOnUiThread(new Runnable(){ @Override public void run(){ if(status!=null) status.setText(s); } }); }
    private int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density); }
    private class PageBridge{
        @JavascriptInterface public String ksnGetGesture(){ try{ return KsnSign.loadGesture(KsnSignPage.this); }catch(Throwable t){ return ""; } }
        @JavascriptInterface public void ksnSaveGesture(String json){
            try{
                if(json==null||json.length()<10) return;
                JSONObject o=new JSONObject(KsnConfig.load(KsnSignPage.this));
                o.put("gesture", json); o.put("signGesture", true);
                KsnConfig.save(KsnSignPage.this, o.toString());
                android.util.Log.i(TAG,"页面学会手势 → 已记住");
                setStatus("KSN 已记住这个手势 · 下次全自动");
                KsnNotify.post(KsnSignPage.this, "KSN 手势已学会", "这个图案记住了 · 以后手势签到全自动代画");
            }catch(Throwable t){}
        }
        @JavascriptInterface public void ksnMsg(String m){ android.util.Log.i(TAG,"js: "+m); setStatus("KSN "+m); }
        @JavascriptInterface public void ksnFail(String reason){
            android.util.Log.i(TAG,"sign fail: "+reason);
            // sign.fail：reason 只留长度与短码。这段文本来自页面（不可信输入），
            // 可能把坐标/签到码回显出来，所以不原样进日志文件。
            try{
                JSONObject d=new JSONObject();
                d.put("code", reason==null?"":("len"+reason.length()));
                d.put("stage", "page_js");
                KsnLog.mod("sign","sign.fail",null,null,d);
            }catch(Throwable t){}
            setStatus("签到未成功 · "+reason+" · 若是手势不对, 在 KSN 设置九宫格重画一遍");
            KsnNotify.post(KsnSignPage.this, "KSN 签到未成功", reason+" · 手势类: 到 KSN 设置重画一遍就记住");
        }
        @JavascriptInterface public void ksnDone(){
            if(done) return; done=true;
            try{ JSONObject d=new JSONObject(); d.put("stage","page_js"); d.put("code","signed");
                KsnLog.mod("sign","sign.ok",null,null,d); }catch(Throwable t){}
            KsnNotify.post(KsnSignPage.this, "KSN 签到完成", "签到页已自动代画/代签 · 成功");
            finish();
        }
    }
}
