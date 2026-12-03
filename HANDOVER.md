# 学习通 7.0.6 · smali 注入版

> **开发手记**：记录这条路的思路、踩过的坑、以及真机实测结果。
> 想先了解项目做了什么，看 [README](./README.md)；想复现构建，看 [§4](#4-构建链路)。
>
> 如果只读一节，建议读 [§8.2 改 smali 踩到的坑](#82-改-smali-时踩到的坑脚本已内置处理)——
> 那几个坑每一个都会让排查方向跑偏成「注入点找错了」，而实际上注入点是对的。

---

## 0. 项目背景

把 [KSNStudy](https://github.com/xiaosai08/KSNStudy)（学习通注入增强框架）和一套自写的
**题库检索层**（免费库 + 付费卡密池 + 模型兜底）融合，打进**学习通 7.0.6 脱壳重打包包**。

注入方式有两条路线：

| 路线 | 做法 | 取舍 |
| --- | --- | --- |
| 零 smali 改动 | 只改 manifest 的 `android:name` 指向 Application 子类，靠 `onActivityResumed` 运行时分发 | 换版本不怕类名变，但注入时机晚、依赖运行时类名匹配 |
| **本仓库（smali）** | 在 `onCreate` 等注入点直接插 `invoke-static` | 注入时机与原作者一致（视图未就绪时调用），代价是换版本要重新定位 |

本项目走后者。24 处补丁全部定义在 `tools/smali_patch.py` 里，可复现、可回退。

> 另有一条「零 smali 改动」的技术路线（靠 `onActivityResumed` 运行时分发），
> 其分发器测试结论见 [`tests/RESULT.md`](./tests/RESULT.md)，可作为两条路线的对照。

---

## 1. 目录结构

```
chaoxing-smali\
├── README.md                    项目说明 + 致谢
├── HANDOVER.md                  本文件（开发手记）
├── ORIGINAL-BUGS.md             原仓库 17 条真机实测缺陷档案
├── HANDOFF-observations.md      另一条路线的对照观察（答题逻辑视角）
├── build_all.py                 一键构建（javac→d8→组装→zipalign→签名）
├── tools\
│   ├── smali_patch.py           ★ 24 处 smali 补丁的声明式定义
│   ├── smali_build.py           反编译 → 打补丁 → 回编
│   ├── verify_apk.py            从成品 APK 反抽 dex 复查 23 项
│   ├── build_apk.py             往脱壳基底包注入 dex/assets/so（保留原压缩方式）
│   ├── axml_add_ksn.py          往二进制 manifest **追加** KSN 组件声明
│   ├── axml_rename.py           只改 package/authorities/权限，不碰类名（共存包名用）
│   └── locate_points.py         生成「注入点类 → dex 编号」表
├── KSNStudy\                    框架源码（24 个 Java + app.js）
├── build\stub\                  javac 编译期桩类（不进 dex）
├── tests\
│   ├── test_tiku.py             题库算法端到端测试（真实接口）
│   ├── autofill_test.js         选项填充回归测试（14 项）
│   ├── DISPATCHER_TEST.md       零smali版分发器测试矩阵
│   └── RESULT.md                零smali版分发器测试报告
├── dumps\                       ← 本地专属，不入库（见下方说明）
│   ├── 7.0.6\
│   │   ├── chaoxing-7.0.6-patched.apk   ★ 脱壳基底包（296.9 MB）
│   │   └── classes.dex … classes14.dex  已拆好的 14 个 dex
│   ├── 6.7.4\                   备用版本（同样有 patched.apk + dex）
│   └── ref672\                  6.7.2 官方原包 + 改好的成品（参考）
├── work\                        ← 本地专属，不入库
│   ├── lg\                      ★ 液态玻璃库（AAR + 拆出的 dex + so）
│   │   ├── liquidglass-v2.0.11.aar     JitPack 原始 AAR
│   │   ├── aar\                        AAR 解开（classes.jar、jni/*.so、res）
│   │   ├── out\classes.dex             → assets/ksn/lg.dex
│   │   ├── out2\classes.dex            → assets/ksn/ks-stdlib.dex
│   │   └── kotlin-stdlib.jar
│   ├── repack\AndroidManifest_*.xml   ★ 已改好的 manifest（见 §4）
│   ├── ksnbuild\out\classes.dex       上次编好的注入 dex（可复用，省一次 d8）
│   ├── tools\frida-server             arm64 frida-server（脱壳/调试用）
│   ├── probe\decode_full\             apktool 解码（7.0.4 壳的 smali，参考）
│   └── *.py / *.js                    脱壳探针脚本
└── dist\学习通-KSN-7.0.6.apk    ← 本地专属，不入库（成品 APK，312.7 MB）
```

> **`dumps\` / `work\` / `dist\` 三处不在仓库里**：它们装的是软件包、反编译产物与构建输出，
> 体积大且含逆向产物。仓库只放源码与脚本，构建前需自行准备脱壳基底包
> （7.0.6 的公开脱壳产物可参考 [qcxs/chaoxing](https://github.com/qcxs/chaoxing) releases）。
> 下面提到这些路径时，指的是**本地构建时**的目录。

---

## 2. 关键事实（避免重复踩坑）

### 2.1 为什么是 7.0.6 而不是 7.0.4

最初的目标是 7.0.4，但它被**梆梆企业版**加固：

- `com.secneo.apkwrapper.AW/AP/CP/H/a` 共 17 个壳类，真实代码在 120 MB 加密段 `dexdata0` 里
- 壳会**检测模拟器并自毁**：读 `/proc/self/task/*/status` 后故意 `sp=0 / pc=0x3d8` 崩掉
  （寄存器里能看到 `"emulator"`、`"/proc/se"` 片段）
- 全网**没有 7.0.4 的公开脱壳产物**

7.0.6 是社区唯一有现成脱壳产物的版本（[qcxs/chaoxing](https://github.com/qcxs/chaoxing) releases）。
两者包名、官方签名证书完全一致（`CN=chaoxing, OU=beijing shiji chaoxing xinxi jishu fazhan Co. Ltd`）。

### 2.2 基底包应该是什么状态

`dumps\7.0.6\chaoxing-7.0.6-patched.apk` 需要已经做过：

- 14 个真实 dex（`classes.dex` 是壳残留 17 类，`classes2..14` 是真代码，共 98,473 个类，**重复类 0**）
- 壳已清：`lib/arm64-v8a/libDexHelper*.so`、`assets/meta-data/*`、`dexdata0` 全删
- manifest 已改成 `android:name="com.chaoxing.mobile.AppApplication"`、
  `appComponentFactory="androidx.core.app.CoreComponentFactory"`、secneo provider 已删
- **签名校验已用 MT 的 Killer 绕过**：`com.chaoxing.mobile.AppApplication` 的父类是
  `bin.mt.signature.KillerApplication485`（在 classes8.dex），启动日志能看到
  `E encrypt-jni: 验证通过`
- `resources.arsc` STORED、`zipalign -p 4` 通过

> 满足这些条件后，**不需要**再脱壳、也不需要再处理签名校验，直接在这个包上改。

### 2.3 注入点 → dex 编号（`python tools/locate_points.py` 实测输出）

| 类 | dex |
| --- | --- |
| `com.chaoxing.mobile.AppApplication` | **classes8.dex** |
| `com.chaoxing.mobile.main.ui.MainTabActivity` | **classes10.dex** |
| `com.chaoxing.mobile.main.branch.AppSettingActivity` | **classes10.dex** |
| `com.chaoxing.study.mine.GeneralSettingsActivity` | **classes11.dex** |
| `com.chaoxing.mobile.settings.SettingsActivity` | **classes10.dex** |
| `com.chaoxing.mobile.settings.about.AboutFragment` | **classes11.dex** |
| `com.chaoxing.mobile.webapp.ui.WebAppViewerActivity` | **classes11.dex** |
| `com.chaoxing.mobile.webapp.ui.WebAppCommonViewer` | **classes11.dex** |
| `com.chaoxing.mobile.webapp.ui.WebAppViewerFragment` | **classes11.dex** |
| `com.chaoxing.mobile.webapp.ui.WebAppCommonViewerFragment` | **classes11.dex** |
| `bin.mt.signature.KillerApplication485` | **classes8.dex** |

⚠️ `com.chaoxing.study.account.LoginActivity` **没找到**（上一版 qcxs 文档说的类名在这版不存在）。
要做自动重登，先 `locate_points.py` 里加候选类名再跑，或者用 `dumpsys`/apktool 找真实登录页。

> `locate_points.py` 已经修过一个坑：`class_def_item.class_idx` 是 **type_ids 下标**，
> 不是 string_ids 下标，走两步才对（否则会读到一堆假重复类）。

---

## 3. 注入点设计

原仓库的注入点（README 里的写法）：

```java
// 在 MainTabActivity.onCreate 里
com.ka.ksn.KsnAttach.attach(this);

// 在 GeneralSettingsActivity 里挂 KSN 行
com.ka.ksn.KsnAttach.hookSettings(this);

// 在 AboutFragment.onViewCreated 里
com.ka.ksn.KsnAttach.hookAboutView(v);

// 在 WebAppViewer / WebAppCommonViewer 里
com.ka.ksn.KsnInject.start(this);
```

对应的 smali 插入片段（在目标方法里，`invoke-super` 之后、`return-void` 之前）：

```smali
# KsnAttach.attach(this) —— 参数是 Activity
invoke-static {p0}, Lcom/ka/ksn/KsnAttach;->attach(Landroid/app/Activity;)V

# KsnInject.start(this)
invoke-static {p0}, Lcom/ka/ksn/KsnInject;->start(Landroid/content/Context;)V

# KsnAttach.hookSettings(this)
invoke-static {p0}, Lcom/ka/ksn/KsnAttach;->hookSettings(Landroid/app/Activity;)V

# KsnAttach.hookAboutView(view) —— p1 是 View 参数，具体寄存器看方法签名
invoke-static {p1}, Lcom/ka/ksn/KsnAttach;->hookAboutView(Landroid/view/View;)V
```

**注册数不足时要先 `.registers` 加一，或挪到高寄存器**（`invoke-static {v10}` 之类），
否则会 `VerifyError`。

另外 **manifest 要改 `android:name`**：从 `com.chaoxing.mobile.AppApplication`
改成 `com.ka.ksn.KsnBoot`（对应的 manifest 见 `work\repack\AndroidManifest_ksn.xml`，
`KsnBoot` 继承官方 `AppApplication`，签名校验链完整保留）。

> 也可以不做 Application 注入、只靠 smali 注入点 + `KsnMonitorService` 拉起来，
> 那就用 `work\repack\AndroidManifest_patched.xml`（`android:name` 仍是官方 AppApplication）
> 再叠加 `axml_add_ksn.py` 加的 KSN 组件声明。

### 3.1 KSN 能力清单（源码在 `KSNStudy/src/com/ka/ksn/`）

| 文件 | 能力 |
| --- | --- |
| `KsnInject` | WebView 注入 app.js + JSI 桥（`kaKsnBridge`）+ WebMessage 双桥 |
| `KsnAgnes` | 模型调用（chat/responses 双模式、vision、reasoning） |
| `KsnTiku` | ★ 题库层：免费库 → 付费卡密池 → 模型兜底 |
| `KsnAttach` | 液态玻璃底栏、设置页入口、关于页面板 |
| `KsnSign` / `KsnSignPage` | 签到（定位/签到码/人脸/手势/二维码/拍照/签退） |
| `KsnMonitorService` | 前台服务保活 + 签到循环 |
| `KsnUpdater` | GitHub 自更新 |
| `KsnSettingsActivity` | 设置 UI（模型 + 题库 + 签到 + 自动答题） |
| `KsnApp` / `KsnBoot` | 零smali版的运行时入口（smali 版可保留作兜底，也可删） |

---

## 4. 构建链路

```bash
python build_all.py            # 全量
python build_all.py --skip-dex # 只重打包（改了 assets/manifest 时）
# 产物：dist/学习通-KSN-7.0.6.apk
```

`build_all.py` 做的事：

1. `javac -source 8 -target 8 -bootclasspath android-37.0/android.jar`（18 个源文件 + 桩类）
2. **把 `com/chaoxing/mobile/AppApplication.class` 从产物里删掉**（那是 javac 桩，不能进 dex）
3. `jar` 打包 → `d8 --min-api 23 --classpath stub.jar` → `classes15.dex`
4. `tools/build_apk.py --src <基底> --ksndex <注入dex> --manifest <改好的manifest> --appjs app.js --lgdex --ksdex --so`
5. `zipalign -f -p 4` + `apksigner sign`（debug 签名）

关键实现细节（踩过的坑）：

- **`resources.arsc` 必须 STORED**，否则 Android 11+ 装不上
- **保留原包每个条目的压缩方式**（`--keep-compress` 逻辑已在 build_apk.py 里）：
  否则 `res/raw/*` 无法用 fd 打开，表现为「首次能进、再次打开卡启动页、进程反复重启」
- **桩类绝不能进 dex**：`com.chaoxing.mobile.AppApplication` 只是让 javac 认得父类，
  真 dex 里已有这个类，撞名会让 ART 加载到错的
- **AXML 追加元素**：`START_ELEMENT` 的 `headerSize` 必须是 **16**（不是 20），
  且元素自身 `ns` 必须是 `0xFFFFFFFF`（元素不该带命名空间前缀），
  属性表从 `+36` 开始（`ns(4) name(4) raw(4) size(2) res0(1) type(1) data(4)`）
- **AXML 里改包名只改 29 条字符串**：`package` + `authorities` + 自定义权限 + `taskAffinity`。
  学通 manifest 里 `com.chaoxing.mobile.` 出现 700+ 次，**99% 是类名，一个都不能改**

---

## 5. 上游缺陷档案

> **详见 [`ORIGINAL-BUGS.md`](./ORIGINAL-BUGS.md)**，共 17 条，每条都有
> 症状 / 根因 / 修法 / 回归测试。这里只列摘要，改 smali 前务必过一遍全文。

**最重要的三条**（因为它们导致「注入了但什么都不做」，最容易被误判成注入点错误）：

| # | BUG | 症状 |
|---|---|---|
| B4 | `scan()` 选择器与真机 DOM 完全不匹配 | 扫不到题 → **什么都不做** |
| B5 | 选项是 `span.choose.check`，**没有 `orichoice` 属性** | 点不中任何选项 |
| B1/B2/B3 | 字母并集 / 父容器文本 / 容器重叠 | **全选A、有的选有的没选** |

**复用 `KsnInject.start()` 和 app.js 时注意**：
本仓库的 `KSNStudy/src/assets/app.js` 已修复 B1–B11；
**不要**从上游仓库或旧备份取 app.js，否则会把全选A、跳题这些问题全部带回来。

**本版本天然没有 B14**（循环堆叠）——那是零 smali 版用 `onResume` 分发才有的问题。
但注入点若选在 `onResume` 而非 `onCreate`，同样会踩到。

其余历史踩坑记录（供参考）：

| 问题 | 现象 | 根因与修法 |
| --- | --- | --- |
| **底栏整条消失** | 首页底部空白 | `KsnAttach.doAttach()` 先 `tabRow.setVisibility(INVISIBLE)` 隐藏原生底栏，**再**建玻璃条；玻璃条建不出来（`lg.dex` 缺失→`ClassNotFoundException LiquidGlassTabBar`）→ 原生已藏、替代品又没有。**必须建成功后才隐藏** |
| **lg.dex 缺失** | 同上 | 液态玻璃是开源库 `QWEA0/Liquid-Glass-Android`，JitPack 有 AAR。已下载并拆好放在 `work\lg\`，`out\classes.dex`（lg.dex）+ `out2\classes.dex`（ks-stdlib.dex）+ `aar\jni\*\libnativegauss.so` |
| **导航条遮挡底栏** | 真机手势条压住底栏 | 加 `KsnAttach.navBarHeight()`（WindowInsets → 资源 → 估算三级回退），`bottomMargin` 抬起来 |
| **注入循环堆叠** | 每 resume 一次多一条 Handler 循环 | 分发版特有。已加 `KsnInject.sStartedActivities` / `KsnAttach.sAttachGuard` 幂等保护 + `forget()` 释放。**smali 版如果在 `onResume` 插就要注意，插 `onCreate` 天然只有一次** |
| **题库假 404** | 设置页测试卡密永远 404「接口不存在」 | 两个 bug：① `paidBase()` 漏斜杠（`/api/open/v1` + `search/exact` = `v1search/exact`）② 测试用编造题干（服务端对不存在的题必然 `NOT_FOUND`）。都已修 |
| **设置页没有 `item_ksn_ai`** | 挂不上 KSN 行 | 那是原作者在自己 APK 里加的资源 id。本包已做兜底：右下角挂蓝色 KSN 按钮（`injectSettingsEntry`） |
| **首启引导页挡住** | 一进来就是 KsnOnboard | 已改为启动即 `markOnboarded()` 置 `ksn_onboarded=true`，不再弹 |

---

## 6. 题库检索层设计

`KsnTiku.java`，三级：

1. **免费库** `POST https://cx.icodef.com/wyn-nb?v=4`（表单 `question=<题干>`）
   - **只认 `code==1`**；`code==-1` 的 data 是劝学广告，**绝不能当答案**
   - `code==-2` 是流控，要退避；服务端限 1 并发 → 已串行 + 1.2 s 间隔
   - `Authorization` 空串会被拒，没填就不发
2. **付费库** `POST https://search.tikuhai.com/api/open/v1/search/exact`
   - 头 `X-Consumer-Token: <卡密>`（不是 `X-Channel-Key`，不是 Bearer）
   - 卡密池：401/402/`UNAUTHORIZED_*`/`INSUFFICIENT_BALANCE`/`billing=exhausted` → 换下一张重发，全废才熔断
   - **`ai_generated==true` 必须拒收**（平台现编，实测会答错，例如 `1+1=` 返回 `3`）
3. **模型兜底**（`KsnAgnes`）

答案→选项映射：字母 / 判断题真值 / 正文归一化 + 编辑距离（阈值 85，**低于宁可不选**）。

**APK 内零预置凭据**，卡密和 key 全在设置页填。

已测：`python tests\test_tiku.py` → **18/18 通过**（含端点拼接、AI 拒收、阈值边界）。

---

## 7. 设备与验证

验证环境：一台 Android 16 真机（已 root 的 arm64 模拟器亦可）。

| 设备 | 用途 |
| --- | --- |
| Android 16 真机 | 带真实登录态，验完整流程。**卸载会丢登录态** |
| arm64 Android 8.1 模拟器 | 已 root，可随意卸载重装，用于快速回归 |

装包（换签名必须先卸载）：

```bash
adb -s <serial> install -r -g -t dist/学习通-KSN-7.0.6.apk
```

**验收四条**（来自 [qcxs 文档](https://github.com/qcxs/chaoxing)）：

```bash
adb logcat -d | grep 'encrypt-jni'                       # 应见「验证通过」
adb shell dumpsys window | grep mCurrentFocus           # 应停在正常页面，非 SplashActivity
adb shell dumpsys activity exit-info com.chaoxing.mobile # 无新的 EXIT_SELF
adb shell pidof com.chaoxing.mobile                     # 隔 12 秒再看，pid 不变
```

**验证注入**：进任意 H5 作业/考试页（`WebAppCommonViewer`），看
`adb logcat -b all -d -s KSN` 是否出现 `INJECT wv found url=` 与 `JSI kaKsnBridge attached`。

> 注意：`am start -a VIEW -p com.chaoxing.mobile` 会 `unable to resolve`
> （manifest 没有这个 intent filter），必须在 App 内导航进入。
>
> 日志缓冲很小，`logcat -d` 默认缓冲区几秒就被冲掉，务必用 `logcat -b all -d -s KSN`。

---

## 8. smali 版实施（已做，可复现）

```bash
python tools\smali_build.py            # 反编译 → 打 24 个补丁 → 回编到 work/patched
python build_all.py                    # 编 KSN dex + 把回编 dex 放回 + 对齐 + 签名
python tools\verify_apk.py             # 从成品 APK 反抽 dex 复查 23 项
python tools\smali_patch.py --check    # 只校验补丁（不打）
python tools\smali_patch.py --revert   # 从 .orig 还原
```

工具链（`work\tools\smali\`，已下好，不用联网）：`baksmali/smali 2.5.2` + dexlib2/util/guava/
jcommander/antlr-runtime/stringtemplate/jsr305。**注意**：这版 Maven 产物的 jar 里**没有**
Main-Class，必须 `java -cp <全部jar> org.jf.baksmali.Main`，`java -jar` 会报「没有主清单属性」。

### 8.1 补丁清单（`tools/smali_patch.py` 里 24 条，逐条带 why）

| ID | 位置 | 动作 |
| --- | --- | --- |
| A0 | `AppApplication.onCreate` | `KsnApp.boot(app)` 进程级一次性初始化 |
| A1 | `MainTabActivity.onCreate` | `KsnAttach.attach(a)` 液态玻璃底栏 + 常驻服务 |
| A2 | `AppSettingActivity.onCreate` | `KsnAttach.hookSettings(a)` |
| A3 | `GeneralSettingsActivity.onCreate` | `KsnAttach.hookSettings(a)` |
| A4 | `SettingsActivity.onCreate` | `KsnAttach.hookSettings(a)`（locals=0，只用 p0） |
| A5 | `AboutFragment.onViewCreated` | `KsnAttach.hookAboutView(v)`，**紧跟 invoke-super** |
| A6 | `WebAppViewerActivity.onCreate` | `KsnInject.start(ctx)`，子类 `WebAppCommonViewer` 一并覆盖 |
| B1 | `xsg` CLIENT_SNAPSHOT | `execute` 清空 |
| B2 | `rej` CLIENT_WEB_LIFECYCLE | `execute` + `onChanged` 都清空 |
| B3 | `bij` CLIENT_MONITOR_TOP_VIEW | `execute` 清空 |
| B4 | `mrf` CLIENT_SCREEN_MONITOR | `execute` 清空（截屏取证的启动开关） |
| B5 | `hy5$a` K/P | 前台/后台切换取证清空 |
| B6 | `lr2` CLIENT_LIMIT_KEYBOARD | `execute` 清空（`k` 只在此写 → 整条链断开） |
| B7 | `ky5` CLIENT_FACE_COLLECTION | `execute` 清空 |
| C1 | `opi.a` | `f()` 之后 `return-void`（留证书更新，去掉全部更新提示） |
| C2 | `SplashViewModel.a` | 返回 null → 走 App 自带无广告分支 |
| C3 | `ce2.N1` | 清空（不理会被踢下线） |
| C4 | `CourseListViewModel.<init>` | `0x1` → `0x2`（默认「我学的课」） |
| C5 | `CourseVideoPlayer` / `CourseDotRes` | 倍速/快进闸门恒 true，`isRollbackStatus` 恒 false |
| C6 | `zu4.J` | 设备标识换随机 UUID（一机多签） |

### 8.2 改 smali 时踩到的坑（脚本已内置处理）

1. **baksmali 输出是 CRLF**。所有行尾锚点必须容忍 `\r`，否则一条都匹配不上。
2. **`.end method` 可能紧贴上一行**（如 `.line 54.end method`）。插入/替换时要显式补换行。
3. **方法上的注解可能有多段**（`MethodParameters` 后面还跟着 `@Subscribe`）。
   解析方法头时空行不能当结束标志，否则 `replace_body` 会把 `@Subscribe` 一起吃掉 ——
   `rej.onChanged` 丢了它，EventBus 就不再订阅，脱控就只用了一半。
4. **清空带 `try/catch` 的方法必须连 `.catch` 一起删**，否则标签缺失编译失败。
5. **`@Protocol` 不是 `@JavascriptInterface`**。7.0.6 的桥类是 `@Protocol(name="CLIENT_XXX")`，
   qcxs 文档里「找 `@JavascriptInterface`」的判据在这版不成立（那是 6.x 的写法）。
6. **注入点的寄存器**：`SettingsActivity.onCreate` 是 `.registers 2`（locals=0），只能用 `p0`；
   `AboutFragment.onViewCreated` 的 View 在 `p1`，但 `p1` 中途会被 `move-result-object` 复用，
   所以必须插在 `invoke-super` 之后，不能插在方法尾部。

### 8.3 回编保真度（已验证）

`classes11.dex`：反编译 → 回编 → 再反编译，**9152 个 smali 文件逐个 SHA 相同**。
dex 文件字节不同（baksmali 重排了指令顺序/常量池，差异 10899 字节 / 12 MB），
但语义等价 —— 真机启动、签名校验、全部注入点、脱控点均正常，无 `VerifyError`。

### 替代路线：只做 Application 注入

保留 Application 注入（manifest 改 `android:name` → `com.ka.ksn.KsnBoot`，
manifest 见 `work\repack\AndroidManifest_ksn.xml`），但把**运行时类名匹配**换成更稳的方式：
或者干脆 Application 只做初始化，具体注入点用 smali 补——两者可以混用。
Application 注入的好处是**天然只有一个进程级入口**，不会像 resume 分发那样重复调用。

---

## 9. 真机实测记录（Android 16 真机，2026-12-03）

装包：`adb -s <serial> install -r -g -t dist\学习通-KSN-7.0.6.apk` → `Success`（同签名覆盖，登录态保留）

### 9.1 验收四条 —— 全过

| 项 | 结果 |
| --- | --- |
| 签名校验 | `E encrypt-jni: 验证通过` ✅ |
| 启动落点 | 直入 `MainTabActivity`，未卡 SplashActivity ✅ |
| exit-info | 只有 `reason=10 (USER REQUESTED) / FORCE STOP`（我自己 force-stop 造成的），**无 EXIT_SELF** ✅ |
| pid 稳定 | 32126 → 12 秒后仍是 32126 ✅ |

### 9.2 注入点逐项实测

| 注入点 | logcat 实证 |
| --- | --- |
| A0 | `I KSN-APP : boot done in 2ms (smali 版)` |
| A1 | `doAttach: glass tabBar ADDED host=DecorView barH=294 navH=56`<br>`glass tabBar built: 4 items (含 我)`<br>`switchTab → N via com.fanzhou.widget.FragmentTabHost` |
| A2 | `hookSettings: 已挂兜底 KSN 入口按钮(设置页右下角)` |
| A4 + A5 | `hookAboutView: 关 于 片 段 根 视 图 已 挂 接 ctx=com.chaoxing.mobile.settings.SettingsActivity` |
| A6 | `INJECT wv found url=https://m.chaoxing.com/v3/h5/searchbox`<br>`JSI kaKsnBridge attached`<br>`INJECT boot -> "ok len=85513"`<br>`DUMP {"kind":"net-hook","url":"fetch+XHR hooked"}` |

> `switchTab → 3` 这一条只在**玻璃底栏的点击回调**里，它能打出来就说明玻璃条确实建起来了
> 并且可点（原生底栏已经被替换）。截图 `work/shot_mine2.png` 也能看到圆角玻璃胶囊底栏。

**实测踩到的日志坑**：`logcat -d` 的默认缓冲区很小（这台机器只有 ~5700 行），
App 启动几秒就把它冲掉了，所以我一开始以为 `KsnAttach` 没跑。
正确做法是 `logcat -b all -d -s KSN`（all 缓冲区 + tag 过滤），或者先 `logcat -c` 再操作。
**PowerShell 重定向 `> file` 还会破坏 UTF-8 中文**，建议直接 `adb shell 'logcat -b all -d -s KSN'`。

### 9.3 考试脱控实测

在 H5 考试/作业页由页面下发的监考指令，App 侧已全部失效：
`CLIENT_SNAPSHOT` / `CLIENT_WEB_LIFECYCLE`（execute + onChanged）/ `CLIENT_MONITOR_TOP_VIEW` /
`CLIENT_SCREEN_MONITOR` / `CLIENT_LIMIT_KEYBOARD` / `CLIENT_FACE_COLLECTION` 的 `execute` 都被清空，
`hy5$a` 的前后台取证也清空。**验证方式**：静态（`tools/verify_apk.py` 从成品包反抽 dex 复查 23 项全过）
+ 真机（无 VerifyError/ClassNotFoundException/FATAL，页面功能正常）。

> ⚠️ 边界（照抄 ANTICHEAT.md）：强制交卷**不在客户端**，它是 H5 页面自己发的 XHR，
> 客户端只是取证方。所以「切屏不再被上报」能做到，「老师端看录像」做不到。

### 9.4 端到端实测：作业2「基于模型的协同过滤」（24 题）

课程「智能推荐算法与应用」，真机全流程跑通 —— 这是**注入层第一次验到「答完整份」**
（§9.2 的 A6 只验到「注入了」）。

```
WebAppCommonViewer → doHomeWork
  KsnInject 接上 kaKsnBridge
  → app.js 逐题：扫题 → 取答案 → 回填 → tempSave → 翻下一题
  → 24/24 全答（单选 12 + 判断/简答 12）
  → 每题 doNormalHomeWorkSubmit?tempSave=true 都返回
     {"msg":"success！","stuStatus":1,"status":true}
  → 停在 24/24「提交」，不自动交卷（交卷要手动 / 开自动交卷）
```

**过程中修掉一个真 bug（`responses` 模式视觉题被服务端拒）**：

```
Failed to deserialize the JSON body into the target type:
input: unknown variant `text`, expected one of `input_text`, `output_text`,
`input_image`, `input_file`, `refusal`
```

两种接入模式的内容块 schema 不同，`app.js` 的 `buildVisionContent` 按 chat 写死：

| 模式 | 文本块 | 图片块 |
| --- | --- | --- |
| `chat` | `{type:"text"}` | `{type:"image_url", image_url:{url:"data:..."}}` |
| `responses` | `{type:"input_text"}` | `{type:"input_image", image_url:"data:..."}` |

改成按 `CFG.mode` 产出后，含图的第 2/3 题一次通过（`filled 1/1`）。
Java 侧 `KsnAgnes.askWithImage` 本来就是对的，只补了注释。

> **第 18 / 20 题不用修**：页面标「简答题」，是**老师建题时题型选错了**
> （原题本意是判断题）。正确答案就是布尔，填进 textarea 后显示成「对」「错」是对的。
> 这属于原题数据问题，不是注入层的 bug。

**付费题库实测**（用户卡密，**只用于验证，未写入 APK**）：

| 题 | 结果 |
| --- | --- |
| PPT中将关联分为三类… | `hit`，`is_correct` 标出「随机关联」✓（`ai_generated=true` 但答案正确 → 复证 B8） |
| 中华人民共和国成立于哪一年 | `hit`，`is_correct` 标出「1949」✓（`ai_generated=false`） |

### 9.5 标题双击 暂停/继续

作业/考试页**双击页标题**（如「作业2 基于模型的协同过滤」）切换自动答题，
Toast 只显示「暂停」/「继续」两个词。

- 标题是原生 WebToolbar.getTitleView()，不在 WebView 里 → 手势挂在原生侧
- 暂停后**手动换题不会被自动答掉**（这是核心场景，已真机验证）
- 用双击而非按钮：不改学通标题栏外观、不占位

实现上有四个坑，改这块时必须一起考虑：

| 坑 | 现象 | 处理 |
| --- | --- | --- |
| pp.js 的 ksnOn 默认值 | 默认 	rue 时，暂停中换题的新 WebView 会先自己答一轮 | 默认改 alse，等原生每个 tick 放行 |
| 只推第一个 WebView | 原生日志打了暂停、页面照答 | 用 indAll() 推给**所有** WebView（学通池化） |
| 注入循环 600 次上限 | ≈15 分钟后循环停，暂停态失去来源 | 去掉上限，靠 orget() 释放 |
| 单个静态 sPaused | 多个作业页同时开时状态互相串 | 按 Activity 的 DecorView 记 |

### 9.6 回归测试

```bash
node tests\autofill_test.js     # 14/14
python tests\test_tiku.py       # 18/18
python tools\smali_patch.py --check   # 24/24
python tools\verify_apk.py           # 23/23
```

---

## 10. 合规

仅供学习与研究。遵守学习平台用户协议与学校规范，使用后果自负。
APK 内不含任何第三方密钥或卡密。
