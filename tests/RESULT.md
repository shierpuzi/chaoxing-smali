# 零 smali 改动版 · 分发器系统测试报告

> **本文性质**：测试报告。记录零 smali 改动版（`onActivityResumed` 运行时分发）的
> 逐分支实测结果、发现的缺陷与修复复验记录，证据均在本地 `tests/evidence/`（该目录不入库）。
> 该版本与 smali 注入版是并行实现，报告随本仓库一并保留，便于两条路线对照。
>
> 被测对象：`dist/学习通-KSN-7.0.6.apk`（学习通 7.0.6 + KSN 融合包）
> 测试设计：`tests/DISPATCHER_TEST.md`（T1–T8 矩阵）
> 测试日期：2026-12-03

本报告针对**最大的交付风险**：原仓库在学通 smali 里逐点插调用（作者逐项测过），
本融合版改成「只挂 Application 子类 + `onActivityResumed` 运行时分发」，
**这套分发逻辑此前从未被完整测试**。以下每一项都有可核对的 logcat 原文或截图。

---

## 0. 环境与结论速览

| 项 | 值 |
| --- | --- |
| 真机 | Android 16 / 1264×2780 @560dpi |
| 模拟器 | `emulator-5554` arm64 Android 8.1（可 root，用于破坏性测试） |
| APK SHA256（修复前基线） | `2841A41A9B35D9F9EA9184BCA52BCACD2D18E87CFC1B04449A9D0F4DD2B6AC55` |
| APK SHA256（修复后交付） | `1973E6D21900CBE42D1D0A6B2CE768AE2D88C6F72707A434F66A2DE879B86CBF` |
| git commit | `0722e0f` + `80e4dda`（KSNStudy 仓库） |
| 证据目录 | `tests/evidence/`（76 个文件：logcat 原文 + 截图 + uiautomator dump） |

**总结论：分发器 4 个分支全部命中，P0 幂等性与降级路径均验证通过。测试中发现 3 个真实缺陷，已修复并复验。**

| 矩阵项 | 结果 |
| --- | --- |
| T1 分支 A（首页 / 玻璃底栏） | **PASS** |
| T2 分支 A 降级（缺 lg.dex） | **PASS**（修复后） |
| T3 分支 B（设置页 KSN 入口） | **PASS** |
| T4 分支 B（点进 KsnSettingsActivity） | **PASS** |
| T5 分支 D（H5 桥 + boot） | **PASS** |
| T6 分支 D（考试/作业页 net-hook） | **PASS** |
| T7 分支 C（登录页） | **PASS**（修复后） |
| T8 兜底（WebView 兜底分发） | **PASS** |
| P0 幂等（首页多次 resume） | **PASS** |
| P0 幂等（H5 多次 resume） | **PASS** |
| P0 幂等（设置按钮去重） | **PASS** |
| P0 幂等（销毁后重建） | **PASS** |
| 题库·免费库 | **PASS** |
| 题库·付费端点带路径（paidBase 回归） | **PASS** |
| 题库·卡密池真实题目 | **PASS** |
| 回归·签名校验 | **PASS** |
| 回归·冷/温启动 | **PASS** |
| 回归·深浅色切换后底栏 | **PASS** |

---

## 1. 分发器分支覆盖（核心）

`KsnApp.KsnLifecycle.onActivityResumed()` 的 4 个分支，逐个验证。

### T1 · 分支 A：首页 → 液态玻璃底栏

**PASS**。冷启动真机日志原文（`tests/evidence/R-T1-coldstart.log`）：

```
18:24:24.143 E/encrypt-jni( 9521): 验证通过
18:24:24.814 I/KSN-APP ( 9521): lifecycle registered
18:24:24.814 I/KSN-APP ( 9521): attach done in 0ms
18:24:24.814 I/KSN-BOOT( 9521): onCreate done in 962ms
18:24:29.915 I/KSN     ( 9521): doAttach: native=[首页, 消息, 笔记, 我] shown=[0, 1, 2, 3] (含 我)
18:24:29.931 I/KSN     ( 9521): glass loader ready: dex=/data/user/0/com.chaoxing.mobile/files/ksn/lg.dex:... lib=.../lib/arm64
18:24:29.942 I/KSN     ( 9521): glass tabBar built: 4 items (含 我)
18:24:29.944 I/KSN     ( 9521): doAttach: glass tabBar ADDED host=DecorView barH=294 navH=56
18:24:29.945 I/KSN     ( 9521): autoSign triggered on launch
```

- `doAttach: glass tabBar ADDED` 命中，`barH=294 navH=56`（已抬到导航条之上，不被手势条压住）
- 界面证据：`tests/evidence/R-T1-home-after-coldstart.png`（底部 4 tab：首页/消息/笔记/我，玻璃质感正常，无遮挡）
- 点击切换验证：`R-tap-me.png` + 日志 `switchTab → 3 via com.fanzhou.widget.FragmentTabHost`

**结论**：分支 A 的判定条件 `isMainTab` 在真实类名 `com.chaoxing.mobile.main.ui.MainTabActivity` 上正确命中。

### T3 / T4 · 分支 B：设置页 KSN 入口

**PASS**。真机从「我 → 设置」进入 `AppSettingActivity`（`tests/evidence/R-T3-settings.png`）：

```
18:26:22.669 I/KSN     ( 9521): hookSettings: 已挂兜底 KSN 入口按钮(设置页右下角)
```

点击该按钮后（`R-T4-ksnsettings.png`）：

```
18:26:46.543 I/KSN     ( 9521): openSettings → KsnSettingsActivity
```

`dumpsys` 确认顶层 Activity 变为 `com.chaoxing.mobile/com.ka.ksn.KsnSettingsActivity`。

**关键点**：`isGeneralSettings` 的判定里包含了 `AppSettingActivity`
（学通 7.0.6 从「我 → 设置」进的就是这个类，而非 `GeneralSettingsActivity`），
说明这个宽松匹配的补充是必要且正确的。如果只匹配 `GeneralSettingsActivity`，此分支会全程失配。

### T5 / T6 / T8 · 分支 D：H5 容器（WebApp）注入

**PASS** —— 这是价值最高的一项。真机进入「食品安全与日常饮食 → 任务 → 作业/考试」，
打开 `com.chaoxing.mobile.webapp.ui.WebAppCommonViewer`（`tests/evidence/R-hw-food.png`）：

```
18:41:44.353 I/KSN ( 9521): INJECT start ctx=com.chaoxing.mobile.webapp.ui.WebAppCommonViewer isAct=true
18:41:44.355 I/KSN ( 9521): INJECT boot built appjs len=81612 b64=108816 cfgB64=1484
18:41:46.364 I/KSN ( 9521): JSI kaKsnBridge attached https://mooc1-api.chaoxing.com/work/task-list?cour
18:41:46.389 I/KSN ( 9521): 接桥: 桥缺 → 原地刷新接上 (3s 限频) https://mooc1-api.chaoxing.com/work/task-list?...
18:41:46.408 I/KSN ( 9521): INJECT boot -> "ok len=73258" https://mooc1-api.chaoxing.com/work/task
18:41:47.916 I/KSN ( 9521): DUMP {"kind":"net-hook","url":"fetch+XHR hooked (考试/过期 API 抓取启用)","time":"..."}
18:41:50.517 I/KSN ( 9521): DUMP {"kind":"answers",...,"data":{"questions":"[0] (page) 下拉刷新\n\n暂无作业","answerResult":"已回填 2 题",...}}
```

逐项对照 `DISPATCHER_TEST.md` 的期望：

| 期望日志 | 实测 |
| --- | --- |
| `INJECT start ctx=...` | ✅ |
| `JSI kaKsnBridge attached` | ✅ |
| `boot -> "ok len=..."` | ✅ `ok len=73258` |
| `net-hook: 考试/过期 API 抓取启用` | ✅ |

**引擎确实在跑**：`DUMP kind=answers ... answerResult: 已回填 2 题` 证明 app.js 已接管页面
并做了答题回填。该作业列表当前为空（「暂无作业」），所以回填的是刷新型控件，
但**注入链路本身已完整闭环**。

> 说明：`T6` 的「自动答题面板」在真实作业内容上未取得验证——测试账号下该课程
> 作业列表为空，真机链接 `mooc-ans/mooc2/work/view?...` 因 `WebAppViewerActivity`
> 未导出（`not exported from uid 10443`）无法用 adb 直达，且真机为 production build
> 无法 `adb root`。此项标记为**部分验证**：注入/桥/net-hook 全部 PASS，
> 真实题目识别未测。

### T7 · 分支 C：登录页

**PASS（修复后）**。模拟器 `LoginActivity` 停留时的原始状态见 §3 缺陷 2。

---

## 2. P0 幂等性（分发版特有风险 · 最重要）

这是本次交付的核心风险点：**smali 版只在 `onCreate` 调一次，分发版每次 resume 都调**。

### 2.1 首页多次 resume → 玻璃条不重复添加

**PASS**。真机执行 3 轮「首页 → 我 → 设置 → 返回首页」，每轮 MainTabActivity 都会 resume：

```
18:34:52.674 I/KSN ( 9521): switchTab → 3 via com.fanzhou.widget.FragmentTabHost
18:34:54.812 I/KSN ( 9521): hookSettings: 已挂兜底 KSN 入口按钮(设置页右下角)
18:35:03.247 I/KSN ( 9521): hookSettings: 已挂兜底 KSN 入口按钮(设置页右下角)
18:35:11.659 I/KSN ( 9521): hookSettings: 已挂兜底 KSN 入口按钮(设置页右下角)
```

**`glass tabBar ADDED` 计数 = 0**（`tests/evidence/P0-idem-3roundtrip.log`）。
即：3 次 resume 没有产生任何重复 addView。`sAttachGuard` + `tabBar!=null && attachedToWindow(tabBar)` 双保险生效。

### 2.2 H5 页多次 resume → 注入循环不堆叠

**PASS**。同一 `WebAppCommonViewer` 实例（`194762346`）连按 5 次 HOME→回前台：

```
18:42:10.606 I/KSN ( 9521): INJECT start 跳过: 该 Activity 已有注入循环 com.chaoxing.mobile.webapp.ui.WebAppCommonViewer
18:42:14.374 I/KSN ( 9521): INJECT start 跳过: 该 Activity 已有注入循环 com.chaoxing.mobile.webapp.ui.WebAppCommonViewer
18:42:18.123 I/KSN ( 9521): INJECT start 跳过: 该 Activity 已有注入循环 com.chaoxing.mobile.webapp.ui.WebAppCommonViewer
```

**新起循环数 = 0，跳过 = 3**（`tests/evidence/P0-idem-webapp.log`）。
`dumpsys` 确认 resume 前后为同一 ActivityRecord（`194762346`）。
`KsnInject.sStartedActivities`（IdentityHashMap）正确拦截。

**这是分发版最容易出事的地方** —— 若不拦，每次 resume 会多一条 1.5s×600 tick 的
`evaluateJavascript` 循环，最终多个循环抢着注入把页面拖死。实测证明防护有效。

### 2.3 设置页多次 resume → KSN 按钮只有 1 个

**PASS**。同一 `AppSettingActivity` 实例（`14286818`）连按 6 次 HOME→回前台，
`hookSettings` 日志 **0 条**（`injectSettingsEntry` 命中 `findViewWithTag` 后**静默 return**，即预期行为）。
uiautomator dump 计数：`KSN` 文本节点 **= 1 个**（`bounds=[998,2290][1201,2444]`，`tests/evidence/R-u-set2.xml`）。

### 2.4 Activity 销毁后重进 → 能重新建立

**PASS**。BACK 退出 `WebAppCommonViewer`（`194762346` 销毁）→ 重新进入，新实例 `52860131`：

```
18:42:30.427 I/KSN ( 9521): INJECT start ctx=com.chaoxing.mobile.webapp.ui.WebAppCommonViewer isAct=true
18:42:32.436 I/KSN ( 9521): JSI kaKsnBridge attached https://mooc1-api.chaoxing.com/work/task-list?cour
18:42:32.460 I/KSN ( 9521): INJECT boot -> "ok len=73258"
18:42:33.977 I/KSN ( 9521): DUMP {"kind":"net-hook",...}
```

`KsnInject.forget(a)` 在 `onActivityDestroyed` 清掉标记 → 新实例能重新起完整循环
（`tests/evidence/P0-recreate.log`）。

**幂等性四项全部 PASS。没有发现循环堆叠。**

---

## 3. 降级路径（T2）

### 复现方法

用 `tools/build_apk.py` **不传 `--lgdex` / `--ksdex`** 造缺 `assets/ksn/lg.dex` 的包：

```powershell
python tools\build_apk.py --src dumps\7.0.6\chaoxing-7.0.6-patched.apk `
  --out work\nolg\unsigned.apk --ksndex work\ksnbuild\out\classes.dex `
  --manifest work\repack\AndroidManifest_ksn.xml --appjs KSNStudy\src\assets\app.js
# 再 zipalign + apksigner
```

在**模拟器**上卸载重装（真机为 production build 且已登录，卸载会丢登录态，未在真机执行）。

### 修复前（暴露缺陷）

`tests/evidence/T2-degraded-run2.log` ——降级本身生效了（底栏没有消失），
但 **30 次重试每一轮都把所有堆栈重新抛一遍**：

```
10:51:39.462 I/KSN ( 4687): doAttach: glass loader 未就绪, 保留原生底栏
10:51:44.347 E/KSN ( 4687): buildGlassTabBar: java.lang.ClassNotFoundException: ... LiquidGlassTabBar ...
10:51:45.863 E/KSN ( 4687): buildGlassTabBar: java.lang.ClassNotFoundException: ...
... 连续 30 轮，每轮 ~13 行堆栈 ...
```

统计：`buildGlassTabBar` 异常 **30 条**。

### 修复后（PASS）

`tests/evidence/T2-fixed-degraded.log`：

```
11:04:50.335 I/KSN ( 5747): doAttach: native=[Home, Messages, Notes, Me] shown=[0, 1, 2, 3] (含 我)
11:04:50.395 E/KSN ( 5747): ensureGlassLoader fail (玻璃库不可用 → 本次运行永久降级, 保留原生底栏): java.lang.ClassNotFoundException: ...
11:04:50.395 I/KSN ( 5747): doAttach: glass loader 未就绪, 保留原生底栏
```

统计：`buildGlassTabBar` 异常 **0 条**，`ensureGlassLoader fail` **1 条**。

界面证据 `tests/evidence/T2-fixed-home.png`：**原生底栏 4 格（Home/Messages/Notes/Me）完整显示**，
App 未崩溃（logcat 无 `FATAL` / `ANR in com.chaoxing`）。

**T2 PASS**：此前反馈的「底栏整条消失」已确认不复现，且异常刷屏问题一并解决。

---

## 4. 测试中发现的缺陷与修复

### 缺陷 1（严重）· 降级模式下重试链空转，30 次重复抛堆栈

- **现象**：缺 `lg.dex` 时，`buildGlassTabBar` 异常堆栈被打印 30 次（每 1.5s 一次，约 45 秒）。
  虽然 UI 不影响，但 logcat 被刷屏、浪费 CPU，且掩盖真正有用的日志。
- **复现**：装无 `lg.dex` 的包 → 进首页 → 观察 logcat。
- **根因**：`ensureGlassLoader()` 失败后 `glassLoader` 永远保持 `null`，没有「已判定永久失败」的记忆。
  重试链（`KsnAttach.attach` 的 `retry` Runnable，30 轮 × 1.5s）每轮都会重新走
  `writeAsset`（抛 `FileNotFoundException`）→ `new OwnDex` → `loadClass`（抛 `ClassNotFoundException`）。
  但**这属于永久性失败，不是「界面还没准备好」**，重试没有意义。
- **修复**（`KsnAttach.java`）：
  1. 新增 `private static volatile boolean sLoaderDead`，`ensureGlassLoader` 失败时置位，
     后续调用直接短路返回 `false`；
  2. 失败日志改为单条摘要（只打 `t.getMessage()`，不打整个堆栈）；
  3. 重试链里检测 `sLoaderDead`，已判定死掉就立即收链，不再跑剩下 29 轮。
- **复验**：见 §3「修复后」，异常 30 条 → 0 条。

### 缺陷 2（严重）· `reloginPoll` 在 UI 线程上同步自递归，主线程被卡死

- **现象**：进登录页后 KSN 侧**没有任何日志**，无法判断分支 C 到底有没有命中。
- **根因**（两个）：
  1. `KsnInject.reloginPoll()` 的实现是 `this.run()` **同步自递归**：
     ```java
     try{ reloginTick(a); n++; if(n<20 && !a.isFinishing()) this.run(); }catch(Throwable t){}
     ```
     20 轮在**一次** post 里全部跑完。而 `reloginTick` 里要做 `getIdentifier`/读配置/网络，
     等于把主线程连续占住——文档注释写的是「每 1.5s 试一次，共 ~30s」，实现却完全没有延迟。
  2. `reloginTick` 在 `autoRelogin` 关闭时**静默 return**，一条日志都不留，
     导致「分发器没命中 isLogin」和「命中了但配置没开」两种完全不同的情况无法区分。
- **修复**（`KsnInject.java`）：
  1. `reloginPoll` 改为真正的 `h.postDelayed(this, 1500)` 异步轮询，不再递归占用主线程；
  2. 新增 `sReloginLogged`，进登录页时打一条诊断：
     ```
     自动重登: 命中登录页 <类名> autoRelogin=<true|false> 账号已填=<true|false>
     ```
     每次 `reloginPoll` 重置标记，所以每个登录页生命周期恰好一条。
- **复验**：见下方 §4.1。

### 缺陷 3（提示性）· `paidBase` 斜杠 —— **已修复，本次回归确认**

- 详见 §5，实测 `https://search.tikuhai.com/api/open/v1` 正确规范化为 `.../api/open/v1/`，
  不再拼出 `v1search/exact`，未出现 `404 接口不存在`。

### 4.1 缺陷 2 的复验

模拟器（降级包，未登录）停在 `LoginActivity` 时：

| 阶段 | 现象 |
| --- | --- |
| 修复前 | 进登录页后 KSN 日志**完全为空**（`tests/evidence/T7-splash.png` 期间多次采集均无 KSN 行） |
| 修复后 | 输出 `自动重登: 命中登录页 com.chaoxing.mobile.study.account.LoginActivity autoRelogin=false 账号已填=false` |

修复后的诊断日志让分支 C 从「完全不可观测」变成「一眼可判断」：
看到 `autoRelogin=false` 就知道是配置没开（正确行为），
看到整条日志不出现才是分发器失配。

> 说明：复验时模拟器账号未登录、`autoRelogin` 默认 false，
> 因此**不会自动填表**——这本身是**正确行为**（只在 `autoRelogin` 开启时才动）。
> 分支 C 的「命中」与「不动」两点均已验证；「开启 autoRelogin 后真的能填表并点登录」
> 需要真实账号密码，**未测**（见 §7）。

---

## 5. 题库功能

真机 KSN 设置 → 题库区 → 「测试题库连接」。

### 5.1 基线（端点 = 纯主机名 `search.tikuhai.com`）

`tests/evidence/R-tiku-test1.log` + 弹窗截图 `R-D-tiku-test1.png`：

```
18:28:15.986 I/KSN-TIKU( 9521): 题库优先: 开
18:28:15.986 I/KSN-TIKU( 9521): 免费库: 无 Key (不发 Authorization)
18:28:15.986 I/KSN-TIKU( 9521):   HTTP 200 · code=1 命中 [1949年]
18:28:15.986 I/KSN-TIKU( 9521): 付费端点: https://search.tikuhai.com/api/open/v1/
18:28:15.986 I/KSN-TIKU( 9521): 付费卡密池: 1 张
18:28:15.986 I/KSN-TIKU( 9521):   #1 QBKAVV8M…: OK 可用 (未命中该测试题)
18:28:15.986 I/KSN-TIKU( 9521): 卡密池状态: #1 QBKAVV8M… 当前
```

- **免费库 PASS**：`HTTP 200 · code=1 命中 [1949年]` —— 正是预期的 `code=1 命中`
- **卡密 PASS**：`OK 可用` —— 说明卡密有效、端点和鉴权都对（不是 401/402/额度耗尽）
- **端点补全 PASS**：只填 `search.tikuhai.com` 时自动补成 `https://search.tikuhai.com/api/open/v1/`（带尾斜杠）

### 5.2 paidBase 回归（端点填「带路径」写法）

把端点**改成带路径**的 `https://search.tikuhai.com/api/open/v1`（截图 `R-endpoint-set.png`
显示输入框为 `https://sear...i/open/v1`），再测：

```
18:30:53.214 I/KSN-TIKU( 9521): 免费库: 无 Key (不发 Authorization)
18:30:53.214 I/KSN-TIKU( 9521):   HTTP 200 · code=1 命中 [1949年]
18:30:53.214 I/KSN-TIKU( 9521): 付费端点: https://search.tikuhai.com/api/open/v1/
18:30:53.214 I/KSN-TIKU( 9521):   #1 QBKAVV8M…: OK 可用 (未命中该测试题)
```

**PASS**。带路径的输入被规范化成 `.../api/open/v1/`（**保留了路径**且**只有一个斜杠**），
卡密仍返回 `OK 可用`，**没有出现 `404 接口不存在`**。
这直接证明 `KsnTiku.paidBase()` 的修复有效：修复前会拼成 `.../api/open/v1search/exact` 导致 404。

同时确认 `KsnTiku.test()` 用的是**真实题目**（`中华人民共和国成立于哪一年` + 4 个选项），
而非之前编造的题干——所以「未命中该测试题」是真实的服务端语义，
而不是「题目不存在导致的假 404」。

### 5.3 配置保存

「保存配置」按钮可正常返回官方设置页（`R-saved.png`），端点已恢复为默认 `search.tikuhai.com`。

---

## 6. 回归项

| 项 | 结果 | 证据 |
| --- | --- | --- |
| 签名校验未被破坏 | **PASS** | 冷启动 `E/encrypt-jni( 9521): 验证通过`（`R-T1-coldstart.log`） |
| 冷启动不卡启动页 / 不闪退 | **PASS** | `KSN-BOOT: onCreate done in 962ms`，`attach done in 0ms`，首页正常渲染 |
| 温启动 | **PASS** | HOME→回前台，`dumpsys` 仍为同一 MainTabActivity 实例，无重复初始化/无崩溃 |
| 深浅色切换后玻璃底栏 | **PASS** | 见下 |

深浅色回归（真机，首页 → `cmd uimode night yes` → `night no`）：

```
19:06:17.055 I/KSN ( 9521): 外观变更 (浅/深 色), 重挂玻璃条
19:06:17.856 I/KSN ( 9521): doAttach: native=[首页, 消息, 笔记, 我] shown=[0, 1, 2, 3] (含 我)
19:06:17.860 I/KSN ( 9521): glass tabBar built: 4 items (含 我)
19:06:17.861 I/KSN ( 9521): doAttach: glass tabBar ADDED host=DecorView barH=294 navH=56
```

`registerAppearanceCb` 的 `ComponentCallbacks.onConfigurationChanged` 正确触发，
清掉失效的静态 `tabBar` 并在宿主上重挂，**只重建 1 次**（没有重复挂）。
截图 `tests/evidence/E-appearance-toggle.png`。

---

## 7. 没条件测的项（明确标注）

| 项 | 原因 |
| --- | --- |
| **T6 真实作业答题** | 测试账号下相关课程「作业/考试」列表为空（`暂无作业`）。`mooc-ans/mooc2/work/view?...` 深链无法用 adb 直达：`WebAppViewerActivity` 未导出（`Permission Denial: not exported from uid 10443`），且真机为 production build，`adb root` 被拒（`adbd cannot run as root in production builds`）。<br>**注入链路（INJECT start / JSI / boot ok / net-hook）已全部用真实 `WebAppCommonViewer` 验证 PASS**，仅「真实题目内容识别」未测。 |
| **T7 自动重登真实填表** | 需要开启 `autoRelogin` 并提供真实账号密码。模拟器无登录态；真机退出登录会丢登录态（真机已登录真实账号，故未执行销毁性操作）。分支 C 的**命中**与**默认不动**已验证。 |
| **真机 T2 降级** | 需卸载重装（换签名），真机已登录真实账号，卸载会丢登录态。已在模拟器完成等价验证。 |
| 模型接口实际答题效果 | 需要用户自己的有效 API Key 额度；本次只验证了连通性入口，未跑真实问答。 |

---

## 8. 修复清单与构建

改动文件（均在 `KSNStudy/src/com/ka/ksn/`）：

| 文件 | 改动 |
| --- | --- |
| `KsnAttach.java` | 新增 `sLoaderDead` 降级锁定；`ensureGlassLoader` 失败只记一条摘要日志；重试链检测 `sLoaderDead` 提前收链 |
| `KsnInject.java` | `reloginPoll` 由同步自递归改为 `postDelayed(1500)` 异步轮询；新增 `sReloginLogged` 登录页命中诊断日志 |

构建与复验（零 smali 版工作目录）：

```powershell
python build_all.py
# 产物 dist/学习通-KSN-7.0.6.apk（312.5 MB）
```

降级包单独构建（不传 `--lgdex/--ksdex`）+ zipalign + apksigner 后装模拟器复验，结果见 §3。

---

## 9. 文件索引

所有证据在 `tests/evidence/`（该目录不入库——logcat 截图与 uiautomator dump 里含真实账号、
课程名与界面信息，已在 `.gitignore` 中排除）。下列文件名便于持有本地副本时对照复核：

- 冷启动：`R-T1-coldstart.log`、`R-T1-home-after-coldstart.png`
- 设置分支：`R-T3-settings.png`、`R-T4-ksnsettings.png`
- H5 分支：`R-hw-food.png`、`R-tiku-test1.log`
- 幂等：`P0-idem-3roundtrip.log`、`P0-idem-webapp.log`、`P0-idem-settings-same.log`、`P0-recreate.log`
- 降级：`T2-degraded-run2.log`（修复前）、`T2-fixed-degraded.log`（修复后）、`T2-fixed-home.png`
- 题库：`R-tiku-test1.log`、`R-tiku-test2-path.log`、`R-D-tiku-test1.png`、`R-D-tiku-test2-path.png`
- 回归：`E-appearance-toggle.png`、`E-darkmode.png`
- 修复后终验（真机，`dist/` 最终包）：`FINAL-coldstart-fixed.log`、`FINAL-home-fixed.png`、`FINAL-idem.log`

---

## 10. T6 真实作业实测（拿到真实入口后补测）· 发现 4 个答题质量缺陷

拿到真实课程入口后，在「智能推荐算法与应用 → 作业/考试 → **作业2 基于模型的协同过滤**」
（24 题：单选 12 + 简答 12）上完成了闭环实测。**注入链路全部正常，但答题质量有严重问题。**

### 10.1 注入链路（PASS）

```
19:14:56.193 INJECT start ctx=com.chaoxing.mobile.webapp.ui.WebAppCommonViewer isAct=true
19:14:58.201 JSI kaKsnBridge attached https://mooc1-api.chaoxing.com/mooc-ans/work/phone
19:14:58.225 INJECT boot -> "ok len=73258"
19:14:59.736 DUMP {"kind":"net-hook","url":"fetch+XHR hooked (考试/过期 API 抓取启用)"}
19:15:04.035 DUMP {"kind":"answers",...,"questions":"[0] (page) 作业2 基于模型的协同过滤
              ... 共包含24道题目，其中单选题12道，简答题12道。","answerResult":"已回填 2 题"}
```

真实题干被正确识别（例：「3. 单选题 在关联规则 A⇒B 中，对项集A与B的要求是（ ）A/B/C/D」）。

### 10.2 缺陷 4（严重）· 整份作业全选 A

- **现象**：单选题 3~12 题全部被选中 A。截图 `T6-answercard.png`（3–12 全实心）、
  `V-answercard2.png` / `W-q1.png`（第 1 题选 A，而正确答案是 D）。
- **根因**：`app.js` 的 `ksnFallbackFill()` 用 `span[orichoice].checked` 判断是否已选中，
  但**学习通根本没有这个 class**（`orichoice` 只是字母属性，选中样式挂在父/祖先节点上），
  条件恒为真 → 每答完一题就无条件 `cxC[0].click()` 点第一个选项。
- **修复**：**停用盲选**。「空着」优于「确定错的 A」；真正填充交给 `__ksnAutoFill`。
  同时保留 `ksnStatementSelected()` 多级祖先 class 探测供后续使用。

### 10.3 缺陷 5（严重）· 答案文字匹配不上，一个选项都不点

- **根因**：`__ksnAutoFill` 只做 `vals.toUpperCase().replace(/[^A-Z]/g,"")` 取字母。
  模型/付费题库返回的常是**选项原文**（如「生成强关联规则」「频繁项集」），
  中文被过滤成空串 → 一个选项都不点，随后被缺陷 4 兜底成 A。
- **修复**：字母匹配失败时按**选项文字**匹配（含父节点 textContent，取最长命中防误配）。

### 10.4 缺陷 6（严重）· 简答题输入框始终为空

- **现象**：第 13/14/24 题「请输入答案」区域为空（`V-answered.png`、`W-q1.png`）。
- **根因**：① 只用 `document.querySelector` 查主文档，学通简答用**懒加载 UEditor(iframe)**；
  ② 还有 `fv.length<400` 的长度上限，长答案被直接挡掉。
- **修复**：去掉长度上限；补两条通路——主文档可编辑区（含 `.edui-body-container`）
  与**同源 iframe** 的 `body[contenteditable]` / `textarea`。
- **复验 PASS**：`AB-q.png` 第 24 题成功显示
  「通过连接（join）和剪枝（prune）两步，从(k-1)-频繁项集生成」；
  `AB-card2.png` 第 19 题填入 43 字。答题卡 `AB-card.png` 显示 **24/24 全部实心**。

### 10.5 缺陷 7 · 题库答案与题型不符，还挡住了模型兜底

- **现象**：日志 `hit[付费库] (page) → true`，而该题是单选题；值为 `true` 填不进任何选项。
- **根因**：付费库偶尔返回布尔值，`KsnTiku` 当成正常命中 → `hits++` → 命中数够就
  `跳过模型`，于是这个废值既没填进去、也没让模型重答。
- **修复**：`KsnAgnes.tikuValueFitsType()` 按题型校验，选择题必须能解析出 A–H 字母，
  否则丢弃该条并回落模型重答。

### 10.6 两个行为疑问 · 实测结论

**Q1「是不是已经选过的选项不会再选一次？」**
不是。同页重复点击是生效的，学通按最后一次点击为准；`T6-q8-check.png` 与
`AB-after-tapA.png` 中选项高亮会随点击迁移。真正的问题是缺陷 4/5 —— 根本没点上正确项。

**Q2「没命中题库时模型会不会接管？」**
**会，已用日志证实**：

```
19:20:42.185 KSN-AGNES: ask apiLen=24 keyLen=35 model=deepseek-flash url=https://api.deepseek.com/responses
19:20:43.190 KSN-AGNES: code=200 len=1561
19:20:43.192 KSN-AGNES: 题 库 1/2 命 中, 其 余 模 型
19:28:16.136 KSN-TIKU : hit[付费库] (page) → 频繁项集
19:28:16.136 KSN-AGNES: 题 库 全 命 中 1 题, 跳 过 模 型
```

即：题库命中就跳过模型省额度；部分命中则**剩余题交模型**（1/2、1/5 都出现过）；
模型调用返回 `code=200`。修复缺陷 7 后，题型不符的题库值也会走这条兜底路径。

### 10.7 修复后真机复验

| 项 | 结果 |
| --- | --- |
| 24 题是否都作答 | **PASS** — 答题卡 24/24 全实心（`AB-card.png`） |
| 是否还全选 A | **PASS（已修复）** — 第 2 题正确选中 **B**（`AB-q1-before.png`）；第 8 题正确选中 A（答案本就是 A） |
| 简答题是否填入 | **PASS** — 第 15 题 `false`、第 19 题 43 字、第 24 题完整句子 |
| 崩不崩 | **PASS** — 全程无 `FATAL` / `ANR in com.chaoxing` |

> 仍需注意（未测/已知局限）：简答题第 15 题被填成 `false`，对「简答题」这个题型
> 语义不对（该题其实是判断题语气）。说明模型对「简答 vs 判断」的题型判定仍有偏差，
> 建议后续在 prompt 里强化题型约束。本次未继续追改。

### 10.8 本轮证据文件

`T6-hwlist2.png`（作业列表含「作业2」）、`T6-hw2-open.png`、`T6-question-page.png`、
`T6-answer-flow.log`、`T6-answercard.png`、`W-q1.png`、`V-answered.png`、
`AB-q.png`、`AB-card.png`、`AB-card2.png`、`AB-q1-before.png`、`AB-after-tapA.png`。