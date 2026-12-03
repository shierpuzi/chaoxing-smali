<div align="center">

# 学习通 · 学习助手

> 注入「学习通」App 内部的研究型学习增强模块：**自动答题 · 自动提交 · 自动签到 · 熄屏后台保活 · GitHub 自更新**
>
> 真机免 Root · 官方 App 内运行 · 本地 AI 推理 · 无外挂脚本

</div>

<br>

<div align="center">

[![Stars](https://img.shields.io/github/stars/phamcucpqrwbbnposhmn96-ui/KSNStudy?label=Stars&style=for-the-badge&color=yellow)](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy/stargazers)
[![Forks](https://img.shields.io/github/forks/phamcucpqrwbbnposhmn96-ui/KSNStudy?label=Forks&style=for-the-badge&color=green)](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy/forks)
[![Watchers](https://img.shields.io/github/watchers/phamcucpqrwbbnposhmn96-ui/KSNStudy?label=Watch&style=for-the-badge&color=blue)](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy/watchers)
[![Issues](https://img.shields.io/github/issues/phamcucpqrwbbnposhmn96-ui/KSNStudy?label=Issues&style=for-the-badge&color=orange)](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy/issues)
[![License](https://img.shields.io/badge/License-MIT-blue?style=for-the-badge)](#许可)

</div>

<br>

<table>
<tr>
  <td align="center"><b>🖥️ 平台</b><br><sub>Android 7.0+ / arm64 & 32位</sub></td>
  <td align="center"><b>🔧 安装</b><br><sub>免 Root · 覆盖升级</sub></td>
  <td align="center"><b>🧠 推理</b><br><sub>本地引擎 + 可选自有接口</sub></td>
  <td align="center"><b>↻ 更新</b><br><sub>App 内 GitHub 一键</sub></td>
</tr>
</table>

<br>

<div align="center">

[📖 简介](#-简介) · [✨ 功能](#-功能特性) · [🚀 安装](#-安装) · [⚙️ 配置](#-配置你自己的-ai) · [🏗️ 架构](#-架构总览) · [📂 源码](#-源码结构) · [🔬 实现细节](#-实现细节源码级) · [📦 版本](#-版本与更新) · [❓ FAQ](#-常见问题) · [⚠️ 声明](#-免责声明) · [↑ 顶部](#)

</div>

---

## 📖 简介

本助手是一个**注入到「学习通」App 进程内部**的学习增强模块。它以「多一层 dex + 一层本地推理引擎」的形式挂在学通的 WebView 之上，接管**题目识别 → 答案生成 → 页面操作 → 签到流程**的整条链路。

和市面上"外挂脚本 / 模拟器 / 无障碍悬浮"方案的本质区别：

| 维度 | 外挂脚本 | 本助手 |
| --- | --- | --- |
| 运行位置 | 模拟器 / 独立 App / 无障碍服务 | 官方 App 进程内 |
| 账号 | 需要额外配置 | 复用官方账号与官方会话 |
| 行为等价 | 模拟点击，易被风控识别 | 等价于"自己作答"，行为路径真实 |
| 熄屏/后台 | 依赖系统，易断 | 前台服务 + 唤醒锁 + WebView 保活 |
| 更新 | 手动下载 | App 内 GitHub 一键自更新 |

> 全程在 App 内完成，**无需 Root、无需模拟器、无需第三方外挂**。

---

## ✨ 功能特性

| 能力 | 说明 |
| --- | --- |
| 📝 **自动答题** | 考试 / 作业 / 随堂练习逐题识别 → 生成答案 → 自动选择/填空；单选、多选、判断、简答、填空全覆盖 |
| ✅ **自动提交** | 逐题推进并交卷，可开关"链式进入下一套" |
| 🔁 **一题一转** | 答完"点一下、转一下"即进入下一题，消除连续多圈刷新 |
| 🖼️ **视觉答题** | 图片理解题自动附图走视觉模型；学习通图标自检；纯文本题走原生翻译（更快） |
| 🛡️ **考试脱控** | 截屏/小窗、切页/退出、息屏/切屏、WebView 失焦 均"脱敏不上报"；切屏/小窗/异常**不强制交卷** |
| 🌙 **熄屏后台保活** | 切后台 / 熄屏后答题与签到不停（前台服务 + 唤醒锁 + WebView 保活 + 定时重拉） |
| 📍 **自动签到** | 定位 / 签到码 / 人脸 / 手势 四类全支持；异地也能签（锁定坐标 + `mockData` 绕距离校验） |
| 🔑 **签到码自动获取** | 从 `signDetail` / 活动列表自动抓老师设的签到码；码一旦变了**自动感知 + 后台自动用它签**，不用手动看 |
| ➕ **首次 / 补签** | 首次签到、漏签补签；签到活动自动提醒（后台常驻 + 系统级通知） |
| 📊 **PPT / 随堂练习** | 随堂练习、PPT 类活动的自动应答与签到 |
| 🔐 **会话自愈** | 会话失效 / 风控拦截自动提醒，支持自动重登 |
| ↻ **GitHub 自更新** | App 内检测最新 release，直连优先 + 备用源兜底下载，自动安装 |
| 📚 **题库优先** | **免费库**（`cx.icodef.com`，不要卡密 / 不耗额度）+ **付费库卡密池**（`search.tikuhai.com`，多张卡自动换）+ 答案→选项智能映射；命中直接给答案（快 / 省模型 / 可离线），没命中才回落大模型。详见 [docs/TIKU.md](docs/TIKU.md) |
| 🎬 **视频刷课**（融合 xxt） | 学通课程视频任务点，按心跳上报进度到末尾（`ananas/status` + `multimedia/log` + MD5 签名），后台/熄屏继续 |
| 📊 **课程审计**（融合 xxt） | 汇总每门课视频任务点，"还差什么"一目了然；缺口（人脸/滑块/位置/未开放）明确标"需本人"，不伪装完成 |
| 📷 **二维码签到**（融合 xxt） | 刷新/解析教室大屏二维码 `enc` 完成二维码签到 |
| 🖼️ **拍照云盘签到**（融合 xxt） | 拍照上传超星云盘取 `objectId` 完成拍照签到 |
| 🚪 **签退**（融合 xxt） | 自动识别签退活动（activeType 74）并提交 |
| 🎛️ **可调** | 答题速度 慢/中/快；独立/连续上下文；温度、上下文窗口、推理档位 |

---

## 🚀 安装

```text
1. 下载最新 Release 的 APK（见下方"版本"，约 240 MB，需完整下完）
2. 允许「安装未知应用」（VIVO：设置 → 隐私/权限 → 允许安装未知应用）
3. 覆盖安装到「学习通」App（同签名升级，数据保留）
4. 打开学通 → 「关于」出现「学习通 · 学习助手」面板
5. 首次填入你自己的 AI 接口（见"配置"），即可开始
```

> 之后更新：**App 内「关于 → 检出 → 一键下载 + 安装」**，全程自动，登录态与配置保留。

---

## ⚙️ 配置你自己的 AI

本助手**不内置任何接口密钥**。请在 App 的「学习通助手」设置页填入**你自己合法持有**的 OpenAI 兼容接口：

| 字段 | 示例 | 说明 |
| --- | --- | --- |
| `endpoint` | `https://api.example.com/v1` | OpenAI 兼容 base URL |
| `apiKey` | `sk-your-key-here` | 你的 API Key（供应商格式） |
| `model` | `gpt-4o-mini` | 你的模型名（可选支持视觉的模型，图片题会自动附图） |

可调项：`contextWindow`、`maxTokens`、`temperature`、推理档位、独立/连续上下文。配置保存在 App 私有目录，**升级安装保留**；换机需重配。

> ⚠️ 只接入你自己有合法授权的 AI 服务。文档中的示例值均为占位符，**非真实凭据**。

---

## 🏗️ 架构总览

```mermaid
graph TD
  A[学通 WebView / H5 页面] -->|独占名 JS 桥| B[kaKsnBridge 原生桥]
  B --> C[注入引擎 classes14/15.dex<br>child-first 隔离加载]
  C --> D[题目识别 / 答案回填 / 提交]
  C --> E[本地推理引擎 lg.dex + libnativegauss.so]
  C --> F[可选: 你自己的 AI 接口]
  G[前台服务 MonitorService] -->|唤醒锁 + WebView onResume| C
  G -->|60s 循环| H[自动签到 / 签到提醒]
  I[GitHub 自更新器] -->|直连优先 + 备用源 + FileProvider| J[系统安装器]
```

---

## 📂 源码结构

```text
src/com/ka/ksn/           引擎源码 (16 个 .java)
  KsnInject               进程内注入 + WebView JSI/WebMsg 双桥 + 位掩码探针接桥
  KsnAgnes                AI 配置 / 答题编排 (题库优先 → 模型兜底 → 回填 → 提交)
  KsnTiku                 题库层 (免费库 + 付费卡密池 + 答案→选项映射)
  KsnSign / KsnSignPage   自动签到 / 签到页手势·滑块代画
  KsnMonitorService       前台服务 + CPU 唤醒锁 + 后台保活 + 签到循环
  KsnUpdater              GitHub 自更新 (直连优先下载 + 备用源 + FileProvider 安装)
  KsnSettingsActivity / KsnPanel / KsnGlassDock   设置 / 面板 / 液态玻璃 UI
  KsnOnboard              首次引导
  ...
src/assets/app.js         答题引擎脚本 (WebView 注入, 题目识别 / 回填 / 下一题)
docs/ANALYSIS.md          逆向分析笔记 (学习通 签到 / 考试 协议 + 脱控点)
docs/TIKU.md              题库层说明 (答案优先级 / 卡密池 / 答案映射 / 批格式假设)
```

> 引擎 dex / 原生库 / 构建产物**不入库**（体积大、含逆向产物），仅源码与文档公开；APK 走 [Releases](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy/releases)。

---

## 🔬 实现细节（源码级）

> 这部分公布"怎么做到的"。贴的是**真实关键代码**（敏感处已脱敏为注释），方便理解与二次开发。

### 1. 进程内注入：为什么能"长在"学通里

学通核心页面都是 **WebView（H5）**。把引擎编译成独立 dex 塞进 APK，用**隔离的 child-first `DexClassLoader`** 单独加载，避免与 App 自身的 R8 混淆类名冲突：

```java
// 自定义 child-first 加载器: kotlin/com.example 优先查自己 dex, 不再先问 App 的 parent
static class OwnDex extends DexClassLoader {
    private static boolean childFirst(String n) {
        return n.startsWith("kotlin") || n.startsWith("com.example") || n.startsWith("kotlinx");
    }
    @Override public synchronized Class<?> loadClass(String name, boolean resolve) {
        Class<?> c = findLoadedClass(name);
        if (c != null) return c;
        if (childFirst(name)) {
            try { return findClass(name); } catch (Throwable t) { /* fall through */ }
        }
        return super.loadClass(name, resolve);   // 其余走 ART 默认 (parent-first)
    }
}
```

然后遍历 View 树拿到每个 `WebView`，`addJavascriptInterface` 注册**独占名**的 JS 桥（`kaKsnBridge`，避免和学通自己的同名桥冲突被静默忽略）：

```java
if (!sJsAttached.contains(wv)) {
    wv.addJavascriptInterface(new KsnBridge(ctx), "kaKsnBridge");  // 独占名
    sJsAttached.add(wv);                                            // 去重守卫, 已注不重注
}
```

### 2. 接桥：从"转三圈"到"点一下转一下"（最深的一个坑）

`addJavascriptInterface` 只在**该 JS 上下文创建之后**才对那个页面可见。先加载的页面里 `window.kaKsnBridge` 是 `undefined`，桥"接不上"，注入脚本就会反复重刷 → 表现为"转三圈才走下一题"。

**修法：数字位掩码探针。** 用 `evaluateJavascript` 返回一个 0–3 的整数位掩码（bit0=页面就绪，bit1=桥可见），原生侧 `Integer.parseInt` 解析：

```java
// JS 侧: 返回位掩码, 不返回 JSON 字符串
wv.evaluateJavascript(
    "(function(){var s=0;var b=window.kaKsnBridge;" +
    "if(b&&(typeof b==='object'||typeof b==='function'))s|=2;" +   // 桥可见
    "if(document.readyState!=='loading')s|=1; return s;})()",
    v -> {
        int s = Integer.parseInt(v == null ? "0" : v.trim());
        boolean vis    = (s & 2) != 0;   // 桥可见 → 已接好, 不再刷 (不转圈)
        boolean loaded = (s & 1) != 0;
        if (vis) { sBridgeOk.add(wv); return; }
        if (!loaded) return;
        // 页面就绪但桥缺失 → 限频 3s 原地 reload 一次接上
    });
```

> ⚠️ 关键教训：`evaluateJavascript` 的回调返回值是 **JSON 编码的字符串**（带外层引号），所以**不能用 `JSON.stringify` + `JSONArray` 解析**（必炸）；改返回**纯数字**最稳。

### 3. 双桥 + 机型适配

- **JSI 桥**（`addJavascriptInterface`，上面）+ **WebMessage 桥**（`addWebMessageListener`，`ksnmsg`）。
- 部分机型（如 VIVO）没有 `addWebMessageListener`：助手**反射探测方法是否存在**，缺了自动退化为 JSI 单桥，并打印「此机二路桥不可用」。
- 设置页提供「双桥监测 + 重建双桥」按钮，桥挂了可手动重建。

### 4. 本地 AI 推理：答案从哪来

App 内置本地推理引擎，答案在 App 内生成，题目文本不出 App：

```text
assets/ksn/lg.dex          推理引擎
assets/ksn/ks-stdlib.dex  运行库
lib/arm64-v8a & armeabi-v7a/libnativegauss.so   原生层
```

可选接你自己的 OpenAI 兼容接口；支持独立/连续上下文、`temperature`、推理档位；图片题自动附图。

### 5. 自动答题 + 提交 + 一题一转

注入脚本在页面里**识别题目 DOM**，逐题取题 → 调 AI → 回填（选择点选、填空写入）→ 触发「下一题/交卷」；结合位掩码探针做到"一题一转"。交卷后可**链式**进入下一套（`auto.chain`，默认关）。

### 6. 熄屏/后台保活：为什么切后台不停

三个机制叠加：

```java
// 前台服务: 系统不易杀
KsnMonitorService.start(this);

// CPU 唤醒锁: CPU 不睡, 尽力不让学通被挂起
PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "KSN_KEEPALIVE");
wakeLock.acquire(12 * 60 * 60 * 1000L);   // 12h 封顶防死锁

// WebView 保活: 每个 tick 调 onResume, 后台 H5 与桥保持活着
wv.onResume();

// 10 分钟 AlarmManager 重拉: 万一服务被清, 定时重新拉起
```

### 7. 自动签到 + 签到提醒

后台 **60s 签到循环**，能签的自动签（`signAll`），并区分状态发通知（限频，不刷屏）：

```text
签到成功        → 通知「签到完成」
待处理(手势/滑块) → 自动打开签到页代画完成, 或提示
会话失效/风控     → 提示「重新登录学通后自动重签」
```

定位签到、锁定位置、补签、验证码自动识别均可开关。

### 8. GitHub 自更新：下载 + 安装全链路

这条链路踩了不少坑，逐一公布：

```java
// 1) 检测: 拉 releases/latest, 按数字段比版本 (避免 "10" < "9" 的字符串坑)
Release r = fetchLatest(DEF_REPO);
int cmp = cmpVer(r.tag, localVersion(ctx));

// 2) 下载: 优先 GitHub 官网直连; 60s 无数据自动切备用源; 按总大小校验, 不截断
String[] urls = { direct, fallback1 + direct, fallback2 + direct, ... };
for (String u : urls) {
    conn.setConnectTimeout(20000); conn.setReadTimeout(60000);  // 60s 无数据 → 换源
    // ... 读满; total>0 且 tot!=total → 换源; 成功 return
}

// 3) 完整性兜底: 扫 APK 尾部 EOCD 魔数 (PK\x05\x06), 截断包直接拦下
if (!apkLooksWhole(dst)) return "安装包不完整, 请重新下载";

// 4) 安装: 拷一份到外部区, 用 FileProvider 取"编码正确"的 content:// URI
Object uriObj = FileProvider.getUriForFile(ctx, "com.chaoxing.mobile.appFileProvider", share);
String uri = String.valueOf(uriObj);   // ← 返回的是 Uri 对象, 必须 toString(), 不能强转 String
startActivity(new Intent(Intent.ACTION_VIEW)
        .setDataAndType(Uri.parse(uri), "application/vnd.android.package-archive")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
```

> ⚠️ 关键坑：`FileProvider.getUriForFile` 返回 **`Uri` 对象**，强转 `String` 会 `ClassCastException` → 拿到的 URI 编码不对 → 安装器报「解析软件包时出现问题 / 安装包不存在」。用 `Uri.toString()` 才正确。

### 9. 考试脱控：为什么截屏 / 切屏 / 熄屏不被发现

学通自带一套**考试反作弊**：检测小窗/快照、切页/退出、息屏/切屏、WebView 失焦，命中就**上报异常 + 可能强制交卷**。助手在**学通 App 的 smali 层**把这几个检测点"置空/脱敏"（不是删功能，是让"切屏/小窗"不再被当成作弊）：

| 检测点 | 处理 |
| --- | --- |
| `CLIENT_SNAPSHOT`（小窗/快照 handler） | 置空 → 不报"你截屏了/开小窗了" |
| `CLIENT_WEB_LIFECYCLE`（切页/退出 handler） | 置空 → 不报"你切走了" |
| 监控 service 的 息屏/切屏/小窗 轮询 | 置空 → 熄屏/切屏不触发 |
| WebView 失焦上报（`focusPin` 贴屏脱敏） | 页内把 focus/visibility 钉死，不报切屏 |
| 强制交卷 | 切屏/小窗/异常**不**触发交卷；只有你开「自动交卷」或手动手势才交 |

> 结果：你可以**截屏、切屏、熄屏、开小窗**，学通那边"看不见"，不会上报异常、不会强制交卷。

### 10. 自动签到：签到码 / 人脸 / 异地 / 自动获取码

签到走学通登录 cookie 调官方接口，四类方式全支持，核心在 `KsnSign`：

```text
活动列表   v2/apis/active/student/activelist?fid=0
提交签到   pptSign/stuSignajax   (courseId/classId/activePrimaryId/uid + 纬度/经度/地址 + mockData)
签到码     widget/sign/pcStuSignController/checkSignCode
人脸       v2/apis/sign/collectionfilephotoEnc + pptSign/check-face-result
```

- **定位签到（异地可用）**：地图选点 → **锁定坐标**（不读系统实时 GPS）→ 签到时用锁定坐标，并内嵌 `mockData={"strategy":0,"probability":-1}` 绕过距离校验 → 不在学校也能签。
- **签到码 · 自动获取**：`fetchSignCodeFromList` 先扫活动列表里的码字段（`randomCode/signCode/signCodeText/...`），扫不到再逐条 `signDetail` 取；**老师每次重设的码会自动感知**——码一变化就发系统通知、后台自动用它签，你不用手动看码。
- **人脸签到**：人脸照先**存进 App 本地**（多候选，可选哪张上传），签到时取最新一张自动上传。
- **手势签到**：`KsnSignPage` 打开签到页自动**代画**滑块/手势轨迹（3 分钟节流）。
- **首次 / 补签**：漏签活动自动补，首次签到自动处理。

### 11. 视觉答题（图片题）

- 答案源优先级：**原生题目翻译（快）→ 图片理解题才走视觉模型（模型自带视觉）→ 实在解不到就兜底填"最可能项"，绝不留白**。
- 视觉题会自动把题目图片 base64 附图；带**学习通图标自检**（确认图里是学通界面才走视觉），避免误判。

<details>
<summary>📂 深挖：为什么之前"卡 0%"</summary>

下载源有时不返回 `Content-Length`（`total = -1`），百分比 `done / total` 算不出 → 永远 0%。
修法：用 GitHub API 返回的 **asset 真实大小**当分母：

```java
long t = total > 0 ? total : release.size;   // 源没报总大小 → 用 API 的 asset size
int  p = t   > 0 ? (int)(100L * done / t) : 0;
```

</details>

<details>
<summary>📂 深挖：child-first 加载器的取舍</summary>

ART 对 dex 内部类引用走的是**定义它的加载器**。必须让那个 `DexClassLoader` 本身对 `kotlin`/`com.example` 优先查自己 dex，而不是先问 App 的 R8 parent，否则混淆类名会互相覆盖。其余类仍走默认 parent-first，避免和框架/系统类冲突。

</details>

---

### 12. 题库优先：免费库 + 付费卡密池（`KsnTiku`）

答题管线在调大模型**之前**先查题库，命中就直接回填。答案优先级是硬规则：

```text
免费库 cx.icodef.com  →  付费库 search.tikuhai.com 收录答案  →  (平台 AI 答案: 默认拒收)  →  大模型兜底
```

- **免费库**：`POST /wyn-nb?v=4`，只发题干。`code==1` 才算命中（`-1` 的 `data` 是一句劝学广告，
  **绝不能当答案**）；服务端限 **1 并发**，所以静态锁 + 1.2s 最小间隔串行，`-2` 流控退避重试。
  `Authorization` 空串会被服务端拒 —— 没填 key 就不发这个头。
- **付费库**：卡密只能放 `X-Consumer-Token`（填 `X-Channel-Key` 或 `Bearer` 都必然 401）。
- **卡密池**：从前往后用，撞到 401/402/`UNAUTHORIZED_CONSUMER`/`UNAUTHORIZED_CHANNEL`/
  `INSUFFICIENT_BALANCE`/`billing_result=exhausted` → 标记这张废掉，自动换下一张**重发同一请求**；
  全池废了才熔断（转模型），`reset()` 复位。
- **必须拒收平台 AI 答案**：`data.ai_generated==true` 实测会答错。注意 AI 兜底**也带 `asset_id`**，
  不能拿「有没有 asset_id」判断。
- **答案→选项**：支持字母（`A`/`AC`）、判断题真值（`对/√/T/true`）、选项正文相似度（编辑距离，
  阈值 85 分，折算归一化后比对）。**低于阈值宁可不选，也不选错**。
- 部分命中 → 剩余题交模型合并；**全 miss → 纯模型，行为与没有题库层时完全一致**。

> APK 内**不预置任何卡密**，全在设置页自填、只存本机。细节见 [docs/TIKU.md](docs/TIKU.md)。

### 13. 融合 xxt-sign：签到增强 / 二维码 / 拍照 / 签退

参考 [oines/xxt-sign-android](https://github.com/oines/xxt-sign-android)（纯协议多账号签到助手）的思路，把可复用的部分**嫁接到 KSN 注入的官方会话上**（不采用它的"独立登录"，保留 KSN 的脱控/官方会话/后台保活）：

- **二维码 / 拍照云盘 / 签退**（`KsnSign`）：`refreshQRCode` 拿二维码 `enc`；超星云盘 `pan-yz` 上传拍照取 `objectId`；`activeType 74` 活动提交签退。
- **缺口不算失败**：人脸/滑块/位置/未开放章节 明确标"需本人"，不伪装完成（对齐 xxt 的验收原则）。
- 视频刷课 / 课程审计（原 `KsnVideo`）与当时的题库层一起被上游移除；题库层已按新接口重做（见 §12）。

> 题库 / 签到增强全部**默认关闭或按需开启**，不开就不改变任何现有答题/签到行为；开启后走学通会话 + 学通官方协议。

---

## 📦 版本与更新

- **获取最新**：[Releases（保留历史版本）](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy/releases/latest)
- **App 内更新**：「关于 → 检出」自动拉取最新、对比本机版本、一键下载 + 安装。
- 版本号形如 `6.7.2.172`（`versionCode` 递增），更新器按数字段比较。

<details>
<summary>📜 更新日志（近期）</summary>

### 6.7.2.173
- **题 库 层 重 做**（`KsnTiku` 新 建）：免 费 库（`cx.icodef.com`，不 要 卡 密、不 耗 额 度）
  + 付 费 库 卡 密 池（`search.tikuhai.com`，多 张 卡 自 动 换 卡 重 发）。答 案 优 先 级:
  免 费 库 → 付 费 库 收 录 答 案 → (平 台 AI 答 案 **默 认 拒 收**) → 大 模 型 兜 底。
- **设 置 页 新 增「题 库」卡 片**：题 库 优 先 / 免 费 库 开 关 + key / 付 费 端 点 + 卡 密 池（多 行）/
  超 时 / **测 试 题 库 连 接**（逐 张 试 卡）/ 复 位 熔 断。**APK 不 预 置 任 何 卡 密**，全 自 填、只 存 本 机。
- **答 案 → 选 项 映 射 加 强**：字 母（`A`/`AC`）、判 断 真 值（`对/√/T/true`、`错/×/F/false`）、
  图 片 选 项 按 src/md5 相 等、选 项 正 文 编 辑 距 离 相 似 度（阈 值 85 分）。
  **低 于 阈 值 宁 可 不 选，也 不 选 错**。
- **全 miss 行 为 不 变**：题 库 全 没 命 中 / 关 掉 时 仍 走 原 来 的 纯 模 型 路 径（同 一 次 调 用、
  同 一 个 入 参、同 样 返 回）。部 分 命 中 才 把 剩 余 题 交 模 型 合 并。
- 保 留 164–172 全 部。

### 6.7.2.172
- **判 断 题/简 答 题 修 复**：简 答 长 段 落 (>400 字) 以 前 被 跳 过 不 填，现 富 文 本 编 辑 器 (textarea/contenteditable/.edui) 整 段 填；
  修 「填 到 外 层 容 器 不 填 内 层」；判 断 题 自 定 义 图 标 (√/×) 新 增 精 确 文 本 兜 底 点 中。15 种 题 面 jsdom 全 验。
- 若 仍 填 不 上: 开 一 道 看 logcat `blankdom`/`quzdom` 发 我 → 下 版 写 死 selector。保 留 164–171 全 部。

### 6.7.2.171
- **联 网 搜 索**：新 开 关 「联 网 搜 索」，开 则 答 题 让 模 型 搜 网 佐 证（提 高 时 事/数 据 题 正 确 率）；
  「搜 索 工 具 名」可 自 定（默 认 web_search）；「检 测 模 型 支 不 支 持 联 网 搜 索」按 钮 一 键 探 测。
- **思 考 档 位 真 正 生 效**：修 「切 档 位 不 生 效」——你 明 选 的 low/medium/high/max 直 接 按 它 发（不 被 深 度 思 考 开 关 卡）；
  responses 模 式 也 补 发 了 reasoning；设 置 页 显 示 实 际 生 效 档 位。
- **章 节 测 验**：补 「完 成/完 成 测 验/结 束」等 提 交/交 卷 按 钮 识 别；仍 答 不 了 就 看 logcat `chaptestdom` 发 我。
- 保 留 164–170 全 部（题 库 任 意 GET/POST、题 库 部 分 命 中 模 型 兜 底、章 节 测 验 识 别 放 宽、总 停 用、消 息、判 断/填 空、动 态 签 到 码、定 位 真 GPS）。

### 6.7.2.170
- **修 题 库 通了 但 没 答 题**：题 库 部 分 命 中 时，没 被 题 库 收 录 的 题 以 前 会 空 着（模 型 被 跳 过），
  现 改 为 **模 型 兜 底**（题 库 优 先、空 则 模 型 合 并）；全 答 上 则 不 花 模 型；全 miss 落 模 型。
  配 「题 库 优 先」开 关 才 在 答 题 时 走 题 库；看 logcat `题 库 命 中 X/N` 判 断 是 不 是 题 库 没 收 录 那 批 题。
- 保 留 164–169 全 部。

### 6.7.2.169
- **章 节 测 验 识 别 放 宽**：接 桥 门 控 补 齐 + 单 题 章 节 测 验 识 别 + 新 增 `chaptestdom` 自 诊 断 dump，
  解 决 「章 节 里 的 章 节 测 验 无 法 识 别」；若 你 那 种 还 答 不 了, 开 一 道 看 logcat 的 `chaptestdom` 发 我 即 可 写 死。
- 保 留 164–168 全 部（题 库 任 意 GET/POST、总 停 用、消 息 不 同 步、判 断/填 空、动 态 签 到 码、定 位 真 GPS）。

### 6.7.2.168
- **题库 任 意 可 插**：题 库 端 点 不 再 绑 死 学 习 通，学 习 通/自 建/第 三 方 题 库 接 口 都 可 填；
  新 增 **POST(JSON)** 请 求 方 式（很 多 自 建/第 三 方 题 库 只 收 POST）：设 置 开 关 「题 库 用 POST(JSON body)」，开 则 发
  `POST {question,type,token}` + `Bearer <key>`，不 开 维 持 默 认 GET；测 试 连 接 按 钮 同 步 走 你 选 的 方 式。
- 题 库 token 只 存 本 机，APK 不 预 置 凭 据；保 留 164–167 全 部（总 停 用/消 息/判 断 radio/填 空 编 辑 器 型/动 态 签 到 码/定 位 真 GPS）。

### 6.7.2.167
- **填空补编辑器型**：填空答案现在也填进 `textarea` / `contenteditable` 富文本编辑器（学习通部分填空用的是可编辑 div，旧版只认普通 `input` 填不进）；`setNativeValue` 统一触发 `input`+`change` 事件，交卷前不丢值。
- **判断/填空 全形状自验**：本地用 jsdom 把已实现的 9 种题面逐一跑通（判断 orichoice/√×按钮/radio、填空 单框/双框/textarea/contenteditable），确认不空翻不跳题。
- 在 164–166 之上（总停用、消息不同步、判断 radio、DOM 自诊、题库、动态签到码、定位真 GPS 回退 全部保留）。

### 6.7.2.166
- **判断题**：补上 radio/checkbox 型（学习通有时对/错是两个 radio，之前点不中会跳过）；填空题填可见输入并触发提交。
- **填空/判断 DOM 自诊**：无选项页自动把「有哪些输入框/选项、class 是什么、可见与否」dump 到 logcat（`blankdom`/`quzdom`），便于精确定位某题填不进的原因。

### 6.7.2.165
- 补 164 漏：题页 URL 补全（考试/测验页 `exam-ans`/`onlineexam`/`examin`/`examdo`/`answerQuestion`/`workdo`/重考）→ 这些页恢复接桥能答，消息/首页/收件箱仍不强刷。

### 6.7.2.164
- **自动答题/翻页「总停用」一键关**：设置 → KSN → 总停用，开了全停（答题/翻页/交卷/后台自动），持久化；修掉「桥重连立刻补答」不认分科开关的漏。
- **消息不同步修复**：接桥刷新只对「题目/考试/作业」页做，不再刷 消息/首页/收件箱 的 webview（之前强刷会打断学习通自己的消息轮询）。
- **签到「风控/网络波动」误报**：活动接口 500/无可签 时静默重试，不再弹「会话受限」；只有真没登录才提示一次。

### 6.7.2.160
- **题库**：接入学习通题库协议（命中即用题库答案，没命中才落模型）；设置页加「测试题库连接」。
- **讨论题**：AI 可答；进考试/随堂/作业 弹「截止时间」提醒（不静默，按类 30 分钟去重不刷屏）。
- **作业/考试接桥**：桥没接上就原地刷新接桥，能正常作答。
- **翻页门控**：真把答案填上才翻下一题，填不上停本页重试，不空翻不跳题。
- **不再频繁弹窗**：通知系统层「同类 30 分钟」去重，页面刷新也不再重复弹。
- **动态签到码**：自动取老师当前码立即签；刷新时告知新码；取不到码提示抓码/手输。
- **签到体验**：没检测到可签活动完全不弹；会话不再误报「未登录/风控」（用当前登录态签，读到即自动重签）；定位签到签不成自动换真实 GPS。

### 早期
- **更新下载**：优先 GitHub 官网直连；大文件挂住 60s 自动切备用源；按真实大小校验；进度百分比不再卡 0%。
- **修复「安装包不存在 / 解析软件包时出现问题」**：`FileProvider` 返回 `Uri` 需 `toString()`，取编码正确的 `content://`；下载完另拷外部区共享。
- **答题"一题一转"**：位掩码探针接桥，消除连续多圈刷新；考试/作业/随堂练习一致。
- **熄屏/后台保活**：前台服务 + CPU 唤醒锁 + WebView `onResume` + 定时重拉，切后台不停。
- **自动签到 + 签到提醒 + 补签/代画**；会话失效自动提醒重登。

</details>

---

## ❓ 常见问题

<details>
<summary><b>会被封号 / 触发风控吗？</b></summary>

助手用你的官方账号、官方会话在官方 App 内作答，行为等价于手动作答；会话被风控会自动提醒重登。**请自控节奏（速度档位设"慢"），使用后果自负。**

</details>

<details>
<summary><b>为什么下不动 / 一直 0%？</b></summary>

国内网络下约 240 MB 大文件直连 CDN 可能慢或挂。助手会自动切备用源，且进度百分比按真实大小显示。请**完整下完**再安装。

</details>

<details>
<summary><b>换机 / 重装要重配吗？</b></summary>

配置在 App 私有目录，**升级安装保留**；全新安装需重填 AI 接口。

</details>

<details>
<summary><b>提示"二路桥不可用"？</b></summary>

部分机型无 `addWebMessageListener`，助手自动退化为 JSI 单桥，功能不受影响。

</details>

---

## 🤝 贡献 / 许可 / 致谢

- 欢迎提 Issue / PR。
- 本仓库默认采用 **MIT License**（见[许可](#许可)）。
- 致谢：学通的 H5 页面结构；本地推理引擎与相关开源工作。

## 许可

MIT —— 详见仓库 `LICENSE`。

## ⚠️ 免责声明

本项目仅供**学习与研究**。请遵守你所使用学习平台的用户协议与学校/单位规范；自动答题、自动签到等行为的使用后果由**使用者自行承担**。

**不内置任何第三方接口密钥**；请仅接入你自己持有合法授权的 AI 服务。

<br>

<div align="center">

<sub>Made with ❤️ by the 学习通 · 学习助手 team</sub>

[⭐ 如果有帮助，欢迎 Star 支持一下](https://github.com/phamcucpqrwbbnposhmn96-ui/KSNStudy) · [↑ 返回顶部](#)

</div>
