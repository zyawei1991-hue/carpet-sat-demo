# 0ca 本机出包流水线（P2 CI/CD · A 方案）· 落地记录 2026-12-13

出处：台账 `reczz28damGnzqLW`「CI/CD 流水线」（P2，App 侧，历史承诺，行内原本无范围无判据）。
owner 12-13 拍板选 **A 方案**（本机一条命令流水线），B（GitHub Actions）没批；
含签名产物的完整 CI 因撞「签名材料不外传」红线不提。

## 1. 命令入口

```
tools/release_pipeline.sh                    # 闸门 → 签名出包 → 自动校验 → releases/<版本>/ 归档
tools/release_pipeline.sh --sample-notify    # 静态失败通知样例（不构建、不发送）
tools/release_pipeline.sh --selftest         # 用假失败实测通知脱敏（不构建、不发送）
RELEASE_NOTIFY=0 tools/release_pipeline.sh   # 失败也不发通知（照样落文件）
```

## 2. 流水线形态（六段，串成一条命令）

1. **出包前校验**：`versionName`/`versionCode` 从 `apps/android/build.gradle.kts` 解析得出来、`gradlew` 在、记下 git HEAD/分支。
2. **闸门段**：先删两个 `test-results` 目录（保证计数是本次实跑），再跑七项
   `:core:test :app:testDebugUnitTest :app:assembleDebug :app:verifyBackupPolicy :app:verifyCleartextPolicy :app:verifyApkAndroidCompat :app:verifyKeystorePolicy`。
3. **签名出包段**（闸门没绿不进来）：`:app:verifyReleaseSigning :app:packageDemoApk`。
   签名规则一个字不改：仍是本机 `keystore.properties` + `carpet-release.keystore`，材料不出机。
4. **出包后校验**（四项，任一不过按失败停）：
   - 包在 `dist/carpet-sat-demo-<版本>.apk`；
   - `md5sum` 与 gradle 打印的 `MD5=` 对账（两边独立实称）；
   - `aapt2 dump badging` 读回的 versionCode/versionName 与 gradle 解析值一致；
   - `apksigner verify --print-certs` 的 cert SHA-256 = `9d58de61…a7068`（.59–.68 逐字符同值；这条就是"签名不变/覆盖安装"的机器化）。
5. **归档** `releases/<版本>/`：APK 拷贝、`checksums.txt`（版本/例数/MD5/签名指纹/git）、`gate.log`、`pkg.log`、`aapt2-badging.txt`、`cert.txt`、`counts.txt`。
6. **失败通知（脱敏）**：任一段红 → 发飞书群（bot，`oc_30ee…`），内容只有 版本 + 阶段 + 原因 + **红的用例全名和异常类** + gradle 任务行；
   **不带** failure message、不带断言值、不带堆栈 —— 1.29.67 踩过：JUnit 会把 expected/actual 原样写进 test-results，真密钥就跟着出去了。

## 3. 与现有 0ca 出包流程的关系

替代的是"手工串七步 + 手工对签名指纹"那段；**不替代** owner 拍板、装机、现场称。
台账写入不进脚本（写表要防重 + 人确认），投递三件套（text/notes/apk）仍手动发。
跑的机器就是这台天翼云 0ca（JDK 17.0.20.1 + SDK 36.0.0），与历次出包完全同环境。

## 4. 判据（本批自定，台账同口径）

- **① 一条命令全链**：一次执行必须走完 闸门→签名出包→校验→归档，中途任何一步红就停，且**红在闸门就绝不进签名段**。
- **② 签名断言机器化**：出包后 cert SHA-256 必须等于 `9d58de61…a7068`，对不上当失败（人工肉眼比指纹这一步取消）。
- **③ 通知只给名字不给值**：失败通知里只允许 用例全名 + 异常类名；断言值/消息体一个字不外发（`--selftest` 用带假密钥的失败节点实测过）。
- **④ 边界不越**：签名材料不出机、台账不进脚本、不投递、不加 GitHub Actions。

## 5. 实跑记录（2026-12-13 23:28–23:30，当前版本号 1.29.68，未投递）

一条命令 `bash tools/release_pipeline.sh` 走完全链，**RESULT: OK，退出码 0**：

- **闸门段**：core 719 + app 292 = **1011 例，0 失败 0 跳过**。
  如实记一笔：本轮两个测试任务是 **build cache 命中**（`FROM-CACHE`，输入自 17:2x 那轮真跑之后没变），
  XML 是缓存恢复的——计数一样准，但"真执行测试"的是 17:2x 的 `BUILD SUCCESSFUL in 7m24s` 那轮；
  四个 `verify*` 任务（backup/cleartext/androidCompat/keystorePolicy）是真执行的。脚本从这轮起会在
  `counts.txt` 里记 `tests_exec=real|from-cache`，不让人误以为每次都重跑。
- **签名出包段**：`verifyReleaseSigning` + `packageDemoApk` 真执行，`BUILD SUCCESSFUL in 26s`。
- **出包后校验四项全过**：包在 `dist/carpet-sat-demo-1.29.68.apk`；MD5 gradle 打印 = 本机 `md5sum` 实称
  同值 `84f2bf5e18d9870cbd784cac9e8bcc66`；`aapt2` 读回 `versionCode='129680' versionName='1.29.68'` 与解析值一致；
  `apksigner` cert SHA-256 = `9d58de61…a7068` = 脚本内常量（**签名断言机器化这条过了**）。
- **归档样例** `releases/1.29.68/`：`carpet-sat-demo-1.29.68.apk`、`checksums.txt`、`counts.txt`、
  `gate.log`、`pkg.log`、`aapt2-badging.txt`、`cert.txt`、`git-head.txt`（356d50b…）、`git-branch.txt`。
- **失败通知样例**（本轮成功所以没真发）：`releases/notify-sample-failure.txt`（静态文案样例）+
  `releases/_selftest/notify-selftest.txt`（`--selftest` 用带假密钥的失败节点实测脱敏：通知里有
  `FakeSelfTest#boom — java.lang.AssertionError`，断言值 `shhh-do-not-leak` 一个字没出现）。
- **一个实称发现**：同代码两次构建 APK **尺寸完全相同（27,772,387 B）但 MD5 不同**
  （17:36 `c16f5a02…` vs 23:30 `84f2bf5e…`）——构建非确定性（zip 时间戳等）。
  所以 MD5 只对"这一个产物"做对账（gradle 打印 vs md5sum），**跨构建身份认签名指纹 + versionCode**，别拿 MD5 当版本身份证。

## 6. 不扩批

GitHub Actions（B 方案）没批，本轮不做；台账写入与投递仍人工；
`releases/<版本>/` 只是本机归档，不是对外交付包 —— 对外投递仍走既有三件套流程。
