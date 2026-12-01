# 1.29.20：高德真路线接上 + 数字钥匙正式凭据内置（owner 三条令）

> 出处：owner 2026-11-30 在多维表（base `EuY0b8fnbaQfTIsH0EPcOaeLnIV` / 表 `tbl4UV7rpYeFEd8n`）连发三条评论：
> **13:18**「Apk不许变大是谁定的啊，取消这条，继续接入高德」（记录 `reczz28dbAZs84Ls`）、
> **13:19**「正式的就是之前发你的，直接写入APP」（`reczz28dbAZs4YSa`）、
> **13:21**「复测用的是1.75微雪屏，需要屏侧改动你同步远端仓库」（`reczz28dbAZs7SDZ`）。
> 这一篇是这三条落地的形状，以及**两条被改掉的原有条款**——改了哪条、谁改的、代价是什么，都写在这。
>
> 现行规矩：不假造、`core` 一行不引外部 SDK、失败原因必须可分辨、凭据不进仓库也不回显。
> ~~APK 不许变大~~ → 11-30 13:18 owner 取消，见 §1。

## 1. 「APK 不许变大」这条是谁定的：是我泛化出来的，已按令取消

查了出处，实话实说：

- 最早落在 **`docs/APP-CHANGES-2026-11-11.md:325`**（"不引第三方解码库（APK 不许变大）"）和
  同篇 `:501`（"照片不打包进 APK（APK 不许变大）"）——那两条各自针对**一件具体的事**（解码库、相册原图）。
- 从 11-15 起我把这句话抄进了每批文档头的"规矩不变"里（11-15 / 11-18 / 11-22 / 11-23 / 11-24 / 11-25 / 11-30），
  于是它从"这两个东西别塞进包"变成了"包体积是一条硬红线"，还进了 `AMapRoute.kt` 的注释和台账口径。
- **仓库里找不到 owner 的原话**。所以这是我自己把两条具体决定泛化成通用纪律的，不是您下的令——
  泛化成红线、并拿它挡掉一个功能，这一步做过头了。已按您的话取消。

取消之后重判高德这条路，结论**没变**，但理由变了（详见 `docs/AMAP-ROUTE-2026-11-30.md` §1）：

- 不再成立的那条：体积。导航 SDK 那十兆不再是障碍。
- 仍然成立的两条：`core` 不能引 SDK 类型（否则"纯 JVM 跑完整条业务链"当场作废）；
  Web 服务这套已经写完、称过、不需要新依赖，今天就能出可用的东西。
- **SDK 唯一多给的是实时引导**（偏航判定、车道、电子眼、高德自己的语音）。要它得再来一把
  **Android 平台**的 key（包名 `com.carpet.satdemo.app` + 签名 SHA1），和 §3 那把 Web 服务 key 不是同一把。
  这轮不拦着，等 owner 点一句就接。

## 2. 高德真路线：一条链路两个来源

`startDemoNav()` 和 `planRoute()` 现在喂的是同一个 `NavFeed` 接缝（`apps/android/…/app/NavFeed.kt`），
`AppRuntime.tickNav()` 每拍先 `feed.onPosition(currentPosition())` 再 `feed.tick(1.0)`。
屏侧、协议、`NavShapes` 那 5 字节规范序**一个字都没改**，`CONTRACT_VERSION` 仍是 4。

- `AMapGeo.kt`：WGS84↔GCJ02。**只在拿到回包那一刻整条折线转一次**，此后投影、锚点、下发全在 WGS-84，
  GCJ-02 出不了那一层（这是对原方案"两处转"的偏差，代价 <1 m 残差进几何，写在 AMAP 文档 §4）。
- `AMapRoute.kt`：URL 构造（带 `extensions=all`）、`polyline` 解析（**经度在前**）、动作词映射、
  十种失败面各一句。映射不出来返回 null，不许猜——高德说"减速行驶"而我们画"直行"，
  是替司机做了一个高德没做过的决定。
- `RouteNavFeed.kt`：把定位投影到折线上求沿线里程，1 Hz 那一拍自己算。
- 偏航**会**自动重算，但夹住：一轮最多 2 次、两次至少隔 20 秒，超了在日志里说"不再自动重算"。
  不夹就是一秒一次 HTTP，现场看不出区别，第二天账单看得出。
- 没配 key 的包照旧只跑演示路线，并明写"这台包没配路线服务"；算路失败四种说法各不相同。

## 3. 数字钥匙正式凭据烧进包（owner 13:19 的令）

改法（`apps/android/build.gradle.kts` + `AppRuntime.kt`）：

1. `local.properties` 新增/启用 `digitalkey.appid` / `digitalkey.key` / `digitalkey.imei`
   → `BuildConfig.DIGITALKEY_*`。**值和 `amap.key`、`azure.speechKey` 同一套机制**：
   `.gitignore:5` 挡着 `local.properties`，所以仓库里仍然不出现 appid/key/imei，界面和日志也不回显。
2. 取值顺序：**导入的文件优先，没有才用内置**。所以"换一份配置"仍是换车/轮换 key 的正路，
   内置那份不会挡住现场操作。
3. 「数字钥匙」卡冷启动就显示**已接入**，并多一行**凭证来源：内置（编译期烧进包）**——
   现场"这台怎么自己就通了"、"换了文件却没生效"，靠这一句分清，不用回来问。
4. `digitalKeyUsable()` 改成看"能不能长出凭证"，不再看文件在不在。
   顺带修掉一处会撒谎的地方：导入失败原先会把灯按成"未接入"，可内置那份其实还在。

**这推翻了 `docs/DIGITAL-KEY-EVAL-2026-11-25.md` §4 里"配置不进 APK"那一条**，是 owner 拍的，不是我自己改的。
一条后果必须写清：**这把钥匙能远程熄火**，编进包等于任何拿到 APK 的人反编译都能取走，
而这个 APK 是要在群里发的。缓解按 11-28 那次已证明有效的路子——**合作方后台留轮换口子**；
真要收口也简单：只在这台开发机出的包里内置，对外发的版本退回"导入配置"。等 owner 一句话。

### 3.1 顺手抓到一个会静默翻车的编码坑

`Properties.load(InputStream)` 只解 ISO-8859-1 和 `\uXXXX`。合作方给的 appid 就是**中文公司登录名**
（带**全角括号**，值本身不在这里回显——它是凭证三件套之一，口径和 key 一样只待在 `local.properties`），
走原来那句 `f.inputStream().use { load(it) }`
会被烧成乱码 → 鉴权 `10004`，而 10004 是"用户名或密码错"一个码混报两种错——
于是看起来像 **key 不对**，实际是**编码不对**。修法两刀：Gradle 侧按 UTF-8 读 `local.properties`，
`bakedField()` 把非 ASCII 一律出 `\uXXXX`（javac 在任何源文件编码下都认同一个字）。

## 4. 复测设备更正（owner 13:21）

复测那台是 **1.75 微雪**（`BOARD_TYPE=waveshare-s3-touch-amoled-1.75`，466×466 AMOLED），
不是 `053fc27` 那块 Spotpear 1.85 原屏。所以两条改判写在 `docs/SCREEN-COORD-2026-11-30.md`：

- 照片那条的第一嫌疑不能再用"原屏 `NO WI-FI`"当证据（那是另一块板），
  只剩一句可称：那块现在跑的 build 报个 SHA-256 前 8 位。
- 会话窗口的两个数我自己从 `firmware/screen/muse/muse-carpet.patch` 读出来了（带行号，见协同单 §4.2）：
  `WIN_LIFE_S = 60`、`WIN_REPLY_WAIT_S = 12`；**开窗锚点是"这句上行交出去那一刻"**
  （`s_turn_sent` 立在 `carpet_mic_end(true)` 之后），不是答句放音结束；续轮不刷 60 秒上限。
  由此冒出一条**在我们自己这边**的嫌疑：gap 用 `carpet_audio_live()` 认"答句还在放"，
  而 #76 那条"App 推来的 PCM 全零静音"若成立，屏会以为没答句 → 等 12 秒收窗。
  现场那一句钩子因此有用：**中断时屏上还在放音吗**。
- **但这条当天夜里就被屏侧自己的提交改判了**（origin/main `4fcde21`，12-01 凌晨）：
  窗口重写成 `WIN_IDLE_S = 45` / `WIN_FIRST_REPLY_S = 30`，**没有整轮硬上限了**——文字回话、
  答句在放、停播进 gap 各自续 45 秒；"手机发声时屏没有 `audio_chunk`"这一条他们写进了注释。
  所以 60/12 那两个数、以及"续轮不刷上限"这句**已经过期**，复核请按新行号读
  （协同单 §4.3）。屏侧同时把 App 侧 `AiGateway` 的会话账一起改了。
- 导航那半也在同一 commit 里落了码：`carpet_nav.c/h` + `carpet_link.c` 收 `nav_shape`
  （≤64 点/帧、逐帧 CRC、`shape_id` 换轮弃旧）+ `carpet_page.c` 导航页，
  台架实读 `@navtest points=130 crc=eda7 / frames=3 drops=0`。
  于是 1.29.20 剩下的只有两件事：**高德 key**（等 owner 私信）和**真 App → WS 那一程**。
- 屏侧改动按您的话走远端仓库（`docs/SCREEN-COORD-2026-11-30.md` 推 origin/main），不在群里口头传。

## 5. 自证与体积

- 单测：`:core` 449 + `:app` 142 = **591 条全绿**（含 `AMapGeoTest` 4、`AMapRouteTest` 14、`RouteNavFeedTest` 5、
  `RoutePlanningTest` 6、`DigitalKeyCardTest` 4、`DigitalKeyActionTest` 12、`NavAndPhotoLabelsTest` 9）。
  `RoutePlanningTest` 里三条是这轮新添的探测器：**「没有定位时不许编一个起点算路」**、
  **「贴不住折线时不许判到站」**、**「偏航重算这一轮最多 2 次」**。
  （**注**：这 591 是 rebase 到 origin/main `4fcde21` **之后**重称的数。第一次跑出的 589 是 rebase 前的树，
  屏侧那批改动动了 `ScreenLink`/`AiGateway`/同名用例，旧数不作数——**任何跨两侧的批次都必须重称**。）
- **顺带修掉一个会误导人的判定**（`RouteNavFeed.onPosition`/`tick`）：车贴不到折线时，投影被夹在折线端点，
  `totalM - distM` 会假得只剩几米，于是报「到站」、`stopNav()`、屏和语音一起收工。
  实测夹具是"路线画在北京、车在杭州"，一称就称出来了。现在**偏航优先于到站**：`yawing` 为真不判到站。
  这条不写清楚，下次现场"导航自己结束了"还会被当成屏的问题。
- **导航卡上那句"屏侧还没上报导航页"改成按屏实际报的页说实话**（`ui/NavCards.kt:navScreenLine`）：
  `4fcde21` 起 `ScreenPage` 有了 `nav`、导航页定在 **L2** 走现有 `page_report`，两侧已经能互证，
  那句在写它的时候是事实、现在会变成假话。三档各说各的：屏报 `nav` → 「屏自己报了『导航』这一页」；
  **没报过（`page == null`）→ 只说"这块屏没报过它在第几页"，不许谎称在、也不许谎称不在**；
  报的是别的页 → 「屏现在报的是「亲子」，导航页归屏自己切（L2）」。用例同步钉住这三档不混用。
- 数字钥匙那批用例每处显式传 `embeddedDigitalKey = null`：否则"未接入"那几条
  只在没配 `local.properties` 的机器上才绿——单测不该看构建机的配置改口。
- 体积（红线已取消，但照旧称，因为"涨了多少"仍是有效信息）：1.29.20 = **19,741,158 B**，
  比 1.29.19 的 19,301,066 B **多 440,092 B（+2.3%）**；依赖新增 **0 个**（这批 build 文件里
  没加任何 library，`META-INF` 全量比对也只剩原来那批 androidx/compose/kotlin/okhttp）。
  **这 44 万字节我没归因清楚**，不写成结论：涨在 dex（`classes16.dex` 单独就 4.6 MB 压缩后），
  第一嫌疑是 main 代码增量 + debug 包 dex 切分重排，而不是某个新功能。中间那次 rebase 前的
  19,330,978 B 不作数。**下个包带 zip-diff 对一次**，说不清就还挂着这条。
- 没做，且不是忘了：`AMAP` 文档 §5 说的**进程内算路缓存**这版没上——
  现场更需要看得清的是调用次数本身；SDK 实时引导等 owner 点。
