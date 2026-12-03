package com.ka.ksn;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;

/** KSN 首 次 启 动 引 导 (只 弹 一 次): 请求 所 有 权限 → KSN 品牌/逆向 说明 → 隐 私 协议 同 意 → 手 动 输 入 确 认.
 *  完成 写 ksn_user.json ksn_onboarded=true → 以 后 永 不 再 弹 (设 置 保 存 也 保 留 该 标 记).
 *  代 表: KSN; 有 问 题 联 系 QQ 3272707794; 求 仓 库 一 颗 ⭐. */
public class KsnOnboard extends Activity {
    private final String[] PERMS={
        "android.permission.POST_NOTIFICATIONS",
        "android.permission.ACCESS_FINE_LOCATION",
        "android.permission.ACCESS_COARSE_LOCATION",
        "android.permission.READ_PHONE_STATE",
    };
    private boolean agreed=false;
    private EditText conf;
    private TextView ok;

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        requestPermissionsAll();
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFFDCE8F7);

        // 品 牌 头 (居 中)
        LinearLayout head=new LinearLayout(this); head.setOrientation(LinearLayout.VERTICAL); head.setGravity(Gravity.CENTER);
        head.setPadding(dp(20),dp(30),dp(20),dp(8));
        LinearLayout.LayoutParams headLp=lp(-1,-2,0); headLp.bottomMargin=dp(4); root.addView(head, headLp);
        TextView brand=new TextView(this); brand.setText("KSN"); brand.setTextColor(0xFF1F4E8A);
        brand.setTextSize(44); brand.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(brand, lp(-1,-2,0));
        TextView sub=new TextView(this); sub.setText("KSN · 智 能 答 题 引 擎"); sub.setTextColor(0xFF10203A);
        sub.setTextSize(17); sub.setTypeface(Typeface.DEFAULT_BOLD); sub.setPadding(0,dp(2),0,0);
        head.addView(sub, lp(-1,-2,0));

        // 液 态 玻 璃 卡 容 纳 全 部 内 容
        View glass=KsnAttach.glassCard(this, dp(24), true);
        LinearLayout body=new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(22),dp(20),dp(22),dp(20));
        View holder=body;
        if(glass!=null){ ((android.view.ViewGroup)glass).addView(body, new android.widget.FrameLayout.LayoutParams(-1, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)); holder=glass; }
        ScrollView sv=new ScrollView(this); sv.setPadding(dp(16),dp(10),dp(16),dp(16));
        sv.addView(holder, new ScrollView.LayoutParams(-1,-2));
        root.addView(sv, lp(-1,0,1f));

        TextView info=new TextView(this); info.setTextColor(0xFF2A3A52); info.setTextSize(15); info.setLineSpacing(dp(4),1f);
        info.setText("本 版 由 KSN 逆 向 分 析 完 成 · 代 表: KSN\n\n"
            +"· 自动 答 题 (考 试/作 业/随 堂) · 自 动 交 卷\n"
            +"· 签 到 自 动 (人 脸/签 到 码/手 势/定 位/口 令)\n"
            +"· 考 试 脱 控 · 液 态 玻 璃 设 置 · 自 主 更 新\n\n"
            +"隐 私 说 明: 配 置/人 脸 照/锁 定 坐 标 只 存 本 地 应 用 目 录,\n"
            +"AI 请 求 仅 发 你 自 填 的 模 型 接 口, 不 上 传 个 人 数 据.\n\n"
            +"有 问 题 联 系: QQ 3272707794");
        body.addView(info, lp(-1,-2,0));

        TextView disclaim=new TextView(this); disclaim.setText("· 本 软 件 仅 供 学 习 / 测 试 · 请 合 理 使 用, 少 用 本 软 件, 多 去 仓 库 支 持 一 下 ·");
        disclaim.setTextColor(0xFF8A9AB5); disclaim.setTextSize(13); disclaim.setPadding(0,dp(12),0,0);
        body.addView(disclaim, lp(-1,-2,0));

        // 作 者 GitHub: 头 像 + 仓 库 + 求 star
        String repo="phamcucpqrwbbnposhmn96-ui/KSNStudy";
        try{ String raw=KsnConfig.load(this); if(raw!=null&&raw.length()>2){ String r=new JSONObject(raw).optString("ksnRepo",""); if(r.length()>3) repo=r; } }catch(Throwable t){}
        final String repoF=repo;
        final String owner=repoF.contains("/")?repoF.substring(0,repoF.indexOf("/")):repoF;
        LinearLayout auth=new LinearLayout(this); auth.setOrientation(LinearLayout.HORIZONTAL); auth.setGravity(Gravity.CENTER_VERTICAL);
        auth.setPadding(0,dp(8),0,0);
        final ImageView av=new ImageView(this);
        android.graphics.drawable.GradientDrawable avb=new android.graphics.drawable.GradientDrawable(); avb.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        avb.setColor(0xFFCFE0FF); avb.setStroke(dp(1),0x66FFFFFF); av.setBackground(avb);
        av.setPadding(dp(3),dp(3),dp(3),dp(3)); av.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int asz=dp(52); auth.addView(av, new LinearLayout.LayoutParams(asz,asz));
        final ImageView avF=av;
        new Thread(new Runnable(){ @Override public void run(){
            try{ java.net.HttpURLConnection c=(java.net.HttpURLConnection)new java.net.URL("https://avatars.githubusercontent.com/"+owner+"?s=128").openConnection();
                c.setConnectTimeout(10000); c.setReadTimeout(15000);
                if(c.getResponseCode()==200){ android.graphics.Bitmap bmp=android.graphics.BitmapFactory.decodeStream(c.getInputStream());
                    runOnUiThread(new Runnable(){ @Override public void run(){ if(bmp!=null) avF.setImageBitmap(bmp); } }); }
            }catch(Throwable t){}
        }}).start();
        LinearLayout avt=new LinearLayout(this); avt.setOrientation(LinearLayout.VERTICAL); avt.setPadding(dp(12),0,0,0);
        TextView rt=new TextView(this); rt.setText(repoF+"  ·  KSN 开 发"); rt.setTextColor(0xFF1F4E8A); rt.setTextSize(14); rt.setTypeface(Typeface.DEFAULT_BOLD);
        avt.addView(rt);
        TextView star=new TextView(this); star.setText("求 个 ⭐ 支 持 · 点 我 去 仓 库 点 star →"); star.setTextColor(0xFF5A7396); star.setTextSize(13);
        star.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
            try{ android.content.Intent i=new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/"+repoF));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK); startActivity(i); }catch(Throwable t){} } });
        avt.addView(star);
        auth.addView(avt, new LinearLayout.LayoutParams(0,-2,1f));
        body.addView(auth, lp(-1,-2,0));

        // 同 意 隐 私 协 议 (整 行 醒 目 可 点, 带 ☐/☑)
        final EditText confF=new EditText(this); confF.setHint("输 入 KSN 确 认 已 阅 读 并 同 意");
        confF.setPadding(dp(14),dp(12),dp(14),dp(12)); confF.setSingleLine(true); confF.setBackgroundColor(0xFFFFFFFF);
        conf=confF; body.addView(conf, lp(-1,-2,0));

        final TextView agree=new TextView(this);
        setPill(agree, 0x22FFFFFF, dp(14));
        agree.setTextSize(15); agree.setTextColor(0xFF5A7396); agree.setGravity(Gravity.CENTER);
        agree.setPadding(dp(16),dp(12),dp(16),dp(12)); agree.setText("☐  我 已 阅 读 并 同 意 KSN 隐 私 协 议");
        LinearLayout.LayoutParams agrLp=lp(-1,-2,0); agrLp.topMargin=dp(12);
        agree.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ agreed=!agreed;
            agree.setText(agreed?"✓  已 同 意 KSN 隐 私 协 议":"☐  我 已 阅 读 并 同 意 KSN 隐 私 协 议");
            agree.setTextColor(agreed?0xFF2E8B57:0xFF5A7396);
            setPill(agree, agreed?0x332E8B57:0x22FFFFFF, dp(14));
            refreshOk(); } });
        body.addView(agree, agrLp);

        ok=new TextView(this); ok.setText("完 成 · 进 入 KSN"); ok.setTextColor(Color.WHITE); ok.setTextSize(16);
        ok.setTypeface(Typeface.DEFAULT_BOLD); ok.setGravity(Gravity.CENTER); ok.setPadding(dp(0),dp(13),dp(0),dp(13));
        setPill(ok, 0xFF1F4E8A, dp(24)); ok.setAlpha(0.45f); ok.setEnabled(false);
        LinearLayout.LayoutParams okLp=lp(-1,-2,0); okLp.topMargin=dp(14);
        ok.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ finishOnboard(); } });
        body.addView(ok, okLp);

        conf.addTextChangedListener(new android.text.TextWatcher(){
            @Override public void beforeTextChanged(CharSequence s,int a,int b,int c){}
            @Override public void onTextChanged(CharSequence s,int a,int b,int c){ refreshOk(); }
            @Override public void afterTextChanged(android.text.Editable e){}
        });

        setContentView(root);
    }

    private void refreshOk(){
        if(ok==null) return;
        boolean ready=agreed && conf!=null && conf.getText().toString().trim().toUpperCase().contains("KSN");
        ok.setEnabled(ready); ok.setAlpha(ready?1f:0.45f); ok.setTextColor(ready?Color.WHITE:0xFF8899AA);
    }
    private void finishOnboard(){
        try{ String raw=KsnConfig.load(this); JSONObject o=(raw!=null&&raw.length()>2)?new JSONObject(raw):new JSONObject();
            o.put("ksn_onboarded", true); o.put("ksn_contact_qq","3272707794"); KsnConfig.save(this, o.toString()); }catch(Throwable t){}
        finish();
    }
    private void requestPermissionsAll(){
        try{
            java.util.ArrayList<String> need=new java.util.ArrayList<String>();
            for(String p:PERMS){ if(checkSelfPermission(p)==PackageManager.PERMISSION_DENIED) need.add(p); }
            if(need.size()>0) requestPermissions(need.toArray(new String[0]), 9901);
        }catch(Throwable t){}
    }
    @Override public void onRequestPermissionsResult(int r,String[] ps,int[] gr){ super.onRequestPermissionsResult(r,ps,gr); }
    private void setPill(TextView t, int bg, int r){
        android.graphics.drawable.GradientDrawable g=new android.graphics.drawable.GradientDrawable(); g.setColor(bg); g.setCornerRadius(r); t.setBackground(g);
    }
    private int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams lp(int w,int h,float weight){ LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(w,h); if(weight>0)p.weight=weight; return p; }
}
