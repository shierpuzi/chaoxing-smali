package com.ka.ksn;
import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONObject;

/** KSN 智能答题 · 官方 设置 页 (高级 系统/液态玻璃 风): 卡片 分组 + 滑块 + 视觉模型 下拉.
 *  整合 到 设置 里, 不 用 浮层 弹窗. 保存 → ksn_user.json, 答题 引擎 立即 生效, 重启 也 生效 (文件 持久).
 *  默认 凭据 不 写 源码: 从 KsnAgnes.load(null) 的 内置 默认 取. */
public class KsnSettingsActivity extends Activity {
    private KsnAgnes.Cfg cfg;
    private LinearLayout list;
    private ScrollView sv;
    private TextView faceCount;
    private TextView signCodeRow;
    private TextView bridgeStatusRow;
    private android.os.Handler bridgePoll;
    private Runnable bridgePollR;
    private TextView reasoningView;
    private TextView heroStatus;
    private TextView logStatusRow;                     // 「日志与诊断」状态行
    private android.os.Handler logPoll;                // 状态行轮询
    private Runnable logPollR;
    private SeekBar sbCtx, sbTok, sbTemp, sbBatch;
    private TextView vCtx, vTok, vTemp, vBatch;
    private final int REQ_FACE=7771;
    private final int REQ_CAM=7772;
    private java.io.File camFile=null;
    private static final String[] VISOPTS={"跟文本模型一致","自定义视觉模型"};

    @Override protected void onCreate(Bundle b){
        super.onCreate(b);
        // 浅 色 状态/导 航 条 → 消 掉 底 部 黑 条, 和 浅 蓝 页 面 融 为 一 体
        applyLightSystemBars();
        cfg=KsnAgnes.load(this);
        int pad=dp(15);
        LinearLayout root=new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(new android.graphics.drawable.GradientDrawable(
          android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFFEAF3FF, 0xFFD8E6FB}));

        LinearLayout bar=new LinearLayout(this); bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL); bar.setBackgroundColor(0x00000000);
        bar.setPadding(dp(6), dp(14), dp(6), dp(14));
        TextView back=new TextView(this); back.setText("‹"); back.setTextSize(TypedValue.COMPLEX_UNIT_SP,30);
        back.setTextColor(0xFF1F4E8A); back.setGravity(Gravity.CENTER);
        back.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ finish(); } });
        bar.addView(back, lp(-2,-2,0));
        TextView title=new TextView(this); title.setText("KSN 智能答题");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP,19); title.setTextColor(0xFF1B1B1B);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams tl=lp(-2,-2,0); tl.leftMargin=dp(8);
        bar.addView(title, tl);
        root.addView(bar, lp(-1,-2,0));

        sv=new ScrollView(this); sv.setFillViewport(true);
        list=new LinearLayout(this); list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(pad, dp(10), pad, dp(24));
        sv.addView(list, new ScrollView.LayoutParams(-1,-2));
        root.addView(sv, lp(-1,0,1f));

        addHero();

        // ---------- 双桥 实 时 监 测 (答 题 通 道: JSI kaKsnBridge + 二 路 ksnmsg) ----------
        addSection("双桥监测 (答题通道)");
        LinearLayout bcard=addCard();
        bridgeStatusRow=new TextView(this); bridgeStatusRow.setTextColor(0xFF444444); bridgeStatusRow.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        bridgeStatusRow.setPadding(dp(15),dp(10),dp(15),dp(4));
        refreshBridgeRow();
        bcard.addView(bridgeStatusRow, lp(-1,-2,0));
        TextView bridgeTip=new TextView(this); bridgeTip.setTextColor(0xFF8A97A8); bridgeTip.setTextSize(TypedValue.COMPLEX_UNIT_SP,11);
        bridgeTip.setPadding(dp(15),0,dp(15),dp(6));
        bridgeTip.setText("实时监测: 掉了自动重建; JSI+ksnmsg 双路互备, 挂机/切页也不断");
        bcard.addView(bridgeTip, lp(-1,-2,0));
        addButton(bcard,"重建双桥 (强制重注册 + 页面重绑)", new View.OnClickListener(){ @Override public void onClick(View v){
            final String r=com.ka.ksn.KsnInject.rebuildBridges();
            Toast.makeText(KsnSettingsActivity.this, r, Toast.LENGTH_LONG).show();
            refreshBridgeRow();
        }});
        // ---- 模拟进入考试页 ----
        // 真实考试一场就没了 (考完或被测试消耗掉之后就没有考试页可测),
        // 但答题逻辑必须能验证。这里给三个入口:
        //   1) 客户端 WebView —— 走真实渲染路径 (同进程 startActivity,
        //      不受 exported=false 限制), KSN 会正常注入
        //   2) 系统浏览器 —— 只看页面结构, 不注入
        //   3) hosts 说明 —— 最接近真机, 需 root
        addButton(bcard,"模拟进入考试页 (客户端 WebView)", new View.OnClickListener(){ @Override public void onClick(View v){
            com.ka.ksn.KsnExamSim.run(KsnSettingsActivity.this, null, false);
        }});
        addButton(bcard,"模拟考试页 → 系统浏览器 (不注入)", new View.OnClickListener(){ @Override public void onClick(View v){
            com.ka.ksn.KsnExamSim.run(KsnSettingsActivity.this, null, true);
        }});
        addButton(bcard,"复现页该用什么 URL / hosts 怎么配", new View.OnClickListener(){ @Override public void onClick(View v){
            new AlertDialog.Builder(KsnSettingsActivity.this)
                .setTitle("考试页复现 · 接入说明")
                .setMessage(com.ka.ksn.KsnExamSim.hostsHint())
                .setPositiveButton("关闭",null).show();
        }});
        // 1s 轮 询 状 态 行 (onPause 停)
        bridgePoll=new android.os.Handler(android.os.Looper.getMainLooper());
        bridgePollR=new Runnable(){ @Override public void run(){
            refreshBridgeRow();
            bridgePoll.postDelayed(this,1000);
        }};
        refreshBridgeRow();
        bridgePoll.postDelayed(bridgePollR,1000);

        // ---------- 模型 ----------
        addSection("模型");
        LinearLayout mcard=addCard();
        addText(mcard,"API 基址 (填到 /v1, 后缀自动拼)","endpoint");
        addModeSpin(mcard);
        addText(mcard,"API Key","apiKey");
        addText(mcard,"文本模型","model");
        addSpin(mcard,"视觉模型","visionSpin", VISOPTS, 0, "visionOpt");
        addText(mcard,"自定义视觉模型名","visionModel");
        addSwitch(mcard,"支持视觉模型","vision");
        // 数值 参 数 改 成 自 填 输 入 框 (滑 块 划 不 到 刁 钻 值); 只 maxBatch 留 滑 块
        addText(mcard,"上下文容量 (token, 自填)","contextWindow");
        addText(mcard,"单次最大输出 Token (自填)","maxTokens");
        sbBatch=addSeek(mcard,"maxBatch","maxBatch",1,100,1f,"批");
        // 模型 工具 (读 当前 endpoint/key/model 实时 探测, 不 写 新 凭据)
        addButton(mcard,"测试模型连接", new View.OnClickListener(){ @Override public void onClick(View v){ runProbe("连接", new ProbeTask(){ @Override public String run(){ return KsnAgnes.testConnection(KsnSettingsActivity.this); } }); } });
        addButton(mcard,"获取模型列表 → 选一个", new View.OnClickListener(){ @Override public void onClick(View v){ runProbe("模型列表", new ProbeTask(){ @Override public String run(){ return KsnAgnes.listModels(KsnSettingsActivity.this); } }, true, false); } });
        addButton(mcard,"获取该模型支持的思考档位", new View.OnClickListener(){ @Override public void onClick(View v){ runProbe("思考档位", new ProbeTask(){ @Override public String run(){ return KsnAgnes.probeThinking(KsnSettingsActivity.this); } }, false, true); } });
        addButton(mcard,"测试视觉分析 (人脸照 / 内置图)", new View.OnClickListener(){ @Override public void onClick(View v){ runProbe("视觉", new ProbeTask(){ @Override public String run(){ return KsnAgnes.testVision(KsnSettingsActivity.this, visionTestB64()); } }); } });
        // ---------- 题库 (免费库 + 付费库卡密池; 题库优先, 大模型兜底) ----------
        addSection("题库 (命中直接给答案 · 不用模型 · 不耗额度)");
        LinearLayout tcard=addCard();
        addSwitch(tcard,"题库优先 (命中直接用; 全没命中才走模型; 关=只用模型)","tikuFirst");
        addSwitch(tcard,"免费库 (cx.icodef.com, 不用卡密; 服务端限 1 并发, 已串行)","tikuFree");
        addText(tcard,"免费库 Key (可选, 留空就不发 Authorization)","tikuFreeKey");
        addText(tcard,"付费库端点 (默认 search.tikuhai.com)","tikuEndpoint");
        addText(tcard,"题库超时 (秒, 5~30)","tikuTimeout");
        // 付费卡密池: 一行一个 / 逗号分隔都行, 从前往后用, 废一张自动换下一张
        addPara(tcard,"付费库卡密池 (多张: 逗号或换行分隔; 从前往后试, 某张失效/额度用完自动换下一张)","tikuKeys");
        TextView tikuStat=new TextView(this); tikuStat.setTextColor(0xFF444444); tikuStat.setTextSize(TypedValue.COMPLEX_UNIT_SP,12);
        tikuStat.setPadding(dp(15),dp(8),dp(15),dp(8));
        tikuStat.setText("卡密池: "+com.ka.ksn.KsnTiku.poolStatus(cfg.tikuKeys));
        tcard.addView(tikuStat, lp(-1,-2,0));
        final TextView tikuStatRef=tikuStat;
        addButton(tcard,"测试题库连接 (免费库 + 逐张试卡密)", new View.OnClickListener(){ @Override public void onClick(View v){
            Toast.makeText(KsnSettingsActivity.this,"正在测题库…",Toast.LENGTH_SHORT).show();
            new Thread(new Runnable(){ @Override public void run(){
                try{
                    final String r=com.ka.ksn.KsnTiku.test(KsnSettingsActivity.this);
                    runOnUiThread(new Runnable(){ @Override public void run(){
                        try{
                            tikuStatRef.setText("卡密池: "+com.ka.ksn.KsnTiku.poolStatus(cfg.tikuKeys));
                            new AlertDialog.Builder(KsnSettingsActivity.this).setTitle("题库连接测试").setMessage(r)
                              .setPositiveButton("关闭",null).show();
                        }catch(Throwable t){ android.util.Log.w("KSN","题库测试回主线程失败: "+t); }
                    }});
                }catch(Throwable t){
                    android.util.Log.w("KSN","题库测试后台线程异常: "+t);
                    final String msg=String.valueOf(t);
                    runOnUiThread(new Runnable(){ @Override public void run(){
                        try{ Toast.makeText(KsnSettingsActivity.this,"测试题库失败: "+msg,Toast.LENGTH_LONG).show(); }
                        catch(Throwable x){}
                    }});
                }
            }}).start();
        }});
        addButton(tcard,"复位题库状态 (清熔断 + 卡密池回到第 1 张)", new View.OnClickListener(){ @Override public void onClick(View v){
            com.ka.ksn.KsnTiku.reset();
            tikuStatRef.setText("卡密池: "+com.ka.ksn.KsnTiku.poolStatus(cfg.tikuKeys));
            Toast.makeText(KsnSettingsActivity.this,"题库状态已复位 (熔断清掉, 卡密池回到第 1 张)",Toast.LENGTH_LONG).show();
        }});
        TextView tikuTip=new TextView(this); tikuTip.setTextColor(0xFF8A97A8); tikuTip.setTextSize(TypedValue.COMPLEX_UNIT_SP,11);
        tikuTip.setPadding(dp(15),dp(4),dp(15),dp(10));
        tikuTip.setText("优先级: 免费库 → 付费库收录答案 → (平台 AI 答案默认拒收, 实测会答错) → 大模型兜底。\n"
          + "APK 不预置任何卡密, 都填你自己的; 只存本机。答案对不上选项时宁可不选, 也不瞎选。");
        tcard.addView(tikuTip, lp(-1,-2,0));

        addSection("自动答题");
        LinearLayout acard=addCard();
        addSwitch(acard,"考试","autoExam");
        addSwitch(acard,"作业","autoWork");
        addSwitch(acard,"随堂练习","autoQuiz");
        addSwitch(acard,"自动交卷","autoSubmit");
        // 自动翻页默认关。开着的坏处很具体：
        //   · 一屏多题的卷子会跳过还没答的题
        //   · 翻页后页面重排，排队中的点击会落到新页面的选项上，把下一题点乱
        addSwitch(acard,"自动翻到下一题 (默认关, 建议保持关闭)","autoNext");
        addSwitch(acard,"串联作业 (一套交完自动回列表开下一套未做的)","chainWork");
        addSwitch(acard,"识别元素自动答题","elementAutoAnswer");
        addSwitch(acard,"答案浮层 (卷面右下角显示答案; 默认关)","answerOverlay");
        addSwitch(acard,"AI 复查 (交卷前再验一遍)","aiRecheck");
        addSwitch(acard,"深度思考 (关=更快)","deepThink");
        addSwitch(acard,"连贯上下文 (开=连贯答; 关=每题独立不存上下文)","continuousCtx");
        addSwitch(acard,"后台自动作答并提交 (学习通退后台也继续答+交)","bgAutoSubmit");
        addSwitch(acard,"交卷完成后自动后退 (回学习通列表, 免卡死退不出)","autoBack");
        addSwitch(acard,"屏幕常亮挂机 (KSN 答题时不熄屏, 最可靠)","keepScreenOn");
        addSwitch(acard,"熄屏保活 (CPU 唤起锁, 尽力防杀; VIVO 需配合电池白名单)","bgKeepAwake");
        // 思考 档位 (reasoning): 内联 行, 拿 到 value view 好 实时 刷新 (探 到 档位 后 可 改)
        LinearLayout rr=new LinearLayout(this); rr.setOrientation(LinearLayout.HORIZONTAL); rr.setGravity(Gravity.CENTER_VERTICAL); rr.setPadding(dp(15),dp(14),dp(15),dp(14));
        TextView rt=new TextView(this); rt.setText("当前思考档位 (low/medium/high/max)"); rt.setTextColor(0xFF222222); rt.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        rr.addView(rt, new LinearLayout.LayoutParams(0,-2,1f));
        reasoningView=new TextView(this); reasoningView.setTextColor(0xFF555555); reasoningView.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        reasoningView.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE); reasoningView.setMaxLines(1);
        reasoningView.setText(reasoningVal());
        LinearLayout.LayoutParams rvp=new LinearLayout.LayoutParams(0,-2,1f); rvp.leftMargin=dp(10); rr.addView(reasoningView, rvp);
        rr.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View x){ openTextDlg("当前思考档位 (可手输 low/medium/high/max)","reasoning",reasoningView); } });
        rr.setFocusable(false); rr.setFocusableInTouchMode(false);
        acard.addView(rr, lp(-1,-2,0));
        acard.addView(divider());
        addText(acard,"可用思考档位 (逗号分, 可自己加 low/medium/high/max)","reasoningLevels");
        addSpeedSpin(acard);

        // ---------- 考试脱控 (默认全关) ----------
        // 这一组改的是「卷面表现」和「上报行为」，都属于用户明确想要才该生效的功能，
        // 所以默认全关；要用哪项就单独打开哪项，互不牵连。
        addSection("考试脱控 (默认全关 · 按需打开)");
        LinearLayout ecard=addCard();
        TextView examTip=new TextView(this); examTip.setTextColor(0xFF8A97A8); examTip.setTextSize(TypedValue.COMPLEX_UNIT_SP,11);
        examTip.setPadding(dp(15),dp(8),dp(15),dp(6));
        examTip.setText("以下各项默认关闭。只影响考试页的表现与上报，不影响答题本身。"
          + "\n关闭时脚本完全不动那些元素/接口，不会留下多余痕迹。");
        ecard.addView(examTip, lp(-1,-2,0));
        addSwitch(ecard,"去掉自己的水印 (姓名+学号)","examNoWatermark");
        addSwitch(ecard,"切屏脱敏 (钉死 focus/visibility, 不报切屏)","focusPin");
        addSwitch(ecard,"拦监考轮询与上报 (CLIENT_* 指令 / ChaoxingMonitor)","examBlockMonitor");
        addSwitch(ecard,"隐藏异常提示弹窗 (异常脚本/检测异常/切屏)","examHidePopup");
        // 原生层脱控（B 组 smali 补丁）单独一项：它拦的是截屏/切屏取证/人脸抓拍/
        // 键盘锁这些**原生上报**，与上面页内 JS 的三项互不相干。
        addSwitch(ecard,"原生层脱控 (截屏/切屏取证/人脸抓拍/键盘锁)","examGuard");

        addSection("签到 (随地签)");
        LinearLayout scard=addCard();
        addSwitch(scard,"自动签到 (进签到页/课程后台补签)","autoSign");
        addSwitch(scard,"定位签到走 KSN 锁定坐标 (关=真实定位, 不注入)","signUseLockLoc");
        addSwitch(scard,"绕过定位校验 (异地也能签)","signMock");
        addSwitch(scard,"签到码自动 (后台获取/捕获 + 自动填写)","signCodeAuto");
        addSwitch(scard,"自动补签 (过期/缺签时后台自动点补签)","signAutoMakeup");
        addSwitch(scard,"二维码签到 (刷新生成 enc; 需教室大屏码)","qrSign");
        addSwitch(scard,"拍照签到 (超星云盘上传; 部分需真机)","photoSign");
        addSwitch(scard,"签退 (自动签退活动)","signOut");
        addText(scard,"签到位置 (锁定坐标)","signLoc");
        signCodeRow=new TextView(this); signCodeRow.setTextColor(0xFF444444); signCodeRow.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        signCodeRow.setText("签到码 (自动获取/缓存): "+com.ka.ksn.KsnSign.signCodeLine(this));
        signCodeRow.setPadding(dp(15),dp(10),dp(15),dp(10)); signCodeRow.setBackgroundColor(0x00000000);
        final TextView srow=signCodeRow;
        signCodeRow.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
            new AlertDialog.Builder(KsnSettingsActivity.this).setTitle("签到码 (自动获取/缓存)")
              .setMessage(com.ka.ksn.KsnSign.signCodeLine(KsnSettingsActivity.this))
              .setPositiveButton("复制", new android.content.DialogInterface.OnClickListener(){ @Override public void onClick(android.content.DialogInterface d, int w){
                String c=com.ka.ksn.KsnSign.loadSignCode(KsnSettingsActivity.this);
                if(c.length()>0){ try{ android.content.ClipData cd=android.content.ClipData.newPlainText("ksn",c);
                  android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE); cm.setPrimaryClip(cd);
                  Toast.makeText(KsnSettingsActivity.this,"签到码已复制 "+c,Toast.LENGTH_LONG).show(); }catch(Throwable t){} }
              }}).setNegativeButton("关闭",null).show();
        }});
        scard.addView(srow, lp(-1,-2,0));
        addButton(scard,"重取签到码 (从签到任务列表获取)", new View.OnClickListener(){ @Override public void onClick(View v){
            new Thread(new Runnable(){ @Override public void run(){
                try{
                    final String c=com.ka.ksn.KsnSign.fetchSignCodeFromList(KsnSettingsActivity.this);
                    runOnUiThread(new Runnable(){ @Override public void run(){
                        try{
                            signCodeRow.setText("签到码 (自动获取/缓存): "+com.ka.ksn.KsnSign.signCodeLine(KsnSettingsActivity.this));
                            Toast.makeText(KsnSettingsActivity.this, c.length()>0?("已获取签到码 "+c+" · 签到页会自动填"):"列表里没扫到签到码 · 打开课程签到后台可自动捕获",Toast.LENGTH_LONG).show();
                        }catch(Throwable t){ android.util.Log.w("KSN","签到码回主线程失败: "+t); }
                    }});
                }catch(Throwable t){
                    android.util.Log.w("KSN","重取签到码后台线程异常: "+t);
                    final String msg=String.valueOf(t);
                    runOnUiThread(new Runnable(){ @Override public void run(){
                        try{ Toast.makeText(KsnSettingsActivity.this,"重取签到码失败: "+msg,Toast.LENGTH_LONG).show(); }
                        catch(Throwable x){}
                    }});
                }
            }}).start();
        }});
        addSwitch(scard,"人脸签到 (上传人脸)","faceSign");
        addSwitch(scard,"手势签到 (记住图案自动画)","signGesture");
        addButton(scard,"画手势 (九点画一遍, 以后自动代画)", new View.OnClickListener(){ @Override public void onClick(View v){ openGestureLearn(); } });
        faceCount=new TextView(this); faceCount.setTextColor(0xFF444444); faceCount.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        faceCount.setText("已存人脸照: "+com.ka.ksn.KsnFace.count(this));
        faceCount.setPadding(dp(15),dp(10),dp(15),dp(10)); faceCount.setBackgroundColor(0x00000000);
        scard.addView(faceCount, lp(-1,-2,0));
        addButton(scard,"地图选坐标 (点地图锁定)", new View.OnClickListener(){ @Override public void onClick(View v){ openLoc(); } });
        addButton(scard,"拍/选人脸照 · 自动存进应用", new View.OnClickListener(){ @Override public void onClick(View v){ pickFace(); } });
        addButton(scard,"选哪张人脸照当签到候选 (多候选)", new View.OnClickListener(){ @Override public void onClick(View v){ pickFaceDefault(); } });
        addButton(scard,"立即签到", new View.OnClickListener(){ @Override public void onClick(View v){ doSignAll(); } });
        addButton(scard,"校验签到码", new View.OnClickListener(){ @Override public void onClick(View v){ doCheckCode(); } });

        // 自 动 重 登 (被 顶 号 后 自 动 填 账 号/密 码 点 登 录)
        addSection("自动重登 (被顶后自动回来)");
        LinearLayout relcard=addCard();
        addSwitch(relcard,"被踢后自动重新登录","autoRelogin");
        addText(relcard,"登录账号 (手机/学号)","loginAccount");
        addText(relcard,"登录密码","loginPassword");
        addSwitch(relcard,"同时保留当前登录/配置不清 (更新也不清)","keepSession");

        // 后 台 保 护 (超 强 后 台 自 动 化: 电 池 不 优 化 + 自 启 / 后 台 活 动)
        addSection("后台保护 (电池/自启)");
        LinearLayout bgcard=addCard();
        addButton(bgcard,"后台增强 (忽略电池优化 + 打开电池/自启设置)", new View.OnClickListener(){ @Override public void onClick(View v){ enhanceBackground(); } });

        // ---------- 日志与诊断 (排障: 状态行 + 开关 + 导出诊断包) ----------
        addSection("日志与诊断");
        LinearLayout lcard=addCard();
        logStatusRow=new TextView(this); logStatusRow.setTextColor(0xFF444444); logStatusRow.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        logStatusRow.setPadding(dp(15),dp(10),dp(15),dp(4));
        refreshLogRow();
        lcard.addView(logStatusRow, lp(-1,-2,0));
        TextView logTip=new TextView(this); logTip.setTextColor(0xFF8A97A8); logTip.setTextSize(TypedValue.COMPLEX_UNIT_SP,11);
        logTip.setPadding(dp(15),0,dp(15),dp(8));
        logTip.setText("日志只存本机应用私有目录, 卡密/密码/签到码/题干在落盘前就已脱敏。"
          + "出问题时点「导出诊断包」——一步直达分享, 不用填任何东西。");
        lcard.addView(logTip, lp(-1,-2,0));
        addSwitch(lcard,"启用日志","logEnabled");
        addSwitch(lcard,"详细日志（D 级，复现问题时开）","logDebug");
        addSwitch(lcard,"记录原始页面 dump（含题干，仅自己排障）","logRawDump");
        // 主入口：一键导出（点=直接打包+分享）。长按才进可选的补充说明，
        // 因为「一键」才是默认需求，写描述是少数人想做的加分项。
        TextView exportBtn=addButtonView(lcard,"导出诊断包（一步直达分享）",
            new View.OnClickListener(){ @Override public void onClick(View v){ startExportFlow(); } });
        if(exportBtn!=null){
            exportBtn.setOnLongClickListener(new View.OnLongClickListener(){
                @Override public boolean onLongClick(View v){
                    Toast.makeText(KsnSettingsActivity.this,
                        "长按 = 先写一段问题描述（可选）", Toast.LENGTH_SHORT).show();
                    startExportFlowWithDesc();
                    return true;
                }
            });
        }
        addButton(lcard,"查看最近日志（20 行）", new View.OnClickListener(){ @Override public void onClick(View v){
            openRecentLogs();
        }});
        addButton(lcard,"打开日志目录", new View.OnClickListener(){ @Override public void onClick(View v){
            openLogDir();
        }});
        addButton(lcard,"清空日志", new View.OnClickListener(){ @Override public void onClick(View v){
            confirmClearLogs();
        }});
        // 2s 轮询状态行 (8s 后才首次刷新: 别和首屏渲染抢主线程), onPause 停
        logPoll=new android.os.Handler(android.os.Looper.getMainLooper());
        logPollR=new Runnable(){ @Override public void run(){
            refreshLogRow();
            if(logPoll!=null) logPoll.postDelayed(this,2000);
        }};
        if(logPoll!=null) logPoll.postDelayed(logPollR,8000);

        // 保存
        TextView save=new TextView(this); save.setText("保存配置"); save.setTextColor(Color.WHITE);
        save.setTextSize(TypedValue.COMPLEX_UNIT_SP,16); save.setTypeface(Typeface.DEFAULT_BOLD); save.setGravity(Gravity.CENTER);
        save.setBackgroundColor(0xFF1F4E8A); save.setPadding(0,dp(15),0,dp(15));
        LinearLayout.LayoutParams sp=lp(-1,-2,0); sp.topMargin=dp(8);
        save.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ saveCfg(); } });
        save.setFocusable(false); save.setFocusableInTouchMode(false);
        list.addView(save, sp);

        setContentView(root);
        // 边 缘 到 边 缘: 按 系 统 底 inset 给 根 加 底 内 边 距 (导 航 条 透 明 后 按 钮 不 被 挡), 浅 蓝 直 通 屏 底
        root.setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener(){
            @Override public android.view.WindowInsets onApplyWindowInsets(View v, android.view.WindowInsets in){
                int nav=in.getSystemWindowInsetBottom();
                int top=in.getSystemWindowInsetTop();
                v.setPadding(v.getPaddingLeft(), top, v.getPaddingRight(), nav);
                return in;
            }
        });
        bindAll();
        // 初 始 焦 点 钉 在 ScrollView 本 身 + 挡 住 子 控 件(Spinner/EditText/SeekBar/Switch)
        // 在 窗 口 attach 时 抢 焦 点 → 不 然 系 统 会 把 滚 动 滚 到 聚 焦 子 控 件 上, 焦 点 再 回 来 就 回 滚, 表 现 成
        // "停 在 一 个 界 面 后 自 己 上 下 滑". 手 动 点 某 一 行 时 那 一 行 才 获 焦 点(需 要 的 行 为), 不 点 就 不 滚.
        root.setDescendantFocusability(LinearLayout.FOCUS_BEFORE_DESCENDANTS);
        sv.setFocusable(true);
        sv.setFocusableInTouchMode(true);
        sv.requestFocus();
        // 布 局 稳 定 后 再 钉 一 次, 防 首 帧 子 控 件 已 抢 走 焦 点
        sv.post(new Runnable(){ @Override public void run(){
            sv.requestFocus();
            for(int i=0;i<sv.getChildCount();i++){ View c=sv.getChildAt(i); if(c instanceof ViewGroup){
                ((ViewGroup)c).setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS); } }
        }});
    }

    // ===== 浅 色 系 统 条 (状 态/导 航) → 不 留 底 部 黑 条 =====
    // 手 势 导 航 条 默 认 黑, 单 设 浅 色 常 被 系 统 涂 回 黑. 用 边 缘 到 边 缘: 导 航 条 透 明 + 浅 蓝 内 容 画 到 它 底 下,
    // 再 按 系 统 底 inset 给 根 容 器 加 底 部 内 边 距 (按 钮 不 被 挡), 浅 蓝 直 通 屏 底, 黑 条 消 失.
    private void applyLightSystemBars(){
        try{
            getWindow().setStatusBarColor(0xFFEAF3FA);
            getWindow().setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            int vis=android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                   |android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                   |android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if(android.os.Build.VERSION.SDK_INT>=29){
                vis|=android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                getWindow().getAttributes().layoutInDisplayCutoutMode=android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            }
            getWindow().getDecorView().setSystemUiVisibility(vis);
            if(android.os.Build.VERSION.SDK_INT>=30){
                getWindow().setDecorFitsSystemWindows(false);
                getWindow().setNavigationBarContrastEnforced(false);
            }
        }catch(Throwable t){}
    }
    @Override public void onWindowFocusChanged(boolean hasFocus){
        super.onWindowFocusChanged(hasFocus);
        if(hasFocus){ applyLightSystemBars(); }
    }

    // ===== 卡片 / 行 构建 =====
    private void addHero(){
        LinearLayout h=new LinearLayout(this); h.setOrientation(LinearLayout.VERTICAL);
        h.setPadding(dp(18),dp(16),dp(18),dp(16));
        View glass=com.ka.ksn.KsnAttach.glassCard(this, dp(20), true);
        View top;
        if(glass!=null){ ((android.view.ViewGroup)glass).addView(h, new android.widget.FrameLayout.LayoutParams(-1, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)); top=glass; }
        else{ top=h; }
        LinearLayout.LayoutParams hp=lp(-1,-2,0); hp.topMargin=dp(6); hp.bottomMargin=dp(10);
        list.addView(top, hp);
        TextView k=new TextView(this); k.setText("KSN · 智能答题引擎"); k.setTextColor(0xFF0E1F38);
        k.setTextSize(TypedValue.COMPLEX_UNIT_SP,18); k.setTypeface(Typeface.DEFAULT_BOLD);
        h.addView(k);
        TextView sub=new TextView(this); sub.setText("模型 "+cfg.model+"  ·  "+(cfg.vision?"支持视觉":"纯文本"));
        sub.setTextColor(0xFF3A557E); sub.setTextSize(TypedValue.COMPLEX_UNIT_SP,12); sub.setPadding(0,dp(4),0,0);
        h.addView(sub);
        heroStatus=new TextView(this); heroStatus.setText("连接未测 · 点下方「测试模型连接」");
        heroStatus.setTextColor(0xFF5A7396); heroStatus.setTextSize(TypedValue.COMPLEX_UNIT_SP,12); heroStatus.setPadding(0,dp(6),0,0);
        h.addView(heroStatus);
        // 两 个 快 捷 测 试 chip (浅 玻 璃 药 丸, 深 色 字)
        LinearLayout chips=new LinearLayout(this); chips.setOrientation(LinearLayout.HORIZONTAL); chips.setPadding(0,dp(10),0,0);
        h.addView(chips);
        TextView c1=chip("⚡ 测连接");
        c1.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ runProbe("连接", new ProbeTask(){ @Override public String run(){ return KsnAgnes.testConnection(KsnSettingsActivity.this); } }); } });
        chips.addView(c1, lp(-2,-2,0));
        TextView c2=chip("👁 测视觉");
        LinearLayout.LayoutParams c2p=lp(-2,-2,0); c2p.leftMargin=dp(6);
        c2.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ runProbe("视觉", new ProbeTask(){ @Override public String run(){ return KsnAgnes.testVision(KsnSettingsActivity.this, visionTestB64()); } }); } });
        chips.addView(c2, c2p);
        TextView c3=chip("▶ 测弹窗");
        LinearLayout.LayoutParams c3p=lp(-2,-2,0); c3p.leftMargin=dp(6);
        c3.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ com.ka.ksn.KsnUpdater.showTest(KsnSettingsActivity.this); } });
        chips.addView(c3, c3p);
        TextView c4=chip("⟳ 检测更新");
        LinearLayout.LayoutParams c4p=lp(-2,-2,0); c4p.leftMargin=dp(6);
        c4.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){ com.ka.ksn.KsnUpdater.checkReport(KsnSettingsActivity.this); Toast.makeText(KsnSettingsActivity.this,"检测中 · 拉我的 GitHub release (国内镜像/直连), 结果稍后弹出",Toast.LENGTH_SHORT).show(); } });
        chips.addView(c4, c4p);
    }
    private TextView chip(String t){
        TextView c=new TextView(this); c.setText(t); c.setTextColor(0xFF0E1F38);
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP,11); c.setTypeface(Typeface.DEFAULT_BOLD);
        c.setPadding(dp(9),dp(6),dp(9),dp(6));
        android.graphics.drawable.GradientDrawable bg=new android.graphics.drawable.GradientDrawable();
        bg.setColor(0x66FFFFFF); bg.setStroke(dp(1),0x55FFFFFF); bg.setCornerRadius(dp(20)); c.setBackground(bg);
        return c;
    }
    private void addSection(String t){
        TextView s=new TextView(this); s.setText(t); s.setTextColor(0xFF1F4E8A);
        s.setTextSize(TypedValue.COMPLEX_UNIT_SP,13); s.setPadding(dp(6),dp(10),dp(4),dp(5));
        s.setTypeface(Typeface.DEFAULT_BOLD);
        list.addView(s, lp(-1,-2,0));
    }
    private LinearLayout addCard(){
        LinearLayout c=new LinearLayout(this); c.setOrientation(LinearLayout.VERTICAL);
        View glass=com.ka.ksn.KsnAttach.glassCard(this, dp(16), false);
        if(glass!=null){
            ((android.view.ViewGroup)glass).addView(c, new android.widget.FrameLayout.LayoutParams(-1, android.view.ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        View top=(glass!=null)?glass:c;
        LinearLayout.LayoutParams cp=lp(-1,-2,0); cp.topMargin=dp(6); cp.bottomMargin=dp(10);
        list.addView(top, cp);
        return c;
    }
    private void setRadius(View v, int r){
        try{ android.graphics.drawable.GradientDrawable gd=new android.graphics.drawable.GradientDrawable(); gd.setColor(0xFFFFFFFF); gd.setCornerRadius(r); v.setBackground(gd); }catch(Throwable t){}
    }
    private void addText(LinearLayout card, String label, final String key){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(15),dp(14),dp(15),dp(14));
        TextView t=new TextView(this); t.setText(label); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        t.setMaxLines(2);
        row.addView(t, new LinearLayout.LayoutParams(0,-2,1f));
        final TextView v=new TextView(this); v.setTextColor(0xFF555555); v.setTextSize(TypedValue.COMPLEX_UNIT_SP,14);
        v.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE); v.setMaxLines(1);
        v.setText(valueViewFor(key));
        LinearLayout.LayoutParams vp=new LinearLayout.LayoutParams(0,-2,1f); vp.leftMargin=dp(10);
        row.addView(v, vp);
        row.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View x){ openTextDlg(label, key, v); } });
        row.setFocusable(false); row.setFocusableInTouchMode(false);
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
    }
    /** 多行文本行 (卡密池这类要填好几行/逗号分隔的): 点开一个多行输入框. */
    private void addPara(LinearLayout card, String label, final String key){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(15),dp(12),dp(15),dp(12));
        TextView t=new TextView(this); t.setText(label); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        t.setMaxLines(3);
        row.addView(t, lp(-1,-2,0));
        final TextView v=new TextView(this); v.setTextColor(0xFF555555); v.setTextSize(TypedValue.COMPLEX_UNIT_SP,12);
        v.setMaxLines(2); v.setEllipsize(android.text.TextUtils.TruncateAt.END);
        v.setText(paraSummary(key));
        LinearLayout.LayoutParams vp=lp(-1,-2,0); vp.topMargin=dp(4);
        row.addView(v, vp);
        row.setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View x){ openParaDlg(label, key, v); } });
        row.setFocusable(false); row.setFocusableInTouchMode(false);
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
    }
    /** 多行值的摘要: 卡密打码, 只显示张数 */
    private String paraSummary(String key){
        if("tikuKeys".equals(key)){
            int n=com.ka.ksn.KsnTiku.keyPool(textVal(key)).size();
            return n==0?"(未填 · 留空则只走免费库/模型)":("已填 "+n+" 张: "+com.ka.ksn.KsnTiku.poolStatus(textVal(key)));
        }
        String s=textVal(key);
        return s.length()==0?"(未填)":s;
    }
    private void openParaDlg(String label, final String key, final TextView valueView){
        EditText e=new EditText(this);
        e.setText(textVal(key)); e.setMinLines(4); e.setGravity(Gravity.TOP|Gravity.START);
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT|android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        new AlertDialog.Builder(this).setTitle(label).setView(e)
          .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener(){
            @Override public void onClick(android.content.DialogInterface d, int w){
                setText(key, e.getText().toString().trim());
                valueView.setText(paraSummary(key));
                saveCfgSilent();
            }}).setNegativeButton("取消",null).show();
    }
    private void addModeSpin(LinearLayout card){        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(15),dp(10),dp(15),dp(10));
        TextView t=new TextView(this); t.setText("接入模式"); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        row.addView(t, new LinearLayout.LayoutParams(0,-2,1f));
        final String[] labels={"Chat Completions (OpenAI 标准)","AI Responses"};
        final String[] vals={"chat","responses"};
        final Spinner sp=new Spinner(this); sp.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, labels));
        LinearLayout.LayoutParams spLp=new LinearLayout.LayoutParams(0,dp(44),1f); spLp.leftMargin=dp(10);
        row.addView(sp, spLp);
        sp.setSelection((cfg.mode!=null&&cfg.mode.equals("responses"))?1:0);
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id){
                setText("mode", vals[pos]); saveCfgSilent(); }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p){}
        });
        row.setFocusable(false); row.setFocusableInTouchMode(false);
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
    }
    private void addSwitch(LinearLayout card, String label, final String key){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(15),dp(12),dp(15),dp(12));
        TextView t=new TextView(this); t.setText(label); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        row.addView(t, new LinearLayout.LayoutParams(0,-2,1f));
        final Switch sw=new Switch(this); sw.setFocusable(false); sw.setFocusableInTouchMode(false);
        sw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener(){
            @Override public void onCheckedChanged(android.widget.CompoundButton b, boolean c){ setBool(key, c); } });
        row.addView(sw, lp(-2,-2,0));
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
        sw.setChecked(boolVal(key));
    }
    private void addSpin(LinearLayout card, String label, final String key, final String[] items, int def, final String optKey){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(15),dp(10),dp(15),dp(10));
        TextView t=new TextView(this); t.setText(label); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        row.addView(t, new LinearLayout.LayoutParams(0,-2,1f));
        final Spinner sp=new Spinner(this); sp.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items));
        LinearLayout.LayoutParams spLp=new LinearLayout.LayoutParams(0,dp(44),1f); spLp.leftMargin=dp(10);
        row.addView(sp, spLp);
        sp.setSelection(selIdx(items, optKey, def));
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id){
                setVisionOpt(pos);
                try{ JSONObject o=new JSONObject(KsnConfig.load(KsnSettingsActivity.this)); o.put("visionOpt",""+pos); KsnConfig.save(KsnSettingsActivity.this,o.toString()); }catch(Throwable t){}
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p){}
        });
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
    }
    // 答 题 速 度 档: slow≈5s/题(防 感 知 慢 答) | normal≈2s/题 | fast≈1s/题(最 小 间 隔+DOM 轮 询)
    private void addSpeedSpin(LinearLayout card){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL); row.setPadding(dp(15),dp(10),dp(15),dp(10));
        TextView t=new TextView(this); t.setText("答题速度"); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        row.addView(t, new LinearLayout.LayoutParams(0,-2,1f));
        final String[] OPTS={"慢 (≈5 秒/题) · 防感知","中 (≈2 秒/题)","快 (≈1 秒/题) · 最快"};
        final String[] VALS={"slow","normal","fast"};
        final Spinner sp=new Spinner(this); sp.setAdapter(new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, OPTS));
        LinearLayout.LayoutParams spLp=new LinearLayout.LayoutParams(0,dp(44),1f); spLp.leftMargin=dp(10);
        row.addView(sp, spLp);
        int sel=1; String cur=(cfg!=null&&cfg.answerSpeed!=null)?cfg.answerSpeed:"normal";
        for(int i=0;i<VALS.length;i++) if(VALS[i].equals(cur)) sel=i;
        sp.setSelection(sel);
        sp.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener(){
            @Override public void onItemSelected(android.widget.AdapterView<?> p, View v, int pos, long id){
                cfg.answerSpeed=VALS[pos]; saveCfgSilent();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> p){}
        });
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
    }
    private int selIdx(String[] items, String key, int def){
        try{ String o=KsnConfig.load(this); JSONObject j=new JSONObject(o);
          String s=j.optString("visionOpt", "0"); return s.equals("1")?1:0; }catch(Throwable t){ return def; }
    }
    private SeekBar addSeek(LinearLayout card, String label, final String key, int min, int max, float step, String unit){
        LinearLayout row=new LinearLayout(this); row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(16),dp(10),dp(16),dp(14));
        LinearLayout top=new LinearLayout(this); top.setOrientation(LinearLayout.HORIZONTAL); top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t=new TextView(this); t.setText(label); t.setTextColor(0xFF222222); t.setTextSize(TypedValue.COMPLEX_UNIT_SP,15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(t, new LinearLayout.LayoutParams(0,-2,1f));
        final TextView val=new TextView(this); val.setTextColor(Color.WHITE); val.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
        val.setTypeface(Typeface.DEFAULT_BOLD); val.setPadding(dp(9),dp(3),dp(9),dp(3));
        android.graphics.drawable.GradientDrawable pill=new android.graphics.drawable.GradientDrawable();
        pill.setColor(0xFF1F4E8A); pill.setCornerRadius(dp(20)); val.setBackground(pill);
        top.addView(val, lp(-2,-2,0));
        row.addView(top, lp(-1,-2,0));
        SeekBar sb=new SeekBar(this); sb.setMax((int)((max-min)/step));
        sb.setFocusable(false); sb.setFocusableInTouchMode(false);
        int cur=curSeek(key, min, step);
        sb.setProgress(Math.max(0,(int)((cur-min)/step)));
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            @Override public void onProgressChanged(SeekBar b, int p, boolean u){
                int valR=(int)(min + p*step);
                setSeek(key, valR);
                if(key.equals("temperature")) val.setText(String.format(java.util.Locale.US,"%.1f", valR/10f));
                else if(key.equals("contextWindow")) val.setText((valR/1024)+"K");
                else val.setText(String.valueOf(valR)+ (unit.length()>0?" "+unit:""));
            }
            @Override public void onStartTrackingTouch(SeekBar b){}
            @Override public void onStopTrackingTouch(SeekBar b){}
        });
        row.addView(sb, lp(-1,-2,0));
        card.addView(row, lp(-1,-2,0));
        card.addView(divider());
        int iv=curSeek(key, min, step);
        val.setText(key.equals("temperature")?String.format(java.util.Locale.US,"%.1f",iv/10f):(key.equals("contextWindow")?(iv/1024)+"K":String.valueOf(iv)));
        return sb;
    }
    private int curSeek(String key, int min, float step){
        switch(key){ case "contextWindow":return cfg.contextWindow; case "maxTokens":return cfg.maxTokens;
          case "temperature":return (int)(cfg.temperature*10); case "maxBatch":return cfg.maxBatch; default:return 0; }
    }
    private void setSeek(String key, int v){
        switch(key){ case "contextWindow":cfg.contextWindow=v;break; case "maxTokens":cfg.maxTokens=v;break;
          case "temperature":cfg.temperature=v/10f;break; case "maxBatch":cfg.maxBatch=v;break; }
    }
    private View divider(){ View d=new View(this); d.setBackgroundColor(0xFFF0F1F3); LinearLayout.LayoutParams p=lp(-1,1,0); p.leftMargin=dp(15); d.setLayoutParams(p); return d; }
    private void addButton(LinearLayout card, String label, final View.OnClickListener l){
        addButtonView(card, label, l);
    }

    /** 同 addButton，但把按钮返回出去 —— 需要额外挂长按/自定义手势时用。 */
    private TextView addButtonView(LinearLayout card, String label, final View.OnClickListener l){
        try{
            TextView b=new TextView(this); b.setText("· "+label); b.setTextColor(0xFF1F4E8A);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP,14); b.setTypeface(Typeface.DEFAULT_BOLD);
            b.setPadding(dp(15),dp(12),dp(15),dp(12)); b.setOnClickListener(l);
            card.addView(b, lp(-1,-2,0));
            return b;
        }catch(Throwable t){ return null; }
    }

    private void bindAll(){
        setText("endpoint", cfg.api); setText("apiKey", cfg.key); setText("model", cfg.model);
        // 视觉 模型 下拉 选择
        try{
            String o=KsnConfig.load(this); JSONObject j=new JSONObject(o); String vo=j.optString("visionOpt","0");
            // 选 中 的 项 由 Spinner 自 选; 这 里 只 记 到 cfg (via setVisionOpt)
        }catch(Throwable t){}
    }
    private void setVisionOpt(int idx){
        cfg.visionModel = (idx==1)? cfg.visionModel : "";   // 0=跟 文本 一 致 → 空 (= 走 文本 模型)
    }
    private void openLoc(){ try{ startActivity(new android.content.Intent(this, com.ka.ksn.KsnLocPicker.class)); }catch(Throwable t){ Toast.makeText(this,"打开选点失败 "+t,Toast.LENGTH_LONG).show(); } }

    // 手 势 学 习: 九 宫 格 按 顺 序 点 (像 锁 屏 图 案, 例 如 Z: ①→③→⑦→⑨) → 记 下 点 序 列 → 存 ksn_user.json.gesture
    //  之 后 学 习通 手 势 签 到 页 出 现 图 案 区, KSN 4 秒 内 自 动 按 记 住 的 顺 序 代 画 完 提 交 (app.js ksnReplayGesture)
    private void openGestureLearn(){
        try{
            final int size=Math.round(dp(280));
            final int[] seq=new int[9]; final int[] nseq=new int[1];
            final boolean[] hit=new boolean[9];
            final android.graphics.Paint dotP=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            dotP.setColor(0xFF334455); dotP.setStyle(android.graphics.Paint.Style.STROKE); dotP.setStrokeWidth(dp(3));
            final android.graphics.Paint dotSelP=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            dotSelP.setColor(0xFF1F4E8A); dotSelP.setStyle(android.graphics.Paint.Style.FILL);
            final android.graphics.Paint lineP=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            lineP.setColor(0xFF1F4E8A); lineP.setStyle(android.graphics.Paint.Style.STROKE); lineP.setStrokeWidth(dp(4));
            final android.graphics.Paint numP=new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            numP.setColor(0xFFFFFFFF); numP.setTextSize(dp(11)); numP.setTextAlign(android.graphics.Paint.Align.CENTER);
            View pad=new View(this){
                @Override protected void onDraw(Canvas cv){
                    super.onDraw(cv);
                    int w=getWidth(), h=getHeight();
                    int padIn=dp(30); int step=(Math.min(w,h)-2*padIn)/2;
                    int ox=(w-step*2)/2, oy=(h-step*2)/2;
                    float R=dp(20);
                    for(int i=0;i<9;i++){
                        int cx=ox+(i%3)*step, cy=oy+(i/3)*step;
                        if(hit[i]){ cv.drawCircle(cx,cy,R,dotSelP);
                            String ord=""; for(int k=0;k<nseq[0];k++) if(seq[k]==i){ ord=""+(k+1); break; }
                            cv.drawText(ord, cx, cy+dp(4), numP);
                        } else { cv.drawCircle(cx,cy,R*0.55f,dotP); }
                    }
                    for(int k=1;k<nseq[0];k++){
                        int a=seq[k-1], b=seq[k];
                        cv.drawLine(ox+(a%3)*step, oy+(a/3)*step, ox+(b%3)*step, oy+(b/3)*step, lineP);
                    }
                }
                @Override public boolean onTouchEvent(android.view.MotionEvent ev){
                    if(ev.getAction()!=android.view.MotionEvent.ACTION_DOWN) return true;
                    int w=getWidth(), h=getHeight();
                    int padIn=dp(30); int step=(Math.min(w,h)-2*padIn)/2;
                    int ox=(w-step*2)/2, oy=(h-step*2)/2;
                    int c=(int)Math.round((ev.getX()-ox)/step), r=(int)Math.round((ev.getY()-oy)/step);
                    if(c<0||c>2||r<0||r>2) return true;
                    int idx=r*3+c;
                    if(!hit[idx] && nseq[0]<seq.length){ seq[nseq[0]++]=idx; hit[idx]=true; invalidate(); }
                    return true;
                }
            };
            LinearLayout wrap=new LinearLayout(this); wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setPadding(dp(16),dp(10),dp(16),dp(4));
            TextView tip=new TextView(this);
            tip.setText("按顺序点九宫格 (可用点可跳点, 跳过就别点): 例 Z = ①③⑦⑨ · 点错了点「清空」");
            tip.setTextColor(0xFF5A7396); tip.setTextSize(TypedValue.COMPLEX_UNIT_SP,13);
            wrap.addView(tip, lp(-1,-2,0));
            wrap.addView(pad, lp(-1,size,0));
            AlertDialog.Builder bld=new AlertDialog.Builder(this).setTitle("手势学习 (点一遍就记住)")
              .setView(wrap)
              .setNegativeButton("清空", null)
              .setPositiveButton("保存并启用", null);
            AlertDialog dlg=bld.create();
            dlg.show();
            // 按 钮 必 须 show 后 再 绑 (setView 弹 窗 按 钮 默 认 文 字/可 点)
            dlg.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
                for(int i=0;i<9;i++) hit[i]=false; nseq[0]=0; pad.invalidate();
            }});
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(new View.OnClickListener(){ @Override public void onClick(View v){
                try{
                    if(nseq[0]<2){ Toast.makeText(KsnSettingsActivity.this,"先点出至少 2 个点 (例如 ①→③→⑦→⑨)",Toast.LENGTH_LONG).show(); return; }
                    // 点 序 列 → 归 一 化 点 云 (点 位 在 100/500/900, 段 间 插 值 12 点/段, 与 签 到 页 回 放 同 格 式 {t,p})
                    JSONArray pa=new JSONArray();
                    double[] gx={100,500,900};
                    for(int k=0;k<nseq[0];k++){
                        double x0=gx[seq[k]%3], y0=gx[seq[k]/3];
                        if(k==0){ JSONArray p=new JSONArray(); p.put((int)x0); p.put((int)y0); pa.put(p); }
                        double x1=(k>0)?gx[seq[k-1]%3]:x0, y1=(k>0)?gx[seq[k-1]/3]:y0;
                        int SEG=12;
                        for(int s=1;s<=SEG;s++){
                            JSONArray p=new JSONArray();
                            p.put(Math.round(x1+(x0-x1)*s/SEG));
                            p.put(Math.round(y1+(y0-y1)*s/SEG));
                            pa.put(p);
                        }
                    }
                    JSONObject gj=new JSONObject();
                    gj.put("t", 600);
                    gj.put("p", pa);
                    JSONObject o=new JSONObject(KsnConfig.load(KsnSettingsActivity.this));
                    o.put("gesture", gj.toString()); o.put("signGesture", true);
                    KsnConfig.save(KsnSettingsActivity.this, o.toString());
                    dlg.dismiss();
                    StringBuilder sb=new StringBuilder("顺序 ");
                    for(int k=0;k<nseq[0];k++) sb.append(seq[k]+1).append("→");
                    Toast.makeText(KsnSettingsActivity.this,"手势已记住 "+sb+" · 每次手势签到自动代画完提交",Toast.LENGTH_LONG).show();
                }catch(Throwable t2){ Toast.makeText(KsnSettingsActivity.this,"学习失败 "+t2,Toast.LENGTH_LONG).show(); }
            }});
        }catch(Throwable t){ Toast.makeText(this,"打开九宫格失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    // 后 台 增 强 (超 强 后 台 自 动 化): 忽 略 电 池 优 化 + 打 开 应 用 详 情 指 导 自 启/后 台 活 动.
    //  KSN 常 驻 监 测 服 务 + 后 台 自 动 作 答 并 提 交 依 赖 进 程 不 被 系 统 杀.
    private void enhanceBackground(){
        try{
            android.content.Context app=getApplicationContext();
            boolean askedBattery=false;
            if(android.os.Build.VERSION.SDK_INT>=23){
                android.os.PowerManager pm=(android.os.PowerManager)getSystemService(android.content.Context.POWER_SERVICE);
                if(!pm.isIgnoringBatteryOptimizations(app.getPackageName())){
                    try{
                        android.content.Intent i=new android.content.Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                        i.setData(android.net.Uri.parse("package:"+app.getPackageName()));
                        startActivity(i); askedBattery=true;
                    }catch(Throwable t){}
                }
            }
            // 打 开 应 用 详 情 (自 启/后 台 活 动 在 这 里)
            try{
                android.content.Intent d=new android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                d.setData(android.net.Uri.parse("package:"+app.getPackageName()));
                d.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(d);
            }catch(Throwable t){}
            String tip="在弹窗里勾「不限制/忽略电池优化」 · 应用详情里开自启动 + 后台活动";
            if(!askedBattery) tip="电池优化已放行 · 应用详情里再开自启动 + 后台活动";
            Toast.makeText(this,tip,Toast.LENGTH_LONG).show();
        }catch(Throwable t){ Toast.makeText(this,"后台增强失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    private void pickFace(){
        new AlertDialog.Builder(this).setTitle("人脸照来源").setItems(new String[]{"拍照","从相册选"}, new android.content.DialogInterface.OnClickListener(){
            @Override public void onClick(android.content.DialogInterface d, int w){ if(w==0) takePhoto(); else pickGallery(); }
        }).show();
    }
    private void pickGallery(){
        try{
            android.content.Intent i=new android.content.Intent(android.content.Intent.ACTION_GET_CONTENT); i.setType("image/*");
            i=android.content.Intent.createChooser(i,"选一张人脸照");
            startActivityForResult(i, REQ_FACE);
        }catch(Throwable t){ Toast.makeText(this,"选图失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    private void takePhoto(){
        try{
            camFile=new java.io.File(getCacheDir(),"ksn_face_cam.jpg");
            if(camFile.exists()) camFile.delete();
            android.content.Intent i=new android.content.Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE);
            i.putExtra(android.provider.MediaStore.EXTRA_OUTPUT, camUri(camFile));
            startActivityForResult(i, REQ_CAM);
        }catch(Throwable t){ Toast.makeText(this,"打开相机失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    /** FileProvider authority：正常是 <包名>.appFileProvider。共存版包名会变（如 .ksn），
     *  所以按当前包名推导，不写死，两种包名都对。 */
    static String fileProviderAuthority(android.content.Context c){
        try{ if(c!=null && c.getPackageName()!=null) return c.getPackageName()+".appFileProvider"; }catch(Throwable t){}
        return "com.chaoxing.mobile.appFileProvider";
    }
    /** 复用 学习通 自带 的 FileProvider (paths 含 root-path), 反射 调 androidx FileProvider. */
    private android.net.Uri camUri(java.io.File f){
        try{
            Class<?> c=Class.forName("androidx.core.content.FileProvider");
            java.lang.reflect.Method m=c.getMethod("getUriForFile", android.content.Context.class, String.class, java.io.File.class);
            return (android.net.Uri) m.invoke(null, this, fileProviderAuthority(this), f);
        }catch(Throwable t){ return android.net.Uri.fromFile(f); }
    }
    @Override protected void onActivityResult(int r,int c,android.content.Intent d){
        super.onActivityResult(r,c,d);
        if(r==REQ_FACE && c==RESULT_OK && d!=null && d.getData()!=null){
            try{ byte[] buf=readUri(d.getData()); int n=KsnFace.add(this, android.util.Base64.encodeToString(buf, android.util.Base64.NO_WRAP));
              if(faceCount!=null) faceCount.setText("已存人脸照: "+n+" (签到自动用最新一张)");
              Toast.makeText(this,"人脸照已自动存进应用 · 共 "+n+" 张 · 重启也在",Toast.LENGTH_LONG).show();
            }catch(Throwable t){ Toast.makeText(this,"读图失败 "+t,Toast.LENGTH_LONG).show(); }
        }
        else if(r==REQ_CAM && c==RESULT_OK && camFile!=null && camFile.exists()){
            try{ byte[] buf=readFile(camFile); int n=KsnFace.add(this, android.util.Base64.encodeToString(buf, android.util.Base64.NO_WRAP));
              if(faceCount!=null) faceCount.setText("已存人脸照: "+n+" (签到自动用最新一张)");
              camFile.delete();
              Toast.makeText(this,"拍照已存进应用 · 共 "+n+" 张 · 重启也在",Toast.LENGTH_LONG).show();
            }catch(Throwable t){ Toast.makeText(this,"读照片失败 "+t,Toast.LENGTH_LONG).show(); }
        }
    }
    private byte[] readFile(java.io.File f) throws java.io.IOException{
        java.io.InputStream is=new java.io.FileInputStream(f); java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream();
        byte[] ch=new byte[8192]; int r; while((r=is.read(ch))>0) bo.write(ch,0,r); is.close(); return bo.toByteArray();
    }
    private byte[] readUri(android.net.Uri u) throws java.io.IOException{
        java.io.InputStream is=getContentResolver().openInputStream(u); java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream();
        byte[] ch=new byte[8192]; int r; while((r=is.read(ch))>0) bo.write(ch,0,r); is.close(); return bo.toByteArray();
    }
    private void doSignAll(){
        try{ String raw=KsnConfig.load(this); JSONObject o=(raw!=null&&raw.length()>2)?new JSONObject(raw):new JSONObject();
          o.put("signNow",1); KsnConfig.save(this,o.toString());
        // 保存后必须重置脱控开关缓存：否则「拨开关→此刻有考试页读了缓存→再点保存」
        // 这条时序下，examGuardOn() 会在进程内一直返回旧值，直到重启或再拨一次开关。
        try{ com.ka.ksn.KsnConfig.resetGuardCache(); }catch(Throwable t2){}
          Toast.makeText(this,"立即签到已触发 · 学习通前台会自动补签到",Toast.LENGTH_LONG).show();
        }catch(Throwable t){ Toast.makeText(this,"触发失败: "+t,Toast.LENGTH_LONG).show(); }
    }
    private void doCheckCode(){
        final EditText in=new EditText(this); in.setHint("签到码 / sign code");
        new AlertDialog.Builder(this).setTitle("校验签到码").setView(in)
          .setPositiveButton("校验", new android.content.DialogInterface.OnClickListener(){
            @Override public void onClick(android.content.DialogInterface d, int w){
                final String code=in.getText().toString().trim();
                new Thread(new Runnable(){ @Override public void run(){
                    try{
                        final String r=KsnSign.checkSignCode(KsnSettingsActivity.this, code);
                        runOnUiThread(new Runnable(){ @Override public void run(){
                            try{ Toast.makeText(KsnSettingsActivity.this,"签到码: "+r,Toast.LENGTH_LONG).show(); }
                            catch(Throwable t){ android.util.Log.w("KSN","校验签到码回主线程失败: "+t); }
                        }});
                    }catch(Throwable t){
                        android.util.Log.w("KSN","校验签到码后台线程异常: "+t);
                        final String msg=String.valueOf(t);
                        runOnUiThread(new Runnable(){ @Override public void run(){
                            try{ Toast.makeText(KsnSettingsActivity.this,"校验签到码失败: "+msg,Toast.LENGTH_LONG).show(); }
                            catch(Throwable x){}
                        }});
                    }
                }}).start();
            }}).show();
    }

    // ---- 模型 工具: 连接/模型列表/思考档位/视觉 测试 (后台 线程 跑, 结果 回 主 线程) ----
    private interface ProbeTask { String run(); }
    private void runProbe(final String label, final ProbeTask task){ runProbe(label, task, false, false); }
    private void runProbe(final String label, final ProbeTask task, final boolean modelList, final boolean thinking){
        Toast.makeText(this,"正在 "+label+"…",Toast.LENGTH_SHORT).show();
        new Thread(new Runnable(){ @Override public void run(){
            // task.run() 是裸调用: 任何网络/解析异常都会直接终结这个线程并拖走整个进程,
            // 所以这里必须兜住 —— 后台线程抛异常在 Android 上是 uncaught, 会崩应用。
            String res;
            try{
                res = task.run();
            }catch(Throwable t){
                android.util.Log.w("KSN","探测 "+label+" 异常: "+t);
                res = "ERR:"+label+" 失败 "+t;
            }
            final String r2=res;
            runOnUiThread(new Runnable(){ @Override public void run(){
                try{ onProbe(label,r2,modelList,thinking); }
                catch(Throwable t){ android.util.Log.w("KSN","探测结果回主线程失败: "+t); }
            }});
        }}).start();
    }
    private void onProbe(String label, String res, boolean modelList, boolean thinking){
        if(modelList){ handleModels(res); return; }
        if(thinking){ handleThinking(res); return; }
        Toast.makeText(this,(res==null?"":res),Toast.LENGTH_LONG).show();
        if(heroStatus!=null){
            boolean ok=res!=null&&res.startsWith("OK");
            if(label.equals("连接")) heroStatus.setText(ok?"连接 ✓ 通 · "+res.substring(res.indexOf("HTTP")>=0?res.indexOf("HTTP"):0):"连接 ✗ "+res);
            else if(label.equals("视觉")) heroStatus.setText(ok?"视觉 ✓ 可用 · "+res:"视觉 ✗ "+res);
        }
    }
    /** 模型 列表 → 点 一 个 填入 文本 模型 (也可 自 填 视觉 模型). */
    private void handleModels(String res){
        if(res==null||res.startsWith("FAIL")||res.trim().length()==0){ Toast.makeText(this,"获取模型列表失败: "+(res==null?"无响应":res),Toast.LENGTH_LONG).show(); return; }
        final String[] ids=res.split("\\n|\\r");
        String[] shown=new String[ids.length]; for(int i=0;i<ids.length;i++) shown[i]=ids[i].trim();
        new AlertDialog.Builder(this).setTitle("可选模型 ("+ids.length+") · 点一个填入文本模型").setItems(shown, new android.content.DialogInterface.OnClickListener(){
            @Override public void onClick(android.content.DialogInterface d, int w){
                String id=shown[w]; setText("model", id); saveCfgSilent();
                Toast.makeText(KsnSettingsActivity.this,"已填入文本模型: "+id+" · 保存后生效 · 视觉模型可在下拉/自填里改",Toast.LENGTH_LONG).show();
            }}).show();
    }
    /** 思考 档位 探 到 的 可 用 档位 → 选 一 个: none=关 深度 思考, 其 他=开 深度 思考 + 该 档位. */
    private void handleThinking(String res){
        if(res==null||res.startsWith("FAIL")){ Toast.makeText(this,"探测思考档位失败: "+(res==null?"无响应":res)+" · 可手动在「可用思考档位」里加 none/low/medium/high/max",Toast.LENGTH_LONG).show(); return; }
        String body=res.startsWith("OK:")?res.substring(3).trim():res.trim();
        final String[] arr=body.split(",");
        // 写 进 可 用 档位 列 表 (供 用 户 再 加)
        cfg.reasoningLevels=body; saveCfgSilent();
        String[] opts=new String[arr.length];
        for(int i=0;i<arr.length;i++){ String lv=arr[i].trim(); opts[i]=lv.equals("none")?"关 (none · 最快)":lv; }
        new AlertDialog.Builder(this).setTitle("该模型可用的思考档位 · 选一个当前用").setItems(opts, new android.content.DialogInterface.OnClickListener(){
            @Override public void onClick(android.content.DialogInterface d, int w){
                String lv=arr[w].trim();
                if(lv.equals("none")){ cfg.reasoning="none"; cfg.deepThink=false; }
                else{ cfg.reasoning=lv; cfg.deepThink=true; }
                refreshReasoning(); saveCfgSilent();
                Toast.makeText(KsnSettingsActivity.this,"当前思考档位已设: "+lv+(lv.equals("none")?"":" · 深度思考开"),Toast.LENGTH_LONG).show();
            }}).show();
    }
    private String reasoningVal(){ String r=cfg.reasoning==null?"none":cfg.reasoning; return (r.length()==0?"none":r)+(cfg.deepThink?"":" · 深度思考关"); }
    private void refreshReasoning(){ if(reasoningView!=null) reasoningView.setText(cfg.reasoning==null?"none":cfg.reasoning); }
    /** 多 候选 人脸 照 → 选 哪 张 当 签到 默 认 (KsnFace 签到 时 用 它). */
    private void pickFaceDefault(){
        try{
            java.util.ArrayList<java.io.File> all=KsnFace.list(this);
            if(all.isEmpty()){ Toast.makeText(this,"还没有人脸照 · 先点上面「拍/选人脸照」存进来",Toast.LENGTH_LONG).show(); return; }
            final int cur=KsnFace.getDefaultIndex(this);
            String[] opts=new String[all.size()+1];
            opts[0]="自动 · 用最新一张";
            for(int i=0;i<all.size();i++) opts[i+1]="第 "+(i+1)+" 张 · "+all.get(i).getName().replace("face_","").replace(".jpg","")+(i==cur?" (当前)":(i==all.size()-1?" (最新)":""));
            new AlertDialog.Builder(this).setTitle("选哪张当签到人脸候选").setItems(opts, new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){
                    int idx=(w==0?-1:w-1); KsnFace.setDefaultIndex(KsnSettingsActivity.this, idx);
                    if(faceCount!=null) faceCount.setText("签到人脸候选: "+(idx<0?"自动(最新)":"第 "+(idx+1)+" 张")+" · 共 "+all.size()+" 张");
                    saveCfgSilent();
                    Toast.makeText(KsnSettingsActivity.this,"已设: "+(idx<0?"自动用最新":"签到用第 "+(idx+1)+" 张人脸照"),Toast.LENGTH_LONG).show();
                }}).show();
        }catch(Throwable t){ Toast.makeText(this,"列人脸失败 "+t,Toast.LENGTH_LONG).show(); }
    }

    /** 视觉 测试 图: 有 人脸 照 用 它; 没 则 用 内 置 彩 色 方 块 (assets/ksn_vision_test.png). */
    private String visionTestB64(){
        String f=KsnFace.getDefaultB64(this);
        if(f!=null&&f.length()>0) return f;
        try{ java.io.InputStream is=getAssets().open("ksn_vision_test.png"); java.io.ByteArrayOutputStream bo=new java.io.ByteArrayOutputStream();
              byte[] ch=new byte[8192]; int r; while((r=is.read(ch))>0) bo.write(ch,0,r); is.close();
              return android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP); }
        catch(Throwable t){ return ""; }
    }
    private void openTextDlg(String label, final String key, final TextView valueView){
        EditText e=new EditText(this); e.setText(textVal(key));
        new AlertDialog.Builder(this).setTitle(label).setView(e)
          .setPositiveButton("确定", new android.content.DialogInterface.OnClickListener(){
            @Override public void onClick(android.content.DialogInterface d, int w){
                String nv=e.getText().toString().trim();
                setText(key, nv.length()>0?nv:defaultOf(key));
                valueView.setText(valueViewFor(key));
                saveCfgSilent();
            }}).show();
    }

    // ---- Cfg 字段 读写 ----
    private String textVal(String k){ switch(k){
        case "endpoint":return cfg.api; case "apiKey":return cfg.key; case "model":return cfg.model;
        case "visionModel":return cfg.visionModel; case "reasoning":return cfg.reasoning==null?"none":cfg.reasoning;
        case "loginAccount":return cfg.loginAccount; case "loginPassword":return cfg.loginPassword;
        case "contextWindow":return String.valueOf(cfg.contextWindow);
        case "maxTokens":return String.valueOf(cfg.maxTokens);
        case "temperature":return String.valueOf(cfg.temperature);
        case "reasoningLevels":return cfg.reasoningLevels==null?"none,low,medium,high,max":cfg.reasoningLevels;
        case "mode":return cfg.mode==null?"chat":cfg.mode;
        case "signLoc":return KsnSign.loadLocation(this);
        case "tikuFreeKey":return cfg.tikuFreeKey==null?"":cfg.tikuFreeKey;
        case "tikuKeys":return cfg.tikuKeys==null?"":cfg.tikuKeys;
        case "tikuEndpoint":return cfg.tikuEndpoint==null?"":cfg.tikuEndpoint;
        case "tikuTimeout":return String.valueOf(cfg.tikuTimeout);
        default:return ""; } }
    private void setText(String k, String v){ switch(k){
        case "endpoint":cfg.api=v;break; case "apiKey":cfg.key=v;break; case "model":cfg.model=v;break;
        case "visionModel":cfg.visionModel=v;break;
        case "reasoning":cfg.reasoning=v; break;
        case "contextWindow":cfg.contextWindow=parseInt(v,cfg.contextWindow);break;
        case "maxTokens":cfg.maxTokens=parseInt(v,cfg.maxTokens);break;
        case "temperature":cfg.temperature=parseFloat(v,cfg.temperature);break;
        case "reasoningLevels":cfg.reasoningLevels=v.trim();break;
        case "loginAccount":cfg.loginAccount=v;break; case "loginPassword":cfg.loginPassword=v;break;
        case "mode":cfg.mode=v;break;
        case "tikuFreeKey":cfg.tikuFreeKey=v;break;
        case "tikuKeys":cfg.tikuKeys=v;break;
        case "tikuEndpoint":cfg.tikuEndpoint=v.length()>0?v:"search.tikuhai.com";break;
        case "tikuTimeout":cfg.tikuTimeout=parseInt(v,cfg.tikuTimeout);break;
        case "signLoc":{ String[] p=v.split(","); if(p.length>=2){ try{ KsnSign.saveLocation(this,Double.parseDouble(p[0].trim()),Double.parseDouble(p[1].trim()),p.length>2?p[2].trim():""); }catch(Throwable t){} } } break; } }
    private String defaultOf(String k){ switch(k){
        case "endpoint":return cfg.api; case "apiKey":return cfg.key; case "model":return cfg.model;
        case "visionModel":return ""; case "reasoning":return "none";
        case "temperature":return String.valueOf(cfg.temperature);
        case "reasoningLevels":return "none,low,medium,high,max"; default:return ""; } }
    private String valueViewFor(String k){ String c=textVal(k); return c.length()>0?c:"(默认)"; }
    private boolean boolVal(String k){ switch(k){
        case "vision":return cfg.vision; case "deepThink":return cfg.deepThink; case "elementAutoAnswer":return cfg.elementAutoAnswer; case "answerOverlay":return cfg.answerOverlay; case "examNoWatermark":return cfg.examNoWatermark; case "examBlockMonitor":return cfg.examBlockMonitor; case "examHidePopup":return cfg.examHidePopup; case "examGuard":return cfg.examGuard;
        case "autoExam":return cfg.autoExam; case "autoWork":return cfg.autoWork; case "autoQuiz":return cfg.autoQuiz;
        case "autoSubmit":return cfg.autoSubmit; case "chainWork":return cfg.chainWork; case "autoNext":return cfg.autoNext; case "focusPin":return cfg.focusPin;
        case "autoSign":return cfg.autoSign; case "faceSign":return cfg.faceSign; case "signMock":return cfg.signMock;
        case "signUseLockLoc":return cfg.signUseLockLoc; case "signCodeAuto":return cfg.signCodeAuto; case "signAutoMakeup":return cfg.signAutoMakeup;
        case "signGesture":return cfg.signGesture; case "aiRecheck":return cfg.aiRecheck; case "continuousCtx":return "continuous".equals(cfg.contextMode); case "autoRelogin":return cfg.autoRelogin; case "keepSession":return cfg.keepSession; case "bgAutoSubmit":return cfg.bgAutoSubmit; case "autoBack":return cfg.autoBack; case "keepScreenOn":return cfg.keepScreenOn; case "bgKeepAwake":return cfg.bgKeepAwake;
        case "qrSign":return cfg.qrSign; case "photoSign":return cfg.photoSign; case "signOut":return cfg.signOut;
        case "tikuFirst":return cfg.tikuFirst; case "tikuFree":return cfg.tikuFree;
        case "logEnabled":return cfg.logEnabled; case "logDebug":return cfg.logDebug; case "logRawDump":return cfg.logRawDump;
        default:return false; } }
    private void setBool(String k, boolean v){ switch(k){
        case "vision":cfg.vision=v;break; case "deepThink":cfg.deepThink=v;break; case "elementAutoAnswer":cfg.elementAutoAnswer=v;break; case "answerOverlay":cfg.answerOverlay=v;break; case "examNoWatermark":cfg.examNoWatermark=v;break; case "examBlockMonitor":cfg.examBlockMonitor=v;break; case "examHidePopup":cfg.examHidePopup=v;break; case "examGuard":cfg.examGuard=v; com.ka.ksn.KsnConfig.resetGuardCache(); break;
        case "autoExam":cfg.autoExam=v;break; case "autoWork":cfg.autoWork=v;break; case "autoQuiz":cfg.autoQuiz=v;break;
        case "autoSubmit":cfg.autoSubmit=v;break; case "chainWork":cfg.chainWork=v;break; case "autoNext":cfg.autoNext=v;break; case "focusPin":cfg.focusPin=v;break;
        case "autoSign":cfg.autoSign=v;break; case "faceSign":cfg.faceSign=v;break; case "signMock":cfg.signMock=v;break;
        case "signUseLockLoc":cfg.signUseLockLoc=v;break; case "signCodeAuto":cfg.signCodeAuto=v;break; case "signAutoMakeup":cfg.signAutoMakeup=v;break;
        case "signGesture":cfg.signGesture=v;break; case "aiRecheck":cfg.aiRecheck=v;break;
        case "continuousCtx":cfg.contextMode=v?"continuous":"independent";break;
        case "autoRelogin":cfg.autoRelogin=v;break; case "keepSession":cfg.keepSession=v;break; case "bgAutoSubmit":cfg.bgAutoSubmit=v;break; case "autoBack":cfg.autoBack=v;break; case "keepScreenOn":cfg.keepScreenOn=v;break; case "bgKeepAwake":cfg.bgKeepAwake=v;break;
        case "qrSign":cfg.qrSign=v;break; case "photoSign":cfg.photoSign=v;break; case "signOut":cfg.signOut=v;break;
        case "tikuFirst":cfg.tikuFirst=v;break; case "tikuFree":cfg.tikuFree=v;break;
        case "logEnabled":cfg.logEnabled=v;break; case "logDebug":cfg.logDebug=v;break; case "logRawDump":cfg.logRawDump=v;break; }
        // 日志开关立即生效, 不用等「保存配置」重启: 用户开着面板复现问题时, 往往不会再去点保存
        try{
            if("logEnabled".equals(k)) com.ka.ksn.KsnLog.setEnabled(v);
            else if("logDebug".equals(k)) com.ka.ksn.KsnLog.setDebug(v);
            if("logEnabled".equals(k)||"logDebug".equals(k)||"logRawDump".equals(k)) saveCfgSilent();
        }catch(Throwable t){ android.util.Log.w("KSN","应用日志开关失败: "+t); } }

    private void saveCfg(){
        try{
            JSONObject o=new JSONObject();
            o.put("endpoint", trim(cfg.api)); o.put("apiKey", trim(cfg.key)); o.put("model", trim(cfg.model));
            o.put("visionModel", trim(cfg.visionModel)); o.put("vision", cfg.vision); o.put("deepThink", cfg.deepThink);
            o.put("elementAutoAnswer", cfg.elementAutoAnswer); o.put("focusPin", cfg.focusPin); o.put("answerOverlay", cfg.answerOverlay); o.put("examNoWatermark", cfg.examNoWatermark); o.put("examBlockMonitor", cfg.examBlockMonitor); o.put("examHidePopup", cfg.examHidePopup); o.put("examGuard", cfg.examGuard);
            o.put("contextWindow", cfg.contextWindow); o.put("maxTokens", cfg.maxTokens); o.put("maxBatch", cfg.maxBatch);
            o.put("temperature", cfg.temperature);
            o.put("reasoning", cfg.reasoning==null?"none":cfg.reasoning);
            o.put("reasoningLevels", cfg.reasoningLevels==null?"none,low,medium,high,max":cfg.reasoningLevels);
            o.put("mode", cfg.mode==null?"chat":cfg.mode);
            JSONObject a=new JSONObject();
            a.put("exam",cfg.autoExam); a.put("work",cfg.autoWork); a.put("quiz",cfg.autoQuiz); a.put("submit",cfg.autoSubmit); a.put("chain",cfg.chainWork); a.put("next",cfg.autoNext);
            o.put("auto", a);
            o.put("autoSign", cfg.autoSign); o.put("faceSign", cfg.faceSign); o.put("signMock", cfg.signMock);
            o.put("signUseLockLoc", cfg.signUseLockLoc); o.put("signCodeAuto", cfg.signCodeAuto); o.put("signAutoMakeup", cfg.signAutoMakeup);
            o.put("signGesture", cfg.signGesture); o.put("aiRecheck", cfg.aiRecheck); o.put("contextMode", cfg.contextMode==null?"independent":cfg.contextMode);
            o.put("answerSpeed", cfg.answerSpeed==null?"normal":cfg.answerSpeed);
            o.put("loginAccount", cfg.loginAccount==null?"":cfg.loginAccount); o.put("loginPassword", cfg.loginPassword==null?"":cfg.loginPassword);
            o.put("autoRelogin", cfg.autoRelogin); o.put("keepSession", cfg.keepSession); o.put("bgAutoSubmit", cfg.bgAutoSubmit); o.put("keepScreenOn", cfg.keepScreenOn); o.put("bgKeepAwake", cfg.bgKeepAwake); o.put("autoBack", cfg.autoBack);
            o.put("qrSign", cfg.qrSign); o.put("photoSign", cfg.photoSign); o.put("signOut", cfg.signOut);
            putTiku(o);
            o.put("logEnabled", cfg.logEnabled); o.put("logDebug", cfg.logDebug); o.put("logRawDump", cfg.logRawDump);
            // 保留 已 有 的 签到 位置/锁 定
            String raw=KsnConfig.load(this); if(raw!=null&&raw.length()>2){ JSONObject old=new JSONObject(raw);
                if(old.has("signLocation")) o.put("signLocation", old.get("signLocation"));
                if(old.has("signLocked")) o.put("signLocked", old.get("signLocked"));
                if(old.has("gesture")) o.put("gesture", old.get("gesture"));
                // 保 留 KSN 引 导/检 更/仓 库 标 记 (别 被 设 置 保 存 清 掉)
                for(String k : new String[]{"ksn_onboarded","ksnLastUpdateTag","ksnRepo","ksnContactQq"}){ if(old.has(k)) o.put(k, old.get(k)); } }
            boolean ok=KsnConfig.save(this, o.toString());
        // 保存后必须重置脱控开关缓存：否则「拨开关→此刻有考试页读了缓存→再点保存」
        // 这条时序下，examGuardOn() 会在进程内一直返回旧值，直到重启或再拨一次开关。
        try{ com.ka.ksn.KsnConfig.resetGuardCache(); }catch(Throwable t2){}
            Toast.makeText(this, ok?"KSN 配置已保存 · 重启也生效":"保存失败", Toast.LENGTH_LONG).show();
            if(ok) finish();
        }catch(Throwable t){ Toast.makeText(this,"保存失败: "+t.getMessage(),Toast.LENGTH_LONG).show(); }
    }
    private void saveCfgSilent(){ try{
        JSONObject o=new JSONObject();
        o.put("endpoint", trim(cfg.api)); o.put("apiKey", trim(cfg.key)); o.put("model", trim(cfg.model));
        o.put("visionModel", trim(cfg.visionModel)); o.put("vision", cfg.vision); o.put("deepThink", cfg.deepThink);
        o.put("elementAutoAnswer", cfg.elementAutoAnswer); o.put("focusPin", cfg.focusPin); o.put("answerOverlay", cfg.answerOverlay); o.put("examNoWatermark", cfg.examNoWatermark); o.put("examBlockMonitor", cfg.examBlockMonitor); o.put("examHidePopup", cfg.examHidePopup); o.put("examGuard", cfg.examGuard);
        o.put("contextWindow", cfg.contextWindow); o.put("maxTokens", cfg.maxTokens); o.put("maxBatch", cfg.maxBatch);
        o.put("temperature", cfg.temperature); o.put("reasoning", cfg.reasoning==null?"none":cfg.reasoning);
        o.put("reasoningLevels", cfg.reasoningLevels==null?"none,low,medium,high,max":cfg.reasoningLevels);
        o.put("mode", cfg.mode==null?"chat":cfg.mode);
        JSONObject a=new JSONObject(); a.put("exam",cfg.autoExam); a.put("work",cfg.autoWork); a.put("quiz",cfg.autoQuiz); a.put("submit",cfg.autoSubmit); a.put("chain",cfg.chainWork); a.put("next",cfg.autoNext);
        o.put("auto", a); o.put("autoSign",cfg.autoSign); o.put("faceSign",cfg.faceSign); o.put("signMock",cfg.signMock);
        o.put("signUseLockLoc",cfg.signUseLockLoc); o.put("signCodeAuto",cfg.signCodeAuto); o.put("signAutoMakeup",cfg.signAutoMakeup);
        o.put("signGesture",cfg.signGesture); o.put("aiRecheck",cfg.aiRecheck); o.put("contextMode",cfg.contextMode==null?"independent":cfg.contextMode);
        o.put("answerSpeed",cfg.answerSpeed==null?"normal":cfg.answerSpeed);
        o.put("loginAccount",cfg.loginAccount==null?"":cfg.loginAccount); o.put("loginPassword",cfg.loginPassword==null?"":cfg.loginPassword);
        o.put("autoRelogin",cfg.autoRelogin); o.put("keepSession",cfg.keepSession);
        putTiku(o);
        o.put("logEnabled", cfg.logEnabled); o.put("logDebug", cfg.logDebug); o.put("logRawDump", cfg.logRawDump);
        // ★ 这几个字段 saveCfg() 有、saveCfgSilent() 原来**漏写**，
        //   而 KsnAgnes.load() 会读它们 → 用户拨一下「答案速度」滑杆（触发 silent 保存）
        //   就把这几个开关静默重置回默认值，看起来像「开关自己关了」。
        //   教训：凡是 cfg 里有的布尔开关，两条保存路径都必须写，否则就是隐形丢失。
        o.put("bgAutoSubmit", cfg.bgAutoSubmit);
        o.put("bgKeepAwake", cfg.bgKeepAwake);
        o.put("keepScreenOn", cfg.keepScreenOn);
        o.put("autoBack", cfg.autoBack);
        o.put("qrSign", cfg.qrSign);
        o.put("photoSign", cfg.photoSign);
        o.put("signOut", cfg.signOut);
        // 新增的四项考试脱控/浮层开关：同样两条路径都要写
        o.put("answerOverlay", cfg.answerOverlay);
        o.put("examNoWatermark", cfg.examNoWatermark);
        o.put("examBlockMonitor", cfg.examBlockMonitor);
        o.put("examHidePopup", cfg.examHidePopup);
        o.put("examGuard", cfg.examGuard);
        String raw=KsnConfig.load(this); if(raw!=null&&raw.length()>2){ JSONObject old=new JSONObject(raw);
            if(old.has("signLocation")) o.put("signLocation", old.get("signLocation"));
            if(old.has("signLocked")) o.put("signLocked", old.get("signLocked"));
            if(old.has("gesture")) o.put("gesture", old.get("gesture"));
            for(String k : new String[]{"ksn_onboarded","ksnLastUpdateTag","ksnRepo","ksnContactQq"}){ if(old.has(k)) o.put(k, old.get(k)); } }
        KsnConfig.save(this, o.toString());
        // 保存后必须重置脱控开关缓存：否则「拨开关→此刻有考试页读了缓存→再点保存」
        // 这条时序下，examGuardOn() 会在进程内一直返回旧值，直到重启或再拨一次开关。
        try{ com.ka.ksn.KsnConfig.resetGuardCache(); }catch(Throwable t2){}
    }catch(Throwable t){} }
    /** 题库字段写进 ksn_user.json —— 字段名必须和 KsnAgnes.load() 读的一字不差. */
    private void putTiku(JSONObject o) throws Throwable {
        o.put("tikuFirst", cfg.tikuFirst);
        o.put("tikuFree", cfg.tikuFree);
        o.put("tikuFreeKey", trim(cfg.tikuFreeKey));
        // 卡密池: 多行/逗号混着填都行, 存之前统一成逗号分隔 (KsnAgnes 读的就是这一个字段)
        StringBuilder kb=new StringBuilder();
        java.util.List<String> ks=com.ka.ksn.KsnTiku.keyPool(cfg.tikuKeys);
        for(int i=0;i<ks.size();i++){ if(i>0) kb.append(','); kb.append(ks.get(i)); }
        o.put("tikuKeys", kb.toString());
        o.put("tikuEndpoint", trim(cfg.tikuEndpoint).length()>0?trim(cfg.tikuEndpoint):"search.tikuhai.com");
        o.put("tikuTimeout", cfg.tikuTimeout>0?cfg.tikuTimeout:20);
    }
    private String trim(String s){ return s==null?"":s.trim(); }    private int parseInt(String s, int d){ try{ return Integer.parseInt(s.trim()); }catch(Throwable t){ return d; } }
    private double parseFloat(String s, double d){ try{ return Double.parseDouble(s.trim()); }catch(Throwable t){ return d; } }
    private void refreshBridgeRow(){
      if(bridgeStatusRow==null) return;
      try{ bridgeStatusRow.setText("双桥状态: "+com.ka.ksn.KsnInject.bridgeStatus()); }
      catch(Throwable t){ bridgeStatusRow.setText("双桥状态: 读取失败"); }
    }

    // ---- 日志与诊断 ----
    private void refreshLogRow(){
      if(logStatusRow==null) return;
      try{
        String st=com.ka.ksn.KsnLog.stats();
        StringBuilder sb=new StringBuilder("日志状态: ");
        sb.append(st==null?"（读取失败）":st);
        if(!cfg.logEnabled) sb.append(" · 总开关关");
        if(cfg.logDebug) sb.append(" · D 级开");
        logStatusRow.setText(sb.toString());
      }catch(Throwable t){ logStatusRow.setText("日志状态: 读取失败"); }
    }
    /** 一键导出：点一下 → 后台打包 → 直接拉起分享。
     *
     *  设计取舍（改过一版）：
     *  原来强制用户依次回答三段（做了什么/原本期待/实际出现）才能导出，
     *  实测下来这是纯粹的摩擦 —— 报障的人急着说问题，却要先过三道弹窗，
     *  最后往往随手填「1 1 1」（真实诊断包里就是这么写的），信息量为零，
     *  反而把「一键导出」这件最该无脑的事变得要动脑。
     *
     *  现在：
     *    · 不再问任何问题，点按钮直接打包 + 拉起分享。
     *    · 想做问题描述的，走长按（见 logExportBtn 的 setOnLongClickListener）
     *      —— 描述是**可选加分项**，不是导出前提。
     *    · 打包完成后也不再弹「诊断包已生成，点发送」那道确认，
     *      直接 createChooser。用户想取消，分享面板里返回即可。
     */
    private void startExportFlow(){
        doExport("", "", "");
    }
    /** 长按「导出诊断包」时才走的三段问答：可选补充说明，不填也能导出。 */
    private void startExportFlowWithDesc(){
        try{
            final EditText e1=new EditText(this); e1.setHint("例如: 交卷后点下一题, 页面卡住不动");
            e1.setMinLines(2); e1.setGravity(Gravity.TOP|Gravity.START);
            final EditText e2=new EditText(this); e2.setHint("例如: 应该自动进入下一题并继续作答");
            e2.setMinLines(2); e2.setGravity(Gravity.TOP|Gravity.START);
            final EditText e3=new EditText(this); e3.setHint("例如: 提示「找不到答题控件」, 之后再也不动了");
            e3.setMinLines(2); e3.setGravity(Gravity.TOP|Gravity.START);
            new AlertDialog.Builder(this)
              .setTitle("补充说明（可选）· 1/3 你刚才做了什么")
              .setView(e1)
              .setPositiveButton("下一步", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){ askExport2(e2,e3,e1); }})
              .setNegativeButton("取消",null).show();
        }catch(Throwable t){ Toast.makeText(this,"打开导出流程失败: "+t,Toast.LENGTH_LONG).show(); }
    }
    private void askExport2(final EditText e2, final EditText e3, final EditText e1){
        try{
            new AlertDialog.Builder(this)
              .setTitle("补充说明（可选）· 2/3 原本期待")
              .setView(e2)
              .setPositiveButton("下一步", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){ askExport3(e3,e1,e2); }})
              .setNegativeButton("返回", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){ startExportFlowWithDesc(); }})
              .show();
        }catch(Throwable t){ Toast.makeText(this,"打开第 2 步失败: "+t,Toast.LENGTH_LONG).show(); }
    }
    private void askExport3(final EditText e3, final EditText e1, final EditText e2){
        try{
            new AlertDialog.Builder(this)
              .setTitle("补充说明（可选）· 3/3 实际出现")
              .setView(e3)
              .setPositiveButton("开始打包", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){
                    doExport(textOf(e1), textOf(e2), textOf(e3)); }})
              .setNegativeButton("返回", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){ askExport2(e2,e3,e1); }})
              .show();
        }catch(Throwable t){ Toast.makeText(this,"打开第 3 步失败: "+t,Toast.LENGTH_LONG).show(); }
    }
    private String textOf(EditText e){
        try{ return e==null?"":e.getText().toString().trim(); }catch(Throwable t){ return ""; }
    }
    private void doExport(final String what, final String expect, final String actual){
        Toast.makeText(this,"正在打包诊断包…",Toast.LENGTH_SHORT).show();
        new Thread(new Runnable(){ @Override public void run(){
            final String r;
            try{ r=com.ka.ksn.KsnLog.exportBundle(KsnSettingsActivity.this, what, expect, actual); }
            catch(Throwable t){ 
                final String m="ERR:"+t;
                runOnUiThread(new Runnable(){ @Override public void run(){
                    try{ Toast.makeText(KsnSettingsActivity.this,"导出失败 "+m,Toast.LENGTH_LONG).show(); }catch(Throwable x){}
                }});
                return;
            }
            runOnUiThread(new Runnable(){ @Override public void run(){
                try{
                    refreshLogRow();
                    if(r==null || r.startsWith("ERR:")){
                        new AlertDialog.Builder(KsnSettingsActivity.this).setTitle("导出失败")
                          .setMessage(r==null?"ERR:未知原因":r)
                          .setPositiveButton("关闭",null).show();
                        return;
                    }
                    // 打包成功就直接拉起分享 —— 不再插一道「诊断包已生成，点发送」的确认。
                    // 少一次点击：用户点「导出诊断包」的意图本来就是「我要发出去」，
                    // 中间那道框只是把同一个意图又问了一遍。想取消的人，在分享面板按返回即可。
                    doShare(r);
                }catch(Throwable t){ android.util.Log.w("KSN","导出结果展示失败: "+t); }
            }});
        }}).start();
    }
    private void doShare(final String zip){
        try{
            String r=com.ka.ksn.KsnLog.shareBundle(this, zip);
            if(r==null || r.startsWith("ERR:")){
                Toast.makeText(this,"分享失败 "+(r==null?"ERR:原因未知":r),Toast.LENGTH_LONG).show();
                return;
            }
            // 成功时不再弹 Toast：「已拉起分享」这句用户已经通过系统分享面板本身看到了，
            // 再叠一个 Toast 只会盖在面板上、多挡 1～2 秒。真正要留痕的是日志（下面那行）。
            com.ka.ksn.KsnLog.i("log","log.export.done","zip="+new java.io.File(zip).getName()+" "+r);
        }catch(Throwable t){ Toast.makeText(this,"分享失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    private void openRecentLogs(){
        try{
            String s=com.ka.ksn.KsnLog.recent(20);
            if(s==null || s.length()==0) s="（本进程还没有日志记录）";
            new AlertDialog.Builder(this).setTitle("最近 20 行日志")
              .setMessage(s)
              .setPositiveButton("复制", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){ copyToClip("ksn-log", com.ka.ksn.KsnLog.recent(20)); }})
              .setNegativeButton("关闭",null).show();
        }catch(Throwable t){ Toast.makeText(this,"读取日志失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    private void openLogDir(){
        try{
            java.io.File d=com.ka.ksn.KsnLog.logDir(this);
            String p=(d==null)?"(日志目录不可用)":d.getAbsolutePath();
            // 无 root 打不开系统文件管理器里的 /data/data, 所以只显示路径 + 复制, 不假装能「打开」
            copyToClip("ksn-log-dir", p);
            Toast.makeText(this,"日志目录:\n"+p+"\n（已复制到剪贴板; 无 root 打不开, 用「导出诊断包」取）",Toast.LENGTH_LONG).show();
        }catch(Throwable t){ Toast.makeText(this,"取日志目录失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    private void confirmClearLogs(){
        try{
            new AlertDialog.Builder(this).setTitle("清空日志")
              .setMessage("会删掉日志目录下的所有 *.log（保留存活标记）。清完之后之前的排障记录就没了，确定？")
              .setPositiveButton("清空", new android.content.DialogInterface.OnClickListener(){
                @Override public void onClick(android.content.DialogInterface d, int w){
                    try{
                        int n=com.ka.ksn.KsnLog.clearLogs(KsnSettingsActivity.this);
                        refreshLogRow();
                        Toast.makeText(KsnSettingsActivity.this,"已清空 "+n+" 个日志文件",Toast.LENGTH_LONG).show();
                    }catch(Throwable t){ Toast.makeText(KsnSettingsActivity.this,"清空失败 "+t,Toast.LENGTH_LONG).show(); }
                }})
              .setNegativeButton("取消",null).show();
        }catch(Throwable t){ Toast.makeText(this,"打开确认框失败 "+t,Toast.LENGTH_LONG).show(); }
    }
    private void copyToClip(String label, String text){
        try{
            android.content.ClipData cd=android.content.ClipData.newPlainText(label, text==null?"":text);
            android.content.ClipboardManager cm=(android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
            if(cm!=null) cm.setPrimaryClip(cd);
        }catch(Throwable t){ android.util.Log.w("KSN","复制到剪贴板失败: "+t); }
    }
    @Override protected void onPause(){
      super.onPause();
      if(bridgePoll!=null && bridgePollR!=null) bridgePoll.removeCallbacks(bridgePollR);
      if(logPoll!=null && logPollR!=null) logPoll.removeCallbacks(logPollR);
    }
    @Override protected void onResume(){
      super.onResume();
      if(bridgePoll!=null && bridgePollR!=null) bridgePoll.postDelayed(bridgePollR,1000);
      // 日志状态行回到前台立刻刷一次, 并恢复 2s 轮询
      refreshLogRow();
      if(logPoll!=null && logPollR!=null){
        logPoll.removeCallbacks(logPollR);
        logPoll.postDelayed(logPollR,2000);
      }
    }
    private int dp(int v){ return (int)(v*getResources().getDisplayMetrics().density); }
    private LinearLayout.LayoutParams lp(int w,int h,float weight){ LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(w,h); if(weight>0) p.weight=weight; return p; }
}
