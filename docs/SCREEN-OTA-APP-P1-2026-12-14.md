# 圆屏固件 OTA · App 侧一期（1.29.69）落地记录 2026-12-14

出处：台账 `reczz28lHlsXPJqM`（App 侧，P2，进行中）。
前置：屏侧方案稿 `SCREEN-OTA-ASSESS-2026-12-14.md`（屏侧机器）、
owner 拍板 1A/2A/3A、BLE 对接细节屏侧实核（GATT/命令）、
`pairing_encrypted` 信封与配对握手屏侧源码级对照（协议 v5，main/link_pairing.c、ble_server.c、pairing_transcript.h）。

约束（owner 原话口径）：不改固件、不改签名规则、遵守现有出包与闸门口径；
不动 main、不投递、不打扰 1.29.68 验收。

## 1. 一期范围（五条）

1. **版本查询与升级入口**：App 拉 `stable.json`（latest/url/sha256/size/notes），
   与屏当前版本（ws hello 的 `hello.fw`，git describe 形）比较，出「已最新 / 有新版」。
2. **触发升级**：BLE 配对信道发 `device.ota`（HTTPS URL 由 App 传，固件包**屏自己下**）。
3. **进度展示**：固件只有 4 个终态回执、无百分比 —— 界面**只给阶段名**，谁编百分比谁撒谎。
4. **升级后版本验证**：屏重启 → ws 重连 → 300s 窗口内 `hello.fw ≥ latest` 才算成功；
   比 latest 低是**回滚**、解析不了是**读不懂** —— 三件不同的事，不互相冒充。
5. **失败提示与重试**：每个失败态带人话原因，Retry 回 Checking 重走。

## 2. 状态机（core/screen/OtaFlow.kt，纯逻辑 + 假时刻测试）

```
Idle → Checking → UpToDate | UpdateAvailable | Failed(BAD_MANIFEST/MANIFEST_UNREACHABLE/SCREEN_OFFLINE)
UpdateAvailable →(点升级)→ AwaitingReceipt --3s无回执--> Failed(NOT_DELIVERED)
AwaitingReceipt → ota_starting → Downloading --180s没见重启--> Failed(DOWNLOAD_TIMEOUT)
                → ota_applied → Rebooting(300s窗) →(ws 重连)→ Verifying →(hello.fw)→
                    Success(≥latest) | RolledBack(<latest) | Failed(FW_UNREADABLE)
                → ota_skipped → UpToDate；ota_wifi_required → NeedsWifi；ota_failed → Failed(SCREEN_FAILED)
error_pairing_confirm_required / error_encryption_required → Failed(PAIRING_REQUIRED)（受理失败，不是流程态）
Failed/RolledBack/NeedsWifi →(重试)→ Checking
```

两条纪律：
- **3s 没回执 = 没递到**（NOT_DELIVERED），不拿"我发出去了"冒充"屏收着了"；
  计时从**命令真发出去**那一刻起（配对按键等待不算在里面）。
- ota_applied 后约 750ms 屏重启，**掉线是预期**，进 Rebooting 而不是报错。

## 3. BLE 密封层（core/screen/ble/，协议 v5 逐字规格）

- **信封** `{"action":"pairing_encrypted","session_id":<b64url 16B>,"counter":"<十进制字符串>",
  "ciphertext":<b64url>,"tag":<b64url 16B>}`（屏回执用 `type`）；**没有 iv/nonce 字段**。
- **AES-256-GCM**。nonce(12B) = direction(1B, 0=m2d/1=d2m) ‖ 0x00×3 ‖ counter_be64(8B)；
  counter 双方向各自从 0 独立计数、**严格单调、必须精确等于屏端期望值** —— 不符/解密失败
  **整会话重置重握手**（PairingHandshake.SessionReset），不静默重排。
- **AAD** = `hatch-link ble setup v1` + `|` + session_id + `|` + `m2d|d2m` + `|` + 十进制 counter。
- **base64url 无 padding**（`+→-`、`/→_`、去 `=`）。
- **密钥派生**：会话内临时 P-256 ECDH；salt = SHA256(mobile_nonce‖device_nonce‖transcript_hash)；
  HKDF-SHA256 extract(ecdh 共享点 X 32B, salt) → setup 根("hatch-link ble setup v1")
  → expand "mobile->device" / "device->mobile"（各 32B）。
  session_id = SHA256("hatch-link session id v1"‖transcript_hash‖ecdh) 前 16B 的 b64url。
  **密钥纯会话内存、不落盘**（HatchLinkCrypto 全部无副作用函数，落不落盘由调用方负责）。
- **握手**：明文 hello（version 5，pairing_auth fleet_ecdsa_p256_v1/none，mobile_pub 65B 0x04）→
  pairing_ready（device_pub/device_nonce/transcript_hash/session_id/device_proof）→
  信封内发 `{"action":"pairing_client_finished"}`（**精确单键**，多一个字段都不触发确认）→
  confirm_required → **用户短按屏上物理键** → 信封内 pairing_confirmed（fleet 带 sdk_token）→ READY。
- **READY 只有 120s**：device.ota 必须在确认后 120s 内发出，过期屏侧回
  error_pairing_confirm_required —— 那就重握手（用户再按一次键），不算升级失败。
- **命令** `{"action":"device.ota","url":"<HTTPS>","force":<可选>}`（命令名是 `device.ota` 不是 `ota`）；
  长命令分片 `[0xFE, idx, total, payload]`，屏重组上限 8KB，超规格的在发之前就拒。

## 4. 改动清单

| 文件 | 内容 |
|---|---|
| `core/.../screen/ScreenFwVersion.kt` | git describe 版本解析/比较（OTA 版本门） |
| `core/.../screen/OtaFlow.kt` | OTA 状态机（纯逻辑，假时刻） |
| `core/.../screen/ble/HatchLinkCrypto.kt` | nonce/AAD/base64url/HKDF/ECDH/AES-GCM seal-open |
| `core/.../screen/ble/PairingHandshake.kt` | 握手状态机 + 信封收发 + counter 纪律 |
| `core/.../screen/ble/ScreenOtaBleProtocol.kt` | device.ota 组装/0xFE 分片/回执解析 |
| `core/.../runtime/DemoRuntime.kt` | 增量钩子 `onScreenHello`（不动 onScreenReady 签名） |
| `apps/.../ScreenOtaStore.kt` | 编排：manifest/配对排队/超时时钟/状态投影 |
| `apps/.../ScreenOtaBle.kt` | GATT 传输（Service/RX/TX UUID + 分片 + 扫屏） |
| `apps/.../ui/ScreenOtaCard.kt` | 「我的设备」卡里的圆屏固件段（只给阶段不给百分比） |
| `apps/.../ui/SceneCards.kt` | 挂载点（配对怎么做之后） |
| `apps/.../AppRuntime.kt` | okhttp manifest 口子、BLE 持有、1s tick、入口三函数 |
| `apps/android/build.gradle.kts` | 129690 / 1.29.69 |
| 测试 | ScreenFwVersionTest(8) OtaFlowTest(17) HatchLinkCryptoTest(8) PairingHandshakeTest(8) ScreenOtaBleProtocolTest(8) ScreenOtaStoreTest(9) ScreenOtaRenderTest(5) |

## 5. 判据（本批自定，台账同口径）

- **① 版本门只认 fw 比较**：Success 必须 `hello.fw ≥ manifest.latest`（git describe 语义）；
  「ws 连上了」不算数；解析不了 = FW_UNREADABLE，比 latest 低 = RolledBack，不许混。
- **② 受理回执 3s 纪律**：3s 无回执 = NOT_DELIVERED；计时从命令发出起算，配对等待不计入。
- **③ 密封层逐字规格**：counter 十进制字符串且精确匹配、nonce 构造不自造 IV、
  base64url 无 pad、finished 精确单键、counter 乱/解不开→整会话重置；密钥不落盘。
- **④ 界面不编数**：进度只有阶段名，全界面不得出现百分比（ScreenOtaRenderTest 钉死）。

## 6. 留给联调的三个接缝（都是如实标注，不是没做完）

1. **fleet device_proof 验签**：需要 fleet 根公钥，屏侧对照没给 —— 默认校验器放行并出
   `ProofUnverified` 事件，拿到根公钥从 `PairingHandshake.deviceProofVerifier` 注入即可。
2. **HKDF 两段 expand 的拼法**：屏侧对照写的是 extract(..., info="hatch-link ble setup v1") +
   expand "mobile->device"/"device->mobile"，实现按 三段（extract → setup 根 → 双向 expand）落，
   拼法集中在 `HatchLinkCrypto.deriveKeys` 一处；联调对不上只动那里，nonce/AAD/base64url 是逐字规格不许动。
3. **transcript_hash 构造**：屏侧 pairing_transcript.h 的具体拼法没给 —— App 侧把屏送来的
   transcript_hash/session_id 当**权威值**用（salt 与 AAD 都用它），本地推导的 session_id 只做诊断对照。

## 7. 实跑记录（2026-12-14，真跑口径）

- **针对性测试（真跑）**：ScreenOtaStoreTest 9 + ScreenOtaRenderTest 5 = 14 用例 / 0 失败，EXIT=0。
  途中修过两处**测试桩**（实现没错）：假屏 pairing_ready 补 `device_proof`（fleet 口径必带，缺了握手就该拒）；
  finished 是信封里的密文，断言改成假屏拆信封比 `PairingHandshake.FINISHED_JSON`（精确单键），
  不再从线上明文里找字段名。另 UI 一处收紧：配对握手/等按键期间不放「升级」按钮（防手抖双发）。
- **全量闸门（7 任务）**：EXIT=0。用例数（XML 口径）core 768 / app 306 = 1074，失败 0、错误 0、跳过 0。
  其中 `:app:testDebugUnitTest` 本轮真跑（9m02s，306 全量），`:core:test` UP-TO-DATE（49 条 OTA core 用例
  在本轮早前真跑全绿后的最近一次执行计数）。
- **出包**：`tools/release_pipeline.sh` → OK，version=1.29.69 / code=129690，
  归档 `releases/1.29.69/`（carpet-sat-demo-1.29.69.apk，27,816,127 B，md5=1776c5f7ba8d85df27d42f8f7cc6f5e9）。
  **签名指纹 SHA-256 = 9d58de617ee60c3a73446dca961b07a6da0eeab74b888c250cdd3c798a2a7068**（与既定期望一致，cert=OK）。
  管线内部复核 tests_exec=core=from-cache / app=from-cache（计数同 1074/0，FROM-CACHE 只是 Gradle 缓存恢复，
  不冒充管线内真跑）。**未投递**（三件套仍按既定口径手动）。
