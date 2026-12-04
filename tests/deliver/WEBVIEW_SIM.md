# 手机 WebView 等价考试页仿真器 + 自动验证

> 2026-12-04 · 对应 task-4
> 目的：不再靠真考试，也能反复验证「选项到底有没有被选中」。

---

## 0. 一句话结论

真机上「日志说填了、卷面一个没选」这个 bug **能被复现，而且能被复现得非常稳定**：
在同一份 DOM 上，把选项的绑定方式从 `click` 换成 `touchend`，`__ksnAutoFill` 的返回值
和卷面的实际选中状态立刻脱钩（返回 7，卷面 1/8）。

但 **`ksnTap` 并不是这个 bug 的修复**。实测下来它在 touchend-only 页面上一条都点不中，
原因很具体：它把普通 JS 对象当成 `Touch` 塞进 `changedTouches`，
`new TouchEvent()` 在 WebIDL 层直接抛 `TypeError`，而这段被 `try{}catch(_){}` 静默吞掉了。
把 `new Touch()` 用对之后，touchend 页面才真正点得中。

---

## 1. 文件清单

| 文件 | 作用 |
|---|---|
| `tests/deliver/exam_webview_sim.py` | HTTP 仿真服务，`?bind=click/touch/both/both-naive` |
| `tests/deliver/sim_dom.js` | DOM 桩 + 考试页语义（**唯一权威实现**，node 与浏览器共用同一份结构） |
| `tests/deliver/sim_questions.json` | 题库 + 期望答案（页面与验证脚本共读） |
| `tests/deliver/verify_sim.js` | 主验证脚本：抠 app.js 真实函数，跑绑定 × 点击实现矩阵 |
| `tests/deliver/browser_selftest.js` | 用真实 Blink（headless Chrome）复核上面的结论 |
| `tests/deliver/sim_touch.png` | `bind=touch` 页面的实拍（含自检表） |

**只新增了这些文件。** `KSNStudy/src/**`、`tests/exam_fix_test.js`、`tests/autofill_test.js`
一个字都没改。

---

## 2. 怎么起

### 2.1 仿真服务

```bat
python tests/deliver/exam_webview_sim.py            :: 默认 8791
python tests/deliver/exam_webview_sim.py 9000       :: 指定端口
```

浏览器打开：

```
http://127.0.0.1:8791/?bind=touch      ← 真机行为（默认）
http://127.0.0.1:8791/?bind=click      ← 对照：裸 .click() 能成功
http://127.0.0.1:8791/?bind=both       ← 两者都绑 + 页面防重
http://127.0.0.1:8791/?bind=both-naive ← 两者都绑但不防重
```

页面上有三个按钮，**同一份 DOM 上直接对比**：

- `裸 .click()`
- `ksnTap 源码版`（照 app.js 现状抄的）
- `ksnTap 合成修正`（`new Touch()` + click 只发一次）

点完看「③ 卷面结果」那一块，「实际」列会当场变色。

### 2.2 自动验证

```bat
node tests/deliver/verify_sim.js          :: 主验证（DOM 桩）
node tests/deliver/verify_sim.js -v       :: 同上，附带每题细节
node tests/deliver/verify_sim.js --json   :: 机器可读

:: 需要仿真服务已在跑
node tests/deliver/browser_selftest.js    :: 真实 Blink 复核
```

两个脚本都是**断言式的**：结论不符就 `exit 1`。

### 2.3 让学习通自己的 WebView 加载它（可选，需 root）

```bat
adb root
adb shell "mount -o rw,remount /system"
adb shell "echo '10.0.2.2 mooc1-api.chaoxing.com' >> /system/etc/hosts"
```

然后正常点进任意考试。**用完记得删掉那行**，否则真考试也打不开。

---

## 3. 页面结构（照 `work/REAL_DOM.md` §10 真机 realdom 实测）

```html
<div class="answerMain questionWrap singleQuesId ans-cc-exam paddBot100" data="886116859">
  <input type="hidden" name="type886116859"     value="1">        <!-- 1=多选 2=填空 -->
  <input type="hidden" name="questionId" id="questionId" value="886116859">
  <input type="hidden" name="typeName886116859" value="多选题">   <!-- 中文题型 -->
  <input type="text"   name="hidetext" style="display:none">
  <input type="hidden" id="answers886116859" name="answers886116859" value="">
  <div class="answerCon "><div class="pad30">
    <div class="tit">
      <span class="asFlagBtn"><span class="lb">标记</span></span>
      <h3>多选题 （共4题，20.0分）</h3>
      2.<span style="color:#999">（5.0分）</span>
      <p>服务的通信机制是？</p>
    </div>
    <div class="mulChoice answerList radioList " name="A">
      <span class="No">A</span>                                  <!-- 裸字母，无点号 -->
      <div class="answerInfo"><cc><p>双向</p></cc></div>
    </div>
    …
  </div></div>
</div>
```

题量覆盖：单选 4 选项、多选 4 选项、**多选 6 选项 A–F**、判断题、多空填空（2 空）。

**刻意放进去的歧义数据**：

| 题 | 陷阱 | 期望 |
|---|---|---|
| #2 | 选项 A 的**正文就是字母 `C`** | 答案 `"C"` 必须点 **C 选项**（正文 `.c`），不是 A |
| #3 | 选项 A 正文以 `#include` 开头 | 答案给正文原文，必须点 A —— 测「首字母误判」 |

---

## 4. 仿真到底仿真了什么（诚实边界）

### 4.1 真的做了的

| 能力 | 说明 |
|---|---|
| **真事件派发** | `el.click()` **只**派发 `click`，不派发 touch —— 跟浏览器一致。现有 `exam_fix_test.js` 的桩只把计数器 +1，所以根本表达不了「绑 touchend 点不动」 |
| **touchend 绑定** | `?bind=touch` 的选项上**没有** `click` 监听器（页面第 ① 块会当场列出真实监听器清单） |
| **选中态可判读** | 选中真的加 `.check_answer` / `.check_answer_dx`，能从 DOM 读回来，也有可见的背景/边框变化 |
| **单题翻页** | 一屏一题，上一题/下一题 |
| **`TouchEvent` 构造约束** | **照 Blink 来**：`changedTouches` 传普通对象会抛 `TypeError`（见 §5.2）。这是关键，放松了就会漏掉 `ksnTap` 的真实缺陷 |
| **`isTrusted`** | `dispatchEvent` 派发的事件 `isTrusted=false`，只有真用户事件才是 true。`verify_sim.js` 有开关单独测这一层 |
| **结果面板** | 每题「期望 / 实际 / 是否一致」直接显示 |
| **before/after 对比** | 同一页面上三个按钮，肉眼可验证 |

### 4.2 **没有**仿真的（不要拿它当依据）

| 没做 | 影响 |
|---|---|
| **拼图滑块** | 真机考试入口有它。它属于反自动化的一环，**滑不滑得过跟「选项能不能选中」没有任何关系**，仿真它只会增加噪音。页面顶部明确标注「本页不含滑块」，不假装有 |
| **单选题的选项容器真实 class** | `REAL_DOM.md` §10.2 明说单选页 realdom 样本未覆盖。本页按实测的 `.answerList` 渲染 —— 可能真机单选用了别的名字 |
| **选中态的真实 class** | 真机从未在真卷上点过选项，所以不知道命中时加的是什么 class。`.check_answer` / `.check_answer_dx` 来自**电脑网页版脚本**，在手机上可能是错的 |
| **真实网络/桥** | 没有 `kaKsnBridge`，所以 `ksnTap` 的第 ① 层（原生注入）在本仿真里恒不生效 |
| **真机 WebView 内核版本差异** | 本机 Chrome 与学习通内置 WebView 都是 Blink，WebIDL 约束一致；但**实际内核版本没核对过** |
| **`isTrusted` 是否真被 H5 使用** | 源码注释说实测到 `afterTap C checked=false`，**我无法独立证实**。所以这一层只作为「若真如此」的提示，不计入主断言 |

> 关于选中态 class：它只影响「怎么**判读**结果」，不影响「点得动点不动」这个本次要回答的问题。
> 绑定方式（谁接收哪个事件）才是决定成败的东西。

---

## 5. 验证结果

### 5.1 主矩阵（`node tests/deliver/verify_sim.js`）

```
点击实现                        绑定        逐题一致  未选中
修前（选项裸 .click()）         click       6/8       #6,#7
修前（选项裸 .click()）         touch       1/8       #1,#2,#3,#4,#5,#6,#7
修前（选项裸 .click()）         both        6/8       #6,#7
修前（选项裸 .click()）         both-naive  6/8       #6,#7
现状源码（ksnTap 三层）         click       4/8       #4,#5,#6,#7
现状源码（ksnTap 三层）         touch       1/8       #1,#2,#3,#4,#5,#6,#7
现状源码（ksnTap 三层）         both        4/8       #4,#5,#6,#7
现状 + 去掉原生注入             touch       1/8       #1,#2,#3,#4,#5,#6,#7
现状 + touch 用真 Touch         touch       6/8       #6,#7
现状 + click 只发一次           click       6/8       #6,#7
合成两处都修（无原生注入）      touch       6/8       #6,#7
现状 + 判断题落到选择题         touch       1/8       #1,#2,#3,#4,#5,#6,#7
合成两处修 + 判断题下放         click       8/8       —
合成两处修 + 判断题下放         touch       8/8       —
合成两处修 + 判断题下放         both        8/8       —
合成两处修 + 判断题下放         both-naive  6/8       #4,#5
```

逐题明细（`bind=touch`，修前）：

```
题   题型     期望      实际选中            返回  结论
#1   单选题   B         （空）              1     FAIL
#2   单选题   C         （空）              1     FAIL
#3   单选题   A         （空）              1     FAIL
#4   多选题   ACD       （空）              1     FAIL
#5   多选题   ACDF      （空）              1     FAIL
#6   判断题   A         （空）              0     FAIL
#7   判断题   B         （空）              0     FAIL
#8   填空题   advertise…（已填两空）        2     PASS
```

**注意「返回」列**：前 5 题 `__ksnAutoFill` 老老实实返回 `1`（说自己填了），
而卷面是空的。这就是真机日志 `filled 1/1` + 卷面没选的精确复刻。

对照 `bind=click`（同一份源码）：

```
#1   单选题   B         B                   1     PASS
#2   单选题   C         C                   1     PASS
#3   单选题   A         A                   1     PASS
#4   多选题   ACD       （空）              1     FAIL   ← ksnTap 双 click 把多选翻回去了
#5   多选题   ACDF      （空）              1     FAIL   ← 同上
#6   判断题   A         （空）              0     FAIL   ← 判断题独立 bug
```

### 5.2 真实浏览器复核（`node tests/deliver/browser_selftest.js`）

```
【bind=touch】  new Touch() 可用=true
题   题型     期望      裸.click()   ksnTap现状   合成修正
#1   单选题   B         空 ✘        空 ✘        B ✔
#2   单选题   C         空 ✘        空 ✘        C ✔
#3   单选题   A         空 ✘        空 ✘        A ✔
#4   多选题   ACD       空 ✘        空 ✘        ACD ✔
#5   多选题   ACDF      空 ✘        空 ✘        ACDF ✔
#6   判断题   A         空 ✘        空 ✘        A ✔
#7   判断题   B         空 ✘        空 ✘        B ✔

【bind=click】  （对照）
#1   单选题   B         B ✔         B ✔         B ✔
#3   单选题   A         A ✔         A ✔         A ✔
#4   多选题   ACD       ACD ✔       空 ✘        ACD ✔
```

**两个独立引擎结论一致**：手写 DOM 桩（`verify_sim.js`）与真实 Blink
（`browser_selftest.js`）给出同样的结果。所以 §5.1 那些结论不是桩造出来的假象。

`bind=click` 那一列（裸 `.click()` 全 ✔）就是**为什么之前所有桌面复现器都测不出来**：
它们绑的是 click。

---

## 6. 复现出了什么问题

按重要性排。

### 6.1 ★ 复现成功：`click` vs `touchend`

| | `bind=click` | `bind=touch` |
|---|---|---|
| 裸 `.click()` | 6/8（只有判断题挂） | **1/8** |
| 返回值 | 与卷面一致 | **返回 7，卷面 1/8** |

返回值与实际状态**脱钩**，就是真机症状。这条已用两个引擎分别确认。

### 6.2 ★★ 关键新发现：`ksnTap` 根本没修好，而且失败原因不是「页面不认合成事件」

`ksnTap` 在 touchend-only 页面上**同样一条都点不中**（1/8，跟修前完全一样）。

原因在 WebIDL 层就挂了，不是页面把事件忽略掉：

```js
// app.js 现状（L1041-1049）
var t = {identifier:Date.now(), target:el, clientX:cx, clientY:cy, …};  // 普通 JS 对象
return new TouchEvent(type, {…, changedTouches:[t]});
```

`changedTouches` 的类型是 `sequence<Touch>`，传普通对象构造函数直接抛：

```
TypeError: Failed to read the 'changedTouches' property from 'TouchEventInit':
           Failed to convert value to 'Touch'.
```

而这两行包在 `try{}catch(_){}` 里 → **异常被静默吞掉 → touch 事件根本没发出去**。

本机实测（`work/touch_probe2.html` 那种最小用例）：

| 写法 | 结果 |
|---|---|
| `changedTouches:[{identifier:1, target:el, …}]` | ✘ TypeError |
| `changedTouches:[new Touch({identifier:1, target:el, …})]` | ✔ 正常派发 |

证据链：把 `t` 换成 `new Touch({…})` 之后，`bind=touch` 从 **1/8 → 6/8**。

> 也就是说：**之前认定「ksnTap 修好了」的那次验证，测的不是 app.js 里的 ksnTap。**
> `tests/real_fix_verify.js` / `real_click_binding.js` 用的是**手写的** ksnTap
> （`changedTouches:[]` 空数组，不碰 WebIDL 约束），所以那个版本能过；
> 源码里的版本传的是普通对象，过不了。这个差别只有把真实源码抠出来跑才会暴露。

### 6.3 ★ 新发现：`ksnTap` 一次点击派发**两次** `click`

```js
try{ el.dispatchEvent(new MouseEvent("click",mo)); }catch(_){}   // L1053
…
try{ el.click(); }catch(_){}                                     // L1056  ← 又来一次
```

在**绑 click 的页面**上，一次点击 = toggle 两次 = 没选中。矩阵里直接可见：

```
bind=click：修前 6/8 → 现状 4/8（多选 #4 #5 被翻回去了）
删掉末尾 el.click() 后：6/8
```

这条是**新引入的回归**：`ksnTap` 把原本能用的 click 页面弄坏了。
而 both-naive 页面同理（4/8）。

### 6.4 ★ 新发现：判断题在任何绑定下都不填（与 touch 无关）

```
#6 判断题 期望=A 卷面=（空） 返回=0
#7 判断题 期望=B 卷面=（空） 返回=0
```

原因：`gtype==="judge"` 进判断题分支，用 `/^(对|正确|√)/` 去匹配**选项全文**。
而真实选项全文是 `"A对"`（`.No` 的 `A` + `.answerInfo` 的 `对`），
`_normText` 之后是 `"a对"` —— 两条正则都不中。

然后 L1372 附近注释写着「落不下去就往下走选择题逻辑」，但那个分支是 `} else {`：

```js
if(gtype==="judge"){
  … done=false 之后没有代码落下去 …
} else {
  // 选择题逻辑在这里，判断题根本进不来
}
```

`done=false` 之后**没有任何代码落下去** → 整题被丢弃，返回 0。

验证：把 `if(gtype==="judge")` 短路（`&&false`），在 `bind=click` 上隔离测试，
判断题从 0/2 → 2/2。

### 6.5 已知无解：`both-naive` 页面

页面同时听 `touch` 与 `click`、且自己不防重 → 一次完整触摸序列必然 toggle 两次。
两处都修后仍是 6/8。合成事件层面**解决不了**，只能靠「点完读回选中态，不一致再补一次」的闭环兜。

### 6.6 `isTrusted` 那一层（未证实，仅提示）

源码注释（L1012-1013）说实测到 `afterTap C checked=false`，并据此加了「原生注入优先」。
我在仿真里加了 `trustedOnly` 开关复刻这一层，结果是：

```
原生注入不可用时，就算把合成事件写对：
  bind=touch trustedOnly → 1/8（点不动）
```

也就是说，**如果**真机 H5 真的 checks `isTrusted`，那 JS 层无论怎么写都点不动，
只能走 `kaKsnBridge.ksnNativeTap`（系统注入 MotionEvent，`isTrusted=true`）。

**但这台仿真器无法证明这一点** —— 我没有在真卷上验证过。所以只作为「若真如此」的提示，
**不计入主断言**。

---

## 7. 建议（按性价比）

1. **`ksnTap` 里的 touch 改用 `new Touch()`**（最高优先级，且已证实有效）
   ```js
   var t = new Touch({identifier:Date.now(), target:el,
                      clientX:cx, clientY:cy, pageX:cx, pageY:cy,
                      screenX:cx, screenY:cy});
   ```
   包一层 `if(typeof Touch==='function')` 再试，没有构造器就走纯鼠标序列。
   改完 `bind=touch` 1/8 → 6/8。

2. **删掉 `el.click()` 或 `MouseEvent("click")` 其中一个**（零风险，且修回归）
   二选一即可，别两个都发。改完 `bind=click` 4/8 → 6/8。

3. **判断题分支里剥掉字母前缀再比**，或者干脆让 `done=false` 时真的落到选择题逻辑
   （把 `} else {` 改成「判断题失败后继续走选择题」）。改完判断题 0/2 → 2/2。

4. **别再用 `try{}catch(_){}` 静默吞掉 ksnTap 的异常**。
   §6.2 那个 bug 藏了整整一轮就是因为这个 —— 明明每次都抛错，日志里一个字都没有。
   至少 `ksnLog("ksnTap touch failed: "+e)`。

5. 复跑本仿真作为改动后的回归门：
   `node tests/deliver/verify_sim.js && node tests/deliver/browser_selftest.js`

---

## 8. 已知局限

- **`verify_sim.js` 用字符串替换打补丁**（在内存里改抠出来的那份副本，不动源文件）。
  app.js 正在被别人改，形状一变补丁就可能失效。所以脚本里带了 `patchReport()`
  自检：补丁没打上会直接报 `BAD` 并 `exit 1`，不会静悄悄给出假结论。
- **仿真器的题库是手写的**，不是从真卷抓的。覆盖了结构特征与歧义点，但不是真实题目。
- **没有 jsdom**（`require.resolve('jsdom')` 失败），所以用手写 DOM 桩 —— 这本来也是
  更合适的选择：jsdom 也不模拟「WebIDL 拒绝普通对象当 Touch」这种行为的一致性，
  而且真浏览器已经用 `browser_selftest.js` 覆盖了。
- **`bind=touch` 是「只绑 touchend」**。真机也可能绑 `touchstart` 或 `pointerdown`，
  本仿真只测了最常见的一种。

---

## 9. 复跑速查

```bat
python tests/deliver/exam_webview_sim.py 8791     :: 另开一个窗口

node tests/deliver/verify_sim.js                  :: 主验证
node tests/deliver/browser_selftest.js            :: 真实 Blink 复核
node tests/deliver/verify_sim.js -v               :: 看每题细节
node tests/deliver/verify_sim.js --json           :: 机器可读

:: 之前那批脚本（用的是手写 ksnTap，见 §6.2 的警告）
node tests/real_fix_verify.js
node tests/real_touch_binding_proof.js
```
