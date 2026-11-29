# 第三方材料与许可

仓库是 **public**。任何第三方代码、算法或素材进这个仓库之前，先在这里记一条出处。
没记录的，不进。

---

## Edge 朗读接口的时间令牌（`core/src/main/kotlin/com/carpet/satdemo/core/ai/EdgeToken.kt`）

| 项 | 值 |
|---|---|
| 上游 | [`rany2/edge-tts`](https://github.com/rany2/edge-tts) 7.3.1，文件 `edge_tts/drm.py` |
| 上游许可 | LGPL-3.0 |
| 我们的用法 | 逐行移植 `generate_sec_ms_gec_v2`、`_sha256_digest`、`_cs64_digest` 及常量表到 Kotlin |
| 性质 | 对 Microsoft Edge 在线朗读服务的**逆向实现**；算法本身不是微软公开的规范，也不在本仓库任何许可的授权范围内 |

这段代码的作用只是取得一个会过期的准入令牌（`Sec-MS-GEC`），用来连
`wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1`。
它不包含微软的任何二进制、模型或语音数据。

**为什么还是放进了 public 仓库**：桌面那条语音链（`tools/tts-edge.py`）本来就依赖 pip 装的
`edge_tts`，手机的语音要跟桌面同一个声音（晓伊），而本机没有任何 Azure 订阅 key。
许可风险和一条更强的兜底判据记在 `docs/DECISIONS.md` D13。

**这一步先坏时会怎样**：服务端改算法 → 令牌 403 → `NetVoice` 自动退百度那条无 key 的接口 →
界面「答句声音」那格从「晓伊」变成「网络兜底」，不会静默无声。

---

## 时空道宇 SDK（`apps/android/libs/*.aar`）

第三方 2026-10 提供的星历与基础通信 SDK，不是我们的成果，也按不到开源许可上。
详见 README 顶部说明。

---

## 小轨形象（`apps/android/.../ui/`、`firmware/screen/muse/avatar/`）

自己重画，不复制上游默认角色的像素。几何与色表约束、禁止事项见 `docs/AVATAR.md`。

---

## OkHttp（`core/build.gradle.kts`，`com.squareup.okhttp3:okhttp:4.12.0`）

| 项 | 值 |
|---|---|
| 上游 | [`square/okhttp`](https://github.com/square/okhttp) |
| 上游许可 | Apache-2.0 |
| 我们的用法 | 替换 5 个文件 21 处手写 `HttpURLConnection`（Providers / AzureSpeech / SiliconFlowAsr / NetVoice / NetworkMonitor），2026-11-14 引入 |
| 性质 | Maven 坐标直接引依赖，不改其源码；Android 自带同款，桌面彩排台与手机同一条传输代码 |

---

## Room（`apps/android/build.gradle.kts`，`androidx.room:room-runtime/room-ktx/room-compiler:2.6.1`）

| 项 | 值 |
|---|---|
| 上游 | [androidx room](https://developer.android.com/jetpack/androidx) |
| 上游许可 | Apache-2.0 |
| 我们的用法 | 对话台账（`TurnDatabase.kt`）落盘，2026-11-14 引入；KSP 注解处理（`1.9.24-1.0.20`，前半段必须跟 Kotlin 版本对齐） |
| 性质 | Maven 坐标直接引依赖，不改其源码；只住在 app 模块，`:core` 只见 `TurnStore` 接缝、simulator 不接 |

---

## DataStore（`apps/android/build.gradle.kts`，`androidx.datastore:datastore-preferences:1.1.1`）

| 项 | 值 |
|---|---|
| 上游 | [androidx datastore](https://developer.android.com/jetpack/androidx) |
| 上游许可 | Apache-2.0 |
| 我们的用法 | `MaintStore` 的 5 个维护配置键落盘（`maint_prefs.preferences_pb`），替代 SharedPreferences，2026-11-15 引入 |
| 性质 | Maven 坐标直接引依赖，不改其源码；MaintStore 构造时快照 + 写走 runBlocking，对外同步接口不变 |

---

## App 侧候选开源依赖（2026-11-14，仅评估，尚未引入）

App 侧地基件调研的完整方案见 `docs/APP-OPENSOURCE-BASICS.md`。此条先记账：

- ~~square/okhttp~~ — **已引入**，见上一节
- ~~androidx room~~ — **已引入**，见上一节
- ~~androidx datastore~~ — **已引入**，见上一节
- [ehsannarmani/ComposeCharts](https://github.com/ehsannarmani/ComposeCharts) — Apache-2.0，SOS 倒计时环
- [patrykandpatrick/vico](https://github.com/patrykandpatrick/vico) — Apache-2.0，能耗/里程曲线
- [pushpalat/JetLime](https://github.com/pushpalat/JetLime) — MIT，成长时间轴

---

## 圆屏场景层候选开源项目（2026-11-14，仅评估，尚未引入）

屏侧场景层调研的完整方案见 `docs/SCREEN-SCENE-OPENSOURCE.md`。此条先记账：

- [scott987-cmd/ESP32-Round-Clock](https://github.com/scott987-cmd/ESP32-Round-Clock) — Apache-2.0，同板（微雪 1.75C）手势启动器，若借代码从此处取
- [waveshareteam/ESP32-S3-Touch-AMOLED-1.75C](https://github.com/waveshareteam/ESP32-S3-Touch-AMOLED-1.75C) — Apache-2.0，同板官方例程
- [stack-chan/m5stack-avatar](https://github.com/stack-chan/m5stack-avatar) — MIT，程序化画脸引擎
- [Pan-wh/esp32-car-dashboard](https://github.com/Pan-wh/esp32-car-dashboard) — **无 license，只参考架构，不搬代码**

---

## 导航副屏的开源参考（2026-11-25，仅借架构，一行代码没搬）

出处：`docs/APP-CHANGES-2026-11-25-nav-screen.md` / `protocol/nav-frame.md`。
这一节特意把「哪个能搬、哪个只能看」写死，因为同名项目太多、licence 差别极大。

- [IamThejus/MotoNav](https://github.com/IamThejus/MotoNav) — **MIT**，Android 端把 TBT 指令经 BLE 推给 ESP32 圆屏。
  这一路**是这份列表里唯一确认可以直接借代码的**（连板子都是同一族）。要借的是它「手机算指令、屏只画」的分工。
- [CharlesXu/MotoNav](https://github.com/CharlesXu/MotoNav) — licence 字段是 `NOASSERTION`，
  README 明写「AI 辅助开发，**仅供非商业使用，禁止未经许可转售**」。**只读架构，一行不许搬**。
- [cnshaohua/MotoNav-1.75C](https://github.com/cnshaohua/MotoNav-1.75C) — 同为 `NOASSERTION`（无声明），
  用的是**微雪 1.75C 这块同板**，所以它对「240×240 上路线画得下什么」的实测结论值得看，代码不借。
- [shbmx/motonav](https://github.com/shbmx/motonav) / [Koo0527/New-MotoNav](https://github.com/Koo0527/New-MotoNav) — `NOASSERTION`，
  记在这里只是为了防止以后有人搜到同名就当 MIT 搬。
- [cervellopl/EdgeESP](https://github.com/cervellopl/EdgeESP) — MIT，ESP32-S3 的 Garmin Edge 式码表固件。
  **许可干净但架构不同**：它是「设备自己算导航」，我们这条是「手机算、屏画」（§6 那条「屏不许自己算 ETA」）。
  能借的是渲染那一层，不能借的是它的决策链。

### 两条没消掉的说法

1. 上一轮那份调研报告里提到的 **Glimpse**，这次按几个仓库名去查 GitHub 都查不到对应项目（`404`），
   所以**它的 licence 无法确认**。这一版没有搬它的任何东西，只借了「按车头朝上旋转折线 + 只画前方」这个画法，
   那是通用做法、不是某个仓库的表达。**要再引用它，先确认归属再说。**
2. **地图瓦片是另一件事，比代码 licence 更硬的边界**：高德 / 百度的渲染瓦片**不许重新分发到屏上**
   （服务条款禁止离线打包与二次发布），而且屏这边本来也不需要 —— `nav_shape` 传的是
   手机投影出来的**平面米制折线**，不是一张图。这条不是合规洁癖：一旦有人为了"让屏有底图"
   把瓦片塞进固件，那是把整个 demo 的商用前提换掉。

