# 零 smali 改动版 · 分发器逐分支测试

原仓库靠在学通 smali 里插调用点，是作者逐个测过的。
本融合版改成了 `KsnApp.KsnLifecycle.onActivityResumed` 运行时分发，
所以**每个分支都必须单独验证**，不能只看首页能用就交付。

本文件记录测试设计、判定标准和实测结果。

## 被测对象

`KsnApp.KsnLifecycle.onActivityResumed()` 有 4 个分支：

| 分支 | 判定条件 | 调用的能力 |
| --- | --- | --- |
| A | `isMainTab` | `KsnAttach.attach()` → 液态玻璃底栏 + 常驻服务 |
| B | `isGeneralSettings` | `KsnAttach.hookSettings()` → KSN 入口 |
| C | `isLogin` | `KsnInject.reloginPoll()` → 自动重登 |
| D | `isWebApp` / `hasHttpWebView` | `KsnInject.start()` → 答题引擎注入 |

## 与 smali 版的关键差异（必须验证的点）

1. **调用频率不同**：smali 版在 `onCreate` 调一次；分发版**每次 resume 都调**。
   → 所有被调函数都必须幂等，否则会堆叠循环/重复 addView。
2. **调用时机不同**：分发版在 resume（视图已就绪），smali 版在 onCreate（视图未就绪）。
3. **类名匹配是运行时字符串匹配**：学通改名/混淆就会失配 → 必须有日志可诊断。

## 幂等性测试（针对差异 1）

| 场景 | 期望 |
| --- | --- |
| 首页 → 进设置 → 返回首页（resume 2 次） | 只有 1 条 `glass tabBar ADDED` 日志 |
| H5 页 → 返回 → 再进同一 H5 页（同一 Activity 实例 resume 2 次） | 只有 1 条 `INJECT start` 日志 |
| 设置页 resume 多次 | 只有 1 个 KSN 按钮（`findViewWithTag` 去重） |
| Activity 销毁后重进 | 应当重新建立（`forget()` 生效） |

## 分支测试矩阵

| # | 分支 | 测试入口 | 期望日志 | 期望界面 |
| --- | --- | --- | --- | --- |
| T1 | A | 启动 App 到首页 | `doAttach: glass tabBar ADDED` | 底部 4 tab，无遮挡 |
| T2 | A-降级 | 删掉 assets/ksn/lg.dex 的包 | `buildGlassTabBar 失败, 保留原生底栏` | 原生底栏正常显示 |
| T3 | B | 我→设置 | `hookSettings: 已挂兜底 KSN 入口按钮` | 右下角蓝色 KSN |
| T4 | B | 点 KSN 按钮 | `openSettings → KsnSettingsActivity` | KSN 设置页 |
| T5 | D | 打开任一 H5 页面 | `JSI kaKsnBridge attached` + `boot -> "ok"` | 页面正常 |
| T6 | D | 打开考试/作业页 | `net-hook: 考试/过期 API 抓取启用` | 自动答题面板 |
| T7 | C | 退出登录到登录页 | `自动重登` 相关日志 | 仅 autoRelogin 开时填表 |
| T8 | 兜底 | 打开任何含 http WebView 的非 WebApp 类 Activity | `INJECT start` | 引擎注入 |

## 判据

- 每个分支至少一条可核对的 logcat 证据
- 幂等：同一 Activity 多次 resume 不产生重复循环
- 降级：任一依赖缺失时 App 不崩、原生 UI 不缺块
- 回归：`encrypt-jni: 验证通过`（签名校验未被影响）

## 实测结果

见 `tests/RESULT.md`。
