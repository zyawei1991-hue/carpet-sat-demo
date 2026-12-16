# OTA 一期真屏联调备料（2026-12-16 按拍板更新版本口径与托管）

> 本轮只备料。方案主稿见 `SCREEN-OTA-ASSESS-2026-12-14.md`。
> 12-16 变更：①版本口径从 999/1000 假数改为 **v0.1.0 基线 / v0.1.1 测试包**（App 侧实测报
> "版本清单不合法：字段缺或版本号看不懂"，双方口径统一为 vX.Y.Z）；②托管从 GitHub raw
> 改为 **Qoder Sites**（国内域 qoder.com.cn，App 侧实测 raw 可达性差）；③基线含 mic/photo
> 收口两键 + photo_saved 许可位（owner 拍板"按最新版本固件做"）。

## 1. 版本口径（两套，别混）

- **app 版本**：`esp32/version.txt` → esp_app_desc → BLE `device_info.version` / link 配对
  `firmware_version` / OTA 版本门（parse_ver 认 `v` 前缀、逐段数值比较）。
  当前基线 = **v0.1.0**；联调测试包 = **v0.1.1**（> 基线，过版本门免 force）。App 侧看到的
  就是这个字符串，带 v 前缀。
- **link 协议版本**：`muse-0.1.0`（固件常量，**永不动**）。这是配对握手里的协议档位标识，
  不是 app 版本 —— App 侧判"屏升级没升级"只看 app 版本（v0.1.0 → v0.1.1），别拿 muse-0.1.0 当判据。
- 旧口径 999.0.0/1000.0.0 作废（12-14 的 1000.0.0 测试包不再使用）。

## 2. 测试包（已产出并复核，2026-12-16）

- 签名：构建即自动签名（CONFIG_SECURE_BOOT_BUILD_SIGNED_BINARIES=y + dev_signing_key.pem），
  espsecure verify-signature block 0 valid（RSA，v5.7.0 实核）。
- 产物（实核回填）：
  - 基线 `muse-gadget-v0.1.0.bin`（COM8 刷机备用；App 报错在清单层、屏端未见 unknown_action，
    是否需要刷基线待 App 侧复测后定）：4,132,864B，bin 头版本串 `v0.1.0`，签名 valid，
    存 `D:/dev/tmp/ota_pkg_1216/`
  - 测试包 `muse-gadget-v0.1.1.bin`（**12-16 晚 v2 重出**：修复 hello fw 版本串来源——
    `carpet_link.c` `.fw` 改读 `esp_app_get_description()->version` 跟随 version.txt 单一来源，
    `sdkconfig.carpet` 的 CONFIG_SCREEN_LINK_FW 同步 "v0.1.0"；此前 App OTA 页
    `current=muse-0.1.0` 报错即此字段双源漂移所致）：
    - 版本：v0.1.1（bin 头 0x30 版本串实读）
    - 大小：4,132,864 B
    - sha256：`fcbaaf11a6cb089831fab3e951201fc117cc9db7e4c0dd5752efc6723d9eead9`
    - 签名：block 0 valid（RSA）
    - 存 `D:/dev/tmp/ota_pkg_1216/`
  - stable.json（已上线，内容与托管一致）：
    ```json
    {
      "latest": "v0.1.1",
      "url": "https://muse-ota-pkg-pfx9xy3gfer.qoder.zone/ota/muse-gadget-v0.1.1.bin",
      "sha256": "fcbaaf11a6cb089831fab3e951201fc117cc9db7e4c0dd5752efc6723d9eead9",
      "size": 4132864,
      "notes": "OTA 一期联调测试包 v2（修复 hello fw 版本串来源：跟随 version.txt 单一来源，报 v0.1.1；含 mic 收口两键+photo_saved 许可位）"
    }
    ```
- **托管实测（2026-12-16 本机）**：`https://muse-ota-pkg-pfx9xy3gfer.qoder.zone/ota/stable.json`
  HTTP 200；bin GET HTTP 200 application/octet-stream content-length=4,132,864
  accept-ranges=bytes（x-oss-request-id 在位，走 OSS 存储）；**全量下载 sha256 与清单逐字节一致**
  （本机复检，比 GitHub raw 时代多一道全量校验，国内域无代理坑）。首版草稿少 stable.json
  已补齐重发；访问策略已从 private 切 public。
- 注意：测试包与基线**同源同代码**，仅版本号不同 —— 验证的是 OTA 全链路而非功能变化。

## 3. Manifest 与托管（Qoder Sites，国内域）

stable.json 五字段（`latest / url / sha256 / size / notes`）不变；**App 侧报"字段缺"说明他们对
清单 schema 另有期望，字段对齐以飞书群沟通结果为准**，本节按沟通结论更新。

- 托管：Qoder Sites（**已上线**：`https://muse-ota-pkg-pfx9xy3gfer.qoder.zone`，公网可读，
  公网 CA 证书满足屏侧 HTTPS-only + crt_bundle 约束）。
- 屏侧约束（实核不变）：ota.c 走 esp_https_ota 必须 HTTPS（ALLOW_HTTP 未开）；证书走
  ESP x509 bundle（公网 CA）—— qoder.site 的证书直接可用；自签不可用。
- URL 给到屏的路径不变：App 读清单 → BLE `device.ota` 下发 `url` → 屏自拉包。
- jsDelivr 镜像不再是兜底首选（同样有国内可达性问题）；真兜底 = 台架 USB 刷机链。

## 3. 联调清单

前置：

- 查屏当前版本：串口 boot log `App version: v0.1.0`（probe_boot.py 复位后抓），或 BLE link 握手
  firmware_version 字段（注意 §1 的两套口径：app 版本 v0.1.0 可变，muse-0.1.0 是协议版本永不动）。
- WiFi：屏连手机热点且热点可出公网（先在手机浏览器开清单 URL 验可达）。
- 手机端：App 具备配对 confirmed 态 + 发 device.ota（含敏感命令确认流程）的能力。
- 兜底工具：台架刷机链（flash_carpet10.cmd，COM8）在位——失败可物理刷回。

步骤：

1. 配对：App 与屏走标准配对，物理键短按确认（唯一需要人工按键的时点；OTA 下载/写入全程无按键）。
2. 下发：App 发 `device.ota`（加密信封，url=https://...，force 可不带——v0.1.1 过版本门）。
3. 下载+写入：屏串口盯 `ota: incoming version=v0.1.1` → 流式下载写 ota_1（期间 UI 有周期性 flash 擦写卡顿，翻页/动画会顿，App 应提前提示用户「升级中请勿断电」）。
4. 重启：`applied v0.1.0 -> v0.1.1, rebooting` 后 750ms 自动重启。
5. 对账：重启后串口 `App version: v0.1.1`；300s 内控制 WS 连上 = 健康检查过 = ota_verify mark valid；心跳正常。

判据：

- 成功：BLE 收到 `ota_applied`（重启前）→ 重启后版本对账 v0.1.1 → ws 重连 → 心跳 wifi=up。
- 失败（写入侧）：BLE `ota_failed` + detail（url 不通/证书拒/版本门 SKIPPED→`ota_skipped`）。
- 回滚触发：applied 后重启进新槽 PENDING_VERIFY 态，300s 内 ws 未连上 → bootloader/app 自动回退旧槽重启（`rollback and reboot` 日志）。

UI 卡顿预期：下载阶段基本无感（网络空闲等），**写入阶段每块 flash 擦写会造成可见顿挫**（约分钟级总时长），提前告知 owner 属正常。

## 4. 风险兜底

- 双槽确认：串口看启动日志 `ota_0`/`ota_1` 分区名，或 `esp_ota_get_running_partition` 日志；现固件跑在 ota_0（余 1.46%），OTA 包写入 ota_1。
- 自动回滚验证法：真回滚一旦发生，回退后版本仍是 v0.1.0 且 ws 恢复——对账时若版本没变但发生过 applied+重启，即走了回滚，查串口 `rollback` 字样定位原因（多为 300s 内 ws 没连上：热点断了/信号差）。
- 失败恢复：OTA 失败不破坏 ota_0 运行槽（esp_https_ota 只写备用槽），屏照常运行 → 直接重试即可；极端坏槽/无法启动 → USB 台架刷机兜底（flash_carpet10.cmd，零硬件改动）。
- 版本门坑：回滚后屏仍是 v0.1.0，重试同一 v0.1.1 包可直接再推（版本门只比 running vs incoming）。
