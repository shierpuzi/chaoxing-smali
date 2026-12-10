package com.ka.ksn;
import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** KSN 配置面板 (液态玻璃风): 填自己的 API/模型/视觉/参数 + 自动答题开关 + 运行日志.
 *  保存 → 手机本地 ksn_user.json; 答题引擎 (native ksnAnswer / app.js) 优先读它. */
public class KsnPanel extends FrameLayout {
    private final Context ctx;
    private EditText ep, key, model, vmodel, temp, reason, batch;
    private CheckBox cbExam, cbWork, cbQuiz, cbSubmit, cbFocus;
    private TextView logView;

    public KsnPanel(Context c){
        super(c);
        this.ctx=c;
        int pad=dp(14);

        LinearLayout root=new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xE6101B30);
        root.setPadding(pad, pad, pad, pad);

        // 标题行
        LinearLayout title=new LinearLayout(c);
        title.setOrientation(LinearLayout.HORIZONTAL);
        title.setGravity(Gravity.CENTER_VERTICAL);
        TextView t=new TextView(c);
        t.setText("KSN 自动答题 · 配置");
        t.setTextColor(0xFFE8F0FF);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        title.addView(t, new LinearLayout.LayoutParams(-2, -2));
        Button close=new Button(c);
        close.setText("✕");
        close.setAllCaps(false);
        close.setBackgroundColor(0x33FFFFFF);
        close.setTextColor(0xFFE8F0FF);
        close.setOnClickListener(new OnClickListener(){ @Override public void onClick(View v){ KsnAttach.closePanel(ctx); } });
        title.addView(close, new LinearLayout.LayoutParams(-2, -2));
        root.addView(title);

        ep=addEdit(root, "API Endpoint");
        key=addEdit(root, "API Key");
        LinearLayout mrow=new LinearLayout(c); mrow.setOrientation(LinearLayout.HORIZONTAL);
        model=addEditTo(mrow, "模型"); vmodel=addEditTo(mrow, "视觉模型");
        root.addView(mrow, fill());
        temp=addEdit(root, "temperature");
        reason=addEdit(root, "reasoning (none=最快)");
        batch=addEdit(root, "maxBatch");

        LinearLayout sw=new LinearLayout(c); sw.setOrientation(LinearLayout.HORIZONTAL);
        cbExam=addCheck(sw, "考试"); cbWork=addCheck(sw, "作业");
        cbQuiz=addCheck(sw, "随堂"); cbSubmit=addCheck(sw, "自动交");
        root.addView(sw, fill());
        cbFocus=addCheckV(root, "切屏脱敏 (贴屏不上报)");

        logView=new TextView(c);
        logView.setText("(暂无运行日志)");
        logView.setTextColor(0xFF9FD0FF);
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setBackgroundColor(0x22081020);
        root.addView(logView, fill());

        Button save=new Button(c);
        save.setText("保存配置");
        save.setAllCaps(false);
        save.setBackgroundColor(0xFF1F4E8A);
        save.setTextColor(0xFFFFFFFF);
        save.setOnClickListener(new OnClickListener(){ @Override public void onClick(View v){ saveCfg(); } });
        root.addView(save, fill());

        ScrollView sv=new ScrollView(c);
        sv.addView(root, new ScrollView.LayoutParams(-1, -2));

        int panelH=(int)(c.getResources().getDisplayMetrics().heightPixels*0.72f);
        FrameLayout.LayoutParams svp=new FrameLayout.LayoutParams(-1, panelH);
        svp.gravity=Gravity.BOTTOM;
        svp.setMargins(0,0,0,dp(8));
        addView(sv, svp);

        loadCfg();
    }

    private LinearLayout.LayoutParams fill(){ return new LinearLayout.LayoutParams(-1, -2); }
    private int dp(int v){ return (int)(v * getContext().getResources().getDisplayMetrics().density); }

    private EditText addEdit(LinearLayout parent, String hint){
        EditText e=new EditText(ctx);
        e.setHint(hint); e.setTextColor(0xFFE8F0FF); e.setHintTextColor(0xFF6C7A8E);
        e.setBackgroundColor(0x22FFFFFF); e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0,0,0,dp(6));
        parent.addView(e, lp);
        return e;
    }
    private EditText addEditTo(LinearLayout row, String hint){
        EditText e=new EditText(ctx);
        e.setHint(hint); e.setTextColor(0xFFE8F0FF); e.setHintTextColor(0xFF6C7A8E);
        e.setBackgroundColor(0x22FFFFFF); e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        row.addView(e, new LinearLayout.LayoutParams(0, -2, 1f));
        return e;
    }
    private CheckBox addCheck(LinearLayout parent, String text){
        CheckBox cb=new CheckBox(ctx);
        cb.setText(text); cb.setTextColor(0xFFE8F0FF);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0, -2, 1f);
        parent.addView(cb, lp);
        return cb;
    }
    private CheckBox addCheckV(LinearLayout parent, String text){
        CheckBox cb=new CheckBox(ctx);
        cb.setText(text); cb.setTextColor(0xFFE8F0FF);
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1, -2); lp.setMargins(0, dp(6), 0, dp(6));
        parent.addView(cb, lp);
        return cb;
    }

    private void loadCfg(){
        try{
            String raw=KsnConfig.load(ctx);
            if(raw!=null && raw.length()>2){
                org.json.JSONObject o=new org.json.JSONObject(raw);
                ep.setText(o.optString("endpoint",""));
                key.setText(o.optString("apiKey",""));
                model.setText(o.optString("model",""));
                vmodel.setText(o.optString("visionModel",""));
                temp.setText(o.has("temperature")?String.valueOf(o.getDouble("temperature")):"0");
                reason.setText(o.optString("reasoning","none"));
                batch.setText(o.has("maxBatch")?String.valueOf(o.getInt("maxBatch")):"80");
                org.json.JSONObject auto=o.optJSONObject("auto");
                if(auto!=null){
                    cbExam.setChecked(auto.optBoolean("exam",true));
                    cbWork.setChecked(auto.optBoolean("work",true));
                    cbQuiz.setChecked(auto.optBoolean("quiz",true));
                    cbSubmit.setChecked(auto.optBoolean("submit",false));
                }else{ cbExam.setChecked(true); cbWork.setChecked(true); cbQuiz.setChecked(true); cbSubmit.setChecked(false); }
                cbFocus.setChecked(o.optBoolean("focusPin",false));
            }else{
                ep.setText("");
                key.setText("在此填入你自己的 API Key");
                model.setText("");
                temp.setText("0"); reason.setText("none"); batch.setText("80");
                cbExam.setChecked(true); cbWork.setChecked(true); cbQuiz.setChecked(true); cbSubmit.setChecked(true); cbFocus.setChecked(false);
            }
            String tail=KsnConfig.dumpTail(ctx, 4);
            logView.setText(tail==null||tail.length()==0 ? "(暂无运行日志)" : tail);
        }catch(Throwable t){}
    }

    private void saveCfg(){
        try{
            // ⚠ 必须**增量写**，不能 new 一个空对象整体覆写。
            // 原来这里是 `new JSONObject()` 然后只 put 面板上的几个字段，
            // 于是用户只要点一次面板「保存」，ksn_user.json 里的
            //   tikuKeys(卡密池) / loginAccount / loginPassword / tikuFreeKey /
            //   examGuard / examNoWatermark / examBlockMonitor / examHidePopup /
            //   answerOverlay / logEnabled / logDebug / logRawDump … 全部被抹掉。
            // 现在先读现有配置，只覆盖面板真正管理的字段。
            org.json.JSONObject o;
            try{
                String cur=KsnConfig.load(ctx);
                o=(cur!=null && cur.length()>2)? new org.json.JSONObject(cur) : new org.json.JSONObject();
            }catch(Throwable t){ o=new org.json.JSONObject(); }

            o.put("endpoint", clean(ep.getText().toString(), ""));
            o.put("apiKey", clean(key.getText().toString(), ""));
            o.put("model", clean(model.getText().toString(), ""));
            o.put("visionModel", clean(vmodel.getText().toString(), ""));
            o.put("temperature", parseD(temp.getText().toString(), 0));
            o.put("reasoning", clean(reason.getText().toString(), "none"));
            o.put("maxBatch", parseInt(batch.getText().toString(), 80));
            // auto 也是增量：只改面板上这四个开关，不动 auto 里别的键
            org.json.JSONObject auto=o.optJSONObject("auto");
            if(auto==null) auto=new org.json.JSONObject();
            auto.put("exam", cbExam.isChecked());
            auto.put("work", cbWork.isChecked());
            auto.put("quiz", cbQuiz.isChecked());
            auto.put("submit", cbSubmit.isChecked());
            o.put("auto", auto);
            o.put("focusPin", cbFocus.isChecked());
            boolean ok=KsnConfig.save(ctx, o.toString());
            try{ com.ka.ksn.KsnConfig.resetGuardCache(); }catch(Throwable t){}
            Toast.makeText(ctx, ok?"KSN 配置已保存 · 答题引擎立即生效":"保存失败", Toast.LENGTH_LONG).show();
        }catch(Throwable t){
            Toast.makeText(ctx, "保存失败: "+t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }
    private String clean(String s, String dflt){ s=s==null?"":s.trim(); return s.length()>0?s:dflt; }
    private double parseD(String s, double d){ try{ return Double.parseDouble(s.trim()); }catch(Throwable t){ return d; } }
    private int parseInt(String s, int d){ try{ return Integer.parseInt(s.trim()); }catch(Throwable t){ return d; } }
}
