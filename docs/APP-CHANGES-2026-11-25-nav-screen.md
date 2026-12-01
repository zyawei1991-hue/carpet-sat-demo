# 1.29.13 用车养车（§3.1）· 导航副屏第一版

> 出处：owner 在飞书清单文档（`VnyZdUbJDoHF9RxAITCcitkEnjT`）「用车养车（§3.1）」那行
> 选中原文后回复「可以按你的建议做」，批准的是上一轮调研给出的两层设计
> （指引帧 + 几何折线，画法借鉴 MotoNav / Glimpse，转弯码表向 HiCar 与 androidx.car.app 对齐）。
> 规矩不变：下行不加新 frame `t`、不假造数据源、不占卫星报文预算、文案红线照 §6.1。

## 0. 这一版做的是什么

把圆屏从「一个箭头 + 一行距离」做成「一条会动的路线」，同时**不把导航 SDK 引进 `core`**。

拆成两层是因为这两件事的节拍和数据量差了一个量级，硬挤在一个通道里两头都做不好：

| 层 | 通道 | 节拍 | 内容 |
| --- | --- | --- | --- |
| 指引 | `state.nav`（加性字段） | 1 Hz，跨临近阈值时抢拍 | 动作码、`seg_m`、剩余距离/时间、状态位 |
| 形状 | `command{cmd:"nav_shape"}` | 一轮一次，分帧 | 相对锚点的 ENU 折线，64 点一帧 |

完整规格在 **`protocol/nav-frame.md`**，字段以 `protocol/screen-link.schema.json` 为准。
这份文档只记「为什么这么切」和「两边各欠什么」。

## 1. 三件先说清的事

### 1.1 和批准方案的一处偏差（口径变了，结论没变）

上一轮那份调研里说的是「紧凑 15 字节档、整帧 60–80 字节」。**实现里改成了 JSON 那一档**，
理由不是省事：本通道是 Wi-Fi 上的 WebSocket，屏侧组帧上限 4096 字节，
按字节打包省下来的二十几字节在这里**换不来任何行为差别**；而为它多养一套编解码，
换来的是「两边各写一遍打包、各错一遍」的风险。

但那份字节预算**没有扔**，它降级成了两件事，都还在用：

1. `NavShapes.packPoint` 那份 5 字节规范序（东 LE16 + 北 LE16 + 段型）是**两侧共同 CRC 的对象** ——
   屏不许拿 JSON 原文算 CRC（键序、空格不受我们控制，两侧序列化器一换就对不上）。
2. 它是字段预算表（`nav-frame.md` §2.2）：将来真要往窄链路上放时不必重谈字段。
   **`road` 是唯一挤不进那份预算的字段**，所以它从一开始就被标成可选、且屏侧那一格允许空着。

一句话：紧凑档从「传输格式」改成「字段纪律 + CRC 的规范字节序」。今天没有代码走紧凑档。

### 1.2 不升契约版本

`nav_shape` 挂在 **v4 上不升 v5**（`CONTRACT_VERSION` 仍是 4，`SUPPORTED_VERSIONS` 不变）。
理由和当初的 `wake`、`photo_chunk` 一模一样：固件对解不开的 `t` 是**直接关连接**，
而不认识的 `cmd` 只是丢这一帧。老固件收不到 `state.nav` 也什么都不发生 —— 它手写 cJSON 只读认识的键。
`ScreenCodec.forVersion` 因此**没有**为 nav 加降级分支（和 `maint` 不同：那一档在老固件的 `UI_CARD`
表里查不到会画出一根横杠，必须降；`nav` 查不到就是不画）。

### 1.3 必填五项没有默认值，这条是硬红线

`ScreenCodec.json` 是 `encodeDefaults = false`，等于默认值的字段整个不上线。
**`seg_m = 0` 是「即刻转弯」，是这条链上最要命的读数** —— 一旦带默认值，
它正好在「马上要转」那一帧消失，屏拿上一帧的 350 米续着画。这就是 2026-11-02 那次
`sat.module_ok` 的同一个形状（那次实拍到「卫星终端离线」永远挂在屏上）。

所以 `NavState` 前五项（`maneuver / seg_m / route_m / eta_min / flags`）**没有默认值**，
并被 `SchemaDriftTest` 两条测试钉住：后来人加一个 `= 0` 会当场炸。

## 2. App 侧已落地（都在 `:core`，纯 JVM 可测）

| 文件 | 是什么 |
| --- | --- |
| `core/…/protocol/ScreenLink.kt` | `CommandType.nav_shape`、`NavManeuver`（声明顺序＝紧凑码号）、`NavFlags`（5 个位）、`NavState`（12 个字段，前五项必填）、`StatePayload.nav` |
| `core/…/nav/NavGuide.kt` | `NavReading`（SDK 无关的读数结构）+ 归一化 + 抢拍判定。**只有一个入口 `onReading()`** |
| `core/…/nav/NavShapes.kt` | 经纬度 → 锚点 ENU 米制投影、64 点分帧、整条 CRC-16/CCITT-FALSE |
| `core/…/engine/DemoEngine.kt` | 构造参数 `nav: NavGuide? = null`，`snapshot()` 里 `nav = nav?.current`。注入方式同 `tpi` / `ephemeris` |
| `core/…/screen/ScreenLinkServer.kt` | `deliverable()` 多一条 `nav_shape -> ver >= 4`（省流量，不是防掉线：几何一单几十帧） |
| `protocol/screen-link.schema.json` | `state.nav` 对象（12 个属性 + required 五项）、cmd 枚举加 `nav_shape` |
| `protocol/nav-frame.md` | 帧规格（屏侧手写 cJSON 就照这份） |

归一化里三条值得单独说的规则：

- **偏航 / 到站时把动作码清空**（`blind`）：重算还没回来时 SDK 给的是旧路线上那个路口，
  继续报出去就是「前方 200 米左转」指着一个已经不作数的路口。**宁可屏上空一格，也不要报一个错的。**
- **只有一个入口是故意的**：不是「先算、再问要不要抢拍、再提交」三步。算和提交一旦分开，
  调用方就能把顺序写错 —— 先提交再问，比对的两边就是同一帧，抢拍永远不触发，
  而这个 bug 在现场表现为「路口提前 30 米才换字」，谁都不会怀疑到调用顺序上。
- **`heading` 手机侧已绕回 0–359，屏侧要做的是反向旋转而不是当绝对方位**；
  缺失时屏保持上一次朝向，**不许归零**（归零等于宣布车头朝北，是假信息）。

测试：`NavGuideTest` 8 条、`NavShapesTest` 8 条、`SchemaDriftTest` 新增 2 条
（码表同名同序 + 只许末尾加；`seg_m:0` / 零值 flags 必须真的在线上，且没导航时不许留空壳）。
`:core:test` 418 条全绿、1 条按设计 skip。

## 3. App 侧还没做（下一步，需要外部条件）

1. **导航 SDK 适配器** —— **11-30 改走 Web 服务，这条按新方案落地了一半**：
   `apps/android/…/app/AMapRoute.kt`（算路 + `action`→`NavManeuver` 映射表，就落在这层，
   `core` 一个字不引高德）+ `AMapGeo.kt`（GCJ-02↔WGS-84）+ `RouteNavFeed.kt`（GPS 投影到折线）。
   **不装 SDK 的两条理由**：aar+so 是十兆量级，直接破「APK 不许变大」；SDK 类型进不了 `core`，
   否则 `DemoEngine` 那条「纯 JVM 跑完整条业务链」当场作废。代价说清：HTTP 只给一条算好的路线，
   没有实时引导拍，所以"车走到哪儿"是我们自己把定位投影到折线上算的。
   方案、坑（`extensions=all`、经度在前、GCJ-02 偏移 50~700 m）、配额与条款边界见
   **`docs/AMAP-ROUTE-2026-11-30.md`**。剩下的只是 owner 的 key 一到位就能真算。
2. **路线点采样**：SDK 给的是整条路线的 `coordList`，要按走廊裁窗（建议以车为心、
   前后各 ~500 米、约 5 米采样 ≈ 200 点）再喂 `NavShapes.project`。
   `MAX_POINTS = 512`、超 int16 范围整条丢，这两条已经钉在生成侧。
3. **Android 端那个导航页 UI**：`NavState` 已经能直接渲染，但手机上那一屏今天还没有。
4. **`urgent` 到 `pushStateNow()` 的接线**：`DemoEngine` 目前是 1 Hz 定时发 snapshot，
   抢拍要一条「立刻推一帧」的路，别做成第二个定时器。

## 4. 屏侧要做的事

### 4.1 第一问（决定后面几件事，请先答这个）

**导航页归 L2 场景页，还是 L3 功能页？**

- **L2** → 要进 `ScreenPage`，屏要用现有 `command{cmd:"page_report"}` 报上 `nav`，
  手机首页那块镜像要能显示「屏在导航页」。代价：`ScreenPage` 加值会同时动
  schema 的 `ui.page`、`dialog.action`、屏侧 `PAGE_NAMES` 三张抄本（`SchemaDriftTest` 会拦住不一致）。
- **L3** → **不上报**（`ScreenPage` 的类注释就写着「L3 功能页不上报」），`ScreenPage` 这一版不动。
  手机只推内容，屏自己进出那一页。

**这一版按你的选择留了口子但没替你选**：`ScreenPage` 保持原样八页，一个字没加。
理由有两条 —— 一是「页面归屏、内容归手机」（D10）本来就是这么切的，
`nav` 是内容不是页；二是导航页很可能就是一层功能浮层（导航结束要退回来的那种），
那它是 L3。但如果产品要手机上那块镜像显示「屏正在导航」，就必须是 L2，
那就补 `page_report` 那一张表。**这个决定在屏侧，不在手机侧。**

### 4.2 具体四件

1. `on_command` 加 `strcmp(cmd,"nav_shape")` 分支（就在 `audio_chunk` / `photo_chunk` 那一段旁边）。
   参照 `carpet_audio_on_chunk` 的「换 id 重置 + seq 连续校验」，只是这里换的是 `shape_id`。
2. 解析 `pts`、按 `nav-frame.md` §4.3 那份 5 字节序重算整条 CRC 比对；
   **断号或 CRC 不符 = 丢整个 `shape_id`，不补线、不猜**。一条屏上同时只留一条线。
3. `state.nav` 解析 + 渲染（配方在 §5）：`nav` 缺失/null = 退回原来那一页，
   **不许黑屏、清屏、弹错**，和 `ui` 缺失同一条规矩。
4. 转弯码表 `NAV_MAN_NAMES` 照 schema 手抄，**只能往末尾加**；认不出的名字画通用箭头。
   `flags` 用位判，不要用五个 bool（原因见 `nav-frame.md` §2.3）。

## 5. 渲染配方（240×240 那一圈怎么摆）

1. **线按车头朝上画**：把所有点先绕原点反向旋转 `heading`（度），再平移到圈心。
   自车是圈心那个点，永远在中间。没有 `heading` 就北向上。
2. **纵向压缩**：前方 500 米压进 240 px，缩放约 0.5 px/米；横向同比例否则路口会歪。
3. **本车前方那一段加粗**（约 2 px，其余 1 px）；`seg_type` 匝道画虚线、环岛画小圈、
   路口内连接段画最细 —— 这四档就是段类型能承担的区别，再多画不出。
4. **大字是 `seg_m`，不是 ETA**：按 §2.1 那三档跳变（>300 每百米、30–300 每十米、≤30 换「即刻」+放大箭头）。
5. **画一条「进度」而不是画一条路线**：把已走过的那段用暗色/剪掉，只留前方。
   一条完整路线在 240 px 的圆里是一团线，看不出自己走到哪了。
6. `flags & YAWING` → 箭头那一格空着并标「重新规划中」；`& IN_TUNNEL` → 标「推算」。
7. **别做动画堆叠**：1 Hz 一拍，每拍一次全量重绘就够。任何「平滑插值」都会让屏在
   帧迟到时画出手机从没发过的位置，那种错只有实拍才看得见。

## 6. 验收口径

- 手机起导航 → 屏上出现折线 + 大箭头 + 距离；**断掉 `nav_shape`（老固件）仍然有箭头和数字**。
- 走到路口前 30 米 → 那一行从数字变「即刻」，**不等下一个整拍**（抢拍那条生效）。
- 偏航重算 → 屏上箭头和路名**先空掉**、标「重新规划中」，重算完成后换成新一轮几何。
  中途看到「前方 200 米左转」指向旧路口 = 清空那条没做对。
- 结束导航（`NavGuide.stop()`）→ `nav` 键整帧消失，屏退回原来那一页，**不是黑屏、不是空壳**。
- 故意丢掉 `seq=2` 那一帧 → 这条线**完全不画**，不是画出两段接起来。
- 老固件（v≤3）收到 `nav_shape`：静默忽略、不掉线。
- 全程：卫星链路一条 nav 都不许出现（屏侧不需要防，手机侧 `deliverable` 与 `MessageBudget` 两道都不给它路）。

## 7. 锚点（给屏侧 agent 读代码用）

- 指引生成：`core/src/main/kotlin/com/carpet/satdemo/core/nav/NavGuide.kt`
- 几何分帧：`core/src/main/kotlin/com/carpet/satdemo/core/nav/NavShapes.kt`
- DTO / 码表 / 位定义：`core/src/main/kotlin/com/carpet/satdemo/core/protocol/ScreenLink.kt`（`NavState`、`NavManeuver`、`NavFlags`）
- 逐连接过滤：`core/src/main/kotlin/com/carpet/satdemo/core/screen/ScreenLinkServer.kt` `deliverable()`
- 帧规格：`protocol/nav-frame.md`；schema：`protocol/screen-link.schema.json` `state.nav` / `command.cmd`
- 守卫：`core/src/test/kotlin/com/carpet/satdemo/core/protocol/SchemaDriftTest.kt`
