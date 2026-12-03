# 题库层（KsnTiku）—— 免费库 / 付费卡密池 / 答案映射

> 源码：`src/com/ka/ksn/KsnTiku.java`（题库层）+ `KsnAgnes.java`（编排：题库优先、模型兜底）
> 设置页：`KsnSettingsActivity.java` → 「题库」卡片。仅作学习 / 测试记录。

题库层是**答案源的第一档**：答题时先问题库，命中就直接给页面填，没命中才交大模型。
好处是快、省模型调用、可离线复用，题目文本不用每次重新推理。

## 1) 答案优先级（硬规则）

| 顺序 | 来源 | 说明 |
|---|---|---|
| 1 | **免费库** `cx.icodef.com` | 不要卡密、不耗额度；命中**立即短路**，不打付费接口 |
| 2 | **付费库** `search.tikuhai.com` | 题库**收录**的权威答案（`ai_generated=false`） |
| 3 | 平台 AI（`ai_generated=true`） | **默认拒收**，实测会答错（`[1; -1]` 模板题平台答「水平」，正确「垂直」） |
| 4 | **大模型兜底** | 前三档都没有才用 |

`KsnTiku.lookup()` 命中返回 `Hit`；命中不了 / 拒收 AI / 全池熔断 → 返回 `null`，调用方走模型。

## 2) 免费库

```text
POST https://cx.icodef.com/wyn-nb?v=4
Content-Type: application/x-www-form-urlencoded
question=<题干>          # 只发题干
Authorization: <key>     # 可选；**空串会被服务端拒，没有就别传这个头**
```

响应 `{code,data,msg}`：

| code | 含义 | 处理 |
|---|---|---|
| `1` | 成功，`data` 是 `答案1#答案2` | 按 `#` 拆成答案片段 |
| `-1` | 未收录，`data` 是一句劝学广告（「李恒雅提醒大家…」） | **绝不能当答案**，只认 `code==1` |
| `-2` | 触发流控（服务端限 1 并发） | 退避重试（2.5s / 5s / 7.5s） |

两个必须注意的点：

1. **只能串行**。服务端限 1 并发，并发就是 `-2`。Java 侧用静态锁 `FREE_LOCK` + 最小间隔 1.2s。
2. **`-1` 的 `data` 是广告**。判成功只看 `code==1` 且 `data` 非空，绝不拿 `msg`/`data` 兜底，
   否则会把劝学标语填进答题框。

## 3) 付费库（卡密池）

```text
POST https://search.tikuhai.com/api/open/v1/search/exact    {stem, options[], type}
POST https://search.tikuhai.com/api/open/v1/search/fuzzy    {keyword}
Header: X-Consumer-Token: <卡密>
```

- **卡密只能放 `X-Consumer-Token`**。填 `X-Channel-Key` → `UNAUTHORIZED_CHANNEL`；
  用 `Authorization: Bearer` → `UNAUTHORIZED_CONSUMER`。这两种都必然 401。
- `type` 映射：单选→`single_choice`、多选→`multiple_choice`、判断→`true_false`、
  填空→`fill_blank`、简答→`short_answer`。
- `options` 送**选项正文**（不含字母前缀），顺序即页面顺序 —— 返回的答案靠它做匹配。

### 卡密池怎么换卡

从前往后用。撞到下面任一情况 → 把这张卡标记废掉，**自动换下一张重发同一请求**：

- HTTP `401` / `402`
- `error.code` ∈ `UNAUTHORIZED_CONSUMER` / `UNAUTHORIZED_CHANNEL` / `INSUFFICIENT_BALANCE` / `QUOTA_EXHAUSTED`
- `meta.billing_result == "exhausted"`（业务态里额度耗尽**不报错码**，只体现在这里）

**全部卡都废了才熔断**：本进程后续不再打付费接口，直接转模型。
`KsnTiku.reset()` 复位（设置页有「复位题库状态」按钮）。

> 实测：**额度用尽和卡密过期返回同一条 401 `UNAUTHORIZED_CONSUMER`**，服务端不区分，
> 所以只能按池顺序试，别指望从错误码判断原因。

### 必须拒收平台 AI 答案

`data.ai_generated == true` 是平台现编的答案，**默认不用**，返回 `null` 交大模型。

⚠️ 注意：**AI 兜底命中也带 `asset_id`**，所以**不能靠「有没有 asset_id」判断是不是 AI 答案**，
只能看 `ai_generated`。

## 4) 答案 → 选项字母（`matchOptions`）

题库返回的答案形态很杂：可能是选项原文（`积分图`）、字母（`A`/`AC`）、判断题真值（`对`/`True`）、
或填空文本。映射规则按顺序：

1. **答案本身就是字母** → 校验都在页面字母集里，直接用（`AC` 顺带排序去重）。
2. **判断题真值** → `对/正确/是/√/✓/T/true/right` → 「对」；`错/错误/否/×/✗/F/false/wrong` → 「错」。
3. **图片选项** → 答案给的是图片 URL，选项正文是 md5 或空 → 靠 **src/md5 相等**认，不靠 OCR。
4. **与选项正文比对** → 归一化（去空白去标点小写、去 `A.` 前缀、`<img src>` 只留 src）
   后算**编辑距离相似度**，阈值 **85 分**。

**低于阈值宁可不选，也不选错**（返回 `null`，该题交模型）。

## 5) 什么时候不查题库

- `tikuFirst` 关掉 → 完全不进题库层，行为与没有题库层时**完全一致**。
- 输入不是 app.js 的批格式（不以 `[` 开头，比如带「连贯上下文」前缀）→ 跳过题库走模型。
- 题干过长（>1200 字，整页 dump）→ 必未命中，跳过省时间。
- 免费库第一题就**连不上** → 本批剩下的题不再等 1.2s 串行间隔，直接走付费/模型。

## 6) KsnAgnes 的编排

```text
answer(ctx, questionsText)
  ├─ tikuFirst=false ────────────────────────────────→ ask()  纯模型
  └─ tikuFirst=true
       ├─ 不是批格式 / 空 / null ─────────────────────→ ask()  纯模型
       ├─ 逐题查题库
       │    ├─ 全命中      → 只回题库答案 (不调模型, 省一次调用)
       │    ├─ 部分命中    → 剩余题交模型, 合并后返回 {"answers":[...]}
       │    └─ 0 命中      → 返回 null ───────────────→ ask()  纯模型
```

**全 miss 时行为与改动前完全一致**：`tikuAnswer()` 返回 `null`，
`answer()` 就无条件 `return ask(ctx, questionsText, null)` —— 一次模型调用、同一个入参、
同样的返回，一个字节都没变。

## 7) app.js 批格式（移植时的关键假设）

`app.js` 的 `batchText()` 把一个屏幕的题拼成一批：

```js
s.push("[" + q.idx + "] (" + q.type + (q.images.length ? " 含图" + q.images.length : "") + ") " + q.stem);
return s.join("\n\n");
```

所以：

- 题块以 **`\n\n`** 分隔；
- 每块首行形如 **`[0] (single) 题干…`**，题型里可能带 ` 含图N`；
- 行头正则 `^\[(\d+)\]\s*\(([^)]*)\)\s*(.*)$`（对应 task 里约定的解析式）。

`KsnTiku.parseBlock(type, body)` 接着把 `body` 拆成**题干 + 选项**：
学习通把题干和 `A. / B. / C. / D.` 选项行连在同一个 `innerText` 里，所以按
「以 A 开头、字母连续递增的行」切出选项；切不出来就整块当题干（免费库只会 miss，不会答错）。
判断题没有选项行 → 补 `对/错` 两个虚拟选项。
**选项正文不允许发空**（原 Python 是拿 `m.end()` 截断，Java 里改成取捕获组，见下）。

## 8) 设置项（ksn_user.json）

| 字段 | 默认 | 说明 |
|---|---|---|
| `tikuFirst` | `true` | 题库优先；关 = 只用模型 |
| `tikuFree` | `true` | 免费库开关 |
| `tikuFreeKey` | `""` | 免费库 key，**留空就不发 Authorization** |
| `tikuKeys` | `""` | 付费卡密池，逗号 / 换行分隔，**APK 不预置任何真实卡密** |
| `tikuEndpoint` | `search.tikuhai.com` | 只填域名会自动补 `/api/open/v1` |
| `tikuTimeout` | `20` | 单次请求超时秒数（钳到 5~30） |

设置页有「测试题库连接」（分别测免费库 + 逐张试卡密，报每张状态）和
「复位题库状态」（清熔断 + 卡密池回到第 1 张）。

## 9) 踩过的坑（移植时真踩到的）

1. **`A. 4` 切出来是空串**：`OPT_LINE` 用的 `(.*)$` 会吃满整行，`m.end()` 就落在行尾，
   `substring(m.end())` 必然为空 → 选项全空，答案永远映射不到。改成取 `m.group(2)`。
2. **Javadoc 里的 `UNAUTHORIZED_*` 会提前结束注释**：`_*/INSUFFICIENT` 里的 `*/`
   直接把注释闭合了，后面整段变非法代码。注释里写全称，别用 `*` 通配。
3. **卡密打码别露短卡**：`length<=8` 时露前 8 位等于露全部，统一打 `***`。
4. **免费库第一题连不上就别再等**：整批每 1.2s 白等会把一屏 20 题拖成 24 秒。

## 10) 自验

纯逻辑（批格式解析、选项切分、字母/真值/相似度映射、端点归一、卡密池解析、打码、
`valuesOf` 拆分）以及「全 miss 仍走纯模型」的回归，都在本地桌面跑过断言；生产代码在
`javac -source 8 -target 8` + Android SDK `android.jar` 下零错误编译（Java 8 / API 23 语法，
无第三方依赖，只用 Android SDK + `org.json`）。
