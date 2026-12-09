package com.ka.ksn;
import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/** 签到 坐标 选点器: WebView 内 嵌 地图 (Leaflet + OSM, 不 用 任何 地图 SDK/Key).
 *  点 地图 选 点 → 右下 「锁定 坐标」 保存 (锁定 坐标, 签到 永远 用 它 + mockData 绕 距离 校验).
 *  顶部 「用 当前 定位」 直接 跳 到 手机 GPS 位置. 选 中 坐标 经 JS 桥 回 传 native (KsnSign.lastPicked). */
public class KsnLocPicker extends Activity {
    private WebView web;
    private TextView hint;
    private EditText coordBox;
    private boolean picked=false;

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        int pad=dp(12);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout bar=new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL); bar.setBackgroundColor(0xFF1F4E8A);
        bar.setPadding(dp(6), dp(12), dp(6), dp(12));
        TextView back=new TextView(this); back.setText("←"); back.setTextSize(TypedValue.COMPLEX_UNIT_SP,22);
        back.setTextColor(Color.WHITE); back.setGravity(Gravity.CENTER);
        back.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ finish(); } });
        bar.addView(back, new LinearLayout.LayoutParams(-2,-2));
        TextView t=new TextView(this); t.setText("签到坐标 · 点地图选点"); t.setTextColor(Color.WHITE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP,16); t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tp=new LinearLayout.LayoutParams(0,-2,1f); tp.leftMargin=dp(8);
        bar.addView(t, tp);
        root.addView(bar, new LinearLayout.LayoutParams(-1,-2));

        String savedLoc=KsnSign.loadLocation(this);
        hint=new TextView(this); hint.setTextColor(0xFF444444); hint.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        hint.setPadding(pad, dp(6), pad, dp(6));
        if(savedLoc!=null && savedLoc.contains(",")){
          String[] pp=savedLoc.split(",");
          hint.setText("已按锁定坐标开图 · 拖红针微调 · 点「锁定」保存. 「用当前定位」走系统 GPS (模拟器/虚拟定位会给假值), 不要拿假值锁定.");
          root.addView(hint, new LinearLayout.LayoutParams(-1,-2));
          // 当 前 锁 定 值 明 示 + 清 除: 每 次 开 图 都 以 这 个 值 为 中 心; 不 认 得 就 清 掉 重 锁
          LinearLayout lockRow=new LinearLayout(this); lockRow.setOrientation(LinearLayout.HORIZONTAL);
          lockRow.setGravity(Gravity.CENTER_VERTICAL); lockRow.setPadding(pad, 0, pad, dp(6));
          TextView lockVal=new TextView(this); lockVal.setTextColor(0xFF1F4E8A); lockVal.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
          lockVal.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
          lockVal.setText("当前锁定: "+pp[0].trim()+" , "+(pp.length>1?pp[1].trim():"(无)"));
          lockRow.addView(lockVal, new LinearLayout.LayoutParams(0,-2,1f));
          TextView clearBtn=new TextView(this); clearBtn.setText("清除锁定"); clearBtn.setTextColor(0xFFC53030);
          clearBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP,13); clearBtn.setGravity(Gravity.CENTER);
          clearBtn.setPadding(dp(10),dp(4),dp(10),dp(4));
          clearBtn.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
            KsnSign.saveLocation(KsnLocPicker.this, 0, 0, ""); KsnSign.markLocked(KsnLocPicker.this, false);
            Toast.makeText(KsnLocPicker.this,"锁定值已清除 · 现在输坐标或点图重新锁定",Toast.LENGTH_LONG).show();
            finish();
          }});
          lockRow.addView(clearBtn, new LinearLayout.LayoutParams(-2,-2));
          root.addView(lockRow, new LinearLayout.LayoutParams(-1,-2));
        } else {
          hint.setText("尚无锁定坐标, 地图以默认中心打开 · 「用当前定位」或直输坐标跳目标 · 点「锁定」保存. 以后每次打开都从锁定坐标开图.");
          root.addView(hint, new LinearLayout.LayoutParams(-1,-2));
        }

        // 直 接 输 入 坐 标 (最 可 靠 入 口, 不 依 赖 GPS/搜 索): 纬 度, 经 度 → 跳 转 并 落 针
        LinearLayout coordRow=new LinearLayout(this); coordRow.setOrientation(LinearLayout.HORIZONTAL);
        coordRow.setGravity(Gravity.CENTER_VERTICAL); coordRow.setBackgroundColor(Color.WHITE);
        coordRow.setPadding(pad, dp(4), pad, dp(8));
        coordBox=new EditText(this); coordBox.setHint("直接输坐标 (纬度, 经度, 例 30.5728, 104.0801)"); coordBox.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        coordBox.setTextColor(0xFF222222); coordBox.setSingleLine(true);
        coordRow.addView(coordBox, new LinearLayout.LayoutParams(0,-2,1f));
        TextView jumpBtn=new TextView(this); jumpBtn.setText("跳转"); jumpBtn.setTextColor(Color.WHITE);
        jumpBtn.setBackgroundColor(0xFF2E7D32); jumpBtn.setGravity(Gravity.CENTER);
        jumpBtn.setPadding(dp(14),dp(8),dp(14),dp(8)); jumpBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        jumpBtn.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams jbLp=new LinearLayout.LayoutParams(-2,-2); jbLp.leftMargin=dp(8);
        jumpBtn.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ doSetCoord(); } });
        coordRow.addView(jumpBtn, jbLp);
        root.addView(coordRow, new LinearLayout.LayoutParams(-1,-2));

        web=new WebView(this);
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setUseWideViewPort(true);
        web.getSettings().setCacheMode(android.webkit.WebSettings.LOAD_NO_CACHE);   // 防 旧 页 缓 存 带 进 旧 坐 标
        web.addJavascriptInterface(new PickerBridge(this),"kpn");
        final String sLoc=KsnSign.loadLocation(this);
        web.setBackgroundColor(0xFFE8EAF0);
        // 双 保险: 页 面 (data URL + 网 络 瓦 片) 就 绪 后 再 注 一 次 锁 定 坐 标, 防 缓 存 旧 页 带 旧 中 心.
        // 800ms (瓦 片 快) + 2500ms (缓 慢 网 络) 各 一 次, __kpnGoto 幂 等.
        if(sLoc!=null && sLoc.contains(",")){
            final double fl=Double.parseDouble(sLoc.split(",")[0].trim()), fo=Double.parseDouble(sLoc.split(",")[1].trim());
            for(final long dms : new long[]{800,2500}){
                web.postDelayed(new Runnable(){ @Override public void run(){
                    try{ web.evaluateJavascript("window.__kpnGoto && __kpnGoto("+fl+","+fo+");", null); }catch(Throwable t){}
                }}, dms);
            }
        }
        root.addView(web, new LinearLayout.LayoutParams(-1,0,1f));

        LinearLayout btnRow=new LinearLayout(this); btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL); btnRow.setBackgroundColor(Color.WHITE);
        btnRow.setPadding(pad, dp(8), pad, dp(8));
        TextView cur=new TextView(this); cur.setText("用当前定位"); cur.setTextColor(0xFF1F4E8A);
        cur.setTextSize(TypedValue.COMPLEX_UNIT_SP,14); cur.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        cur.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ useCurrentLocation(); } });
        btnRow.addView(cur, new LinearLayout.LayoutParams(-2,-2));
        TextView lock=new TextView(this); lock.setText("锁定坐标"); lock.setTextColor(Color.WHITE);
        lock.setBackgroundColor(0xFF1F4E8A); lock.setGravity(Gravity.CENTER);
        lock.setTextSize(TypedValue.COMPLEX_UNIT_SP,14); lock.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams llp=new LinearLayout.LayoutParams(0,-2,1f); llp.leftMargin=dp(10);
        lock.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ lockAndSave(); } });
        btnRow.addView(lock, llp);
        root.addView(btnRow, new LinearLayout.LayoutParams(-1,-2));

        setContentView(root);
        web.loadDataWithBaseURL("https://mobilelearn.chaoxing.com/", PAGE, "text/html", "UTF-8", null);
    }

    private double[] center(){
        String s=KsnSign.loadLocation(this);
        if(s!=null && s.contains(",")){
            // §5.4 泄漏修复：这里原来打完整 "lat,lng,地址"。
            // 坐标 + 地址 = 可定位到具体个人，属于本次必须清掉的一类。
            // 保留「有没有锁定坐标」这个诊断信息，值一律不回显。
            String[] p=s.split(",");
            try{
                double[] c=new double[]{Double.parseDouble(p[0].trim()), Double.parseDouble(p[1].trim())};
                android.util.Log.i("KSN-LOCP","center: 使用已锁定坐标 (值不落日志)");
                return c;
            }catch(Throwable t){}
        }
        android.util.Log.i("KSN-LOCP","center: 无锁定坐标 → 兜底默认中心");
        return new double[]{39.9042, 116.4074};
    }
    private String PAGE="<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'>"
      +"<link rel=stylesheet href='https://unpkg.com/leaflet@1.9.4/dist/leaflet.css'>"
      +"<style>html,body,#m{margin:0;height:100%;width:100%}#m{background:#e8eaf0}"
      +"#box{position:fixed;left:12px;bottom:12px;background:#fff;border-radius:8px;padding:8px 10px;box-shadow:0 2px 8px rgba(0,0,0,.25);font:13px sans-serif;z-index:9999;max-width:80%}"
      +"#coord{font-weight:bold;color:#1f4e8a}#tip{color:#888;font-size:11px}#msg{color:#c53030;font-size:11px;min-height:13px}"
      +".leaflet-marker-icon{cursor:pointer}</style>"
      +"<script src='https://unpkg.com/leaflet@1.9.4/dist/leaflet.js'></script>"
      +"</head><body><div id=m></div><div id=box><div>坐标 <span id=coord>…</span></div><div id=msg></div><div id=tip>点地图/拖图钉选点 · 双指缩放</div></div>"
      +"<script>var C="+JSONArray()+";var map=L.map('m',{zoomControl:true}).setView([C[0],C[1]],16);var mk=null,cur=[C[0],C[1]];"
      +"function setMsg(t){document.getElementById('msg').textContent=t||'';}"
      +"var SAT=L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',{maxZoom:19,attribution:'Sat'});"
      +"var LAB=L.tileLayer('https://server.arcgisonline.com/ArcGIS/rest/services/Reference/World_Boundaries_and_Places/MapServer/tile/{z}/{y}/{x}',{maxZoom:19,attribution:'Lab'});"
      +"var OSM=L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{maxZoom:19,attribution:'OSM'});"
      +"SAT.addTo(map);LAB.addTo(map);SAT.on('tileerror',function(){ if(!window.__satfail){ window.__satfail=1; OSM.addTo(map); LAB.remove(); } });"
      +"function centerOn(ll){cur=[ll[0],ll[1]];document.getElementById('coord').textContent=cur[0].toFixed(6)+', '+cur[1].toFixed(6);"
      +"if(mk){mk.setLatLng(cur,{draggable:true});}else{mk=L.marker(cur,{draggable:true,icon:L.divIcon({className:'',html:'<div style=\"width:22px;height:22px;border-radius:50%;background:#ff3b30;border:3px solid #fff;box-shadow:0 1px 4px rgba(0,0,0,.5)\"></div>',iconAnchor:[11,11]})}).addTo(map); mk.on('dragend',function(){centerOn([mk.getLatLng().lat,mk.getLatLng().lng]);});}"
      +"try{kpn.pick(cur[0],cur[1]);}catch(e){}};"
      +"map.on('click',function(e){centerOn([e.latlng.lat,e.latlng.lng]);});"
      +"window.__kpnSetCoord=function(lat,lng){ if(!isFinite(lat)||!isFinite(lng)){setMsg('坐标无效');return;} centerOn([lat,lng]); map.setView([lat,lng],18); setMsg('已跳到指定坐标 · 拖针微调后锁定'); };"
      +"window.__kpnGoto=function(lat,lng){ if(!isFinite(lat)||!isFinite(lng))return; centerOn([lat,lng]); map.setView([lat,lng],16); };"
      +"centerOn([C[0],C[1]]);"
      +"</script></body></html>";
    private String JSONArray(){ double[] c=center(); return "["+c[0]+","+c[1]+"]"; }
    // 「用 当 前 定 位」: 原 生 拿 最 近 一 次 定 位 (gps/network 取 新 者), 直 接 注 入 跳 转; 拿 不 到 明 确 提 示 (不 再 静 默 没 反 应).
    //  WebView 的 navigator.geolocation 在 本 机 常 返 假/无 定 位, 故 走 原 生 LocationManager.
    private void useCurrentLocation(){
        try{
            android.location.LocationManager lm=(android.location.LocationManager) getSystemService(android.content.Context.LOCATION_SERVICE);
            android.location.Location best=null;
            String[] provs={"gps","network","passive"};
            for(String p:provs){ try{ android.location.Location l=lm.getLastKnownLocation(p); if(l!=null && (best==null || l.getTime()>best.getTime())) best=l; }catch(Throwable t){} }
            if(best!=null){
                final double la=best.getLatitude(), lo=best.getLongitude();
                web.post(new Runnable(){ @Override public void run(){ try{ web.evaluateJavascript("window.__kpnSetCoord && __kpnSetCoord("+la+","+lo+");", null); }catch(Throwable t){} } });
                if(best.isFromMockProvider()){
                    Toast.makeText(this,"⚠ 当前定位是假的 (mock 定位器/模拟器) · 只看不要锁定 · 建议直输坐标",Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this,"已跳到最近定位 (精度 "+(int)Math.round(best.getAccuracy())+"m · 真实 GPS) · 拖针微调后锁定",Toast.LENGTH_LONG).show();
                }
            } else {
                Toast.makeText(this,"没拿到当前定位 (系统定位关 / 权限未给 / 无定位史) · 请直输坐标或点图选点",Toast.LENGTH_LONG).show();
            }
        }catch(Throwable t){
            Toast.makeText(this,"定位失败 ("+t+") · 请直输坐标或点图选点",Toast.LENGTH_LONG).show();
        }
    }
    // 直 接 输 入 坐 标: 支 持 "纬 度, 经 度" / "纬 度,经度" / 中 文 逗 号 / 空 格 分 隔; 数 字 直 传 JS 无 引 号 注 入 风 险
    private void doSetCoord(){
        String s=coordBox.getText().toString().trim();
        if(s.length()==0){ Toast.makeText(this,"输入坐标: 纬度, 经度 (例 30.5728, 104.0801)",Toast.LENGTH_LONG).show(); return; }
        String[] p=s.split("[,，;\\s]+");
        if(p.length<2 || p[0].length()==0 || p[1].length()==0){ Toast.makeText(this,"格式: 纬度, 经度 (例 30.5728, 104.0801)",Toast.LENGTH_LONG).show(); return; }
        double lat,lng;
        try{ lat=Double.parseDouble(p[0]); lng=Double.parseDouble(p[1]); }
        catch(Throwable t){ Toast.makeText(this,"坐标无效: "+s,Toast.LENGTH_LONG).show(); return; }
        if(lat<-90||lat>90||lng<-180||lng>180){ Toast.makeText(this,"坐标超范围 (纬 -90~90, 经 -180~180)",Toast.LENGTH_LONG).show(); return; }
        try{ web.evaluateJavascript("window.__kpnSetCoord && __kpnSetCoord("+lat+","+lng+");", null); }catch(Throwable t){}
    }
    private void lockAndSave(){
        double[] c = KsnSign.lastPicked!=null ? KsnSign.lastPicked : center();
        KsnSign.saveLockedLocation(this, c[0], c[1]);
        KsnSign.markLocked(this, true);
        Toast.makeText(this, "坐标已锁定: "+String.format(java.util.Locale.US,"%.5f,%.5f",c[0],c[1]), Toast.LENGTH_LONG).show();
        finish();
    }
    private class PickerBridge{
        final KsnLocPicker a;
        PickerBridge(KsnLocPicker a){ this.a=a; }
        @android.webkit.JavascriptInterface
        public void pick(double lat, double lng){ KsnSign.lastPicked=new double[]{lat,lng}; picked=true; }
    }
    private int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density); }
}
