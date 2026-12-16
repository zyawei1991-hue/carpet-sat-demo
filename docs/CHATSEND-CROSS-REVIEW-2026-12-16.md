# 会话式消息发送第一批·独立交叉复核意见（2026-12-16）

- 复核对象：`scratch/ydjty-chatsend-1216`
- 提交：`6f130984760c9cebc4b74ea44a83ad302165f415`（2026-12-16 11:42:44 +0800，zyawei1991-hue）
- 基线：`399d17792f96053547bcb73a88b1022a26631a27`
- 变更面：4 文件 +177/-2（ChatSendRouter.kt 新增 / HomeShell.kt / HomeViewModel.kt / ChatSendRouterTest.kt 新增）
- 复核人：新机2（YdyWb）交叉复核 · 台账 reczz28dbAZs6PIy
- 复核方式：只读审查 + 临时 worktree 合流实测（不落任何交付分支、不改被测代码、未合并）

## 总结判定：PASS（附 3 条合流提醒，均非阻塞）

四点核查全部通过，合流态 25 项单测全绿。无越界、无红线撞线、无合流冲突。下列提醒需在并 1.29.74 时处理，不影响本批判定。

---

## ① 意图路由：PASS

`ChatSendRouter.classify` 三路齐备且优先级正确：

- 空串 → `Ask`；
- `PHOTO_HINTS.any{contains}` 命中 → `Photo`（7 个词：看照片/看张照片/看一张照片/发照片/发张照片/推照片/给它看）；
- 再走 `PRESET_HINTS` 逐个 `indexOf`，剥命令壳与前缀标点取正文 → `Preset`；
- 兜底 `Ask`。

**看照片优先判成立**：`PHOTO_HINTS.any` 在 `PRESET_HINTS` 循环之前执行，"给它看张照片"不会被拆出"发"字误判为 Preset。命令壳剥离对全角/半角冒号、逗号都做了 `removePrefix`，边界处理到位。

`HomeViewModel.submit` 三路落点正确：Preset → `app.sendPreset(payload)` + `say(registerLine)`；Photo → `onPickPhoto()` 回调（VM 不持 ActivityResult）；Ask → 原有 `ask()`。`HomeShell.submitDraft` 统一出口、提交后清 draft，与改动前行为一致。

- 提醒①（低，覆盖观察）：测试用例未覆盖"同时含照片词与消息词"的输入（如"给它看照片，顺便发条消息报平安"）对看照片优先判的钉死。当前代码逻辑正确，建议补 1 条交叉断言固化优先级，防后续改词表时回归。

## ② ChatSendRouterTest 4 用例覆盖：PASS

4 用例与任务点一一对应，实测 `tests=4 / failures=0 / errors=0`：

1. 看照片 4 种说法 → `Photo` 且 payload 为空；
2. 发条消息剥壳 → 正文精确匹配（含全角冒号、无标点、"转告："三种形态）；
3. 普通问句与空串/纯空格 → `Ask`；
4. 发给谁 + 登记回执红线断言。

**红线断言双锁成立**：用例内 `taskBanned=[对方收到,已送达,已读]` 与 `SosCopy.BANNED`（已送达/发送成功/送达成功/救援已在路上/救援队已在路上/平台已受理/一定没问题）两套词表都逐行 `contains` 扫描；`targetLabel("它"/"小墨")`、`registerLine(...)` 四句均不撞线，且断言 `经卫星`、`报平安` 关键字样在位。核对 `SosCopy.BANNED` 实际定义（`core/.../link/SosCopy.kt`）与测试引用一致，非空表、非空跑。

## ③ 越界与回归：PASS

`git diff --name-status 399d177..HEAD` 精确核对：仅 4 文件，全在 `app/ui` 与 `app/ui/viewmodel` 及测试目录。

- **协议层 / 固件 / AppRuntime 零改动**：`AppRuntime.kt`、`core/`、`simulator/` 均未进入变更面。Router 只调用现成门（`setAlbumPick`/`sendPreset`/`say`/`petCalled`），未扩发送链路。
- **回归等价性**：`HomeShell` 原两处 `onSubmit` 均改为 `submitDraft()`，Ask 路径仍走 `vm.ask(text, tutorMode)` 且仍清 draft，行为等价；快捷问句 Chip 保持直连 `vm.ask` 不变。
- **依赖支撑**：`androidx.activity:activity-compose:1.8.2` 提供 `PickVisualMedia`/`PickVisualMediaRequest`，编译通过。
- **实测回归**（合流态）：HomeScreenRenderTest 6/6、SatMessageChatTest 6/6、SatPhotoChatTest 9/9 全绿，新增两颗 Chip 未造成渲染/发送链路回归。

## ④ 与假 provider 合流兼容性：PASS（编号需澄清，见提醒②③）

- 交付线 `scratch/ydjty-chatsend-1216` 与**同基线假 provider 线** `scratch/ydjty-fake-ai-provider-1216`（HEAD `80600b9`，2026-12-16，基于同一 `399d177`）做真实合流：merge-base=399d177，**冲突标记 0、merge exit 0**；合流态上 25 项单测（4+6+6+9）全绿。
- 任务点名的 `f812d50`（"扣子积分止损·测试构建零真请求"，2026-12-15，版本 1.29.70）在 `scratch/0ca-12972/12973` 线（HEAD 已到 1.29.73）。它与 chatsend 的 merge-base 为 `739e1bf`；`git merge-tree` 冲突标记 0，文件零重叠（chatsend 未碰其 AppRuntime/Providers/CozeProvider/build.gradle/RenderTest 改动面）。语义兼容：`f812d50` 给 AppRuntime 构造器加 `modelProvider` 注入口（置于尾随 lambda 之前），未改 `sendPreset/say/petCalled/setAlbumPick` 签名，Router 调用不受影响。

- **提醒②（中，合流待办）**：两条线 `versionName` 目前都还是 **1.29.71**、`versionCode=129701`，均未自行 bump。任务口径"两线同合入 1.29.74"须在并线提交里统一改为 `versionName=1.29.74 / versionCode=129704`，否则出包版本不符。当前两条 scratch 分支不带此改动，属合流动作，非本批缺陷。
- **提醒③（低，编号澄清）**：任务描述的 `f812d50` 假 provider 在 0ca 线（1.29.70 时期）；与 chatsend 同基线、真正要一并进 1.29.74 的假 provider 提交是 ydjty 线的 `80600b9`。两者同主题（测试禁真出网）但落点不同：`f812d50` 的 `FakeAiProvider.kt` 在 `src/main`，`80600b9` 版在 `src/test`。请 owner 确认 1.29.74 并的是哪一条 provider 线，避免重复引入两个 FakeAiProvider。两条我都做了合流验证，均无冲突。

---

## 回执说明

本 bot 不在群、台账无写权限，无法落 reczz28dbAZs6PIy 行评论或群报备；按任务约定"回执通道不通就推分支报 commit"，复核意见以本文档推送分支 `scratch/ydywb-chatsend-review-1216` 作为凭据。请总控据此在台账行登记判定 PASS 及 3 条合流提醒，或给 bot 开评论权限后补写。

被测代码一行未改、未合并；合流实测在临时 worktree 完成，用后即弃，不落任何交付分支。
