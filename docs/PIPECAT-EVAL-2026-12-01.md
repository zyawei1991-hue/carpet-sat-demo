# Pipecat 评估：能不能拿来救「AI 对话体验」

> 出处：owner 2026-12-01 群里问「感觉你用这个浏览器插件不是很顺手……另外你看一下 PipeCat 这个开源项目，
> 我觉得 AI 对话目前的体验不是很好，你看看是不是能结合这个项目给我们助力一下」。
> 项目实名是 **Pipecat**（`pipecat-ai/pipecat`），不是 PipeCat。
> 现行规矩一条没变：不假造、`core` 一行不引外部 SDK、失败原因必须可分辨、凭据不进仓库也不回显。

## 1. 它是什么（这轮称到的事实，附出处）

| 项 | 实测值 | 怎么称的 |
|---|---|---|
| 仓库 | `github.com/pipecat-ai/pipecat`，**17,543 星**，最后推送 2026-12-01T04:38Z（就是今天） | GitHub API `repos/pipecat-ai/pipecat` |
| 许可证 | **BSD-2-Clause**（框架和模型都是） | 同上；`pipecat-ai/smart-turn` 同 |
| 是什么 | **Python** 框架：把 ASR / LLM / TTS / 传输编排成**流式管道**，做实时语音与多模态 agent | README 自述 |
| 归属变动 | 发起方 Daily 已被 **Deepgram 收购**（2026-10/11），公开承诺 Pipecat 保持 BSD-2 开源并设独立基金会 | 公开报道，**未经我方独立核实** |
| 配套模型 | **Smart Turn v3.2**：原生音频「这句说完了没」判定模型，**Whisper Tiny 底座 + 线性分类层，约 8M 参数**，**int8 量化 8 MB / fp32 32 MB**，CPU 上「部分机器 10 ms 级、多数云实例 <100 ms」（Pipecat Cloud 实测约 65 ms） | `pipecat-ai/smart-turn` README:118、:20、:18 |
| 语言 | 23 种，**含中文**；他们自己的评测表里中文 88.57%（945 样本） | README:16 + Daily 官方博客 |

## 2. 我们这条链现在长什么样、病在哪

屏（ESP32-S3 / C）收音 → WS → App（Kotlin）`AiGateway` → ASR / LLM / TTS → PCM 推回屏放音。
「对话体验不好」在这条链上是**四个能分别称的病灶**，不是一个问题：

1. **判停靠时间、不靠语义**：什么时候算用户说完了，现在是尾静音超时；所以「我还没说完它就抢答」和
   「我说完了它还在等」两种错都改不动 —— 屏侧 12-01 把会话窗改成 `WIN_IDLE_S=45`/`WIN_FIRST_REPLY_S=30`
   按活动续期（`docs/SCREEN-COORD-2026-11-30.md` §4.3），治的是**窗口该不该开着**，治不了**这句话结没结束**。
2. **打断语义不齐**：App 在放音时屏不知道放完了没有，靠"有没有 `audio_chunk`"和超时猜；
   #76 那条「App 推来的 PCM 全零静音」正是这个猜法暴露出来的。
3. **首句延迟**：§5.1 四段打点（ASR/模型/TTS/上屏）已经能量，但**没有可对标的指标名**。
4. **话术是散在各处的**：12 条预设短语 + 技能各自写，没有流程态。

## 3. 结论：**不整包换，拆三件借**

**不整包换的理由（三条，都可称）**：

- Pipecat 是**跑在服务端的 Python 编排框架**。我们的业务链要求「纯 JVM 在 CI 里跑完整条链」（591 条测试就是这么来的），
  换成 Pipecat 等于把业务搬到一台我们**目前没有**的 Python 服务上，屏 → App → 云多一跳，现场没网直接不可用。
- 屏侧是 C / ESP32-S3，**装不下**（8 MB 模型 + Python 运行时都不是 MCU 的量级）。
- App 侧是 Kotlin，**Pipecat 没有 Kotlin 运行时**（他们的客户端 SDK 面向 Web/iOS/Android 的**信令**，不是把框架搬进 App；
  这条我这轮没称到权威清单，GitHub search API 没返回，**要引用前得再核**）。

**值得借的三件，按性价比排**：

### 借 1（真能落码）：Smart Turn 替掉尾静音判停

8 MB int8 量化 + ONNX CPU 10 ms 级 —— **这个量级放得进手机**。做法与高德那套完全同套路：

- 接缝放 `apps/android`：`interface TurnAnalyzer { fun done(pcmTail: ShortArray): Boolean? }`，
  **`core` 只留这个 interface，一行不引 onnxruntime**（守住"纯 JVM 跑完整链"）；
  实现类 `SmartTurnAnalyzer` 用 ONNX Runtime Android 跑那 8 MB 模型。
- 判定口径改成**两路取先到**：语义判停说"说完了" **或** 尾静音超时兜底 —— 中文他们自己测的是 88.57%，
  留 11% 误判的兜底是必须的，不是保守。
- 先离线称再上线：录 20–30 条真·车内中文样本（含"嗯……"停顿、报菜名、说一半换气），
  称它在我们**自己的噪声和口音**上的误判率。**没称之前不许写进任何交付口径**。
- 收益落点：病灶 1 直接治，病灶 2 顺带能报"用户这句结束了"这个**真事件**给屏，屏就不必猜。

### 借 2（零依赖，纯口径）：把它的事件词表抄进协同单

他们管道里区分 `UserStoppedSpeakingFrame`（用户停止发声）和"这一轮真的结束了"两类事件 ——
这正是我们 #76 / 会话窗那类"靠猜"的根因：**我们的协议里没有这两个东西**。
建议给屏侧协同单加一问：**上行状态里要不要显式带 `user_stopped` / `turn_end` / `bot_speaking` 三个位**。
下行不加新 frame `t` 的规矩不变，所以只能挂在上行状态位或 `page_report` 那类既有帧里。
（RTVI 的完整事件表我这轮没称到，`rtvi-ai/rtvi` 的 README 取不到，**不写成结论**。）

### 借 3（口径对齐，工作量最小）：用它的指标名统一 §5.1 打点

他们公开用的是 **TTFA（首个音频字节）** 这类分段指标。我们四段打点已经存在，只是名字各自起；
对齐命名后可对标、可写进验收单，不写代码。

**不借的**：Pipecat Flows（固定流程话术编排）—— 我们只有 12 条预设短语，引一套状态机框架是过度设计。

## 4. 排期与风险

- **不插队**。手上排在它前面的还是那两件：高德 key（浏览器通道已换，见 §5）、真 App→WS→屏 那一程现场称。
- 借 1 若 owner 点，我按**一个批次**做：接缝 + 假实现 + 单测（不引 SDK 进 core）+ 离线样本称一次；
  称出来不好看就如实写「这条不划算」，不硬推。
- 风险照实记：**① 中文 88.57% 是他们拿自己数据集测的，不是我们车内的数**；
  **② Deepgram 收购后的中立性只有公开承诺、没有约束**（BSD-2 已发出去的版本跑不掉，这条可控）；
  **③ APK 会变大**（8 MB 模型 + ONNX 运行时）—— 体积红线 owner 已在 11-30 13:18 取消，
  但**这一次是真的要往包里塞十兆级东西**，和 1.29.20 那 12 万字节不是一回事，出包前后各称一次记进台账。

## 5. 顺带：浏览器通道已经换了，不用那个插件

- 本机早就装了 `@playwright/mcp`（带 playwright-core 1.60）。**绕开扩展**的做法：
  用独立 profile 启 Edge 开 CDP 端口，playwright-core `connectOverCDP` 直连。
- 已实跑通：`msedge.exe --remote-debugging-port=9333 --user-data-dir=...\default\.amapedge` →
  `Edg/158.0.4370.45`；读页面、点「短信登录」、读到手机号+验证码输入框、截图，**全部成功**。
  这条路给的是 CDP 真实输入事件，**不受"别的扩展挂了侧栏"影响**，也不再有 `isTrusted=false` 那类限制。
- 代价一条：那是个**新 profile，没登录**。要我自己建 key，请在那个新开的 Edge 窗口里登一次高德
  （手机号 + 验证码）；登完我就能一路点到「创建应用 → 添加 Key（Web 服务）」。
  我**没有**也不动您原来那个 Edge profile 的任何状态。

## 6. 先更正我上一条群消息里的一处错

我在群里说过「App 是 Kotlin，**Pipecat 没有 Kotlin 运行时**」。**这句不对**，按它 org 的权威清单（本轮 `api.github.com/orgs/pipecat-ai/repos` 实拉，75 个仓库）：

| 仓库 | 语言 | 许可 | ⭐ | 是什么 |
|---|---|---|---|---|
| `pipecat-client-android` | **Kotlin** | BSD-2 | 31 | Maven 坐标 `ai.pipecat:client:1.0.0`，RTVI 会话的核心类型与事件回调；基类 `PipecatClient` 不含传输层，传输另装包 |
| `pipecat-client-android-transports` | Kotlin | BSD-2 | 4 | 上面的传输层包 |
| `pipecat-esp32` ⚠️pushed **2025-10-06**（14 个月没动） | **C++** | **MIT** | 116 | ESP32 客户端 SDK，明确支持 **ESP32-S3-BOX-3、M5Stack CoreS3** |
| `pipecat-client-cxx` | C++ | BSD-2 | 45 | 桌面/嵌入式 C++ 客户端 |
| `pipecat-client-ios` / `-react-native-transports` | Swift / TS | BSD-2 | 27 / 20 | 其余端 |

所以准确的说法是：**客户端各端都有官方 SDK，服务端编排才是 Python-only**。这条更正对咱们有两处实际影响：
1. **事件名不用我自己造**——照 RTVI 标准命名，屏侧和 App 侧将来要对标外部生态有现成词汇表（见 §7 借 2′）。
2. **屏侧（微雪 1.75 / ESP32-S3）在生态里是有先例档位的**，不是「我们这种屏没人做过」。

## 7. P1/P2 逐行对照：还能借什么（全部按台账行号）

本轮新核到的可借件，按「值不值得动我们现有代码」排序。事实来源都写了，没实装的一律标「未称」。

### 7.1 借 2′：判停/说话事件词汇 —— 直接用 RTVI 2.x 的官方名（替换我上轮自造的三个名字）

实拉 `src/pipecat/processors/frameworks/rtvi/models.py`（50,741 B）里的消息名，与咱们病灶直接对上的这些：

`user-started-speaking` · `vad-user-started-speaking` · `user-stopped-speaking` · `vad-user-stopped-speaking` · `bot-started-speaking` · `bot-stopped-speaking` · `bot-interrupted` · `bot-tts-started/stopped/text` · `stt-raw-text` · `user-transcription` · `bot-ready` · `error-response` · `flow-node-entered`

要点是它把 **VAD 派生** 和 **语义/模型派生** 的说话起止**分成两套事件名**（`vad-user-*` vs `user-*`）。这正是我们「判停靠时间不靠语义」的病灶解法的词汇底座：
屏侧那一格不用听我口头描述，认名字即可。**约束不变**：不加新下行 frame `t`，这些只作**上行状态位/既有帧的枚举值**，且四张表一起改（协同单已按此走）。

### 7.2 借 1 的称法有了现成的，不用自造评测器

上游 `evals/classifiers/measure_turn_completion.py`（7,761 B，本轮已读原文件）做的事：
> 把**带标注的用户轮次**逐条按真实轮次路径回放给判停器，报告**与标注一致率**和**每条答复耗时**；标注集来自旁边的 `turn_completion.yaml` 加发布场景脚本里每一句用户话（天然完整轮）；支持 `--no-context`、`--repeat 3`。

我上轮说「录 20–30 条车内中文样本离线称误判率」——**照这个结构抄一份中文车内版**即可（YAML 标注 + 逐条回放 + 一致率/耗时两个数），不必自己发明指标口径。这仍然是**我们车内的数**，不是它的 88.57%。

### 7.3 `reczz28dbAZs4wq1` 数字分身（完整记忆）P1：有现成分层可参照，但不引它的服务

上游源码树里跟「记忆/上下文」相关的实现就是三层，路径已核到（同一棵树，2,660 条路径，`truncated=False`）：

- `src/pipecat/processors/aggregators/llm_context.py` —— 轮次聚合进 LLM 上下文（我们现在散在人格分轨 + 20 s 窗口两处，**这个对象该收敛成一个**）
- `processors/aggregators/llm_context_summarizer.py`（含 `SummaryAppliedEvent`）+ `utils/context/llm_context_summarization.py` —— **会话内超长就摘要替换原文**，并有「替换已发生」这个事件
- `services/mem0/memory.py`（`Mem0MemoryService`）—— **跨会话长期记忆外包给 Mem0**，另有 `examples/persistent-context/*` 11 个、`examples/context-summarization/*` 4 个可跑样例

结论：**「完整记忆」不是一个功能，是这两层（会话内摘要 + 跨会话事实库）**。立项时按这两层设计，`core` 只做接口和本地 SQLite，**不引 mem0 SDK、不引任何外部服务**（口径不变）。是否接外部记忆服务，等层切分定了再说——未称。

### 7.4 `reczz28damGo10mI` 家长端管控三件套 P1（进行中）：`GatedLLMContextAggregator` 是现成模式

`processors/aggregators/gated_llm_context.py`（docstring：**"Gated LLM context aggregator for controlled message flow"**）= 「受控消息流」的门控聚合器。
这跟草案 A 内容档 / C 出网闸是同一个形状：**进门的是门控（哪些上下文允许进模型），出门的是闸（哪些字段允许出网）**。所以 A/C 两项**共用一个 gate 抽象**，不另起炉灶——这条我会写进那份需求草案的修订里，等您圈定 3 个问题时一并圈。

### 7.5 `reczz28dbAZs6CY9` 体征同步 TK8 P1 + `reczz28damLsqxtY` 英语陪练 P1 + `reczz28damLssJFh` 广告嵌入 P1：借 **RCS 记法**，别开新帧

新核到的最对味的一件。`realtime-context-standard-demo`（43⭐，**仓库本身无 license 声明**，pushed 2026-10-29）写的 **Real-time Context Standard (RCS)**：
> 语音代理是一串模型：STT 转写 → LLM 写答 → TTS 念。它们之间只传文本，**用户是怎么说的、这句该怎么念，一路丢掉了。RCS 把这些上下文放进同一条文本流**，链上任何模型都能产出、能读。

它给的示例记法就是把读法挂在用户那句话头部：`([emotion angry=0.81, neutral=0.12],[sarcasm value=0.04]) Where's my order?`，答复侧则用投递标签 `<<sympathetic>> I'm so sorry about the wait.`
背后的 `pipecat-tone`（BSD-2，**代码、两个模型和训练数据全开**；但 ⭐0、pushed 2026-10-29 = **刚发出来，没有社区使用量可参照**，这是它最大的不确定）：两个「毫秒级 CPU 小模型」，reader 听情绪/反讽给 LLM，tagger 给 TTS 标投递；它自报 tone-bench 上 **90.9 vs 裸模型 57.9**。

对咱们的用法（**只借记法，模型一个都不搬**）：
- **TK8 体征**：心率/血氧作为非词上下文**并进现有上行文本流头部**，天然满足「下行不加新 frame `t`」；
- **英语陪练**：把「学员愿意度/卡壳」按同一记法喂进去，比另开字段便宜；
- **广告自然嵌入**：广告句的语气用投递标签表达，不靠另写一套话术分支。
风险照实：Tone 模型是**英文电话语料**训的，中文车内**没称过**，所以这条**不进当前批次**，只做设计输入。另外 demo 里那个 `detect_backchannels` 开关值得记一笔：**用户「嗯/对」这类附和到底算打断还是不算**，它是做成会话启动项的——这正是我们「两只嘴」和亲子插话要拍板的那一格。

### 7.6 `reczz28damLsqpA0` 遥测收集 P2：指标口径直接抄，不写新代码

`stt-benchmark`（143⭐，BSD-2，pushed 2026-11-26 仍活跃，结果表 138 行实数据）最有价值的不是榜单，是这两条定义和一个坑：
- **TTFS** = 用户说完 → 本轮最后一段转写到达；**Semantic WER** = 只算会影响 LLM 理解的错字（标点、语气词、同义写法不计）。
- 坑（它自己写在正文里）：**没有完成信号的服务，用户实际吃到的是 P99 而不是 median**；两条同 median 的服务体验可以差很多。**这一句把我们「判停靠尾静音超时」的代价量化了**——我们现在每轮都在付 P99。
- 它的可信阈值也一并借：**WER 差 <0.25pp、TTFS 差 <15 ms 不足以排序**，别拿小数点后的数吹。
咱们 §5.1 已有四段打点，缺的只是「按有无完成信号分桶」+ 这几个名字。

### 7.7 明确不借 / 没对标物（避免您以为我漏了）

- `pipecat-flows`（628⭐）/`pipecat-flows-editor`：仍是**不实装**；只有 `flow-node-entered` 这个事件名值得留档。
- `whisker`（137⭐ 流水线调试器）、`tail`（69⭐ 终端看板）、`housecat`（管道可视化）：都**绑 Python 运行时**，我们没跑它的 pipeline，只能用不了；可观测性自己按 §7.6 的指标做。
- `pipecat-esp32`（MIT/S3）：**不接**（引它等于屏侧换协议，违反「屏侧改动走远端仓库、协议 CONTRACT 不动」）；**留作屏侧音频链路对照读物**（它 14 个月没更新，见上表 ⚠️，只能当参考资料不能当依赖），将来要重做上行时才翻。
- `reczz28dbAZs6PIy` 消息发送管理页（自定义发什么/何时发）：**这个 org 里没有对标物**，它是定时/条件外发，不是对话框架的事。别为了「有出处」硬凑。
- `reczz28damLstORS` 定位/监护逻辑、`reczz28damGnzqLW` CI/CD、`reczz28damGo0XkI` 车况卡增强：与 Pipecat 无关，不在这轮讨论内。

## 8. 这轮之后批次怎么排（借 1 已获批）

1. **先做 §7.2 的评测骨架**：`turn_completion.yaml` 式标注文件 + 逐条回放 + 一致率/耗时两个输出。**这一步不需要模型**，录完样本就能出数。
2. 再做 `TurnAnalyzer` 接缝（照 `BaseSmartTurn` 的形状：`append_audio(buffer, is_speech)` / `analyze_end_of_turn()` / `update_vad_start_secs()` / `clear()`，模型跑在独立线程；上游常量 `PRE_SPEECH_MS=500`、`STOP_SECS=3`、`MAX_DURATION_SECONDS=8` 作初值），假实现 + 单测，**双路先到先判 + 超时兜底**，事件名按 §7.1 的 RTVI 词表。
3. 称出数再决定放不放 8 MB 模型进包；不好看就如实写「不划算」。**core 一行不引外部 SDK**，`onnxruntime` 只出现在 app 层。
4. §7.3 / §7.4 / §7.5 是**设计输入**，不改当前批次代码，等相应行立项时落。

## 9. 12-01 下午：接缝和称法骨架已落，模型可达性也称了

owner 12-01 点了「你说的这个可以做」，所以 §8 的第 1、2 刀当天就做了。**只做台架，没吹现场**。

### 9.1 落了什么

- `core/src/main/kotlin/com/carpet/satdemo/core/ai/TurnAnalyzer.kt`
  - `interface TurnAnalyzer`：`appendAudio(pcm, isSpeech, nowMs)` / `analyzeEndOfTurn(nowMs)` / `updateVadStartMs(ms)` / `clear()`，形状照上游 `BaseSmartTurn`（方法一一对得上，换实现不动调用方）
  - `TurnState { OPEN, PROBABLE, CLOSED }`：`CLOSED` = 允许发 RTVI 那个 `user-stopped-speaking`
  - `TurnLimits`：`PRE_SPEECH_MS=500`、`HARD_STOP_MS=3000`、`MAX_SEGMENT_MS=8000`（上游同值），**顺手称出一条巧合**：我们屏侧上行那条硬上限 `MicUplink.MAX_FRAMES=100 × 2560 B @16k` 算出来正好也是 8 秒 —— 两边同一口径，接缝不用再翻译
  - `TimeGateTurnAnalyzer`：把**现状口径（只看尾静音到点）显式写成代码**，之前它散在松手/超时里没法测；同时它就是双路的兜底那一路
  - `TwoPathTurnAnalyzer`：语义路 + 时间路**先到先判**，`lastDecider` 记是谁判的（口径那条「失败原因必须可分辨」）
  - **core 一行没引外部 SDK**，`onnxruntime` 只允许出现在 `:app`
- `core/src/test/.../TurnCompletionHarness.kt` + `TurnCompletionHarnessTest.kt` + `TurnAnalyzerTest.kt`
  - 结构照上游 `evals/classifiers/measure_turn_completion.py`：**带标注轮次逐条按真实轮次路径回放**，报一致率 + 每条耗时。差别两条照实记：上游用 YAML，我们没 YAML 依赖所以用 TSV；上游回概率，我们回「第几毫秒收的口」
  - 样本集 `core/src/test/resources/turn_completion/in-car.tsv`：**现在 0 条**，表头和录法写在文件里。跑起来会打印「判停样本 0 条 —— 未称」，不会挤出一个像结论的数
  - 三个数：**判对**（收到口**且不早于真说完**——在人声段里收口是抢答，不算快）、**判停延迟 median/p95/max**、**提前收口条数**。标了 WAV 路径但文件读不到 → 单独记「缺录音」，**绝不悄悄降级成合成数**
- 称法本身是**合成样本自证**的：467 条 core 单测全绿（原 449 + 新 18），`./gradlew :core:test` 实跑。
  合成包络那条能算出「尾静音 700ms → 判停延迟 680ms」，是把称法跑通的证据，**不是车内体验的数字**

### 9.2 还没动的两条，别当成已完成

- **没接线**：手机侧现在是按住松手（`MicRecorder` 只有 start/stop/cancel，AppRuntime:1705 起），**判停本来就发生在屏侧固件**，App 这一路没有尾静音逻辑可换。所以接缝先站着，等 (a) 车内样本称出数、(b) 屏侧协同单那格事件位谈定，再决定谁调它。这条更正很重要：**我上轮把病灶 1 说成「现在是尾静音超时」，对我们自己这条 App 链路其实是「靠松手」，靠时间的超时在屏那侧**。
- **模型没进包**，也没跑过推理

### 9.3 8 MB 模型拿不拿得到（本轮实称，别再靠猜）

| 通道 | 结果 |
|---|---|
| `huggingface.co` 直连 | **不通**：443 连不上，21.6 s 超时（`curl` 实报 `Failed to connect ... port 443`） |
| `hf-mirror.com` | **通**：`pipecat-ai/smart-turn-v3` 文件清单能拉到，含 `smart-turn-v3.2-cpu.onnx` / `-gpu.onnx` |
| 真下了一段 | 区间请求 `206`，拿回 65,536 B，头 8 字节 `\x08\n\x12\ronnx` —— **是真 ONNX 不是错误页** |
| 体积 | `Content-Length: 8,679,182` = **8.28 MB**，和上游自报「int8 量化 8 MB」对得上 |
| 速度（这台机器此刻） | 65,536 B / 9.2 s ≈ **7.1 KB/s** → 整份下载 **≈ 20 分钟** |

结论照实：**模型在咱们这边是拿得到的，但只有 hf-mirror 这一条路，且慢**。这直接决定一件事 ——
**别做首启联网下载**（用户在车里等 20 分钟不是设计），要做就**随 APK 内置**（8.3 MB 资产，体积红线已取消，但要在台账里称明）。
这条在拿到车内样本称出划算之前不动包。
