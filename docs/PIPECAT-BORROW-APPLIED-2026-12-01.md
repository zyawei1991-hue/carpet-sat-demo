# Pipecat 对标件落地单 · 2026-12-01

来源：`docs/PIPECAT-EVAL-2026-12-01.md`（评估与取舍）→ 这份是**落地口径**：把说好要借的几件写成
可以直接照做的规格。事实全部实拉过（GitHub API / 上游源码 / 本机实测），没称的一律标「未称」。

## 1. 说话/判停事件词表（借 RTVI 2.x 的官方名，不自己造词）

来源：实读 `pipecat/src/pipecat/processors/frameworks/rtvi/models.py`（50,741 B）里的事件名清单。
咱们只取和「谁在说话、说到哪了」有关的这几个，映射到我们这条链：

| RTVI 2.x 事件名 | 含义 | 我们这一侧对应什么 | 现在有没有 |
| --- | --- | --- | --- |
| `user-started-speaking` | 用户开始说话（语义/模型口径） | 屏侧免唤醒路径的起点 | **未称**（屏固件源码里没有这个上报） |
| `vad-user-started-speaking` | 纯 VAD 口径的起点 | 同上，但依据是能量 | 未称 |
| `user-stopped-speaking` | 用户说完（本轮可以答了） | 屏侧判尾那一格 | **未称**：屏固件无 endpoint 事件；判尾是**自适应底噪**门槛（见 §8 屏侧实称），不存在固定 `mic_tail_silence_ms=850` 这个符号 |
| `vad-user-stopped-speaking` | 纯 VAD 口径的「说完」 | 屏侧尾静音超时 | 有逻辑，**没上报** |
| `bot-started-speaking` / `bot-stopped-speaking` | 手机开始/停止放音 | App 第一块/最后一块 `audio_chunk` 广播成功 | 下行推论得出，屏在猜 |
| `bot-interrupted` | 答复被打断 | 「先答后补」被真话顶掉那一格 | 无 |
| `user-audio-level` | 上行音量 | 我们 mic_chunk 攒段时的 peak | 有（`AudioChunks.peakAmp`），未上报 |

**关键一条：上游把 VAD 派生和语义派生分成两套名字**（`vad-user-*` vs `user-*`）。这不是讲究，是为了
「判早了还是判晚了」能从日志里分得开 —— 正是我们病灶 1 需要的区分。

### 1.1 协议怎么落（三条硬约束不变）

- **下行不加新 frame `t`**：以上任何一条都不许新开下行帧型。
- 落法只有两种，选①：**① 挂在既有上行 `command` 的 args 里加可选字段**（`mic_chunk` 最后一块带
  `spoke_end_ts` + `stop_by`），② 真要新 `cmd` 就四张表一起改（`protocol/screen-link.md`、
  `screen-link.schema.json`、App 解析、屏侧固件），不许只改一侧。
- `stop_by` 取值就三个：`vad_timeout`（尾静音到点）/ `semantic`（模型判完，将来）/ `release`（松手，现状）。
  **必须有第三种以外的值我们才称得出判停质量**。

### 1.2 这一格到手能立刻出什么数

App 侧 `TurnTrace.asrDone(turnId, spokeEndMs, finalSignal)` 已经留好口子（本轮加，见 §3）：
屏侧一报 `spoke_end_ts`，TTFS / TTFA 当场出数，不用等模型。

## 2. RCS 记法：非词上下文进同一条文本流（借记法，不借模型）

来源：`pipecat-ai/realtime-context-standard-demo`（43⭐，仓库自身无 license 声明，pushed 2026-10-29）
与其 README 原文：**「STT→LLM→TTS 之间只传文本，用户是怎么说的、这句该怎么念，一路丢掉」**，
RCS 的做法是把这些上下文写进**同一条文本流**，例：

```
([emotion angry=0.81, neutral=0.12],[sarcasm value=0.04]) Where's my order?
```

我们的用法（**只借记法**）：`DialogBridge` 喂模型前，在用户那句话头部挂一个自有前缀段，
取值来自已经在本机手里的东西 —— 人格轨、车况、体征、上一轮是否被打断：

```
([persona 小墨],[车况 里程=42,310km 保养剩=12天],[体征 心率=96]) 今天要不要顺路去接孩子
```

**12-01 写这份时才核到的一件事（先纠正自己）**：这一半我们**已经在做了** ——
`AiGateway.summarize(ctx, persona)` 把 `SkillContext` 渲染成一行事实
（场景/相位/定位/围栏/电量/屏上说过…）随问一起喂模型（`AiGateway.kt:252` 起）。
所以 RCS 对我们**不是新管道**，缺的只有两样：

1. **记法**：现在是中文散文一行，没有 `([k=v])` 这种可切分的边界 —— 好处是将来能按字段裁剪（gate 才好下手），
   现在要改就是**全量 prompt 文本变更**，得配改前/改后对照才动，不在这版顺手改；
2. **缺的那一维**：「用户是怎么说的」（语气/情绪/体征）。这两样**来源都还没接**
   （TK8 体征未接入 `SkillContext`，麦克风侧我们只称 peak、不称情绪）——
   没有来源就不写进 summarize，**不拿人格轨猜用户在生气**。

为什么值得这么做，三条都是我们自己的痛点：
1. **不用碰协议**：这是喂 LLM 的 prompt 侧文本，不是屏↔手机那一帧，「下行不加新 frame t」天然满足；
2. **体征同步（`reczz28dbAZs6CY9`）、广告嵌入（`reczz28damLssJFh`）、英语陪练（`reczz28damLsqxtY`）
   三行共用同一个注入口**，不用各开一条通路；
3. 上下文可裁剪 = 家长管控那侧的「进模型的闸门」（§4）有明确的作用对象。

**明确不做**：`pipecat-tone` 那两个模型（读情绪 / 标语气）不进这一版。理由照实：⭐0、10-29 才发、
英文电话语料，**中文车内一次都没称过**。语气现在靠人格提示词，不靠猜出来的概率。

## 3. 语音指标口径（借名 + 借那条 P99 的道理）

来源：`pipecat-ai/stt-benchmark`（143⭐，BSD-2，pushed 2026-11-26 仍活跃，结果表 138 行实数据）。
它正文里最有价值的是**定义**和**一句坑**：

- **TTFS**（Time To Final Segment）= 用户说完 → 本轮最后一段转写到达；
- **Semantic WER** = 只算会影响 LLM 理解的错字，标点/语气词/同义写法不计；
- **坑（原文）**：会给完成信号的服务，代理在 TTFS 的 **median** 就能动；不给完成信号的服务只能
  每轮都等到 **P99** —— **两条 median 相同的服务，体验可以差很多**；
- **排序阈值**：WER 差 < 0.25 个百分点、TTFS 差 < 15 ms，在他们那批样本里不足以判定谁更好。

我们四个数的新名字（`TurnTrace` 已按此改，默认行为不变）：

| 我们的段 | 对齐名 | 定义 | 状态 |
| --- | --- | --- | --- |
| 说完 → 转写全 | **TTFS** | 需要 §1 的 `spoke_end_ts` | **未称**（等屏侧那一格） |
| 发出 → 首字回 | TTFT（模型首字） | 现有 `firstToken` | 有数 |
| 说完 → 首帧推屏 | **TTFA** | 同上，需 `spoke_end_ts` | **未称** |
| 转写是否给了完成信号 | bucket | 我们走整段一次问，**有** | 已记（默认 true） |

补一条自家的，别混进上面四个：**屏侧判尾耗时**（松手/尾静音 → 开始上传），只有屏的日志有，
三段（判尾 + 上行 + TTFS）加起来才说得出「到手机为什么慢」——这句和 11-11 那次实测同源。

## 4. Gate 抽象：家长管控 A/C 与「进模型的上下文」共用一道门

上游同形状件：`pipecat/processors/aggregators/gated_llm_context.py`，docstring 原文
**"Gated LLM context aggregator for controlled message flow"**。

我们的规格（一页草案级别，等 owner 圈定三条问题后随 `docs/PARENTAL-CONTROL-SPEC-2026-11-28.md` 走）：

- 一个 `ContextGate`：`allow(field, persona, profile) -> 收/舍`，**进门（哪些字段进 LLM，=A 内容档）
  和出门（哪些字段允许离开手机，=C 出网闸）用同一份声明表**，两处只换一个判定方向；
- 字段清单就三份来源：人格轨、车况、体征（§2 前缀段里的键）；
- 默认档：本机 PIN 未设 → 全部按「最保守」走。**PIN 方案不在这里改**（沿用草案里那版本机 4 位）；
- 不许出现的东西：闸只在 App 内存里判，判定结果可以进日志，**字段值不许进日志**（凭据/隐私同一条纪律）。

## 5. 记忆三层（`reczz28dbAZs4wq1` 数字分身立项输入）

见 `docs/MEMORY-LAYERS-2026-12-01.md`（本轮新写）。上游依据：`llm_context` / `llm_context_summarizer`
（含 `SummaryAppliedEvent`）/ `services/mem0/memory.py` 三层，路径已核到；
`examples/persistent-context/*` 11 个、`examples/context-summarization/*` 4 个可跑样例。

## 6. 判停接缝与评测骨架（已落代码，`b473c00`）

- `core/.../ai/TurnAnalyzer.kt`：`TurnState{OPEN,PROBABLE,CLOSED}` + `TurnLimits`（上游同值 500/3000/8000）
  + `TimeGateTurnAnalyzer`（现状口径显式化）+ `TwoPathTurnAnalyzer`（先到先判、`lastDecider` 记来源）；
- `core/src/test/.../TurnCompletionHarness.kt` + `in-car.tsv`（**0 条 → 打印「未称」**）：
  带标注轮次逐条按真实路径回放，报**判对率 / 判停延迟 median·p95 / 抢答条数**；
  在人声段里收口 = 抢答，不算快；
- 模型可达性实测：`huggingface.co` 不通（443 超时），`hf-mirror.com` 通，
  `smart-turn-v3.2-cpu.onnx` = `8,679,182 B`，本机此刻 ≈7.1 KB/s → 全量约 20 分钟；
  **因此不做首启联网下载，要放随 APK 内置，且称出划算之前不动包**。

## 7. 借件与台账行的对应关系（谁欠谁什么）

| 台账行 | 这份文档的哪节 | 现在能收口吗 |
| --- | --- | --- |
| `reczz28g9sgt6zv1` 判停改造（进行中） | §1、§6 | 代码收口，**数等车内样本** |
| `reczz28dbAZs4wq1` 数字分身 | §5 | 只到立项输入 |
| `reczz28damGo10mI` 家长管控 | §4 | 等 owner 圈三条问题 |
| `reczz28dbAZs6CY9` 体征同步 TK8 | §2 | 记法先定，接入未称 |
| `reczz28damLsqxtY` 英语陪练 | §2、§4 | 12-20 用现成人格演示 |
| `reczz28damLssJFh` 广告嵌入 | §2 | 后期 |
| `reczz28damLsqpA0` 遥测收集 | §3 | 口径已定，落地等 §1 那一格 |
| 屏侧守护灯 / 会话窗口 | §1.1 | 走远端仓库，**已在协同单 §7** |

## 8. 屏侧代码实称（12-02 远端只读勘察回填）

这几条从屏固件 `muse-carpet.patch` / `muse_voice.c` / `screen_link.c` 实读，用来纠正此前凭不存在的字段写的数：

- **判尾 = 自适应底噪，非固定毫秒**。无 `mic_tail_silence_ms` 符号。免唤醒路径：`HF_WINDOW=50`（1 s@20 ms）、
  底噪取最近 1 s 最安静块、门槛=底噪+8 dB（夹 `-45.0`～`-25.0`）、连续 `HF_SILENCE_CHUNKS=35` 块（**700 ms**）
  低于门槛即判说完、`HF_MIN_LOUD=8`（≥160 ms 真出声）、`HF_NOTHING_CHUNKS=100`（2 s 无声判误触发）；
  孩子接着说话判据 `GAP_VAD_WINDOW=25`（500 ms 内≥8 块有声）。按住路径另补上游 `TAIL_FRAMES=1920`
  样本（16 kHz≈120 ms，命名歧义，未二次锁定）。**§1 那句「屏只有 850 ms」作废。**
- **上行参数**：`hello.protocols` 申报 `[1,3,4]`（`CONTRACT_MAX=3`、`MIC_UP=4`，v4 是能力位不抬每帧 `v`）；
  11-18 真机实读 `ack.protocols=[4]`（envelope `v=1` 只打印不作判据）⇒ 上行开。帧 2560 B、≤100 帧/段、
  2×256,000 B PSRAM 段缓冲——与协同单 §4 的 8 s/100 帧/256 KB 同值。**12-01 两轮回归全是
  `linked=0 contract=v0` 台架注入，非真链路**，故 1.75 至今无新的 `ack.protocols` 实读。
- **导航节拍**：屏侧不设独立路线假设，只读 `carpet_link_state()`、跟 App 1 Hz `state` 帧走；台架注入用
  App 同一组数（`seg_m=120`/`route_m=3860`/`eta_min=6`/`speed_kmh=40`/`heading=35`，anchor 30.2741,120.1551，
  ≤64 点/帧）。屏侧唯一自有时序是陈旧判据 `live = linked && gap_s <= 3`（3 s 无帧转灰、不清屏）。
  → **协同单 §1 第 3 问可回填**：屏未按更短路线设计过，`DemoNavFeed.LEGS` 不为屏改。
- **会话窗口锚点（口径分歧裁定）**：代码站 App 侧 §4.3——6 处 `s_win_until_us` 赋值全走 `WIN_IDLE_S=45`
  续期（文字回话 / 音频在放 / 停播进 gap 三条各续 45 s），`WIN_FIRST_REPLY_S=30`；老 `WIN_LIFE=60`/
  `WIN_REPLY_WAIT=12` 已从包里删除。**屏侧 HANDOFF 那句「锚在 turn 发出、放完留 45 s 空档」是压缩表述说反了，
  以代码「按活动续期」为准。**
