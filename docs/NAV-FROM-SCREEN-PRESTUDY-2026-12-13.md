# 圆屏直接发起导航 · 端到端技术预研（2026-12-13）

**状态：预研方案稿，待评审。不含实现代码。**

**基线口径（owner 已拍）**：从 `scratch/ydjty-dest-candidates-1211` 的 HEAD `9442f5b` 继续开工作支
（`scratch/nav-from-screen-prestudy-1213`），**不先合 main，main 保持不动**（合流以 0ca 出包 scratch 为准）。

**目标态（owner 已拍）**：按「候选列表回传确认」——
屏上发起目的地 → 回传候选列表（本市优先）→ 屏上确认 → App 拉起高德算路；
**屏直推目的地只作为确认后的执行段**。圆屏侧「圆屏发起导航」专项交互方案出稿后再对齐交互细节。

---

## 0. 一页结论

- 现有导航链路的**发起端全在手机**：语音/文字 → `AppRuntime.searchDestinations` → inputtips 候选 → 人在手机上点 `selectDestination` → `planRoute` → `beginNav` → `state.nav` + `nav_shape` 下屏。屏侧**只能被导航**，没有任何上行发起入口。
- `9442f5b`（已在基线）已经把「全国重名导去大西北」修成 inputtips 候选 + 本市优先 + 人点一条才算路。这套**候选逻辑是本次方案的地基**，不需要重做，只需把「谁来发起、候选显示在哪、谁来点确认」从手机延伸到屏。
- 协议上**不新开 `t`**（陌生人 `t` = 屏当场关连接）。新增两条**上行 `command`**（`nav_search` / `nav_pick`），候选列表与确认提示走**下行 `dialog` + 一条新 `command{nav_candidates}`**。沿用 v4 契约加性修订，不升契约版本。
- 关键约束有三条：① 手机对陌生 `cmd` 是**关连接**，所以 App 必须先认识新命令、屏才许发（发布顺序硬约束，和 `mic_chunk` 同一条）；② 上行命令要过四张表（`schema` / `CommandType` / 固件 `COMMAND_NAMES` / 组件 `ALLOWED`），`SchemaDriftTest` 盯着；③ `dialog.action` 只跳页、不下命令，候选确认不能借用 `action`。
- 改动面：协议 4 处、`core` 4 处、`apps/android` 4 处、屏侧固件/补丁 3 处、测试 5 处。详见 §6。
- **最大未定项**：屏侧输入手段（键盘 / 语音 / 预设）和候选列表在 1.75" 圆屏上的呈现，等专项交互方案；本文只锁协议与责任边界，交互字段留了扩展位。

---

## 1. 现有 nav 链路（基线 9442f5b 实况）

### 1.1 手机侧发起链（今天唯一入口）

```
用户语音/文字「导航去 X」
  │  dialog / 手机输入框
  ▼
AppRuntime.searchDestinations(query)          // 9442f5b 引入
  │  AMapInputTips.requestUrl(host, key, q, originWgs=当前定位)
  │  /v3/assistant/inputtips + location(GCJ-02) + offset=10
  │  parse → Tip{name,district,address,adcode,position(WGS-84),distanceM}
  │  rankNearest(tips, origin) 本地球面距离重排，本市优先
  ▼
_destCandidates: StateFlow<List<Tip>>  +  _destCandidatesNote（按没按本市排 / 查没查到）
  │  ui/NavCards.kt 候选列表：名称·行政区·地址·距离，点一条
  ▼
AppRuntime.selectDestination(tip)             // 9442f5b 引入
  │  清候选 → planRoute(tip.position, tip.display)
  ▼
planRoute(dest, label, auto=false)
  │  AMapRoute.requestUrl → /v3/direction/driving
  │  RouteNavFeed(origin, shapeId, route)
  │  beginNav(feed, jumpScreenTo = ScreenPage.nav)
  │    ├─ NavGuide.onReading → _navState → state.nav（1 Hz，指引）
  │    ├─ NavShapes.commands → command{nav_shape}（一轮一次，几何分帧，v4 过滤）
  │    ├─ pushDialog(dialog{dir:down, action:nav}) → 屏翻到导航页
  │    └─ if(pendingAmapLaunch) fireAmap(dest,label)  // 拉起高德 App
  ▼
屏：page_report(nav) → state.ui.page 回声；按 state.nav 画指引、按 nav_shape 画折线
```

### 1.2 屏侧现状（**没有任何发起入口**）

- 上行命令表（`protocol/screen-link.schema.json` 的 `command.cmd`，共 15 条）里没有导航发起相关命令；组件 `ALLOWED`、固件 `COMMAND_NAMES` 同样没有。
- 屏上导航页是 L2 的一页，`ScreenPage.nav` 已在页表里，`page_report` 可上报；但页上的**内容全部来自手机**（`state.nav` + `nav_shape`），屏不产生目的地。
- 屏上的交互手势只有五条（`screen-link.md` §手势）：左右滑 `card_next`、上下滑本地展开、单击 `poke`、长按卡面 `card_auto`、长按圆钮 `sos_press`。没有「输入目的地」「选候选」这两类交互。
- 屏已有上行语音通道 `mic_chunk`（v4，按住说 → 手机转写 → `dialog`），这是屏侧**唯一现成的「说话→手机拿到文字」通路**，可作为「屏上发起目的地」的输入手段之一（见 §5 待确认）。

### 1.3 9442f5b 做了什么（地基，别重做）

| 项 | 现状 |
| --- | --- |
| 搜索 API | `AMapInputTips`，`/v3/assistant/inputtips`，带当前定位，可选 city |
| 排序 | `rankNearest` 球面距离升序本地重排，本市优先；无定位保持高德原序不冒充零米 |
| 状态 | `destCandidates` / `destCandidatesNote` 两根 `StateFlow`（AppRuntime:284-289） |
| 发起 | `searchDestinations` 只出候选不算路；`selectDestination` 点一条才算路（AppRuntime:683/744） |
| 拉起高德 | `openAmapNav` / `resolveAddressThenRoute` 也走 inputtips 取最近一条（AppRuntime:788/818） |
| 测试 | `AMapInputTipsTest` 8 条 + `RoutePlanningTest` 接线回归；基线自测 core 534 + app 219 全绿 |

**结论**：本次不是修搜索，是**把这条已经正确的链路开放给屏来驱动**。

---

## 2. 协议设计

### 2.1 设计原则（继承现有契约，逐条对齐）

1. **不新开 `t`**：固件对陌生 `t` 直接关连接；陌生 `cmd` 只丢帧。所有新增都挂 `command` / 复用 `dialog`。
2. **不升契约版本**：仍报 v4（`CONTRACT_VERSION=4`、`SUPPORTED_VERSIONS={1,2,3,4}`）。新命令是加性字段，老固件收到不认识的 `cmd` 静默忽略，正是要的降级。
3. **上行是请求、不是决定**：沿用 `screen-link.md` §「屏只能请求，不能决定」。屏发 `nav_search`（请求搜）、`nav_pick`（请求用某条算路），**算路、选点、拉起高德全在手机**，和「内容归手机」一致。
4. **`dialog.action` 只跳页**：候选确认不是跳页，不能塞进 `action`（`SchemaDriftTest` 也钉了 `action` 取值 = `ScreenPage`）。
5. **候选在手机算、屏只显示**：屏没有高德 key、没有 Web 服务访问能力，inputtips 只能在手机做。屏回传的是「关键词」和「选了第几条」，不是自己的候选。
6. **失败可分辨**：延续 `AMapInputTips.Reason` 六种分因和「空候选≠失败」纪律，屏侧每一档失败都有可见说法，不许静默。

### 2.2 消息清单

| 方向 | 帧 | cmd / 字段 | 用途 |
| --- | --- | --- | --- |
| 屏 → App | `command` | `nav_search` `{query, req_id}` | 屏上发起：请求按关键词搜候选（本市优先） |
| App → 屏 | `command` | `nav_candidates` `{req_id, items[], note, city_biased}` | 回传候选列表，items 每项 `{idx, name, district, address, distance_m}` |
| 屏 → App | `command` | `nav_pick` `{req_id, idx}` | 屏上确认：请求用第 idx 条候选算路并拉起高德 |
| App → 屏 | `command` | `nav_candidates` `{req_id, items:[], note, phase:"searching"\|"routing"\|"error"}` | 搜索中 / 算路中 / 失败的可视反馈（也可复用 `state.nav` 之外的提示位，见 §5） |
| 屏 → App | `command` | `nav_cancel` `{req_id}` | 屏上退出候选流程，清这一轮会话（可选，见 §5） |

字段约定：

- `req_id`：一轮发起的唯一编号（建议 `n-<开机随机段>-<自增>`，仿 `turn_id` 跨重启唯一）。屏发起时生成，App 回传候选与后续 `nav_pick` 都沿用，**防止两轮候选串台**（和 `dialog.turn_id` 同一条纪律）。`nav_pick.req_id` 对不上当前会话 → 拒绝并记日志，不当成新一轮。
- `items[].idx`：从 0 连续，和屏上列表序号一致。`nav_pick.idx` 越界 → 拒绝（不许 App 自己兜底挑第一条，那正是「金茂大厦导到大西北」的老毛病）。
- `distance_m`：可空。没有定位时不下发这一项（等于「无法按本市排」），屏上不许显示成 0 米。
- `city_biased`：布尔，等价于手机侧 `_destCandidatesNote` 的语义——有没有按本市排。屏上据此显示「按离你最近排」还是「没定位，按高德给的顺序」。
- `note`：给用户看的一句话（「按离你最近排」「没找到…换个词」「在算路线…」等），沿用 App 现有文案，不另造一套。
- `phase`：本轮进度。`searching`（已收请求）→ `candidates`（items 非空）→ `routing`（人已确认、在算路）→ 结束（进入 `state.nav`，`nav_candidates` 会话清掉）。`error` 配 `note` 说明原因。

### 2.3 时序（正常路径）

```
屏(用户点了「去这儿」并输入/说出关键词)
  │ command{cmd:"nav_search", args:{query:"金茂大厦", req_id:"n-a1b2c3-0"}}
  ▼
App(DemoRuntime.handleScreenCommand → 回调 AppRuntime)
  │ command{nav_candidates, {req_id, items:[], phase:"searching", note:"在查…"}}
  │ searchDestinations(query)  // 复用 9442f5b，带当前定位、本市优先
  │ command{nav_candidates, {req_id, items:[…10条…], city_biased:true,
  │                          note:"按离你最近排，第1条最近", phase:"candidates"}}
  ▼
屏(列候选；用户点第 0 条)
  │ command{cmd:"nav_pick", args:{req_id:"n-a1b2c3-0", idx:0}}
  ▼
App
  │ 校验 req_id 匹配 + idx 在 [0, items.size) → 取回 Tip
  │ command{nav_candidates, {req_id, phase:"routing", note:"在算路线…"}}
  │ selectDestination(tip) → planRoute → beginNav(feed, ScreenPage.nav)
  │   ├─ dialog{dir:down, action:nav} → 屏翻到导航页
  │   ├─ state.nav（1 Hz）+ command{nav_shape} → 屏画指引与折线
  │   └─ fireAmap(dest,label) → 拉起高德 App（「确认后的执行段」）
  ▼
结束：清 nav_search 会话；屏已在导航页，按 state.nav 正常走
```

### 2.4 会话状态机（放 App 侧，手机是唯一事实源）

```
IDLE ──nav_search(query,req)──► SEARCHING
SEARCHING ──成功(items)──► CANDIDATES     // 发 nav_candidates(phase=candidates)
SEARCHING ──空/失败──► IDLE               // 发 nav_candidates(phase=error, note=分因文案)
CANDIDATES ──nav_pick(req,idx合法)──► ROUTING   // 发 phase=routing
CANDIDATES ──nav_pick(req,idx越界/req不符)──► CANDIDATES  // 拒绝+日志，不改状态
CANDIDATES ──nav_cancel(req)──► IDLE       // 清会话
CANDIDATES ──新的 nav_search──► SEARCHING  // 新 req 顶掉旧会话（旧 req 自动失效）
ROUTING ──planRoute 成功──► IDLE           // 进入导航，会话交棒给 _navFeed
ROUTING ──planRoute 失败──► IDLE           // 发 phase=error + 六种分因之一
```

- **一根状态、不留第二根**：会话状态用单个 `MutableStateFlow<NavSearchSession?>`（`req_id` + `phase` + `items` + `query`），和 `navFeed` 的「不留第二根」同一条理由。
- **手机 UI 与屏共用候选**：`nav_search` 直接调 `searchDestinations`，结果照旧写 `_destCandidates`；`nav_pick` 复用 `_destCandidates.value[idx]` 再调 `selectDestination`。这样手机屏上看到的候选和屏上的**是同一份**，不会两处各算一遍各说一句话。竞态约束：会话的 `items` 以 `_destCandidates` 当次快照为准，搜索期间新请求覆盖旧 req。

### 2.5 降级与失败（每档都要「能用」）

| 情形 | App 侧动作 | 屏侧应表现（交互方案待定，此处是约束） |
| --- | --- | --- |
| 没网 / key 没配 | `phase=error` + `AMapRoute.Reason` 分因文案 | 显示人话，不空白、不转圈 |
| 空候选 | `phase=error`，note =「没找到叫「X」的地方：换个词，或把城市写上」 | 明确「没找到」不是「没反应」 |
| 无定位 | `city_biased=false`，不下 `distance_m` | 显示「没法按本市排」，不许出现 0 米 |
| 老固件（不认识新 cmd） | App 侧过滤（`deliverable`）不发候选帧；上行 `nav_search` 根本不会被老屏发 | 保持现状，屏上无发起入口，正常被导航 |
| `nav_pick` 串台 / 越界 | 拒绝 + 日志，不改状态 | App 无回帧 = 屏上「点了没反应」，故建议配一条 `phase=error,note` 回执（见 §5 待确认） |
| 拉起高德失败 | 沿用现有 `_amapNav` 文案（没装退浏览器，都没接说清），同时自己的算路照走 | 导航页照常出指引，不因高德没装而中断 |

### 2.6 与两条既有「不许」的关系

- **不许因一句话自动导航**（`nav-frame.md` §6.4）：本方案的 `nav_pick` 是**屏上用户显式确认**后才发，等价于现在「人在手机上点一条」，不违反；反而禁止把 `nav_search` 直接接成算路。
- **不许让屏决定内容**（`screen-link.md` §上行）：`nav_search` 只给关键词、`nav_pick` 只给序号，候选和目的地坐标都在手机算，屏没有「画哪条路」的决定权。

---

## 3. 责任边界（谁来做什么）

| 环节 | 归谁 | 落地位置 |
| --- | --- | --- |
| 收集目的地关键词（输入 / 语音 / 预设） | **屏** | 屏侧交互方案（待定） |
| `nav_search` 上行 | 屏 | 固件组件 `screen_link_send_command` + 交互层 |
| inputtips 搜索 + 本市优先排序 | **手机** | 复用 `AMapInputTips` / `AppRuntime.searchDestinations` |
| 候选列表下行 | 手机 | 新 `command{nav_candidates}` |
| 候选的显示与点选 | 屏 | 屏侧交互方案（待定） |
| `nav_pick` 上行 | 屏 | 固件 + 交互层 |
| 校验 + 取候选 + 算路 | **手机** | `AppRuntime.selectDestination` → `planRoute` |
| 拉起高德（执行段） | 手机 | `AppRuntime.fireAmap`（已有） |
| 导航指引 / 几何下行 | 手机 | 已有 `state.nav` / `nav_shape`，不动 |
| 会话状态（req_id / phase） | **手机**（唯一事实源） | 新增 `NavSearchSession` |
| 结束条件 | 手机 | `planRoute` 成功/失败即清会话，交棒 `_navFeed` |

一句话：**屏是「目的地从哪来、选哪条」的输入端，手机是「去哪儿、怎么走、谁导航」的决定端。**

---

## 4. 接口签名草案（供实现参考，非最终）

```kotlin
// core/protocol/ScreenLink.kt —— CommandType 新增（加性，末尾追加）
enum class CommandType {
    ..., nav_shape,          // 现状
    nav_search, nav_pick, nav_cancel,   // 屏上行
    nav_candidates,          // App 下行
}

// core/protocol/ScreenLink.kt —— 候选 DTO（放 core，两端共用、单测可跑）
@Serializable
data class NavCandidate(
    val idx: Int,
    val name: String,
    val district: String,
    val address: String,
    @SerialName("distance_m") val distanceM: Int? = null,
)

@Serializable
data class NavCandidatesArgs(
    val reqId: String,           // @SerialName("req_id")
    val items: List<NavCandidate> = emptyList(),
    val note: String? = null,
    @SerialName("city_biased") val cityBiased: Boolean = false,
    val phase: String = "candidates",  // searching|candidates|routing|error
)

// core/runtime/DemoRuntime.kt —— 上行回调（宿主注入，真机/彩排共用一份分发）
var onNavSearch: (query: String, reqId: String) -> Unit = {}
var onNavPick: (reqId: String, idx: Int) -> Unit = {}
var onNavCancel: (reqId: String) -> Unit = {}

// handleScreenCommand 增加三条分支
CommandType.nav_search    -> { onNavSearch(args?.stringOf("query") ?: "", args?.stringOf("req_id") ?: ""); true }
CommandType.nav_pick      -> { onNavPick(args?.stringOf("req_id") ?: "", args?.intOf("idx") ?: -1); true }
CommandType.nav_cancel    -> { onNavCancel(args?.stringOf("req_id") ?: ""); true }

// core/screen/ScreenLinkServer.kt —— deliverable 增加（候选帧只发能收的连接；虽老固件丢帧不崩，但省流量）
msg.command?.cmd == CommandType.nav_candidates -> ver >= 4
```

> 注：`nav_candidates` 若决定不进 `CommandType`（例如改用 `dialog` 的一个新字段承载），
> 需在评审时定——见 §5 待确认①。本文按「进 `CommandType`」写改动清单。

---

## 5. 待确认项（评审要拍的）

1. **候选回传用 `command{nav_candidates}` 还是复用 `dialog`？**
   - 建议 `command`：候选是结构化列表（10 项 × 5 字段），`dialog` 是「一句话 + 一个动作」，装列表会把它撑成另一种东西；`command` 丢帧不掉线，更符合加性修订。
   - 备选 `dialog` 加 `candidates` 字段：好处是和「说话→回话」同一条线、天生有 `turn_id`；坏处是 `DialogPayload` 语义膨胀、`source`/`skill`/`action` 都要重新解释。
2. **屏侧输入手段**：① 复用 `mic_chunk` 语音（屏上说「去金茂大厦」→ 手机转写 → 当作 query）；② 屏上软键盘（1.75" 圆屏，输入体验与算力是问题）；③ 手机先发常用目的地预设、屏上只选。等「圆屏发起导航」交互方案定；协议对三者都兼容（都归到 `nav_search.query`）。
3. **屏上候选怎么显示 / 怎么点**：240×240 一屏放几条、滚动还是翻页、点选还是旋钮确认。交互方案定；协议只约定 `idx` 从 0 连续、越界拒绝。
4. **失败回执要不要单独一条**：`nav_pick` 串台/越界现在是「拒绝+日志」，屏上会「点了没反应」。建议回一条 `phase=error` 的 `nav_candidates` 给可见反馈，需交互方案配合。
5. **`nav_cancel` 是否必须**：手机端本就有「新搜索顶掉旧会话」，屏侧若没有显式取消入口可先不做；有返回手势就做。
6. **「屏直推目的地」的确切语义**：owner 说「只作为确认后的执行段」。本方案理解为 `nav_pick` 确认后由**手机**拿候选坐标算路+拉高德；若 owner 的意思是「屏把已确认目的地的坐标直接上行（跳过手机再选一次）」，则需加一条 `nav_go{lat,lon,label}` 上行、并明确它只由 `nav_pick` 之后触发——需澄清，避免和「不许自动导航」冲突。

---

## 6. 改动清单（文件级）

### 6.1 协议层（4 处）

| 文件 | 改动 |
| --- | --- |
| `protocol/screen-link.schema.json` | `command.cmd` enum 追加 `nav_search` / `nav_pick` / `nav_cancel` / `nav_candidates`（当前 15 条 → 19 条），description 补四条语义；如需候选结构，加 `nav_candidates` 的 args 定义 |
| `protocol/screen-link.md` | 新增一节「发起导航上行」（本方案 §2 精简版），写清时序、req_id、四张表、发布顺序 |
| `protocol/examples/command.json` | 补一条 `nav_search` 上行示例帧 |
| `core/.../protocol/ScreenLink.kt` | `CommandType` 追加四值；新增 `NavCandidate` / `NavCandidatesArgs` DTO；`ScreenCodec` 无改动（仍是 `encodeDefaults=false`） |

### 6.2 core 层（4 处）

| 文件 | 改动 |
| --- | --- |
| `core/.../protocol/ScreenLink.kt` | 同上（DTO 与枚举在此） |
| `core/.../runtime/DemoRuntime.kt` | `handleScreenCommand` 加三条上行分支 + 三个回调 `onNavSearch/onNavPick/onNavCancel`；会话状态机 `NavSearchSession`（req_id/phase/items）放这里（真机与彩排共用一份，和 `handleScreenCommand` 同理由） |
| `core/.../screen/ScreenLinkServer.kt` | `deliverable` 增加 `nav_candidates -> ver >= 4`（下行过滤） |
| `core/.../nav/`（新文件 `NavSearchSession.kt`） | 会话状态机与校验（req 匹配、idx 越界、覆盖旧会话），纯 JVM 可单测 |

### 6.3 apps/android 层（4 处）

| 文件 | 改动 |
| --- | --- |
| `apps/.../AppRuntime.kt` | 注入三个回调（`wireCommands`）：`onNavSearch → searchDestinations` + 发 searching/candidates 帧；`onNavPick → 校验 → selectDestination` + 发 routing 帧；`onNavCancel → 清会话`。候选帧组装（Tip → NavCandidate 映射 + broadcast）。会话状态流 `_navSearchSession` |
| `apps/.../AppRuntime.kt`（`beginNav`/`fireAmap`） | 复用现成链路，预计不改；确认 `nav_pick` 后走的就是 `selectDestination`，自动含 `jumpScreenTo=nav` 与 `fireAmap` |
| `apps/.../ui/NavCards.kt` | 手机侧候选卡与屏共用 `_destCandidates`，无需新 UI；可选加一行「屏上也能发起」提示 |
| `apps/.../LocationMonitor.kt` | 确认当前定位能被 `searchDestinations` 读到（已可用）；无需改 |

### 6.4 屏侧固件 / 补丁（3 处）

| 文件 | 改动 |
| --- | --- |
| `firmware/screen/components/screen_link/screen_link.c` | `ALLOWED[]` 加 `nav_search` / `nav_pick` / `nav_cancel` 三条（上行闸）；下行 `nav_candidates` 是解帧不是发帧，加 `handle_frame` 分支 |
| `firmware/screen/components/screen_link/include/screen_link.h` | 新增 `screen_link_send_nav_search/pick/cancel` 接口声明 |
| `firmware/screen/muse/muse-carpet.patch`（及 `COMMAND_NAMES`） | 屏侧交互层：发起入口 + 候选列表渲染 + 点选上报；`COMMAND_NAMES` 与目标帧解析同步三条新 cmd。**注意 `firmware/screen/app/main/app_main.c` 那棵树没入库，`SchemaDriftTest` 对它是明着 skip**——新命令的守卫只能靠仓库内的 Muse 补丁那张表 |

### 6.5 测试（5 处）

| 文件 | 改动 |
| --- | --- |
| `core/.../SchemaDriftTest.kt` | 现有「四张表同字」断言会自动覆盖新 cmd（只要 `CommandType`/`schema` 先加），确认不 skip；新增 `nav_candidates` args 字段对齐断言 |
| `core/.../-nav-search/`（新测试） | 会话状态机：req 匹配、idx 越界、空候选、串台覆盖、`phase` 流转、作废分支 |
| `apps/.../AMapInputTipsTest.kt` | 复用现有 8 条，不必改；确认候选→Tip 映射不丢 `distanceM` |
| `apps/.../RoutePlanningTest.kt` | 加「屏发起 → 候选 → 确认 → 算路 → 拉高德」接线回归（仿现有 search/select 回归写法） |
| `simulator/screencheck.mjs` / `screen.html` | 冒充件按 v4 加 `nav_search/pick` 上行按钮与 `nav_candidates` 渲染，端到端跑一遍（需起 `./gradlew :simulator:run`） |

### 6.6 改动量级与依赖顺序

1. **先协议**（schema + ScreenLink.kt 的 DTO/枚举）——`SchemaDriftTest` 会立刻要求四张表跟上。
2. **再 core**（会话状态机 + 回调 + deliverable）——纯 JVM，先跑 `:core:test` 全绿。
3. **再 apps**（接线 + 候选帧组装）——跑 `:apps:android:test`，回归 `RoutePlanningTest`。
4. **最后屏侧**（组件闸 + Muse 补丁 + 交互）——依赖交互方案出稿。
5. **发布顺序硬约束**：App 必须先认识新 cmd 并上线，屏才打开 `nav_search/pick` 上行（否则手机解不开 → 关连接，和 `mic_chunk` 同一条坑，`screen-link.md` §v4 已详述）。

---

## 7. 风险登记

| # | 风险 | 等级 | 缓解 |
| --- | --- | --- | --- |
| R1 | 手机对陌生 `cmd` 关连接，屏先发会整条链断 | 高 | App 先发版；`deliverable` 过滤；发布顺序写进文档与 §6.6 |
| R2 | 四张表漏改一处 → 屏发了一条手机解不开的帧 | 高 | `SchemaDriftTest` 自动比；固件树外的 `COMMAND_NAMES` 靠 Muse 补丁表兜 |
| R3 | 两轮候选串台（用户连搜两次），点旧候选导错地方 | 高 | `req_id` 关联 + 新请求作废旧会话 + idx 越界拒绝 |
| R4 | 屏上复现「全国重名导去大西北」 | 中 | 搜索一律走 `searchDestinations` 的本市优先；不许屏直推裸关键词算路 |
| R5 | 1.75" 圆屏候选列表放不下 / 点不准 | 中 | 交互方案阶段解决；协议支持分批（items 可分片）与翻页（idx 连续） |
| R6 | 手机 UI 搜索与屏搜索共用 `_destCandidates` 打架 | 中 | 单会话 + 新 req 覆盖；候选以当次快照为准 |
| R7 | 高德日配额/QPS 被屏侧频繁搜索刷爆 | 中 | `planRoute` 只在确认时算（已有口径）；搜索节流（评审定阈值）；不在冷启动/后台搜 |
| R8 | 交互方案未出稿，字段反复改 | 中 | 本文只锁责任边界与必填字段，`items` 留扩展位；交互细节单列 §5 |

---

## 8. 与现有文档的关系

- `protocol/screen-link.md` §上行「屏只能请求，不能决定」、§手势、§版本协商——本方案完全继承，不推翻。
- `protocol/nav-frame.md` §6.4「不许因一句话自动导航」——本方案用「屏上显式 `nav_pick`」满足，不违反。
- `docs/AMAP-ROUTE-2026-11-30.md` §5 算路配额与偏航节流——本方案不改算路时机，只在确认后算一次。
- 9442f5b 提交说明——本方案的候选逻辑地基，逐条继承，不重做。
