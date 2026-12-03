package com.ka.ksn;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/** KSN 液态玻璃 Dock: 圆角胶囊玻璃 + 5 圆形槽 (首页/学习/发现/我的/KSN) + 可拖拽回弹 + 选中指示平滑滑动.
 *  槽 0-3 → 学习通原生底栏同位置 TabButton.performClick; 槽 4 (KSN) → 打开 KSN 配置面板. */
public class KsnGlassDock extends View {
    private String[] iconNames = {"main_tab_bottom_selected","tab_course_selected","tab_find_normal","ic_tab_my_selected",null};
    private String[] labels = {"首页","学习","发现","我的","KSN"};
    private int n = 5;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private Bitmap[] icons;
    private int sel = 0;
    private float selF = 0f;
    private ValueAnimator selAnim;
    private float dragX = 0f, lastX = 0f;
    private boolean down = false;
    private ValueAnimator spring;
    private int panelH, slotR, gap, inset, panelW;
    private float downX; private int downSlot=-1; private boolean moved=false;
    private Paint labelPaint, glassPaint;

    public KsnGlassDock(Context c){ super(c); init(c); }
    public KsnGlassDock(Context c, AttributeSet a){ super(c,a); init(c); }
    public KsnGlassDock(Context c, AttributeSet a, int st){ super(c,a,st); init(c); }

    private void init(Context c){
        int d = dp(c, 1);
        slotR = (int)(20*d);
        gap = (int)(13*d);
        inset = (int)(18*d);
        panelH = (int)(slotR*2 + 30*d);
        panelW = inset*2 + n*(slotR*2) + (n-1)*gap + (int)(10*d);
        icons = new Bitmap[n];
        for(int i=0;i<n;i++) icons[i]= iconNames[i]==null ? null : icon(c, iconNames[i]);
        labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTextSize((int)(10*d));
        glassPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        setWillNotDraw(false);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    private int dp(Context c, int v){ return (int)(v * c.getResources().getDisplayMetrics().density); }

    private Bitmap icon(Context c, String name){
        int id = c.getResources().getIdentifier(name, "drawable", c.getPackageName());
        if(id <= 0) return null;
        try {
            Drawable dr = c.getResources().getDrawable(id);
            int s = dp(c, 38);
            Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(b);
            dr.setBounds(0,0,s,s);
            dr.draw(cv);
            return b;
        } catch (Throwable t){ return null; }
    }

    private float slotX(int i, float vw){
        float cx = vw/2f + dragX;
        float slotC0 = cx - ( (n*(slotR*2)+(n-1)*gap) )/2f + slotR;
        return slotC0 + i*(slotR*2+gap);
    }

    @Override protected void onDraw(Canvas c){
        int vw = getWidth(), vh = getHeight();
        float cx = vw/2f + dragX;
        float top = vh/2f - panelH/2f;
        float left = cx - panelW/2f, right = cx + panelW/2f, bottom = top + panelH;
        float rr = panelH/2f;
        float iconCy = top + slotR + gap*0.35f;

        p.setStyle(Paint.Style.FILL);
        p.setShadowLayer(12f, 0f, 3f, 0x5C000000);
        p.setShader(new LinearGradient(left, top, left, bottom,
            0xF2EAF2FC, 0xECF2FA, Shader.TileMode.CLAMP));
        path.reset();
        path.addRoundRect(left, top, right, bottom, rr, rr, Path.Direction.CW);
        c.drawPath(path, p);
        p.setShadowLayer(0,0,0,0);
        p.setShader(new LinearGradient(left, bottom-panelH*0.5f, left, bottom,
            0x00FFFFFF, 0x66FFFFFF, Shader.TileMode.CLAMP));
        path.reset();
        path.addRoundRect(left+2, bottom-panelH*0.4f, right-2, bottom-2, rr, rr, Path.Direction.CW);
        c.drawPath(path, p);
        int[] gc = {0x00FFFFFF, 0x66FFFFFF, 0x00FFFFFF};
        float[] gp = {0f, 0.45f, 1f};
        p.setShader(new LinearGradient(cx-panelW*0.3f, top, cx+panelW*0.3f, top+panelH*0.5f, gc, gp, Shader.TileMode.CLAMP));
        path.reset();
        path.addRoundRect(left+rr*0.5f, top+2, right-rr*0.5f, top+panelH*0.45f, rr*0.5f, rr*0.5f, Path.Direction.CW);
        c.drawPath(path, p);
        p.setShader(null);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.5f);
        p.setColor(0x99CCE8FF);
        path.reset();
        path.addRoundRect(left, top, right, bottom, rr, rr, Path.Direction.CW);
        c.drawPath(path, p);

        float ix = slotX(0, vw) + selF * (slotR*2 + gap);
        p.setStyle(Paint.Style.FILL);
        p.setColor(0x55FFFFFF);
        path.reset();
        path.addRoundRect(ix-slotR-gap/3f, top+inset/2f, ix+slotR+gap/3f, bottom-inset/2f, slotR, slotR, Path.Direction.CW);
        c.drawPath(path, p);

        for(int i=0;i<n;i++){
            float sx = slotX(i, vw);
            float sy = iconCy;
            boolean hasIcon = icons[i] != null;
            boolean isSel = (i == (int)(selF+0.5f));
            boolean isKsn = (i == n-1);
            p.setStyle(Paint.Style.FILL);
            p.setColor(isSel ? 0x553A86FF : 0x33FFFFFF);
            c.drawCircle(sx, sy, slotR, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(isSel ? 0xBBA9D8FF : 0x44B9CFE8);
            c.drawCircle(sx, sy, slotR, p);
            if(hasIcon){
                float is = slotR*0.9f;
                c.drawBitmap(icons[i], sx-is/2, sy-is/2, null);
                labelPaint.setColor(isSel?0xFF3A86FF:0xFF6C7A8E);
                c.drawText(labels[i], sx, bottom - inset/2f, labelPaint);
            } else {
                // KSN 槽: 圆内 "K" + 玻璃橙 (区别于原生 tab), 圆下标签 KSN
                p.setStyle(Paint.Style.FILL);
                p.setColor(isSel?0xFFFF7A1A:0xFF9AA4B2);
                p.setTextSize(slotR*1.05f);
                p.setTextAlign(Paint.Align.CENTER);
                c.drawText("K", sx, sy + slotR*0.38f, p);
                labelPaint.setColor(isKsn ? (isSel?0xFFFF7A1A:0xFF6C7A8E) : (isSel?0xFF3A86FF:0xFF6C7A8E));
                c.drawText(labels[i], sx, bottom - inset/2f, labelPaint);
            }
        }
    }

    @Override protected void onMeasure(int ws, int hs){
        setMeasuredDimension(panelW, panelH);
    }

    @Override public boolean onTouchEvent(MotionEvent e){
        if(spring!=null && spring.isRunning()) spring.cancel();
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                down=true; lastX=e.getX(); downX=e.getX(); moved=false;
                downSlot = hitSlot(e.getX());
                if(downSlot>=0) slideTo(downSlot);
                break;
            case MotionEvent.ACTION_MOVE:
                if(Math.abs(e.getX()-downX) > 24) moved=true;
                dragX += (e.getX()-lastX);
                lastX = e.getX();
                float lim = getWidth()/2f - panelW/2f;
                if(lim>0){ if(dragX>lim)dragX=lim; if(dragX<-lim)dragX=-lim; }
                invalidate();
                break;
            case MotionEvent.ACTION_UP:
                down=false;
                if(moved){ springBack(); }
                else { if(downSlot>=0) onSlotClick(downSlot); }
                break;
        }
        return true;
    }

    private int hitSlot(float x){
        for(int i=0;i<n;i++){
            if(Math.abs(slotX(i, getWidth()) - x) < slotR + gap/2f) return i;
        }
        return -1;
    }

    // 槽 4 (KSN) → 配置面板; 槽 0-3 → 原生 tab
    private void onSlotClick(int slot){
        if(slot == n-1){
            post(new Runnable(){ @Override public void run(){ KsnAttach.openPanel(getContext()); } });
            return;
        }
        clickNativeTab(slot);
    }

    private void clickNativeTab(int slot){
        try{
            android.app.Activity act=(android.app.Activity)getContext();
            View root=act.getWindow().getDecorView();
            final int rh=root.getHeight();
            java.util.ArrayList<View> btns=new java.util.ArrayList<View>();
            collectTabButtons(root, btns, rh);
            java.util.Collections.sort(btns, new java.util.Comparator<View>(){
                @Override public int compare(View a, View b){ return Integer.compare(a.getLeft(), b.getLeft()); }
            });
            if(slot>=0 && slot<btns.size()){
                View tv=btns.get(slot);
                if(tv!=null){ post(new Runnable(){ @Override public void run(){ tv.performClick(); } }); }
            }
        }catch(Throwable t){}
    }
    private void collectTabButtons(View v, java.util.List<View> out, int rh){
        if(v==null) return;
        String cn=v.getClass().getName();
        if(cn.equals("com.fanzhou.widget.TabButton") && v.getVisibility()==View.VISIBLE
           && (rh<=0 || v.getTop()+v.getHeight()/2 > rh*0.82f)){
            out.add(v);
        }
        if(v instanceof android.view.ViewGroup){
            android.view.ViewGroup g=(android.view.ViewGroup)v;
            for(int i=0;i<g.getChildCount();i++) collectTabButtons(g.getChildAt(i), out, rh);
        }
    }

    private void slideTo(int i){
        sel = i;
        if(selAnim!=null) selAnim.cancel();
        final float from = selF;
        selAnim = ValueAnimator.ofFloat(from, i);
        selAnim.setDuration(260);
        selAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        selAnim.addUpdateListener(new ValueAnimator.AnimatorUpdateListener(){
            @Override public void onAnimationUpdate(ValueAnimator a){
                selF = (Float)a.getAnimatedValue(); invalidate();
            }
        });
        selAnim.start();
    }

    private void springBack(){
        if(spring!=null) spring.cancel();
        spring = ValueAnimator.ofFloat(dragX, 0f);
        spring.setDuration(320);
        spring.setInterpolator(new android.view.animation.OvershootInterpolator(1.4f));
        spring.addUpdateListener(new ValueAnimator.AnimatorUpdateListener(){
            @Override public void onAnimationUpdate(ValueAnimator a){
                dragX = (Float)a.getAnimatedValue(); invalidate();
            }
        });
        spring.start();
    }
}
