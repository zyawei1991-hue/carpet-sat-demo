# App/core 侧「场景识别 → 变装指令」对接设计稿

> 台账：`reczz28kGMyWgdSe`（[方案][P2] 对话自动识别场景 + 圆屏小羊自动变装）
> 方案依据：飞书文档 `NiK8dgSIVo2WXbxjdS8cmZ5fnSe`，owner 12-12 回帖同意
> 上游方案稿：`docs/SCENE-RECOGNITION-PLAN-2026-12-12.md`（作者 0ca，状态"先出方案"）
> 本文：2026-12-15 起草，2026-12-16 按 owner 拍板 B **定稿**。YdyWb·新机2。**只出设计文档，不改代码、不实现屏侧。**
> 定位：过审后的实装蓝图。凡"屏侧配合项"只定义调用侧契约，屏侧实现与素材不在本文范围。
> **拍板记录**：owner 12-16 拍板 B 方案——新增独立 `SceneKey`，story/english 只驱动换装、不改人格；本文按 B 定稿，§2.4 的 A 方案仅留作对照，不再作为待决项。

---

## 0. 范围与边界（先写死，避免越界）

| 属于本文（App/core 侧） | 不属于本文（屏侧配合项） |
|---|---|
| L1 词表 / L2 模型标注 / L3 投票滞回的落点 | `muse_pixel_set_outfit(int)` 的屏侧实现 |
| 场景→outfit 映射与决策 | 4 套变装 PNG 素材与烘焙帧组 |
| `state.ui.outfit` 字段写入与发送时序 | 装扮层渲染、过渡帧、帧预算评估 |
| 调用侧契约（怎么发、期望屏侧怎么接） | 屏侧固件改动 |

两件事继续解耦：①场景识别可独立验收（只换人格/记录，脸不变）；②变装依赖①的输出。本文把①的落点和②的接线一起定清楚，但②屏侧那半不实现。

---

## 1. 落点总表（五个要件 → 代码位置）

| 要件 | 落点（文件:符号） | 形态 | 备注 |
|---|---|---|---|
| L1 词表 | 新增 `core/ai/SceneRecognizer.kt` 内词表常量 | 新文件 | 纪律仿 `SosCopy.BANNED` / `KidsContentGate`：只收字面、判命中、不判语义 |
| L2 模型标注 | `core/ai/AiGateway.kt:ask`、`core/ai/Providers.kt` 的 `body`/`responsesBody`（system 提示） | 改现有 | 同一趟模型请求，不另发往返 |
| L2 行首解析 | `AiGateway.ask` 生成结果回收入口（剥 `[SCENE:x]` 行） | 改现有 | 解析失败=auto，**正文不受影响** |
| L3 投票+滞回 | `SceneRecognizer` 实例内环形缓冲；接入 `DialogBridge.kt:82 ask` 入账前 | 新逻辑+改现有 | 稳定器，不是识别器 |
| 场景→outfit 映射 | `SceneRecognizer` 出口 `recognizedOutfit()` + `core/protocol/ScreenLink.kt:517 UiState` 加 `outfit` 字段 | 新逻辑+加字段 | 加性字段，不升契约版本 |
| 写入 | `core/runtime/DemoRuntime.kt:957 noteScreenCard` 构造 `UiState(...)` 处 | 改现有 | 当前为位置参数，加字段时改命名参数 |
| 发送 | 现有 state 帧通道：`DemoRuntime.kt:651 pushState` / `:728 tickOnce` / `noteScreenCard` | 复用 | **不新增发送点** |
| 调用侧契约 | `state.ui.outfit`（int，0=日常）；屏侧读该键调 `muse_pixel_set_outfit(int)` | 协议约定 | 屏侧实现=配合项 |
| 安全红线圈定 | `CardPolicy.decide` 决议卡面；`noteScreenCard` 的 `mood` 决策同一处 | 约束 | SOS/越界等安全卡面不换装不换脸 |

---

## 2. 三层识别落点（L1 / L2 / L3）

主路是 L2（反正这轮过模型，顺手带一行场景标注）；真模型不可用（LocalRuleProvider / 离线）退 L1；L3 是稳定器。

### 2.1 L1 词表（0ms，命中即高置信）

- 落点：`SceneRecognizer` 内 `KEYWORDS: Map<SceneKey, List<String>>`，扩展现有 `isStoryAsk` 的路子到全场景。
- 初版词表沿方案 §2.2：story / english / family / vehicle / assistant(兜底)。
- 纪律：宁可漏判回 assistant / auto，不许把车主的车况问句抢给故事屋。
- 反例保护：已锁 vehicle 时 story 词不抢；混合句（同时命中两表）交 L3/维持现路由。

### 2.2 L2 模型标注（0ms，同一趟请求）

- system 提示追加：`回答第一行输出 [SCENE:xxx]，没有把握输出 [SCENE:auto]；这一行不计入正文。`
- 落点：`AiGateway.ask` 组装 system 处 + `Providers.kt` 各 provider 的 `body`/`responsesBody`（要与流式/非流式两条路都覆盖；注意 `disableThinking` 重试分支也要带）。
- 行首解析：`^\[SCENE:(\w+)\]`，在 answer 收口处剥掉该行再 `guard`/入账/回镜。
  - 解析失败或 `auto` → 维持现路由（技能表 → `Persona.of`），正文照常用。
  - 明确场景且与 L3 一致 → 换道，log 一行"自动识别 xxx ← '<原句>'"（现场可核）。
  - 明确场景但与 L3 冲突 → 不换，log 冲突行（宁可保守）。

### 2.3 L3 投票 + 滞回（0ms，抑制抖动）

- 落点：`DialogBridge.ask`（`:82`）在 `personaScene` 计算（`:93`）之前调用 `recognize(q, recentScenes, live)`。
- 规则：最近 N=5 轮 scene 投票取多数；换道后 3 轮内不回切（滞回）。
- 输出：`TurnScene?`（null=维持现路由），喂给现有 `personaScene` → 同一份 `Persona` / `KidsGate` / `Guard` 链，**不新建第二套路由**。
- 家长侧挂钩：识别出的 family/story 落亲子档，与 1.29.58 `KidsContentGate`/`KidsQuietHours` 自动衔接（分级/静默跟人格走，不另接线）。

### 2.4 落点冲突与拍板结论（✅ owner 12-16 拍板 B，本文按 B 定稿）

现有 `Conversation.kt:36` 的 `enum class TurnScene { vehicle, family, assistant }` **只有三值**；方案 §2.2 的 `story` / `english` 在当前代码中**没有对应枚举值**（story 现走 `isStoryAsk` 特殊分支，english 完全未落地）。曾给两条路，**owner 12-16 拍板 B**：

- **A（重构）**：给 `TurnScene` 扩 `story`/`english` 两值 → 要连带改 `Persona.of`、`screenSceneOf`、TurnDatabase 名字存储、亲子档判定。改动面大，本次 P2 不建议。
- **B（✅ 已定稿）**：L2 标注值域独立于 `TurnScene`，定义 `SceneKey` 含 `vehicle/family/story/english/assistant/auto`；只有 `vehicle/family/assistant` 参与人格换道，story/english **只驱动 outfit、不改人格**（人格仍归 assistant）。这样识别层与变装层各自演进、不互相绑死，且契合"两件事解耦"。

本文全文按 B 定稿，§3/§4 映射即最终形态。A 方案留作对照，不再执行。

---

## 3. 场景 → outfit 映射表

`outfit` 独立 int 枚举（建议值，待屏侧确认——见 §5.3）：

| 值 | 常量 | 来源 SceneKey | 装扮（方案素材） | 人格换道 |
|---|---|---|---|---|
| 0 | `DAILY` | assistant / auto / 解析失败 / 默认 | 小羊日常 | 否 |
| 1 | `CAR` | vehicle | 工装 | 是（Guardian） |
| 2 | `FAMILY` | family | 亲子陪伴 | 是（Family） |
| 3 | `STORY` | story | 讲故事帽 | 否（人格归 assistant，仅换装） |
| 4 | `ENGLISH` | english | 领结 | 否（人格归 assistant，仅换装） |

决策优先级（高→低）：
1. 用户手动锁场景（`ChatSceneId` chip）→ 钉住对应 outfit，自动识别只在 **AUTO 档**生效；
2. 安全卡面（SOS 倒计时 / 越界 / 紧急遮罩）→ **强制 0/不换**，无视识别结果；
3. L3 稳定后的识别结果 → outfit；
4. 兜底 → 0（DAILY）。

范围纪律：换装只在**对话卡与 idle 脸**生效；首页场景卡切换是手机自己的页，屏不知道也不该猜，**不触发换装**（方案 §3.3-2 口径）。

---

## 4. DemoRuntime 写入与发送时序

### 4.1 写入

- 在 `noteScreenCard`（`DemoRuntime.kt:957`）构造 `UiState` 处写入 `outfit`。当前是位置参数 `UiState(d.card, mood, screenTzMin, screenPage)`，加字段时改**命名参数**，避免错位。
- `outfit` 决策来源：`SceneRecognizer` 输出的 `autoOutfit` + runtime 内的手动锁覆盖（`uiCardOverride` 同层的 `outfitOverride`）+ 安全卡面强制归零，三者合成后写入。
- 镜像一致：手机端 `PixelAvatar` / `ScreenMirror.kt:220` 读同一份状态；镜像脸的装扮与屏一致（同一 `outfit` 值），避免"两边对不上"。

### 4.2 发送时序

```
问句进入
  → DialogBridge.ask (`:82`)
      → SceneRecognizer.recognize(q, recent, live)   [L1/L2/L3 → SceneKey → outfit]
      → personaScene 计算 (`:93`) → gateway.ask（system 带标注；回收入口剥行）
      → 识别结果与 outfit 写入 runtime 状态
  → 下一拍 state 帧（1Hz tick，或 pushState 即时帧）
      → noteScreenCard (`:957`) 合成 UiState(card, emotion, tz, page, outfit)
      → push(ScreenMessage(t=state, state=…))       [`:651` / `:728`]
  → 屏收到 state.ui.outfit 变化沿 → 调 muse_pixel_set_outfit(int)
```

要点：
- **不新增发送点**：沿用现有 1Hz state 帧 + `pushState` 即时帧；outfit 随 `ui` 帧携带。
- **加性字段**：老固件不认识 `outfit` 键会忽略，不会少画原有内容；不升契约版本。
- **变化沿驱动**：屏侧只在值变化时调用 `muse_pixel_set_outfit`，同值重复帧不应触发重绘（调用侧保证不额外制造抖动；幂等由屏侧兜底）。

---

## 5. 对屏侧 `muse_pixel_set_outfit(int)` 接口的调用契约（仅调用侧）

> 该接口 = 屏侧配合项。本节只定义"调用侧怎么发、期望屏侧怎么接"，**不实现屏侧函数、不碰屏固件**。

### 5.1 契约面

- **载体**：`state.ui.outfit`（`@SerialName("outfit") val outfit: Int? = null` 或等价；缺省/null = 0=DAILY）。与 `emotion` 同一条 state 帧通道。
- **调用签名**：屏侧需提供 `muse_pixel_set_outfit(int outfit)`；调用侧在 state 帧解析后以 `ui.outfit ?: 0` 传入。
- **值域**：0 DAILY / 1 CAR / 2 FAMILY / 3 STORY / 4 ENGLISH（§3）。越界值屏侧按 0 处理（调用侧保证只发 0–4）。

### 5.2 调用时机与约束

- 仅在**对话卡 / idle 脸**生效；SOS、越界、紧急遮罩等安全卡面不调用（沿用"安全话轮不吃装扮"红线）。
- 幂等：同值重复调用无副作用；只在变化沿触发。
- 与 `emotion` 正交：`outfit` 是装扮层，`emotion` 是表情/口型；铃铛 `C_ACC` 吃状态 accent 的规则不变，铃铛压在装扮最外层。
- 契约稳定：加性字段，老固件忽略未知键；不升级 `contract=v3`。

### 5.3 需屏侧回执确认（本文不能替屏侧拍）

1. 枚举值 0–4 是否与屏侧帧组编号一致；如需平移，只改映射表（§3）不动调用侧。
2. 4 套素材（陪伴/故事/英语/车载）PNG 由谁出图、谁烘焙；IDLE 一帧起步，动画帧后议。
3. 是否要"换装瞬间"过渡帧（影响固件帧预算，屏侧评估）。
4. 变化沿调用点落在屏侧 state 解析的哪一处（调用侧只保证数据正确到达）。

---

## 6. 误触发兜底口径（安全优先，逐场景）

沿用方案 §2.3 三道闸，落到本文的调用链：

1. **车况被抢成亲子/故事（代价最大）**：车主问"油量/胎压"被小羊讲故事 = 事故级。保护：vehicle 词表命中**直接短路 L2**，关键词优先级高于模型标注；outfit 钉 `CAR`，不随模型抖动。
2. **故事抢车况**：代价小（再问一遍就回）。保护：混合句（同时含两表词）→ 维持现路由，不换 outfit。
3. **场景抖动**：L3 投票 N=5 + 换道后 3 轮不回切（滞回）；outfit 随稳定后的 scene 才变，避免屏上频繁换装。
4. **亲子联动回归（实装前必做）**：自动识别不能把车主半夜问车况的轮次误判成 family 而吃 1.29.58 的晚安顶回——第 1 道闸就是为这条存在。
5. **安全红线**：SOS 期间不换装不换脸；`auto` / 解析失败一律回 DAILY，不猜测。
6. **可追责**：每次换道/换装 log 一行（scene 来源 + 原句 + 是否冲突），现场按 log 核，不靠肉眼猜。

---

## 7. 验收口径（设计层，实装时转测试）

- 识别：core 单测覆盖词表命中 / 反例保护 / 混合句不抢 / L3 滞回 / L2 解析失败回退；`SchemaDriftTest`（`ui` 字段描述符，`:54/:75`）随 `outfit` 加字段同步——**本节是设计说明，实装时改测试**。
- 映射：5 个 outfit 值 → 期望场景逐条对表；手动锁优先于自动识别；安全卡面强制归零。
- 时序：state 帧携带 `outfit` 往返不丢；变化沿只发一次；老固件忽略未知键不黑屏。
- 契约：屏侧 preview 图核对 4 套素材；越界值按 0 处理。
- 红线回归：SOS 不换装不换脸；车况问句不被抢道；亲子轮次照常过分级/静默。

---

## 8. 拍板结论与待办

1. **✅ §2.4 落点冲突已拍板 B**：owner 12-16 定 B（独立 SceneKey，story/english 只驱动换装不改人格），本文全文按 B 定稿。A 方案作废。
2. **§5.3 屏侧四项回执（仍待屏侧确认）**：枚举编号、素材归属、过渡帧、调用点——屏侧确认后映射表据此对齐；不影响本文 App/core 侧定稿。
3. **投递**：本 bot 不在群、无跨租户发群权限，两份交付走本 scratch 分支由总控代发/经 GitHub API 读取。
