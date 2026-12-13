# 数字分身（完整记忆）· 记忆数据契约

> 台账行 `reczz28dbAZs4wq1`「数字分身（完整记忆）」P1 的数据契约输入，配合 `docs/MEMORY-LAYERS-2026-12-01.md` 三层设计使用。
> **这是设计态数据契约，不是实装**：本轮不碰一行代码、`core` 仍不引任何外部 SDK/记忆服务。本文描述"记忆条目长什么样、放哪、留多久、隐私边界在哪"，与层是否已实装无关。
> 日期：2026-12-13。分层依据=实读上游源码树得到的三层形状（PIPECAT-EVAL §7.3），不是"我们已经有用户画像"。现状是"有历史、没记忆"（APP-ROADMAP §二-5：无用户画像）。
>
> **12-13 owner 合流拍板（两份合成一套，本文仍是条目结构基线）**：范围/家底页/批次门槛/域整合见 `docs/TWIN-MEMORY-IA-2026-12-13.md` §0。
> 两处**只收紧不放宽**的默认值改动落在本文口径上：① §4.2 的 `GATED_C` 在实装里**默认不带**——L2 摘要与 L3 字段一律要隐私中心逐条显式开启才允许出网；② L3 各 `kind` 增加"久未使用只沉底（停止上行 + 家底页标注），**不自动删除**"的派生标记（`retention` 仍 `UNTIL_DELETED`）。
> 其余条目结构（统一信封、`STUB` 永不落库、车牌掩码、`source`/`sensitivity` 三档、`clear()` 级联、L3 `egress=NEVER`）**一字未改**；域标签 `domains` **已定：批 A 不进信封**，域走读取侧推导，批 B 有检索实例再带"上行面评估"提案。
> **12-13 同日再定（来源＝PM 侧对两份稿的追问答复，记在 `TWIN-MEMORY-IA` §8/§9/§10）**：批 A 的中文压缩**不选模型**，先用规则/抽取式压缩；端侧小模型是"规则式称出 L2 有效"之后的第二步，云端摘要不默认。本契约 §3 那句"用本地小模型则不出"与 §4.2 `CONTEXT_ONLY` 预留位因此仍在原位待启用，**条目结构与出网档位定义未改**。

---

## 1. 三层与条目归属

记忆条目按三层归属，字段同构（§2），但落点、出网、保留期三者各不同。

| 层 | 记什么 | 上游同形状件 | 我们的落点 | 出手机吗 | 保留期 |
| --- | --- | --- | --- | --- | --- |
| **L1 本轮上下文** | 这一轮问答原文 + 轮次 id + 人格 + RCS 前缀段 | `llm_context.py` | 已有 `SQLiteChatStore`（1.29.13 起带轮次 id） | 问模型时必然出（现状，受 A 进门闸管） | 会话窗口内，窗口滚动淘汰 |
| **L2 压缩摘要** | 每 10 轮把旧话压成事实要点（谁/常去哪/家里几口/口味） | `llm_context_summarizer.py` + `SummaryAppliedEvent` | 新增纯函数 + `memory_summary` 表 | 摘要当 system 附录喂模型 → 出网闸（C）管 | `ROLLING`：被新摘要取代后淘汰；最多留 1 条 |
| **L3 结构化画像** | 可字段化偏好/地点/称呼，一条一项，可改可删 | `services/mem0/memory.py`（只借形状，不接服务） | 本地 `memory_profile` 表 + 本地抽取器 | 默认**不**出手机（`egress=NEVER`） | `UNTIL_DELETED`：直到用户删/家底页移除 |

> L3 不接 Mem0：它绑外部服务，画像走云撞 `reczz28dbAZs2YkH`「敏感信息尽量本地模型，必要才走云端」与 owner「敏感信息只能本机存储、不上云」。将来要接外部记忆服务必须过出网闸并单独拍板。

---

## 2. 记忆条目结构（统一信封）

三层条目共用下面这套字段（部分字段某层可为 `null`）。序列化为 JSON 对象，字段名与样例一致（`memory-sample-2/3-*.json`）。

| 字段 | 类型 | 说明 | 示例 |
| --- | --- | --- | --- |
| `id` | string | 稳定唯一 id，格式 `<layer>/<kind>/<sha8>`；sha8 由 content+provenance 算 | `L3/TASTE/1d8f7b62` |
| `layer` | enum | `L1_CONTEXT` / `L2_SUMMARY` / `L3_PROFILE`，见 §1 | `L3_PROFILE` |
| `kind` | enum | 层内子类型，见 §2.1 | `FREQUENT_PLACE` |
| `content` | string | 正文。**已脱敏后**的文本（红线过滤后的结果，见 §5） | `怀柔农家院（用户起名）` |
| `structured` | object\|null | 结构化附加字段，按 kind 定（见 §2.1）；无则 `null` | `{"grid":"40.3N/116.6E","precisionKm":1}` |
| `source` | enum | 来源档位，见 §2.2 | `USER_EXPLICIT` |
| `createdAtMs` | Long | 条目产生那一刻的 Unix 毫秒，**不是写入时刻现补** | `1797122040000` |
| `lastUsedAtMs` | Long | 最近一次被喂进模型/被使用的时刻；从未=0 | `0` |
| `provenance` | string[] | 来源轮次 id 数组，支撑"AI 记住的东西可解释"；L2/L3 必填 | `["t3"]` |
| `storage` | enum | `LOCAL` / `CLOUD`。**本轮全部 `LOCAL`**，`CLOUD` 为预留、未启用 | `LOCAL` |
| `egress` | enum | 出网档位，见 §4.2 | `NEVER` |
| `sensitivity` | enum | `PUBLIC` / `PERSONAL` / `SENSITIVE`，见 §5.1 | `PERSONAL` |
| `retention` | enum | 保留策略，见 §3 | `UNTIL_DELETED` |
| `redacted` | bool | 是否经过脱敏/掩码 | `true` |
| `visible` | bool | 家底页是否可见。**L3 六字段必须 true** | `true` |
| `deletable` | bool | 是否可单条删。**L3 六字段必须 true** | `true` |
| `supersedes` | string\|null | 仅 L2：本摘要取代的旧摘要 id；首条为 `null` | `null` |

### 2.1 `kind` 层内子类型

- **L1**：`TURN`（一轮问答，附带轮次 id/人格/RCS 前缀段，形状随现有 `SQLiteChatStore`）。
- **L2**：`FACT_SUMMARY`（事实要点压缩段）。
- **L3**：字段**先定死 6 个**，不扩字段除非重新拍板：

| kind | 中文 | structured 约定 |
| --- | --- | --- |
| `FORM_OF_ADDRESS` | 称呼 | `null` |
| `FAMILY_ADDRESS` | 家人称呼 | `null` |
| `FREQUENT_PLACE` | 常用地点 | `{label, grid, precisionKm}` — 只存用户自起名 + 粗网格 |
| `TASTE` | 忌口/口味 | `null` |
| `VEHICLE_HABIT` | 用车习惯 | `{plateMasked, habit}` — 车牌必掩码 |
| `REMINDER_PREF` | 提醒偏好 | `{hour, minute, topic}` |

> L3 每个字段都必须能在家底页看到并删掉——**看不见、删不掉的记忆不做**（§5.3）。

### 2.2 `source` 来源档位

| 枚举名 | real | 含义 | 落库 |
| --- | --- | --- | --- |
| `USER_EXPLICIT` | true | 用户明确说出来的事实 | 是（可进模型事实表） |
| `DERIVED` | true | 我们自己的抽取器从多轮推出来的摘要 | 是（须带 provenance，可解释） |
| `STUB` | false | 演示编造 | **永不落库、永不进模型正文**；demo 角标"示意记忆" |

- 模型侧**只读不写库**：写入一律走我们自己的抽取器；`real=true` 才进模型事实表，这一闸在 core 把死。
- 本批 L2 为 `DERIVED`，L3 为 `USER_EXPLICIT`；`STUB` 只在演示开关下出现（见样例② `stub_excluded`）。

---

## 3. 存哪：本地 / 云端

- **本轮三层全部 `storage=LOCAL`**：L1 现有 SQLite；L2 `memory_summary` 表；L3 `memory_profile` 表。都在本机。
- **L3 默认不出手机**：`egress=NEVER`，画像含称呼/家人/地点/口味，属个人敏感边界，不上云、不进外部记忆服务。
- **L2 是唯一可能出网的记忆**：摘要作为 system 附录喂模型，走 `ContextGate` 的 C 出网闸判定（`egress=GATED_C`）；用本地小模型则不出。中文压缩**批 A 不选模型**（12-13 已定：先规则/抽取式，称出有效再评端侧小模型，云端摘要不默认）。
- **不引外部服务**：Mem0 等外部记忆服务本轮不接。`CLOUD` 枚举是预留位，接外部记忆服务必须与 owner 单独拍板 + 过出网闸，不在此契约授权范围。
- 安全边界照 AGENTS.md：合并 main / 数据库迁移 / 删数据 / 密钥操作必须人类确认；本契约产物仅文档与样例，不触发任何一类。

---

## 4. 保留期与清理

### 4.1 `retention` 策略

| 策略 | 适用层 | 规则 |
| --- | --- | --- |
| `ROLLING` | L2 | 每 10 轮压一次；新摘要 `supersedes` 旧摘要，旧的淘汰；喂模型时最多带 1 条最近摘要 |
| `UNTIL_DELETED` | L3 | 长期留，直到用户在家底页删该字段或 `clear()` |
| （窗口淘汰） | L1 | 随会话窗口滚动；`CHAT_WINDOW` 关时**摘要也不许跨窗** |

### 4.2 `egress` 出网档位

| 枚举名 | 含义 | 判定 |
| --- | --- | --- |
| `NEVER` | 永不离开手机 | L3 固定 |
| `GATED_C` | 过 ContextGate 的 C 出网闸判定后才可能出 | L2 喂模型时 |
| `CONTEXT_ONLY` | 仅进本机模型上下文，不出网 | 预留（本地小模型方案） |

> 门闸沿用一份声明表 `allow(field, persona, profile)`：**A 内容档管进门、C 出网闸管出门**，同一份表换判定方向，不为记忆另起一套（PIPECAT-BORROW §4、PARENTAL §1.1）。判定结果可进日志，**字段值不许进日志**。

### 4.3 清空必须级联

- 现有"清空所有对话"只清 L1 的话，**必须连带清 L2/L3**——否则"删了聊天 AI 还记得"是隐私事故，不是体验瑕疵。
- 每层都要有 `clear()`；L3 六字段另外支持单条删（家底页）。

---

## 5. 隐私边界（红线，照现有口径抄，不新发明）

### 5.1 `sensitivity` 与三不进

- `SENSITIVE` 类：**凭据、健康数据、精确位置轨迹 —— 不写进 L2/L3**。摘要会被反复喂给模型，写进去≈永久上云。
- 健康数值走体征线（`TK8 VitalStore`），不进记忆层；抽取时直接丢弃（样例② `rejected` t5/t6）。
- 这类值的判定结果可记日志，**值本身不进日志、不入库**。

### 5.2 地点与 PII 脱敏

- L3「常用地点」存**用户自己起的名字 + 粗略网格**（`grid` + `precisionKm`），**不存原始轨迹/精确门牌**（样例② `rejected` t3 把"红螺路18号"丢掉，只留"怀柔农家院"）。
- 车牌等个人标识落库前掩码（样例② `沪A12345` → `沪A·****5`）。

### 5.3 可见、可删、可解释

- 每条记忆带 `source` + `createdAtMs` + `provenance`；**删得掉、看得到**（家底页）。
- L3 六字段每个都要在家底页可见（`visible=true`）可删（`deletable=true`）——待家底页加"AI 记了你这些"一块后现场问用户想不想被记（未称）。
- 模型侧只读不写库；AI 自己记住的东西必须可解释（provenance 追到具体 turnId）。

### 5.4 通道纪律

- 本设计**不新增下行 frame、不新增 cmd**；真要做 UI 走四张表一起改那条纪律。
- 会话窗口 `CHAT_WINDOW` 关时摘要不许跨窗，写进 L2 判定，避免"隔夜还接着聊"事故。

---

## 6. 尚未称/未定（不冒充）

| 问题 | 现状 |
| --- | --- |
| 摘要能否改善多轮指涉 | 未称——需 20 轮人工打分看"上次/你家/常去"用对没有 |
| 中文压缩用哪个模型 | **12-13 已定顺序**：批 A 用**规则/抽取式**（不引模型）→ 称出有效再评端侧小模型 → 云端摘要不默认、要用单独拍板。落点见 `TWIN-MEMORY-IA-2026-12-13.md` §9，本契约 §3 的 `GATED_C`/`CONTEXT_ONLY` 定义不变 |
| 用户是否愿意被记这些字段 | 未称——等家底页加展示后现场问 |
| 与数字钥匙账号体系怎么合（谁的身份） | 未称——钥匙行 `reczz28dbAZs4YSa` 先落 |
| 是否接外部记忆服务（Mem0 等） | 未拍——需单独拍板 + 过出网闸 |

---

> 三段模拟样例见 `memory-sample-1-raw-turns.json`（原始轮次）→ `memory-sample-2-extracted-entries.json`（抽取候选，含红线拦截）→ `memory-sample-3-memory-store.json`（落盘三层快照）；导读见 `MEMORY-SAMPLE-GUIDE.md`。样例为模拟数据，非真实会话。
