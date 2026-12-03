# 逆向分析笔记：学习通签到 / 考试协议与脱控点

> 仅作学习与测试记录。

## 1. 签到协议（PPT 签到）

学习通签到走宿主 App 的登录 cookie，相关接口：

- 活动列表：`mobilelearn.chaoxing.com/v2/apis/active/student/activelist?fid=0`
- 提交签到：`pptSign/stuSignajax`
  - 参数：`courseId / classId / activePrimaryId / uid / appType=15 / latitude / longitude / address / mockData`
  - `mockData = {"strategy":0,"probability":-1}` 可绕过定位距离校验（异地也能签）。
- 签到码：`widget/sign/pcStuSignController/checkSignCode`
- 人脸：`v2/apis/sign/collectionfilephotoEnc` + `pptSign/check-face-result`

**实现方式**：地图选点 → 锁定坐标（不读系统实时 GPS）→ 签到时用锁定坐标 + `mockData`；
人脸照先存进应用（支持多张候选，可选用哪张上传）。

## 2. 考试脱控点（smali）

| 检测点 | 处理 |
| --- | --- |
| `CLIENT_SNAPSHOT`（小窗 / 快照） | handler 置空 |
| `CLIENT_WEB_LIFECYCLE`（切页 / 退出） | handler 置空（`execute` 与 `onChanged` 两路都要处理） |
| 监控 service 的息屏 / 切屏 / 小窗轮询 | `a()V` 置空 |
| WebView 失焦上报 | 页内把 focus / visibility 钉死，不上报切屏 |
| 强制交卷 | 切屏 / 小窗 / 异常不触发交卷；只有开启「自动交卷」或手动触发才交 |

> 强制交卷本身不在客户端：它是 H5 页面自己发的 XHR，客户端只是取证方。
> 因此「切屏不再被上报」可以做到，「老师端看录像」做不到。

## 3. 答题引擎

- **注入点**：`WebAppViewer` / `WebAppCommonViewer` 的 WebView，周期性注入引擎脚本 + 原生桥。
- **题目树**：选项标记为 `span[orichoice]="A/B/C/D"`（多选可多字母）；填空 / 简答找输入框。
  注意真机 7.0.6 上作业页的选项实际是 `span.choose.check`、**没有** `orichoice` 属性，
  兼容逻辑见 `ORIGINAL-BUGS.md` 的 B4 / B5。
- **答案源**：题库优先 → 模型兜底；含图/公式题走视觉模型；解不到则按题型决定是否留空
  （绝不为「不留空」而瞎选）。
- **翻页与交卷**：页面内 Next 与提交按钮识别（含学习通自定义确认弹窗），
  且只在真正填进去之后才翻页。

## 4. 版本与更新

- 学习通强制更新引导页已关闭（`onCreate` 直接 `finish`）。
- 自主更新：检测 GitHub release（国内走镜像），应用内下载并拉起安装。
