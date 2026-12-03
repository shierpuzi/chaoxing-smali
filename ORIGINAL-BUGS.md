# 上游 KSNStudy 的 17 个实测缺陷

> 这份档案记录上游 KSN 框架（KSNStudy）**自身就有、或者一碰真机就暴露**的缺陷。
> 全部经学习通 7.0.6 真机实测复现，不是推测。每条按「症状 → 根因 → 修法」展开，部分附回归用例。
>
> 它的价值在于：这些缺陷涉及的绝大多数字段与选择器都属于「看起来能跑、真机上全废」的类型。
> 照搬上游写法去插 smali，这些坑会原样继承下来，而排查方向很容易被误导到注入点上
> —— 实际上注入点是对的，是逻辑本身坏了。
>
> 本仓库的 `KSNStudy/` 是**已包含全部修复**的版本（见 git log 里的 `fix(...)` 提交），
> 可与上游原版代码直接对照；移植时以各条给出的修法为准，上游写法只作对照。

---

## 摘要：按危害排序

| # | BUG | 危害 | 是否已修 |
|---|---|---|---|
| B1 | `__ksnAutoFill` 用整批答案的「字母并集」去点 | **整份作业全选同一个/同一组字母** | 已修 |
| B2 | 选项文字匹配把父容器文本也算进去 | 永远命中第一个选项 → **全选 A** | 已修 |
| B3 | 容器选择器重叠导致同一题点两遍 | 选项被翻回去 → **有的选上有的没选** | 已修 |
| B4 | `scan()` 选择器与真机 DOM 完全不匹配 | 拿不到题 → **什么都不做** | 已修 |
| B5 | 选项元素是 `span.choose.check`，**没有 `orichoice`** | 点不中任何选项 | 已修 |
| B6 | `fillAnswers` 只要解析出答案就置「答完」 | **选项没选就跳下一题** | 已修 |
| B7 | 题库回的布尔 `true` 直通到前端 | 一题点不上 → **页面卡死** | 已修 |
| B8 | 一刀切拒收 `ai_generated=true` | 扔掉正确答案 → 转模型 → 卡死 | 已修 |
| B9 | `ksnFallbackFill` 选中态判断恒真 | 无条件点第一项 → **全选 A** | 已停用 |
| B10 | 简答题只查主文档 + 限长 400 字 | **简答题永远填不上**（UEditor 在 iframe） | 已修 |
| B11 | 简答题被填成 `false` | 题型误判，答案串题型 | 已抵御 |
| B12 | `paidBase()` 漏斜杠 | 端点 404「接口不存在」 | 已修 |
| B13 | 卡密测试用编造题干 | 好坏卡密都报 404，**测不出真实状态** | 已修 |
| B14 | 分发器每次 resume 都调用（零smali版特有） | 循环堆叠、重复 addView | 已加幂等 |
| B15 | `ensureGlassLoader` 失败不记忆 | 30 次重试各刷一遍异常栈 | 已修 |
| B16 | `reloginPoll` 用 `this.run()` 递归 | 20 轮同步递归**卡死主线程** | 已修 |
| B17 | 玻璃条构建失败但原生底栏已隐藏 | **底栏整条消失** | 已修 |

---

## B1 · 整份作业全选同一组字母（最严重）

**症状**：所有选择题、多选题都点成同一个（或同一组）字母，重复跑多少轮都是它。

**根因**（`src/assets/app.js` 的 `__ksnAutoFill`）：

```js
// 旧代码
var vals = "";
for (var qq = 0; qq < answers.length; qq++) { vals += answers[qq].value; }
var ch = vals.toUpperCase().replace(/[^A-Z]/g, "");   // ← 所有题的字母并集
for (var c = 0; c < cxC.length; c++) {
  if (ch.indexOf(L) >= 0) cxC[c].click();             // ← 每题都按并集点
}
```

`answers` 是**整批**答案（一屏可能好几题），把它们的 value 拼成一个字符串再取字母，
`ch` 就成了所有题的字母并集。于是不管这一题答案是 B 还是 C，都按并集点。

**修法**：
- 新增 `_optionGroups()` —— 按题目容器把选项分成「每题一组」
- 新增 `_pickAnswerFor()` —— 用题干把答案对齐到具体那道题，退化到按下标
- 后端 `KsnAgnes.buildAnswersJson` 增加输出 `stem` 字段（原来只有 qid/value，前端没法对齐）

**回归**：`tests/autofill_test.js` 第 1 组（一屏三题 B/C/D 各点各的）

---

## B2 · 永远点第一个选项（全选 A 的第二个成因）

**症状**：字母匹配失败时，兜底总会点 A。

**根因**：文字兜底匹配把 `parentNode.textContent` 也拼了进去，而父容器是**整道题**
（含全部选项文字），于是每个 span 都「包含」目标文本，循环第一个就命中。

```js
// 旧代码
var txt = _normText((elx.textContent||"") + " " + ((elx.parentNode && elx.parentNode.textContent)||""));
if (txt.indexOf(target) >= 0) { best = c2; break; }   // ← 第一个 span 必然命中
```

**修法**：只取选项**自身** `textContent`（用 `qOptionText()` 去掉字母前缀），完全相等优先。

**回归**：`tests/autofill_test.js` 第 3 组（中文原文「香蕉」→ B）

---

## B3 · 同一题被点两遍，选项被翻回去

**症状**：**有的选项选上了、有的没选上**。看着像玄学。

**根因**：`querySelectorAll` 用逗号并列多个选择器时，**同一个元素会被返回多次**。
真机上 `.wid750` 和 `.singleQuesId` 就是同一个 `div`，
于是 `_optionGroups()` 把同一题分成两组 → 选项被点两遍 → 第二次点等于取消（toggle）。

**修法**：容器与选项都做身份去重（`seenBox` / `seenSpan`）。

**回归**：`tests/autofill_test.js` 第 8 组（容器同时命中三个选择器 → B 只点 1 次）

---

## B4 · 什么都不做（选择器与真机 DOM 完全不匹配）

**症状**：进了作业页，引擎日志正常，但一题不答。

**根因**：`scan()` 用的选择器在 7.0.6 上一个都命中不了：

```js
// 旧代码
pick(".question-item, .exam-question, .question, li.question, [class*=question] li")
```

真机实测结构（`doHomeWork` 页）：

```
DIV.wid750.singleQuesId            ← 整题容器
  FORM#submitTest.ans-cc-work
    DIV.pad30
      DIV.Answer.workTextWrap      ← 选项卡
        SPAN.choose.check          ← 选项本体
```

命中不了 → `scan()` 走兜底「把整页当成一道 `page` 题」→ 题型是 `page` →
题库/模型都拿不到正经题 → 什么都不做。

**修法**：
- `QBOX_SEL` 常量化真实选择器（`.singleQuesId / .wid750 / .TiMu / ...`）
- `scan()` 改用 `QBOX_SEL`
- 加 `ksnDumpDom()` 诊断：选择器没命中时把**真实 DOM 结构** dump 到 logcat
  （TAG `scandom`，含 `orichoice` 祖先链、各候选选择器命中数、body 子节点 class 概览）
- 兜底：没有容器 class 时，从第一个 `orichoice` 往上找共同祖先

> 💡 这个 `scandom` 诊断非常有用。再遇到「选择器不匹配」时，
> logcat 里的 `scandom` 直接给出了真实结构和祖先链。

---

## B5 · 选项元素没有 `orichoice` 属性

**症状**：能扫到题，但一个选项都点不中。

**根因**：原代码只认 `span[orichoice]`。真机上选项是 `SPAN.choose.check`，
**字母在文本里**（`A 随机关联`），没有 `orichoice` 属性。

**修法**：新增三个统一识别函数，供 `scan` 与 `__ksnAutoFill` 共用：

| 函数 | 作用 |
|---|---|
| `qOptionEls(box)` | 找出题目容器里的选项元素（兼容 `orichoice` / `.choose.check` / `label>input`） |
| `qOptionLetter(el)` | 取选项字母（`orichoice` → 文本开头 A-H → 子节点 `<b>A</b>`） |
| `qOptionText(el)` | 取选项正文（去掉字母前缀） |

---

## B6 · 选项没选就跳到下一题

**症状**：翻页太快，有些题没答就过去了。

**根因**：`fillAnswers()` 只要 `tryParseAnswers` 解析出答案，就把 `ksnLastAnswerValid`
置 `true`，`homePagerTick()` 立刻满足 `window.__ksnAnsPage === cur` 把页面翻走 ——
但 `__ksnAutoFill` **根本没返回「到底点中没有」**，选项没点上照样翻。

**修法**：
- `__ksnAutoFill` 全分支返回 `_filled`（实际填充处数）
- 只有 `n > 0` 才算这页答完；没填进去 → 不翻页不交卷，留本页重试
- 状态栏与 dump 改成显示 `filled N / M`，一眼看出填了几处

**回归**：`tests/autofill_test.js` 第 7 组（点中→1，没点中→0）

---

## B7 · 题库回布尔 `true` 给单选题 → 页面卡死

**症状**：卡在某道题不动，日志刷「题库全命中 1 题」但页面无反应。

**根因**：付费库对单选题返回 `{"answer":{"values":[true]}}`。
`paidValues()` **精确命中后直接 `return vals`**，绕过了 `shape()` 的题型校验，
布尔值一路传到前端 → 字母匹配得到空串 → 一题点不上 → B6 的门控生效不翻页 → 卡住。

**修法**：`paidValues` 内部就按题型过滤（`valueUsableForType`），不合格视为 miss
继续走模糊搜索 / 模型，绝不把布尔或长句当选出字母。

> 注意：`KsnTiku.shape()` 本身是对的（映射不上就 `return null`），
> 问题在于 `paidValues` 那条路径**没走 shape**。

---

## B8 · 一刀切拒收 `ai_generated=true`（扔掉正确答案）

**症状**：题库明明有答案，却全部转模型；模型给长句，匹配不上选项，最后卡死。

**根因**：照搬了原 Python 脚本里「`ai_generated=true` 一律拒收」的规则。
但**实测这个卡密对选择题的 `ai_generated` 恒为 `true`，而答案是准的**：

| 题 | ai_generated | 答案 | 对错 |
|---|---|---|---|
| PPT 关联三类 | **true** | 随机关联 | ✓ |
| 关联规则表示形式 | **true** | `$A\Rightarrow B$` | ✓ |
| 项集要求 | **true** | A、B 不相交 | ✓ |
| 频繁项集条件 | **true** | 大于等于最小支持度阈值 | ✓ |
| 《齐民要术》 | false | 题库收录 | ✓ |
| 1949 年 | false | 题库收录 | ✓ |
| 1+1 | **true** | 2 | ✓ |
| 光速 | **true** | 3×10⁸ | ✓ |

**8/8 全对，其中 6 道 AI 现编。** 而乱码题干返回 `data={}` —— 它不会硬编答案。

**修法**（新策略，优先级从高到低）：
1. **优先读 `items[0].options[].is_correct`** —— 服务端已做结构化判定，
   比 `answer.values` 文本可靠，也绕开了 `ai_generated` 的争议（原代码**完全没用这个字段**）
2. 退回 `answer.values`，只做「能否填进这个题型」硬校验，**不再看 ai 标志**
3. 填不进的照样丢（布尔 `true` 给单选仍会被拒）

新增 `correctOptionTexts()` / `valueUsableForTypeText()`。

> ⚠️ 注意：原 Python 脚本里那条规则**不是错的**，它是针对当时那个卡密/模型的实测结论
> （`[1;-1]` 模板题答「水平」，正确「垂直」）。结论随卡密/模型而变，
> 所以策略要做成「能填进去就用」，而不是按标志硬拒。

### B8 补记：`ai_generated=false` 也不保证对

上表结论是「`ai_generated=true` 不代表答案错」。后续复测发现**反向也要警惕**：
这个字段既不能用来拒收，也不能用来信任。

复测（`tests/probe_paid_source.py`，2026-12）：

| 题干 | ai_generated | 返回答案 | 正确 |
| --- | --- | --- | --- |
| `1+1=` | **false** | `3` | ✗ |
| `2+2=` | **false** | `3`、`4`（两项都标 `is_correct`） | ✗ |
| `1加1等于多少` | true | `2` | ✓ |
| `一加一等于几` | false | `2` | ✓ |
| `3+3=` / `10-3=` | true | `6` / `7` | ✓ |
| 水的化学式 / 太阳从哪边升起 / 一年有多少个月 | false | `H2O` / `东` / `12` | ✓ |

规律：**极短的纯符号算式题干**（`1+1=`、`2+2=`）会被题库错误匹配，
换成自然语言问法（`1加1等于多少`）就正常。这与 `ai_generated` 标志无关。

**实践含义**：

- 不要把 `ai_generated` 当可信度指标，两个方向都不成立；
- `is_correct` 也只是「题库自己的标注」，题库错了它跟着错；
- 真正能防的只有**题型约束**（值能不能填进这种题）+ 题干过短时提高警惕。
  当前实现保留 `is_correct` 优先，是因为它在结构上比文本可靠，
  但这不等于它一定正确。

> 这条补记来自实际复测，与上面「8/8 全对」并不矛盾：
> 那 8 道是正常表述的题目，这里补充的是极端短题干的反例。

---

## B9 · `ksnFallbackFill` 选中态判断恒真

**症状**：每答完一题就无条件点第一个选项 → 全选 A。

**根因**：用 `span[orichoice].checked` 判断「有没有选中」，但学习通的选中态
根本不在这个 class 上，条件**永远为真**。

**修法**：**已停用盲选**（`ksnFallbackFill` 只打印提示，不再点任何东西）。
宁可不选，也不能把确定错的 A 交上去。

---

## B10 · 简答题永远填不上

**症状**：选择题正常，简答/论述题留空。

**根因**（两个叠加）：
1. 只查主文档 `querySelector`，而学通简答用**懒加载 UEditor**，文本在**同源 iframe** 里
2. 还卡了 `fv.length < 400` 的限制 —— 简答答案常常超过 400 字，直接被跳过

**修法**：去掉长度限制；补三条通路：
- 主文档所有可编辑块（含 `.edui-body-container` / `.edui-textarea`）
- 同源 `iframe` 内的 `body[contenteditable]` / `textarea`
- 编辑器「点击后才挂载」时，先点占位区再填

---

## B11 · 简答题被填成 `false`

**症状**：简答框里出现 `false`。

**根因**：模型把简答题判成了判断题，返回 `false`，一路放行。

**修法**（两层防线）：
1. `tikuValueFitsType`：填空/简答/论述（`essay`）类型下**拒收**
   `true/false/对/错` —— 简答框里出现布尔字面量必然是题型误判
2. `KsnAgnes.SYS` prompt 重写为按题型逐条约束
   （原 prompt 约束偏弱，还有错字「填窟」「简省」）

> 用户反馈：这道题老师本来按判断题出的，只是建成了简答题，所以填 `false` 不算大问题。
> 但题型约束该加还是要加。

---

## B12 · `paidBase()` 漏斜杠 → 404「接口不存在」

**症状**：KSN 设置里「测试题库连接」永远报 `HTTP 404 · NOT_FOUND · 接口不存在`。

**根因**：端点拼接少了斜杠：

```
用户填 https://search.tikuhai.com/api/open/v1
拼出    .../api/open/v1search/exact     ← 404
应为    .../api/open/v1/search/exact
```

**修法**：`paidBase()` 保证返回值**一定以 `/` 结尾**。

---

## B13 · 卡密测试用编造题干 → 测不出真实状态

**症状**：不管卡密好坏都报 404，看不出这张卡到底能不能用。

**根因**：测试用编造的题干 `"KSN 题库连接测试"` 去试卡密。
服务端对**不存在的题**返回 `NOT_FOUND`，与卡密无效的表现混在一起。

**修法**：改用一道**真实存在**的题（`中华人民共和国成立于哪一年` + 四个选项）。

---

## B14 · 分发器每次 resume 都调用 → 循环堆叠（零smali版特有）

> 只影响「零 smali 改动」方案。采用 smali 版、在 `onCreate` 插调用点时**天然没有这个问题**。
> 但注入点若选在 `onResume`，就会踩到。

**症状**：进页面几次后越来越卡，`INJECT start` 日志刷很多条。

**根因**：原仓库在 smali 的 `onCreate` 里调 `start()`，一个页面只调一次。
零smali版改成 `ActivityLifecycleCallbacks.onActivityResumed` 分发，每次回前台都调一次，
于是每 resume 一次就多一个 Handler 循环，N 个循环同时 `evaluateJavascript` 抢着注入。

**修法**：
- `KsnInject.sStartedActivities`（身份集合）+ `forget()` 在 `onDestroy` 释放
- `KsnAttach.sAttachGuard` 防止重复挂重试链

---

## B15 · `ensureGlassLoader` 降级时永久失败却不记忆

**症状**：日志里 30 条一模一样的 `ClassNotFoundException` 异常栈。

**根因**：`lg.dex` 缺失时 `ensureGlassLoader` 每次调用都重新尝试并打整段堆栈，
而 `attach()` 的重试链会跑 30 次。

**修法**：加 `sLoaderDead` 标记锁定，失败后不再重试。30 条 → 0 条。

---

## B16 · `reloginPoll` 用 `this.run()` 同步递归 → 卡死主线程

**症状**：登录页卡住无响应。

**根因**：注释写的是「每 1.5s 一次」，实际代码是 `this.run()` 同步自递归 20 轮。

**修法**：改成 `postDelayed(1500)`，并补了登录页命中日志（之前完全不可观测）。

---

## B17 · 玻璃条构建失败但原生底栏已隐藏 → 底栏消失

**症状**：首页底部整条空白，什么都没了。

**根因**（`KsnAttach.doAttach()` 的顺序问题）：

```java
tabRow.setVisibility(View.INVISIBLE);          // ① 先把原生底栏藏了
tabBar = buildGlassTabBar(...);                // ② 再建玻璃条
if (tabBar == null) return false;              // ③ 建不出来 → 原生已藏、替代品没有
```

液态玻璃库（`lg.dex`）不在包里 → `ClassNotFoundException LiquidGlassTabBar` → 底栏消失。

**修法**：
1. **顺序反转**：建成功才隐藏原生底栏，失败就原样保留（纯降级）
2. 把库补回来：液态玻璃是开源库 `QWEA0/Liquid-Glass-Android`，
   JitPack 有 AAR（`com.github.QWEA0:liquidglass:2.0.11`）。
   该库不进仓库，构建时需自行从 JitPack 下载 AAR 并解包，取得其中的
   `classes.dex`（即 `lg.dex`）、`ks-stdlib.dex` 以及
   `jni/<abi>/libnativegauss.so`。
3. 加 `navBarHeight()`：底栏 `bottomMargin` 按系统导航条真实高度抬起，
   否则真机手势条会压住

---

## 附：真机 DOM 速查（7.0.6 作业页 `doHomeWork`）

```
DIV.wid750.singleQuesId                      ← 题目容器
  FORM#submitTest.ans-cc-work
    DIV.pad30
      DIV.Answer.workTextWrap                ← 选项卡
        SPAN.choose.check                    ← 选项（无 orichoice，字母在文本里）
```

**其它已知类名**

| 用途 | 类名 |
|---|---|
| 主 Tab（挂玻璃底栏） | `com.chaoxing.mobile.main.ui.MainTabActivity` |
| 设置页（从「我→设置」进） | `com.chaoxing.mobile.main.branch.AppSettingActivity` |
| 另一个设置页 | `com.chaoxing.study.mine.GeneralSettingsActivity` |
| H5 容器（考试/作业） | `com.chaoxing.mobile.webapp.ui.WebAppCommonViewer` |
| 同上（Activity 版） | `com.chaoxing.mobile.webapp.ui.WebAppViewerActivity` |
| 关于页 | `com.chaoxing.mobile.settings.about.AboutFragment` |
| App 入口 | `com.chaoxing.mobile.AppApplication` |

> `com.chaoxing.study.account.LoginActivity` **在 7.0.6 里不存在**（qcxs 文档写的类名对这版无效）。
> 要做自动重登，需自行定位真实的登录页类名。

---

## 附：题库接口速查

**免费库** `POST https://cx.icodef.com/wyn-nb?v=4`
表单 `question=<题干>`，可选 `Authorization: <key>`（**空串会被拒，没有就别发**）
响应 `{code,data,msg}`：`code==1` 才成功（`data` 按 `#` 拆）；
`code==-1` 是未收录（**data 是劝学广告，绝不能当答案**）；`code==-2` 是流控。
**服务端限 1 并发**，必须串行 + 至少 1.2s 间隔。

**付费库** `POST https://search.tikuhai.com/api/open/v1/search/exact`
头 `X-Consumer-Token: <卡密>`（**不是** `X-Channel-Key`，**不是** Bearer）
body `{stem, options[], type}`，`type` 取 `single_choice / multiple_choice / true_false / fill_blank / short_answer`

响应里最有价值的三个字段：
| 字段 | 含义 |
|---|---|
| `data.items[0].options[].is_correct` | **服务端标出的正确项** ← 最可靠，优先用 |
| `data.items[0].answer.values` | 答案文本（可能是选项原文、字母、布尔） |
| `data.ai_generated` | 是否平台 AI 现编（**不能仅凭此拒收**，见 B8） |

`data` 为空对象 = 未收录（不会硬编答案）。

---

## 怎么自测（不依赖手机）

```bash
# 选项填充逻辑（把 app.js 里的真实函数抠出来跑，最小 DOM 桩）
node tests/autofill_test.js          # 期望 14/14

# 题库算法 + 真实接口
python tests/test_tiku.py            # 期望 18/18

# 付费库真实响应（看 ai_generated / is_correct / 正确率）
python tests/probe_paid_source.py
```

> `autofill_test.js` 的做法值得借鉴：**不是模拟逻辑，是把 `app.js` 里的源码抠出来直接跑**。
> 这样改完 JS 立刻就能验证，不必每次装 APK 上真机；新增功能时也可沿用这个模式。
