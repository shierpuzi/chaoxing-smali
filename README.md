# 学习通 7.0.6 · smali 注入版

> 在「学习通」7.0.6 脱壳重打包的基础上，**改动 smali** 注入 KSN 增强框架，
> 并落地考试脱控与一批客户端修复。
>
> **本仓库只含源码与构建脚本，不含 APK / dex / so / 逆向产物。**

---

## 内容

| 目录 | 内容 |
| --- | --- |
| `KSNStudy/` | KSN 框架源码（24 个 Java + `app.js` 答题引擎） |
| `tools/smali_patch.py` | **24 处 smali 补丁**的声明式定义（幂等、可 revert、自带校验） |
| `tools/smali_build.py` | 反编译 → 打补丁 → 回编，只处理 classes8/9/10/11 |
| `tools/verify_apk.py` | 从成品 APK 反抽 dex 复查 23 项断言 |
| `tools/build_apk.py` | 往脱壳基底包注入 dex/assets/so，保留原压缩方式 |
| `tools/axml_add_ksn.py` | 往二进制 manifest 追加 KSN 组件声明 |
| `build_all.py` | 一键构建 |
| `HANDOVER.md` | 交接手记：踩过的坑、真机实测记录 |
| `ORIGINAL-BUGS.md` | 17 条真机实测缺陷档案 |
| `HANDOFF-observations.md` | 另一会话（零 smali 版）的对照观察 |
| `tests/` | 回归测试（选项填充 14 项 / 题库算法 18 项） |

## 补丁分组

**A 组 · KSN 注入点**（沿用原仓库思路，在 `onCreate` 里插 `invoke-static`）

| 位置 | 动作 |
| --- | --- |
| `AppApplication.onCreate` | `KsnApp.boot()` 进程级初始化 |
| `MainTabActivity.onCreate` | `KsnAttach.attach()` 液态玻璃底栏 |
| `AppSettingActivity` / `GeneralSettingsActivity` / `SettingsActivity` | `KsnAttach.hookSettings()` |
| `AboutFragment.onViewCreated` | `KsnAttach.hookAboutView()` |
| `WebAppViewerActivity.onCreate` | `KsnInject.start()` 注入答题引擎 |

**B 组 · 考试脱控**（让 App 忽略监考指令）

`CLIENT_SNAPSHOT` / `CLIENT_WEB_LIFECYCLE`（execute + onChanged）/ `CLIENT_MONITOR_TOP_VIEW` /
`CLIENT_SCREEN_MONITOR` / `CLIENT_LIMIT_KEYBOARD` / `CLIENT_FACE_COLLECTION` 的 `execute` 清空，
`hy5$a` 的前后台取证清空。

**C 组 · 客户端修复**（参考 qcxs 文档逐条落地）

去开屏广告、去更新提示、不理会被踢下线、默认「我学的课」、
视频可快进/倍速、`isRollbackStatus` 恒 false、设备标识随机化。

## 用法

```bash
python tools/smali_build.py     # 反编译 → 打补丁 → 回编
python build_all.py             # 编 dex + 组装 + 对齐 + 签名
python tools/verify_apk.py      # 从成品包复查

node tests/autofill_test.js     # 14/14
TIKUHAI_KEYS='卡密' python tests/test_tiku.py   # 无卡密时付费库用例自动跳过
```

依赖：`baksmali`/`smali` 2.5.2、Android SDK build-tools、Python 3.8+、Node。
构建需要自备脱壳基底包（本仓库不提供）。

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

本项目在其上新增或修改的部分：题库三级兜底层（免费库 → 付费卡密池 → 模型）、
24 处 smali 补丁与对应工具链、标题双击暂停、以及 `ORIGINAL-BUGS.md` 里记录的若干修复。

---

## 声明

仅供学习与研究。请遵守所使用学习平台的用户协议与学校/单位规范，
**使用后果自负**。本仓库不含任何第三方密钥、卡密或账号信息；
填写凭据请走 App 内设置页或环境变量，不要提交到仓库。
