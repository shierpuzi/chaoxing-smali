# 逆向分析笔记（学习通 · 签到 / 考试 协议 与 脱控点）

> 由 KSN 完成。仅作学习 / 测试记录。

## 1) 签到协议（PPT 签到）

学习通 签到走 宿主 学习通 的 登录 cookie，接口：

- 活动列表：`mobilelearn.chaoxing.com/v2/apis/active/student/activelist?fid=0`
- 提交签到：`pptSign/stuSignajax`
  - 参数：`courseId / classId / activePrimaryId / uid / appType=15 / latitude / longitude / address / mockData`
  - `mockData = {"strategy":0,"probability":-1}` 可绕过 定位 距离 校验（异地 也 能 签）。
- 签到码：`widget/sign/pcStuSignController/checkSignCode`
- 人脸：`v2/apis/sign/collectionfilephotoEnc` + `pptSign/check-face-result`

**KSN 做法**：地图 选点 → 锁 定 坐 标（不 读 系 统 实 时 GPS）→ 签到 时 用 锁 定 坐 标 + mockData；人 脸 照 先 存 进 应 用（多 候 选，可 选 哪 张 上 传）。

## 2) 考试 脱控 点（smali）

- `CLIENT_SNAPSHOT`（小窗/快照）handler → 置 空
- `CLIENT_WEB_LIFECYCLE`（切页/退出）handler → 置 空
- 监控 service 的 息屏/切屏/小窗 轮询 `a()V` → 置 空
- WebView 失焦 上报 → 页 内 把 focus/visibility 钉 死（脱 敏，不 上 报 切 屏）
- 强 制 交 卷：切 屏/小 窗/异 常 不 触 发 交 卷；只 有 用 户 开 「自 动 交 卷」 或 手 动 手 势 才 交。

## 3) 答题 引 擎

- 注 入 点：`WebAppViewer / WebAppCommonViewer` 的 WebView，每 3s 注 入 引 擎 脚 本 + 原 生 桥。
- 题 目 树：单 题 页 选 项 标 记 `span[orichoice]="A/B/C/D"`（多 选 可 多 字 母）；填 空/简 答 找 输 入 框。
- 答 案 源：优 先 原 生 题 目 翻 译（快）；图 片 理 解 题 才 走 视 觉（模 型 自 带）；解 不 到 → 兜 底 填 最 可 能 项，不 留 空。
- 翻 页 + 交 卷：页 内 Next + 提 交 按 钮 识 别（含 学 习通 自 定 义 确 认 弹 窗）。

## 4) 版 本 / 更 新

- 学 习通 强 制 更 新 引 导 页 已 关 掉（onCreate 直 接 finish）。
- KSN 自 主 更 新：检 测 本 仓 库 release（国 内 走 镜 像），应 用 内 下 载 → 安 装。
