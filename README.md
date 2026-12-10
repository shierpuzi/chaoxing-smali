# 学习通 7.0.6 · smali 注入版

> 在「学习通」7.0.6 脱壳重打包的基础上，**改动 smali** 注入 KSN 增强框架，
> 落地考试脱控（可开关）、结构化日志与一批客户端修复。
>
> **本仓库只含源码与构建脚本，不含 APK / dex / so / 逆向产物。**

---

## 内容

| 目录 / 文件 | 内容 |
| --- | --- |
| `KSNStudy/` | KSN 框架源码（20 个 Java + `app.js` 答题引擎） |
| `KSNStudy/src/com/ka/ksn/KsnLog.java` | 结构化日志内核（JSONL + 轮转 + 崩溃链 + 脱敏 + 诊断包导出） |
| `tools/smali_patch.py` | **24 处 smali 补丁**的声明式定义（幂等、可 revert、自带校验） |
| `tools/smali_build.py` | 反编译 → 打补丁 → 回编，只处理 classes8/9/10/11 |
| `tools/verify_apk.py` | 从成品 APK 反抽 dex 复查 29 项断言 |
| `tools/build_apk.py` | 往脱壳基底包注入 dex/assets/so，保留原压缩方式 |
| `tools/axml_add_ksn.py` | 往二进制 manifest 追加 KSN 组件声明 |
| `tools/analyze_ksnlog.py` | 日志分析器（按会话/操作/时间窗切片，`--md` 出报告） |
| `tools/fix_cjk_spacing.py` | 界面中文空格清理（词法级，保留中英之间的一个空格） |
| `build_all.py` | 一键构建 |
| `docs/日志开发/` | 日志机制的设计与实施文档（6 篇，见下） |
| `HANDOVER.md` | 交接手记：踩过的坑、真机实测记录 |
| `ORIGINAL-BUGS.md` | 17 条真机实测缺陷档案 |
| `HANDOFF-observations.md` | 另一会话（零 smali 版）的对照观察 |
| `tests/` | 回归测试（见「测试」一节） |

### `docs/日志开发/` 文档

| 文档 | 内容 |
| --- | --- |
| `1-适配方案.md` | 自足的施工图：类签名、事件目录、脱敏表、导出布局、UI 清单 |
| `2-现状体检.md` | 事实底座，全部带 `文件:行` |
| `3-实施计划.md` | 工单与验收（含实施中的修正与遗留项） |
| `4-界面空格清理方案.md` | 三张清单 + 正则专项 + 测试冲突分析 |
| `5-真机测试流程.md` | 照着操作的验收流程 |
| `6-实施总结.md` | 结项总结与已知遗留 |

## 补丁分组

共 24 处：**A 组 7 · B 组 9 · C 组 8**。

**A 组 · KSN 注入点**（在 `onCreate` 里插 `invoke-static`）

| 位置 | 动作 |
| --- | --- |
| `AppApplication.onCreate` | `KsnApp.boot()` 进程级初始化（日志最先启动） |
| `MainTabActivity.onCreate` | `KsnAttach.attach()` 液态玻璃底栏 |
| `AppSettingActivity` / `GeneralSettingsActivity` / `SettingsActivity` | `KsnAttach.hookSettings()` |
| `AboutFragment.onViewCreated` | `KsnAttach.hookAboutView()` |
| `WebAppViewerActivity.onCreate` | `KsnInject.start()` 注入答题引擎 |

**B 组 · 考试脱控（9 处，运行时开关控制，默认全关）**

> **实现方式**：不再是「编译期把方法体清空成 `return-void`」，而是在方法开头插入
> `KsnConfig.examGuardOn()` 判断 —— 开关开 → 提前 return（脱控生效）；
> 开关关 → 继续执行原生逻辑（等于没打这个补丁）。
> 这样同一个包既能脱控也能不脱控，用户自己决定。

覆盖：`CLIENT_SNAPSHOT`（截屏/小窗）/ `CLIENT_WEB_LIFECYCLE`（execute + onChanged，切页退出）/
`CLIENT_MONITOR_TOP_VIEW`（悬浮窗检测）/ `CLIENT_SCREEN_MONITOR`（定时截屏取证）/
`CLIENT_LIMIT_KEYBOARD`（键盘锁）/ `CLIENT_FACE_COLLECTION`（人脸抓拍）/ `hy5$a` 前后台取证。

**C 组 · 客户端修复**（参考 qcxs 文档逐条落地）

去开屏广告、去更新提示、不理会被踢下线、默认「我学的课」、
视频可快进/倍速、`isRollbackStatus` 恒 false、设备标识随机化。

## 日志与诊断

`KsnLog` 输出 JSONL：`ts / up_ms / pid / tid / session / ver / vc / level / module / event / op / page / msg / data / err`。

- **自动采集**：分模块（`web.*` / `tiku.*` / `model.*` / `page.*` / `bridge.*` / `net.*` / `log.*`）
- **手动导出**：设置页 →「日志与诊断」→ 一键导出诊断包（zip 含日志 + 环境 + 最近操作），长按可附加说明
- **脱敏**：手机号、长数字、路径、token、账号类字段统一打码；题干/答案原文默认不落盘
- **崩溃链**：包装宿主原有的 `Thread.setDefaultUncaughtExceptionHandler`，记完仍在 `finally` 里透传
- **轮转**：按大小切分，`.running` 存活标记（Android 从不调用 `onTerminate`，所以是近似信号，
  权威信号是 `crash.uncaught`）

日志重点覆盖**自动作业**与**自动考试**两条链路。

## 用法

```bash
python tools/smali_build.py     # 反编译 → 打补丁 → 回编（含幂等与校验）
python build_all.py             # 编 dex + 组装 + 对齐 + 签名
python tools/verify_apk.py      # 从成品包复查 29 项断言

python tools/analyze_ksnlog.py <诊断包.zip> --md    # 分析导出的诊断包
```

依赖：`baksmali`/`smali` 2.5.2、Android SDK build-tools、Python 3.8+、Node。
构建需要自备脱壳基底包（本仓库不提供）。

## 测试

| 测试 | 通过 | 覆盖 |
| --- | --- | --- |
| `tests/exam_fix_test.js` | 79 / 79 | 考试页选项识别、点击绑定、多选拆分 |
| `tests/autofill_test.js` | 14 / 14 | 作业页选项填充 |
| `tests/test_tiku.py` | 32 / 32 | 题库三级兜底、题型映射、模糊结果过滤 |
| `tests/test_fuzzy_junk.py` | 24 / 24 | 模糊搜索垃圾串判定 |
| `tests/test_ksnlog.py` | 31 / 31 | 日志内核（javac 编出真实字节码后用 JVM 反射跑） |
| `tests/test_cjk_spacing.py` | 79 / 79 | 界面空格清理（含 9 处功能正则） |

```bash
node tests/exam_fix_test.js
node tests/autofill_test.js
python -X utf8 tests/test_tiku.py
python -X utf8 tests/test_fuzzy_junk.py
python -X utf8 tests/test_ksnlog.py
python -X utf8 tests/test_cjk_spacing.py

# 题库付费接口探针（需自备卡密，不设则自动跳过）
TIKUHAI_KEYS='你的卡密' python tests/probe_paid_source.py
TIKUHAI_KEYS='你的卡密' python tests/probe_wrong_answers.py   # 排查「填错答案」用
```

## 设置页

分区：双桥监测 / 模型 / 题库 / 自动答题 / **考试脱控（默认全关）** / 签到 / 自动重登 / 后台保护 / 日志与诊断。

**考试脱控**四项默认全部关闭，按需单独打开：

| 开关 | 作用 |
| --- | --- |
| 去掉自己的水印（姓名+学号） | 只动水印 DOM |
| 切屏脱敏 | 钉死 `focus`/`visibility`，不报切屏 |
| 拦监考轮询与上报 | `CLIENT_*` 指令 / `ChaoxingMonitor` |
| 隐藏异常提示弹窗 | 异常脚本 / 检测异常 / 切屏提示 |
| 原生层脱控 | 对应 B 组 9 个 smali 补丁（截屏/切屏取证/人脸抓拍/键盘锁） |

关着的时候脚本完全不动那些元素和接口，不会留下多余痕迹。

## 自定义

答题页**双击标题**可暂停/继续自动答题，Toast 提示「暂停」/「继续」。
暂停后手动换题也不会被自动答掉。

---

## 致谢

本项目站在几个开源工作的肩上，特此致谢。

### 脱壳与重打包思路

[**qcxs/chaoxing**](https://github.com/qcxs/chaoxing) —— 学习通 6.7.2 ~ 7.0.6 的修改教程与
可复现重打包脚本（`repack.py` / `axml_patch.py` / `scan_shell_exit.py`）。
本项目**脱壳与修复流程**（壳清理、manifest 修补、签名校验绕过、保持压缩方式）
全部来自这份文档与脚本；考试脱控的定位方法、去广告/去更新/视频快进等改法也都参考了它。
没有这份资料，7.0.6 的脱壳重打包根本无从下手。

### KSN 框架源码

[**phamcucpqrwbbnposhmn96-ui/KSNStudy**](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy)
—— KSN 注入框架的**原始上游**。截至本文撰写时该仓库已无法访问（删库），
本项目所用源码转存自下面两个 fork：

- [xiaosai08/KSNStudy](https://github.com/xiaosai08/KSNStudy)
- [xiaobo121388/KSNStudy](https://github.com/xiaobo121388/KSNStudy)

原始作者署名 `KASINWAVL <phamcucpqrwbbnposhmn96@gmail.com>`（见上游 git 历史）。
KSN 的核心设计——WebView 双桥注入、位掩码探针接桥、液态玻璃底栏、
前台服务保活、GitHub 自更新、签到协议——都是原作者的工作。

### 其他

- [Liquid-Glass-Android](https://github.com/QWEA0/Liquid-Glass-Android) —— 液态玻璃底栏 UI 库
- [oines/xxt-sign-android](https://github.com/oines/xxt-sign-android) —— 题库/刷课/签到协议思路参考
- `baksmali` / `smali`（Ben Gruver / JesusFreke）—— dex 反编译与回编

### 本项目在其上新增或修改的部分

- **结构化日志机制**：`KsnLog` 内核 + 双侧埋点 + 诊断包导出 + 日志分析器 + 设置页 UI
- **24 处 smali 补丁**与对应工具链（声明式、幂等、可 revert、自带 29 项成品校验）
- **考试脱控改为运行时开关**，默认全关；页内 JS 与水印项拆分独立控制
- **题库取答案算法**：从「取第一条」改为「题干相关性闸门 + 加权投票」，
  修掉「填了另一道题的答案」这类错答
- **选项点击链路**：三层点击（原生注入 → 合成 TouchEvent → MouseEvent）+ 点击后回读校验
- **界面中文空格清理**：1622 处，9 处功能正则改为空格容忍
- 标题双击暂停、`ORIGINAL-BUGS.md` 里记录的若干修复

---

## 声明

仅供学习与研究。请遵守所使用学习平台的用户协议与学校/单位规范，
**使用后果自负**。本仓库不含任何第三方密钥、卡密或账号信息；
填写凭据请走 App 内设置页或环境变量，不要提交到仓库。

历史提交已做过隐私清理（设备号/账号/卡密/课程 ID 等已替换为占位符），
但**已公开过的凭据应视为泄露**——如曾把卡密写进本仓库，请直接作废换新。
