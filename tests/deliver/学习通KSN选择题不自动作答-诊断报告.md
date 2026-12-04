# 超星学习通 KSN 注入 · 选择题不自动作答 诊断报告

**诊断日期**：2026-12-04
**设备**：真我 GT5 Pro / ColorOS 16 / Android 36 / 无 Root
**目标**：学习通 7.0.6（`com.chaoxing.mobile`，pid 32166）+ [shierpuzi/chaoxing-smali](https://github.com/shierpuzi/chaoxing-smali) KSN 注入框架
**试卷**：ROS / Linux 命令（单选 6 + 多选 4 + 填空 2 = 12 题）

> 本报告只做诊断，未修改注入源码任何一行。

---

## 一、结论摘要

**选择题（含多选）完全不点、简答题却能填进去**，不是单一 bug，而是**五条缺陷叠加**的结果：

| # | 缺陷 | 直接后果 |
|---|---|---|
| 1 | 题干被页面框架文字污染 | 题库查不到 → 命中率 1/10，且**串到别的卷子的答案** |
| 2 | 题型判定 `qtype()` 全返回 `unknown` | 下游无对应分支处理 |
| 3 | 模型返回 `<title>` 垃圾，过滤没拦住 | 取字母得到 `TITLE`，匹配不到 A/B/C/D → 一个选项都不点 |
| 4 | `scan()` 只扫当前可视屏 | 12 题只认到 10 题 → 按序兜底整体错位 |
| 5 | 填空通道把所有答案拼一串塞第一个框 | 多空题全糊在第 1 空，看起来「简答能填」实则是脏数据 |

一句话：**选择题不是"没答对"，是"压根没点"**——`_filled` 始终为 0，日志明确写着 `已取到答案但未填进去 (10 题) · 停在本页不翻`。

---

## 二、日志实录（关键证据）

```
KSN-TIKU: hit[付费库] (unknown) → 躁动时给哌替啶
KSN-TIKU: hit[付费库] (unknown) → 不可调整性
KSN-TIKU: hit[付费库] (unknown) → 肢体语言
KSN-AGNES: ask apiLen=24 keyLen=35 model=deepseek-flash url=https://api.deepseek.com/responses
KSN-AGNES: 题 库 1/10 命 中, 其 余 模 型
KSN     : answerResult = "已取到答案但未填进去 (10 题) · 停在本页不翻"
KSN     : raw = {"answers":[
              {"qid":"q0","value":"&lt;title&gt;"},
              {"qid":"q1","value":""},
              {"qid":"q2","value":""},
              ...
              {"qid":"q9","value":""}]}
```

三个数字：**试卷 12 题，引擎认到 10 题，实际填进去 0 题。**

另有一条值得注意的现象：`KSN-TIKU` 命中的答案是 `躁动时给哌替啶`（药理/护理）、`肢体语言`（沟通课）、`不可调整性`——**全部来自其它课程的历史题库**。这说明题库检索用了一把"脏题干"，被相似度匹配到了别的卷子。

---

## 三、根因逐条分析

### 根因 1 · 题干混入页面框架文字（最关键）

日志中发给模型的题干原文：

```
[0] (unknown) 标记
单选题 （共6题，30.0分）
3.（5.0分）

在运行所有ROS程序前要运行哪个指令？

A
rosrun
B
rosmsg
C
roscore

D
rosservice
```

`app.js:243`：

```js
out.push({idx:i, type:qtype(label),
          stem:(el.innerText||"").trim().slice(3000?0:0,3000),
          images:imgDataURLs(el)});
```

`QBOX_SEL`（`app.js:123-127`）包含 `.singleQuesId` / `.wid750` / `[class*=QuesItem]` 等，在这张卷子上命中的是**包含顶部工具栏与题型表头的祖先容器**。`innerText` 于是把 `标记`、`单选题 （共6题，30.0分）`、`（5.0分）` 全卷进题干。

**后果**：题库查询用脏文本 → 几乎全 miss → 退回模型；命中的少数几条也是别的卷子的题。

**修复方向**：题干要排除元信息与表头节点，而且**必须精确匹配**，不能用宽泛包含判断。参考我 `exam.py` 里的做法：

```python
META    = re.compile(r'^[（(]\s*\d+(\.\d+)?\s*分\s*[)）]?$')   # 只匹配「（1.0分）」
HEADER  = re.compile(r'^(单选题|多选题|判断题|填空题|简答题)')
HEADER2 = re.compile(r'[（(]\s*共\s*\d+\s*题')
```

> 踩过的坑：早期用 `'(' not in t[:2]` 排除元信息，把「在()条件下黄曲霉容易生长。」这种**正常题干**也杀了；用 `'共' not in t` 又把「公共危机具有()的特点。」杀了。

---

### 根因 2 · `qtype()` 全返回 `unknown`

`app.js:119`：

```js
function qtype(t){
  t=(t||"").replace(/\s+/g,"");
  if(/判断|对错/.test(t))return"judge";
  if(/单选/.test(t))return"single";
  if(/多选/.test(t))return"multi";
  if(/简答|论述|名词|填空/.test(t))return"essay";
  return"unknown";
}
```

传入的 `label`（`app.js:242`）：

```js
var label=(el.getAttribute("data-type")||el.className||"").replace(/\s+/g,"");
```

真机考试页的题目容器**没有 `data-type` 属性，class 里也不含「单选/多选」字样**——题型文字在**子节点**里（`单选题 （共6题，30.0分）` 是独立的 div/span）。所以 `label` 拿到的是 `singleQuesId` 这类纯英文 class，正则一个都不中 → 全部 `unknown`。

日志里 `(unknown)` 反复出现，印证此点。

**修复方向**：从**容器文本内容**取题型，不要在 class 上取：

```js
var t = qtype((el.innerText||"").slice(0, 80));   // 用文本，不用 class
```

---

### 根因 3 · 模型返回 `<title>`，过滤放行

模型返回 `value = "<title>"`（日志转义为 `&lt;title&gt;`）——它把页面 `<title>` 标签当答案吐了出来。

`app.js:381-386` 的过滤只挡三种：

```js
answers=(answers||[]).filter(function(a){
  var v=(a&&a.value==null?"":""+(a.value));
  return v.trim()!="" && !/^ERR:?/i.test(v) && !/^HTTP\s*[45]\d\d/i.test(v)
         && !/"error"\s*:/i.test(v);
});
```

`<title>` 完全绕过。

接着 `_lettersOf()`（`app.js:472`）：

```js
function _lettersOf(ans){
  return (""+(ans&&ans.value==null?"":ans.value)).toUpperCase().replace(/[^A-Z]/g,"");
}
```

`<title>` → 去掉非字母 → `TITLE` → 取到字母 **T/I/L/E**，与选项 A/B/C/D 全不匹配 → `clicked=false` → `_filled` 不增长 → 最终 `return 0`，调用方看到 0 就"停在本页不翻"。

**修复方向**：加硬校验——选择题的答案必须**是选项字母，或能在该题选项文本里匹配上**，否则整条丢弃：

```js
function validForChoice(ans, group){
  var ch = _lettersOf(ans);
  if (ch && /^[A-H]{1,8}$/.test(ch)) return true;      // 纯字母才算
  var t = _normText(ans && ans.value);
  return t.length >= 2 && group.spans.some(function(el){
    return _normText(qOptionText(el)||"").indexOf(t) >= 0;
  });
}
```

另外建议把 `unknown` 类型兜底成"有 ≥2 个选项即视为选择题"。

---

### 根因 4 · `scan()` 只扫当前可视屏 → 12 题只认到 10 题

`app.js:216` 的 `scan()` 靠 `pick(QBOX_SEL)` 一次性收集，**只覆盖当前渲染出来的部分**。

第 11、12 题是竖排大填空（第 12 题有 6 个框，一屏只显示 1~2 个），选择器没扫到 → 少 2 题。

于是 `groups.length`（10）与 `answers.length` 不一致，`_pickAnswerFor()`（`app.js:454`）走到按序兜底：

```js
if(groups.length===allAnswers.length) return allAnswers[gIdx]||null;
```

题数不匹配时整体**错位**：第 5 题的答案可能被拿去填第 3 题。

**修复方向**：长页面必须**滚动 + 多次扫描 + 按题干去重合并**。题数不匹配时应**拒绝填充**，不要猜。

> 同类陷阱提醒：`uiautomator dump` 有 **65535 字节硬上限**，超出即截断，XML 尾巴断在半个节点上。实测综合题那页正好卡在这个数，被吞掉的是（1）（2）两小问。Web 侧如果用 `document.body.innerText` 且加了 `slice()` 上限，也有类似风险。

---

### 根因 5 · 填空通道把所有答案拼一串塞第一个框

`app.js:519-530`：

```js
var fv="";
for(var fxx=0;fxx<answers.length;fxx++){
  fv+=" "+(answers[fxx]&&answers[fxx].value==null?"":answers[fxx].value);
}
fv=fv.trim().replace(/^[A-Z]{1,3}[\s、,，.]*|^[0-9]+[\s、,，.]/,"");
var ta=document.querySelector('input[type=text],input:not([type]),textarea,[contenteditable="true"],...');
if(ta && fv.length){ setNativeValue(ta, fv); }
```

**这就是你在卷面上看到的怪现象**：第 11 题第 1 空里塞着 `srv ros::init(...) robot_info::robotName "/set_robot_name" ...` 整串 10 个答案；第 12 题第 1 空里塞着 6 个答案的拼接。

`querySelector` 永远返回**第一个**输入框，多空题必然全糊在第一空。

**修复方向**：多空题按空逐个定位。学习通的多空是**多个独立 EditText**，要按顺序取 `querySelectorAll` 的第 N 个，而不是 `querySelector`。

---

## 四、需要修的代码位置清单

| # | 文件:行 | 问题 | 修法 |
|---|---|---|---|
| 1 | `app.js:123-127` `QBOX_SEL` | 命中的祖先含工具栏/表头 | 收窄选择器，或取「含 ≥2 个 `span[orichoice]` 的**最深**祖先」 |
| 2 | `app.js:243` `stem: el.innerText` | 题干混入 `标记`/`单选题（共6题）`/`（5.0分）` | 排除表头与元信息节点，精确正则匹配 |
| 3 | `app.js:242` `label` | 题型在子节点，不在 class | 改从容器文本取 |
| 4 | `app.js:119` `qtype()` | 拿不到就 `unknown`，无兜底 | `unknown` + 有 ≥2 选项 ⇒ 选择题 |
| 5 | `app.js:381-386` 答案过滤 | 只挡 3 种错误 | 加「必须是选项字母或能匹配选项文本」硬校验 |
| 6 | `app.js:472` `_lettersOf()` | `<title>` → `TITLE` | 限制为 `/^[A-H]{1,8}$/` |
| 7 | `app.js:519-530` 填空 | 所有答案拼一串塞第一个框 | 多空按 `querySelectorAll` 索引逐个填 |
| 8 | `app.js:216` `scan()` | 只扫当前可视屏，漏 2 题 | 滚动 + 多次扫描 + 去重合并 |
| 9 | `app.js:454` `_pickAnswerFor()` | 题数不符时按序兜底 → 错位 | 不匹配时拒绝填充，别猜 |

---

## 五、致命副作用：脏数据在实时写卷

日志显示 `reVersionSubmitTestNew` 接口被持续调用（`tempSave=true`）：

```
DUMP {"kind":"xhr","url":"/exam-ans/exam/test/reVersionSubmitTestNew?...&tempSave=true...","method":"POST"}
DUMP {"kind":"xhr-resp","status":200,"preview":"{\"msg\":\"提交成功\",...}"}
```

**意味着**：修好之前，KSN 每跑一轮都在把错误答案（`<title>`、错位答案、拼接脏串）暂存到卷子上。建议修复期间先关掉自动答题开关，否则卷面状态一直在被覆盖。

---

## 六、另一会话（我这边脚本）遇到的同源问题，供对照

我自己的 `exam.py`（走 adb + uiautomator 控件树，与 KSN 的 DOM 方案不同）在这张卷子上也踩了两个坑，性质与 KSN 的问题同源，一并供参考：

**1. 选项容器全 `clickable=false`**

旧逻辑「容器 `clickable=false` 即已选」在这页会把 A/B/C/D **全部判成已选**，`pick()` 于是跳过所有字母——卷面全空且**不报错**。

修复：加 sanity check——若所有选项都 false 且 ≥2 个，判 `sel_by='unreliable'`，改用像素采样（选中行底色偏蓝，实测未选中 `(252,252,252)` → 选中后 `(242,251,255)`，**B−R 从 0 变为 13**）。

**2. 高度 0 的假输入框**

第 12 题 6 个框中有 5 个报 `[101,1665][1162,1665]`（高度 0），点击 `cy` 毫无反应。修复：`focus_blank()` 检测 `h < 40` 时先滚动重试。

**共性教训**：**别把「读不到」当成「没有」**。这两个 bug 和 KSN 的根因 1/3/4 是同一类错误——静默失败。今天所有问题都是「看起来没事，其实一个都没填」。

---

## 七、卷面当前状态（如实交代）

### 第 11 题（10 空，20 分）—— 已完成

| 空 | 答案 |
|---|---|
| 1 | `srv` |
| 2 | `ros::init(argc, argv, "robot_client")` |
| 3 | `robot_info::robotName` |
| 4 | `"/set_robot_name"` |
| 5 | `"099"` |
| 6 | `client.call(info)` |
| 7 | `"/set_robot_name"` |
| 8 | `callBack` |
| 9 | `ros::spin()` |
| 10 | `"设置姓名成功"` |

题目要求「设置 robot 新名字为**各自学号后三位**」，学号 <学号> → 后三位 `099`，故第 5 空填 `"099"`。

### 第 12 题（6 空，30 分）—— 已完成

| 空 | 答案 |
|---|---|
| 1 | `advertise<std_msgs::String>("/chat_data", 10)` |
| 2 | `chat_pub.publish(msg)` |
| 3 | `const std_msgs::String::ConstPtr&` |
| 4 | `ros::init(argc, argv, "chat_listener");` |
| 5 | `subscribe("/chat_data", 10, chatCallback)` |
| 6 | `ros::spin()` |

两题都经过**逐空回读校验**，6/6 与 10/10 全部匹配。

### 选择题 1~10 —— 空着

按你的要求，选择题我没碰，留给你自己写。

---

## 八、修复验证建议

修完后建议这样验收，避免"看起来修好了"：

1. **关掉题库**（清空 `TIKUHAI_KEYS`），只让模型答。模型答对的部分能正常点上，说明填充链路通了。
2. **看日志的 `_filled` 数值**——必须是 `>0`。只要还是 `已取到答案但未填进去`，就是没修好。
3. **选一张有 3 个以上空的填空题**，确认每空各就各位，不是全糊在第一空。
4. **检查 `scan()` 的题数**必须等于卷面题数（日志里 `X/10` 的 10 要变成 12）。
5. **验证串题**：故意构造题干前带 `标记`/`（5.0分）` 的页面，确认不会命中别的课程题库。
