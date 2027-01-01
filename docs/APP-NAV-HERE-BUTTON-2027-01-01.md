# 「导航到这里」直达按钮 · App 方案与圆屏交互建议

> **性质**：方案 + 实装对账文档（owner 12-31 拍板后 App 侧已实装；**不碰协议与固件**）。
> **出处**：owner 12-23 在评审文档 #1 线程提问「APP 上不能直接做一个导航到这里的按钮吗？圆屏上应该怎么交互你也帮我想想」；总控 12-24 13:0x 派单（群 om_x100b7c12c18b3ca0dd90656528194df 单2①），台账 `reczz28qzcsxRffI`。
> **代码基线**：1.29.101（1ab1860），全量闸门 1319/0。本文行号按该树。

## 0. 一句话结论

**能做，而且现有链路已经铺好了大半**；真正缺的不是按钮，是「对话气泡里的商户/位置文字 → 一个可导航的 POI 坐标」这一段。
只给 `BubblePlaceCard` 加一颗「导航到这里」而不补这段，按钮要么退化成现有的「去地图」，要么在商户名有重名时把人带到错误目的地（这正是 12-08 问题 B4b 已经踩过的坑，不能重犯）。

## 1. 现状盘点（源码实证）

| 层 | 现状 | 位置 |
| --- | --- | --- |
| 气泡挂卡 | `Bubble()` 在 AI 回答上用 `BubbleCard.isPlaceLike(line.text)` 触发 `BubblePlaceCard` | `apps/android/.../ui/HomeShell.kt:796 / :1063 / :1068` |
| 位置卡内容 | 一张通用提示条「和位置有关 · 点开地图查看」+ 一颗 `GhostAction("去地图")`，调用 `app.openMapStage()` | `HomeShell.kt:1068-1090` |
| 触发词 | 13 个关键词（`附近/哪里能/门店/换胎/加油站/充电站/修车/4S/天气/温度/下雨/下雪`），只判「像不像位置」，**不产出商户名或坐标** | `HomeShell.kt:1063` |
| 拉起高德 | `AppRuntime.openAmapNav(address)` 已有完整口径：手输地址优先 > 本轮 `navDest` > 车位；地址经 `resolveAddressThenRoute` → `AMapInputTips` 本市优先取最近一条 → `planRoute` → `AmapNav.launch` | `AppRuntime.kt:1289 / :1322` |
| Intent 适配 | `AmapNav.nativeUrl` / `webUrl`：`androidamap://navi`（GCJ-02、`dev=0`、`style=2`）优先，浏览器 `uri.amap.com/navigation` 兜底 | `AmapNav.kt:23-64` |
| 导航副屏卡 | 出行段已有 `KeyAction("用高德导航去这儿") { s.app.openAmapNav(dest) }`；`dest` 来自地图页的已选目的地 | `ui/NavCards.kt:277-280` |
| 屏侧数据 | `state.nav`（1Hz 指引）+ `command{cmd:"nav_shape"}`（一轮一次折线）走 v4 不升版；屏自己报 `page_report = nav` | `docs/APP-CHANGES-2026-11-25-nav-screen.md`、`protocol/nav-frame.md` |

**结论**：气泡位置卡与出行导航卡用的是同一套 `openAmapNav`，但气泡这一侧没有把「回答里的那家商户」变成 `dest`；所以今天从气泡只能进地图页，不能一键导航。

## 2. App 侧方案（推荐：B 档「候选解析 + 直达」）

### 2.1 数据模型与解析

新增一个纯 JVM 小模型（进 `core` 或 `app` 的纯函数对象，视后续是否要给屏用而定；**本方案只定口径**）：

```
PlaceCandidate(name: String, address: String, distanceM: Int?, lat/lon: GeodeticPosition?)
```

抽取顺序（不引新 SDK、不动 `core` 零外部 SDK 约定）：

1. **优先结构化**：若 AI 回答里已经带可解析的地点名/地址行（如「XX 轮胎店（XX 路 88 号）」），直接把地点名交给现成的 `AMapInputTips` 输入提示接口。
2. **兜底关键词窗口**：按 `BubbleCard.isPlaceLike` 命中后，从回答文本里截取地点名片段，走同一套 `AMapInputTips.requestUrl(key, keywords, originWgs)` + `rankNearest`（本市优先、按球面距离本地重排）。
3. **单发动作不摆候选列表**：和 `resolveAddressThenRoute` 一致，取最近一条直接拉起高德；结果用一行回执说清「已按「XX」拉起高德导航」或「没找到这个地点，去地图自己选」。
4. **绝不猜坐标**：解析不出地点名时不显示「导航到这里」，只保留现有「去地图」；把不能做诚实说成不能做，比拉错地方好。

### 2.2 卡面与交互

`BubblePlaceCard` 从「提示条 + 去地图」升为「地点摘要 + 两颗动作」：

```
┌───────────────────────────────────────────┐
│ 📍 和位置有关 · <地点摘要或"位置相关回答">  │
│ [ 去地图 ]        [ 导航到这里 ]            │
└───────────────────────────────────────────┘
```

- 两颗动作均为 **48dp 触摸区**，沿用现有 `GhostAction` / `KeyAction` 与 `Ink` 色板，不新造控件。
- `app.amapConfigured == false`（没配 `amap.key`）时「导航到这里」置灰，文案沿用现成「地图没配置」口径，不隐藏按钮让人以为功能丢了。
- 点击后：先给 snackbar「在查「XX」的位置…」，成功后给「已拉起高德导航：XX」；失败给「没找到「XX」，去地图自己选」——**不写「已到达 / 对方收到 / 导航成功」**（§6.1 与任务红线同一把尺）。
- 拉起高德后，我们自己的算路与 `state.nav` 照旧在后台跑，圆屏仍读我们这条路线；高德实时引导不可被第三方读取，这条诚实边界原样保留（`AmapNav.kt` 文件头注释）。

### 2.3 文件级改动清单（待 owner 拍板后执行）

| 文件 | 改动 | 风险 |
| --- | --- | --- |
| `app/ui/HomeShell.kt`（`BubbleCard` / `BubblePlaceCard`） | 增地点名抽取纯函数 + 两颗动作 + 结果回执；`Bubble` 传入 `line.text` 不变 | 只动气泡挂卡，不碰 `Bubble` 状态栏与发送状态 |
| `app/AppRuntime.kt` | 复用 `openAmapNav(address)` 与 `resolveAddressThenRoute`，必要时补一个「按名称直达并回报结果」的薄封装 | 不改动「手输地址优先」既有优先级（B4b 修复不能退） |
| `app/AMapInputTips.kt` | 不改解析，仅复用 `Tip` / `rankNearest` | 零 |
| `app/ui/NavCards.kt` | 不动（已有「用高德导航去这儿」） | 零 |
| `apps/android/src/test/.../ui/BubblePlaceNavTest.kt`（新增） | 抽词/重名本市优先/无 key 降级/红线文案断言 | 纯 JVM |

**明确不碰**：`core` 协议与 `protocol/*`、`ScreenLinkServer`、屏侧固件、版本 bump；不引高德导航 SDK。

## 3. 圆屏侧交互建议（供总控转屏侧评估，不替屏侧定稿）

1. **不加新协议字段、不升 v4**：圆屏继续消费 `state.nav` + `command nav_shape`；手机拉起高德后，我们自己的路线与引导继续推屏，屏端行为一字不改即可先跑通「手机点按钮 → 屏上仍显示同一条路线」。
2. **屏上若也要「导航到这里」入口**：建议做在屏的**导航页 / 位置相关卡**上，按下不直接发新协议，而是走现有的「屏发起请求 → App 侧动作」通道（由屏侧确认现有 `command` 是否有可复用的请求位；**没有就先不做，不为一颗按钮新开 v5**）。点击态给「手机正在算路…」，不要屏上假装在导航。
3. **页面归属与置顶**：屏侧进入导航页后照旧 `page_report = nav`；App 侧 `contextKey(ScreenPage.nav)` 目前返回 `null`（只置顶 vehicle/kids/avatar），建议保持——导航路线已在出行卡与全屏地图页，不额外抢首页重心。
4. **误触保护**：圆屏为触摸/旋钮交互，任何「导航」动作至少 48dp 命中区 + 按下的可见反馈；若与语音播报同屏，先停当前播报再起导航，避免两边同时说话。
5. **诚实措辞**：屏侧只说「路线已推给屏 / 导航已交给高德」，沿用 `NavCards.kt:118-120` 的「屏自己报了导航这一页 / 没报过」口径，不替高德认领实时引导。

## 4. 验收与测试口径

- **单测**：地点名抽取（含重名、无地点、天气类误触不产坐标）；无 key 时按钮文案；全程过 `SosCopy.BANNED` 与「对方收到/已送达/已读」红线。
- **真机两条**（owner 现场称，合流出包后）：
  1. 问「附近哪里能换轮胎」，回答气泡出现「导航到这里」，点击后拉起高德且目的地理所当然是回答里那家店（不是车位、不是当前位置）。
  2. 断掉 `amap.key` 或模拟无 handler：卡上明确说没配置 / 没人接，不静默失败。
- **闸门**：core + app 全量 0 失败 0 跳过（1.29.101 基线 1319/0），本方案实装时净增用例数按实报。

## 5. 圆屏交互建议补章（owner 12-31 拍板实装后补）

App 侧已按 §2 落地 `BubbleCard.extractPlace` 纯函数 + `BubblePlaceCard` 两颗动作 + `AppRuntime.openAmapNav` 复用，
`Bubble` 的状态栏与发送状态零改动。圆屏这一段按 §3 的建议收口为以下四条，**本批不改屏侧任何代码**：

1. **协议不升版**：圆屏继续消费 `state.nav` + `command nav_shape`（v4 口径一字不动）。手机点「导航到这里」之后，我们自己的算路与推屏照旧跑，屏上出现的仍是同一条路线；高德实时引导不可被第三方读取，这条诚实边界保持。
2. **屏侧入口暂不新增**：若要做屏上「导航到这里」，走既有「屏发起请求 → App 侧动作」通道；现有 `command` 无合适复用位就**不做**，不为一颗按钮新开 v5。
3. **误触与语音互斥**：圆屏为触摸/旋钮，导航类动作维持 ≥48dp 命中区与按下可见反馈；若与语音播报同屏，先停当前播报再起导航，避免两边同时说话。
4. **措辞边界**：屏侧只说「路线已推给屏 / 导航已交给高德」，沿用 `NavCards.kt` 的「屏自己报了导航这一页 / 没报过」口径；不写「已到达 / 对方收到 / 导航成功」。

**实装对账**：`HomeShell.kt`（`BubbleCard.extractPlace` / `BubblePlaceCard`）、`Primitives.kt`（`GhostAction.enabled`）、
`BubblePlaceNavTest` 5 例（抽词/两动作+查址与落点回执/没找到地点失败回执/无 key 置灰/天气不产地点且 Bubble 状态栏不回归）。
