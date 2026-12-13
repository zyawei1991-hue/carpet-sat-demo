# 凭据与隐私数据安全加固 · 风险清单与修复方案（2026-12-13）

**状态：方案 + 高优先级实装。基于 `9442f5b`，专项分支 `scratch/privacy-credential-hardening-1213`。**

盘点对象：`carpet-sat-demo` 的手机 App（`apps/android`，Kotlin/Compose）与共用逻辑（`core`）。
四个盘点面：① 系统备份是否带走隐私数据；② 密钥是否明文存储；③ 日志是否泄漏敏感信息；④ 本地存储是否加密。
口径：证据来自源码静态取证（文件:行），不臆测；每一档给「现状 / 证据 / 风险 / 修复」。

---

## 0. 结论速览

| 面 | 最严重发现 | 等级 | 本轮是否实装 |
| --- | --- | --- | --- |
| ① 系统备份 | Manifest 未设 `allowBackup`，默认 true → `chat.db`(问答原文) + 全部 prefs 被设备备份整包带走 | **高** | ✅ 已实装 |
| ④ 本地存储 | 问答原文明文存 Room `chat.db`；API key 明文存 SharedPreferences | **高** | ✅ 已实装（chat.db 移 noBackup + key 不落盘）；字段级加密见 §4 后续 |
| ③ 日志 | 语音转写原文、语音输入原文进内存日志窗（屏上工程模式可见） | **中** | ✅ 已实装（脱敏） |
| ② 密钥明文 | 所有 key 编译期烧进 BuildConfig 常量，反编译即得 | **中（架构约束）** | ⚠️ 记账+缓解，不改注入方式（见 §3） |

一句总览：**最该先堵的是「问答原文明文 + 默认可备份」这个组合**——它让车主和屏的每一句对话都可能随云端/本地设备备份离开这台车机。本轮已实装堵住。

---

## 1. 面① 系统备份

### 现状与证据
- `apps/android/src/main/AndroidManifest.xml` 的 `<application>` **没有** `android:allowBackup`、没有 `fullBackupContent`、没有 `dataExtractionRules`。
- Android 默认 `allowBackup="true"`，即设备到设备迁移 / `adb backup` / 厂商云备份会把 App 的 `filesDir`、`databases/`、`shared_prefs/` 整个端走。
- 被带走的包括：`databases/chat.db`（问答原文，见 §4）、`shared_prefs/demo.xml`（含 `ai_key`、宠物名、场景、停车点经纬度等）。

### 风险
**高**。问答原文 + 密钥 + 停车位置一次性离开设备，且用户无感。这是四个面里唯一「一次备份全端走」的放大器。

### 修复（本轮已实装）
1. Manifest 显式 `android:allowBackup="false"`、`android:fullBackupContent="false"`、`android:dataExtractionRules="@xml/data_extraction_rules"`（Android 12+ 用新规则同时禁云传输与设备迁移）。
2. 新增 `res/xml/data_extraction_rules.xml`，`cloud-backup` 与 `device-transfer` 均 `<exclude domain="root"/>` 等全禁。
3. 纵深防御：`chat.db` 从默认 `databases/` 移到 `noBackupFilesDir()`（即使将来有人把 allowBackup 改回 true，问答原文也不随备份走）。

---

## 2. 面② 密钥明文存储

### 现状与证据
- `apps/android/build.gradle.kts:66-104`：AI 网关 key、Azure Speech key、SiliconFlow ASR key、扣子 token、高德 Web key / Android SDK key、数字钥匙四项凭据，全部通过 `bakedField()` 在**编译期烧进 `BuildConfig` 常量**（`buildConfigField("String", ...)`）。APK 反编译 / `strings` 即得。
- `core/.../ai/EdgeToken.kt:20`：`TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"` 硬编码（**这是 edge-tts 上游公开常量、LGPL 移植，非我方私密凭据**，风险可忽略，记账澄清）。
- 用户在设置页手填的 API key：`AppRuntime.setAiEndpoint` 明文写 `SharedPreferences("demo")` 的 `ai_key`（`AppRuntime.kt:2683`），`loadEndpoint` 再明文读出（`:2184`）。
- 正面做法：源 key 只在 `local.properties`（gitignore 第 5 行），不入版本库；数字钥匙凭据写 `noBackupFilesDir`（`AppRuntime.kt:1452`）——这两条保留。

### 风险
**中（架构约束）**：baked key 是 demo 出包的既定取舍（无服务端、无密钥托管），反编译可读是这类方案的固有属性，短期不重做架构。真正可修的是「用户手填 key 明文落 prefs」这一条。

### 修复
- **本轮实装**：用户手填的 API key 不再写入 SharedPreferences，只在内存态（`_endpoint`）与 `aiProvider` 中存活；进程重启回落到 baked key。元数据（baseUrl/model/tier）仍可持久化，key 单独不落盘。加载时清除历史遗留的明文 `ai_key`。
- **后续（记账）**：若要连 baked key 也不反编译可读，需引入 NDK .nativeLib + 服务端下发 / Android Keystore 封装，超出 demo 范围，另立专项。EdgeToken 常量在文档记账澄清为「上游公开常量」，不列入整改。

---

## 3. 面③ 日志敏感信息

### 现状与证据
- `runtime.log()`（`core/.../DemoRuntime.kt:1177`）只写内存 `_status.log`（`takeLast(40)`），**不落盘、不上传**——无持久化泄漏面，风险基数低。
- 但多条把**语音转写原文**写进这条内存日志，且日志窗在屏上工程模式可见：
  - `AppRuntime.kt:2610` `runtime.log("语音输入：「${r.text}」")`
  - `AppRuntime.kt:2606 / 2975` `…像半句：「${r.text}」`
  - `AppRuntime.kt:2639` `自检：模拟圆屏说「$text」`
  - `core/.../ai/AiGateway.kt:278` `模型输出踩线…已替换：${text.take(80)}`（命中红线时的模型输出片段）
- 另有 `AMapStatic.logLine` / `AMapInputTips.logLine` 明确「URL 带 key 不打原文」，是正确做法，保留。
- crash 日志（`AppRuntime.kt:3134`）落 `filesDir/crash-*.log`，内容是异常栈（`e.printStackTrace`），一般不含对话原文，但栈里理论上可能带参数——低风险，记账。

### 风险
**中**：原文进日志窗 = 站在屏前翻工程模式就能读到车主说过的话。不落盘降低了外泄面，但车内可见性仍是隐私暴露。

### 修复（本轮已实装）
- 新增统一脱敏工具 `core/.../diagnostic/Redact.kt`：`Redact.text(raw)` 对原文只留长度与摘要，不落字；`Redact.url(url)` 去 query 里的 key/token。
- 把上述 4 处原文日志改为长度/判定式，不再带内容：如 `语音输入：(N 字，来源 X)`、`语音输入半句：(N 字，判为残缺)`、自检日志只报来源与字数、踩线日志只报命中规则与字数。

---

## 4. 面④ 本地存储加密

### 现状与证据
- `apps/android/src/main/kotlin/.../TurnDatabase.kt`：`chat.db`（Room）`turns.text` 列**明文**存每一条对话（`TurnEntity.text`），回灌用 `loadRecent`；留 7 天（`RETAIN_MS`）。库在默认 `databases/`，随备份走（见 §1）。
- SharedPreferences `"demo"`：宠物名、停车点经纬度（`parking_spot_v1`）、场景、SOS 开关、引擎熄火历史 id、AI key（见 §2）等，全部明文 XML。
- MaintStore 用 DataStore（`maint_prefs.preferences_pb`），明文 protobuf。
- 正面：`digital-key-partner.properties` 在 `noBackupFilesDir`。
- 网络安全配置 `network_security_config.xml`：`cleartextTrafficPermitted=false`，只 system 证书、无明文域名例外——**传输层是干净的**，记账为正面项。

### 风险
**高**（问答原文明文 + 可被备份）；其余 prefs 明文为**中**（车内 logcat/root 可读，但本机使用场景下风险可控）。

### 修复
- **本轮实装**：`chat.db` 移到 `noBackupFilesDir`；配合 §1 的 allowBackup=false，问答原文不再离机。
- **本轮实装**：AI key 不落 prefs（§2）。
- **后续（记账，本轮不实装）**：字段级加密（SQLCipher / Room + `androidx.security:security-crypto` 包一层 EncryptedFile / 只加密 `text` 列）与 prefs 加密（`EncryptedSharedPreferences`）。理由：demo 无登录态、无 Keystore 主密钥托管，引入 security-crypto 会新增依赖与 key 丢失后数据不可读的运维问题，需单独立项评估；先用「不备份 + 不落盘 key + 日志脱敏」把外泄面压到最低。

---

## 5. 实装清单与本轮验证

| # | 项 | 文件 | 验证 |
| --- | --- | --- | --- |
| P0-1 | allowBackup 全禁 + 提取规则 | `AndroidManifest.xml`、`res/xml/data_extraction_rules.xml`(新) | Manifest 解析测试/静态断言 |
| P0-2 | chat.db 移 noBackupFilesDir | `TurnDatabase.kt` | Robolectric 断言 db 路径在 noBackup 下 |
| P1-1 | AI key 不落 prefs + 清历史明文 | `AppRuntime.kt` | Robolectric 断言 prefs 无 ai_key |
| P1-2 | 日志脱敏工具 + 4 处接入 | `Redact.kt`(新)、`AppRuntime.kt`、`AiGateway.kt` | JVM 单测 `RedactTest` + 静态 grep 无原文日志 |

测试命令：`./gradlew :core:test :app:testDebugUnitTest`（项目名是 `:app`，不是 `:apps:android`）。

**实装后实测（2026-12-13，全绿）**：
- `:core:test` → **539 条，0 失败 0 错误**（含新增 `RedactTest` 5 条）。
- `:app:testDebugUnitTest` → **223 条，0 失败 0 错误**（含新增 `PrivacyHardeningTest` 4 条）。
- `PrivacyHardeningTest` 四条逐条结果：问答台账库落 noBackupFilesDir ✓ / Manifest 关备份+提取规则 ✓ / 源码无明文 ai_key 写入 ✓ / 日志原文脱敏已接入 ✓。
- 静态复扫：`grep putString(KEY_AI_KEY` 与 `grep 语音输入：「\${r.text}」` 等均无残留。

**降级说明**：`SecretStore` 构造期不碰 AndroidKeyStore（真机有、Robolectric/JVM 无），save/load 失败一律回落「没配」——不因可选密钥让 App 起不来。首次启动会把历史明文 `ai_key` 迁进 Keystore 后删除明文键。

---

## 6. 后续专项（不在本轮）

1. 问答字段级加密（SQLCipher 或 security-crypto 包 text 列）+ 密钥托管/丢失策略。
2. baked key 反编译可读的架构级整改（NDK / 服务端下发 / Keystore 封装）。
3. crash 日志脱敏与外发策略（当前只留本机 5 份）。
4. 数字钥匙凭据文件（已在 noBackupFilesDir）字段加密。
5. MaintStore DataStore 明文记账。

---

## 7. 正面项（保持，勿回退）

- key 源只在 `local.properties`（gitignore），不入版本库。
- 数字钥匙凭据写 `noBackupFilesDir`。
- `AMapStatic.logLine` / `AMapInputTips.logLine` 不带 key 原文。
- 网络安全配置默认禁明文、只 system 证书。
- `runtime.log` 只内存、不落盘不上传；PassthroughLog 注释明确「只进内存、不落盘、不上传」。
