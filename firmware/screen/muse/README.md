# 圆屏换底座到 Muse Gadget SDK：车联页与 App 侧要接的东西

这份是给**另一台电脑**看的。你要研究的是"功能整合进我们自己的 App"，所以正文在第 5 节；
前面几节只到"能把这一版重出来、能刷上板"为止。

基准：本文件正文的功能状态记到 2026-11-06 契约 v3 那一轮；**补丁本身更靠前** ——
它已经带上 11-11 的两轮（播放任务的 PSRAM 栈 + 屏侧上行 `mic_chunk`，`HANDOFF.md` §15.17、§16）、
11-12 的 `ack` 无条件回读（§18.2），以及 **11-13 凌晨的语音唤醒词整块**（§18.4）。
手机那半边的 v4 不在本仓库里，**屏侧只能靠串口回读判它到没到位**，别从这里的代码推。
唤醒词这一版**改了分区表**，第一次装必须全片刷（§3 第 4 步）；
而且**真人语音唤醒还没称到**（台架没有能出声的物理输出设备），别把它当已验收的功能。

---

## 1. 为什么换底座（一句话，不展开成因）

目标是 **AI 对话在圆屏本机上跑**（会听、会说、动态表情）。我们自己那套 `firmware/screen/app/`
里这三件事全得从零写；Meta 的 Muse Gadget SDK 已经把
"麦克风 → 上行 → 云端答句 → TTS → 口型/表情动画" 这条链做完了，而且官方就带
Waveshare ESP32-S3-Touch-AMOLED-1.75 的板级支持（跟我们手上这块是同一块，屏 466×466 CO5300 QSPI、
CST9217 触摸、ES8311+NS4150B、16MB flash + 8MB octal PSRAM）。

所以路线是**用 Muse 当固件底座，把 Screen-Link 客户端搬进去当手机那一路的入口**，不是二选一。
老的 `app/` 那套继续留着当对照和回滚路径（它自己的构建与刷写在 `../HANDOFF.md` 里，
板子插回来就是另一份 build 目录、另一套 defaults）。

## 2. 这棵树在哪、能不能推

- 树：`D:\dev\projects\muse-gadget-sdk-main`，分支 `muse-carpet`，baseline `cdc169d`
  （那条提交就是官方 zip 的快照，**里面一个我们的字都没有**）。
- **没有 remote，也永远不要加。** 这棵树混着第三方 BSP 预编译 blob 和客户材料；
  要往任何地方同步只走 `muse-carpet.patch` 这一条口（见下一节）。
- 我们的全部改动 = 59 个文件、16393 行新增 / 193 行删（文本部分；另有三份二进制素材：305,708 字节的字库、
  445,568 字节的星轨钟面底图和 16,125 字节的相册台架测试 JPEG）（`muse-carpet.patch`，24,212 行 / 1,294,988 字节，
  `git diff --binary` 打的，三份二进制在里面都是 base85 段。）
  这两个数字每次重打 patch 都要跟着改，别信上一版留下的 —— 这一组是 2026-12-05（11-28 三项 P0 根修 + 11-30 导航页/
  滑窗重设计 + 11-30 复测夜 muse_serial 栈溢出修复 + 12-01 相册入口修复：氛围轮换收敛成 时钟↔相册、
  时钟页有照片时露「相册 N 张 · 右滑看」、gallery 退成 App 跳页门厅、相册环槽 3→8、跳页条目右侧画 →；
  12-03 导航自动跳页：路线收齐上升沿自动跳导航页、醒着才跳，`>navtest nojump` 台架钩子；
  12-04 owner 拍板 stay_online / wake_on 出厂默认改开；
  12-05 wake 拍板①屏侧：出厂初值表加一行 `.stay_online = true`，详下；
  12-05 UX 三大投诉整改：逐屏文案改短句人话并与 App 侧叫法对齐（以协议层事件定义为唯一口径）、
  断链按钮补「按下→处理中→结果」三段反馈、页面圆点命中修复、设置 Muse 页「测试连接」不再静默失败、
  `>click` / `>dot` / `>ui.hatchtest` 台架钩子，详见 carpet-sat-demo/docs/SCREEN-UX-FIX-2026-12-05.md；
  12-05 P0 四问题①手势整改：外页划动/点空处不再回脸、长按（≥800ms 且位移<24px）成唯一主页手势、
  `>gest hold` / `>gestfrom hold` 台架钩子，详见 carpet-sat-demo/docs/SCREEN-P0-2026-12-05.md；
  12-06 SOS 冻结闸豁免占位「—」：手势矩阵台架实测抓到「导航这类不带 sos 的局部 state 帧（`on_state` 整帧替换）
  把 sos 打成占位 `"—"`、冻结闸误判成 SOS 进行中 → 长按回主页失效」——冻结闸与状态页 F_SOS 强调色都豁免 `"—"`，
  真实进行中档位（待命/待发送/已发出/已确认）照旧冻结，详见 carpet-sat-demo/docs/SCREEN-P0-2026-12-05.md；
  12-06 第二轮手势（下滑=回主页）：用户实测「想回 avatar 滑不回去」——12-05 关掉外页滑动后只剩
  长按、不可发现（且落控件上还会被吃掉）；外页下滑 ≥60px 改回中心 Avatar（功能层/场景环/氛围通用，
  设置格豁免——它的列表要竖向滚动），长按保留为冗余路径，氛围右滑轮换不动，
  详见 carpet-sat-demo/docs/SCREEN-SWIPE-HOME-2026-12-06.md；
  12-07 页面栈手势（R2 §D 八拍板落地）：左滑深入/右滑退回栈主轴（主页←时钟←相册门厅←照片页，
  照片页左滑回时钟=读法 B）、外页右滑出栈回主页、外页下滑/长按全废止、分组定稿（车载=出行导航/卫星通信/
  养车顾问/呼救、亲子=聊聊天/英语陪练）、场景环第四张「默认」卡+其他组（自动/周边生活）、脸格色环+徽标
  （呼吸防烧屏）、覆盖层过渡方案 B（tileview 瞬切不变、动效落目标 tile）、`>gestfrom <dir> [x y]` 带起点台架口，
  详见 carpet-sat-demo/docs/SCREEN-GESTURE-STACK-2026-12-07.md）；
  12-07（晚）UX 四问题整改：主页横滑改回 B 原语义（左滑→设置格/右滑→时钟固定落时钟，1b1158d 的
  对调按 owner 实测反馈撤回）、设置页中文上 carpet 档（`carpet_page_zh_font` 惰性 22/28 tiny_ttf，
  子集多路径扫描纳入设置页字表、值位 130→110 让位行名）、三按钮说明行改「下面的按钮换手机上的卡片」，
  详见 carpet-sat-demo/docs/SCREEN-UX-FIX-2026-12-07.md）；
  12-08 车载/亲子页底三按钮+说明行拍板删除：屏侧不再发 card_next/card_auto（协议名与
  SchemaDriftTest 口径一字未改），`>click` 台架口只认 poke/detail，
  详见 carpet-sat-demo/docs/SCREEN-UX-FIX-2026-12-07.md §④拍板后续）
  在本机实读的；SHA-256
  `b8a8c4b7ef0fd64b8e7edec517ed7f5f9a919620ff732f4e0b18039db0c88606`（2026-12-19 重打；
  上一版 14d0aa2c… 是 12-05 口径，后见 12-18 及 12-19 流水条目）。
  **这一版 snapshot 打的时候 owner 正在本机并行改同一棵树**（muse_input.c / muse_settings_ui.c/.h /
  muse_chat.c / carpet_page.c 等都有 12-04/05 的进行中改动），表里的数字按打 patch 那一刻实读，
  owner 收尾后再重打会再变，别拿这版当他们的定稿。
  下面逐文件表的首列数字这一轮全部按补丁实读重对了一遍 —— 上一版（12-03）号称全表重读，实际仍有漂移：
  carpet_nav.c/.h 两行整个漏了没建，carpet_page.c、Kconfig、carpet_link.c/.h、carpet_photo.h、muse_input.c、
  muse_voice.c 的数也停在更早的轮次，本版全部改正；对数要用补丁切段实读，别拿
  `git diff --numstat cdc169d` 的合计当真相（它不含 intent-to-add 的新文件）。
  **小墨烘焙头像这一轮（11-25）**：owner 11-23 拍板「按建议做」—— AI 出 idle/listening/speaking，
  happy 用 idle 身子 + speaking 脸，error 用 idle + 本地愁眉小嘴；统一压进现有 `C_*` 语义调色板，
  生成 64×64 五态索引头 `avatar/muse_pixel_sprites.h`（67,710 字节，编译后约 20 KB）。渲染器把源图反向最近邻映射到
  会呼吸/ bob/ hop 的现有几何，再叠程序化眨眼、说话口型、摆铃和三套道具；场景遮罩仍由旧几何生成，脸不重画。
  COM8 已全量构建（app 0x3e1000，分区余 3%）并 app-flash 哈希校验；Spotpear 新屏同一补丁也构建通过（app 0x3e1000，
  余 3%）；`:core:test --rerun-tasks --no-build-cache` 实跑 386/386、0 失败。五态 + 三场景真机截图逐张实看通过，
  speaking 两张帧比到口型与铃铛位置变化。**连续眨眼没单独截到，保留未测**；源图/烘焙脚本/量化预览/真机证据在
  `firmware/screen/muse/avatar/` 与 `firmware/screen/tools/bake_xiaomo.py`。该轮补丁空仓 `git apply: OK (44 sections)`；
  当前含 11-25 会话窗口修复的补丁为 45 sections，`byte-compare: 45/45 identical`。
  **SOS 全局抢占 + D17 + 假手机三轮（11-27）**：`sos_triggered/sos_acked/sos_failed/sos_cancelled/fence_exit`
  与 `state.sos.level=acked` 平台回执进入 top-layer 紧急遮罩；`sos_acked` 文案改为「卫星已确认求救」。
  普通 dialog、卫星可见、守望动静、链路切换和下行消息不抢占；显示时冻结四方向，「知道了」可关。
  COM8 串口状态/文案/手势台架通过；顶层截图路径已从活动屏改到 `lv_layer_top()`，脸页、设置页、钟面
  三条路径各截 466×466 真实像素，均为黑底 59.9% + 2,604 个琥珀色像素的完整遮罩。
  `CHAT_WINDOW=y` 与 `=n` 两档全量构建均通过（app 均 `0x3e1000`、余 3%），y 档已按明确偏移全片刷并校验；
  `:core:test` 无缓存实跑 400/400。假手机本地 WS 三个独立 turn 各 38 帧/96,000 B、peak=8192，
  同轮分段也通过，但真屏/真 App 未接。该轮补丁 45 sections、逐字节 45/45，SHA-256
  `896ff7d2ca26a2389951c5c6300c326b00b900aaef9a5d6179dafcd3aca74f0d`。
  **12-05 wake 拍板①：stay_online 出厂就开（屏侧自报，只欠纯电池 S10b）**：owner 12-04 拍板熄屏保持联网
  出厂即真。改动是 `muse_settings.c` 出厂初值表加一行 `.stay_online = true`（nap 闸门是
  `!stay_online && …`，缺键=false 意味着熄屏满 120s 整机离网，App 的 wake 下行永远叫不醒；
  `.wake_on = true` 本来就是 11-12 的「缺键=默认开」设计，不是这轮新增）。NVS 里已写过
  `muse/stay_online` 的板子仍按存值走，想关在设置页那一格关。验证口径：build FEXIT=0
  （app `0x3f1000`、余 1%——比上一版 0x3e1000/3% 长，是因为 owner 12-04/05 并行加了
  muse_chat.c 等，不是 stay_online 这一行撑的），app-flash COM8 带哈希校验过；RTS 复位启动行
  打印 `nap stays online, wake on`，`>stay` 回读 `@stay on=1 nap=0 naps=0 drops=0 wifi=0`。
  纯电池 S10b（拔 USB 后假手机/App 发 wake → 亮屏）**还没称**：带线台架 USB host 把 CPU 顶着
  睡不下去，称不出来；需要人手拔线那趟，owner/验收排。本版 snapshot 打的时候 owner 正在
  同一棵树上并行收尾（muse_chat.c、carpet_page.c 前置声明、zlib 依赖等），表内数字按
  打 patch 那一刻实读。
  **owner 11-28 P0 复测三项根修（y 档已刷并补台架证据，真 App/真手指仍欠）**：①「按屏上按键还是不能快速回连」——
  旧按键只踢了 Wi-Fi 看守，Screen-Link 自己仍在 1/2/5/10/30 秒退避里睡；现在任一实体键都同时
  `muse_wifi_power(FULL)` + `muse_wifi_apply()` + `carpet_link_retry()`，显式重扫绕过「附近 lately 没热点」
  缓存，Screen-Link 的 `BIT_RETRY` 打断三条失败等待，手动请求后下一档回到 1 秒；`>retry` 与
  `>carpet retries=` 可回读。COM8 断网台架读到 `@retry kicked=0 retries=0`，同刻 `wifi=0 linked=0`：
  Wi-Fi 未起来时 gate 尚未创建 Screen-Link，无退避可打断，这一轮不算通过也不算反证；仍要 Wi-Fi 已连/
  退避中的实测和真手指计时。②「新版固件还是没收图跳页」——`photo_refresh()` 原在脸/设置/详情早退之后，
  新照片被这些页挡住；现移到所有页早退之前，仍保留紧急遮罩优先，醒屏才自动跳相册。`>phototest` 不再
  手工 `goto(photo)` 掩盖问题。COM8 新固件实测 8 块 / 16,125 B 全收，UI 自己打
  `@photo auto page=photo awake=1 gen=1`，466×466 截图实看为相册测试图；真 App 推图仍未称。
  ③「还是不能连续对话」——唤醒词起头已有窗口，Avatar/触摸起头漏了同一扇门；现在两种起头都只在
  `s_turn_sent` 为真时 `window_open()`，`talk_to_phone()` 入口先清旧标记。新固件 `>winbench` 已称
  开窗、起播、空档等待、熄屏收窗；`>audtest` 96,000/96,000 B 放完、level 0.95。断链台架的 Avatar
  注入停在导航（`phone_v4=0 mic armed=0`），没走到 `talk_to_phone()`，不能据此判开窗成败。
  #76 非零 PCM 未修，答句仍可能 12 秒不起播并按设计收窗。最终 y 档应用 4,067,328 B（14:43，SHA-256
  `038dafb5980a3d2aa33a1cc8d0b57a00202e42b420054b0d9543be6689699589`）已全片刷入、五段哈希校验并硬复位；
  最终 n 档应用同为 4,067,328 B（14:40，SHA-256
  `e875207eddb2f155f83fa23bcf9c8cad85d7b8a09f2c5ab6f9eab3cc8ad5a19d`）干净构建通过。关闭档的
  `idle_capture()` 返回值只在窗口分支读取，现按 `CHAT_WINDOW` 条件编译：开启档保留 `captured` 供空档 VAD 用，
  关闭档显式 `(void)idle_capture()`，避免副作用被优化标记且不引入未使用变量。Screen-Link 改动仍走 §3 的
  `cp -r` 源头同步，不进 `muse-carpet.patch`。
  **合并前最终串行回归（11-28）**：`:core:test :app:testDebugUnitTest :app:assembleDebug --rerun-tasks --no-build-cache --no-daemon -Pkotlin.incremental=false`
  实跑 56/56 个任务并 `BUILD SUCCESSFUL`；按 XML 内部时间戳，core 50 套 / **422/422**，App 15 套 / **84/84**，
  失败、错误、跳过均 0。日志 `D:/dev/tmp/carpet-final-regression-20261128-final3.log`；core XML 08:46:27–08:46:33，
  App XML 08:47:03–08:49:18。这里补的是合并前最终全仓结果，不替换上文各历史轮次当时的数字。
  **合并后最终无缓存回归（11-28，App 1.29.16）**：同一组任务加 `--console=plain -Dorg.gradle.jvmargs=-Xmx2g`
  再跑一轮，`BUILD SUCCESSFUL in 8m 13s`、56/56 任务实际执行；core 50 套 / **427/427**
  （XML 09:24:06–09:24:32），App 15 套 / **87/87**（09:25:46–09:28:24），失败/错误/跳过均 0，
  数字钥匙 core 23/23、App 11/11。日志 `D:/dev/tmp/carpet-final-regression-20261128-12916.log`；
  最终 APK 19,247,234 B、SHA-256 `24479547b89a4cb55c7eb13335a26d737e5312b3f7ccfe2aefa4cfaab52fc207`，
  比 1.29.14 基线少 549,204 B，比合并前 1.29.15 多 10,092 B。签名、对齐、manifest 与真机限制见
  `docs/DIGITAL-KEY-EVAL-2026-11-25.md` §7。
  **会话窗口 + 相册自动跳这一轮（11-22）**：owner 拍板 `docs/DECISIONS.md` D16/D16.5 落地两件屏侧活。
  ①**收图自动跳相册页**（`carpet_page.c` `photo_refresh()`：`pv.gen` 变化 = 新收齐一张 → `nav_to(PG_PHOTO)`，
  熄屏不跳；旧入口照 11-14 规矩不动 —— owner 原话「我目前都没见过相册页面从哪里进去」）。
  ②**会话窗口**（`muse_voice.c` + Kconfig `MUSE_CARPET_CHAT_WINDOW` + `devices/sdkconfig.carpet`=y）：
  唤醒词、Avatar 或触摸起头且这一轮真发出去，才开 60 秒窗口（11-28 补齐 Avatar/触摸漏掉的那条）；
  没发出去不借上一轮的成功标记开窗。
  收口四条：发完 12 秒没起播（= 答句还是手机念的 #76 形状）→「这轮答句没从屏上念，窗口收在」；
  屏上放完后 12 秒既无下一句音频、也没听到人声 →「没听清，再说一次」；熄屏 →「屏幕熄了，窗口先收」；
  60 秒到 →「到一会儿了，想接着聊再喊你好小安」。#76 没修且答句只在手机念时仍走第一条，
  这是设计好的降级，不是故障。
  **会话窗口句间空档 + 竞态复查修复（11-25）**：旧版第一句一放完就重新开麦，`carpet_mic_begin()` 的无条件 abort
  会抹掉同一 `turn_id` 的音频账，下一句因 seq 不连续整段丢掉；台架还复现到相对底噪把数字静音误判成人声。
  现在放完只进入**被动等空档**：保留 turn/seq/wrote/total，暂停唤醒检测，继续监听 20 ms 麦克风块但不重新开麦；
  同轮下一句音频到了直接续播，监听到人声才真正开麦并中止旧答句。VAD 用 500 ms 滑窗（25 块至少 8 块响）
  且阈值不低于 -45 dBFS，避免台架噪声假触发。复查又补掉五处：① 真人唤醒/触摸先清 asleep，避免 PSRAM 栈任务
  再走会写 NVS 的输入路；② 预滚里的人声也计入口径，不再把已经复制进缓冲的话当静音；③ 播放结束与末帧到达
  在锁内复查，不在二者竞态里提前 pause；④ 首 burst 不足 6,400 B 时 1.5 秒后开口，不永久等预缓冲；
  ⑤ 录音开始时原子持住下行（只收不播），松手后续播，且所有采集退出路径都释放持音。
  COM8 02:02 已编已刷：app `0x3e1000`、4M 槽余 3%，`Wrote 4067328 bytes` / `Hash of data verified` / RTS 硬复位。
  `>audhold` 实测录音中 `played=0 live=0`、释放后 `played=2560`；`>audpre` 实测首块 640 B 在 1.8 秒后
  `played=640 live=1`。同轮两句 `64,000 B → 空 3 s → 112,000/112,000 B` 仍通过；RTS 重启后的干净三轮
  `clean1/clean2/clean3` 各 `112000/112000`，末态 `frames=132 drops=0 gaps=0 gap_ms=0`。四条收口、3 秒寿命
  加速两轮、熄屏后直接进寿命台架均通过，无 assert/panic/重启。`:core:test --rerun-tasks --no-build-cache`
  03:07 真跑 386/386、0 失败。补丁空仓 apply 45/45、逐字节 45/45，SHA-256
  `2142e8886f0520b3b32a4d53db6b6378a6cac730c93ad4eda6a29076ae79574d`。
  **仍未称到**：真人唤醒开窗、空档后真人说话抢麦、真 App/WebSocket 三轮、owner 手上那台的版本；Mate 60 热点不在，
  台架读回是 `wifi=0 linked=0`，不能拿本机自喂冒充真链路。唤醒词仍是「你好小安」，「你好小羊」定制模型未解决。
  ✅ **这一轮已编已刷（11-22 深夜补记，改写本节 24 分钟前的 ⚠️「没编没刷」段）**：本机就是台架 —— 之前以为
  「FEXIT=0 出自另一台机器」是误判，真相是本机工具链被 `C:\Espressif\tools\eim_idf.json` 的半截安装
  （`status: in_progress`）带偏，我起初又按 5.5.2 和 `D:\dev\esp\tools` 错路径找，白折腾一晚。正确环境本节 §3 早写着：
  **IDF v6.0.1 + `D:\dev\esp\idf-tools`**（venv 是 `idf6.0_py3.11_env`；export.ps1 会因找 3.12 venv 报错，
  绕法：手动置 `IDF_PATH/ESP_IDF_VERSION/IDF_TOOLS_PATH/IDF_PYTHON_ENV_PATH` + 工具 bin 进 PATH，用 venv python 直调 `tools/idf.py`）。
  已称：全量构建 **FEXIT=0**（2423 目标、0 error，日志 `D:\dev\esp\build603.log`）；COM8 **刷写 AEXIT=0**
  （app-flash，分区表未动；哈希校验过 + 硬复位）；开机串口日志 30 秒 **无 crash**，唤醒引擎就绪
  （`waken9_tts2h12_nihaoxiaoan`）、上行地基就绪、断链提示上屏照旧。
  **仍没称到**：假手机 `fake-phone.mjs` 推图称自动跳相册；真人唤醒开窗、真人空档后说话、真 App/WebSocket 三轮；
  关 `CHAT_WINDOW` 回归装机构建。会话窗口四条收口与三轮串口台架已在 11-25 补齐，见上一段。
  另记两坑（都是这晚踩的，写死在这）：PowerShell 里 `-DSDKCONFIG_DEFAULTS=$var` **必须整体加引号**，
  否则 `;` 把参数腰斩成字面量；bridge 后台任务回收会连坐杀掉它派生的整棵进程树，长构建要 `Start-Process` 脱树跑。
  重打 patch：**43 文件 / 9205+ / 105- / 16,226 行 / 886,309 字节**。
  **合作方方向屏侧两件这一轮（11-21，#34/#86）**：方向文档 `docs/DIRECTION-2026-11-19-partner-sync.md` §三.2
  点名的两件屏侧动手项（儿童产品：热点回来不能等十分钟、连不上不能沉默）。
  **#34 退避封顶**：`main/muse_glue.c` 看守循环两条阶梯的睡着封顶 `RETRY_MAX_US`/`AWAY_MAX_US`
  从 60s/600s 一律改 30s —— 11-19 实测「热点回来等 10 分钟」的真凶就是 AWAY 那条 600s；
  醒屏封顶 15s 不动（屏亮着它自己会说在重连）、**nap 路径不动**（`stay_online` 关时熄屏整个离网，
  电池约束照旧）、`wifi_mgr.c` 连上之后掉线那条 60s 阶梯也不动（不是这次的症状）。
  已刷已称：强制熄屏 150s 收 `looking again in` 串 `[30,30,30,30,30]`、`MAX_WAIT=30`，醒屏回 5s 起扫。
  **#86 断链提示上屏**：`carpet_page.c` 四格（脸/功能/场景环/氛围）各挂一行底边小字（`s_small`、琥珀 `COLOR_OFF`），
  连续断 10 秒才露（拨号/重连那几秒不闪）、linked 立刻藏；两态文案不假造：Wi-Fi 没连上⇒「手机不在身边」、
  Wi-Fi 连着但 App 没连上⇒「连不上手机 App」；不是按钮、不新开页（设置格不是 carpet 的，不摆）。
  已刷已称：冷开机 `I (13120) carpet_page: 断链提示上屏：手机不在身边`，脸/车载/选择/钟面/画廊/相册六页截图
  琥珀像素各 515 同串同渲染、逐张实看。**一个 LVGL 坑**：提示必须建在所有页之后 —— 钟面星轨/相册整格背景层
  比它晚建就盖住它（同级后建在上），第一版钟面/相册页没小字就是这个；创建顺序挪到 build 循环之后修好。
  脸格那行抬到 `-SC(52)`：Muse 的 caption 带占着 `-30`（muse_ui.c 触屏那条，它是脸格的子对象）。
  **466 回归顺带称**：#84 的相册预解码在旧屏也触发（472 图 scale=252<256），
  `相册上屏第 1 张：472x472 16125 字节 scale=252 预解码`、非零 214,365，不黑屏。
  **没称到**：「连不上手机 App」那态和 linked=1 立刻藏都要真热点（台架没有）；热点回来的恢复 timing 要 owner 手机；
  新板 COM9 仍跑 #34/#86 之前的固件，要带这两件得另编 spotpear 档另刷。
  重打 patch：**43 文件 / 9103+ / 105- / 16,124 行 / 880,965 字节**，`verify_carpet_patch.py`
  `git apply: OK (43 sections)` / **`byte-compare: 43/43 identical`**。
  **Spotpear 1.85 LCD 新板移植这一轮（11-20，#81/#83/#84）**：owner 新买的圆屏不是旧屏同款 ——
  斑梨 Spotpear ESP32-S3-1.8inch-Touch-LCD（JC3636W518，S3R8 + 16MB flash），360×360 ST77916 QSPI + CST816 触摸，
  **没有** TCA9554/PMU/电池/喇叭功放（旧屏 466×466 CO5300 AMOLED 那套板级件全不在）。之前"刷机不成功/全黑"的真因是
  型号不符：拿 185c/AMOLED 的板级配置去点 ST77916，屏当然全黑；出厂固件已整片备份并恢复过（#79/#80）。
  这版新增 `boards/board_spotpear_s3_18.c`（550 行：QSPI 引脚 SCLK9/D0-3=11-14/CS10/RST47/BL15、I2C SDA7/SCL8、
  TOUCH_INT41/RST40、PCM5100A DAC I2S1 MCLK21/BCLK18/WS16/DOUT17/XSMT48、MSM261 mic I2S0 SCK42/WS45/SD46）
  + `devices/sdkconfig.muse-spotpear-s3-18` + Kconfig 一档 + yml 里 adapter/esp_lcd_touch/st77916/cst816s 四条 rule 加 `spotpear_s3_18`。
  **UI 466→360 等比适配（#84）**：`carpet_page.c` 所有绝对像素走 `SC(v)=v*s_screen_w/466`，
  `s_screen_w` 在 build 时从 `lv_display_get_horizontal_resolution()` 读一次（这版 LVGL 把旧名
  `lv_display_get_hor_res` 改了，照旧名写编不过）；等比缩保住 466 上逐角验过的圆内接关系。
  钟面 472 底图在小屏一次性双线性重采样进 PSRAM（366 见方，仍留 3px/边烧屏余量），不每帧变换。
  **相册小屏黑屏真因+修**：TJPGD 是流式解码（重绘时按 MCU 条现解），`lv_image_set_scale` 压在它上面整帧画黑 ——
  真机判别口 `>photoscale` 称到 `256` 全帧 129,600 非零像素 / `195` 只剩 208（导航点）。修：小屏先用
  `esp_new_jpeg` 一次性解成 RGB565 整帧（PSRAM、16 字节对齐），缩放改压普通位图；466 不缩放照旧 RAW+TJPGD。
  依赖走 `idf_component.yml` 带 rule 那条（**托管组件只写 CMake PRIV_REQUIRES 拿不到头文件**，这轮实测栽了一次：
  configure 静默不把它加进 muse 的 requirements，编译报 `esp_jpeg_dec.h: No such file`）。
  修后四态全称：auto/256/195/0 四张快照 128,159 / 128,520 / 127,445 / 127,445 非零像素，测试图整圆居中实看。
  **顺带修一个台架口自撞**：`>photoscale` 原先在串口任务里直接调 `photo_show`（动 LVGL），撞
  `lv_inv_area: !disp->rendering_in_progress` 断言重启（rst=0xc）；改成和 `>page`/`>scene` 同规矩 ——
  串口只立记号、`carpet_page_tick()`（LVGL 任务）里落地。
  **钟面页栈溢出同 #77 同因**：spotpear 板级漏了 175c 那条 `#if CONFIG_LV_USE_TJPGD` 12KB 栈抬档，
  适配器默认 8KB 被 TJPGD 链溢过（rst=0xc）；补上后实测峰值 9,564 / 剩 2,724，与旧屏 9,556 同档。
  **麦克风是硬件死的（#83，已报 owner 待拍）**：`>micraw` SD 线 toggles=0、`>micen` 全零扫描，
  原理图 CHIPEN 硬接 3V3 排除使能问题 ⇒ 疑似 R8 钳位或 mic 本体坏，待 owner 拍返修/万用表/只用手机语音。
  **喇叭这块板没有功放**：PCM5100A 是 line out（3.5mm + CN4），要外接有源音箱或改手机念，待 owner 拍。
  八页 360 截图逐张实看 fit 圆内（face/picker/vehicle/kids/avatar/clock/gallery/photo），字阶 21/16/23/58。
  **没称到**：新板真 App 链路整趟（热点+推图+出声）、真人唤醒、owner 肉眼观感。
  **#82「一开启对话就卡死重启」这一轮（11-19）**：owner 报冷开机点 Avatar 进对话当场重启。
  串口复现称到（`crash82.py`：冷开机后**第一条命令**就 `>gest tap`，此前不跑任何 mic 命令）：
  `点 Avatar → 进对话` ⇒ `assert failed: spi_flash_disable_interrupts_caches_and_other_cpu cache_utils.c:126
  (esp_task_stack_is_sane_cache_disabled())`，backtrace 解到 `voice_task → carpet_mic_armed → mic_mode_load`
  第一次读 NVS。真因：voice_task 的栈在 PSRAM（腾内部 RAM 时挪的），读 NVS 要关 flash cache，
  cache 一关 PSRAM 栈不可访问 ⇒ assert。**读也不行，不只是写**。以前台架没炸是因为每次先跑
  `>mic`/`>micup`（控制台在内部栈）无意中把那一格先读掉了。修法：`carpet_mic_preload()` 在
  `muse_app_run()` 里 `muse_settings_init()` 之后（NVS 已挂载、voice_task 还没起、boot_task 内部栈）
  把 mic_mode 读掉，voice_task 之后只碰 RAM；不动 PSRAM 栈本身（挪回去会吃掉已称到的内部 RAM 收益）。
  已刷已称：冷开机第一下 `>gest tap` 两轮都进对话、各 100/100 帧真发出去（`armed=1 phone_v4=1`）、无 assert；
  NVS 存 force/auto 两档冷开机预读各读回本档（`crash82-nvs.py`）。
  **划动「完全不可用」这一轮（11-14）**：台架四方向判定引擎 + 全部互斥闸（熄屏/SOS/控件/对话）都称过是好的，
  `>touch` 也回读真触摸 indev 解析得到（`type=1 mode=1`，POINTER/TIMER）。台架不走 indev，唯一没称过的就是
  真玻璃按住期间采点这一段：手势引擎是 40ms 轮询，适配层触摸却是 IRQ 门控（`esp_lv_adapter_input_touch.c`
  只在 INT 边沿读控制器），CST9217 若只在按下/抬手报边沿，按住期间点就停在按下处、dx/dy 恒 0，每次划动退化成单击。
  修法：`carpet_page.c` 按住期间每拍 `esp_lv_adapter_touch_notify_interrupt()` 主动喂一次读（芯片若连续报 INT 则是空操作）。
  **真玻璃划动本身仍没称到**（板子在这台 PC 的 COM8 上、没有手指；owner 在远端）—— 已刷已验编译/台架/indev 解析，
  别把这条当已验收。下次板子旁有手指时划一下，看 `划动中`/`抬手 dx` 那串日志即可定到死在哪一段。
  这一轮（11-13 下午）在唤醒词那版之上又加了三件 owner 当面拍的交互：**A** 导航圆点从全底部
  一排改成四方位（上=场景环 / 下=功能 / 右=设置 / 左=氛围，脸=中心 Avatar 不单独占点，`muse_ui.c`）；
  **B** 所有「返回」一律回 Avatar/脸页，不再层级回退（`carpet_page.c` 的 `nav_back()`）；
  **P0** 点 Avatar 进对话 —— B §1 那条"唯一兜底永远有效"，LVGL 任务立记号、采集任务取走，
  和唤醒词命中走同一条 `talk_to_phone(false, true)`，闸一道都不放宽（`carpet_mic.c/.h` 的
  `talk_request/talk_take` + `muse_voice.c` 的取记号块 + `carpet_page.c` 脸格单击分支）。
  **B §3 场景环 + 换装（11-13 这一版再加）**：下拉那页从五场景宫格改成**三场景横卡**
  （车·守护 / 家·亲子 / 对话·助手，`carpet_page.c` 的 `PICKER_CELLS` 缩到 3 条 + `build_picker` 重写），
  点一张卡 = 选场景 + 回脸页。**换装**照 B §7「调色不新画」：`muse_pixel_set_scene()`
  （`avatar/muse_pixel.c` 新增 25 行 + `muse_pixel.h` 声明 4 行）只给身体绒毛 `C_BD..C_BH` 混入场景色
  （车=蓝 / 家=薄荷 / 对话=紫），脸 `C_SKIN*` 不动，按帧 `k=1-expf(-dt*7)` 混合约 0.5 s 过渡。
  三张卡标签 车/亲子/对话 都在现有字库子集里，**不用重跑子集脚本**。台架口 `>scene=1|2|3`（`muse_input.c`）。
  **B §5 默认氛围（11-13 这一版再加）**：右滑第一下去时钟还是相册，改在左滑设置「声音」页新增的
  「默认氛围用相册」开关里选（NVS `album_def`，u8，缺键=时钟）；`carpet_page.c` 右滑进氛围那一格读
  `muse_settings_album_default()` 决定落 `PG_CLOCK` 还是 `PG_PHOTO`，进了氛围再右滑仍轮换。
  台架口 `>amb [clock|photo]`（`muse_input.c`，和设置页开关同一个 NVS key）。真机称到：
  `>amb photo` → 右滑 `nav=photo`、`>amb clock` → 右滑 `nav=clock`，两张 466×466 截图实看。
  设置页那格中文走全量 Noto fallback，**不用重跑字库子集**。相册内容本身仍是占位
  （推图通道见 `docs/APP-CHANGES-2026-11-11.md` §8.3，P2）。
  **换装道具 + 场景环动效 + 一次划动一屏（11-13 这一版再加，owner 当面拍三件）**：
  **A 道具**——上一版换装只调色，owner 嫌太简单，这版给每个场景画看得见的道具（`avatar/muse_pixel.c`）：
  车·守护=avatar 坐进一辆红色小车（头露在浅蓝挡风玻璃上方、宽红车身裹住下半身 + 两只前灯 + 格栅 + 保险杠 + 底下两只轮子、两爪搭车沿，安全带斜挎胸前透过玻璃可见；原方向盘糊成肚脐眼、侧视车徽又太抽象，owner 两次回退后拍「让他坐在小红车里」）；家·亲子=左爪一只呼吸玩偶 +
  右旁一架滑滑梯；对话·分身=躯干穿正装（外套 + 白衬衫 V + 领带 + 口袋巾）。脸 `C_SKIN*` 一律不动
  （「还是它换了装扮」）。道具锚在 avatar 几何上，随 `s_costume_pop` 用 ordered-dither 浮现、再下滑入位
  （≈0.4 s）。**B 动效**——场景环那页之前没动效，这版补入场：三张卡错峰 80ms 升起、其余页整列轻轻
  settle（`carpet_page.c`，`translate_y` 不开销图层）。**C 一次划动一屏**——owner 报「划一下切了好几个
  页面」，真因是十字 tileview 对角格互跳开 `LV_ANIM_ON` 会滚穿中心脸；carpet 三处跨格跳转改 `LV_ANIM_OFF`
  瞬切不穿格（`muse_ui.c`），动效落在内容入场而非格间滚动。
  **称到了**：串口每划一次只一条「判为」+ 一个落点（下→场景环 / 上→功能 / 左→设置 / 右→氛围 / 点→不动），
  四方向无回归；`>scene=1|2|3` 三张换装截图 + picker 三卡截图实看，坐进红色小车（挡风玻璃+安全带）/ 玩偶+滑滑梯 / 正装都看得见。
  **没称到**：格间瞬切「不飞穿」与入场动效的中间帧——快照一张要 3~4 s，抓不到 300 ms 的过程，靠 `LV_ANIM_OFF`
  语义（瞬切无中间帧）+ 串口单落点证明，动效靠代码证；要肉眼确认得 owner 在真屏上划一下。
  **D 外页划动回中心（11-14 owner 拍：「AVATAR 应该是最中间一页…无论在最左边、右边、上面、下面划都会直接跳过中间的 avatar 页到另一个方向的页面」）**：
  真因是 `gesture_settle` 的方向→落点是**绝对映射**（左滑永远去设置格、右滑永远去氛围格…），不看当前在哪一格，
  于是从卫星格朝里划会跳到对侧卫星格、飞过中心脸。改成**中心枢纽（hub-and-spoke）**：只有中心脸那一格按四方向发散
  （左→设置 / 右→氛围 / 下拉→场景环 / 上→功能层），**任何外格划动一律先回中心 Avatar**（横滑竖滑都回），
  唯一例外是氛围格右滑仍轮换 clock→gallery→photo（留在氛围、不跳中心）。判定引擎（阈值 60px、抬手判横/竖/点/长按）
  一字未动，只改落点表。台架加 `>gestfrom`（`s_bench_nav=false`，从当前露着那格起判、不先回脸），
  好把「外格→中心」这段单独称出来（旧 `>gest` 每次手势前硬回脸，只能称从脸出发那段）。
  字库从 154,528 涨到 261,748 字节是这轮之前补词表时重跑的，不是这轮加的。
  比上一版（30 个文件 / 5291+ / 8,427 行）多的 528 行是**语音唤醒词那一整块**（owner 拍的路线，
  `HANDOFF.md` §18.3、§18.4）：新增 `carpet/carpet_wake.c/.h`、`idf_component.yml` 里那条
  带 rule 的 `espressif/esp-sr`、`partitions_muse.csv` 尾部追加的 `model` 分区，
  外加 `app.c` 关 BLE 腾内部 RAM、设置页「声音」里那一格、`muse_voice.c` 的免按键一轮。
  **这一版起分区表变了 ⇒ 装机必须全片刷一次**（见 §3 第 4 步）。
  上一版那 17 行（`on_ack()` 无条件回读「整份契约 v + protocols」）仍在里面，没被这轮覆盖掉。
  ```
  （下面每一行的两个数是实读的「新增行数 + / 删除行数 -」，只写一个数的是整份新文件；
  上一版这张表用的是 diffstat 那一列合成数，和 5291/86 对不上，从这一轮起改成分开写）
  esp32/components/muse/CMakeLists.txt       |  39 + /   1 -   (11-20 新板：board_spotpear_s3_18.c 进板级分叉；**esp_new_jpeg 不进这里** —— 托管组件只写 PRIV_REQUIRES 拿不到头文件，依赖走 yml 那条 rule，见下；11-18 相册：carpet_photo.c 进 srcs + embed 里 `carpet/carpet_photo_test.jpg` 那行（`>phototest` 台架测试图，存底副本在 `firmware/screen/muse/bg/`）；11-12 唤醒词：carpet_wake.c 进 srcs + **按 Kconfig 分叉**的 `espressif__esp-sr` 进 PRIV_REQUIRES（它是带 rule 的托管组件，无条件写会让别的板子 configure 阶段就找不到组件）；原有：+carpet_audio.c 那行 + embed 那行 + 11-08 中文化：carpet_lang_zh.c 那行 + 11-09 断电验尸：carpet_diag.c 那行 + 11-11 对着屏说话：carpet_mic.c 那行 + 11-16 星轨底图：embed 里 `carpet/carpet_clock_bg.rgb565` 那行)
  esp32/components/muse/Kconfig              |  49 + /   1 -   (11-22：+`MUSE_CARPET_CHAT_WINDOW` 那一档（会话窗口开关，`depends on MUSE_CARPET_CARDS`、default n —— 关掉就是今天的装机构建）；11-20：+MUSE_BOARD_SPOTPEAR_S3_18 那一档；+MUSE_UI_LANG_ZH 那一档，`depends on MUSE_CARPET_CARDS`)
  esp32/components/muse/boards/board_spotpear_s3_18.c | 550 +   (新，11-20 #83：斑梨 JC3636W518 板级 —— ST77916 QSPI 360×360 + CST816、PCM5100A line-out DAC、MSM261 mic；无 PMU/电池/功放那些件一律不装；`display_start()` 里带 #77 同档的 `#if CONFIG_LV_USE_TJPGD` 12KB 栈抬档（漏了它钟面页 rst=0xc，实测峰值 9,564/剩 2,724）)
  esp32/components/muse/boards/board_waveshare_s3_175c.c |   6 +   (11-18 相册新入列：`display_start()` 里 `#if CONFIG_LV_USE_TJPGD` 时 `adapter_cfg.task_stack_size = 12*1024` —— TJPGD 解码+绘制链把适配器默认 8KB 栈边际溢过（实测峰值 9,556 B > 8,192，`***ERROR*** A stack overflow in task lvgl` ⇒ rst=0xc 重启，addr2line 落在 `lv_draw_sw_blend_color_to_rgb565_swapped`）。抬到 12KB 后水位稳定「最少剩 2,732 字节」，跨多轮轮播+截图不变。只在 TJPGD 开着时生效，上游/别的板子行为不动。这个文件同时编给 175 和 175C 两块板)
  esp32/components/muse/idf_component.yml    |  21 + /   4 -   (11-20：+`espressif/esp_new_jpeg` `1.*` 带同一条 carpet rule（小屏相册预解码；**托管组件的依赖必须写在这里**，只写 CMake PRIV_REQUIRES 会被 configure 静默丢掉、编译报头文件找不到）；adapter/esp_lcd_touch/st77916/cst816s 四条 rule 的板名清单加 `spotpear_s3_18`；11-12 唤醒词新入列：`espressif/esp-sr` 钉死 `==2.4.7`，带 rule `if: "$CONFIG{MUSE_CARPET_CARDS} == True"`。**右边必须是 `True` 不是 `"y"`** —— MUSE_CARPET_CARDS 是真 bool，组件管理器的 `IfClause` 对 bool 只走 `eval_bool`（只认 True/False），写 `"y"` 当场 `Invalid boolean ""y"" in "if" clause` 构建失败；隔壁 mdns 那条能写 `"y"` 是因为 MUSE_VIDEO_MDNS 是 string。别的板子上这个符号不存在 ⇒ `MissingKconfigError` 被 manifest/models.py 吃掉 = 跳过这条依赖，不是报错，所以不影响任何非 carpet 构建)
  esp32/components/muse/carpet/carpet_font.ttf | Bin 0 -> 291120   (新，字库；页面上 28/22 两档的词表。11-18 相册页补字重跑子集 267,276→283,244，fork 与仓库两处同拷；12-05 UX 文案整改重出子集 283,244→291,120 —— 1168 码位，`tools/muse_font_subset.py`，缺字 ⇒−✓・ 四字为历史遗留不在业务串)
  esp32/components/muse/carpet/carpet_clock_bg.rgb565 | Bin 0 -> 445568   (新，11-16 星轨钟面整屏底图：472×472 RGB565 裸像素，比 466 每边大 3px 是给烧屏 ±3px 位移留的黑边；由本仓库 `tools/muse/` 那套路从 demo 底图烤出，存底副本在 `firmware/screen/muse/bg/`，构建前拷进 carpet/，缺文件 configure 当场失败)
  esp32/components/muse/carpet/carpet_photo_test.jpg | Bin 0 -> 16125   (新，11-18 相册台架测试图：472×472 q85 JFIF，和 App PhotoPush 压缩输出同形状；`>phototest` 把它切 2048B 块走**线上同一条** photo_chunk 路喂进去；存底副本 `firmware/screen/muse/bg/photo_test.jpg`，构建前拷进 carpet/)
  esp32/components/muse/carpet/carpet_lang_zh.c | 320 +   (新，「英文串→中文」那张表 **169 条**（12-05 check_zh_table.py 实读）+ `>zh` 的命中计数；11-12 唤醒词 +1 条 `Wake word`→`语音唤醒词`；11-08 补进 w.detail / h.detail 那两句整句，折叠那轮再加 `Muse 云`/那句说明/`已折叠`/`已展开`/`电池诊断` 五条，11-09 加 `熄屏后保持联网` + 那句说明两条；12-05 UX 口径对齐：手机设置→让手机能搜到、接入点→手机地址（和 Wi-Fi 热点的「接入点」撞词）、固件自带的→出厂自带的)
  esp32/components/muse/carpet/carpet_lang_zh.h |  58 +   (新)
  esp32/components/muse/carpet/carpet_audio.c | 706 +   (新，v3 音频环：base64→PSRAM 线性缓冲→实时放音，缺块丢整段；缓冲 2 MB。383 → 493 是这两轮涨的：11-11 下午播放任务从 `xTaskCreate` 换成 `xTaskCreateWithCaps` + MallocCaps 栈（内部 RAM 拿不到 16 KB 连续块，那条任务**从来没起来过**，这就是"圆屏不出声"的真因），prebuffer 从永久闸门改成只在开口前生效；11-11 晚上再加 `carpet_audio_live()`，给上行那句"对着屏说话先掐掉在播的答句"用。**493 → 599 是 11-17「停嘴留账」这一版**：§4 长答按句分段念之后，`放完` 和 `断了 1.5 秒` 两处从 `reset_locked()` 改成 `pause_locked()`（只 `s_live=false`，turn/expect_seq/wrote/total 原样留着）—— 原来第一句放完把整轮记忆抹掉，第二句的 seq 撞上归零的账被"seq 不连续"整段丢，现场听感就是 owner 2026-11-16 第 4 条「长对话第一句只会念一半」的屏侧一半；新一轮由 feed() 的 turn_id 不匹配去 reset，上行按键那条改成像 owner 当面要的那样**无条件 abort**（见 carpet_mic.c）。新增台架口 `carpet_audio_bench_gap(const char *turn)`：同 turn_id 两句、中间真空 3 秒（越过判死线）、total 换整轮累计，称的就是这个空档接不接得住；11-25 增加可选 `>audgap [turn_id]` 以连测独立轮次；`>audtest` 的喂帧体抽成 `bench_send()` 两条共用；竞态复查再加原子持音 `carpet_audio_begin_uplink/end_uplink`、结束/喂帧锁内复查、1.5 秒预缓冲开口和 `>audhold`/`>audpre` 台架口)
  esp32/components/muse/carpet/carpet_audio.h |  76 +   (新；11-17：+`carpet_audio_bench_gap()` 声明)
  esp32/components/muse/carpet/carpet_diag.c | 226 +   (新，11-09 深夜「断电验尸」：NVS 命名空间 `cdiag` 一圈 24 条，每条带同一组 PMU 原始寄存器 + VBAT；`>diag` 翻、`>diag clear` 抹。开机那两条**先存 RAM**，等 NVS 写得动了再补 —— 第一版没绕这一道，刷完实测 `>diag seq=0`，两条开机记录当场静默丢失，根因就是 §2 下面那条"`carpet_link_start()` 早于 `muse_settings_init()`"。)
  esp32/components/muse/carpet/carpet_diag.h |  41 +   (新，那五个入口：latched / boot / event / tick / dump)
  esp32/components/muse/carpet/carpet_link.c | 1788 +   (新，11-28：+`carpet_link_retry/retry_count` 两个转发与 `>carpet retries=` 回读；11-19 #82：两处注释更正 —— 「开关第一次读发生在按下那一刻」作废（改开机预读，见 §2）、引用 muse_voice.c 的行号与旧措辞同步改；11-18 相册：`on_command` 多认 `photo_chunk`（args album_id/seq/total/fmt/b64，转手 `carpet_photo_feed()`；seq 断档整张丢、seq==0 重开一张），断线 abort 拼装、`>carpet` 尾部多印 `@photo 收齐=… 帧=… drops=…` 和环账/栈水位两行；11-12 唤醒词：`carpet_link_start()` 尾部 +`carpet_wake_init()` —— create() 要一块 12 KB **连续内部** RAM，开机这几十秒是内部 RAM 最整的时候，等 Wi-Fi/TLS/LVGL 铺开再要就是"总量够、连续不够"；要不到只打日志，按键那条路照常好使。原有：v3 链路 + 上行命令队列 + page_report + 首屏那条带念稿 + `>audio` 探针 + on_command/几何申报 + 口型翻页跟播放位置 + maint 担心的脸三道让路 + `>maint` 造帧口 + 11-08：接入点地址运行期可设那一层 `url_read/url_effective/link_open/carpet_link_set_url/carpet_link_url_dump` + 11-09：`carpet_link_dial_fails`/`carpet_link_last_error` 两个转发、`@url`/`@carpet` 多印 `fails=` `err=` + 11-09 深夜：`carpet_link_start()` 顶上叫一次 `carpet_diag_boot()` + 11-10 深夜：`gate_task` 那道门不再一次性 —— `GATE_RETRY_S[] = {5,15,30,60}` 重拨阶梯，外加两条任务用完各自的栈高水位回读，`url_restart()` 那格从 4096 字降到 2048 字，OOM 那行多印「内部 RAM 多少空闲/最大连续」 + 11-11 晚：契约 v4 那三处接线 —— `on_ack()` 读 `protocols` 里有 ≥4 就 `carpet_mic_phone_declared(true)`、`on_connected()` 把它清掉（每一连重新判一次，不给跨会话缓存）、`on_disconnected()` 叫 `carpet_mic_link_lost()` 掐掉在录的那一段，`carpet_link_start()` 尾部补 `carpet_mic_init()`，`>carpet` 那一行尾部多印 `mic=<模式> armed=<0|1>` + 11-11 夜：`on_ack(ack, v)` 多收一个 envelope 的 `v`，许可改成 **`v >= 4` 且 `protocols ∋ 4` 两个都点头**；只报 4 而 `v` 还是 3（= 今天装机那版：申报发早了、`CommandType` 里没 mic_chunk，收到就关线）当场留一行 W 说明为什么不开上行 + 11-12：那一行改成**无条件打** —— `ack：整份契约 v=<n>、protocols=[…] ⇒ 上行开/不开`，开/不开都留证据；旧版只在"两个数都点头"时才有动静，另两种失败情形一行不打，现场只看到屏上那句「对着屏说话还没开」 + **11-16 B §1 守护灯点**：`s_cb.on_event = on_event` 接上（去重/ack/过期组件已做完，这里只记未读）；`on_event()` 把 kind+payload 拼成一句中文（对齐 App 日志口径「已越界{name}，距边界{dist}米」那一路），**只有守护类点灯**（sos_* / fence_* / sentinel_motion / downlink_msg），信息帧（link_switched / sat_visible / track_reset）只留日志不假造；未读四格 `s_evt_text/id/unread/talk` 全在 .bss（约 140 B，不动内部 RAM 连续块账）；`carpet_link_event_broadcast()` 挡住"正念半句"那种挤占（挡住就不清未读，灯留着再点）；念完自动进对话落在 `face_tick` 的 hold 到期处（`s_evt_talk` → `carpet_mic_talk_request()`，闸一道不放宽）；`>event` 三个台架口；12-05 UX 口径对齐：tx_ok「已送达」→「星上已应答」（契约红线，App 镜像同词）、clock「钟面」→「时钟卡」、zh 表补 muse_cloud 档)
  esp32/components/muse/carpet/carpet_link.h | 229 +   (新；11-28：+`carpet_link_retry/retry_count` 两个原型；11-16 B §1 守护灯点：+`carpet_link_event_pending/broadcast/clear/dump` 四个口 + `carpet_link_bench_event()` 台架口)
  esp32/components/muse/carpet/carpet_mic.c | 542 +   (新，11-19 #82：+`carpet_mic_preload()` —— 开机在内部栈上把 mic_mode 读掉，PSRAM 栈的 voice_task 不再懒读 NVS（对话崩溃根因，见 §2）；11-11 晚「对着屏说话」：屏主动上行那一整块 —— 按下 BOOT 起一段、松开整段发、`command{cmd:"mic_chunk", args:{turn_id,seq,total,rate,b64}}`。三道闸：NVS `carpet/mic_mode`（出厂 `off`）∧ 这一次连接里 App 申报过 `protocols ∋ 4` ∧ 没跳过闸；外加一具断路器（发过上行后 5 秒内被手机以 reason<1000 或≥4000 断开就 `s_dead`，本次开机不再试）。16k/单声道/s16le，2560 B 一块 = 80 ms，8 秒封顶 = 256,000 B = 100 块，`turn_id` = `m-<6 位开机随机>-<段号>`。采集只在 `voice_task` 里取它已经拿到的那 20 ms 块（`muse_audio_read` 不加锁，第二个读者会等满 1 秒令牌），发送走自己那条 8 KB PSRAM 栈任务 + 两块 256 KB PSRAM 段缓冲。`>micup`/`>mic [off|auto|force]`/`>mic`/`>mictest [秒]` 四个开发口。**516 → 518 是 11-17**：起轮那句从 `if (carpet_audio_live()) carpet_audio_abort(…)` 改成**无条件 abort** —— 句间空档里账是"停嘴留账"、live 恰好是假，光凭 live 放行，第二句会在新一轮录音播到一半时从喇叭冒出来，屏把自己的答句录了回去。**11-25 复查作废这条无条件 abort**：`carpet_mic_begin(interrupt)` 与音频账原子交接，默认等答句起播结束，显式按键才可打断；采集的每条退出路径都释放持音；12-05 UX：+`carpet_mic_block_reason()` —— 闸没过时说清是哪一道没过（收音出过故障 / 还没开 / 这台手机收不了），不再一律「对着屏说话还没开」)
  esp32/components/muse/carpet/carpet_mic.h | 127 +   (新，那十个入口（含 11-13 下午 P0 的 `talk_request/talk_take`）+ `carpet_mic_mode_t` 三档；11-19 #82：+`carpet_mic_preload()` 声明，armed 注释改写「开机预读、这里只碰 RAM」；12-05：+`carpet_mic_block_reason()` 声明)
  esp32/components/muse/carpet/carpet_nav.c | 281 +   (新，导航页模块：路线点/转向/ETA/车速的数据结构与解析，11-30 入列、12-03 自动跳页收口；12-03 全表重读漏建行，12-05 补上)
  esp32/components/muse/carpet/carpet_nav.h |  48 +   (新，carpet_nav.c 那份头：`CARPET_NAV_MAX_POINTS 512`、路线点 {east,north,seg_type}、view 含 maneuver/seg_m/route_m/eta_min/next_man/next_m/speed_kmh；同上 12-05 补行)
  esp32/components/muse/carpet/carpet_page.c | 2584 +   (新，11-28：`photo_refresh()` 移到所有页早退之前，紧急遮罩仍优先；**11-22 收图自动跳相册加 5 行**：`photo_refresh()` 的 `pv.gen` 变化支路 `if (!muse_state_asleep()) nav_to(PG_PHOTO)`（D16.3.1 owner 拍板；旧入口原样不拆——owner「我目前都没见过相册页面从哪里进去」）+ `muse_state.h` include 一行；**11-21 #86 再加 44 行**：断链提示四格各一行底边小字（`s_link_hint[4]` + `s_link_down_us` + `s_link_hint_shown`），`carpet_page_tick()` 里读 `carpet_link_view()`（锁安全、只 UI tick 碰）判两态文案、连续断 10s 才露、linked 立刻藏、状态不变不重写文案；创建块放在**所有页 build 完之后**（钟面星轨/相册整格背景层同级后建在上，先建提示会被盖住 —— 第一版钟面/相册没小字实测就是这个），脸格 `-SC(52)` 避 Muse caption 带、其余 `-SC(30)` 在导航点 `-12` 之上；**11-20 Spotpear 新板这一版再加 120 行**：所有绝对像素走 `SC(v)=v*s_screen_w/466`（`s_screen_w` 在 `carpet_page_build()` 里用 `lv_display_get_horizontal_resolution()` 读一次 —— 这份 LVGL 9.5 把 `lv_display_get_hor_res` 改名了，照旧名写编译不过），字体四档 360 上落 21/16/23/58px；钟面底图开机一次性双线性重采样 472→屏宽+6 进 PSRAM（留 3px 烧屏位移余量），466 板照旧直用 rodata；**相册小屏预解码** —— TJPGD 是流式 get_area 解码器，在它上面压运行时 `lv_image_set_scale` 整帧画黑（板上实测 scale=256 → 129,600 非零像素、195 → 只剩 208），小屏（scale<256）改走 `esp_new_jpeg` 一次解成 RGB565_LE 整帧（16 字节对齐 PSRAM，换张释放）再缩，466 路径 RAW+TJPGD 不动；修完四态截图非零像素 128,159/128,520/127,445/127,445，`相册上屏…scale=195 预解码` 实读；`>photoscale` 台架口改成**串口只立记号、`carpet_page_tick()` 里动 LVGL**（第一版在串口任务直接调 photo_show，撞 `lv_inv_area !rendering_in_progress` 断言 rst:0xc，当场修）；11-18 相册再加 116 行：`build_photo/photo_show/photo_refresh` —— 整屏 stage 上挂 `lv_image`（透明、不可点，手势照常穿透判），dsc 运行期拼 VARIABLE/RAW，`PHOTO_TEMPO_MS 8000` 轮播 tick 在 `carpet_page_tick()` 里、熄屏不走；显示中的槽钉住（LVGL 重绘要重解码，读了一遍 lv_image/lv_image_decoder/lv_tjpgd 确认 VARIABLE 源没有同指针早退、缓存只认 FILE，一份静态 dsc 复用安全）；第 1 层宫格 + 五个场景页 + 明细页 + 12px 琥珀点；11-13 B §3：下拉改三场景横卡 `PICKER_CELLS` 缩到 3 条 + `build_picker` 重写 + `on_scene_clicked` 选场景换装回脸 + `nav_back()` 一律回脸 + 脸格单击进对话 + 11-13 B §5 右滑进氛围读 `muse_settings_album_default()`；**11-13 场景环动效这一版再加 59 行**：`col_slide_cb/animate_column_in/animate_picker_cards/entrance_anim` + `s_shown_col`，picker 三卡错峰 80ms 升起 260ms、其余页整列 settle 220ms，`translate_y` 带孩子移不开销图层、`lv_anim_delete` 防堆叠、露出的列变了才播，进脸/设置清记号下次重播；`sync_tile`/`detail_open` 各挂一次；**11-14 外页划动回中心这一版再加 28 行**：`gesture_settle` 的 `G_SWIPE_X/G_SWIPE_Y` 从绝对方向→落点改成中心枢纽 —— `s_tile!=0`（任何外格）横滑/竖滑一律 `nav_to(PG_FACE)` 回中心，只有脸格（`s_tile==0`）按四方向发散；唯一例外氛围格右滑仍轮换 clock→gallery→photo；判定引擎未动。台架 `bench_gesture(dx,dy,hold,reset_face)` 抽出公共体，`carpet_page_gesture_bench` 传 true（每次前回脸）、新增 `carpet_page_gesture_bench_from` 传 false（从当前格起判）；**11-16 星轨守护钟面这一版再加 140 行**：`build_clock_orbit()` 在时钟列底下铺整页装饰层 —— 28 颗固定种子星点 + 实心暗盘夜地球 + 三层轨道环（`lv_arc` 满环、去 knob）+ 四方位刻度 + 16px 卫星点 `lv_anim` 60s 无限绕轨（`orbit_sat_anim` 算 sin/cos 走 `lv_obj_set_pos`，不用 align 免得和布局打架）；`apply()` 里装饰层跟时钟列同显隐，别的页不漏；**11-16 星轨底图这一版（owner「你现在做的这个钟面和之前你给我看的demo效果不一样…能搬开源就搬开源」）把程序化装饰层换成整屏 RGB565 底图**：`build_clock_orbit()` 重写为 stage（`LV_PCT(100)`）+ `lv_image`（运行期拼 `lv_image_dsc_t`，cf=RGB565、stride=944，数据就是 rodata 里那份 `_binary_carpet_clock_bg_rgb565_start`）+ 卫星点沿**画出来的椭圆** rx193/ry178 绕轨（两张不复位快照落点回代 (189/193)²+(38/178)²≈1.0 证贴环）；星点/夜地球/三环/刻度那些程序化件全删，数字和日期还是 SNTP 真值、离线还是诚实「--:-- / 时间同步中 / 等首帧」；同版**钟面页返回药丸撤掉**（owner「很突兀，滑屏也能找到其他功能」，别的内页留着）。机制搬的是 Round-Clock 的 `main/assets/default.rgb565`（整屏壁纸图 + 叠加数字），图是我们自己的 demo 底图，不是它的素材；**11-16 B §1 守护灯点再加 23 行**：`carpet_page_build()` 多收第四参 `face_tile`（脸那格本组件照旧不画一个控件，只挂灯），`s_guard_dot = make_dot(face_tile)` + `lv_obj_align(TOP_MID, 0, 84)` 落在 Avatar 头顶正上方（实拍头部顶端 ≈106，y=84 是截图校正前的估值，实测落点好）；`carpet_page_tick()` 在 `s_tile` 判断之前按 `carpet_link_event_pending()` 刷显隐；脸格 tap 分支改成 `carpet_link_event_broadcast()` 先试播报，没事件（或被半句挡住）才走原来的直接进对话；12-05 UX 整改：可点元素补「按下→处理中→结果」三段反馈（note_begin/note_text）+ `carpet_page_bench_click()` 台架口（`>click`，tick 里走和真手指同一条 do_btn/do_poke/detail_open）+ 文案对齐 App（过境→卫星、「平台回执/卫星回执」→「平台已回执/卫星已收到」、「掉线重连」→「掉线，重连中」）；**12-05 P0 四问题①手势整改**：中心枢纽路由撤 —— `G_SWIPE_X/G_SWIPE_Y` 外页分支改不动作（唯一例外氛围格右滑仍 时钟↔相册 轮换）、外页点空 `G_TAP` 回脸兜底删、`G_HOLD` 长按（≥800ms 且位移 <HOLD_MAX_MOVE_PX=SC(24)）成唯一显式主页手势（`s_tile != 0` 才回中心，脸格长按不动、位移大了按慢拖防误触处理）+ 按下日志加「在控件=%d」三判一字段 + 头注块语义表按新语义重写；**12-06 SOS 冻结闸豁免占位「—」**：`gesture_settle` 冻结闸（原 `st.sos[0] && != "正常"`）把 `carpet_link.c` kv_lookup 的「这一帧没带 sos/级别不认识」默认值 `"—"` 也当进行中 —— `on_state` 整帧替换 s_state，App 导航这类局部帧一过 sos 就成 `"—"`，长按回主页随即失效（12-06 台架 `>navtest` 后 `>gestfrom hold` 被 `SOS 进行中（—）` 误挡实称抓到）；冻结闸与状态页 `field_color`（F_SOS 误上强调色，同源）都豁免 `"—"`，`>emo neutral` 局部帧→长按回 face、`>sos pending`→仍冻结、`>sos normal`→解冻 三条回归实测全过；**12-06 第二轮手势（下滑=回主页）**：用户实测「想回 avatar 滑不回去」——12-05 关死外页滑动后只剩长按、不可发现（且长按落条目卡/按钮上「在控件=1」让位：机制台架全绿、可发现性为零）；`G_SWIPE_Y` 外页分支重开：下滑（dy>0 且 ≥SWIPE_MIN_PX=SC(60)）→ `nav_to(PG_FACE)` 回中心 Avatar，功能层/场景环/氛围通用，设置格（s_tile==1）豁免 —— 它的列表 `LV_DIR_VER` 竖向滚动（muse_settings_ui.c:375），下滑留给滚动、回主页仍走长按；长按保留为冗余路径（设置格唯一手势出口），日志改「长按 → 回中心 Avatar（主页手势，与下滑并行）」；氛围右滑轮换（G_SWIPE_X 那支）不动；头注语义表同步改写，逐页矩阵见 `swipe_home_regress.py` 台架实测；**12-07 页面栈手势（R2 §D 八拍板）再加 214 行**：G_SWIPE_X 改栈主轴（脸格左滑→时钟、右滑→设置格——原「左滑进设置」迁右滑，连带迁移已报备；时钟左滑→gallery、photo/gallery 左滑回时钟）+ 外页右滑=出栈回主页；G_SWIPE_Y 外页下滑、G_HOLD 长按全废止（返回只认右滑/返回条）；on_back_clicked 改页面栈退回（L3 明细先关明细、photo/gallery→PG_CLOCK、nav→PG_VEHICLE、其余→PG_FACE）；分组定稿 VEHICLE_ROWS/KIDS_ROWS（卫星/安全撤出亲子、「安全守护」行名落「呼救」）；场景环 2×2 四卡加「默认」+其他组两 pill（自动/周边生活）；脸格 s_scene_ring 色环 + s_scene_badge 徽标（210↔255 慢呼吸防烧屏、tick 刷 SOS 显隐）；photo_step 上下滑换图并重置 s_photo_last_ms（防 8s 轮播抢走）；bench_gesture_at(x0,y0) 带起点台架体；详见 carpet-sat-demo/docs/SCREEN-GESTURE-STACK-2026-12-07.md）
  esp32/components/muse/carpet/carpet_page.h |  86 +   (新；11-20 +`carpet_page_bench_photo_scale()` 声明（`>photoscale` 台架口，0=自动/256=不缩，tick 里落地）；11-13 B §3 +`carpet_page_scene_bench()` 台架口；11-14 +`carpet_page_gesture_bench_from()` 声明 —— 和 `carpet_page_gesture_bench()` 同一条判定路但不先回脸，从当前露着那格起判，为称「外格划动回中心」；11-16 B §1 `carpet_page_build()` 签名加第四参 `face_tile`；12-05：+`carpet_page_bench_click()` 声明；12-07：+`carpet_page_gesture_bench_at()` 声明 —— `>gestfrom <dir> [x y]` 带起点版那扇门)
  esp32/components/muse/carpet/carpet_photo.c | 367 +   (新，11-28：`carpet_photo_bench()` 删掉手工 `carpet_page_goto(\"photo\")`，喂完只等真实 UI tick 自动跳；11-18 B §5 相册接收侧：`carpet_photo_on_chunk()` 拼张（b64→2048B 块、seq 0 起连续，断档整张丢并留行、seq==0 重开、单张 ≤1MB 封顶）→ 3 槽 PSRAM 环（每槽整张 JPEG，满了淘汰最旧但**跳过钉住的那槽** —— 显示中的图 LVGL 重绘要重解码，不能被人抽走）；`carpet_photo_acquire(index)` 按代际排序取图并钉住；`carpet_photo_abort()` 只清拼装、环里的成品留着（断线不清相册）；`carpet_photo_bench()` = `>phototest`，把 embed 的测试 JPEG 现编 b64→cJSON args→**走线上同一个 `on_chunk`**，不是旁路；`carpet_photo_dump()` 印收齐/帧/drops/环账/钉 + `uxTaskGetStackHighWaterMark("lvgl")` 栈水位（12K 档峰值换算一起打）)
  esp32/components/muse/carpet/carpet_photo.h |  64 +   (新，11-18：on_chunk / abort / view / acquire / jpeg_size / dump / bench 七个入口 + 契约注释)
  esp32/components/muse/carpet/carpet_wake.c | 229 +   (新，11-12 语音唤醒词：只用 esp-sr 的 **WakeNet**，不上 AFE/AEC/MultiNet。`esp_srmodel_init("model")` → filter(ESP_WN_PREFIX) → `create(name, DET_MODE_90)`；喂的是 `idle_capture()` 那**唯一**的 20 ms/320 样本块，内部用累加器重切成引擎要的 512 样本/32 ms（**绝不新开第二个麦克风读者**，§16 那条坑）。`init()` 校验 chunk∈(0,1024]、单声道、16000 Hz，不对就 destroy 退出 —— 块长错了引擎会**静默永不命中**。三道不检测：设置关 / `carpet_audio_live()` 在念 / 一轮还没完（`s_inhibit`），命中后 62 块≈2 s 不应期。`>wake` 回读三行 `@wake`：ready/词/blocks/hits/dropped + detect 平均与最坏耗时 + 内部与 PSRAM 余量。**一个只有实读模型才发现的坑**：`esp_srmodel_get_wake_words()` 返回的是 `_MODEL_INFO_` 第 3 个下划线段原文，四个候选里只有「你好小安」那份写的是拼音 `nihaoxiaoan` ⇒ 屏上会教人念拼音，已加一行 strcmp 译回中文)
  esp32/components/muse/carpet/carpet_wake.h |  67 +   (新，那七个入口：init / ready / feed / take / inhibit / word / dump)
  esp32/components/muse/muse_chat.c          |  17 + /   3 -   (12-05 UX：`muse_hatch_test()` 早退分支把原因报进状态行 —— 没设置→「Nothing set up: pair or fill a token first」、离线→「Screen has no Wi-Fi yet」；`muse_hatch_status()` 兜底句让位刚按出的原因句 —— 以前静默 return，按钮变色没有回声)
  esp32/components/muse/muse_app.c            |  11 +   (11-19 #82：`muse_settings_init()` 之后调 `carpet_mic_preload()`（含条件 include）—— NVS 刚挂载、voice_task 还没起，内部栈上读掉那一格；11-09 新入列：设置监听里 `MUSE_SETTING_STAY_ONLINE` 那一格 → `muse_wifi_apply()`，让已经在 nap 的那次当场结束)
  esp32/components/muse/muse_input.c         | 650 + /   7 -   (11-28：实体键轮询后统一 `press_reconnect()`，同时踢 Wi-Fi keeper 与 Screen-Link；+`>retry` 回读 `kicked/retries/linked/wifi`；11-20 新板：+`>photoscale <n>` 台架口（`carpet_page_bench_photo_scale()`，只立记号）+`>micraw`/`>micen` 两条麦克风硬件探针（新板 mic 判死用的就是它们：SD 线 toggles=0、使能后样本全零，CHIPEN 原理图硬接 3V3 ⇒ 硬件级，不是固件）；11-18 相册：+`>phototest` 台架口（`carpet_photo_bench()` 走线上收图路，11-28 起不手工翻页、等 UI 自动跳）+`carpet_photo.h` 的 include；11-17 句间空档：+`>audgap [turn_id]` 台架口（`carpet_audio_bench_gap(turn)`，占串口约 3.5 秒，判据回读走 `>carpet` 那行 `@audio turn=… drops=…`——注意 `>audio` 是 1 kHz 放音探针不是回读）；11-25：+`>winbench [open|sleep|timeout|wake]` 会话窗口台架口、`>audhold`/`>audpre` 竞态台架口+`carpet_audio.h` 的 include；11-16 B §1：+`>event [<kind>|clear]` 守护灯点台架口（注入走 `carpet_link_bench_event()`、回读 `carpet_link_event_dump()`、清空 `carpet_link_event_clear()`）；11-14 外页划动回中心：+`>gestfrom [left|right|up|down|tap]` 台架口，照 `>gest` 那条但调 `carpet_page_gesture_bench_from()`（不先回脸、从当前格起判），printf 多印 `reset=%d`；11-13 B §5：+`>amb [clock|photo]` 读/改默认氛围（和设置页同一个 NVS key）；11-13 B §3：+`>scene=1|2|3` 造场景换装；11-12 唤醒词：+`>wake` 读 / `>wake on|off` 改（和设置页那一格同一个 NVS key），回读走 `carpet_wake_dump()`；原有：>carpet / >page 回读 + bench 命令 ui=carpet + `>say` 造答句 + `>audio` 放音 + `>audtest` 造音频 + `>maint` 造养护帧 + 11-08：`>url` 读/改/清、`>wifi clear`、`>zh` 回读 + 11-09：nap 闸门认 `muse_settings_stay_online()`、`>stay` 回读口、`naps=`/`drops=` 两个 RAM 计数 + 11-09 深夜：`CARPET_DIAG`/`CARPET_DIAG_TICK` 两个宏（carpet 外=空话）接在 `power_off()` 顶、`set_asleep()`、`update_power()` 三档、`update_wifi_nap()`、POWER 键 press/long/release、输入循环里的 USB 通断和 30 秒兜底，加 `>diag`/`>diag clear` + 11-10：`muse_input_wake(why)` —— POWER 键那条 `set_asleep(false, …)` 的公开口 + 11-11 晚：`>micup`/`>mic`/`>mictest` 三条 + `>wifi set <ssid十六进制> <pass十六进制|->`（中文 SSID 带空格没法裸着往串口塞，走和屏上键盘同一个 `muse_settings_set_wifi()`；口令只报字节数不回显）+ 前面那两条 `hexval()`/`hex_bytes()`；12-05 UX：+`>click prev|next|auto|poke|detail`（给卡片条那三颗与「戳一下」立记号）、`>dot <1-4>`（页面圆点）、`>ui.hatchtest`（设置页测试连接）三条台架钩子 —— 都只立记号、下一 tick 落地；12-05 P0：+`>gest hold` / `>gestfrom hold` 两档（长按注进手势台架口，carpet_page_gesture_bench(_from)(0,0,900)，从当前格判的那条不先回脸)；12-07：`>gestfrom` 可选 `"x y"` 起点参数（bench_gesture_at——nav 页「返回」pill 盖住台架固定起点 (200,30)，按下点在控件上手势让位，FAIL① 根因；回归改 (120,70)）+ `>scene=4` 认默认卡（提示语改「1 / 2 / 3 / 4（车 / 亲子 / 对话 / 默认）」）)
  esp32/components/muse/muse_input.h         |   9 +   (11-10 新入列：`muse_input_wake()` 那一句原型 + 它那份注释，说清它是按键同一条重路 —— 点亮面板、当场回连 Wi-Fi，不是轻量唤醒)
  esp32/components/muse/muse_lang.c          |  57 +   (11-08 新入列：给设置页那几档字体挂 CJK fallback，照越南语那份 `copies` 的做法；标题那档 unscii 整体换成带 fallback 的一档)
  esp32/components/muse/muse_pixel.h         |  27 + / 4 -   (11-25 注释改为烘焙五态 + 程序化动画；11-13 B §3 新入列：`muse_pixel_set_scene(int)` 声明 + 那段「按场景调色不新画」注释；12-07：+`muse_pixel_get_scene()` 声明 —— 脸格色环/徽标 apply() 读场景高亮那一格)
  esp32/avatar/muse_pixel_sprites.h          | 876 +   (新，11-25 小墨五态 64×64 索引数据 + `XIAOMO_PALETTE[]`；由 `firmware/screen/tools/bake_xiaomo.py` 固定 LF 输出，重打 patch 必须带上)
  esp32/avatar/muse_pixel.c                  | 545 + / 43 -   (11-25 小墨：`muse_pixel_sprites.h` 五态索引图反向最近邻映射到动态几何；保留程序化眨眼/口型/摆铃/换装，error 改用烘焙愁脸；11-13 B §3 新入列，**在 components/muse 之外**：`muse_pixel_set_scene()` 实现 + `update_palette()` 里给绒毛 `C_BD..C_BH` 混场景色、按帧 `k=1-expf(-dt*7)` 约 0.5 s 过渡，脸 `C_SKIN*` 不动。**11-13 换装道具这一版再加 224 行**：13 个道具色 `C_BELT..C_TIE`（含 `C_CAR` 车身红）+ `s_costume_pop` 浮现 ramp（每次换场景清零、`1-expf(-dt*8)` 约 0.4 s 涨到 1）+ `cpx/c_disc/c_ellipse` 三个 ordered-dither 画笔 + `draw_vehicle/draw_kids/draw_suit/draw_costume`。车=安全带斜挎上胸（末端金属扣止于左肋）+ 胸前一只侧视小汽车（车厢梯形顶 + 车窗 + 横条车身 + 两轮 + 前灯）；亲子=左爪呼吸玩偶 + 右旁滑滑梯；对话=正装外套（两臂染袖色、袖口露绒毛爪）+ 白衬衫 V + 亮翻领 + 打结尖角领带 + 口袋巾。道具随 pop 用 dither 浮现再下滑入位，脸一律不动（「还是它换了装扮」）。**11-13 owner 回退「这个安全带和方向盘、还有数字分身这个穿正装的你自己看看对吗」这一版重画**：旧版带尾糊进盘缘成一团黑「6」、盘是粗缘全十字像「圆圈加十字」还压在脚上；正装裸绒毛臂像马甲、领带是平头红条（无结无尖）、翻领和外套同色看不见。重画 `draw_vehicle`（带止左肋 + 扣、盘细缘三辐圆毂落下腹、两者留空隙）+ `draw_suit`（臂内染外套色保留缝线 + 绒毛爪尖、领带结 + 带身 + 尖角、`C_SUITL` 调亮当翻领、宽衬衫 V）。**11-13 owner 再回退「这方向盘怎么变成肚脐眼了，你如果觉得这个元素不好体现换个其他元素也可以啊」这一版**：方向盘在 64px 正面姿势（臂在两侧、没手握着）下就是「居中圈 + 毂」= 肚脐，改不好；`draw_vehicle` 把盘整块换成侧视小汽车车徽（`C_CAR` 红车身 + 两车窗 + 两轮 + 白前灯，横长条形不是中心圆点），安全带保留；face-1.png 466×466 实看是汽车不是肚脐，face-2/3 无回归。**11-13 owner 又回退「小红车也太抽象了，能让他坐在小红车里吗」这一版**：侧视车徽太小太抽象，改成 avatar 坐进一辆红色小车（正面视角）——`draw_vehicle` 重写：头露在浅蓝挡风玻璃（`C_GLASS` 宽梯形 + 暗红框 + 白反光斜条）上方，宽而平的红车身（`C_CAR`/`C_CARD`，底部平收不再收成蛋尖）裹住下半身、比 avatar 宽，两只白前灯 + 中网格栅 + 亮保险杠（`C_CARL`），底下两只大轮子（`C_WHEEL` r3.2 + `C_WHEEL2` 轮毂）露出下半，两爪（`C_BL`）搭车沿；安全带斜挎胸前透过玻璃可见。face-1.png 466×466 实看是「avatar 坐在红色小车里」，face-2/3 无回归。**重打 patch 的路径清单必须含 `esp32/avatar/muse_pixel.c`**，漏了它声明进补丁、实现却没进 ⇒ 对端机器 undefined reference；12-07：+`muse_pixel_get_scene()` 实现（`return s_scene`，脸格色环/徽标按场景刷色读的就是它）)
  esp32/components/muse/muse_pmu.c           |  35 +   (11-09 深夜新入列：`muse_pmu_init()` 的 `key_irqs` 分支在**清 INTSTS 之前**把已锁存的按键/中断抄给诊断 —— 那两格原本是开机即清，断电回来谁也问不到；加 `muse_pmu_diag_regs()` 纯读那一列七个寄存器，不改任何行为)
  esp32/components/muse/muse_pmu.h           |   8 +   (同上：`MUSE_PMU_DIAG_REGS 7` + 那个原型，都在 `#if CONFIG_MUSE_CARPET_CARDS` 里)
  esp32/components/muse/muse_settings.c      |  86 + /   2 -   (11-13 B §5：NVS 再多一条 `album_def`（u8，缺键=时钟）+ `album_default` 那两个函数；11-12 唤醒词：NVS 再多一条 `wake_on`（u8，**缺键=默认开** —— owner 要的就是免按键，默认关等于没做）+ 那两个函数 + 开机日志尾部 `wake %s`；11-08：NVS 多一条 `link_url`；11-09：再多一条 `stay_online`（u8，缺键=默认关）+ 那两个函数 + 开机日志尾部 `nap %s`；12-04 owner 拍板：stay_online / wake_on 出厂默认改开 —— 上面那条「缺键=默认关」是旧口径，nap 闸门缺键=false 会熄屏离网叫不醒；**12-05 wake 拍板①屏侧落地**：出厂初值表加一行 `.stay_online = true` + 两段为什么的注释（NVS 已写过的板子仍按存值走，想关在设置页那格关）)
  esp32/components/muse/muse_settings.h      |  30 +   (11-13 B §5：`MUSE_SETTING_AMB_DEFAULT` + `muse_settings_album_default/set_album_default`；11-12 唤醒词：`MUSE_SETTING_WAKE` + `muse_settings_wake_on/set_wake_on`，同样刻意不加 CONFIG 闸（主机侧 harness 也 include 这份头）；11-08：`MUSE_LINK_URL_MAX` + 那两个声明，刻意不加 CONFIG 闸 —— 主机侧 harness 也 include 这份头；11-09：`MUSE_SETTING_STAY_ONLINE` + `muse_settings_stay_online/set_stay_online`)
  esp32/components/muse/muse_settings_ui.c   | 350 + /  45 -   (11-13 B §5：「声音」页加「默认氛围用相册」一格 + 说明（全量 Noto fallback，不重跑子集）；11-12 唤醒词：「声音」页加一格 `Wake word`（**不新开页面**，owner 的规矩），说明那一行是**动态**的 —— 要念哪个词由 `carpet_wake_word()` 报（真在听的词不是屏幕上写的那个，是最难查的一种"唤醒词不灵"），模型没起来就直说「唤醒词没起来：model 分区里没有模型」。这一格的中文走 `muse_lang_montserrat()` 挂的**全量** Noto 16px fallback（7765 个码位），所以**不用重跑字库子集脚本** —— 那份 `carpet_font.ttf` 子集（1143 码位）只服务 `carpet_page.c`；11-08：WI-FI 子页多一行「Access point」复用现成的 `open_text` 键盘；中文化把这一页的文案接进 `muse_lang_menu()`，`w.detail`/`h.detail` 那两句整句也过表；折叠那轮加 `fold()`/`fold_toggle()` 一组 —— MUSE 页那四格 + 测试连接 + 配对说明收进默认折上的「Muse 云」，电量页那七行读数收进「电池诊断」，都在 `#if CONFIG_MUSE_CARPET_CARDS` 里；bench 那条 `>ui.settings=<页>[+]` 的 `+` 在 `#if LV_USE_SNAPSHOT` 里，只为截图能拍到展开态。11-09：熄屏页加 `s_stay_sw` 那一格，**放在五个时长选项上面**——圆屏一屏放不下五格再加一格，滚动条是关的、台架也没有滚的口；12-05 UX：+`muse_settings_ui_bench_hatch_test()`（`>ui.hatchtest` 台架口 —— 串口注不进点按，立记号、下一 tick 走和「测试连接」按钮同一条 `muse_hatch_test()`）)
  esp32/components/muse/muse_settings_ui.h   |   4 +   (12-04/05 新入列：+`muse_settings_ui_bench_hatch_test()` 声明 —— 台架口代按 Muse 页「测试连接」，串口注不进点击那一格；12-05 UX：配 `>ui.hatchtest` 台架口落地，立记号、下一 tick 走和按钮同一条 `muse_hatch_test()`)
  esp32/components/muse/muse_ui.c            | 379 + /  20 -   (tile + 手势吞并修 + 圆点可点 + show_carpet；**11-13 一次划动一屏这一版再加 11 行**：carpet 构建下 `muse_ui_show_face`/`muse_ui_goto_tile`/`dot_clicked_cb` 三处跨格跳转一律 `LV_ANIM_OFF` —— 十字布局里对角格互跳（场景环↔功能、设置↔氛围）开动画会滚穿中心脸，一次划动飞过两三屏；瞬切不穿格，动效改落在露出那一屏的内容入场（见 carpet_page.c）。非 carpet 构建保持原 epaper 三元行为。**11-16 B §1**：`carpet_page_build(s_carpet, s_scene, s_amb, s_face)` 多传脸那格给守护灯点当爹 —— 行数没动（一处调用点换参）；12-05 UX：页面圆点命中修复 —— 圆点挂 scr 上、carpet 手势引擎的命中树够不着，点完抬起被当「单击空处」按旧格号拉回（从外页点 ≈ 白点）；现在 +`muse_ui_dot_hit()` 并跨格跳转一律走 goto_tile 同一扇门知会 carpet；**12-07 覆盖层过渡（拍板⑦方案 B）再加 76 行**：+`muse_ui_goto_tile_dir(page,dx,dy)` —— tileview 仍瞬切（穿脸 bug 结构上不复发），动效落目标 tile：`tile_reset_in_anim` 清五格残留 → translate(±30% 屏宽)+fade 260ms ease_out 三条 anim，dx==dy==0 早退；方向记号 `s_nav_dir_x/s_nav_dir_y`（carpet_page.c）手势设、nav_to 读走清零，圆点/goto_tile/自动跳页等系统路径保持纯瞬切)
  esp32/components/muse/muse_ui.h            |  28 +   (12-05：+`muse_ui_dot_hit()` / `muse_ui_bench_dot()` 两句声明 —— 圆点命中与台架口；12-07：+`muse_ui_goto_tile_dir()` 声明 —— 跨格跳转带方向动效那一扇门)
  esp32/components/muse/muse_voice.c         | 493 + /   5 -   (11-28：Avatar/触摸起头也在 `s_turn_sent` 时 `window_open()`；11-22 会话窗口：新增一段 `#if CONFIG_MUSE_CARPET_CHAT_WINDOW` 包住的状态件（`s_win_until_us`/`s_win_turn_us`/`s_win_reply_live`/`s_turn_sent` + `window_open/window_close`，60 秒封顶 `WIN_LIFE_S`、12 秒无声判"没耳朵" `WIN_REPLY_WAIT_S`）；`talk_to_phone` 顶上清 `s_turn_sent`、`carpet_mic_end(true)` 之后立；唤醒词命中且这句真发出去才开窗（点脸/按键那两条不开）；11-25 句间空档改成被动等待：`carpet_audio_live()` 起头→落零保留 turn/seq/total 并抑制唤醒；同 turn 音频到直接续播，500 ms/8 块且 -45 dBFS 地板的人声 VAD 命中才走同一条 `talk_to_phone(false, true)` 真正接麦；空档检出的人声以 `speech_primed` 带入预滚计数，唤醒/触摸先清 asleep 再进可能写 NVS 的输入路，电池休息先收窗；放完 12 秒既无音频也无人声、熄屏/闸关、60 秒到、12 秒无起头四种收口各说实话一句。窗口 Kconfig 关 ⇒ 逐字等价于今天装机构建；11-19 #82：voice_task 的 PSRAM 栈注释改写「碰不得 flash，**读也不行**」（原文 "never writes flash" 漏了读也会炸，正是这次崩溃的坑）；11-12 唤醒词：`idle_capture()` 里 +`carpet_wake_feed(s_chunk, MUSE_AUDIO_CHUNK)`（同一个块，不新读麦克风）；idle 循环里 `carpet_wake_take()` 命中 ⇒ 先 `muse_input_wake("voice")` 点亮，再按 `carpet_mic_armed()` 分三路：armed 就 `muse_wifi_power(FULL)` + `inhibit(true)` + **走按键同一条 `talk_to_phone(false, true)`** + `inhibit(false)`，没 armed 说「对着屏说话还没开」，没链路说「先让手机连上圆屏」。**免按键那一轮的句尾判据**（按下那条路不变，仍可提前松手发送）：1 秒滑窗取**最低**电平当底噪，阈值 = 底噪 +8 dB 且封顶 −25 dBFS；连续 700 ms 低于阈值且真出过声 ≥160 ms 就收口发送；2 秒还没人出声判成误触发、撤回这一轮并说「没听清，再说一次」（判据是 `loud < HF_MIN_LOUD` 不是 `!loud` —— 一声关门响就能把 loud 顶到 1，那样这道保险就废了，会一路录到 8 秒上限把一车噪声发上去）；11-11 晚：`talk_to_phone(bool barge_in)` —— 按下即录、松开整段发给手机那一条路；`BTN_TALK` 的 press 分支在**进 Hatch 那道闸之前**先看 `carpet_mic_armed()`， armed 就自己吃掉这次按键（`pre_reset()` + `continue`，不再走 Muse 云端那套）。owner 报的"按下键屏上让我装 Muse"就是这里：那条键是 BOOT=TALK，没配对时 `can_record()` 撞 `MUSE_HATCH_NOT_SET`，屏上打的是英文串「SET UP MUSE FIRST」；现在链路已经接上就改口成「对着屏说话还没开」，且带子里没配对的这句只留作真的没配时才出；12-05 UX：三处没 armed 的分支改走 `carpet_mic_block_reason()` 报真因，判不出来才落原来的兜底句)
  esp32/components/muse/muse_voice.h         |   3 +   (11-25 会话窗口：+`muse_voice_window_bench()` 台架口原型；漏了这份头文件，干净树构建会缺声明)
  esp32/devices/sdkconfig.carpet             |  99 +   (新，11-22：+`CONFIG_MUSE_CARPET_CHAT_WINDOW=y` 和六行注释 —— 含 #76 未修时"窗口每轮发完 12 秒说实话关窗"是设计降级不是故障那句；11-18 相册：+`CONFIG_LV_USE_TJPGD=y` +`CONFIG_LV_USE_FS_MEMFS=y` +`CONFIG_LV_FS_MEMFS_LETTER=77`（TJPGD 的 VARIABLE 解码路拿 MEMFS 把 JPEG 字节包成文件，缺 MEMFS 直接 INVALID；盘符 0 会 `#error "Invalid drive letter"`，'M'=77）+ **关掉上游板级开的 PSRAM 执行三条**（`SPIRAM_FETCH_INSTRUCTIONS`/`SPIRAM_FETCH_RODATA`/`SPIRAM_XIP_FROM_PSRAM`）—— 开着时 .text/.rodata 搬进 PSRAM，8MB 被吃掉大半、`psram_free` 只剩 132K，相册 3 槽环根本拿不到内存；关掉后代码走 flash XIP，实测 `psram_free` ~5.9-6.0MB（音频 2MB 缓冲占上后 ~3.86M），flash 占用一个字节不变；11-12 唤醒词：+`CONFIG_MODEL_IN_FLASH=y` +`CONFIG_SR_WN_WN9_NIHAOXIAOAN_TTS2=y`（你好小安）+ 那一段**这块板上实读**的开销注释：app 镜像 3,346,432 B / 4M 槽余 847,872 B（20%）、srmodels.bin 291,068 B、create() 34.0 ms 吃内部 21,128 B（最大连续块 131072→98304）+ PSRAM 322,864 B、detect() 一块 32 ms 平均 2.74 ms 最坏 4.61 ms（≈8.6% 一个核）、带引擎稳态 `int=43K/29K min=32K`。**探针那份更大的数（21,140 B / 3.63 ms / 11%）量的是 wn9_nihaoxiaozhi_tts，它的 `_MODEL_INFO_` 是 wakenet9l = 重档，只能当上限看**；原有：含 tiny_ttf 三条；`CONFIG_SCREEN_LINK_URL` 就是这里那条出厂值；11-08 加 `CONFIG_MUSE_UI_LANG_ZH=y` 和 `CONFIG_LV_USE_SNAPSHOT=y` —— 后者是截图验收那条口的开关，关掉就不出 `SNAP BEGIN`)
  esp32/devices/sdkconfig.muse-spotpear-s3-18 | 71 +   (新，11-20 #83：Spotpear JC3636W518 设备档 —— `MUSE_BOARD_SPOTPEAR_S3_18=y` + 16MB flash（flash_id 实测）+ S3R8 八线 PSRAM 80M + 32K I-cache/64K D-cache + PSRAM 静态缓冲/轻睡那组档（照 muse 设备档的写法，注释里说清为什么）；**引脚不在这份文件里**，全在 board_spotpear_s3_18.c 的 #define；PSRAM 执行三条这里开着、由最后加载的 sdkconfig.carpet 关掉（carpet 要 PSRAM 整块给相册/音频）；SDK token 照旧只进 build 目录那份被 gitignore 的 sdkconfig)
  esp32/main/app.c                           |  49 + /  10 -   (11-13 补一处**误导性读数**：`enter_advertising_state()` 在 carpet 构建下报 `off` 并直接 return —— 关了 BLE 之后心跳原本还在报 `setup=advertising … ble=advertising`，那是给一个根本没起来的协议栈贴标签，而这两格是下一轮排查唯一能读到的东西。已刷已验：`setup stage: idle -> off` + `hb … setup=off … ble=off`；11-12 唤醒词：carpet 构建**跳过 BLE 配网服务的启动**（`start_ble_setup_server_if_needed()` 顶上 `#if CONFIG_MUSE_CARPET_CARDS` 直接 return）。实测这一步吃 41 KB 内部 RAM：`after noise_ctrl_init int=102K/62K` → `after ble_start int=61K/52K`，稳态落到 `int=16K/8K`，**低于唤醒词引擎要的 21 KB 总量 / 12 KB 连续** ⇒ 不关 BLE 这功能根本装不下。关掉后 int 16K/8K → 73K/56K，带上引擎稳态 43K/29K。车联屏从来不用 BLE 配网（它从自己的 Wi-Fi 页入热点再拨 App 的 WebSocket），`ble_server_*` 在 `!s_started` 时本来就全是空操作，等 BLE 同步的调用方都在 `CONFIG_HOMEHUB_BLE_COMMANDS` 下而这个构建关着。**代价：这一版起 BLE 配网没了**，要退回官方行为把那个 `#if` 去掉；11-08：开机选网那条优先级倒过来 —— NVS 里用户填的网络 > 编译期那一条)
  esp32/main/muse_glue.c                     |  90 + /  18 -   (11-28：显式 `KEEP_WIFI` 重置退避/next_try，`force_look` 绕过近期无热点缓存；11-21 #34：两条重扫阶梯的睡着封顶 `RETRY_MAX_US` 60s→30s、`AWAY_MAX_US` 600s→30s（11-19 实测热点回来等 10 分钟的真凶是 AWAY 那条 600s），注释里写明醒屏 15s 封顶/nap 离网路径/wifi_mgr 那条 60s 都不动及为什么；11-08 加：`dev_override_now()`，让看守任务在编译期 SSID 为空时也不再"别碰 Wi-Fi"；11-09 加：`DIAL_STALL_FAILS 4` 那条升级 —— Wi-Fi 还连着但抓屏链路连续 4 次拨号没通过就 `wifi_mgr_disconnect()` 走全量重连，并把 `err=` 原文一起打进 W 那行)
  esp32/partitions_muse.csv                  |   8 +   (11-12 唤醒词新入列：**只往尾巴上加一行** `model, data, spiffs, 0x822000, 0x300000,`（3 MB）。上面每一行的偏移一个都没动 ⇒ NVS(0x11000) 里的 Wi-Fi、`link_url`、`mic_mode`、`wake_on` 全保住，换这张表不用重新配网（用 IDF 自己的 `gen_esp32part.py` 解出编译产物逐行对过，不是看着 csv 推的）。**分区名必须就叫 `model`**：esp-sr 的 CMakeLists 用 `partition_table_get_partition_info("--partition-name model")` 找它，找不到就只打印一句提示、不生成 `srmodels.bin`，运行期 `esp_srmodel_init("model")` 返回空 —— 现象是"编译刷机全成功、唤醒词永远不灵"。16 MB flash 到 0x1000000，这张表到 0xB22000，后面还空约 4.8 MB)
  ```
  这份 patch 在这台机器上**用 baseline 干净树验过能打上**（空仓只放 baseline 那 24 份被改文件的
  原样副本，再 `git apply`，49 个文件全落对，字库、底图、测试 JPEG 和五态头文件解出来都与工作树逐字节一致），不是"看着应该能打上"。
  验法脚本：`D:/dev/tmp/verify_carpet_patch.py <patch> <muse_root> cdc169d <空目录>`，
  它同时做两件事 —— ① 在 baseline 空仓上 `git apply --check` + 真 apply；
  ② 把 apply 出来的每一份和**工作树**（就是真正编译刷机那份）逐字节比。
  2026-11-08 这天打了四次：第一次收进 R1~R4 那几处；**上板第一次刷机就死循环**
  （`assert failed: xQueueSemaphoreTake queue.c:1709 (( pxQueue ))`，根因是 `carpet_link_start()`
  里提前 `url_read()`，那时设置模块的锁还没建）之后改成 `url_effective()`，重编、重刷、称到了数字，
  再打第二次是 5,595 行那组；第三次收进设置页中文化那一整块（`MUSE_UI_LANG_ZH` + `carpet_lang_zh.c/h`
  + `muse_lang.c` 的字体 fallback + `muse_settings_ui.c` 接表 + 6 条 detail 整句），6,367 行；
  第四次收进折叠分组那一块（`fold()`/`fold_toggle()` + MUSE/电量两页的收口 + 五条新表项 +
  bench 的 `+`），当时那一版 6,560 行（往上追到 11-10 深夜是 7,418 行；上面那组 8,390 行是
  2026-11-11 这一整天两轮重打后的实读数，别拿这几个历史数互相对）。
  四次都走同一条验法：`git apply --check --binary` 过 → 真 `git apply` 过 →
  解出来 `carpet_link.c` 1041 行 / 字库 154,528 字节 / `carpet_lang_zh.c` 里 `"Pair in the Muse app"` 在 → worktree 删掉。
  `:core` 的 `SchemaDriftTest` 13 条、`:core:test` 305 条同一轮实跑（`--rerun`，不吃缓存）全 PASSED —— 其中 `SchemaDriftTest` 有一条是**直接读这份 patch 里的 `UI_CARD` 表**
  去硬比 schema 和 Kotlin 那份枚举的，所以它绿了就说明新补丁真的被读了，不是在原地打转。
  每次改动都重打并在干净树上验一遍，一轮记一笔：
  - 2026-11-04 深夜 §11 步骤 1（场景页信息架构 + `page_report`）那轮 —— 验过 `PAGE_NAMES`
    解得出来（漂移测试靠这一个符号，补丁里没有它就是静默不比，绿灯是假的）。
  - 2026-11-05 宫格那轮 —— `carpet_page.c` 解出来 845 行、`carpet_font.ttf` 154,528 字节、
    `PAGE_NAMES` 在。
  - 2026-11-05 答句上首屏那轮 —— 干净树 `git apply --check` 过、解出来 `carpet_link.c` 631 行 /
    `carpet_page.c` 849 行 / 字库 154,528 字节 / `PAGE_NAMES` 在。板上实测：`>say` 那条 369 字节的
    句子按页翻到 `at=216/369`（一页三行、页与页重叠一行，所以步进是 108 字节）后自己收回、脸回 idle；
    彩排台三句键盘问话都走完「问句 THINKING → 答句 SPEAKING → 翻到头 → 6 秒后清空」。
    两条只有上板才看得见的坑记在 `carpet_link.c` 里：① 屏打盹时 UI 任务在 `update_sleep()` 就 return，
    这条念稿的 tick 跟着停（`poke` 不叫醒打盹的屏，彩排时先戳一下或发 `w`）；② 脚本每 6 秒一条主动线
    会把刚落地 0.4 秒的答句顶掉，所以带子上定了轮次优先：同 `turn_id` 的后一句和屏自己那句可以挤，
    新轮次的主动线让路（`>say` 之外没有第二条能验它，彩排台的键盘因此要补一条上行回显给屏）。
  - 2026-11-06 音频探针（`>audio [秒]`）这轮 —— 干净树 `git apply --check` 过、解出来
    `carpet_link.c` 708 行 / `carpet_page.c` 849 行 / 字库 154,528 字节 / `PAGE_NAMES` 在。
    板上称到的音频实况（这几条只有上板看得出来，别再从代码推）：
    ① 上电日志 `audio ready: 16000 Hz, 2 ch, vol 100` 且 `muse_settings` 那行不带
    `(speaker off)` ⇒ 软件静音、音量、codec 打开三条全排除；
    ② `>audio` 印 `PA46=1`：ES8311 只做 DAC，推喇叭的是板上 NS4150B，使能脚 GPIO46 在放音全程为高
    （读它要先 `gpio_input_enable()`，驱动把脚配成了纯输出）；
    ③ 250 次 `muse_audio_write()` 全 `ESP_OK`、每"一秒"实测 0.92~1.00 秒 ⇒ 样本真按 16k 节拍进了 DMA，
    不是软件空转。剩下只能靠耳朵/万用表：功放供电、MX1.25 喇叭座、喇叭本身。
    ④ **麦克风那条不能用来听自己**：开机 5.7 秒 Muse 的 `muse_audio_selftest` 读得到（-51 dBFS），
    之后 `muse_audio_read()` 一律立刻失败在 `i2s_channel_read(1410): The channel is not enabled`，
    而 `muse_audio_power(true)` 因 `s_open` 仍为 true 原地返回；强行 `power(false)+power(true)` 重开
    会改成不返回（日志停在 `I2S_IF: Pending out channel for in channel running`），串口开发口那条任务
    （3584 字节栈）从此读不到任何命令。所以探针只放音，不读麦克风。
    **【2026-11-10 改判：这一段保留作历史观测，但结论作废。】** 那两次失败都是**探针自己撞上了
    `voice_task` 的常驻读取**：`muse_audio_read` 不加锁，第二个读者会等满 esp_codec_dev 的 1000 ms 令牌
    然后打出同一行 `The channel is not enabled`（超时日志，不是状态位）；`power(false)` 卡住也是在等
    被在途读者拿着的令牌（`portMAX_DELAY`），不是硬件坏。**判据已称到**：设置页声音那一栏对着麦克风拍手，
    电平条/dBFS 有反应 ⇒ 录音通路本来是好的。详见 §8 第 7 条和 `protocol/screen-link.md` v4 那一节。
  - 2026-11-06 契约 v3（`carpet_audio.c` + `on_command` + `hello.screen` + `UI_CARD` 补 maint）这轮 ——
    干净树（`git worktree add --detach … cdc169d`）`git apply --check` 过、解出来
    `carpet_link.c` 804 行 / `carpet_audio.c` 368 行 / `carpet_page.c` 849 行 / 字库 154,528 字节 /
    `PAGE_NAMES` 在 / `UI_CARD` 里有 `maint` / `on_command` 里认 `audio_chunk`。`:core` 的
    `SchemaDriftTest` + `AudioChunksTest` 实跑全 PASSED（含那条硬比 schema↔Kotlin↔补丁里 `UI_CARD` 的）。
    **PC 那半已经在真链路上称过**：彩排台带 `--voice` 起，`node simulator/linkcheck.mjs … --voice`
    收到 92 块 / 233,740 字节 ≈ 7.3 秒，seq 连续、每块加起来正好等于帧里写的 total、最大帧 3570 字节
    （预算 3800，屏侧 buffer 4096）。**屏那一半还没上板**：环形缓冲、预缓冲 6400 字节起播、
    真口型（`muse_audio_level`）、翻页跟着播放位置这四条现在是代码 + 编译通过，判据要在板子上看
    `>audtest 3` 印出来的 `@audio at …/… level …` 那几行，以及带 `--voice` 的彩排台推一句真答句。
  - 2026-11-08 接入点地址运行期可设（R1~R4）这轮 —— 干净树 `git apply --check --binary` 过、真 `git apply` 过。
    **板上称到**：`>url ws://192.168.1.17:8443` 之后按 DTR/RTS 冷复位，重启回读
    `@carpet url=ws://192.168.1.17:8443 src=nvs`（不再是 `src=factory`），且彩排台在 PC 上起着时
    `@carpet wifi=1 linked=1 contract=v3 gap_s=0 has_state=1` —— 地址活的重启还在、而且真的拨通了。
    出厂那条 `ws://192.168.43.1:8443` 对应 `src=factory`，即"没填过就是 R4 那条兜底"，两者是同一条。
  - 2026-11-08 设置页中文化这轮 —— 干净树 `git apply --check --binary` 过、真 `git apply` 解出来
    `carpet_lang_zh.c` 里 `"Pair in the Muse app"` 在。`tools/check_zh_table.py` 五项全过
    （`entries: 159 … problems: 0`：表里每条中文的字数都在同一档 Noto 16 px 下按像素预算称过，
    标签档 124 px、值档 130 px、note 档 330 px 折两行）。**截图验收不是只看编译过**：
    `tools/zh_shot.py` 一次串口会话里逐页 `>ui.settings=<page>` + `p`，人眼看回
    home / wifi / muse / ble / sound / sleep / battery / power 八页 + 宫格页 + 车载页，
    没有豆腐块、没有被省略号截掉的条目；就是靠看第一版截图才发现「在 Muse 应用里配对」漏翻
    （`h.detail` 那句整句没走表），补进固件和表之后重刷重截确认。
    车载页那张（`shots8/zh_shot0.png`）同时是 `>maint` 的图证：「对话」行前那枚 12px 琥珀点亮着，
    回读 `@carpet card=养车卡 emotion=担心 maint_worried=1`。
    **一个坑记在这儿**：Windows 上开串口会脉冲 DTR/RTS 把芯片复位（`snap.py` 那句 termios HUPCL
    只对 POSIX 有效），所以逐页截图必须开一次口、等它启动完、每页给 3 秒再按 `p`；
    分开每次开一口的写法称到的是"刚开机那半秒页面还没填值"，看着像漏翻其实是抢跑。
    没截到的：WI-FI 页「接入点」那一行在折叠区以下，要手指往上滑才露出来，串口没有滚动旋钮，
    所以那一行和它的输入键盘页没出图 —— 它和已出图的同类行走同一档字体、同一张表。
  - 2026-11-08 折叠分组这轮 —— 干净树 `git apply --check --binary` 过、真 `git apply` 过，
    解出来 21 个文件 / `carpet_lang_zh.c` 311 行 / `carpet_link.c` 1041 行 / 字库 154,528 字节。
    `check_zh_table.py` `entries: 164 … problems: 0`、`tests/test_muse_lang.py` 7 条 OK、
    `:core:test --rerun` 305 条 0 失败（含 `SchemaDriftTest`）。
    **截图验收（`shots10/`，人眼看过四张）**：`>ui.settings=muse` 折上态 —— 「Muse 云 / 已折叠」
    那一行 + 下面那句「以后接 Muse 官方 API 才用，现在这套车联演示连不到它。」两行折好，
    服务器/虚拟机/令牌那四格不在屏上；`muse+` 展开态 —— 同一行变「已展开」，
    「服务器 hatch.metaaivm.com」两行折出、「虚拟机 未设置」露出半行；
    `battery` 折上态只剩「电量 / 没有电池 / 电池诊断 已折叠 / 重新计时」；
    `battery+` 展开态那套读数原样在（电量 无、已用掉 -、充满能用 -、熄屏 -、打盹时间 -）。
    四张都没有豆腐块、没有被省略号截掉的条目。
    **为什么要有那个 `+`**：这条串口注入不了点击（`muse_input.c` 里所有 bench 命令逐条看过，
    没有一条能合成一次 tap），折上的分组就永远拍不到展开态；`+` 只在 `#if LV_USE_SNAPSHOT`
    里、只把折上的那一组打开、从不反过来折，所以不带 `+` 的名字拍到的仍是用户默认看到的那一屏。
    折叠状态不落 NVS：子页返回时整个销毁重建（`show()` 里 `drop(prev)`），重启天然回到默认折上。
  - 2026-11-10 熄屏的叫醒这轮（`HANDOFF.md` §15.14）—— 干净树 `git apply --check --binary` 过、
    真 `git apply` 解出来 27 个文件 / `carpet_link.c` 1135 行 / `carpet_diag.c` 226 行 /
    `carpet_lang_zh.c` 314 行 / 字库 154,528 字节。
    **而且这一轮在干净 worktree 里真编过一遍**：照 §3 那四步走完 `Project build complete`、
    `esp-idf/screen_link/libscreen_link.a` 在、`muse-gadget.bin` 3,346,432 字节 = 刷进板子那次的写入量；
    `diff --strip-trailing-cr` 比 `carpet_link.c` / `muse_input.c` / `muse_input.h` 等工作树，全 SAME。
    `:core:test --rerun-tasks` 305 条 0 失败（含 `SchemaDriftTest` 13 条 ——
    它硬比 `CommandType` ↔ schema 的 `cmd` 集合相等，所以 schema 加 `wake` 就必须连着 Kotlin 一起加）。
    **板上称到**：三趟 `>nap` → 叫醒全过，`waking (ws say)` → `carpet.diag: eN t=… lit` →
    `carpet: woke by link, carpet_cmd 还剩 3732 字节` → `nap-` → `@stay … nap=0 wifi=1`，
    没有溢出、没有复位。新落下的是 `esp32/components/muse/muse_input.h` 里那条
    `muse_input_wake(const char *why)`（POWER 键那条 `set_asleep(false, …)` 的公开口）。
    `cmd_task` 的栈从 4096 字提到 **6144 字**，是称出来的：4096 那版峰值吃到 3675 字，
    6144 那版量到 5211 字、剩 933 字（约 3.7 KB）—— 注意 `usStackDepth` 是**字数**不是字节数。
    **这一轮还没称的**：`on_command` 里真认 `cmd:"wake"` 那一行走的是 ws，要一个拨得通的服务器，
    这台 PC 和屏在华为热点上互不通，留到现场由 App 那一头发。
  - 2026-11-10 深夜「App 显示无法连接圆屏」这轮（`HANDOFF.md` §15.16、`docs/APP-SCREEN-CONNECT.md` §11）
    —— 干净 worktree `D:/dev/tmp/muse-clean-v4`（`git worktree add --detach … cdc169d`）
    `git apply --check` 过、真 `git apply` 过、解出 patch 里那 27 个文件（`git status` 只看得到 17 条：
    15 个改过的 + 新目录 `carpet/`（内含 10 个文件）+ 新的 `sdkconfig.carpet`）/ 字库 154,528 字节
    （sha256 前缀 `a77558a4`，和工作树同一份），
    `diff --strip-trailing-cr` 比 `carpet_link.c` / `muse_input.c` / `muse_input.h` / `muse_ui.c` /
    `main/muse_glue.c` / `main/app.c` / `devices/sdkconfig.carpet` 七个全 SAME。
    **这一轮没在干净 worktree 里从头重编**（上一轮编过，见上面那条），源码是在带 patch 的工作树里
    编 + 刷 + 上板称的：`Project build complete`、esptool `Hash of data verified`。
    落下的东西全在内存那一条线上：`gate_task` 拨号失败改成 5/15/30/60 秒阶梯重试、
    `carpet_url` 那条一次性任务 4096 → 2048 字（真机称到过 `url restart task out of memory`）、
    `carpet_cmd`/`carpet_gate` 各留一条高水位回读。`components/screen_link/`（不进 patch 那份）
    同一轮改了：`link_task` 栈 8192 → **4096 字**（那个数一直是按字节写的，`usStackDepth` 收字数），
    高水位实测「还剩 2004 字」，`screen_link_start()` 失败路径统一走新加的 `start_fail()` 退回已拿到的东西，
    `esp_websocket_client_start()` 失败时换掉整个句柄再来。**板上称到链路本来是通的**：
    `dialing ws://192.168.43.1:8443 (built-in)` → `ws 接入` → `hello 已发：WS175B-A3F7` →
    `linked, contract v3` → `sent page_report`；同一次开机 1 秒之后
    `i2s_alloc_dma_desc: allocate DMA buffer failed` → `i2s_rx_channel_start` 空指针 panic
    （backtrace 已用 `addr2line` 对 `muse-gadget.elf` 解过，ELF SHA256 前缀 `b283b092f`）。
    **§6 那三条 `errno` 现在多了一种用法**：`dialed=0` 说明屏从没拨号（这一轮修的正是它），
    `dialed=1 fails>0` 才轮到那三条去分"网的锅还是 App 的锅"。
  - 2026-11-11 这一整天三轮（下午「圆屏不出声」= `HANDOFF.md` §15.17 + 晚上「对着屏说话」+
    夜里「屏拨不上号」和那道闸看错了数 = 都记在 §16、§17）
    —— patch 重打到 **30 个文件 / 8,410 行 / 438,957 字节**（新增 5,274 / 删 86，`carpet_link.c`
    解出来 1,228 行、`carpet_mic.c` 463 行）。
    干净 worktree `D:/dev/tmp/muse-clean-gate`（`git worktree add --detach … cdc169d`）
    `git apply --check --binary` 过、真 `git apply` 过、30 个文件全落对、字库 154,528 字节
    （sha256 前缀 `a77558a4`，和工作树同一份），
    再 `diff --strip-trailing-cr` 比 `carpet_link.c` / `carpet_mic.c` / `muse_voice.c` /
    `muse_input.c` / `CMakeLists.txt` 五个全 SAME，worktree 删掉。
    **没在干净 worktree 里从头重编**（上一轮编过，见上面那条）；源码是在带 patch 的工作树里
    编 + 刷 + 上板称的：`Project build complete`、esptool `Hash of data verified`（夜里那一版也重编重刷过两次）。
    下午那一轮落下的是内存那两条：播放任务 `xTaskCreate`（要 16 KB **连续内部 RAM**，板上最大块只有
    7,424 B ⇒ 那条任务从来没起来过，这就是"屏不出声"的真因）换成 `xTaskCreateWithCaps` + PSRAM 栈，
    prebuffer 从"永久闸门"改成只在开口前生效。晚上那一轮落下的是屏主动上行：新文件
    `carpet/carpet_mic.c/.h`（整段采完、松手一口气发，`mic_chunk`，三道闸 + 熔断，出厂 `off`），
    `muse_voice.c` 里 `talk_to_phone()` 和"按下 BOOT 先看 `carpet_mic_armed()`"那道插队，
    `screen_link` 的 hello 多报 `SCREEN_LINK_MIC_UP=4`（**`v` 仍是 3**），
    以及 owner 报的那句英文「SET UP MUSE FIRST」改口。
    11-13 后续纠正：当晚一度把上行许可改成 `v>=4 && protocols∋4`，随后真机证明 App 的 envelope `v`
    因默认值不编码而不存在，已改回只看 `ack.protocols∋4`；本节保留当晚过程，但以纠正后的实现为准。
    夜里那两处在 `components/screen_link/` 和 `carpet_link.c`（**前者不进 patch**，走 §3 那条 `cp -r`，
    两份树这一轮已经比过 SAME）：`ws_cfg.buffer_size` 从 4096 提到 4608 跨过
    `CONFIG_SPIRAM_MALLOC_ALWAYSINTERNAL` 那条界、把 rx/tx 两份缓冲挪进 PSRAM，还回 8 KB 内部 RAM；
    栈阶梯删掉 2048 那一档（它给得出来但不够 ws 任务用 ⇒ 变成重启循环）；
    `on_ack()` 的许可从"protocols 里有 4"改成"`v >= 4` **且** protocols 里有 4"。
    **板上称到**（原文都在 §16.2 和 §17.2）：地基 `I (1051) carpet_mic: 上行地基就绪：2 只 256000 字节段缓冲（PSRAM）…`；
    链路 `I (7053) carpet: dialing …` → `I (7081) screen_link: ws 接入` → `linked, contract v3`
    —— **一拨就上，两次开机都是**（这一条以前从来没过：拨号那一刻内部只剩 5 KB 空闲 / 最大连续 2 KB）；
    上行整条走通 `上行 m-d4952e-2：43/43 帧、110080 字节（3.44 秒语音）0.71 秒发完` +
    假手机那侧 `上行段齐：… 乱序缺号=无` + 落出来的 WAV 是合法 16k/单声道/s16le；
    两道闸都按预期：装机那版的样子（`v=3` + `protocols [3,4]`）⇒ `armed=0` 且留一行 W 说明理由，
    `--v4-ready`（`v=4`）⇒ `armed=1`。
    **还差的**：这一整套是拿假手机服务端称的，真机 App 那一头现在**还没有** `mic_chunk` 的解码，
    所以"按下屏上的键对着手机说话"要等 App 补完；而这块板上还需要一只手——真按那个键 + 真人出声
    （台架是 `'d'/'u'` 模拟按键 + 房间底噪，采到的 peak 只有 9 / rms 1 ≈ -71 dBFS，通路有信号但没语音）。
  - 2026-11-12 「按了键屏说『对着屏说话还没开』，串口里却查不出为什么」这一轮 ——
    只改一处：`on_ack()` 那一行日志改成**无条件打**（`ack：整份契约 v=<n>、protocols=[…] ⇒ 上行开/不开`）。
    旧版把 `ESP_LOGI` 写在"两个数都点头"的分支里，另两种失败情形（没报 `protocols` / 报了 4 但整份还是 v3）
    **一行都不打** ⇒ 现场只剩屏上那句话，而 App 那半边的代码不在这棵树里，没这一行就无从判责。
    patch 只重打 `carpet_link.c` 那一节（`D:/dev/tmp/splice_carpet_audio_patch.py`，3484..4717 → 1251 行），
    到 **30 个文件 / 8,427 行 / 440,190 字节**（新增 5,291 / 删 86，`carpet_link.c` 解出来 1,245 行）。
    **验法这一轮换了个更省的**（`D:/dev/tmp/verify_carpet_patch.py`）：不再 `git worktree` 拉整棵上游树，
    而是空仓里只放 patch 会**修改**的那 16 个文件的 baseline 版（`git show cdc169d:<path>`），
    `git apply --check` 过 → 真 `git apply` 过（30 节）→ 30 个文件逐个和工作树**逐字节**比。
    结果 28/30 字节全等，另两个（`carpet_mic.c/.h`）差的正好是"每行一个字节"：
    **工作树那两份是 CRLF、patch 里是 LF**，把行尾归一后 `same=True` ⇒ 内容没漂，不是漏打。
    两个坑记在这儿：① 空仓 `git init` 会吃到 Git for Windows **system 级** `core.autocrlf=true`，
    不 `git config --local core.autocrlf false` 的话 30 个文件会全部报"差一行一个字节"，看着像补丁全坏了；
    ② 逐字节比之前先归一行尾，否则 CRLF 那两份永远比不平。
    源码这一版**已编已刷已开机验过**（`Project build complete` / `Hash of data verified.` /
    `I (1051) carpet_mic: 上行地基就绪…`），**但那一行 ack 还没在真机上读到过** ——
    要等 owner 把热点和 App 再开一次（记在 `HANDOFF.md` §17.5）。
  - 2026-11-13 凌晨 **语音唤醒词那一整块**（owner 拍的路线，`HANDOFF.md` §18.4）——
    `verify_carpet_patch.py` 实跑：`baseline copies restored: 18` / `git apply: OK (34 sections)` /
    `byte-compare: 32/34 identical`。差的两个又是 `carpet_mic.c/.h`，归一行尾后
    `normalized_same=True`（工作树 CRLF 463 / 98 行，patch 里 LF），和 11-12 那轮同一个已知坑，不是漏打。
    这一版 34 个文件 / 5819+ / 86- / 9,045 行 / 471,665 字节，字库仍 154,528 字节。
    **源码已编已刷已开机称过，这一轮刷了两次**：第一次带唤醒词整块（全片刷，5 个写入段全
    `Hash of data verified.`），第二次只 `app-flash` 带上面那处 BLE 标签修正
    （`Project build complete` / WEXIT=0 / `Hash of data verified.`）。
    第二次开机回读：`setup=off … ble=off`、引擎 `ready=1 word=你好小安`、
    `blocks=821 hits=0 dropped=0`（≈26 s 环境音，**0 误触发**）、`detect avg=2.75 ms worst=4.00 ms`、
    稳态 `int=43K/29K min=32K`。
    **但真人语音唤醒没称到** —— 卡在这台 PC 没有能出声的物理输出设备，详见 §18.4。
  - 2026-11-13 中午 **「对着屏说话」上设置页 + 出厂默认 OFF→AUTO**（`HANDOFF.md` §18.7）——
    补的是 owner 的硬约束「现场不用电脑」：这一格原来只有串口 `>micup` 能改、出厂还是关，
    换板或清 NVS 就永久开不回来。「声音」页加一行开关（开=AUTO、关=OFF，**FORCE 故意不上屏**：
    对着解不了 `mic_chunk` 的旧 App 硬发会被它关连接），读写 `carpet/mic_mode` **同一格**，不新开 NVS 键。
    新增台架口 `>micup default`：只抹这一个键回出厂档（整片擦 NVS 会抹掉 owner 存的 Wi-Fi，不能那么干）。
    **两态都用像素验过**（串口截图 466×466，`tools/zh_shot.py`，不走 HTTP）：存 auto 时那格开着、
    `>micup off` 后重开页关着，「扬声器」不受影响。**出厂默认实测**：抹键 + 冷开机后
    `@micup now=auto` / `@mic mode=auto`，同次回读 `ssid=Mate 60` 还在 ⇒ 没碰 Wi-Fi。
    没称到：手指点那一格（串口注不了触摸，写路径是代码证据 + 串口实跑同一个 set_mode）、
    这一版 linked=1 时的 `armed=1`（热点不在空中，`scan complete, 0 APs found`）。
    这一版 34 个文件 / **5900+ / 86- / 9,126 行 / 478,685 字节**，字库仍 154,528 字节；
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 18` / `git apply: OK (34 sections)` /
    `byte-compare: 32/34 identical`，差的两个 CRLF **485 / 114** 行 = 字节差（逐行数过）；
    `:core:test` **329 条 / 红 1 条** = photo 漂移，无新红。
  - 2026-11-13 上午 **上行那道闸修对了 + `>url` 栈溢出修掉**（`HANDOFF.md` §18.6，
    给 App agent 的交接在 `docs/APP-CHANGES-2026-11-11.md` §0）——
    真因是屏侧自己写的 `bool open = says4 && v >= 4`：ack 外层**没有 `v` 这个键**
    （App `encodeDefaults=false`），`num_or(root,"v",1)` 永远读到兜底 1 ⇒ 这条判据对
    **任何版本**的 App 都不可能成立，按键和唤醒词一起报「对着屏说话还没开」。
    改成只看 `ack.protocols ∋ 4`。**App 侧不需要改代码，App agent 是对的。**
    `verify_carpet_patch.py` 实跑（全新 scratch）：`baseline copies restored: 18` /
    `git apply: OK (34 sections)` / `byte-compare: 32/34 identical`；差的两个仍是
    `carpet_mic.c/.h`，这次逐行数过：工作树 CRLF **463 / 102** 行、patch 里 LF，
    字节差 463 / 102 **正好等于行数**，归一化后 `相同=True` ⇒ 纯行尾，不是漏打。
    这一版 34 个文件 / **5838+ / 86- / 9,064 行 / 473,685 字节**，字库仍 154,528 字节。
    （**已被下面 11-13 中午那一版取代：5900+ / 86- / 9,126 行 / 478,685 字节。**）
    **已编已刷已称**（`Project build complete` / WEXIT=0 / `Hash of data verified.`，
    只 `app-flash`，分区没动）：
    `ack：protocols=[4,4]（envelope v=1，契约规定它不上线，不作判据）⇒ 上行开`、
    `@mic mode=auto armed=1 phone_v4=1 rejected=0 dead=0 linked=1`、
    `@wake ready=1 word=你好小安 … on=1 inhibit=0 live=0 armed=1`。
    `>url clear` 在**链路通着**时不再崩：`carpet_url 这一趟用完还剩 3500 字节`
    （6144−3500=**用了 2644 字节**，比原来那档 2048 多 596 ⇒ 溢出是真因）、
    整趟 `reset? False`、`stack overflow`/`RTC_SW_CPU_RST` 各 0 次。
    **顺带挖出第三个 bug：栈的单位全仓库写错了 4 倍。** ESP-IDF 的 `StackType_t = uint8_t`
    （portmacro.h:78）、`idf_additions.c:50` 是 `× sizeof(StackType_t)` = ×1、
    `idf_additions.h:268` 明写 "number of bytes"、`task.h:1509` 高水位 "in bytes"
    ⇒ `usStackDepth` 和高水位都是**字节**。独立反证：板上最大连续内部 RAM 22,528 字节，
    若 6144 是"字"就要 24,576 字节连续 ⇒ 要不到，而任务起来了。
    已改 `carpet_link.c` 三处 + `screen_link.c` 两处日志/注释（`carpet_mic.c` 那句「8 KB」本来就对）。
    **两条用错单位算出来的假真因一并作废**：① `carpet_cmd` 4096→6144 的"依据" ——
    两次峰值都是 `4096−1684 = 6144−3732 = 2412` 字节，**一样深**，它在 4096 上从没溢出过
    （保留 6144 不冒回归风险，但它是**可压回 4096 的候选**）；② `link_task` 8192→4096 那条
    "32 KB 吃掉内部 RAM 导致 i2s DMA panic" —— 8192 从来就是 8 KB，**24 KB 差额不存在**，
    那次 panic 与这条栈的因果**从没称过**。详见 `HANDOFF.md` §18.6。
    **还没称到**：真人那一轮上行（要 owner 对着屏说话，屏侧造不出来）。
  - 2026-11-13 **B §3 场景环 + 换装**（owner「文档中提到的其他方面我看还是没做啊」）——
    下拉改三场景横卡（车 / 亲子 / 对话）+ 按场景给绒毛调色换装（脸不动，约 0.5 s 过渡）。
    新增 `avatar/muse_pixel.c`（25 行）+ `muse_pixel.h` 声明（4 行），`carpet_page.c` 1098→1145、
    `carpet_page.h` 46→58、`muse_input.c` 355→394（`>scene=`）。**路径清单这轮加了 `esp32/avatar/muse_pixel.c`**
    （它在 components/muse 之外，漏了换装实现就进不了补丁，对端机器会 undefined reference）。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**（这一轮工作树那两份 `carpet_mic.c/.h` 已是 LF，连历史那个 CRLF 差都没了）。
    这一版 36 个文件 / 6378+ / 95- / 11,161 行 / 607,186 字节，字库仍 261,748 字节。
    **已编已刷已称**（`Project build complete` / WEXIT=0 / `Hash of data verified.`，只 `app-flash`，分区没动）：
    串口 `选场景 亲子 → 换装 scene=2` / `选场景 对话 → 换装 scene=3`，四方向 + 单击回脸无回归；
    三张 466×466 截图实看：picker.png 三横卡（车蓝环高亮）、face-2.png 薄荷绒毛、face-3.png 紫绒毛，脸都保持奶白。
    **没称到**：手指真点那张卡（串口注不了触摸，写路径是代码证据 + `>scene=` 实跑同一个 `on_scene_clicked`）。
  - **11-13（B §5 默认氛围）**：`muse_settings.c/.h` 加 NVS `album_def` + `muse_settings_album_default()/set_…`，
    `muse_settings_ui.c`「声音」页加「默认氛围用相册」开关，`carpet_page.c` 右滑进氛围读它，`muse_input.c` 加 `>amb`。
    重打 patch：36 文件 / 6426+ / 95- / 11,209 行 / 609,552 字节。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**。真机称到：`>amb photo` → `>gest right` → `右滑 → 氛围（photo）`/`nav=photo`；
    `>amb clock` → `右滑 → 氛围（clock）`/`nav=clock`；amb-photo.png / amb-clock.png 两张 466×466 实看。
    **没称到**：设置页那格开关在「声音」页折叠线以下，串口注不了滚动，截图只拍到页上半
    （开关本体是代码证据 + `>amb` 与它同一个 NVS key 的实跑）。#33 同轮复称：carpet 构建下说话键不再出
    英文「SET UP MUSE FIRST」（talk33.png 实看为 NO WI-FI + 脸；英文串只在非 carpet 的 `#else` 分支、本构建编译不进）。
  - **11-13（换装道具重画，owner「这个安全带和方向盘、还有数字分身这个穿正装的你自己看看对吗」）**：
    只改 `avatar/muse_pixel.c`（`draw_vehicle`/`draw_suit` + `C_SUITL` 调亮，215→245 行）。旧版车载带尾糊进盘缘
    成一团黑「6」、盘粗缘全十字像「圆圈加十字」还压脚；正装裸臂像马甲、领带平头红条（无结无尖）、翻领和外套同色看不见。
    重画：带止左肋 + 金属扣、盘细缘 + 三辐 + 圆毂落下腹、两者留空隙；正装臂内染袖色保留缝线 + 绒毛爪尖、
    领带结 + 带身 + 尖角、亮翻领 + 宽衬衫 V。重打 patch：36 文件 / **6716+ / 95- / 11,526 行 / 623,665 字节**，
    字库仍 261,748 字节。`verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` /
    `git apply: OK (36 sections)` / **`byte-compare: 36/36 identical`**。**已编已刷已称**
    （`Project build complete` / WEXIT=0 / `Hash of data verified.`，只 `app-flash`，分区没动）：
    串口 `选场景 车/亲子/对话 → 换装 scene=1/2/3` 三条 + 四方向单击无回归；face-1.png（带与盘两个分得开的物件）、
    face-3.png（有袖有爪、领带有结有尖、翻领读得出）两张 466×466 实看。
    **没称到**：手指真划/真点（串口注不了触摸）；换装浮现的中间帧（快照 3~4 s 抓不到 0.4 s 过程，靠代码证）。
  - **11-13（车载方向盘换成小汽车，owner「这方向盘怎么变成肚脐眼了，你如果觉得这个元素不好体现换个其他元素也可以啊」）**：
    只改 `avatar/muse_pixel.c`（`draw_vehicle` 的盘块换成侧视小汽车 + 新增 `C_CAR` 车身红，245→249 行）。
    方向盘在 64px 正面姿势（臂在两侧、没手握着）下就是「居中圈 + 毂」= 肚脐，两次都改不好；owner 允许换元素，
    改成车厢梯形顶 + 两车窗 + 横条车身 + 两轮 + 白前灯的横长条汽车（不是中心圆点），安全带保留。
    重打 patch：36 文件 / **6720+ / 95- / 11,530 行 / 624,158 字节**，字库仍 261,748 字节。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**。**已编已刷已称**（`Project build complete` / WEXIT=0 /
    `Hash of data verified.`，只 `app-flash`，分区没动）：串口 `选场景 车/亲子/对话 → 换装 scene=1/2/3` 三条 +
    四方向单击无回归；face-1.png（红汽车 + 安全带，不是肚脐）、face-2.png（玩偶 + 滑滑梯）、face-3.png（正装）
    三张 466×466 实看，加 `C_CAR` 未连累另两场景。**没称到**：手指真划/真点、换装浮现中间帧（同上，靠代码证）。
  - **11-13（车载改成 avatar 坐进红色小车，owner「小红车也太抽象了，能让他坐在小红车里吗」）**：
    只改 `avatar/muse_pixel.c`（`draw_vehicle` 重写 + 新增 `C_GLASS` 挡风玻璃浅蓝，249→284 行）。
    侧视车徽太小太抽象；改成 avatar 坐进一辆红色小车（正面视角）：头露在浅蓝挡风玻璃（宽梯形 + 暗红框 +
    白反光斜条）上方，宽而平的红车身（底部平收不再收成蛋尖）裹住下半身、比 avatar 宽，两只白前灯 +
    中网格栅 + 亮保险杠，底下两只大轮子（r3.2 + 亮轮毂）露出下半，两爪搭车沿；安全带斜挎胸前透过玻璃可见。
    重打 patch：36 文件 / **6755+ / 95- / 11,565 行 / 625,728 字节**，字库仍 261,748 字节。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**。**已编已刷已称**（`Project build complete` / WEXIT=0 /
    `Hash of data verified.`，只 `app-flash`，分区没动）：串口 `选场景 车/亲子/对话 → 换装 scene=1/2/3` 三条 +
    四方向单击无回归；face-1.png（avatar 坐在红色小车里：挡风玻璃 + 安全带 + 两前灯 + 轮子）、
    face-2.png（玩偶 + 滑滑梯）、face-3.png（正装）三张 466×466 实看，另两场景无回归。
    **没称到**：手指真划/真点、换装浮现中间帧（同上，靠代码证）；轮子是深色描在真黑 AMOLED 上对比偏弱，
    靠轮毂亮心 + 车身底沿托出，要 owner 真屏看一眼认不认得出是车。
  - **11-14（外页划动回中心 Avatar，owner「AVATAR 应该是最中间一页…无论在最左边、右边、上面、下面划都会直接跳过中间的 avatar 页到另一个方向的页面」）**：
    真因是 `carpet_page.c` 的 `gesture_settle` 用**绝对**方向→落点映射（不看当前格），从卫星格朝里划就跳到对侧卫星格、
    飞过中心脸。改成中心枢纽：只有脸格（`s_tile==0`）按四方向发散，任何外格横滑/竖滑一律 `nav_to(PG_FACE)` 回中心；
    唯一保留的例外是氛围格右滑仍轮换 clock→gallery→photo（留在氛围不跳中心）。判定引擎（60px 阈值、抬手判横/竖/点/长按）
    未动，只改落点。`carpet_page.c` 1206→1234、`carpet_page.h` 58→63（+`carpet_page_gesture_bench_from()` 声明）、
    `muse_input.c` 410→428（+`>gestfrom` 台架口，`s_bench_nav=false` 从当前格起判不先回脸）。
    重打 patch：36 文件 / **6806+ / 95- / 11,616 行 / 628,394 字节**，字库仍 261,748 字节。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**。**已编已刷已称**（`Project build complete` / WEXIT=0 /
    `Hash of data verified.`，只 `app-flash`，分区没动）：`>gestfrom` 21 步全过 —— 中心脸四方向发散无回归
    （左→设置 / 右→氛围 clock / 下拉→场景环 / 上→功能层 vehicle）；每个外格朝里划都回中心
    （设置格右滑→「外页横滑 → 回中心 Avatar」nav=face、氛围格左滑→face、场景环格上滑→「外页竖滑 → 回中心 Avatar」nav=face、
    功能格下滑→face），朝外划也回 face；氛围格右滑轮换 gallery→photo→clock 留在氛围不跳中心；无「控件上」误触。
    **没称到**：手指真划（串口注不了触摸，`>gestfrom` 走的是和真手指同一条判定路，为代码 + 合成手势证）；
    要 owner 在真屏上从四个外格各朝里划一次肉眼确认回中心。
  - **11-14（P0 两件：钟面升级 + AMOLED 烧屏防护，owner「可以，按你的建议做吧」批的开源借鉴 P0）**：
    **钟面**——`carpet_page.c` 时钟页不再走条目表，整页一块大数字钟面：`build_clock`/`clock_refresh` 专画三行
    （76px 时:分 主角 / 日期 / 下次过境），`FONT_CLOCK 76` + `s_clock` 一路 tiny_ttf，列用 `LV_SIZE_CONTENT`
    让每行按自然行高占位（不套定高 band，避免 76px 行高溢出）。墙钟走 `carpet_link.c` 新增 SNTP
    （`esp_netif_sntp`，ntp.aliyun.com，TZ=CST-8；gate_task 等到网后幂等起、`wait_for_sync=false` 不阻塞拨号阶梯），
    `carpet_link_wallclock()` 读 `time()/localtime_r()`；没同步上诚实回落 `--:--`+「时间同步中」，绝不摆假时间。
    字库子集重跑（补 时/同步 等字）261,748→**267,276 字节**，fork 与仓库两处同拷（sha 525fd2b0…）。
    **烧屏防护**——`muse_ui.c` 两招：① 亮度封顶 `MUSE_BURNIN_MAX_PCT 80`（update_sleep 里 apply 前压，预览/正常都走，
    睡眠 0 不受影响）；② 像素位移整块 `s_tv` 每 30s 在 ≤3px 的 8 位环上挪一格（脸+所有 carpet 页一起动；
    睡眠黑盖 `s_cover` 挂 scr 不跟着挪；translate 是渲染偏移不动 scroll，手势/ goto 照走）。
    台架口 `>burnin`（回读 moves/dx/dy/phase/cap/set/applied）+ `>bright [pct]`（存亮度档以称封顶）。
    重打 patch：36 文件 / **7004+ / 95- / 11,908 行 / 645,153 字节**，字库 **267,276 字节**。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**。**已编已刷已称**（`Project build complete` / IDF_RC=0 /
    `Hash of data verified.`，只 `app-flash`，分区没动）：boot `tiny_ttf 267276 字节 → 28/22/30/76px`；
    `>burnin` 隔 30s 三读：moves 1→2→3、phase 0→1→2、(dx,dy) (0,0)→(3,0)→(3,3) 走 8 位环；
    `>bright 100` 后 `set=100 applied=80`（封顶真压住），`>bright 80` 复原；
    clock.png 实看：76px `--:--` 主角 + 琥珀「时间同步中」+ 低墨「等首帧」+ 紫返回 pill，居中无溢出无豆腐；
    face.png 实看 avatar 无回归（build 循环特判 PG_CLOCK 没连累别的页）。
    **没称到**：联网后真时真日期（台架演示热点没开，boot `no saved wifi network nearby`，SNTP 不起、钟面走回落；
    要 owner 开热点后补称，任务 #59；不为台架验证改板子存的 Wi-Fi，那会动演示 provisioning）；
    像素位移 ±3px 肉眼（截图差 3px 难辨，靠 `>burnin` 累计回读证）。
  - **11-14（P2：avatar 情绪表情接 state frame，owner「继续」批的开源借鉴 P2；不换 m5stack-avatar、保留换装/眨眼/呼吸）**：
    `muse_pixel.h/.c` 新增 `muse_emotion_t` + `muse_pixel_set_emotion()`（setter 与 set_scene 同一路数）；脸段只在
    `mode==IDLE && happy<=0.2` 时按情绪改眼型/嘴型/眉/腮红 —— 说话口型、听的睁眼、想的眉、报警 X 永远优先（摸头也优先）。
    新增 `MOUTH_FROWN`（嘴角向下）与「愁眉」brow=3（内高外低）。映射：happy=眯眼+咧嘴+腮红↑、excited=睁大+扬眉+咧嘴、
    sad=愁眉+撇嘴+腮红↓、worried=愁眉+抿嘴、sleepy=半耷拉眼+抿嘴、thinking=不对称眉+抿嘴、neutral=默认微笑。
    `carpet_link.c` 新增 `emotion_of()`（读帧里 `ui.emotion` 英文键；缺/null/未知落 NEUTRAL，#34「帧里没带就落中性」同坑），
    在 `on_state` 锁内每帧落情绪；台架口 `>emo <name>` + `carpet_link_bench_emotion()`（走同一条 on_state，不手点枚举）。
    眨眼/呼吸/视线/换装一行没动。重打 patch：36 文件 / **7136+ / 98- / 12,073 行 / 652,981 字节**，字库 267,276 不变。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` / **`byte-compare: 36/36 identical`**。
    **已编已刷已称**（IDF_RC=0 / `Hash of data verified.`，只 app-flash、分区没动）：`>emo` 七键回读
    `view.emotion=中性/开心/兴奋/难过/担心/犯困/思考`、`face=0 mode=1`(IDLE)；七张截图逐张实看表情各异且对
    （眯眼咧嘴 / 睁大扬眉 / 愁眉撇嘴 / 愁眉抿嘴 / 半耷拉眼 / 不对称眉 / 默认微笑）；换装三场景无回归
    （红车+安全带 / 薄荷+玩偶滑梯 / 紫+正装领带，均带中性脸）；`anim_a vs anim_b 13100 px differ` 证呼吸/眨眼没冻。
    **没称到**：真 App 经 WebSocket 发情绪帧上脸（台架无热点；`>emo` 走同一条 on_state 但非真链路，待现场补）；
    情绪像素差被呼吸/眨眼相位混淆（基线 anim 差就 ~13k），故以逐张实看为准、不以 diff 数为准。
  - **11-15/16（钟面炫酷化：owner 在四个选项里拍「2 星轨守护」）**：
    `carpet_page.c` +140 行，全 LVGL 程序化画、不引位图/解码器、字库 267,276 不变：
    `build_clock_orbit()` 装饰层 = 28 颗固定种子（LCG）星点 + 夜地球 + 三层轨道环 + 四方位刻度 + 卫星点。
    夜地球第一版用径向渐变，RGB565 上出竖条纹（截图实看发现），改**实心暗盘 `0x062028` + 辉光描边**后干净。
    卫星点 `lv_anim` 0→360、60s、INFINITE，`orbit_sat_anim` 用 `lv_obj_set_pos` 落点（不 align，布局不抢）。
    装饰层挂 tile 下、与时钟列在 `apply()` 同显隐 ⇒ 烧屏防护（`s_tv` 30s 像素位移 + 80% 封顶）自动罩住，零新代码。
    重打 patch：36 文件 / **7343+ / 98- / 12,280 行 / 663,730 字节**。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (36 sections)` /
    **`byte-compare: 36/36 identical`**。
    **已编已刷已称**（IDF_RC=0 / `Hash of data verified.`，只 app-flash、分区没动）：
    不复位连拍两张，卫星点右上→右下 ⇒ 绕轨动画活着；orbit-clock-final.png 实看：干净暗盘无条纹、
    青色轨道环 + 星点 + 76px 白时间 16:27 + 真日期 2026-11-15（SNTP 真时路径顺带复称）+ 返回 pill；
    gallery 截图实看装饰层不漏（只有原有紫主题条目和导航圆点）。
    **没称到**：60s 整圈肉眼（两张快照证位移，整圈靠 `lv_anim` INFINITE 语义）；owner 真屏肉眼炫酷度待他看。
  - **11-16（星轨底图：owner「钟面和 demo 效果不一样，你是复刻还是搬开源，能搬就搬」+「返回按钮很突兀」）**：
    先说实话：上一版星轨是我照 demo 图**程序化复刻**，Round-Clock 里根本没有星轨表盘；但它钟面的**机制**是现成的
    —— `main/assets/default.rgb565`（434,312 B 整屏 RGB565 壁纸图）+ 同板叠加大数字。这轮搬的就是这个机制，
    图换成 owner 挑过的那张 demo 星轨底图（ImageGen 洗掉图上的文字/pill/卫星后烤成 472×472 RGB565、445,568 B，
    每边比 466 多 3px 正好接住烧屏 ±3px 位移；外圈本来黑，裁掉看不出）。
    `carpet_page.c` 净 -51 行：程序化星点/夜地球/三环/刻度删干净，`build_clock_orbit()` = 底图 `lv_image`
    （运行期 `lv_image_dsc_t`，cf=RGB565、stride=944）+ 数字/日期/问候叠加 + 卫星点椭圆轨道（rx193/ry178，
    从底图四向亮度扫描量出来：R418/L420/D387，上方 263 是夜地球辉光不是环）；钟面页返回药丸撤掉
    （别的内页留着）。素材进 `EMBED_FILES`（和字库同一条路），存底副本 `firmware/screen/muse/bg/`。
    重打 patch：**37 文件 / 7296+ / 98- / 13,751 行 / 763,615 字节**。
    `verify_carpet_patch.py` 全新 scratch：`baseline copies restored: 20` / `git apply: OK (37 sections)` /
    **`byte-compare: 37/37 identical`**。
    **已编已刷已称**（IDF_RC=0 / `Hash of data verified.`，app 镜像 0x3b1000 = 3,870,720 B / 4M 槽余 323,584（8%））：
    真板截图实看 orbit-bg-1/2.png —— 底图干净无渐变竖条纹、无返回 pill、离线三档诚实回退都在；
    两张不复位快照卫星右上→右中且落点回代 (189/193)²+(38/178)²≈1.0 ⇒ 绕轨动画活着、贴的是画出来的环；
    `>page face` 截图实看脸页不漏底图（装饰层和时钟列同显隐）。
    **没称到**：owner 真屏肉眼对 demo 的满意度；备用板（B1:71:C0）也刷了同一版但没单独截图验。
  - **11-16（B §1 守护灯点屏侧渲染，owner「你先把屏侧代码可以做的先做完」；App 侧事件帧早已实装）**：
    屏侧第一次接 `on_event`（去重/ack/过期过滤是 screen_link 组件的既有契约，不用重做）：守护类事件
    （sos_* / fence_* / sentinel_motion / downlink_msg）记一条未读、Avatar 头顶点亮 12px 琥珀点；
    信息帧（link_switched / sat_visible / track_reset）只留日志 —— **不假造**。点 Avatar：
    `carpet_link_event_broadcast()` 把那句交 `face_offer()` 当答句念（句子对齐 App 日志口径），
    念完 hold 到期自动 `carpet_mic_talk_request()` 进对话；正念着别人的半句时不挤、灯留着。
    `carpet_page_build()` 多收 `face_tile` 只为挂这枚点，脸那格其余仍一个字不改。台架口 `>event <kind>` / `>event` / `>event clear`。
    重打 patch：**37 文件 / 7521+ / 98- / 13,976 行 / 774,614 字节**，`verify_carpet_patch.py`
    `git apply: OK (37 sections)` / **`byte-compare: 37/37 identical`**。
    **已编已刷已称**（IDF_RC=0 / `Hash of data verified.`，app 镜像 0x3c1000 = 3,936,256 B / 4M 槽余 258,048（6%））：
    `>event fence_exit` ⇒ `@evt unread=1 talk=0 id=evt-bench-1 text=已越界学校，距边界120米`；
    `>page face` 截图实看琥珀点正落 Avatar 头顶（x≈233、y≈90，帽子尖上方，不压状态文字）；
    `>event clear` 后同页截图无点（不假造）；`>gest tap` ⇒ `face page 0/33: 已越界学校，距边界120米` +
    `点 Avatar → 先念守护事件，念完自动进对话` + 8.5 秒后 `evt 播报完 → 进对话`；
    `>event link_switched` ⇒ `非守护类，不点灯`；`sos_triggered`/`downlink_msg` 两句都对；
    占用挡道：`>say` 长句念到一半点 Avatar ⇒ `face 正念半句，事件先不播报` 且未读不清、当场回落直接进对话。
    **没称到**：真 App 经 WS 发来 `event` 帧那一趟（台架注入走的是同一条 `on_event`，帧本身没从真链路进过 ——
    演示手机热点一开补称，并入 #8/#13 那一趟）；灯点在真玻璃上的观感尺寸（截图已看，owner 肉眼未看）。
  - **11-17（句间空档「停嘴留账」，owner 2026-11-16 四条里的第 4 条屏侧那一半）**：
    §4 长答按句分段念之后，`carpet_audio.c` 的"放完"和"断了 1.5 秒"两处原来是 `reset_locked()` ——
    把 turn/expect_seq 整轮记忆一起抹掉，而 App 的第二句是**同一个 turn_id、接着数的 seq、更大的整轮 total**
    （`ScreenVoice` 的 `nextSeq/turnBytes` 跨句记账），于是第二句撞上归零的账被"seq 不连续"整段丢。
    改成 `pause_locked()`：只停嘴（`s_live=false`）、不清账；换轮由 feed() 的 turn_id 不匹配去 reset，
    乱序/超长这类真坏掉的账照旧整段丢。配套 `carpet_mic.c` 起轮那句 abort 改成**无条件**
    （空档里 live 恰好是假，光凭它放行会把上一句的后半录进新一轮）。新增台架口 `>audgap`：
    同 turn 两句、中间真空 3 秒（越过判死线）、total 换整轮累计 —— 和手机发出的账本一模一样。
    **已编已刷已称**（IDF_RC=0 / `Hash of data verified.`，app 镜像 0x3c1000 = 3,936,256 B / 4M 槽余 258,048（6%），和上一版逐字节同尺寸）：
    `>audgap` 原始回读 `@audgap 第一句 25 块喂完（64000 字节）……` → `@audio 放完 64000 字节 / 2.0 秒` →
    `@audgap 第二句也接上了（19 块），一共喂到 112000/112000 字节` → `@audio at 96000/112000 level 0.93` →
    `@audio 放完 112000 字节 / 3.5 秒`（96,000 那行就是"空档之后还在放"本身）；
    同一条不复位连接里 `>carpet` 两读 `@audio turn=audgap wrote=112000 total=112000 played=112000 live=0 frames=44 drops=0 last=- gaps=0 gap_ms=0`；
    回归 `>audtest 4` 同连接 `frames=94 drops=0 gaps=0`（94 = 两轮的块数累加，跨轮换 turn 没误判）。
    重打 patch：**37 文件 / 7641+ / 98- / 14,096 行 / 781,357 字节**，`verify_carpet_patch.py`
    `git apply: OK (37 sections)` / **`byte-compare: 37/37 identical`**。
    **没称到**：真 App→屏那一句多句长答真机出声全程（#17 那一趟一起做，热点当时开着、`linked=1` 都真）；
    断流后"留账续放"听感有没有蹦字 —— 台架的断是干净的整句间断，真链路半句中间断没称过。
  - **11-18（B §5 相册屏侧实装，owner「现在APP上发的图片我在圆屏上怎么看呢」；App 推图通道 b56662b 早已落地）**：
    `photo_chunk` 接收（`carpet_photo.c`：拼张→3 槽 PSRAM 环、显示中钉住、断档整张丢、断线只清拼装不清环）
    + LVGL 自带 TJPGD 解码（不引第三方库）+ 相册页 8 秒轮播。两个配置坑当场称到：
    ① `CONFIG_LV_FS_MEMFS_LETTER=0` ⇒ `#error "Invalid drive letter"` 编译失败（外层脚本 exit 0 撒谎，日志里 IDF_RC=2 才是真），改 77('M')；
    ② 上游板级把 .text/.rodata 搬进 PSRAM 执行（XIP 三条），`psram_free` 只剩 132K —— 关掉三条后 ~5.9-6.0MB（音频 2MB 缓冲占上后 ~3.86M）。
    **一个真 bug 已修已复称（#77）**：相册页 TJPGD 解码+绘制链把 lvgl 任务默认 8KB 栈边际溢过 ——
    连续录音抓到 `***ERROR*** A stack overflow in task lvgl has been detected`、rst=0xc，addr2line 落
    `lv_draw_sw_blend_color_to_rgb565_swapped`；board 文件 `#if CONFIG_LV_USE_TJPGD` 抬到 12KB，
    实测峰值 9,556 B（> 8,192 就是溢出本身），修后水位「最少剩 2,732 字节」跨多轮轮播+截图+手势全程不变。
    **已编已刷已称**（IDF_RC=0 / `Hash of data verified.`，app 镜像 0x3c1000 = 3,936,256 B / 4M 槽余 258,048（6%））：
    `>phototest`（走线上同一条 on_chunk）`@photo 收齐 album=bench-5 16125 字节`、466×466 截图实看真像素（日落/PHOTO TEST）；
    醒屏轮播 8.1-8.2s 准点切换（#2→#1→#2→#1、#3→#1→#2）；连喂 4 张环淘汰 3/3 且钉住槽被保护；全程 `drops=0`；
    音频回归 `played=128000/128000 frames=50 drops=0 gaps=0 gap_ms=0`；
    手势回归（醒屏一条连接）：相册页 `>gestfrom left/up/down/tap` 全回 `nav=face`、`right`→`nav=clock`（氛围格轮换例外，照 11-14 规矩）、
    脸格扇出 `>gest left`→picker、`>gest up`→vehicle。**先前「>gest 不翻页」不是回归**：屏在自动熄屏里，
    `drag_timer` 第一道 `muse_ui_dark()` 把手势全拦了 —— 醒屏重测全过。
    重打 patch：**41 文件 / 8238+ / 98- / 15,176 行 / 839,710 字节**，`verify_carpet_patch.py`
    `git apply: OK (41 sections)` / **`byte-compare: 41/41 identical`**。
    owner 真屏肉眼观感。
  - 2026-12-05（晚）**P0 四问题①手势整改**（owner 实测圆屏报「任一划动都回到 avatar 页」）——
    中心枢纽路由撤：`G_SWIPE_X/G_SWIPE_Y` 外页分支改不动作（唯一例外氛围格右滑仍 时钟↔相册 轮换）、
    外页点空 `G_TAP` 回脸兜底删，长按（≥800ms 且位移 <HOLD_MAX_MOVE_PX=SC(24)）成唯一显式主页手势
    （SCREEN-UX-FIX §4「长按空转」待拍板项就此落定）；`>gest hold` / `>gestfrom hold` 台架钩子；
    按下日志加「在控件=%d」三判一字段。详见 `carpet-sat-demo/docs/SCREEN-P0-2026-12-05.md`。
    重打 patch：**49 文件 / 12,078+ / 163- / 19,531 行 / 1,061,144 字节**，`verify_carpet_patch.py`
    `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**。
    实机手势矩阵与四问题复验 → **12-06 已补称，见下一条**。
  - 2026-12-06 **SOS 冻结闸豁免占位「—」+ 四问题台架矩阵补称** ——
    手势矩阵全绿后跑 `>navtest`/`>phototest` 自检，抓到新 bug：`>navtest` 之后外页长按被
    `SOS 进行中（—），四手势冻结` 误挡。根因：冻结闸 `st.sos[0] && strcmp(st.sos,"正常")!=0`
    把占位符 `"—"` 当进行中，而 `"—"` 是 `carpet_link.c` `kv_lookup` 的「这一帧没带 sos/级别不认识」
    默认值，`on_state()` **整帧替换** `s_state` —— App 发导航这类不带 sos 的局部 state 帧
    （台架 `>navtest`/`>emo`/`>maint` 同路）就把 sos 打成 `"—"`，长按回主页随即失效。
    **不是台架专属，是真实链路 bug**。修：`carpet_page.c` 冻结闸与状态页 `field_color`
    （F_SOS 占位误上强调色，同源）都豁免 `"—"`；`待命/待发送/已发出/已确认` 照旧冻结。
    编译 FEXIT=0（全量重编，reconfigure 重算依赖锁）、bin Dec 6 13:17、刷机 COM8
    Hash verified / AEXIT=0（flash603.log 尾段 4,132,864B）。回归三条（`>emo neutral`
    局部帧→`>dot 2`→长按 → `长按 → 回中心 Avatar` + `@page now=face`（旧固件此处被误挡）；
    `>sos pending`→`SOS 进行中（待发送），四手势冻结` 页留 vehicle（真 SOS 不放漏）；
    `>sos normal`→长按回 face（解冻））。第一轮固件台架手势矩阵（`>dot 2`→vehicle 后
    `>gestfrom left/up/tap` 全不动作、`>gestfrom hold`→face、`>dot 4`→clock 后 right→photo 轮换、
    photo 页 hold→face、脸格 `>gest hold` 不动、`>click prev/next` 在控件=1、全程无 panic/abort）
    与 P0-3/P0-4 屏侧自证（`>navtest` 130 点全收 crc=eda7 自动跳导航页；`>phototest` 8 块 16125 字节
    收齐=1 帧=8 drops=0 自动跳相册）全绿；旧固件回读 `@nav frames=0`/`@photo 收齐=0` 印证 App 从未发送。
    台架遗留：nav 页 `(200,30)`（顶部带）有可点控件，`>gestfrom hold` 落点被它吃
    （`在控件=1` → 手势让位）—— nav 页长按回主页的真机验证要在地图空白处按；P0-2 按钮真手指点验、
    真玻璃划动手感仍待 owner。重打 patch：**49 文件 / 12,081+ / 163- / 19,534 行 / 1,061,534 字节**，
    `verify_carpet_patch.py` `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**。
    详见 `carpet-sat-demo/docs/SCREEN-P0-2026-12-05.md`（12-06 回填）。
  - 2026-12-06（晚）**第二轮手势（下滑=回主页）**（用户实测最新 APK + 圆屏报「想回 avatar 的时候又滑不回去」）——
    盘查定案：12-05 把外页滑动全关、只留长按，长按不可发现（且落条目卡/按钮上「在控件=1」被控件吃掉——
    机制台架全绿、可发现性为零），用户在跟随前车/绿灯这类页直觉就是往下滑一下。改：`G_SWIPE_Y` 外页分支
    重开下滑=回中心 Avatar（功能层/场景环/氛围通用；设置格豁免——它列表 `LV_DIR_VER` 竖向滚动，
    下滑留给滚动、回主页仍走长按），长按降为冗余路径（设置格唯一手势出口），氛围右滑轮换不动，
    头注语义表同步改写；详见 `carpet-sat-demo/docs/SCREEN-SWIPE-HOME-2026-12-06.md`。
    编译 FEXIT=0、bin Dec 6 21:36（4,132,864B，bin 内四条运行时标记串全 grep 到）、刷机 COM8
    Hash verified / AEXIT=0。台架 `swipe_home_regress.py` 42 步矩阵 **14 断言全 PASS**：
    vehicle/clock/picker/nav 四外页 + SOS 解冻 + 收尾共 6 次「下滑 → 回中心 Avatar」、长按冗余回 face、
    上滑/左滑/点空不动作、氛围右滑 photo↔clock 轮换、`>sos pending` 下滑被
    `SOS 进行中（待发送），四手势冻结` 拦住、`>sos normal` 解冻即通、脸格下拉进 picker/上滑进
    vehicle（跟随前车）/长按不动；16 次按下全程「在控件=0」（含场景环 (40,200) 落空处，
    预判的落卡让位未出现）。重打 patch：**49 文件 / 12,097+ / 163- / 19,550 行 / 1,062,853 字节**，
    `verify_carpet_patch.py` `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**，
    SHA-256 `bb6dd39e1728235b2dc786a9d727566f2afeb97822f0c75d6a51b44654e06b9f`。
    遗留待拍板：设置格可见返回元素、功能层「空间反向滑」双通道（文档 §本轮新待拍板）；
    App 对接口径三条已写入文档（nav schema 照现有契约发 / photo_chunk seq==0 重开断档整张丢 /
    state 帧整帧替换建议带全 sos/nav）。
  - 重打命令（**`components/screen_link` 必须排除**，
  它就是 §3 那条 `cp -r`，进 patch 反而会让对端机器多一份）：
  ```bash
  cd D:/dev/projects/muse-gadget-sdk-main
  git add -N esp32/components/muse/carpet esp32/devices/sdkconfig.carpet \
      esp32/components/muse/boards/board_spotpear_s3_18.c esp32/devices/sdkconfig.muse-spotpear-s3-18 \
      esp32/avatar/muse_pixel_sprites.h
  git diff --binary cdc169d -- esp32/components/muse esp32/devices/sdkconfig.carpet \
      esp32/devices/sdkconfig.muse-spotpear-s3-18 esp32/main \
      esp32/partitions_muse.csv esp32/avatar/muse_pixel.c esp32/avatar/muse_pixel_sprites.h \
      > D:/dev/projects/carpet-sat-demo/firmware/screen/muse/muse-carpet.patch
  git reset -q esp32/components/muse/carpet esp32/devices/sdkconfig.carpet \
      esp32/components/muse/boards/board_spotpear_s3_18.c esp32/devices/sdkconfig.muse-spotpear-s3-18 \
      esp32/avatar/muse_pixel_sprites.h   # 别让状态多个暂存
  ```
  **`boards/board_spotpear_s3_18.c` + `devices/sdkconfig.muse-spotpear-s3-18` 是 11-20 这轮（Spotpear 新板）加进路径清单的**：
  板级文件在 `boards/` 下、设备档在 `devices/` 下，都不在 `esp32/components/muse/carpet` 里。
  漏了它们，Kconfig 那一档和 CMake 的 srcs 引用会进补丁、板级实现却没进 ⇒ 对端机器 configure/编译直接失败。
  和 partitions/muse_pixel 那两条同一个坑。`esp32/avatar/muse_pixel_sprites.h` 是小墨五态烘焙图，
也必须进 add/diff/reset 三处路径清单；漏了它 `muse_pixel.c` 会因缺头文件编译失败。
  **`esp32/partitions_muse.csv` 是 11-12 这轮加进路径清单的**：它在 `esp32/` 根下，
  不在原来那三个路径里，漏了它补丁就少一行 `model` 分区 ⇒ 对端机器全片刷也没有模型，
  唤醒词永远 `ready=0`，而编译刷机全都"成功"。
  **`esp32/avatar/muse_pixel.c` 是 11-13 这轮（B §3 换装）加进路径清单的**：它在 `esp32/avatar/` 下，
  不在 `esp32/components/muse` 里。漏了它，`muse_pixel.h` 的声明（在 components/muse 里）会进补丁、
  `muse_pixel_set_scene()` 的实现却没进 ⇒ 对端机器编译直接 undefined reference。和 partitions 那条同一个坑。
  `esp32/components/screen_link/` **不在 patch 里** —— 它就是把本仓库
  `firmware/screen/components/screen_link/` 整目录复制过去，只换一个 `CMakeLists.txt`（原因见 §4），
  复制命令在 §3。
  **2026-12-05 血泪：重打永远照上面这份命令抄，路径清单一个都别省** —— 那轮图省事用了不带路径清单的
  `git add -N` + 不带 pathspec 的 `git diff --binary`，树上恰好还留着 `esp32/components/screen_link/`
  那五份 `cp -r` 产物（普通 untracked），被无差别打进补丁：54 节 / 20,915 行，对端 apply 完会多出一份
  screen_link 组件目录。已按上面带 pathspec 的命令重打回 49 节 / 19,517 行并重验
  （`git apply: OK (49 sections)` / `byte-compare: 49/49 identical`）。
  顺带两个坑：① `git reset -q` 之后不带 commit 参数的 `git diff -- <未跟踪文件>` 什么都不显示
  （intent-to-add 被清了），要验某个文件进了补丁没有，从补丁里按 `diff --git` 切段抽行看；
  ② `git diff --numstat cdc169d -- <pathspec>` 只报已跟踪文件的修改，**不含** intent-to-add 的新文件 ——
  头部总数要把新文件的行数手工加上，别拿 numstat 合计当真相。
  - 2026-12-07 **页面栈手势（R2 §D 八拍板全部落地）**：导航模型改页面栈——左滑深入/右滑退回
    （主页←时钟←相册门厅←照片页；照片页右滑不设变体、左滑回时钟=拍板①读法 B）、外页右滑=出栈回主页、
    外页下滑（12-06）/长按（12-05）双双废止，返回只认右滑/返回条；主页左滑让位时钟后原「左滑进设置」迁右滑
    （R2 §C 表主页右滑写「—」，连带迁移已在文档报备）；分组定稿——车载=出行导航/卫星通信/养车顾问/呼救
    （「安全守护」行名落「呼救」）、亲子=聊聊天/英语陪练（卫星/安全撤出亲子，App 镜像 ScreenMirror.kt
    kids 行表要跟改）；场景环 2×2 四卡加第四张「默认」（muse_pixel_set_scene(0)）+ 其他组两 pill
    （自动/周边生活）；脸格色环+徽标（210↔255 慢呼吸防烧屏）；覆盖层过渡方案 B——tileview 仍瞬切、
    动效落目标 tile（`muse_ui_goto_tile_dir`，translate 30% 屏宽+fade 260ms ease-out）；
    `>gestfrom <dir> [x y]` 带起点台架口（nav 页「返回」pill 盖住台架固定起点 (200,30) 的 FAIL① 根因）
    + `>scene=4` 造默认卡。编译 FEXIT=0（bin 4,132,864B）/ 刷机 AEXIT=0 + Hash verified；
    回归 sos_freeze_regress **6/6**、swipe_home_regress **35/35**（矩阵下滑断言随废止改写为「不动作」）。
    重打 patch：**49 文件 / 12,494+ / 164- / 20,050 行 / 1,090,918 字节**，
    `verify_carpet_patch.py` `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**，
    SHA-256 `0cb215499bb05c6744593b2bfa6bd810ef4161b290a12c6db5b063f964f689fd`。
    本轮没做：导航路线图视觉/场景配色重设计（R2 ①清单余项）、TF 持久化（拍板⑥立项另线）、
    新功能行内容与协议（拍板⑧第③阶段）；新待拍板：栈上各页上滑语义（R2 §C 表填了、实施未做）。
    详见 carpet-sat-demo/docs/SCREEN-GESTURE-STACK-2026-12-07.md。
  - 2026-12-07（晚）**UX 四问题整改**（owner 实测圆屏报：主页方向反了/划动逻辑有问题/
    文字大小不一致/场景页三按钮看不懂）——①主页横滑改回 B 原语义（左滑→设置格、右滑→时钟
    固定落时钟；反转引入点=1b1158d，12-07 页面栈轮按 R2 §C 把左滑给了栈链首段，方向感实测反了，
    owner 是拍板人）；氛围左滑栈前进/照片页左滑回时钟/外页右滑回主页/照片页上下滑翻图全保留，
    三处漂移注释（头注/手势段注/s_amb_pg）与时钟页「右滑看」文案一并清（改「左滑看」）；
    ②手势判定盘点无新增不符，不符全在指路文字与注释；③设置页中文上 carpet 档：
    `carpet_page_zh_font(bool)` 惰性开 22/28 tiny_ttf（同一份子集+16px 位图 fallback，
    NULL 落回原路径），page_font 中文/后填文本两分支接入（标题位按原始 unscii_16 判），
    muse_font_subset.py 支持多路径扫描并把 muse_settings_ui.c 字面量中文纳进字表
    （子集 291,120→298,572B，占 app 分区余量 28%），值位 max_width 130→110 让位 22px 行名
    （行名区 124→144px，最长行名「让手机能搜到」六字装得下），carpet_lang_zh.c 行宽预算注释同步；
    ④三按钮说明行默认文案「手机显示 —」→「下面的按钮换手机上的卡片」（按钮字面保持四字，
    R2 §A3.2 说明行方案落地）。muse_menu 弹层 16px 未动（待拍板）。
    详见 carpet-sat-demo/docs/SCREEN-UX-FIX-2026-12-07.md。
  - 2026-12-08 **车载/亲子页底三按钮+说明行拍板删除**（owner 拍板：场景页底部「上一张/下一张/恢复自动」
    三按钮直接删，12-07 加的说明行「下面的按钮换手机上的卡片」一并删——屏侧不再有这类控件，
    切卡回归手机单侧决定；App 侧只是 card_next/card_auto 的接收方，不动）。
    落地：`build_card_bar`/`do_btn`/`on_btn_clicked` 整删、`BTN_W` 宏清；PF_CARD_BAR 副行只剩
    「手机显示：X」状态镜像兼 poke 回执位（apply 每帧刷、note_text 回执优先，原样保留）；
    `>click` 台架口只认 poke/detail（prev/next/auto 解析处回
    「@click 只认 poke / detail（prev/next/auto 已随三按钮废止 2026-12-08）」）；详情屏「戳一下」保留；
    协议层 `CMD_NAMES` 的 card_next/card_auto/poke 名字与 SchemaDriftTest 口径一字未改——屏侧只是不再发送，
    cmd_task 的 args(dir) 构造保留（协议机制）。编译 IDF_RC=0（bin 4,132,864B，与删前同尺寸——净删
    ~2KB 代码 4KB 页对齐后未变；bin 内 grep：说明句 0 处 / 新台架口提示 1 处 / card_next 协议名 1 处；
    app 槽 4,194,304B 余 61,440B=1.46%），刷机 COM8 Hash verified / 退出码 0。
    回归 `swipe_home_regress.py` **35/35 全 PASS**（页面栈八拍板矩阵 + SOS 冻结/解冻 + 场景环四卡 +
    photo 翻图收尾，0 失败）、`sos_freeze_regress.py` **6/6 全 PASS**；`>click prev`/`>click next`
    当场回废止提示、`>click poke` 走真点击同一条路（`send poke: ESP_FAIL` = 台架无手机断链预期）。
    实拍 vehicle/kids（`shot_delbtn.py`，11/12 两张 + serial 留档）：页底原三按钮区**空白**，
    只剩一行居中副行（「手机显示：—」），与删前 `03_vehicle.png` 同口径 ASCII 对照确认。
    重打 patch（上一版 20,050 行 / 12,494+ / SHA `0cb215499…` 是 12-07（晚）四问题整改那轮的口径，
    commit 4f13ae3）：
    **49 文件 / 12,456+ / 164- / 20,012 行 / 1,089,411 字节**，`verify_carpet_patch.py`
    `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**，
    SHA-256 `14d0aa2c2ca7c0e8b1e04afb3129c5dd070e2f4ab7d5d945b237a1407ff65c4c`。
  - 2026-12-10（晚）**音量下行 handler + 小羊肖恩海报开机画面**（12:11 用户投诉最后一环：手机音量键无效；
    开机画面 owner 要求用肖恩海报——flash 表尾放独立分区，不占 app 槽）——
    ①音量：carpet 侧 `audio_volume` handler 收 `{"pct":0~100}` → `muse_settings_set_volume(pct)`，
    与 APP 1.29.51 协议（CommandType.audio_volume）对齐；台架四档 `>cmdtest audio_volume {"pct":N}`
    每档「下行音量：N%」echo + `@linkbench ok=1` + `@audio cfg spk_on=1 vol=N` 回读逐档吻合
    （100/60/30/0）、放音 verdict ESP_OK；听感（出声/静音）串口测不了，待现场耳朵复核。
    ②开机画面：`partitions_muse.csv` 表尾挂 `logo` 分区（data/spiffs，0xB22000/0x80000=512KB，
    表尾还剩 ~4.4MB，NVS 等原条目未动）；`carpet_page.c` splash 块——boot 时
    `esp_partition_read` 一次进 PSRAM（434,312B）→ `lv_layer_top` 上 `lv_image` 铺满 466×466
    （小端 RGB565，dsc 带 magic/stride）→ 停 3000ms → 400ms 淡出（opa COVER→TRANSP）→
    delete+free；非 CLICKABLE 手势穿透；guard：已上屏/无分区/分区过小/非 466 屏一律跳过（纯装饰）。
    blob `carpet_splash.rgb565` 是二进制**不入 patch**，作 flash 附件交付（D:/dev/tmp/），
    新刷机链 `flash_carpet10.cmd`：先 esptool 写分区表+blob → `ESPTOOL_RC` 守卫 → `idf.py app-flash`。
    编译 IDF_RC=0（bin 4,132,864B，Dec 10 21:05——splash 走独立分区不占 app 槽，余量 1.46% 不变；
    bin 内运行时标记串 `splash:`/`下行音量`/`audio_volume` 全 grep 到），刷机 COM8
    ESPTOOL_RC=0（Hash verified ×3，blob 顶部 0xFF 段 esptool 自动跳过=擦除态无损）+ IDF_RC=0。
    新 bin 冒烟 `settings_gesture_regress.py` **8/8 全 PASS**（S2 手势闸/S3 投诉路径/S7 保留全过）。
    splash 实拍（`splash_capture.py`，冻帧+serial 留档）：boot log「splash: 海报 434312 字节上屏，
    停 3000ms 后淡出」复位后 2.38s；冻帧实拍 ASCII 透视=羊体羊毛亮团+双眼+底部片名行，与 blob 预览吻合
    （按键须延迟 ~1.2s：「splash:」行打的是对象建好，首帧渲染在下一个 LVGL tick）；淡出后实拍=Muse
    本脸无片名行=delete+free 干净。卡顿定性（口径同 12-09/12-10 权威对比）：SOS 动画像 band avg
    7004us vs 6934us、per-KB 85 vs 84us、refresh 16.7ms=60Hz 满节拍、撕裂 0 vs 1 每千 band——
    本次固件与上午全绿固件完全同级、无性能退化，卡顿感来自 TE 防撕裂等待+全帧重绘的机制成本（老问题）。
    重打 patch（`rebuild_carpet_patch.py` PATHS 补 `muse_chat.c`/`muse_settings_ui.h` 两条，
    对齐 README 手工命令的 49 sections 口径；上一版 14d0aa2c… 是 12-08 口径，commit 7334bbb）：
    **49 文件 / 12,706+ / 164- / 20,262 行 / 1,103,076 字节**，`verify_carpet_patch.py`
    `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**，
    SHA-256 `e73580d226393887ff3f505421212d618d271c41847a30be68e6cb22babaff3c`。
  - 2026-12-11 **评审 #11「只讲一个字就断」根因修复 + 双音色判定**（APP 1.29.51 长故事现场：
    除小艺外另一声音同讲、故事只念一句即断）——根因链闭环：故事按句推流（同 turn_id 跨句续
    seq、total 换整轮累计），句间空档走「停嘴留账」；此时任何**非打断开麦**（VAD 窗口空档误判
    /唤醒词，汇到 `carpet_mic_begin` → `carpet_audio_begin_uplink`）的无条件 `reset_locked()`
    把故事账清零，APP 按整轮续发的下一句 seq≠0 被 `feed()` 判「seq 不连续」整段丢——故事
    永久哑，听感即「只讲一个字就断」（muse_voice.c:466 作者注释早知此坑）。修复：
    `begin_uplink` 改**条件化** `if (interrupt) reset_locked();`——非打断进到的必然是空档
    （live 已拒），账留着等续号；换 turn_id 由 feed 换轮 reset 兜、断链由 carpet_link 的
    abort 兜。复核发现「无条件删 reset」有坑：播放中按键/点脸 barge-in（interrupt=true）
    松手后 `end_uplink` 的 `wrote>played → s_live=true` 会**续播被打断的句子**，与 APP 新
    turn 撞成真双声——打断位保留清账原语义。台架新 `>audgapmic [turn_id]`（第一句 25 块→
    等放完进空档→照 `carpet_mic_begin` 账面姿势开麦 300ms→续号第二句，自带判定行）：
    修前固件（B1 存档 bin）复现「第二句被拒（seq 不连续）」drops=2、账清 turn=-；`>audgap`
    基线（空档不开麦）接上 played≈112000——对照锁定根因在开麦不在空档。修复固件（B2）：
    `>audgapmic` 第二句接上放完 112000 字节 drops=0、`>audgap` 回归 drops=0、播放中 barge-in
    （`>audtest 3` 播放中 `>mictest 2`）旧账取消+松手不续播 drops=0——验证五连全绿。
    双音色判定：设备侧 `muse_audio_write` 单路无混音，写方全枚举=故事/探测音/孵蛋回话/Muse
    实时云通话（本构建 sdkconfig `# CONFIG_MUSE_REALTIME_VOICE is not set` 未编译）/MP3 台架，
    设备内持续双声组合只有 故事×孵蛋回话；头号嫌疑=APP 侧双流推叠（现场判定实验：故事播放中
    定期 `>carpet` 看 @audio turn= 是否翻转）。编译两轮 IDF_RC=0（B1 bin 存档
    D:/dev/tmp/muse-gadget_b1_benchonly.bin、B2 4,132,864B 余 1.46% 不变）、刷机 Hash verified。
    重打 patch：**49 文件 / 12,809+ / 164- / 20,365 行 / 1,109,292 字节**，`verify_carpet_patch.py`
    `git apply: OK (49 sections)` / **`byte-compare: 49/49 identical`**，
    SHA-256 `067c25921b9b4645d782a5d19a54e3f18cbaa8e8a8e99d04bb8613e3ad3e13b6`。
  - 2026-12-11 晚 **评审 #11 复测仍断的第二条根因（K4 断链清账）修复**（B2 修复固件现场复测
    「圆屏音量开到最大，依旧没有语音，好像就讲了第一个字就断」；圆屏未换=台架 COM8 同一台）：
    `carpet_link.c` 的 `on_disconnected`（ws 闪断/换网）**无条件** `carpet_audio_abort("链路断了")`
    清账（注释明说是故意的：防重连后新答句撞旧缓冲——对对话合理、对跨句续号的长故事致命）；
    台架 wifi 下 ws 常态 down（陈旧目标 ws://10.50.174.165:8443 不可达，live_watch.log 41 分钟
    全程 hb 无音频），链路是最脆一环——首块播出 ~1s 内 ws 闪断 → abort 清账（s_wrote=0、
    expect_seq=0）→ APP 重连按整轮续发同 turn 下一句 seq=25 撞 0 → `feed()` 判「seq 不连续」
    整段丢 → 后续句全拒，故事永久哑。与 #11 句间隙开麦清账**同症状、不同触发口**。修复：
    `feed()` seq 校验处加**空账容忍**——`s_wrote==0`（abort/drop 后，此时 expect_seq 必为 0）
    容忍 seq 前跳，`s_expect_seq=seq` 当作重连续播起点（丢掉的头几句找不回，但这不是哑）；
    账活着（s_wrote>0：正在放/停嘴留账/等续流）仍 strict 整段丢。覆盖 APP 重连续发/重启
    seq=0/换新 turn（原有换轮 reset 兜）全部行为。台架新 `>audabort [turn_id]`（第一句 25 块
    →等真开口一两拍（=「第一个字」的量）→ `carpet_audio_abort`（on_disconnected 原姿势）
    →300ms 模拟重连→同 turn 续号第二句，自带判定行）：B3 修复固件「续号接上了
    played=29440/112000 live=1 level=0.93」；`>audgapmic` 回归「第二句接上了
    played=112000/112000 放完」、`>audgap` 基线放完——三连全绿（audhold/audpre 复核不受
    影响：都是 abort 后从 seq=0 重喂走不到新分支）。dump 里 `drops=1 last=断了 1.5 秒没新块
    （停嘴留账）` 是模拟喂完就停的产物（total=112000 永不 complete；现场 APP 会继续发下一句
    不触发）。编译 IDF_RC=0（B3 bin 存档 D:/dev/tmp/muse-gadget_b3_audabort.bin 4,132,864B
    余 1.46% 不变）、刷机 Hash verified。重打 patch：**49 文件 / 12,907+ / 164- / 20,463 行 /
    1,111,512 字节**，`verify_carpet_patch.py` `git apply: OK (49 sections)` /
    **`byte-compare: 49/49 identical`**，
    SHA-256 `96d6195d072bf1a6dfb54b74698f4ddd364e0ec95e078b11d9e9990e5eb675d3`。
  - 2026-12-11 晚 **第三条根因（K5 auto-VAD 自听误触发）修复**（K4 修复固件现场复测
    「就听到一句话，后面都变成一个字一个字说了」——症状从彻底哑变碎音，账本坐实）：
    读 RAM 账本 `drops=45`（现场 44 次 underrun）+ `@mic turns=4 peak=689 send_ms=1018`
    （peak=689≈满幅 2%=-34dBFS 处的哨声级，真人说话几千，静音 13——是**屏自己外放的声**，
    用户根本没说话）。链：故事句间空档/underrun 停嘴（audio_live=false）→ muse_voice
    回话窗转 gap 被动听态 → `window_gap_heard()` 自适应门限=floor_db+8.0f（**外放声就是
    floor，自己过自己的门限**）→ 命中 → `talk_to_phone` 开麦上行 ~1s → APP 按 barge-in
    停推故事 → 空料 underrun pause（drops++）→ 恢复放一小截（一个字）→ 又进空档 →
    循环＝「一个字一个字说」；K5 叠 K4（开麦清账）时的旧表现＝整轮哑。修复两件套：
    ① `carpet_audio.c` 新增 `carpet_audio_busy()` ＝ `s_live || (s_turn[0] && s_wrote <
    s_total)`（live 或账没放完＝节目还在：含停嘴留账等续号/上行攒账/断流未收满）；
    ② `muse_voice.c` gap heard 命中后、开麦前查 busy，busy=true 打
    `@window gap speech ignored (program busy)` 清掉本次 VAD 命中不开麦。真插话走
    显式路径（点脸/按键/唤醒词，talk_to_phone 不经此闸）、正常接话（回话 complete 后
    busy=false）不受影响。`window_gap_heard` 全文仅此一处调用，gate 覆盖完整 auto-VAD 面。
    `>audabort` 尾部 busy 三态打印（abort 清账后=0 / 第二句喂完=1 / 留账态保持 1——本台架
    只喂 48000/112000 永不 complete，正是 K5 要保护的状态）、`>audgapmic` 尾部加第四态
    （整轮喂满放完 complete 后回 0）。B5 台架四态实测：audabort「busy=0 → busy=1 →
    续号接上了 played=29440/112000 live=1 → 留账态 busy=1」；audgapmic「第二句接上了
    played=93440/112000 live=1（#11 修复保持）→ busy=0（complete 回 0，auto-VAD 恢复
    可接话）」；audgap 基线放完 112000/112000——三连全绿。编译两轮 IDF_RC=0（B4=K5
    代码落地，B5=bench 文案修正+第四态打印；B5 bin 存档
    D:/dev/tmp/muse-gadget_b5_audbusy.bin 4,132,864B 余 1.46% 不变）、刷机 Hash verified。
    重打 patch：**49 文件 / 12,966+ / 164- / 20,522 行 / 1,119,203 字节**，
    `verify_carpet_patch.py` `git apply: OK (49 sections)` / **`byte-compare: 49/49
    identical`**，SHA-256
    `e8b4fa14e9782d3b420d8c8342cfac8fa36ccaab390e6f4fd7acf939e6e34449`。

  - 2026-12-19（晨）**圆屏 2/3 采样率根修 + OTA 配对中文落库 + v0.1.2 发布版**——
    ①根因与修复：12-18 BLE 内存救急改的 BSP `dma_desc_num = 2` 是 2/3 采样率唯一根因（非时钟）。
    IDF esp_driver_i2s 的 msg_queue 容量 = desc数-1（desc=2 → 容量 1），读写循环以
    「队列空位≤1」判换 desc——容量 1 时每轮迭代必触发，半满描述符被废弃：RX 每 read(1280B)
    消耗 2 个整 desc 线时间（30ms）只交 1280B，有效 10666.7 Hz、丢 25% 样本；TX 同构出陈旧数据。
    此前两轮寄存器探针（I2S0/I2S1/GPIO 矩阵/BBPLL/ES7210/ES8311 全对）与 XTAL 源探针无效
    由此全解：线速一直 16k，坏的是驱动层吞吐；「自检采样率」实为阻塞 I/O 吞吐，对 DMA 配置敏感。
    修 = `dma_desc_num=6, dma_frame_num=80`（320B/desc，muse 320 帧 chunk 恰 4 desc 整块；
    DMA 占用与 2×240 峰值/稳态相同，BLE 挤内存场景同样安全）。上板 COM8 实测
    capture 15971 / playback 16000 Hz（修复前 10655/10657），mic corr 0.99，无 NO_MEM。
    BSP 改动在 muse 树 `esp32/patches/0001-waveshare-bsp-audio-dma-desc-6x80-fix.patch`
    落库跟踪（managed_components 整体 gitignore；muse-carpet.patch 内 BSP 全文件段同步携带修复）。
    ②OTA 配对中文文案（配对卡 4 条 + 全部动态串）随 carpet 快照入库（carpet_lang_zh.c）。
    ③版本 v0.1.2：12-16 测试包已占 v0.1.1（Qoder Sites stable.json latest=v0.1.1），修复版须
    更高过 ota.c 版本闸（semver；999.0.0 老基线设备需 App 侧 force）。
    重打 patch（上一版 49 文件 / 12,966+ / 164- / 20,522 行 / 1,119,203 字节、SHA `e8b4fa14…`
    是 12-17 音频 busy 那轮口径）：**59 文件 / 16,393+ / 193- / 24,212 行 / 1,294,988 字节**，
    `verify_carpet_patch.py` `git apply: OK (62 sections)` / **`byte-compare: 62/62 identical`**，
    SHA-256 `b8a8c4b7ef0fd64b8e7edec517ed7f5f9a919620ff732f4e0b18039db0c88606`。
`CONFIG_MUSE_CARPET_CARDS=n` 时行为与上游逐条等价（圆点偏移公式、`settings` 判定都逐式对过），
所以这一版可以随时退回"就是官方固件"。

## 3. 从零把这版重出来

前提：ESP-IDF **v6.0.1**（Muse 要 6.0；我们原来那套用 5.5.2，两份在这台机器上是共存的，
`D:\dev\esp\6.0.1\esp-idf-v6.0.1`）。Muse 树自己 `.gitignore` 掉了 `build*/`、`managed_components/`、`sdkconfig`。

```bash
# 1) 解 zip 得到上游树，做个 baseline 提交，然后打补丁
git apply muse-carpet.patch                       # 冲突就 git apply -3
#    patch 里带那三份二进制（carpet/carpet_font.ttf、carpet/carpet_clock_bg.rgb565 和 carpet/carpet_photo_test.jpg）。
#    不想打整份补丁、只搬我们的目录时，这三份必须单独拷过去 —— CMakeLists 里那三行 embed
#    指的就是它们，缺了直接 configure 失败：
cp firmware/screen/muse/font/carpet_font.ttf <muse>/esp32/components/muse/carpet/
cp firmware/screen/muse/bg/carpet_clock_bg.rgb565 <muse>/esp32/components/muse/carpet/
cp firmware/screen/muse/bg/photo_test.jpg <muse>/esp32/components/muse/carpet/carpet_photo_test.jpg

# 2) 搬 Screen-Link 客户端组件
cp -r firmware/screen/components/screen_link  <muse>/esp32/components/screen_link
rm <muse>/esp32/components/screen_link/idf_component.yml
#    并用下面 §4 那份 CMakeLists.txt 覆盖它自带的（REQUIRES 写法不一样）
#    【2026-11-11 夜：这一句重新安全了。】前一晚这台机器的 <muse> 树里那份比仓库这份多东西
#    （未同步回仓库的 ws 栈阶梯 + `ws_probe()` 探针），整目录覆盖会把它们抹掉；那一摊现在
#    已经**反向同步回仓库这份**（阶梯留着、2048 那一档删了 —— 见 §16.3 和 §8 那条内存的），
#    两份 `screen_link.c` / `include/screen_link.h` 比过 SAME，`cp -r` 不再是破坏性操作。
#    以后再从工作树改这个组件，记得同步回来，否则这句又会变成"抹掉新东西"。

# 3) 配置 + 编译（四层 defaults：我们的那份排在最后）
idf.py -B build-muse-s3-175-carpet -DIDF_TARGET=esp32s3 \
    -DSDKCONFIG=build-muse-s3-175-carpet/sdkconfig \
    -DSDKCONFIG_DEFAULTS="sdkconfig.defaults;devices/sdkconfig.muse;devices/sdkconfig.muse-waveshare-s3-175;devices/sdkconfig.carpet" \
    reconfigure
idf.py -B build-muse-s3-175-carpet ... build      # 同一串参数，子命令换 build

# 4) 刷机 —— 【2026-11-13 起改了：第一次装这一版必须全片刷】
#    上一版这里写的是"只刷 app 分区，这一版没动分区表，别全片刷"。**那句话现在不成立**：
#    唤醒词往 partitions_muse.csv 尾部加了 model 分区，分区表本身变了，而且 srmodels.bin
#    要写进那个新分区。只 app-flash 的话分区表还是旧的 ⇒ esp_srmodel_init("model") 找不到
#    分区、返回空，唤醒词永远 ready=0，而日志里一句报错都没有。
idf.py -B build-muse-s3-175-carpet ... -p COM8 flash          # 全片：分区表 + app + srmodels.bin
#    全片刷过一次之后，只改代码（没动 CONFIG_SR_WN_* 也没动分区表）就可以回到快的那条：
idf.py -B build-muse-s3-175-carpet ... -p COM8 app-flash
#    判刷对了看两处：esptool 的命令行里要有 `0x822000 .../srmodels/srmodels.bin`，
#    以及每个写入段后面的 `Hash of data verified.`。
#    注意：全片刷会重写分区表，但**不会**擦掉 NVS(0x11000) —— 偏移没动，配网和设置都还在。
```

板子插这台机器时是 **COM8**（就是那颗 USB-Serial-JTAG，同时也是第二控制台）。

**Spotpear 新板（11-20 起）同一套步骤，换三个参数**：build 目录 `build-muse-s3-spotpear-carpet`、
defaults 链第三层换 `devices/sdkconfig.muse-spotpear-s3-18`、串口 **COM9**：
```bash
idf.py -B build-muse-s3-spotpear-carpet -DIDF_TARGET=esp32s3 \
    -DSDKCONFIG=build-muse-s3-spotpear-carpet/sdkconfig \
    -DSDKCONFIG_DEFAULTS="sdkconfig.defaults;devices/sdkconfig.muse;devices/sdkconfig.muse-spotpear-s3-18;devices/sdkconfig.carpet" \
    reconfigure
idf.py -B build-muse-s3-spotpear-carpet ... build
idf.py -B build-muse-s3-spotpear-carpet ... -p COM9 flash      # 第一次同样必须全片（model 分区）
```
这台机器上实际走的是包装脚本 `D:/dev/tmp/build-spotpear.ps1` / `flash-spotpear.ps1`
（日志落 `D:/dev/esp/build-spotpear.log` / `flash-spotpear.log`）。**包装脚本 exit 0 会撒谎**，
判成败看日志里的 `FEXIT=0` + `Project build complete`；刷对了看 5 处 `Hash of data verified` + `FEXIT=0`。
两遍 CMake configure（"Missing kconfig option. Re-run the build process…"）是正常现象不是错。
COM9 那颗桥**不吃 DTR/RTS 复位**（和 COM8 的 USB-Serial-JTAG 不一样），要复位靠 esptool 刷机的默认复位或崩溃自重启。
新板没有 PMU/电池/功放：`>power`/`>diag` 那些读数没有意义；mic 硬件级死（`>micraw` SD toggles=0、
`>micen` 全零，CHIPEN 原理图硬接 3V3），喇叭只有 PCM5100A line-out（3.5mm/CN4），要出声得外接有源音箱 —— 这两条待 owner 拍。

**四个必须照做的步骤，跳了会静默：**
- `reconfigure`：新增 `components/` 目录**不是 ninja 的监视输入**，不 reconfigure 的现象是
  "编译成功"但 `esp-idf/screen_link/` 根本不存在、日志里零句提到它。
- 判成败只看日志里的 `Project build complete`，**别看包装脚本的退出码**
  （`idf.py` 外面套一层 PowerShell/grep 时，`grep -c` 命中 0 就是 exit 1，会把成功的构建报成失败）。
- **唤醒词这一版 `reconfigure` 要联网**：`espressif/esp-sr ==2.4.7` 是托管组件，
  第一次配置时下载到 `managed_components/`。这台机器上还要设 `IDF_GITHUB_ASSETS=dl.espressif.com/github_assets`
  才拉得动它的模型包。下不下来的现象是 configure 阶段就报找不到组件，不是静默。
- **PowerShell 包装脚本必须 `$ErrorActionPreference = 'Continue'`**（不是 `'Stop'`）：
  esp-sr 的 Kconfig 会往 **stderr** 写 NOTE 行，`'Stop'` 把它当成 NativeCommandError，
  整轮在 esptool 启动之前就被杀掉 —— 看着像刷机失败，其实一个字都还没写进板子。

## 4. v6.0.1 的三个坑（都是这轮实测踩出来的，不是文档里读来的）

1. **6.0.1 删掉了公共组件 `json`**，cJSON 改由 managed component `espressif/cjson`（1.7.19~2）提供。
   所以搬进来的那份 `CMakeLists.txt` 里 REQUIRES 必须写**带命名空间**的组件名：
   ```cmake
   idf_component_register(
       SRCS "screen_link.c" "screen_link_redline.c"
       INCLUDE_DIRS "include"
       REQUIRES espressif__esp_websocket_client espressif__cjson esp_timer
   )
   ```
   （原版在 IDF 5.5.2 那边写的是 `json` + `esp_websocket_client`，两份**不共用一个 CMakeLists**。）
2. **顶层把 `esp_websocket_client` 锁在 1.2.3**。组件自带的 `idf_component.yml` 会再声明 `^1.5.0`，
   触发一次依赖重新解析（这台机器连不上组件仓库时是死路），所以那个 yml 直接删了 ——
   `screen_link.c` 用到的 API 在 1.2.3 里逐个 grep 验过，全都有。
3. 每次 reconfigure 都会重跑 component manager、**重新下载 `managed_components/`**（含 LVGL）。
   所以改代码用 `build`，只有加/删组件目录才用 `reconfigure`。

## 5. ★ App 侧要接什么（这一节是给另一台电脑的正文）

### 5.1 板子上现在的样子

三块 tile：面（0,0）、设置（右滑到 1,0）、**车联页（上滑到 0,1）**。开机默认落在**面**那一格
（就是 Muse 那张会听会说的脸），上滑才进场景。

为什么不是左滑：横向那一轴已经被占了 —— 设置页自己的子页**也用横滑**，
`muse_ui_set_swipe_enabled(false)` 就是在子页里把 tile 滑动关掉好让手势归子页；
再挂一块横向 tile 会和它抢同一个轴。竖向原来没有任何竞争者，`LV_DIR_TOP` 是空的。
车联页的 `dir` 只给 `TOP`：从那儿往左右都是"面"的后面，不该能滑过去。

车联格里面是**三层**，都在这块玻璃上自己走完，不需要手机参与（2026-11-04 深夜那一轮改的）：

```
第 1 层 场景选择   五个场景摆成宫格（一行三张、116 的方卡、卡里一颗字 + 场景名）
                  车载 / 亲子 / 数字分身 / 时钟 / 图片播放   （点一张 = 进第 2 层）
第 2 层 场景页     这个场景里现在说什么 + 页底那排按钮 + 每条可点进第 3 层
第 3 层 明细       一条一个字段的大字读数，只回一层
返回有两条：每页左上角那颗「返回」，和**从左边缘向右滑**（≥60 px，阈值还没实测，见 §9.4）
```

第 1 层 2026-11-05 从"五行列表"改成宫格（他点名要"像 app 那样"）。两条值得记的：
卡片里那颗字**用的是场景名的第一个字**（车/亲/分/钟/图），不是图标 —— LVGL 自带那 32 个
FontAwesome 符号里没有汽车、没有人、也没有钟，硬凑只会印出一个对不上号的图；而字取自己名字里
的第一个，子集里一定会有（名字本身就要画）。宫格一行只摆得下三个，所以第二行是
**时钟 + 图片播放**，右边那一格空着 —— 这是手机 app 的流式排法，不是漏摆。
每格一颗色，全部取自 Muse 自己用过的色号（见 §5.6）；图片播放那一格整格压暗，
它这一版没接上，不该长得和其他四格一样能用。
**这一层一个值都不显示**：条目右边跟着帧变会让人以为手机在报这个数，那条红线从列表那版就有。

第 3 层不设"层数上限"这种说法：它是明细，不是新的一屏功能。**图片播放这一版是明着的空页**
（屏上不放假数据，进去只有一句"还没接上 · 不放假数据"），别当已通去讲。

### 5.1b 屏在哪一页，手机怎么知道

第 1、2 层每换一次页，屏就往手机发一条 `command{cmd:"page_report", args:{page:"…"}}`；
第 3 层（明细）**不发**，设置格**不发**。发的是**通报**，不是申请 —— 手机不许因为它改任何东西，
也**不会**把它写回 `state.ui.page` 来命令屏（那个字段是**回声**，屏这边只读不切页）。
断线重连（`hello` 发出去）之后会补报一次当前页，不然手机上那一格要空到下次真翻页。
下行 `dialog{dir:down, action:"kids"}` 会让屏翻到那一页 —— 只翻页，不做别的事。

### 5.2 一条硬的接线规则

`screen_link` 的回调**全在链路任务里跑**。`on_state` 里阻塞超过 10 秒，组件会认为链路死了、
自己断开重连。而 Muse 的 UI 是**拉取式**的：只有一个 LVGL 定时器（`frame_tick` → `update_chrome`，
0.25 秒一档）读状态并做差分上屏，别的任务一律不许碰 LVGL。

所以两边接法只有一种：**回调里只存快照 + 置脏，取值在 tick 里做**。
现成的样板就是 `carpet_link.c`（写）+ `carpet_page.c:carpet_page_tick()`（读），
`set_line()` 里那句 `strcmp` 就是差分——没变就不重画。

### 5.3 每一项分别吃什么、画在哪

字段名都取自 `protocol/screen-link.schema.json`（`state` 那一支），不是我编的：

| 数据 | 来自 | App/服务端现在写了吗 | 屏这边 |
||-|-|-|-|
| 链路 | 有没有收到 `state`（`screen_link_state_gap_s()`）、协商档位 | 有 | **画在第 1 层顶上那句**（没网=等网络、没连=未接入、等首帧、>10 秒=掉线重连、>3 秒=卡 N 秒、否则=已接入。契约号 11-05 起不上屏，只在串口 `linked, contract v2` 那行） |
| 手机画哪张 | `state.ui.card`（`status/sat/dialog/emotion/clock`） | 有 | 画在**带按钮那两页（车载/亲子）的副行**"在画 X"；页底三个按钮请求换的就是它。**时钟页那一条行值也是它**（这一页的功能就是"看手机在画哪张"） |
| 卫星 | `state.sat.phase` + `next_pass_in_s` 倒计时 | 有（`core` 的 `DemoRuntime`/`SimulatedEphemerisSource`） | 有：车载页「卫星」、亲子页「过境」；点条目 = 进第 3 层看明细 |
| 对话 | 独立帧 `dialog{dir, source}` | 有（`ScreenLink.kt` 发 v2 dialog 帧） | 有：车载/亲子各一行「对话」，数字分身页叫「答句」（`source` 契约里不是必填，缺了只写"手机在说"，不补一个念不通的尾巴；5 秒后按约定清空） |
| 呼救 | `state.sos.level / since_ts / attempts / sat_ack`（下行）；上行是 `command{sos_press}` | 有 | 有：车载页「呼救」、亲子页「安全」；**上行还没接**（§5.5，物理入口不能是 BOOT 长按 5 秒） |
| 表情 | `state.ui.emotion`（`neutral/happy/excited/sad/worried/sleepy/thinking/null`） | 有 | 数字分身页「情绪」那一行；**脸本身也在演它**（§5.4，`worried` 那一档的让路规则和琥珀点在 §5.4.1）。`>carpet` 回读里照样有这一行 |

**接线规则已经照 §5.2 落进代码**：`carpet_link.c` 的 `on_state` 只做一次
`cJSON_Duplicate` + 换树（mutex 保护），`carpet_page_tick()` 在 LVGL 任务里取值、做差分。
**契约里的英文枚举一律不直接上屏**：五张中文对照表
（`sat.phase / ui.card / ui.emotion / sos.level / dialog.source`），
认不出的值落"未知"而不是把原样印出去 —— 服务端加一个枚举值，屏上不该冒英文（老固件那条红线 #31）。
`emotion` 是 `null`（= 这一帧不带情绪）时落回**中性**，不是保持上一帧。
整棵 state 树每帧整体换掉，所以"帧里没带的字段还挂着旧值"（老固件的 #34）在这一版是**结构性做不到**的。

事件那边 `ack` 是组件无条件回的（`screen_link.c:370`），不接 `on_event` 也不会让手机端重试风暴。
**11-16 起 `on_event` 已经接上**（B §1 守护灯点：守护类记未读点灯、点 Avatar 先播报再进对话；
信息帧只留日志）—— 但那是灯点和首屏那条带，**不是全屏横幅**：契约里"盖住任何一页"的全屏抢占还没有。

**这些值有一条不看眼睛的验法**：串口发 `>carpet` 会把链路数字、各项当前值、
还有 `sent=N last=<命令名>`（页上按出来的）、`nav=<页名> reported=N last=<页名>`（翻出去的和报出去的）
原样打回来（`carpet_link_dump()`，在 `#if LV_USE_SNAPSHOT` 外面，正式构建里也在）。另一台电脑没有抓屏环境时，
这条就是判据来源，输出长什么样见 §9。

发串口命令**要先发一个裸字符 `w` 把屏叫醒**：Muse 的自动熄屏（默认 120 秒无操作）让
`frame_tick` 在 `update_sleep()` 那里直接 return，而 `carpet_page_tick()` 挂在它后面的
`update_chrome()` 里 —— 屏睡着的时候 `>page kids` 会被收下、`nav` 却不动，看着像翻页坏了。
`>` 那一行**不算按键**，所以它自己不会唤醒屏幕（`w`=醒、`z`=睡，`muse_input.c` 的 `serial_task`）。

### 5.4 表情这一路的真相：7 个情绪要塞进 6 个模式

Muse 的 `muse_mode_t` 是**状态机**，不是情绪表：`BOOT / IDLE / LISTENING / THINKING / SPEAKING / ERROR / OFF`。
脸的动画由 `mode` + `muse_state_set_level(float)`（音量/进度）+ `muse_state_set_caption(fmt, ...)` 三者共同决定，
`muse_state_make_happy()` 是另开的一个一次性动作，不是一个可停留的模式。

建议的映射（**还没上板验过，App 侧改之前先在屏上试**；`source` 的取值就是 schema 里那六个，
没有 `mic`/`ai` 这种写法）：

```
neutral  → MUSE_MODE_IDLE          happy/excited → muse_state_make_happy() + IDLE
thinking → MUSE_MODE_THINKING      worried        → MUSE_MODE_THINKING（先不给 ERROR，ERROR 有报警脸）
sad      → MUSE_MODE_IDLE + 低 level
sleepy   → muse_state_set_asleep(true)（这条会连带熄屏策略，别在展示中途发）
dialog 帧 dir=up   source=asr            → MUSE_MODE_LISTENING
dialog 帧 dir=down source=model|xiaozhi_cloud → MUSE_MODE_SPEAKING
```

契约里那个 `null` 是"这一帧不带情绪"，**必须落回中性而不是保持上一帧**——
这正是本仓库任务 #34（"帧里没带的字段屏上还留着旧值"）在老固件上踩过的同一个坑，
别让它在 Muse 上重演（车联页那一版是整棵树每帧换掉，结构上就挂不住旧值；**脸这边要自己保证**）。

**接脸之前先看清这一条，不然会把主功能砸了**：Muse 自己的语音链路也在写 `mode`
（听到→LISTENING、云端在想→THINKING、TTS 在播→SPEAKING），而 `carpet_page_tick()` 是 0.25 秒一次的轮询。
如果照上面的表无条件写 `muse_state_set_mode()`，**每 0.25 秒就把 Muse 正在播的口型脸拽回中性**，
现象是"会听会说的动画没了"，而且串口一点错都不报。所以接的时候必须同时满足两条：
只在**值真的变了**时写一次，并且**当前 mode 是 SPEAKING/LISTENING 时不写**（让 Muse 那一轮走完）。
什么情况下才该由链路夺走表情的控制权：**AI 答句是从我们自己的服务端进来的、而 Muse 那条云链路没在跑**
（token 没注入或端点指回我们）时。这两种引擎同时开着，谁都不能一直握着脸。

#### 5.4.1 `worried` 这一条 2026-11-06 接上了（#73），三道让路一道不能少

上面那句警告不是抽象的：这条链路的答句**也在写 `mode`**（`face_offer()` 最后一行
`face_set_mode(answer ? SPEAKING : THINKING)`），所以 `worried` 和答句抢的是同一个字段。
拍板的优先序是**答句赢**，实现落在 `carpet_link.c` 的 `on_state()`：

```
帧里 ui.card=maint 且 ui.emotion=worried  →  MUSE_MODE_THINKING（不给 ERROR：那是报警脸）
否则                                       →  MUSE_MODE_IDLE（少了这一条脸会一直"想"下去，#34 那个老坑）
```

三道让路，都在 `s_lock` 里判（`s_face_live` 是 UI 任务写的，出了锁再读就可能抢掉它刚接下的那句）：

1. `s_face_live` 为真不写 —— 语音正在播就把脸换走，**嘴立刻不动**，而口型是这一轮的主功能；
2. 只在当前 mode 是 `IDLE`/`THINKING` 时搬（`face_mode_takeable()`）—— `SPEAKING`/`LISTENING`/`ERROR` 各有各的主人；
3. 判在**解码这一层**：`carpet_state_view_t.maint_worried` 是个布尔，页面只认它。
   让 `carpet_page.c` 去比"养车卡""担心"这种中文串，等于把改措辞的成本摊到排版那边。

这条是每秒一帧判一次，**不是 0.25 秒轮询** —— §5.4 警告的正是轮询那个频率。答句念完之后
hold 到期把脸收回 idle，下一帧 `state`（≤1 秒）再把"担心"补上，所以不需要额外的记账。

**脸被答句占走时那句提醒还剩什么**：场景页「对话」「情绪」两行行首点一枚琥珀色小点
（`carpet_page.c` 的 `make_dot()`，12 px，`COLOR_HUE_AMBER`，不亮时用 `HIDDEN` 所以不占位、版式和没有它时一样）。
串口 `>carpet` 现在多回一个 `maint_worried=0/1`，那是那个布尔本身，不是屏上的中文串 ——
"这一帧到底到没到"要能不看眼睛就称出来。

**`>maint` 是这一条的开发口**（2026-11-07 加，`muse_input.c:950-959` → `carpet_link_bench_maint()`）：
本机造一帧 `ui={card:"maint",emotion:"worried"}`，交的是链路收帧时**同一条** `on_state()`，
所以它称的是那一帧真走得通，不是我另写的一句 if。`>maint off` 造中性帧，专称"搬回 IDLE"那一条。
两条用法：① 空屏发 `>maint` → `>carpet` 应回 `maint_worried=1` 且 `mode` 从 1(idle) 变 3(thinking)；
② 先 `>say 一句长话` 让句子挂在脸上再 `>maint` → `mode` 必须**还是 4(speaking)**（第一道让路），
这时这一条在屏上只剩那枚琥珀点。都不联网、不接模型。
**上板称过了：2026-11-08，COM8，`ELF 4f6f8b4ad`，三条都是串口原文**（11-07 那次没称成是因为板子从设备上掉了，
不是判据有问题）：

```
基线      @carpet face=0 mode=1 …  card=- emotion=- maint_worried=0
空屏      @maint sent=1 view.maint_worried=1 card=养车卡 emotion=担心 face=0 mode=3
挂句子    @carpet face=1 mode=4 at=255/255   ←  >say 那句 255 字节还挂着
句子在时  @maint sent=1 view.maint_worried=1 … face=1 mode=4      ← 第一道让路：没被搬走
>maint off @maint sent=0 view.maint_worried=0 emotion=中性 face=0 mode=1  ← 第三道：搬回 IDLE
```

判据读的是 `carpet_link_state()` 那个视图，和页面上那两枚点、脸上那一个是同一个来源。
**唯一还没称到的是那枚 12px 琥珀点本身**：它只能靠眼睛或抓屏，而抓屏通道要 IP，
这块板那天扫出来 `0 APs found`（`D:\dev\projects\carpet-sat-demo\firmware\screen\HANDOFF.md`
那份 11-08 追加的 §3 记了全部数字和卡在哪）。

### 5.5 屏能往手机发什么（我们自己的 App 要做服务端就得收这些）

`screen_link_send_command(cmd, args)`，`cmd` 只收 schema 里那十个名字，别的当场退回
`ESP_ERR_INVALID_ARG`：`sos_press / sos_cancel / track_pull / set_demo_mode / set_fence /
reboot_ui / card_next / card_auto / poke / page_report`。

- `card_next` 的 `args.dir = ±1`、`poke` 是单击 —— **屏侧发送入口已于 2026-12-08 随页底三按钮拍板删除**
  （车载/亲子页底的 上一张/下一张/恢复自动 三按钮+说明行整删，切卡回归手机单侧决定）；
  `card_next`/`card_auto` 名字仍留在 schema 白名单（协议层不动），只是屏侧不再发；
  `poke` 现在挂在**第 3 层明细页**那颗「戳一下」上（第 2 层的行点了是翻页，不是戳屏 —— 一层只干一件事）。
  屏只发**请求**，服务端不许收到"屏自己挑了张卡"这种东西 —— 屏上不出现 `card_set` 这条命令，
  也永远不要加（`ScreenLink.kt` 里那句"没有 card_set 是故意的"是同一件事）。
- `page_report{page:"…"}` —— **屏在第 1/2 层每换一次页发一条**（第 3 层和设置格不发）。
  这条是**通报**，不是申请：手机端只拿它更新首页那一格和"这句话归哪一页"，
  **不许**反过来靠它决定屏该显示什么。取值必须是 schema 里那七个页名之一，
  和 Kotlin `ScreenPage`、屏侧 `PAGE_NAMES` 由 `SchemaDriftTest` 逐条比着。
- **屏上的点击不直接碰 socket**：点击只往一个四条深的队列里塞一条，发送在
  `carpet_cmd` 任务里做。原因不是洁癖 —— `screen_link_send_command()` 走 websocket，
  链路卡住时它能阻塞接近两秒，而点击回调跑在 LVGL 任务里，一阻塞整块屏就冻在那儿。
- 串口 `>carpet` 现在多回读一行 `@carpet sent=N last=<命令名>`：按了按钮但 `sent` 不动，
  就是点击没吃到（版式/遮挡问题）；`sent` 动了屏上"在画"那一行却不变，是服务端没接或没写回
  `state.ui.card`。这两种坏的修法完全不同，别靠猜。
- 三条都是**请求**：画哪张卡最终仍由服务端写回 `state.ui.card`，所以 SOS 进行中你可以顶掉切卡请求。
- `screen_link_send_dialog_up(text, source, ...)` 已经有了（`turn_id` 形如 `s-<开机随机>-<自增>`，
  跨重启唯一，服务端按它去重）。

**SOS 的物理入口不能是 BOOT 长按 5 秒** —— Muse 把那个组合当成恢复出厂用了。这是这一版必须换掉的老设计。

### 5.6 字号：这一页现在自带一份小字库，别再按 16 px 想

Muse 给的中文只有 **16 px 位图**两档（`muse_font_cjk_16.c` 是 Unifont 1bpp 约 1.2MB flash，
`muse_font_cjk_noto_16.c` 是 Noto Sans SC 4bpp、GB2312 那 6763 字、约 910KB，车联页 select 的是这份）。
位图字体的字号是刻死的，**这一页嫌字小就没有"调大一号"这条路**。

**先分清哪块屏面用哪份字，别为改设置页去重跑子集脚本**（11-13 唤醒词那一格就踩过这个疑问）：
- **只有 `carpet_page.c`（车联页）用下面那份 1143 码位的 `carpet_font.ttf` 子集 + tiny_ttf**（11-21 用 fontTools 实解重读；每次重跑子集都会涨，别信旧数）。
- **设置页和菜单走另一条**：`muse_lang.c` 的 `muse_lang_montserrat()` 把 Montserrat
  14/16/20/28 四档各复制一份、`.fallback` 挂到 `muse_font_cjk_noto_16`（**全量**位图，
  从它的 cmaps 实解出 **7765 个码位** = GB2312 那 6763 字 + ASCII 与标点）。
  所以设置页加中文格子**不需要动字库**，代价是中文只有 16 px 一档。

做法是把老固件那套搬过来了：页面上用 LVGL 的 **tiny_ttf** 现算字号，字库是一份
**只收本页会画的字**的 TTF 子集 —— `carpet/carpet_font.ttf`，283,244 字节（1143 个码位，11-21 实解重读；
154,528/683 是 11-13 那版的旧数），
由 `../tools/muse_font_subset.py` 造：

```bash
# 三个参数：源字体（整片 Noto，这台在 D:/dev/tmp/carpet-noto.ttf）、扫哪个目录、写到哪
D:/dev/python311/python.exe firmware/screen/tools/muse_font_subset.py \
    D:/dev/tmp/carpet-noto.ttf \
    <muse>/esp32/components/muse/carpet \
    D:/dev/tmp/carpet-muse.ttf
# 然后两处都要换：fork 里那份是编译用的，我们仓库这份是别人重编用的
cp D:/dev/tmp/carpet-muse.ttf <muse>/esp32/components/muse/carpet/carpet_font.ttf
cp D:/dev/tmp/carpet-muse.ttf firmware/screen/muse/font/carpet_font.ttf
```

三条规矩：

1. **改了车联页的文案就要重跑这一条**。漏收的字不是豆腐块 —— `fallback` 挂在 16 px 那份全量上，
   表现是**一行里字大小不一**，很好认，但也很容易被当成渲染 bug 去查半天。
2. 那工具是**扫源码里的非 ASCII**，连注释一起扫（所以词表比页面真正画的字多，
   例如 11-13 那版扫到 685 个码位、子集里真的收下 683 个，缺的 `⇒` 和 `・` 只出现在注释和 EXTRA 里、不会上屏）。
   想再压尺寸就得不扫注释，但那会漏掉查表翻出来的中文，别省这一步。
3. 字号阶梯三档：**30 px** 只给宫格那颗字（视觉锚点，不承担读）、**28 px** 页面标题与条目名、
   22 px 值/副行/按钮/场景名。再大就不行了 —— 不是字库的问题，是 466 的圆里塞不下：
   300 宽的一列最高只能 356 px（半宽 150、半径 233 算出来的），实测最满的场景页 338 px。
   宫格那一层不走这条：它是定宽定高的盒子 + 绝对坐标，116 的方卡一行三张，
   每卡的四个角都按半径 233 逐角称过（最紧的一张外角 223 < 233）。
   两处算式都写在 `carpet_page.c` 开头那几行注释里，改尺寸前先复算那里。

`devices/sdkconfig.carpet` 里因此有三条，**第三条不是调优，是压 bug**：

```
CONFIG_LV_USE_TINY_TTF=y
CONFIG_LV_TINY_TTF_CACHE_GLYPH_CNT=64
CONFIG_LV_TINY_TTF_CACHE_KERNING_CNT=0     # 不为 0 会画坏字（LVGL 的跨缓存释放，另一台实拍过）
```

字模缓存落在 PSRAM：Muse 把 LVGL 的分配器接到了 PSRAM（`muse_lv_mem.c`），
所以这三档缓存不会来抢内部 RAM。开机判据就一行：

```
I (2692) carpet_page: tiny_ttf 154528 字节 → 28/22/30px
```

**"内部 RAM"这四个字在这台板子上是硬约束**，2026-11-05 就是它把链路饿死的：Muse 这一版跑起来之后
整块内部 RAM 只剩 12~13K、最大连续块 4K，而 `esp_websocket_client` 那个任务的栈要从内部 RAM
要一整块连续的 —— 我们原来给它 8192，真机上直接 `Error create websocket task`。
处理见 §9.5，别把它当成"调调参数就好了"的事：**新加一个用内部 RAM 的东西之前，先算这一本账**。

镜像尺寸这笔账要盯着：app 分区 4M（0x400000），11-16 守护灯点这一版 `muse-gadget.bin` 是 **3,936,256 字节
（0x3c1000），余 258,048（0x3f000，6%）** —— 星轨底图那版是 3,870,720 / 余 8%（比唤醒词那版 3,346,432 / 余 20%
涨的 524,288 里大头是那份 445,568 底图进 rodata，其余是 11-13~16 几轮代码）；这一轮没有新素材，涨的 65,536
是事件那块的代码和日志串（按页对齐后的量）。**6% 是本产品迄今最薄的一次，
再往 embed 里塞大图前必须先算这一本账。**
—— 这些数是构建日志里 `Smallest app partition` 那一行给的，
别拿 4,194,304 减出来的数当分区大小（分区表留了尾部对齐，减错就得一个假余量）。
字库那份 154,528 是直接从整片 Noto 里裁出来的；**整片子集（2.18MB）这条路是走不通的**，
装不进这个分区，所以才要工具。

### 5.7 答句的声音（契约 v3）：谁放、口型跟谁、翻页跟谁

服务端合成好的 PCM 分块推下来，屏放喇叭。这一节说清三件容易做错的事。

**来向只有一条**：`command{cmd:"audio_chunk", args:{turn_id, seq, total, rate, b64}}`，
`rate` 只认 16000。新开一种 `t` 是错的：组件收到不认识的 `t` 关连接，收到不认识的 `cmd` 只丢那一帧
（`screen_link.c handle_frame()` 那两条分支）—— 音频骑在 `command` 上，没升 v3 的屏才会继续正常看状态。

**缓冲是一条 2MB 的 PSRAM 线性缓冲，不是环形**（11-06 从 512KB 提上来的，`carpet_audio.c` 的
`AUDIO_CAP` 和 core 那份 `AudioChunks.MAX_TOTAL_BYTES` 必须是同一个数，改一处就要改两处）。
故意的：写的人只有链路任务、读的人只有放音任务，
两个头各自朝前走，环形缓冲要多维护一套头尾同步，而这段音频从来不需要回头读。
判据全是"丢整段"，没有"放半段"这一档：`seq` 不等于期望、`total` 超容量、单块超 2560 字节、
写爆缓冲 → 整段丢掉并记 `drops`；`turn_id` 变了 → 清缓冲重来；链路断了 → `carpet_audio_abort`。
**文字答句走 `dialog` 那一帧，跟这里没有任何依赖** —— 语音失败最多是没声音，扣不下答句。

**口型跟的是真能量**：v3 之前那条 `0.22/0.72` 来回toggle 是"看着像在说话"的唯一来源，
它现在只在**这一轮没有音频**时才用（别把没声音那一路也弄成没嘴）。有音频在放时
每 20ms 写一次 `muse_state_set_level(muse_audio_level())`，那是真 RMS。
§5.4 那两条约束（值真变了才写、Muse 自己的 SPEAKING 不抢）一条没放松。

**翻页跟的是播放位置**，不是墙钟：带子上那一页显示到第几个字 = `len × played / total`。
`FACE_HOLD`（6 秒）在有音频时只随播放延长、播完就收 —— 上一轮踩过的坑是"hold 被一直往后推，
带子永远不收回"，这一版靠"延长有上限且只在 live 时延长"挡住。锁的顺序是 `s_lock` → `carpet_audio` 那一把，
反过来的地方没有。

**两条回读**（`>carpet` 都会打）：
```
@carpet screen=466x466 round=1 touch=1 ppi=372      ← hello.screen 报的那一项，服务端排版用
@audio turn=… wrote=… total=… played=… live=… level=… frames=… drops=… last=…
```
`>audtest 3` 不联网造一段 440Hz「音节+静音」，专证三件事：节拍（`@audio at …/…` 每秒往前挪）、
口型（`level` 不是一常数）、分页（字跟着声音走）。

**这一节还差的**：上板。判据三条 —— `@audio at` 那行每秒动、`level` 随音节起伏、
**`drops` 的增量为 0**。为什么是增量不是绝对值：`drops` 是 `drop_locked()`
（`carpet_audio.c:90-95`）在锁里 `++` 的**开机以来累计计数**，只有复位才归零 ——
一块开了几小时的板子上它必然非 0，把判据写成"等于 0"永远过不了，而过不了的时候人第一反应
是去怀疑链路，其实那只是历史。要么重启之后称，要么称一段前后各读一次 `>carpet` 比差值。
PC 那半已经在真链路上称过（彩排台 `--voice` + `node simulator/linkcheck.mjs … --voice`：
92 块 / 233,740 字节 ≈ 7.3 秒、seq 连续、最大帧 3570 字节 < 预算 3800）。

### 5.8 叫醒熄屏的屏（契约 v3 第三条下行，11-10 屏侧已落地）

`command{cmd:"wake"}`，不带参数。屏收到走的是 **POWER 键那条路**：熄屏清掉、面板起来、
Wi-Fi 立刻重连（不等拨号退避）。**不回 ack、不重试、不排队** —— 醒了下一步它自己会推
`state` / `page_report`，那才是证据；发出去 3 秒这条连接没动静就按「没叫醒」跟用户说话。

什么时候发：**手机侧的唤醒词命中**那一下，或者用户点「叫醒圆屏」。**答句不要额外发** ——
`dialog{dir:"down"}` 在屏侧本来就会点亮（11-10 起 `face_offer` 自己会递这一次叫醒）。

为什么唤醒词不在屏上：熄屏进 rest 时麦克风/codec/功放是**断了电**的，而这套 SDK 里没有
esp-sr / WakeNet。要"屏一直听着"就得推倒现在的功耗模型 —— 见 `HANDOFF.md` §15.14。

**硬前提：那条 WebSocket 还活着。** 电池上熄屏满 2 分钟屏会 `nap`（关 Wi-Fi），那时这一帧送不到，
而且不报错。所以这一条只在设置页「熄屏后保持联网」开着时成立；
App 侧配套要改的四条（发帧、partial WakeLock、退出别停服务、`acceptScreens` 跟守护联动）
写在 `docs/APP-SCREEN-CONNECT.md` 第十节。

## 6. 现场怎么连（拓扑与地址）

契约里拓扑是**反的**：手机是服务端，屏是客户端，屏连上去并先自报 `hello`
（`ws://<服务端>:8443`，名字带 443 但它是明文 ws）。服务端 hello 白名单没过就 `close(1000, "unknown screen")`。

- **接入点地址现在是运行期可设的**（2026-11-08 加的，为的是"用手机连屏"不该要求重刷）。
  读的顺序是 **NVS(`muse` 命名空间 / `link_url`) → 出厂常量 `CONFIG_SCREEN_LINK_URL`**，
  三个入口写读的都是这一份，不是三套状态：
  - 屏上 **Settings → WI-FI → Access point** 那一格（用的就是 Muse 现成那套键盘，
    `muse_settings_ui.c` 里只多了一行 `row()` + 一段 `note()`）；
  - 串口 **`>url`**：不带参数 = 回读"现在拨的是哪条 + 来源 NVS 还是 factory"，
    `>url ws://a.b.c.d:8443` = 存进 NVS 并**立刻重拨**（先 `screen_link_stop()` 发 bye 再 start，
    所以退避阶梯从头开始，不用等它转完），`>url clear` = 抹掉那一格、回到出厂那条；
  - 出厂常量本身：**回落到 `ws://192.168.43.1:8443`**（跟踪的 `devices/sdkconfig.carpet` 一直是这个值，
    11-08 这轮改的是本机那份 `build-muse-s3-175-carpet/sdkconfig`，它被现场测试地址顶掉过）。
    所以**手机开热点那一档，屏上一个字都不用填** —— 手机在它自己的热点里就是 `.1`。
  - 为什么还留串口那一条：1.75 寸圆屏上用屏上键盘敲一个 IP 是罚人；接电脑的时候走 `>url`，
    没电脑的时候才用那一格。
  - 什么时候真需要填：热点开了「客户端隔离」，屏拨 `.1` 拨不通，就把服务端在那张网里的地址
    （电脑就是 `ipconfig` 那个 IPv4）填进去。
  - 判据（不用眼睛看屏）：`>carpet` 多一行 `@carpet url=… src=nvs|factory`，`>url` 另印
    `now= / saved= / linked= / dialed= / wifi= / ssid=`。来源这一项必须报出来，
    否则"改了没生效"和"生效了但对面没起服务"在现场分不开。
  - **上板称过（2026-11-08，`ELF 4f6f8b4ad`）**：`>url 192.168.1.17:8443` → `ESP_ERR_INVALID_ARG`
    且回读没动；`>url ws://192.168.1.17:8443` → `src=nvs`；**拉 RTS 真复位一次**之后开机日志里就是
    `muse_settings: … link ws://192.168.1.17:8443`、`>url` 仍 `src=nvs`；`>url clear` → `(built-in)` + `src=factory`。
    **`linked=1` 那半没称到**：那天屏自己扫网是 `link.wifi: scan complete, 0 APs found`（电脑在 5GHz 那张网，
    S3 没有 5GHz 射频，手机热点没开），所以"和服务端真的连上"要有网。全部数字与卡点见 `../HANDOFF.md` §3。
- **屏上连 Wi-Fi 的优先级倒过来了**（#R2；这条改的是 Muse 自己的设计，所以要把为什么和怎么退回写死）。
  原来 `main/app.c` 那句注释写着 "Menuconfig override takes priority"：编译期 `CONFIG_HOMEHUB_WIFI_SSID`
  非空（本机是 `aa123`）就**让 NVS 里的 ssid/密码完全不起作用** —— 那等于用户在屏上 Wi-Fi 页
  填了手机热点也不会生效，那一页对连手机这件事是假的。现在：**NVS 里有用户填的网络就用它，
  没有才用编译期那条**。两处一起改才算，少一处就是"看着改了其实没重连"：
  - `main/app.c` 开机连网那段：`bool use_override = ovr_ssid[0] && !have_nvs;`
  - `main/muse_glue.c`：新增 `dev_override_now()`（= 编译期覆盖**且** NVS 那份是空的），
    keeper 里原来两处 `!WIFI_OVERRIDE` 换成它。只改 `app.c` 的话，开机之后在设置页换网络时
    keeper 永远不重连（那两处判断把它整条关掉了）。
  - 当初为什么要有那条编译期覆盖：调试隧道吞吐时不想每次刷机都重新配对。这条意图没变，
    变的只是它现在是**兜底**而不是**压制**。
  - 退回：`app.c` 删掉那句 `&& !have_nvs` 并把 `use_override` 换回 `ovr_ssid[0]`，
    `muse_glue.c` 两处换回 `!WIFI_OVERRIDE`。
  - 不刷机就退回编译期那条 SSID 的口：串口 **`>wifi clear`**（走 `muse_settings_set_wifi("","")`
    → `wifi_known_forget_all()`，把 NVS 的 ssid/password/那一串列表一起抹；**密码不印出来**），
    然后重启一次才看得见 —— keeper 在 NVS 空了以后不会再自己拨编译期那条，那是开机那一次的事。
  - **这条倒置在硬件上称过（2026-11-08）**：那块板 NVS 里正存着用户早先在设置页填的热点名，
    开机日志 `link.app: saved network beats the built-in creds in NVS, reconnecting (first: 吨吨吨的Mate 30 5G)` ——
    换底座那几年这条一直不会生效，现在它作数了，`aa123` 退成兜底。同一行也证明"密码不印"：只有 `ssid=`。
- PC 端服务端有两个现成的：`simulator/`（Java 彩排台，`DemoDriver --card dialog`）和
  `firmware/screen/tools/fake-phone.mjs`。验"真的在动"要用彩排台，`fake-phone` 不做换卡。
- 8443 会被**上一个没死干净的 JVM 占住**：`TaskStop` 杀的是外层 wrapper，得杀 `java.exe`；
  重启前先存旧命令行。这台机器还有一层防火墙入站要放行（`tools/firewall-allow-8443.cmd`，管理员跑一次）。
- **一个服务端"发对了"长什么样**（2026-11-04 直接从 8443 抓的，`ui`/`sos` 都在，屏上要画的东西一帧不缺）：
  ```json
  {"t":"state","seq":131813,"ts":1795260429000,"state":{
    "link":{"primary":"cell","cell_ok":true,"sat_ok":false},
    "sat":{"phase":"idle","next_pass_in_s":663,"module_ok":true,"queue_pending":0,
           "queue_capacity":50,"tpi_age_s":5,"tpi_stale":false,"eph_state":"SUCCESS",
           "next_pass_dur_s":24,"next_pass_max_el":50.0,"aim_az":94.0},
    "gnss":{"lat":30.2841,"lon":120.1551,"hdop":1.2,"source":"phone","fix_age_s":2.0},
    "fence":{"active":true,"inside":false,"name":"西湖景区","dist_m":-511.9},
    "sos":{"level":"normal","sat_ack":true},"sentinel":{},"phone_battery":78,
    "demo_mode":true,"ui":{"card":"dialog","emotion":"worried","tz_min":480}}}
  ```
  抓它的命令（不需要装任何 npm 包，`curl` 就够 —— 服务端→客户端的文本帧是不掩码的，
  JSON 能直接从字节流里读出来）：
  ```bash
  curl -s --max-time 3 -H "Connection: Upgrade" -H "Upgrade: websocket" \
       -H "Sec-WebSocket-Version: 13" -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" \
       http://<服务端IP>:8443/ > ws-probe.bin
  ```
  **这条命令自己就是一个 WS 客户端**，握完手就会收到推流。服务端允不允许"两块屏同时连"
  没实测过，所以验屏的时候别把它跟屏的会话叠着开：`--max-time 3` 到点自己断，别改成常驻。

## 7. 凭据与红线（这几条不因为换底座而放松）

- **不把这套服务部署到公网，任何情况下都不。**
- **SDK token 不进任何仓库文件。** Muse 的设计是串口发一次、存进 NVS：
  `>sdk_token=mgst_…` → 回 `@sdk_token ok`。这台机器上它存在仓库外的
  `D:\dev\tmp\secret\muse-sdk-token.txt`，两边仓库 grep 都是 0 命中。
  屏上 Settings 里也能手填（Server / VM ID / Device token / SDK token 四行 + "Test connection"）。
- `sdkconfig` 含演示 Wi-Fi 的**明文密码**，已 gitignore，永远不要提交，也不要 `git add -A`；
  只跟踪 `sdkconfig.defaults` 和 `devices/sdkconfig.*`。
- **`CONFIG_SCREEN_SHOT_PORT=8444` 是个无鉴权的 `/shot.bmp`。上展台前必须改回 0。**
  这条口是**老 `app/` 那棵树的**（`main/screen_shot.c` 起的 httpd）。**Muse 这棵树没有它** ——
  全树 grep 没有 `8444`，也没有 `SCREEN_SHOT_PORT`；谁在 Muse 侧写下"抓屏要 IP / 要开 8444"，
  那是把两棵树记混了（11-08 就在这句话上错过一次，见 HANDOFF 的 11-08 那节）。
  Muse 侧的抓屏是**串口触发的 LVGL snapshot**：`muse_input.c` 里 `#if LV_USE_SNAPSHOT` 那一段，
  按键 `p` → `muse_ui_request_snapshot()`，串口回 `SNAP BEGIN w h` … `SNAP END`；
  开关是 `devices/sdkconfig.carpet` 里那条 `CONFIG_LV_USE_SNAPSHOT=y`。
  现成的用法别自己写：`tools/zh_shot.py`（一次会话、等启动、逐页 3 秒再按 `p`）。
  回滚到老 `app/` 时那条无鉴权口会跟着回来，所以红线照旧：上展台前改回 0。

- **图形验收走哪一条构（11-08 定，别再让下一个人自己试）**：走**车机这一构本身**，
  不另开 bench 构建，也不用 `-d CONFIG_LV_USE_SNAPSHOT=y`。
  开关就在 `devices/sdkconfig.carpet:28` 那一条 `CONFIG_LV_USE_SNAPSHOT=y`，
  11-08 中文化那轮加进去的，**不是从 `devices/sdkconfig.muse-bench` 继承来的** ——
  构建脚本那条 defaults 链是
  `sdkconfig.defaults; devices/sdkconfig.muse; devices/sdkconfig.muse-waveshare-s3-175; devices/sdkconfig.carpet`
  （前三份都没提这一条，carpet 排最后所以它说了算），`sdkconfig.muse-bench` 根本不在链里。
  理由：要称的恰恰是中文字形、96 字节折叠、`max_width 130` 那点截断，
  这三样只在 `CONFIG_MUSE_CARPET_CARDS=y` + `CONFIG_MUSE_UI_LANG_ZH=y` 这套组合下才是真的；
  换一份配置去拍，拍到的是另一套字体档，绿灯是假的。
  这一条也不是"产品开关" —— 抓屏只有按 `p` 才走，而 `p` 只能从 USB 串口来，不碰网络。
  **一个会误判的坑**：判定别看 `esp32/build-muse-s3-175/sdkconfig`（那份 5078 行确实是
  `# CONFIG_LV_USE_SNAPSHOT is not set`，11-08 就有人读了它然后断言"车机构建里抓屏编译不出"），
  要看 `esp32/build-muse-s3-175-carpet/sdkconfig:5078` —— 两个目录名只差 `-carpet`，行号都一样。
  别猜，直接称：按 `p` 回 `SNAP BEGIN w h 144` 就是开着，回 `SNAP OFF` 就是没开
  （`muse_ui.c:1919 send_snapshot()` 的 `#else` 分支）；`tools/zh_shot.py` 拿到 `SNAP OFF`
  会印 `no screenshot`，不会塞给你一张空白图。
  线上格式（`muse_ui.c` 里 `enum { RAW = 144 }`）：`SNAP BEGIN <w> <h> 144` + 每行 base64 的
  RGB565（一行 144 字节原始宽，为的是塞进驱动那 256 字节 TX ring）+ `SNAP END`，全走 console 口；
  解码用 `esp32/tools/muse/snap.py` 的 `decode_snapshot`，别自己写。
  串口开页那几条 bench（`>ui=settings`、`>ui.settings=home wifi muse ble sound sleep battery power`、
  `>ui.demo=`、`>ui=carpet`）也圈在同一个 `#if LV_USE_SNAPSHOT` 里（`muse_input.c:1038` 起那一段），
  所以这一构开着它们就一起在；`>carpet` / `>page` / `>url` / `>zh` 那几条回读**不在**这个闸里
  （`muse_input.c:904` 那句注释就是写这个），关抓屏的构里照样能称链路。
- Muse 的 App（gadgets.muse.ai）不是硬门槛：屏上 Settings → Wi-Fi 有开关、扫描列表和
  "Other network…" 手输，官方那句写得很明白 —— *"Pair with the Muse app to use your account;
  a device token here overrides it."* 但这台 PC 到 `gadgets.muse.ai`/`api.muse.ai` 要走代理
  （`127.0.0.1:7890`），板子用不了代理；`raw.githubusercontent.com` 直连超时，上游归档走 gh-proxy。

## 8. 还没做的（不要在这里以为已经做了）

1. ~~`on_state` → 五行数值~~ **已经上板验过**（§9）：倒计时在走、`dialog` 按时清空、表情换得动。
2. `state.ui.emotion` → `muse_state_set_mode()`（§5.4，**接法有条件，照那段的两条约束做，否则砸掉口型动画**）。
3. ~~行可点 → `card_next`/`poke`~~ **已经接完**（§5.5：三张卡 = `poke`，页底三个按钮 = `card_next ±1` / `card_auto`；
   发送按那条说的挪进了 `carpet_cmd` 任务，点击回调只入队，所以界面不会被 2 秒阻塞拖住）。
   **还差的是 `sos_press`** —— 它需要一个屏外的物理入口（见第 5 条），不是这一页上的一个按钮就能算数。
4. ~~`on_event` 没接~~ **11-16 接上了**（B §1 守护灯点：守护类事件点 Avatar 头顶灯、点击先播报再进对话）。
   **还差的是全屏抢占** —— 播报走的是首屏那条带，人停在别的页时看不见横幅；`ack` 组件一直无条件回，服务端不会重试风暴。
5. SOS 的物理入口挪走（BOOT 长按被上游占作恢复出厂）。
6. ~~大字号 CJK 字体~~ **做完并上板**（§5.6：123,804 字节的本页词表子集 + tiny_ttf 24/20 px）。
   展台距离真要不要更大，是下一件事 —— 现在这套是 24/20，还能往上加，
   但加一档就要重排这一页（圆里的余量已经用完了，见 §9.1 最后那条）。
7. 语音分两半，别当一件事讲：
   - **说（服务端合成 → 屏放）这一半代码已经写完**（§5.7 + 契约 v3），PC 那半在真链路上称过
     92 块 / 7.3 秒一条不少，**屏这一半还没上板**，所以这里仍然不算"做完"。
   - **听（屏上的麦克风 → ASR → 我们 App 的答题）这一半完全没有**：屏侧"听/说"现在是 Muse 自己
     那条云链路，**和我们自己的 App 无关**。
     **2026-11-10 更新：做法不再依赖"改 Muse 的 endpoint"。** 契约 v4（`protocol/screen-link.md`
     「上行音频通道」）定的是**在 `voice_task` 里取它已经拿到的那 20 ms 块**，经 `mic_chunk` 推给我们手机，
     手机转写 + 答题，答句照旧走 v3 下行。Muse 那条云链路不动、也不改它的四个字段。
     **原来记在这里的那条硬坑已改判**：`muse_audio_read()`"开机 5.7 秒之后一律失败"不是通路坏了 ——
     `voice_task` 在不 rest 时每 20 ms 常驻读麦克风，而 `muse_audio_read` 自己不加锁，
     串口探针是**第二个读者**，等满 esp_codec_dev 那 1000 ms 令牌超时后打出
     `The channel is not enabled`（那是超时日志，不是状态位）。判据已称到：进设置页声音那一栏对着麦克风拍手，
     **电平条和 dBFS 有反应**（owner 实测）→ 通路本来是好的。所以**上行不许新开读者**。
   - **屏不出声的真因已称到并修掉（2026-11-11）：播放任务从来没起来过，不是链路、不是手机、不是模型。**
     两行回读就是全部证据。改之前，`>carpet` 报
     `played=0 frames=3 drops=116 last=seq 不连续`，而**本机自喂**的 `>audtest 4` 在第 0 帧就报
     ```
     W (77188061) carpet_audio: 这段语音丢掉（播放任务起不来），文字不受影响
     @audtest 第 0 块被拒，停在这
     ```
     `>audtest` 不碰网络、不碰手机、不接模型，走的却是**同一套** `feed()` 和同一个播放任务，
     所以这一条把手机端、WS 链路、TTS 全排除在外了 —— 屏**从来没有放过一声**。
   - **为什么起不来**：`carpet_audio.c` 里那句是 `xTaskCreate(player_task, "carpet_audio", 4096, ...)`，
     **4096 是字，ESP32-S3 上 32 位 = 16,384 字节连续内部 RAM**。同一块板 `>power` 实测稳态
     `"heap":{"free":20587,"largest":7424,"min":8227}`，`link.heartbeat` 也一直打 `int=17K/7K`
     —— 最大连续块只有 7.4 KB，**这个申请永远不可能成功**。缩栈救不了：降到 2048 字 = 8 KB
     还是大于 7,424。同一个坑上一次是在 `carpet_link.c` 的 `url_restart` 上撞到的
     （那里 16 KB→8 KB 侥幸绕过去了），音频这一条没人动过。
   - **改法**：栈挪进 PSRAM（那里 `psram_free=1529916`），用的是这块板自己已经在走的写法 ——
     `muse_chat_session.cpp` 的 `muse_chat` 就是 48 KB PSRAM 栈、同样在那条栈上调
     `esp_codec_dev_write`；`sdkconfig` 里 `CONFIG_FREERTOS_TASK_CREATE_ALLOW_EXT_MEM` 和
     `CONFIG_SPIRAM_ALLOW_STACK_EXTERNAL_MEMORY` 两份构建都是开的。DMA 相关的缓冲一个都不在栈上
     （`s_scratch` 是静态 .bss、`muse_audio.c` 的 `s_out_stereo` 同理），所以挪栈不动 DMA。
     **注意 WithCaps 这一族的栈深度单位是字节，不是字**，和 `xTaskCreate` 不一样。
     失败那支现在还打四个内存数（PSRAM / 内部各报空闲和最大连续），因为现场只有
     "内存"和"别的"两种死法分得开，没数字就只能回去怀疑 Wi-Fi。
   - **改完复称（同一块板、`app-flash`、`Hash of data verified`）**：
     ```
     @audio at 32000/128000 level 0.95
     @audio at 64000/128000 level 0.95
     @audio at 96000/128000 level 0.00
     @audio at 128000/128000 level 0.95
     @audtest 发了 50 块 / 128000 字节，喂了 4.75 秒（音频 4.0 秒）
     @audio 放完 128000 字节 / 4.0 秒
     ```
     `>carpet` 跟着变成 `frames=50 drops=0 last=-`（改前 `frames=3 drops=116 last=seq 不连续`）。
     中间那行 `level 0.00` 是本机造的静音段，口型跟着真电平动这一条也顺带称到了。
   - **同日第二半：先承认 `>audtest` 自己在骗人，然后它当场称出两处真 bug。**
     以前这条 bench 直接调 `feed()`，**把 base64 解码和 args 校验整个绕开了** —— 于是"本机自喂通过"
     并不能证明真从手机进来那一句也会通过，而现场只会撞后一种。现在每块现编 `b64`、现拼
     `cJSON args`（`turn_id/seq/total/rate/b64` 一个字段都不省），走 `carpet_audio_on_chunk()`
     进同一个 `feed()`、同一个播放任务，和线上那一帧同一条路：
     ```
     @audtest 发了 188 块 / 480000 字节，喂了 15.04 秒（音频 15.0 秒，1.00 倍实时），最大一块 b64=3416
     @audio 放完 480000 字节 / 15.0 秒
     @audio ... frames=238 drops=0 last=- gaps=0 gap_ms=0
     ```
     `b64=3416` 是帧预算的现场读数：一块 2,560 字节 PCM 编出来 3,416 字符，加 JSON 外壳整帧约 3.5 KB，
     屏侧组帧上限 `SCREEN_LINK_MAX_FRAME=4096`、App 侧 `AudioChunks.JSON_LIMIT=3800`，两头都在线上。
   - **bench 暴露的第一处：节拍会自己漂慢。** 以前是"发完睡 80 毫秒"，而本机编码 + 拼 JSON 每块多花
     20 来毫秒，15 秒的音频被喂成 19.4 秒（0.77 倍实时），称到的停顿就分不清是链路还是 bench 自己。
     改成按**绝对到期时间**（第 n 块该在 `t0 + n*80 ms` 发）；超了立刻补发下一块，平均速率锁在 1.00 倍实时，
     上面那行 `1.00 倍实时` 就是这个改完的读数。
   - **第二处更要紧：prebuffer 是永久闸门，屏会抖着放。** 节拍锁回 1.00 倍实时之后第一次读数
     `gaps=232 gap_ms=10692` —— 19.5 秒音频里停了 10.7 秒。根因不在链路，在 `player_task()`：
     `avail < PREBUFFER_BYTES && !complete` 这一支只管"开场先攒 200 毫秒"，却写成了永远生效，
     而生产者按实时速率喂时缓冲存量本来就永远不到 6,400 字节，于是**放 200 毫秒、停 200 毫秒重新攒**。
     改法：加 `spoke` 标志，闸门**只在开口之前生效**，开口之后只看"有没有数据"（`avail==0` 那一支负责，
     1.5 秒判死照旧），开场那 200 毫秒余量留着吸收到达抖动。改完同样节拍 `gaps=0 gap_ms=0`。
   - **新增的两个读数就是给现场用的**：`@audio … gaps=<次数> gap_ms=<累计毫秒>`，
     从此"边到边放顺不顺"是数出来的，不用人耳判断，也不靠日志翻。
   - **`last=seq 不连续` 那 116 次不是真的丢包**，是这个 OOM 的次生现象：`feed()` 先 `s_frames++`
     再建任务，任务建不起来就 `drop_locked()` → `reset_locked()` → `s_expect_seq=0`，
     于是同一段的第 2 帧开始每帧都"跳号"，一路刷到段尾。所以**丢弃原因写 seq 的时候先去看有没有一句
     "播放任务起不来"**，别看成 Wi-Fi。
   - **仍然没称到的**：这是**本机自喂**那一条。真从 App 进来的 `audio_chunk`（手机热点开着、
     屏 `ws=up`）刚才称不了 —— 这一轮抓的时候板子 `wifi=down ws=down`、`scan complete, 0 APs found`，
     热点没开。**现场那一趟要看的是**：问一句之后 `>carpet` 的 `frames` 跟着往上涨、
     串口出现 `@audio 放完 …`、`gaps=0`（放顺了，没有中途重新攒缓冲），
     而手机设置页「答句声音」下面**没有那行红字**，并且按 §12.11 那条规矩**只听得到一个声音**。
   - **这一处改动已经单独重打进 `firmware/screen/muse/muse-carpet.patch`（2026-11-11），只换了
     `carpet/carpet_audio.c` 那一节。** 那棵树现在还压着另一路会话未提交的本地化改动
     （`muse_lang.c` / `muse_settings*.c` / `muse_ui.c` 等），整份 `git diff` 出去会把别人的活一起卷走，
     所以不重打整份补丁、只把这一节的内容换成现在的工作区版本（carpet 目录在补丁里是
     `new file mode 100644`，一节就是整个文件）。
     **验证是硬的**：`git archive cdc169d` 解一份干净基线树 → `git apply --check -p1` 通过 →
     真 apply 之后 `carpet_audio.c` 和板子上刚刷进去那份逐字节一致（只差 apply 时 autocrlf 给的 CRLF，
     整份补丁 27 节都这样，与本节无关）。重装固件的人现在拿得到这个修复了。
   - **喇叭只有一只这条规矩照旧立着**：当前交付配置是 `CONFIG_MUSE_REALTIME_VOICE=n`，
     armed 的 carpet 轮次在 `muse_voice.c` 直接绕过 Muse 云端，由 App 的 `audio_chunk` 独占屏输出。
     App 侧 `ScreenVoice.kt` 现在按 `ScreenOnly / PhoneOnly / Nothing` 路由，不再是旧文档说的无条件双放；
     真机仍须按「同一句只听得到一个声音」验收。
     上一轮这里写的"这棵树的手机 App 里没有任何放音代码、装机那份 APK 另有来源"**整段作废**，
     依据扫的是没 fetch 的本地树；手机侧语音在远端 `ff78279`（1.20.0）里，
     定性见 `docs/APP-SCREEN-CONNECT.md` §12.3。
8. 屏幕上的第三块 tile **还没有目视确认过**（判据见 §9）。

## 9. 已经实测到的 / 还差的（2026-11-04 这一轮）

刷这一版：`idf.py -B build-muse-s3-175-carpet ... -p COM8 app-flash`（只动 app 分区，
3,149,824 字节的镜像写在 `0x20000`，`Hash of data verified` 过）。板子插这台机器就是 COM8。

串口一行命令 + 回收输出，用 `../tools/sercmd.py`（**注意它一开串口就脉冲一次 RTS，等于复位板子**，
脚本里因此先睡 6 秒等 console 起来再写；四个参数都要给）。

**控制台有两种输入，写错一种就什么也收不到**（这轮踩过）：普通字符是**按键**，
`>` 之后的才算**一行命令**。所以 `sercmd.py COM8 "carpet"` 发出去的是 c-a-r-**p**-e-t 六个键，
其中 `p` 命中"请求抓屏"，屏只回一句 `SNAP OFF`（bench 没编进来的意思）；要的是 `">carpet"`。

```bash
<IDF venv python> ../tools/sercmd.py COM8 ">status" 8 D:/dev/tmp/ser-out.txt
<IDF venv python> ../tools/sercmd.py COM8 ">carpet" 8 D:/dev/tmp/ser-out.txt
# 例：发 token（期望回 @sdk_token ok）
... sercmd.py COM8 ">sdk_token=mgst_…" 8 out.txt
```

> 本机 `python` 是 3.12、没有 pyserial；用 IDF 那份 venv：
> `D:\dev\esp\idf-tools\python_env\idf6.0_py3.11_env\Scripts\python.exe`。

**这轮已经看到的：**
- 起机正常，`link.heartbeat` 在跑，`muse_keep` 栈高水位 4,040 字节，没有 `Guru meditation`。
- **板子自己就进了手机热点**（`sta ip: 192.168.43.243`，网关 `.1`）—— 不需要现场手输 Wi-Fi，
  凭证在 NVS 里带着。这一条把"必须先人手点屏"的假设否掉了。
- URL 改成本机 `.161` 重编重刷之后，链路真的起来了：
  ```
  I (7170) screen_link: hello 已发：WS175B-A3F7  电量未知
  I (7171) carpet: linked, contract v2
  ```
  日志里的 `ws=down` 是 **Muse 自己的**那条 Home-Link，不是 Screen-Link，别看错。
- **五行读到的是帧里的真值，而且在动。** `>carpet` 是这一版加的回读命令（`carpet_link_dump()`，
  故意放在 `#if LV_USE_SNAPSHOT` 外面 —— 不带 bench 的正式构建也能用串口验，不用眼睛）。
  同一条命令隔 25 秒抓两次：
  ```
  @carpet wifi=1 linked=1 contract=v2 gap_s=0 has_state=1     @carpet wifi=1 linked=1 contract=v2 gap_s=0 has_state=1
  @carpet sat=空闲 下次11:12                                   @carpet sat=空闲 下次11:24
  @carpet dialog=手机在说                                      @carpet dialog=-
  @carpet card=对话卡 emotion=开心                              @carpet card=对话卡 emotion=中性
  @carpet sos=正常                                             @carpet sos=正常
  ```
  倒计时在走、表情换了、`dialog` 挂 5 秒后按约定清空 —— 这四件事一起才说明数据是真的从帧来的，
  不是写死的。第一行的 `gap_s=0` 对应页面上那句"已接入 v2"（换算规则见 §5.3）。
- 起机就有 `no device credentials in NVS, waiting for BLE provision` —— SDK token 还没注入。

**还差的一步，得有人做：** 注入 token `>sdk_token=…`（不进任何文件，见 §7）。
没有它 Muse 那套"会听会说"上不了云，但**车联页这五行不依赖它**，现在就是通的。

**不用眼睛也能验：把屏拍回来。** Muse 自带抓屏（上游那句注释写着
"Streams the screen over the USB cable as base64 RGB565"），要的东西只有两样：

```bash
# 1) 把 bench 那一层叠到 defaults 链的最后（它只有 CONFIG_LV_USE_SNAPSHOT=y 这一条有效项）
-DSDKCONFIG_DEFAULTS="sdkconfig.defaults;devices/sdkconfig.muse;devices/sdkconfig.muse-waveshare-s3-175;devices/sdkconfig.carpet;devices/sdkconfig.muse-bench"
# 2) 抓一张 PNG（第三个参数是输出文件）
<D IDF venv 的 python> <muse>/esp32/tools/muse/snap.py COM8 ">ui=carpet" D:/dev/tmp/carpet.png
```

`snap.py` 的参数规则要看代码不能看说明：**字符串里 `>` 之前的部分一个一个字符当按键发，
`>` 之后到结尾整行当控制台命令**；而那句 `s.write(b'p')` 是**固定最后发的**（就是"请求抓屏"），
所以键串里不用自己加 `p`。第四个参数 `reset_wait_s` 才会真的复位板子。

`ui=carpet` 是这一版**新加的那 6 行**（`muse_input.c`），因为上游只有 `ui=face`/`ui=settings`，
第三块 tile 在竖直方向上，串口里没有键能到它 —— 不加这条，抓屏工具永远拍不到车联页。
两个都在 `#if LV_USE_SNAPSHOT` 里，bench 关着时不占一个字节。
`snap.py` 会把图放大 3 倍再写 PNG，中文才看得清。

五条判据，缺一不算过：

1. 面上**上滑**能到车联页，圆点是 3 个，页面不闪；从车联页**只能上滑回面**（左右划不动）。
   三个圆点本身也能点（第 3 个点直接跳车联页）—— 到这一页不该只靠手势划得对。
2. 没连 Wi-Fi 时第一行是"等网络"（橙）；连上 Wi-Fi 但服务端没起是"未接入"；
   服务端起来后 **≤5 秒**变"已接入"（紫，`COLOR_ACCENT`）。
3. `CONFIG_MUSE_CARPET_CARDS=n` 重编一次，圆点回到 2 个、左右滑行为与上游一致 —— 这条是回滚保险。
4. 串口 60 秒内没有 `Guru meditation` / `abort()`，且能看到 `hello` 发出去
   （`screen_link` 的日志 tag 就是 `screen_link`；11-05 起它自己也会打一行 `ws 断开/未接通…`，
   不再只有 `websocket_client` 那个错露头 —— 以前那份静默害我把"任务没建起来"当成"在撞防火墙"）。
5. **页上的东西按得动**：第 3 层明细页按「戳一下」，串口 `>carpet` 的 `sent` 要跟着涨、
   `last=poke`，并且第二行"在画 X"在两秒内换掉（这条要服务端接得住，见 §5.5）。
   （页底三按钮 2026-12-08 拍板删除，原「手按下一张两下 `last=card_next`」口径随之作废；
   台架 `>click prev|next|auto` 也不再解析，只认 poke / detail。）

### 9.1 同一天的傍晚：他挑出来三件事，都改了

现场反馈是"四个手势都能成，但你那页**条目点不了、字太小、UI 和 Muse 不统一**"。三条都是真的，
各自的根因记在这儿，免得下一个人重新查：

- **点不了**：那五行是 `lv_obj_create` 建的 —— 普通对象默认不带 `CLICKABLE`，
  所以按上去什么也不发生，看着像"页面对触摸没反应"。现在条目是 `lv_button_create`
  （Muse 的 `card()` 就是这么分的：能点就建按钮）。
- **上滑吞手势**（同一批里更早的那次反馈）：tile 本身是普通 `lv_obj`，**默认就带
  `SCROLLABLE`**，而 LVGL 找滚动对象时是从按下的那个控件往上走、**遇到第一个在该方向可滚的就停手**。
  脸那张 tile 的孩子在中心线上下都有，于是它看起来"竖向可滚"，上滑被它自己吃掉，
  tileview 根本没机会动。修的是 `muse_ui.c`：给 face 和 carpet 两块 tile
  `lv_obj_set_scroll_dir(..., LV_DIR_NONE)` —— 设成 NONE **不会**动 `SCROLLABLE` 标志位，
  于是拖动会链回 tileview。车联页里每张卡也照样摘掉 `SCROLLABLE`，同一个理由。
  圆点同时改成可点（点第 3 个直接跳车联页），到这一页就不只靠手势划得对。
- **字太小**：Muse 的中文只有 16 px 位图那一档，不是"没调大"，是**调不动**，
  要走 §5.6 那份子集 + tiny_ttf 才有 24/20 px。**别的第一件事**：`CONFIG_LV_TINY_TTF_CACHE_KERNING_CNT=0`
  必须带上，不为 0 会画坏字（老固件实拍过的 LVGL 跨缓存释放），这条丢了就是"字大了但是残缺"。
- **不统一**：配色和卡片全部改成抄 `muse_settings_ui.c`（`COLOR_CARD 0x1a1530` /
  按下 `0x2e2552` / `COLOR_ACCENT 0xa77dff` / 圆角 18 / 左右内衬 16 / 列宽 330 = 它的 `LIST_W`）。
  卡片高用 56 而不是它的 58，是因为这一页比设置页多一排按钮，58 会把最外那张顶出圆（余量算在源码注释里）。

**这一轮实测到的**（build #10，只 `app-flash`，`Hash of data verified`）：

```
muse-gadget.bin binary size 0x321000 bytes. Smallest app partition is 0x400000. 0xdf000 bytes (22%) free.
I (2679) carpet_page: tiny_ttf 123804 字节 → 24/20px        ← 字库真的起来了，不是退回 16px
I (6836) wifi:state: auth -> assoc ...
@carpet wifi=1 linked=1 contract=v2 gap_s=0 has_state=1
@carpet sat=空闲 下次11:32
@carpet dialog=-
@carpet card=对话卡 emotion=难过
@carpet sos=已确认
@carpet sent=0 last=-
```

`sent=0` 是**当时还没人按**，不是通路坏了 —— 按完再发一遍 `>carpet` 看它涨不涨（判据 5）。
另外 `>carpet` 要在复位后**至少等 16 秒**再发：`sercmd.py` 是开串口睡 6 秒就写，
那块屏联上服务端要 7 秒，太早发就打出 `wifi=0 linked=0`，看着像链路死了其实是被你自己复位了。

### 9.2 按完没反应：坑在服务端那台旧 JVM，不在屏

他按了三个条目加一排按钮，屏上"看着什么都没发生"。两侧各自的账本一对，就知道屏是对的：

- 屏侧（**不要用 `sercmd.py` 读这个数**，它开串口就复位板子，而 `s_sent` 只在 RAM 里，
  一复位就清零，读出来永远是 0，会把人带沟里）：`tools/sercmd_norst.py` 在 `open()` **之前**
  就把 dtr/rts 置 False，所以 COM8 那根 RTS→EN 不会跳。读出来：
  ```
  @carpet wifi=1 linked=1 contract=v2 gap_s=0 has_state=1
  @carpet card=状态卡 emotion=中性
  @carpet sent=4 last=poke
  ```
- 服务端侧：`cmd card_next args={"dir":-1}` / `{"dir":1}` / `cmd poke`×2，
  外加处理后的 `> 屏请求切卡 · 往左 → clock`、`> 屏被戳了一下`。**4 = 4**，条数对得上。

之前那台一直在 8443 上的 JVM 是 **0:04 启动**的，而 `core-0.1.0.jar` 是 **13:01** 重编的 ——
它跑的那份 core 里根本没有 `CommandPayload`，所以旧日志里全是
`展示端帧解不开：com/carpet/satdemo/core/protocol/CommandPayload$$serializer`：
帧收到了、序列号也在（`seq 692/701`），只是解不开，屏那侧照样把 `s_sent` 加了。

**判据（下次照着做）**：改过 `core/` 就重启彩排台，别看它还在监听就当它是新的。

```bash
# 1) 先看进程起于何时、jar 何时编出 —— 进程比 jar 旧就是旧的
powershell -NoProfile -Command "(Get-Process -Id <pid>).StartTime"
ls -la --time-style=+%m-%d_%H:%M core/build/libs/core-0.1.0.jar
# 2) 重编两处（只编 jar 不够，DemoDriver.class 也会过期）
cmd //c "gradlew.bat --console=plain -q :core:jar :simulator:classes"
# 3) 杀掉 java.exe（杀 wrapper 不杀 java，8443 会被它占着），再按原命令行重启
```

重启前**先把旧命令行存下来**（`Get-CimInstance Win32_Process -Filter 'ProcessId=…'` 的
`CommandLine`），照原样起回来。坑：PowerShell 的重定向会按控制台宽度折行，
把那条长命令行**从中间插字**（`carpet-sat-demo` 这种碎片就是这么混进去的），
所以别拿折行后的文件当可执行副本 —— 照字段手工重排一份脚本，重启前逐个 jar 路径 `[ -f ]` 验在不在。


### 9.3 半夜那轮：半开链路上其实埋着三个洞，我只堵住了一个才算数

§9.2 把"按了没反应"归到服务端那台旧 JVM，那是真的，但**屏侧当时并不干净**。
契约里那句「state 超过 10 秒没来本组件自己断线重连」写在 `screen_link.h` 头上，
实测它有三条不成立的路径（`screen_link.c` 的 `link_task`）：

1. **被非 state 帧饿死**（旧代码的真 bug）。超时判断躲在"这一轮队列空"后面，
   而 `ack`/`event`/`dialog` 也算"有货"。服务端只要还活着回 ack，循环就一路往下走，
   判断永远轮不到 —— 你每按一次按钮恰好换来一条 ack，于是**越按越发不出去**。
   修法：把超时判断挪出 `if (!got)`，每轮都跑。
2. **连上了但一帧 state 都没来**（我第 1 条改完才撞见的，更要紧）。
   `screen_link_state_gap_s()` 对 `s_last_state_us == 0` **返回 0** —— 那行是刻意写的
   "刚连上别一上来就报灰"。可看门狗直接拿它当判据，就等于"服务端活着但不推首帧"这种
   死法**永远不会超时**。半开探针实测（build #11，服务端每 500 ms 发一条 ack、永不发 state）：
   45 秒里 `linked=1 gap_s=0 has_state=1 wd=0` 纹丝不动，屏上还挂着**上一轮的旧值**
   —— 这就是"按了没反应"最完整的形态：界面看着正常、链路报"已接入"、数据全是陈的。
   修法：`link_task` 在连上那一刻记一条 `up_us` 当首帧截止线，没收到首帧时用它算 gap；
   **不改 `gap_s()` 的对外语义**（页面"等首帧"的显示口径还依赖它返回 0）。
3. **计数器说谎**。对端下线时 `WEBSOCKET_EVENT_DISCONNECTED` 先把 `s_up` 置假，
   循环最后那一轮再读 gap 就得到 `UINT32_MAX`，于是**每一次服务端重启都会被记成一次
   "看门狗踢了"**，还会打一条 `gap=4294967295 秒` 的假 WARN。我第一版交上去的
   `wd=1` 正是这么来的 —— 所以那个数当时**不能**当作自愈生效的证据，这条我收回。
   修法：判超时前先 `if (!s_up) break;`（正常断线走外层退避阶梯，不算 fire）。

复现与判据（都在这台机器上跑过，命令照抄可用）：

```bash
# 探针：只回 ack、永不发 state 的服务端，占 8443（起它之前要先停彩排台，杀 java.exe 不是杀 wrapper）
# 源件在 tools/HalfOpen.java，classpath 里那两个 jar 是 gradle 缓存里的现成货
JW=$(find /d/dev/gradle-home/caches/modules-2/files-2.1/org.java-websocket -name 'Java-WebSocket-1.5.6.jar')
SL=$(find /d/dev/gradle-home/caches/modules-2/files-2.1/org.slf4j -name 'slf4j-api-2.0.6.jar')
D:/dev/jdk/jdk-17.0.20.1+1/bin/javac.exe -cp "$JW" -d /d/dev/tmp/halfopen tools/HalfOpen.java
D:/dev/jdk/jdk-17.0.20.1+1/bin/java.exe -cp "$JW;/d/dev/tmp/halfopen;$SL" HalfOpen

# 被动抓串口 45 秒：DTR/RTS 必须在 open() 之前置 False，否则 RTS→EN 一脉冲就复位，
# 而 wd 和 sent 都只在 RAM 里，复位即清零（这个坑我已经踩过一次，别再踩）
/d/dev/esp/idf-tools/python_env/idf6.0_py3.11_env/Scripts/python.exe \
  firmware/screen/tools/serwatch.py COM8 45 /d/dev/tmp/wd12-capture.txt
```

修完（build #12）的实测：

- 半开探针下每 ~15 秒一轮，串口日志 `state 超过 10 秒没来（gap=11 秒），主动重连 第2/3/4 次`，
  探针侧对应有 11 条 `OPEN`/`CLOSE` —— 两边数目吻合，是**真断开真重连**，不是只打日志。
  `gap` 报 11 不是 10：判断每 250 ms 跑一次，越过阈值那一轮才打印。
- 彩排台换回真驱动后：`linked=1 contract=v2 gap_s=0 has_state=1 wd=6`，之后不再涨。
- 把驱动杀掉（对端正常下线）18 秒：串口**一条 WARN 都没有**，`wd` 冻在 6。
  同一条动作在修复前会打出 `gap=4294967295 … 第 2 次` —— 这条对照就是第 3 个洞修好的凭据。

还剩一条我没复现、别再自称解释了：**565 秒那次事故**。如果那时服务端真的连 ack 都不发，
队列本该空、旧代码的第 1 个分支也该踢 —— 说明现场还叠着第三种情况，最像的是 **TCP 半开**
（屏侧收不到 FIN，`esp_websocket_client_close()` 自己也发不出去）。
这条我造不出环境，所以不写"已修"。它现在能被抓出来：`wd` 只在真超时时 +1，
下次现场再演砸，回读 `>carpet` 那一行就能一次分清「没踢」「踢了但连不上」「连上了但服务端不推首帧」三种死法。

### 9.4 深夜那一轮：信息架构改成三层，翻页通了，但"报出去"还没通

这轮做的事：把车联格里那一页五行的旧设计换成**场景选择 + 场景页 + 明细**三层，
加上契约那半条 `page_report`（屏报页）和 `dialog.action`（手机拉起页）。
方案本身是和产品那侧拉齐的：**定页权归屏，一页里说什么归手机** —— 所以屏翻页不问手机，
手机也不能靠 `state.ui.page` 把屏拽走（那个字段是回声，固件读了只用于显示，不切页）。

**这台板子上实测到的（build #14，COM8）**：

```
> w                    # 先叫醒，见下面那条坑
> page kids   →  @page want=kids now=kids
> carpet      →  @carpet nav=kids reported=0 last=-
> page vehicle / clock / face 同法，nav 一条条跟着走，没有 unknown action page
```

也就是：**页名合法就翻、翻完 `nav=` 跟着变、脸那一格算 `face`、明细页不报**这一半是通的。
`reported=0 last=-` 不是 bug —— 那条链路当时压根没连上。

**这轮撞到的坑：`>` 那一行命令不唤醒屏幕。** `>page kids` 发下去 `nav` 不动，
`>carpet` 里 `linked` 又一直是 0，看着像"pending 被吞了"或者翻页写坏了。
真实原因是 Muse 的自动熄屏（`@status` 里 `"sleep":120`）：屏一睡，`frame_tick` 就在
`update_sleep()` 那里 return，而 `carpet_page_tick()` 挂在后面的 `update_chrome()` 里 ——
**整个 tick 不跑，pending 的名字就一直攒着**。串口发一个裸字符 `w`（醒）之后，
前面那几条命令立刻一条条生效，一条没丢。所以判"翻页坏了"之前先 `w`，再 `>carpet`。
这条对功能本身有个连带含义：手机在屏睡着时发来 `dialog.action`，**不是丢了，是延到醒过来那一刻**，
这也对——睡着的屏不该自己亮。

**还没验的，别当已验**：

1. **`page_report` 真的上线**。屏里烧的**就是 PC 的地址** —— `ws://192.168.43.161:8443`
   （`build-muse-s3-175-carpet/sdkconfig` 2026-11-04 19:44 改的，22:08 编进 build #14；
   这条我是从 `muse-gadget-unsigned.bin` 里把 `ws://…` 那个字符串抓出来认的，
   不是从 `devices/sdkconfig.carpet` 推的 —— 那份跟踪文件里的手机地址**根本没进这版二进制**，
   我按它推过一次，错了）。彩排台确实在 `0.0.0.0:8443` 听着（PID 12968），
   这台机器上却**没有任何放行 8443 的入站规则**（`netsh … show rule` 查过，空），所以 `linked` 一直是 0。
   要走通就一件事：跑一次 `../tools/firewall-allow-8443.cmd`（管理员，装完永久，
   还原命令写在那份 .cmd 里）——**不用改 URL、不用重编重刷**。
   判据是**彩排台日志**出现 `cmd      page_report  args={"page":"kids"}`（`DemoDriver.kt:191`），
   而屏上 `>carpet` 变 `reported=1`。
2. **手指走一遍三层**：入口点得进、场景页点得进明细、返回两条（左上角那颗 + 左边缘右滑）都回得去。
   串口只能替我翻页，替不了"点得到"。
3. **28 / 22 的字有没有掉到 16 px 那份 fallback**。这轮把字库重跑过一次
   （123,804 → 154,528 字节，683 码位；缺的 `⇒`、`・` 只在注释里，不上屏），
   掉 fallback 的表现是**一行里字大小不一**。正式构建 `CONFIG_LV_USE_SNAPSHOT` 是关的，
   我这边抓不到像素，只能靠眼睛。
4. 左滑返回那个 60 px 阈值（≈5.7 mm）还是纸面算的，没实测（任务 #42）。

**代码侧的守卫**：`PAGE_NAMES` 那七条已经进了 `muse-carpet.patch`，
`SchemaDriftTest` 里那条"它一旦出现就必须和 `ScreenPage` 一模一样"从此**真的在比**
（以前是 `table == null` 静不比，等于没有守卫）；补丁在 baseline `cdc169d` 干净树上
`git apply` 打过一次，12 个文件、字库解出来 154,528 字节一致。

### 9.5 第二天（11-05）：宫格上了板，而"连不上"的真身不是防火墙

他点名"场景选择做得有点 low，最好像 app 选择那样"→ 第 1 层从五行列表改成宫格（形状见 §5.1，
尺寸算式见 §5.6）。同一天把 `linked=0` 查到底，结论**推翻了我前一天写在 §9.4 第 1 条的判断**：

```
E (7039) websocket_client: Error create websocket task        ← 真凶，前一天没人看这一行
I (…) link.heartbeat: … ws=down … int=13K/4K min=6K           ← 内部 RAM：剩 13K，最大连续块 4K
```

两件事叠在一起才表现为"永远连不上"：

1. **ws 任务的栈开不出来**。`esp_websocket_client` 那个任务的栈要从**内部 RAM** 要一整块连续的，
   我们给了 8192；Muse 这一版跑起来后内部 RAM 最大连续块只有 4K ⇒ `xTaskCreate` 失败。
   这一版那个组件里**没有** `task_stack_in_psram` 这个配置项（贴到源码看过），躲不开，只能少要。
2. **失败之后它再也不试**。`link_task` 里 `esp_websocket_client_start()` 的返回值没人看，
   任务没建起来 ⇒ `BIT_UP`/`BIT_DOWN` 再没人置 ⇒ 下面那句 `portMAX_DELAY` 死等。
   退避阶梯一次都没跑过。所以屏的"未接入"不是"还在等"，是**已经躺平了**。

改了三处（都在 `components/screen_link/screen_link.c`，仓库那份是源头，Muse 树那份是 `cp -r` 的产物）：
栈 8192→4096（就是组件自己的默认档 `WEBSOCKET_TASK_STACK`，明文 ws:// 没有 TLS 吃栈）、
攒帧那 4KB 从 `.bss` 挪去 PSRAM（`.bss` 每字节都是从内部 RAM 挖的，挪走还给堆一个整块）、
`start()` 失败走**和断线同一条**退避阶梯。重复 `start()` 是安全的：`create_transport` 进来先销毁上一轮的
`transport_list`（组件源码里读到的，不是猜的）。

顺手补了两条日志（CONNECTED 一条、DISCONNECTED/ERROR 各一条）。为什么补：连不上时组件**一个字都不打**
（`abort_connection` 只派事件不记日志），串口里 40 秒静默，分不清"任务活着但在撞防火墙"和
"任务压根没建起来"——前一天就是把这份静默当成了"只差防火墙"。改完实测：

```
W (17063) screen_link: ws 断开/未接通，下一次按退避阶梯再来
W (55207) screen_link: ws 断开/未接通，下一次按退避阶梯再来      ← 间隔跟着阶梯走，重试是真的在跑
```

**于是 §9.4 第 1 条剩下的那半才是真的**：现在是**超时**（`ESP_ERR_ESP_TLS_CONNECTION_TIMEOUT`）
而不是拒绝 —— 拒绝说明到了但没人听，超时说明包被静默丢掉，这台机器上确实没有放行 8443 的入站规则。
`../tools/firewall-allow-8443.cmd` 那份要管理员跑一次。**它前一天没生效过一次**：那份 .cmd 是 LF 结尾，
cmd.exe 解析括号块会跑偏（`'----' 不是内部或外部命令`），整段静默什么都不做；现在文件是 CRLF，
而且 `.gitattributes` 里加了 `*.cmd text eol=crlf` —— 仓库那条 `* eol=lf` 会在对端机器把它签回 LF，
这个坑就会原样复发。每次运行都往 `D:\dev\tmp\fw-run.log` 记一行（`RUN …` / `NOT_ADMIN` / `ADD_EXIT=…`），
跑没跑成有据可查，别再靠"我点了"判断。这轮的 13:00 那条是我自己以非管理员跑通的语法验证（`RUN` + `NOT_ADMIN`
两行都在，脚本终于走到判断那一步了），规则仍未落地。**（这一句到当天 14:36 就不成立了，落地后的读数在 §9.6）**
规则落地后的判据不变：彩排台日志出现
`cmd      page_report  args={"page":"kids"}`，同时屏上 `>carpet` 从 `reported=0` 变 `reported=1`。

§2 那份 `muse-carpet.patch` 这轮重打过（**4,006 行**），`SchemaDriftTest` 实跑 5 条全 PASSED。
宫格这版**还没有肉眼确认**：正式构建 `CONFIG_LV_USE_SNAPSHOT` 是关的，抓不到像素，
所以"三个一行 + 第二行两张、右边空着"这个排法、以及每格那颗字，都得他在屏前看一眼才算数。

### 9.6 同一天下午（11-05）：规则真落地了，接着轮到热点没开

他在屏前看过宫格，说**大体 OK**，只点名两处：**底部那颗按钮别写"回到那张脸"，直接"返回"**；
以及**圆屏文案尽可能精简**。改的是画法之外的一句句文案，全在 `carpet_page.c`：

| 原来 | 现在 |
|-|-|
| `回到那张脸`（L1 底部） | `返回`（和 L2/L3 同一个字，三层一致） |
| `手机在画 X`（车载/亲子副行） | `在画 X` |
| `已接入 v1` / `已接入 v2`（L1 顶行） | `已接入`（契约号退回串口那行 `linked, contract v2`） |
| `这一行是最新一帧里的值` / `链路 3 秒没帧：留着上一帧`（L3 提示） | `最新一帧的值` / `3 秒没帧 · 是旧值` |
| `这一版还没接上：屏上不放假数据`（图片播放） | `还没接上 · 不放假数据` |

**没重跑字库**，因为不是想当然：写了个脚本把改后的每一句逐字对着 `carpet_font.ttf` 的 cmap 称过
（69 个非 ASCII 码位，`ALL COVERED`）—— 少的是字、不是新字，`·` 和 `—` 本来就在 `EXTRA` 里。
这条以后照用：改文案先称覆盖，缺字才重跑 `tools/muse_font_subset.py`，否则白跑一轮还容易漏。

同一轮 `fw-run.log` 里 14:36 那条是 `ADD_EXIT=0`，`netsh … show rule` 回读到了实体：
**已启用 是 / 方向 入 / 本地端口 8443,8444 / 操作 允许** —— §9.5 剩的那半条从此有了凭据。
屏那边接着报的错也换了：`connect() error: Host is unreachable`（errno=118）而不是超时。
这一条**不是防火墙**：`>carpet` 现在是 `wifi=0`，串口里屏自己在说
`no saved wifi network nearby`（扫到 48 个 AP、8 个 SSID，没有它存的那个），电脑上
`netsh wlan show networks` 也只看得到 `aa123` —— **手机热点没开**，电脑也换到了 `aa123`
（10.50.174.165）。所以 §9.4/§9.5 那条"就差一次管理员"到此为止：管理员那下已经给了，
现在缺的是**热点开起来 + 电脑连回去**，屏里烧的仍是 `ws://192.168.43.161:8443`。

⚠ 电脑回到热点后**先看它分到几号**：不是 `.161` 就得改 URL 重编重刷一次（`build-muse-s3-175-carpet/sdkconfig`
里那行 `CONFIG_SCREEN_LINK_URL`），别默认它还是原来那个号。

这轮的板子实况（`sercmd.py COM8 ">carpet" 12`）：`nav=face reported=0 sent=0 wifi=0`，
烧写 `Hash of data verified`、编译 0 error —— 宫格 + 精简文案已经在这块板上跑着。

### 9.7 11-05 傍晚：不靠热点了，板子直接连 `aa123` —— 上报第一次跑通

他换了热点、让我们把圆屏也挪到电脑现在那张网（`aa123`，通道 11 = 2.4G，S3 连得上）。
**板子换网的正路不是 BLE 配网，是 Muse 自己留的那个开发覆盖**（`main/Kconfig.projbuild` 里的
`HOMEHUB_WIFI_SSID` / `HOMEHUB_WIFI_PASSWORD`，`main/app.c:2819` 那段就是它）：SSID 非空时
Link 直接join这个网、keeper 也不再去动 Wi-Fi，而且它**明确不写 NVS**。所以三条值都改在本机的
`build-muse-s3-175-carpet/sdkconfig`（gitignored）里，`idf.py build` 会继承它们、四层 defaults 不会盖掉：

```
CONFIG_HOMEHUB_WIFI_SSID="aa123"
CONFIG_HOMEHUB_WIFI_PASSWORD="……"        ← 密码只在这台机器上，任何情况下不进仓库、不进文档
CONFIG_SCREEN_LINK_URL="ws://10.50.174.165:8443"
```

⚠ 这条覆盖会**盖掉手机 App 的 8 位码配网**：这台机器上的板子从此开机就直连 `aa123`。
要回到配网那条路，把 SSID 改回 `""` 重编重刷一次。

改完 app-flash（`Hash of data verified`），串口一次就通：

```
I (5374) wifi:connected with aa123, aid = 2, channel 11, BW20
I (5677) link.wifi: got IP 10.50.174.29
I (7216) screen_link: ws 接入 ws://10.50.174.165:8443      ← §9.5 补的那条日志，第一次派上用场
I (7221) carpet: linked, contract v2
I (7330) carpet: sent page_report                          ← hello 之后的补报，不是等翻页才报
```

然后拿 `serseq.py`（**不复位**那份，能连着发好几条）在串口上驱了两次翻页，屏侧和服务端两侧读数一起对上：

| 动作 | 屏 `>carpet` | 彩排台日志 |
|-|-|-|
| 开机 | `nav=face reported=1 last=face` | `cmd page_report args={"page":"face"}` |
| `>page kids` | `nav=kids reported=2 last=kids` | `… {"page":"kids"}` |
| `>page vehicle` | `nav=vehicle reported=3 last=vehicle` | `… {"page":"vehicle"}` |

`reported` 是一个单调涨的计数器（每发一条 +1），所以这三行本身就证明**不是补报那一次**、
是真的每次翻页都在报。链路那行也第一次变成 `wifi=1 linked=1 contract=v2 gap_s=0 has_state=1 wd=0`，
彩排台那头同步显示 `展示端 1 台`。

**§11 步骤 1 到这里才是过了判据**（HANDOFF 那边同步改了）。之前三轮都卡在同一件事上，
但每轮卡的原因都不一样：11-04 是 ws 任务的栈开不出来（§9.5），11-05 中午是入站规则（§9.6 前半），
傍晚是网络根本不在一处（§9.6 后半）。这条链条值得记住的地方是：**上一轮的"只差 X"从来不是判据，
称过的读数才是。**

顺带两件：
- `dialog=手机在说`、`card=对话卡`、`emotion=担心` 这些值是帧里真来的，屏上那行"在画 X"跟着服务端
  的策略在换 —— 宫格 + 场景页 + 实时值这一套，现在是**接上服务端在跑**的状态，不是空页演示。
- 彩排台（`DemoDriver`）我重启过一次，并且**先把旧 JVM 的命令行存进 `D:\dev\tmp\driver-cmdline-1105.txt`**；
  现在它的日志落在 `D:\dev\tmp\driver-1105.log`，以后要认服务端那半边的证据就读这份文件。
  启动前记得 `gradle :simulator:installDist`：这台机器上 `install/lib` 里的 core jar 曾经是**旧的**
  （两个 sha1 不一样），直接用 `.bat` 会跑到旧契约上。


