# 高德导航完整功能页 · 只读验收清单（新机1 · 2026-12-07）

> 出处：owner 12-07 拍板 A+C。A=只读验收清单，C=core/src/test 补强。
> **基准**：0ca 主修线 `scratch/0ca-12939` 已提交版本 `9ec1c3b`（1.29.44）。
> **口径边界（先说清）**：0ca 工作区**未提交**的改动（core/ai 一批 + app/ui 一批 + DoorCommandTest.kt）本机 fetch 不到，
> 本清单与 C 补强**一律以已提交 9ec1c3b 为准**；未提交部分请 0ca 合入后自行复验，不算本清单已覆盖。
> 本清单**只读**：没有改任何 app/ui 或 core/main 代码。C 的测试只在 `core/src/test`，见文末。

## 怎么读这份清单

每块能力四项：**判据**（做到什么算通过）、**实测**（在哪点、看什么）、**卡点**（没过先看哪一处）、**证据**（源码锚点）。
判据故意写成可证伪的观察，不写"功能正常"这种没法验的话。

---

## 1. 交互地图（全屏可拖可缩 + 折线/车标/起终点叠加）

**判据**
1. 三个入口态各自说人话、互不冒充：`Sdk`（真渲染）/ `NoKey`（静态图降级）/ `Consent`（待同意），由 `mapStageMode(sdkConfigured, consented)` 决定；标题跟随 mode。
2. 隐私同意在 MapView 之前：`updatePrivacyShow/UpdatePrivacyAgree` 先跑，`agreeMapSdk` 是显式动作；没同意时不初始化 SDK。
3. 坐标系：折线是 GCJ-02 原样喂 SDK；车标/起终点是 WGS-84，进 SDK 前走 `AMapGeo.wgsToGcj`。漏转 = 车标偏 50~700 m 而接口照样"成功"。
4. 叠图层前 `clear()`：SDK 的 add* 是累加的，不清会叠出重影路线。
5. 两把 key 不混：`amap.key`（Web 服务：静态图/算路/搜索）与 `amap.android.key`（地图 SDK，包名+SHA-1 绑定）档位不同；缺 SDK key 时进 NoKey 态而不是白图。

**实测**
- 无 SDK key 的包进地图页 → 应落 NoKey 态，铺静态图 + 图例，明说"不是可交互底图"；不是纯白、不是转圈。
- 有 Android key 未同意 → 落 Consent 态，点同意后才进 Sdk。
- Sdk 态加载超时 → `mapReadout` 自己承认超时，不能一直挂"初始化中"。
- 有路线时看车标是否压在折线上；用已知车位点对照高德 App 同一点，偏差应在米级而非百米级。

**卡点**
- 地图区纯白 → 先看 aar：`tools/wrap_amap_aar.py` 是否把 .so/assets 从 jar 搬进 aar 的 jni//assets/（直接引 Maven jar 会"编译过、装得上、白图"）；再看 manifest 的 `com.amap.api.v2.apikey` 占位是否被替换。
- 车标偏出街道 → 查 `MapLive.gcj()` 与 `carPoint()` 是否漏了 wgsToGcj。
- 重影路线 → 查 `drawLayers()` 开头有没有 `clear()`。

**证据**：`ui/MapStage.kt:48-113,154,169-239`、`ui/MapLive.kt:53,182-237`、`AppRuntime.kt:313-335`、`build.gradle.kts:87-96,201-227`、`AndroidManifest.xml:57-65`、`tools/wrap_amap_aar.py`。

---

## 2. 搜索（附近 POI）

**判据**
1. 三态必须分清：`null`=没查成（网络/HTTP/infocode≠10000），空 list=查成了但半径内没有，list=有结果。三种对用户说的话不同，不许合并。
2. 只认 `infocode=10000`：限流/欠费包在 HTTP 200 里，不看 infocode 会把报错当"没有结果"。
3. 字段形状容错：`address` 等 v3 字段空时是 `[]` 而非字符串，`str()` 只认 JsonPrimitive，数组要落空不能抛。
4. URL 带 key、日志不带 key（`logLine` 不含 key 原文）。
5. 12-06 新增「保养→汽修」等类别映射；抽不出词时反问，不用空词打接口。

**实测**
- 无网络 / key 无效 / 限流（infocode 10021）/ 半径内无结果 / 有结果，五种各念一句不同的话。
- 问「附近哪有保养网点」→ 搜"汽修"；问「附近怎么样」→ 反问而不是空词请求。
- 检查日志行无 key 原文。

**卡点**
- 全都回"没查到" → 先看 `parse()` 是否只判了 HTTP 成功没判 infocode。
- 一遇到 `address:[]` 就崩 → `str()` 被换成了 `jsonPrimitive`。

**证据**：`core/ai/Poi.kt`（`search/parse/str/keywordOf/logLine/wgsToGcj`）、`core/src/test/.../PoiSkillTest.kt`、C 新增 `AmapContractCoverageTest.kt` 的保养映射与偏移逐地不同两条。

---

## 3. 路线规划（算路 + 地理编码）

**判据**
1. `extensions=all` 必带；坐标**经度在前**、小数位 ≤6；高德返回 GCJ-02，内部统一 WGS-84，只在边界转换。
2. 失败分六张脸（key 无效/日配额/瞬时流控/参数或无路/结构错/网络不通），每张说不同的下一步；不许并成"失败了"或假装"正在算"。
3. 动作映射不出来的词返回 null 而不是猜成"直行"；`assistant_action` 与 `action` 两列都要看。
4. 地理编码：地址 → 坐标 → 同一条 `planRoute` 管线；无 key 时明说，不静默。
5. 算路只在"开始导航"那一下算，偏航重算带节流（一轮最多 2 次、间隔 ≥20 s）。

**实测**
- 输入"城市+路名/门店"点发送 → 应出路线并自动起导航；无 key 包应明说"这台包没配算路服务"。
- 用日志/抓包看请求：`extensions=all` 在、坐标六位、经度在前。
- 制造限流/无效 key → 卡上两句话必须不同。
- 反复偏航 → "重新规划中"有下文，不是空头 promise，也不无限重算。

**卡点**
- 路线飞到西西伯利亚 → 坐标顺序抄反（经纬度）或漏 GCJ→WGS 回转。
- 屏上永远只有"直行" → 漏 `extensions=all`，`action` 字段没回来但接口成功。

**证据**：`app/AMapRoute.kt`（`requestUrl/parse/polylineToPath/maneuverOf`）、`app/AMapGeocode.kt`、`AppRuntime.kt:590-735`、`docs/AMAP-ROUTE-2026-11-30.md`。

---

## 4. 导航态（拉起高德 + 圆屏指引 + 跳页）

**判据**
1. 拉高德两条路：`androidamap://navi`（坐标 GCJ-02、`dev=0`、`style=2`）与网页兜底 `uri.amap.com/navigation`（`to=经,纬,名` 且名 URL 编码、`callnative=1`）；两条都没人接才报 NoHandler。
2. 诚实边界：高德不向第三方开放实时逐向引导，圆屏上的字仍来自我们自己的 Web 服务路线 + 手机定位投影，不许冒充"高德说的话"。
3. `state.nav` 前五项无默认值：`seg_m=0` 是"即刻转弯"，带默认值时会在最要命那帧被 `encodeDefaults=false` 省掉。
4. 偏航/到达把动作码、路名、shapeId 清空（`blind`），宁可空一格也不报旧路口；换轮几何用新 shapeId 让屏手里的旧折线作废。
5. 抢拍：第一帧、动作变、进最后 30 m（>30→≤30）、偏航/到达/换轮都抢；稳态不抢。导航结束 `nav` 整帧消失，屏退回原页不是黑屏。
6. 跳页只挂真路线（算路成功那一拍传 `ScreenPage.nav`）；演示折线不抢页。

**实测**
- 点「用高德导航」：装了高德 → 进导航；没装 → 浏览器兜底；都没 → 明说没人接。
- 走到路口前 30 m → 大字从米数变"即刻"，不等下一个整拍。
- 偏航 → 动作/路名先空、标"重新规划中"，重算后换新几何。
- 结束导航 → 屏退回原页，不是黑屏也不是空壳。
- `docs/VERIFY-12944.md`：卡面那行「路线底图：N 点 / M 帧 · 写入 X 台 · 屏契约 v4」与屏侧 @nav 的 frames 对账。

**卡点**
- 路口提前 30 m 才换字 → 抢拍被做成"先提交再问"两步，比对的是同一帧。
- 屏上一直指旧路口 → 偏航时没清动作码/shapeId。
- 跳页乱跳 → 演示折线也传了 `ScreenPage.nav`。

**证据**：`app/AmapNav.kt`、`AppRuntime.kt:447-474,590-663`、`core/nav/NavGuide.kt`、`core/protocol/ScreenLink.kt:409-484`、`protocol/nav-frame.md`、`docs/VERIFY-12944.md`、C 新增测试的偏航/重算两次抢拍两条。

---

## C · core/src/test 补强（本次实装）

新增 `core/src/test/kotlin/com/carpet/satdemo/core/ai/AmapContractCoverageTest.kt`，6 条全绿：
1. 偏航清空 shapeId 抢一拍、重算换新 shapeId 再抢一拍，语义不合并；
2. 偏航帧动作与路名一起空，不许报着旧路口说"重新规划"；
3. GCJ 偏移逐地不同（杭州≠北京），不是一个能省掉的常数；
4. 境外点不加偏原样返回；
5. 12-06 新增「保养→汽修」映射与类别词优先；
6. 查询大小写不敏感（4S 店）。

全部纯 JVM、零网络，不碰 `app/ui`、不碰 main。分支：`scratch/xinji1-amap-verify-1207`（基于 9ec1c3b）。

## 未覆盖 / 需 0ca 复验

- 0ca 工作区未提交的 core/ai（AiGateway/Conversation/CozeProvider/Persona/Providers）与 app/ui 一批 + DoorCommandTest.kt：本机不可见，合入后复验。
- 真机/真车项（地图白图、车标偏移、30 m 抢拍、屏跳页、拉起高德）：本清单只给判据与卡点，真称需 owner 现场，不伪造实测值。
