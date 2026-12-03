# smali 版答题逻辑对照观察：题型判定与页型门控

> **本文性质**：对照观察，不是缺陷档案，也不是测试报告。
> 记录的是学习通 7.0.6 **smali 注入版**（本仓库）在真机上的实际表现，从另一条
> 「零 smali 改动」路线的视角整理。本文只描述观察结果与建议，不附带代码改动。
>
> **为什么值得读**：本仓库对「注入点」处理得比较完整，但 `src/assets/app.js` 的答题逻辑
> 有几处问题在零 smali 版上已经完整复现过。下面列出 smali 版当前仍未修好的部分，
> 附现象、logcat 证据、根因定位与建议改法。建议仅供参考，是否采纳由维护者判断。

---

## 环境

| 项 | 值 |
| --- | --- |
| 设备 | Android 16 真机 |
| 构建 | smali 注入版，21:09 构建 |
| 观察作业 | 「作业2 基于模型的协同过滤」24 题（12 单选 + 12 简答） |
| 代码版本 | `40da7f4`（含 responses 模式视觉题修复） |

---

## 一、注入链路与答题结果

冷启动后完整链路正常，答题结果也正确：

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

`filled 1/1` 说明填充计数门控（B6）在工作。

注入时机也优于零 smali 版：smali 版在 `onCreate` 里调用，视图就绪前就已挂载完成；
零 smali 版要等 `onActivityResumed` 运行时分发，时机更晚。这个注入点选择是合理的。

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

题干里写着「1. 单选题」，题型却被标成 `unknown`。

**根因**（`src/assets/app.js` 的 `scan()` 主路径）：

```js
var label = (el.getAttribute("data-type") || el.className || "").replace(/\s+/g,"");
out.push({idx:i, type:qtype(label), ...});
```

真机题目容器是 `DIV.wid750.singleQuesId`：既没有 `data-type`，class 里也没有「单选」字样。
题型只写在**题干首行**，因此 `qtype()` 恒返回 `unknown`。

**影响**（不只是日志难看）：

1. `paidType()` 拿不到题型 → 退化成 `single_choice`，多选题会被当单选查
2. 发给模型的 `batchText` 里题型是 `(unknown)` → prompt 里「judge 只填对/错、
   essay 输出正文」这些约束失效
3. `valueUsableForType()` / `tikuValueFitsType()` 的题型分支全部走「未知题型：宽松」
   → **B7 那道防线（布尔 true 不能当单选答案）在 unknown 下不生效**

**建议改法**：

1. 题型判定文本扩展为「`data-type` + `className` + 题干前 60 字」；
2. `qtype()` 里把「多选」规则放到「单选」之前，并补齐「单项选择 / 不定项 / 计算 / 分析题」
   等常见写法。补齐后 `多项选择题` 不含 `单选` 二字，两条规则的匹配范围已不重叠；顺序上仍
   建议多选先行 —— 判定文本由 `data-type`、`className`、题干首行三处拼接，可能同时出现两种字样。

```js
// scan()：判定文本加入题干首行
var headText=((el.innerText||el.textContent||"")+"").slice(0,60);
var label=((el.getAttribute("data-type")||"")+" "+(el.className||"")+" "+headText);

// qtype()：多选先行，并补齐写法
function qtype(t){
  t=(""+(t||"")).replace(/\s+/g,"");
  if(/判断|对错|正确或错误/.test(t))return"judge";
  if(/多选|多项选择|不定项/.test(t))return"multi";
  if(/单选|单项选择/.test(t))return"single";
  if(/简答|论述|名词|填空|计算|分析题/.test(t))return"essay";
  return"unknown";
}
```

`scan()` 的兜底路径（选择器全不命中时按 `orichoice` 反推题目容器）已经在调用
`qtype()` 时带上了 `className` 与 `textContent` 的前 40 字，并在结果仍为 `unknown` 时兜底成
`single`。主路径按上面改完后，两条路径的判定口径一致。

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

`task-work` 是**作业说明 / 列表页**（只有标题和时间），一个选项都没有。
`scan()` 正确识别出「无题」并打了 `scan-miss` —— 到这里都是对的。
**但引擎没有停下来**，继续把整页文本当一道 `page` 题去查题库、调模型。

**影响**：白花题库额度和模型 token；理论上还有把答案误填到说明页的风险。

**根因**：`pageKind()` 用 `/work\/(dowork|task|phone)/` 判作业页，`task-work` 也命中；
而后续没有「这页真的有题吗」的检查。

**建议改法**：在 `doScan` / `doAI` 之前加硬门控 —— 选项元素 ≥2（或有可编辑框），
且 `scan()` 出来的题不能全是 `page` 类型。

```js
/** 当前页是否真的「有题可答」 */
function hasRealQuestions(){
  try{
    var optCount=document.querySelectorAll("span[orichoice], .Answer span.choose, .Answer .choose, span.check").length;
    var editCount=document.querySelectorAll('textarea,[contenteditable="true"],input[type=text],.edui-body-container').length;
    if(optCount<2 && editCount<1) return false;
    var qs=scan();
    if(!qs || !qs.length) return false;
    for(var i=0;i<qs.length;i++){
      if(qs[i].type && qs[i].type!=="page") return true;
    }
    return false;
  }catch(e){ return false; }
}
```

主循环（`setInterval` 内，`app.js` 约第 939 行）有一处 `if(kind && autoGate(kind))`，需要在其前置同一个门控：

```js
var kind=pageKind();
if(kind && !hasRealQuestions()){ return; }   // 说明页/列表页：不查题库不调模型
```

桥重连分支（`app.js` 约第 71 行）同样需要补上：

```js
// 改前
if(ksnOn && pageKind()){ doScan(); doAI(); }
// 改后
if(ksnOn && pageKind() && hasRealQuestions()){ doScan(); doAI(); }
```

---

## 三、属于正常现象的三条

1. **`INJECT start` 出现 3 次** —— 对应 3 个不同 WebView 页面（`task-list` / `task-work` /
   `doHomeWork`），不是重复注入。`boot -> "dup"` 出现 2 次，是页面内重复注入被守卫挡住了，正常。

2. **`encrypt-jni: 验证通过` 抓不到** —— 多次冷启动均未捕获该行，原因是它打印得太早，
   logcat 环形缓冲被后续日志刷掉。此时 App 仍能正常登录、能拉作业列表，说明登录态与签名都没有问题。
   （这条只说明日志不可依赖，不能反过来说签名校验有问题。）

3. **列表页打 `scan-miss` 本身是好事** —— 说明诊断机制在工作，
   `ORIGINAL-BUGS.md` B4 里那个 `scandom` dump 就是为这种场景准备的。缺的只是
   「识别出来后要停手」，即上文问题 2。

---

## 四、与注入方式相关的注意事项：B9 与选中态判断

`ORIGINAL-BUGS.md` 记录了 17 条真机实测缺陷。其中与**答题逻辑**相关的
（B1/B2/B3/B6/B7/B8/B10/B11）在 `KSNStudy/` 这一版代码里已修复，smali 版基于该版本构建，
代码层面都已经包含这些修复。

**另有一条与「注入方式」强相关，仍需留意**：

### B9 · `ksnFallbackFill` 的选中态判断恒真

原实现用 `span[orichoice].checked` 判断选项是否已选中，而学习通的选中态根本不在这个 class 上
（`orichoice` 只是字母属性，选中样式挂在自身或祖辈节点上）→ 条件恒为真 → 每答完一题就无条件
点第一个选项 → 全选 A。

本仓库当前实现已经停用盲选：`ksnFallbackFill()` 只在 `ksnStatementSelected()` 为假时输出
提示 `未匹配到答案 -> 留空(不再盲选A)`，不点任何选项。

**这条的实际价值**：若后续要在 smali 层做「补答」或「答完校验」，判断「这题选上没有」时
**不要用 `orichoice` + `checked` 这套**，它在这个 App 上不可靠。可行做法是看点击后的 class 变化
（`.choose.check` 会加选中态），但各版本 class 名会变；建议先用 `ORIGINAL-BUGS.md` B5 里的
`qOptionEls/qOptionLetter` 拿到选项元素，再检查其自身与祖辈 class 是否含
`selected/checked/active`。`ksnStatementSelected()` 已经实现了这种多级祖先探测，可直接复用。

---

## 五、建议改法汇总

| # | 位置 | 改动 | 回归方式 |
| --- | --- | --- | --- |
| 1 | `src/assets/app.js` · `scan()` / `qtype()` | 题型判定加入题干前 60 字；`qtype()` 多选先行并补齐写法 | `tests/autofill_test.js` 追加一组题型识别用例（单选、多选优先、判断、简答，4 个断言） |
| 2 | `src/assets/app.js` · 新增 `hasRealQuestions()`，主循环与桥重连两处调用点前加门控 | 无选项且扫不出非 `page` 题 → 直接 return | 真机进作业说明页，确认不再出现 `KSN-TIKU` / `KSN-AGNES` 调用日志 |

以上改动均为定位后的建议实现，**未提交到本仓库**。应用后按上表回归：
`node tests/autofill_test.js` 应全绿。
