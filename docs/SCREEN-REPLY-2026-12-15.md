# 屏侧答复 · 2026-12-15（COORD §5/§6/§7.4/§8 + 协商档位）

> 出处：本机固件源码（muse 树，12-15 工作树）+ 台架。App 侧照旧读这份落盘文档协作。
> §7.4 与 §8 的两笔已实装（见 §A/§B），commit 分支见文末。

## A. §7.4 `spoke_end_ts` + `stop_by` —— **已实装**（能，见版本）

- 回答 §7.4 那一问：**能**。挂点 = 最后一块 `mic_chunk` 的 args，两个可选键，没带=现状口径，
  协议四表改动：`screen-link.md` 上行音频通道一节 +schema kind 无涉（mic args 本来自由形，文档补口径）。
- `spoke_end_ts`：收口**决策点**的 epoch 毫秒（`gettimeofday`，SNTP ntp.aliyun.com 同步后有效；
  **没同步上整键缺席** —— 屏不装假数据，App 的 fallback 分支照旧）。单位 ms 墙钟。
- `stop_by` 三值，与 §7.1 建议表同名字同语义：
  - `release` = 按住松手。**优先级高于判停**：免按键模式下人提前按键收口，记 release（区分"判早了"与"人自己收的"就靠这条）。
  - `vad_timeout` = 免按键自适应底噪判停（HF 窗 floor+8dB 那套，`muse_voice.c` 的 `end_now`）。
  - `capped` = 撞 8 秒采集上限（MIC_MAX_BYTES）。
- 读帧异常（`muse_audio_read` 失败 break）不 mark —— App 按现状口径走，不误记 capped。
- 台架验证钩：`>mictest`（造 2 秒 440Hz 音节）同走真收口姿势，串口出
  `@mic spoke_end turn=m-xxx stop_by=release ts=...` —— **没连线就能称**最后一块 args 挂没挂上。
- App 侧无需改：`TurnTrace.asrDone(turnId, spokeEndMs, finalSignal)` 接到键即出 TTFS/TTFA。
- 尾静音阈值那问 §7.4 第三条 12-02 已答过，口径不变。

## B. §8 photo_chunk 上行完成事件 —— **已实装**（挂在现有 event 通道，**许可位 ≥5**）

- 回答 §8 那一问：**能**，且**不加新 `t`、不升档**：`event{kind:"photo_saved",
  payload:{album_id, ok, w, h, bytes}}`，schema kind 枚举加性值。
  **许可位 = ack.protocols 报 ≥5 才发**（屏侧 on_ack 喂 `s_photo_event_cap`，断线清零）。
  **为什么不能无闸直发（更正本稿早先口径）**：App 侧 `EventPayload.kind` 是 kotlinx
  `@Serializable` 严格枚举（ScreenLink.kt L562 实核），老 App 收到 `photo_saved` 的
  decode 失败处理是 `conn.close(CLOSE_POLICY, "bad contract")`（ScreenLinkServer.kt
  L132 实核）——**COORD §8「老 App 收到只丢这一条」的原判不成立**，实情是整条链路被
  关掉、屏走 1s/2s/5s/10s/30s 退避重连，每推一张照片断一次。
- 所以 photo_saved 要和 App 的 EventKind 补值**同一版上线**（App `CONTRACT_VERSION`
  升 5、ack.protocols 随之报 5）：屏只在对面申报 5 时才发 —— 与 mic_chunk 的 v4 闸
  同一个形状：**App 先发版，屏侧安全默认不发**。
- 发送时机：拼装收齐、进环槽**之后**（链路任务里，照片锁外）。
- `ok` 的语义 = 组帧齐 **且** SOF 扫描拿到宽高。真解码在屏上 UI 渲染时才做（TJPGD 流式），
  SOF 扫描是收齐那一刻能拿到的最强"解码成功"代理；坏 JPEG 在这格就 `ok=false`，
  失败原因可分辨（§7.1 口径）。w/h = SOF 里的像素尺寸。
- App 拿它把「已写进发送通道」和「屏真的收齐了」钉成一句实证。屏没连线/对面没申报 5 时
  这条不上线（屏侧日志一行）——**照片显示不受影响**，这是遥测不是收图必要条件。
- 台架验证钩：`>phototest` 后串口出 `@photo event=photo_saved album=bench-N ok=1 472x472 ...`
  （**台架行不受许可位挡**——闸只挡上线那一半，没连 v5 App 时 App 侧少一条实证）。

## C. §6 `carpet_audio_live()` 到底判什么 —— 源码答复

**答：两者都不是，是第三种：播放任务的"还有声音要放"账面。**

- `carpet_audio_live()` 返回 `s_live`（carpet_audio.c L440-448）。`s_live` 在**收到
  audio_chunk 块**时置 true（L195，`s_live = !s_uplink`——上行攒账时收到也不置），
  在播空（`s_wrote == s_played`，L303）/清账/abort 时置 false。
- 所以它**不是**"收到过 chunk"的幂记（播空就 false），也**不是**"PCM 此刻在 DAC 上"
  的逐拍证（句间空档瞬间 false，但节目没完）。
- 判"节目没完"要用 `carpet_audio_busy()`（L458-465：`s_live || 账没放完`）——
  12-11 #11 那轮就是这两者的差别（句间空档 live=false 被当插话窗口，自听风暴）。
- App 侧若要"真的在出声"的闸，用 busy 不要用 live；要"这一拍有没有声"，用 live。

## D. §5 守护灯读哪个字段 —— 源码答复

**答：灯不读 `state.sentinel.armed`。灯读的是 `event` 帧。**

- `on_event()`（carpet_link.c L732）：**只有守护类 kind 点灯** ——
  `sos_triggered / sos_acked / sos_failed / sos_cancelled / fence_enter / fence_exit /
  sentinel_motion / downlink_msg`（L731 注释原话 + 代码逐 kind 拼中文句）。
  `link_switched / sat_visible / track_reset` 是信息帧，**不点灯**只留日志（L770）。
- `state.sentinel.armed` 屏侧**没有消费**（全树无此键的读取）——布防状态若要上屏，
  是 state.ui 的活，不是灯的活。
- 现场布防后 1 秒内该亮的条件：App 发 **`event{kind:"sentinel_motion"}` 或围栏/哨兵类
  事件**（带去重 event_id），不是 state。若现场布防只发了 state 不发 event，灯不亮是
  **按契约的正确行为**——要它亮，App 侧补发一条布防确认 event 即可（建议 kind 用
  `sentinel_motion` 或加性新值 `sentinel_armed`，屏侧 on_event 加一个空 payload 分支即可）。

## E. `hello.protocols` 协商档位（§3/§5.2 欠的那个数）

- 屏侧 hello 报的是编译期表：`SCREEN_LINK_CONTRACT_MIN..MAX`（screen_link.h），
  `>carpet` 的 `contract=v%d` 显示的是**协商回来的** negotiated（carpet_link.c L975-977，
  runbook §2 已写对数方法）。
- **本轮构建的树**：MAX 含 v4（mic 上行）+ photo_chunk（骑 command，无档位）。
  真机读数台架出：`>carpet` 一行即答（见验证计划）。owner 手上那台装机版本 12-01 刷
  `4,063,232 B` 那版，`hello.protocols` 实报数以真机 `>carpet` 为准，本轮不代答。

## F. 验证计划（台架，本轮已排）

1. 增量构建（跑着，`D:/dev/tmp/build_mic_1215.log`）
2. 刷机 COM8 → `>mictest`：称 `@mic spoke_end ... stop_by=release` + 帧数对数
3. `>phototest`：称 `@photo event=photo_saved ok=1 472x472`
4. `>carpet`：抄 negotiated 档位进台账（§E）
5. 真链路两键/saved 事件的 App 侧复测：等 App 在线窗口（owner 配合，与 OTA 联调窗口互斥安排）

## G. 版本与分支

- **版本口径 12-16 已改**（原"999.0.0 不动"随 1000.0.0 包作废一起废止）：app 版本 =
  `version.txt`，基线 **v0.1.0**、OTA 联调测试包 **v0.1.1**（parse_ver 认 v 前缀，过版本门免
  force）；version.txt 已回退 v0.1.0（防后续本地构建误刷堵版本门）。给 App 的版本口径见
  `SCREEN-OTA-FIELDTEST-2026-12-14.md` §1/§2（托管=Qoder Sites 国内域，已上线）。
- 本轮 patch 的 commit：`screen-mic-stop-20261215` @ **d74e39c**（patch 51 节 verify + 协议
  md/schema + 本答复文档）。
- **不动 main、不动 1000.0.0 旧包口径**（ota-test-pkgs 分支已由 OTA 线换版 v0.1.1 @ 5eb3e3c，
  仅留 jsDelivr 备用源）。
