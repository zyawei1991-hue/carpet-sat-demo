# 屏侧现场手册 · 2026-12-20 演示日用

> 写给自己人照着做的，不是架构说明。每一步两样东西：**预期现象**、**没出现看哪一处**。
> 出处只认三种：这台机器上的固件源码（`muse-gadget-sdk-main`，12-01 那版 patch 打出来的树）、
> 本仓库 `protocol/` 与 `core/`、和现场串口日志。**台架通过不等于真链路通过** —— 每个台架钩子
> 都单独标了，别拿它的绿去替链路的绿。
>
> 被测机是 **1.75 寸微雪圆屏**（466×466 AMOLED，我们自己的 UI，mic 是活的）。
> Spotpear 1.85 那块原屏 mic 数字静音（−100 dBFS），**不许拿它做对话或收图复测**（`docs/SCREEN-COORD-2026-11-30.md` §4.1）。

## 0. 到场要带的

| 东西 | 为什么必须有 |
| --- | --- |
| 一块屏 + 充电宝/USB-C 线 | 电池撑不住整场，且熄屏策略跟供电走（§9） |
| 一台电脑 + USB 串口，**串口终端开着** | 现场所有"没出现看哪一处"最后都落在这里的一行 `@` 读数 |
| 手机（跑 App 的那台）+ 它的热点 | 链路默认拨的是热点网关地址（§4） |
| 本手册 §10 那几条命令抄在纸上 | 现场没网也能敲，别到时候翻仓库 |

串口那条命令是**行首加 `>`**（`>carpet`、`>page`）。终端里看到 `@carpet ...` 才是屏答的话。

## 1. 上电与开机

- **预期**：亮起我们的脸（`face` 页），中文。屏上不该有 `NO WI-FI` 那行字。
- **没出现看哪一处**：
  - 全黑 → 供电/电池。串口 `>power` 回读电量与充放电；`>power.reset` 是硬复位（**只在演示前用，演示中途别按**）。
  - 亮 `NO WI-FI` → 走 §3 配网。
  - 亮的是英文 → `>zh` 切中文；子集字体缺字会是方块，缺字就换措辞，别现场改字库。

## 2. 版本确认（12-20 早上第一件事，30 秒）

- **预期**：`>carpet` 那一行里 `contract=v3`（谈到的档位，不是编译期默认），
  并且 `>phototest`（§6）能出图。
- **没出现看哪一处**：
  - 想确认那台跑的 build 含不含收图帧：12-01 刷的是 `build-muse-s3-175-carpet`，
    `muse-gadget.bin` **4,063,232 B**、patch **47 节 / 1,035,104 B / SHA-256 `dc38461c…`**
    （`docs/SCREEN-COORD-2026-11-30.md` §3.2）。对得上就**不用再查版本**，剩下只查链路和渲染。
  - **构建号不等于协商版本**：`contract=v3` 是编译期常量的话就是假绿。看 `>carpet` 的
    `contract=v%d` 与 `linked=1` 同时成立才算谈到（`carpet_link.c:1719` 那行打印，值来自
    `on_connected()` 里真正协商回来的 `negotiated`，`carpet_link.c:975-977`）。

## 3. 配网

- **预期**：屏连上指定网络，`>carpet` 的 `wifi=1`。
- **怎么做**：优先用屏上设置页的 Wi-Fi 键盘。**中文 SSID 那个键盘点不动**（已知），
  所以热点名用纯英文数字。键盘点不动时走串口：
  `>wifi set <ssid 的十六进制> <pass 的十六进制>`（开放网络第二段写 `-`），
  不用重启 —— `muse_settings_set_wifi` 自己 notify，下一次扫描就去找它（`muse_input.c:1409-1430`）。
- **没出现看哪一处**：
  - `>carpet` 仍 `wifi=0` → 屏上扫不到就换信道/换热点名。
  - **NVS 里存的是上一台机器的网络**（比 `CONFIG_HOMEHUB_WIFI_SSID` 优先级高）。
    现象是"我明明配了它却连别的"。清掉：`>wifi clear`（会先印 `@wifi was ssid=...`），
    然后**重启**才退回编译期那条（`muse_input.c:1405-1411`）。
  - 屏上存过哪几个网：`>status`（回读 board/chat/device，含 SSID，**密码不印**）。

## 4. 链路拨的是哪条地址

出厂常量 `CONFIG_SCREEN_LINK_URL="ws://192.168.43.1:8443"`、
`CONFIG_SCREEN_LINK_ID="WS175B-A3F7"`、`CONFIG_SCREEN_LINK_FW="muse-0.1.0"`（`devices/sdkconfig.carpet:48-52`）。
读取顺序是 **NVS(`muse`/`link_url`) → 出厂常量**（`carpet_link.c:1184-1198`）。

- **预期（手机开热点这一档）**：手机自己是 `192.168.43.1`，**设置页一格都不用填**，屏直连 App。
- **没出现看哪一处**：
  - 先念 `>carpet` 最后一行 `@carpet url=... src=...`。**一半的"连不上"其实是"拨的是上一台电脑那条"**。
    `src=factory` = NVS 那格从没填过（不是丢了）；`src=nvs` = 有人改过。
  - 热点开了**客户端隔离** → 拨不通。填手机在那个网里的真实地址：设置页那一格，或
    `>url ws://a.b.c.d:8443`（清空回出厂：`>url clear`）。只认 `ws://`/`wss://` 开头，
    填错当场拒（`carpet_link.c:1315-1317`），别指望屏自己去猜。
  - 手动踢一次重连：`>retry` → `@retry kicked=1 retries=N linked=0/1 wifi=0/1`。

## 5. 与 App 配对（白名单）

出厂 `screen_id` = **`WS175B-A3F7`**，App 侧白名单出厂就带这一个值
（`docs/APP-SCREEN-CONNECT.md:17`，源头 `core/.../screen/ScreenLinkServer.kt:22`）。
所以**这一步正常是不需要任何动作的** —— 除非换了屏或改了编号。

- **预期**：App 的「圆屏」页出现这台屏；屏侧 `>carpet` 的 `linked=1`。
- **没出现看哪一处**（App 侧三种失败态**都渲染成"未连接"**，得靠 App 日志那句话分开，
  `docs/APP-SCREEN-CONNECT.md:252`）：
  - `demo lock` /「「允许圆屏接入」没开」→ App 侧那个开关（`ScreenLinkServer.kt:121-125`）。**这是最常见的一条，先查它。**
  - `unknown screen` /「编号 不在白名单里」→ 屏发的 `hello.screenId` 和 App 白名单不一致（`ScreenLinkServer.kt:137-141`）。
  - `bad contract` → 首帧解不开就**直接关连接**（`ScreenLinkServer.kt:130-134`）。现象是"连上又掉、几秒一次"，
    这时屏侧 `>carpet` 的 `fails`/`wd` 会涨（`carpet_link.c:1719-1722`）。**版本没对上，不要靠重试硬撑。**

## 6. 逐页过一遍（演示各画面）

页名是契约的一部分，和 App 的 `ScreenPage` 一字不差，共 9 个（`carpet_page.c:200-205`）：
`face` `picker` `vehicle` `kids` `avatar` `clock` `gallery` `photo` `nav`。

现场每页这样过（`>page <名字>` 走的是手机上 `dialog.action` 同一条路，所以**一次验两件事**：
屏翻没翻、`page_report` 报没报上去 —— `muse_input.c:1037-1047`）：

| 页 | 敲 | 预期现象 | 没出现看哪一处 |
| --- | --- | --- | --- |
| 脸/首屏 | `>page face` | 脸 + 底下那条带念答句 | 带是空的：`>carpet` 的 `face=<0/1> mode=<1/3/4> at=/`len` 分清"没收到"和"收到没画"（`carpet_link.c:1729-1737`） |
| 场景三张卡 | `>page picker` | 车 / 亲子 / 对话三格，当前高亮 | 内容不跟着变是 App 侧 `state.ui.card`，不是屏 |
| 车辆 | `>page vehicle` | 四行：卫星 导航 对话 呼救 | 各行吃的是 `state` 的哪一项见 `carpet_page.c:245-249` |
| 亲子 | `>page kids` | 三行：对话 过境 安全 | 同上 |
| 助手 | `>page avatar` | 答句行 | — |
| 时钟 / 相册 | `>page clock`、`>page gallery` | 右滑氛围层那两页 | 相册有槽没图 = §7 |
| 照片 | `>page photo` | 显示最近那张 | `>carpet` 里 `carpet_photo_dump()` 那行（收了几张、丢过几次、为什么丢） |
| 导航 | 见 §8 | — | — |

翻页之后**必须核一次上报**：`>carpet` 的 `@carpet nav=<页名> reported=N last=<页名>`。
`nav` 是屏自认的当前页、`reported` 是发出去几条、`last` 是最后一条名字；
三个数对不上就是这一行说的，不用猜（`carpet_link.c:1748-1753`）。
`page_report` 只在页**真的变了**时发，所以重连后要看到 App 那格复明，靠的是
`on_connected()` 里补的那一次 `carpet_page_reshare()`（`carpet_link.c:984`）。

## 7. 相册（收图）

**两步复测，顺序不许颠倒**（`docs/SCREEN-COORD-2026-11-30.md` §3.1）：

1. **台架自环**（只证明"接收+自动跳页+解码+渲染"这条本机链是通的，**不证明链路**）：
   `>phototest` → 每按一次换一张 `album_id`，按两次能看轮播。UI 应自动跳到相册/照片页。
2. **真 App 经 WS 推一张**：
   - **App 侧念**相册卡那一行：写「照片已推给 <屏名>」还是「这块屏只谈到 v2」。
     这一行决定下一步是刷固件还是查屏的渲染 —— **先念它，别先查屏**。
   - **屏侧念**：`>carpet` 里 `@photo 收齐 …` / 丢弃原因。帧到了、字节对、没跳页 → 是渲染/翻页那一层，App 改也够不着。

现场要知道的三条事实（都读的是代码，不是承诺）：

- 环槽是 **8 槽 PSRAM、断电即清**（`carpet_photo.c:28`、`:39`、`:152`）；**没有 NVS/flash 落盘**，
  全树 `carpet_photo.c` 里搜不到 `nvs`/`spiffs`/`fopen`。所以"看不到历史图片"在断电之后是**设计如此**，
  唯一兜底是 App 重推最近这几张。
- 内存不够时**整张不收、留一行日志**，不挤语音那 2 MB（`carpet_photo.h:9-14`）——现场语音是主路，照片让路。
- **这条通道不回 ack**（`carpet_photo.h:29`），App 只能证明自己写进了发送通道。
  想要"屏画出来了"的实证，得新加一条上行（见接口差异表最后一段），本轮演示**不做**。

## 8. 导航页（已知会"按了没反应"，现场照这个走）

**现象与原因**（结论 + 证据在回复里，这儿只给现场动作）：车辆页那一行「导航」点了会跳过去，
但下一个 tick 只要 `state` 里没有 `nav` 这个键，屏立刻弹回场景页 ——
`carpet_page.c:1829` `if (!n.active) { nav_to(s_scene_pg); return; }`。
`n.active` 只由合规的 `state.nav` 立起来（`carpet_nav.c:146`），键一消失就塌（`carpet_nav.c:112`）。
App 侧在跑 `beginNav(...)` 之前根本不下发这个键（`AppRuntime.kt:258`），
而"撤帧不需要超时"是 App 侧写死的设计（`DemoEngine.kt:75`）。

- **预期（正确顺序）**：App 那边**先点开始演示导航**，屏上再点「导航」行 → 停在导航页，
  进度随每秒那一拍走。
- **没出现看哪一处**：
  - 弹回场景页 → 是 App 没在发 `state.nav`，**不是屏坏了**。让 App 侧确认那一拍有没有下发。
  - **有指引、没底图** → 几何帧被丢了：`nav_shape` 要求 `state.nav` 先到、且 `shape_id` 对得上
    （`carpet_nav.c:194`）。这是**顺序问题**，不是丢包。
  - 台架读数是**显式跳页**的，和真链路不同路：`>navtest` 打印里自己写了
    `（台架显式跳页；真实 state.nav 不自动切页）`（`carpet_link.c:1702-1703`）。
    **所以 `>navtest` 全收不代表现场点那一行能进导航页** —— 这一条 12-20 前必须真链路走一遍。
  - 回读：`>navtest` → `@navtest 全收 points=N crc=XXXX`，随后 `carpet_nav_dump()`；
    `>nav off` 后应 `ready=0 points=0`。逐帧丢了多少看 `drops`、`last_drop` 那句原因。

## 9. 对话链（唤醒 → 上行 → 答句 → 窗口）

- **预期**：喊唤醒词开窗，说完 → 屏上出转写 → App 出答句（文字带 + 语音）。
  1.75 这块屏的唤醒词与 Spotpear 原屏那句**不同**，现场先确认喊哪句。
- **钩子（按这个顺序称）**：
  1. `>mictest` / `>micup [秒]` —— 上行采集与一帧上行；`>mic` 看闸门模式，`>micen`、`>micraw` 看更细的。
  2. `>audtest [秒]` —— 本机造"有词有停顿"的音频走同一条解码，验屏自己放得出（**台架**）。
  3. `>winbench [秒]` —— 空闲窗读数。**中断那一刻屏上还在放音吗**是现场那个钩子：
     读 `@window` 那行后缀（`text` / `live` / `resumed` / `gap wait`）；
     读到 `gap wait` 而屏上确实在放音，才是 App 推来的 PCM 有问题（`docs/SCREEN-COORD-2026-11-30.md` §4.3）。
  4. 说话超过 8 秒被截是**采集硬上限**（100 帧 / 256 KB / 8 秒），不是窗口；两件事别说成一句"不稳定"。
- **窗口现在没有硬顶了**：开窗先给 30 秒等首答，之后任何活动（文字回话、答句在放、停播进 gap）各续 45 秒
  （`WIN_IDLE_S=45`、`WIN_FIRST_REPLY_S=30`）。**别再按 11-30 那版 60 秒数。**

## 10. 熄屏、唤醒与供电（最容易在现场咬人的一条）

- **事实**：App 侧的 `wake` 下行**屏已实现、App 从没发过**（详见接口差异表）。
  **所以现场叫不醒熄屏的屏 —— 只有按 POWER 键。**
- **预期**：演示中途屏熄了 → 人过去按一下 POWER。
- **要提前做的两件事**：
  1. 屏设置页里**「熄屏后保持联网」必须开着**。`wake` 那条注释写死了前提：
     熄屏只把无线进 modem sleep、关联不断，才收得到下行；
     **电池熄屏满 2 分钟会 nap（关 Wi-Fi），那一刻 socket 本来就没了一条下行帧都进不来**
     （`carpet_link.c:951-962`、`ScreenLink.kt:137-139`）。
  2. 想整场不熄屏：`>stay`（保屏）、`>bright`（亮度）、`>amb [on|off]`（氛围层）、
     `>burnin`（防烧屏检查）。

## 11. 守护灯 / 事件链

- **台架**：`>event <kind>` 本机造一条事件帧走同一条 `on_event()`，不联网也能称点灯
  （`carpet_link.c:894-914`）。8 条守护类会点亮灯并拼一句中文：
  `sos_triggered`（"求救已发出"）、`sos_acked`（"卫星已确认求救"）、`sos_failed`、`sos_cancelled`、
  `fence_enter`、`fence_exit`、`sentinel_motion`、`downlink_msg`（`carpet_link.c:724-772`）。
  `link_switched` / `sat_visible` / `track_reset` **明写不点灯，只留日志** —— 亮它们就是假造。
- **真帧**：`event` 帧在这个项目里是 **App→屏的下行**（屏注册 `s_cb.on_event` 收，`carpet_link.c:1409`）。
  现场要的是**真 App 发一条**（例如布防后走过围栏），不是 `>event`。
- **没出现看哪一处**：布防后灯不亮，只有两种可能（`docs/SCREEN-COORD-2026-11-30.md` §5）：
  灯吃的是事件而不是 `state.sentinel.armed`（读的是 `on_event` 那一路，已确认），
  或那一帧当时根本没到（看 `linked` 和 App 侧发送日志）。

## 12. 掉线三步（现场 30 秒版，按顺序念）

1. `>carpet` → 看第一行 `wifi=? linked=? contract=v? gap_s=? wd=? fails=? retries=?`
   - `wifi=0` → 屏自己的网，§3；
   - `wifi=1 linked=0` → 网有、链路没起，§4 看 `url`/`src`，再 §5 看 App 那个开关；
   - `linked=1 gap_s` 很大 → 链路活着但 `state` 停了，问题在 App 那一拍。
2. `>retry` → `kicked/linked/wifi` 三个数，踢一次看它能不能自己回来。
3. `>status` → board/chat/device（含 SSID，密码不印）。

> ⚠️ **台账口径**：12-01 那两轮复测的截图读数都是 `wifi=0 linked=0 contract=v0`
> （`D:\dev\tmp\p0-regress-1201\`、`D:\dev\tmp\album-1201\`）。
> **屏当时压根不在链路上，那两轮不能算通过，也不算失败** —— 只能算"没称"。
> 12-20 之前任何一条验收，第一步都要先把 `>carpet` 那一行抄进台账。

## 13. 现场禁做

- 不许现场改 `>url` 之后不写来源就收工（`src=nvs` 会带到下一台机器上）；演示结束 `>url clear`。
- 不许用 Spotpear 1.85 原屏替 1.75 做对话/收图验收（mic 死的）。
- 不许拿 `>phototest`、`>audtest`、`>navtest`、`>event` 的绿写进"端到端通过"那一栏。
- 演示中途不刷机、不 `>power.reset`、不 `>wifi clear`（后两条都要重启才生效）。

## 14. 每条验收要抄进台账的读数（预期值 / 实测值 两栏）

| # | 项 | 读数在哪 | 预期值 | 实测值 |
| --- | --- | --- | --- | --- |
| 1 | 链路在 | `>carpet` 第 1 行 | `wifi=1 linked=1 contract=v3 gap_s<3` | |
| 2 | 地址来源 | `>carpet` 的 `url=` | `src=factory`（热点档）或 `src=nvs` 且地址是今天这台 | |
| 3 | 翻页双向 | `>carpet` 的 `nav=`/`reported=`/`last=` | 与刚翻的页一致，`reported` 在涨 | |
| 4 | 收图（真 App） | App 相册卡那一行 + 屏 `@photo 收齐` | 两处都念得出同一张 | |
| 5 | 相册留图 | 断电后重开 | **只留内存 8 槽，断电即清**（预期就是没有历史图） | |
| 6 | 答句语音 | 屏上带 + `>carpet` 的 `face/mode/at/len` | `mode=4` 且 `at` 在走 | |
| 7 | 连续对话 | `>winbench` 的 `@window` 后缀 | 出现 `text`/`live`/`resumed`，不该在放音时读 `gap wait` | |
| 8 | 导航页 | 真 App 跑导航时点「导航」行 | 停在 `nav` 不回弹 | |
| 9 | 守护灯 | 真 App 布防后越界 | 屏上那句中文 + 灯亮 | |
| 10 | 熄屏恢复 | 按一下 POWER | 亮 + Wi-Fi 重连 + 链路复联 | |
