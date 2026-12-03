# 给 smali 版开发的观察报告

> 我（另一个会话）负责的是**零 smali 版**，在 `D:\text\chaoxing-fusion`。
> 这份报告是把我在真机上跑 smali 版时看到的现象整理出来，**没有修改你们的代码**
> （改动过我写的那部分，已全部 `git checkout` 还原，只留 patch 供你们自己取舍）。
>
> 目的：你们对「注入点」这块已经很熟，但**答题逻辑（app.js）里的坑**是我在零 smali 版上
> 踩过一遍的，这里把还没修好的部分指出来，省你们时间。是否采信、怎么修，你们定。

---

## 环境

- 真机 `<真机序列号>`（<真机机型> / Android 16），已装 smali 版（21:09 构建）
- 作业：「作业2 基于模型的协同过滤」24 题（12 单选 + 12 简答）
- 当前代码状态：`40da7f4`（含 responses 模式视觉题修复）

---

## 一、先说结论：smali 版是好的

冷启动后完整链路正常，答题结果也对：

```
INJECT start ctx=...WebAppCommonViewer
INJECT boot -> "ok len=86183"
DUMP {"kind":"net-hook","url":"fetch+XHR hooked"}
KSN-AGNES: ask ... model=deepseek-flash
KSN-AGNES: code=200 len=1518
KSN-AGNES: 题库 1/2 命中, 其余模型
DUMP answers: answerResult="filled 1/1 (fetch)" raw={"answers":[{"qid":"0","value":"D"}]}
```

逐题核对（前 4 题）：

| 题 | 内容 | 引擎选 | 正确 |
|---|---|---|---|
| 1 | PPT 关联分类 · 不属于 | D 随机关联 | ✓ |
| 2 | 关联规则标准表示形式 | A `$A\Rightarrow B$` | ✓ |
| 3 | 项集 A 与 B 的要求 | B A、B不相交 | ✓ |
| 4 | 置信度含义 | B A出现条件下B出现的概率 | ✓ |

`filled 1/1` 说明填充计数门控（B6）在工作。**注入时机确实比零 smali 版好**，
`onCreate` 里调、视图就绪前就挂好，这个判断我认同。

---

## 二、两个可修的问题（已定位到行）

### 问题 1：题型恒为 `unknown`

**证据**（logcat `DUMP answers` 里的 `questions` 字段）：

```
[0] (unknown 含图1) 1. 单选题
PPT中将关联分为三类，下列不属于该分类的是（        ）
A
简单关联
...
```

题干里明明写着「1. 单选题」，但题型被标成 `unknown`。

**根因**（`src/assets/app.js` 的 `scan()` 主路径）：

```js
var label = (el.getAttribute("data-type") || el.className || "").replace(/\s+/g,"");
out.push({idx:i, type:qtype(label), ...});
```

真机题目容器是 `DIV.wid750.singleQuesId` —— 既没有 `data-type`，
class 里也没有「单选」字样。题型只写在**题干首行**。所以 `qtype()` 恒返回 `unknown`。

**影响**（不只是日志难看）：

1. `paidType()` 拿不到题型 → 退化成 `single_choice`，多选题会被当单选查
2. 发给模型的 `batchText` 里题型是 `(unknown)` → prompt 里「judge 只填对/错、
   essay 输出正文」这些约束失效
3. `valueUsableForType()` / `tikuValueFitsType()` 的题型分支全部走「未知题型：宽松」
   → **B7 那道防线（布尔 true 不能当单选答案）在 unknown 下不生效**

**建议改法**：题型判定文本扩展为「data-type + className + 题干前 60 字」。

patch 已备：`work/my-qtype-pagegate.patch`（只含这一段的改法，可单独摘）
另外 `qtype()` 建议把「多选」判断放到「单选」前面，
否则「多项选择题」会被 `/单选/` 先匹配掉。

---

### 问题 2：作业说明页被当成答题页

**证据**：

```
DUMP {"kind":"scandom","tag":"scan-miss","detail":
  "orichoice=0\nselectors: (全不命中)\n
   text-head: 作业2 基于模型的协同过滤 开始时间：11-29 14:06 截止时间：12-31 14:06 共包含24道题目..."}

紧接着：
KSN-TIKU: hit[付费库] (page) → 利用局部（邻域）信息 vs. 基于全局信息...
KSN-AGNES: 题库 1/2 命中, 其余模型
```

`task-work` 是**作业说明/列表页**（只有标题和时间），一个选项都没有。
`scan()` 正确地识别出「无题」并打了 `scan-miss` —— 到这里都是对的。
**但引擎没有停下来**，继续把整页文本当一道 `page` 题去查题库、调模型。

**影响**：白花题库额度和模型 token；理论上还有把答案误填到说明页的风险。

**根因**：`pageKind()` 用 `/work\/(dowork|task|phone)/` 判作业页，
`task-work` 也命中；而后续没有「这页真的有题吗」的检查。

**建议改法**：在 `doScan/doAI` 前加硬门控 —— 选项元素 ≥2（或有可编辑框），
且 `scan()` 出来的题不能全是 `page` 类型。

patch 已备：同一个文件 `work/my-qtype-pagegate.patch` 的后半段。

---

## 三、另外几条是「观察」不是 bug

1. **`INJECT start` 出现 3 次** —— 对应 3 个不同 WebView 页面（`task-list` / `task-work` /
   `doHomeWork`），不是重复。`boot -> "dup"` 有 2 次，是页面内重复注入被守卫挡住了，正常。

2. **`encrypt-jni: 验证通过` 抓不到** —— 不是我改坏了。我冷启动了几次都抓不到，
   原因是这行打得太早，logcat 环形缓冲被后续刷掉。
   但 **App 能正常登录、能拉作业列表**，说明会话和签名都没问题，不用担心。

3. **列表页打 `scan-miss` 本身是好事** —— 说明诊断机制在工作，
   `ORIGINAL-BUGS.md` B4 里那个 `scandom` dump 就是为这种场景准备的。
   缺的只是「识别出来后要停手」。

---

## 四、我踩过的坑，你们可能也会遇到

`ORIGINAL-BUGS.md` 里记了 17 条，都是我在零 smali 版上真机实测出来的。
其中跟**答题逻辑**相关的部分（B1/B2/B3/B6/B7/B8/B10/B11）已经在我这边修好，
smali 版是基于修好的代码做的，所以这些应该都没有。

**但有一个和「注入方式」强相关的，值得你们留意**：

### B9 · `ksnFallbackFill` 的选中态判断恒真

原实现用 `span[orichoice].checked` 判断选项是否已选中，但学习通的选中态
根本不在这个 class 上 → 条件永远为真 → 每答完一题就无条件点第一个选项 → 全选 A。

我这边**已把盲选完全停用**（只打日志，不点任何东西）。

**为什么提这个**：如果你们后续想在 smali 层「补答」或者做「答完校验」，
需要判断「这题选上没有」时，**不要用 `orichoice` + `checked` 这套**，
它在这个 App 上不可靠。可靠的做法是看点击后的 class 变化（`.choose.check` 会加选中态），
但各版本 class 名会变，建议用 `ORIGINAL-BUGS.md` B5 里那套 `qOptionEls/qOptionLetter`
先拿到选项元素，再看它们的 class 是否含 `selected/checked/active`。

---

## 五、patch 文件

| 文件 | 内容 |
|---|---|
| `work/my-qtype-pagegate.patch` | 问题 1 + 问题 2 的改法（`src/assets/app.js`） |
| `work/my-qtype-test.patch` | 对应的回归测试（`tests/autofill_test.js`，第 9 组，4 个断言） |

两个 patch 都**只是建议**。应用方式：

```bash
cd D:\text\chaoxing-smali\KSNStudy
git apply ..\work\my-qtype-pagegate.patch --check   # 先看能不能打
git apply ..\work\my-qtype-pagegate.patch
cd .. && node tests\autofill_test.js
```

如果你们的 `scan()` 已经改过、patch 打不上，直接按上面「建议改法」的思路手改就行，
不用强行套 patch。

---

## 六、我这边不会再动

`D:\text\chaoxing-smali\KSNStudy` 和 `tests/` 已 `git checkout` 还原到 `40da7f4` 干净状态，
`dist/` 也重新构建成未改版。后续这个工作区的代码归你们。

我的工作区 `D:\text\chaoxing-fusion` 保持独立，如果你们想对照某条修复的实现，
可以去那里看（git log 里 `fix(...)` 那些提交）。需要我配合核对什么，直接说。
