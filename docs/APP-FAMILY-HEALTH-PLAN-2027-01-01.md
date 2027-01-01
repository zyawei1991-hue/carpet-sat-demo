# 亲子/健康页重构实施计划（计划先行，不实装）

> **性质**：实施计划文档 + owner 12-31 拍板落地结论（本单不改亲子/健康代码、不出包）。
> **出处**：owner 12-11 评审六点口径；PM 拆单台账 `reczz28kGMyWheoc`；总控 12-24 13:0x 派单（群 om_x100b7c12c18b3ca0dd90656528194df 单3）。
> **代码基线**：1.29.101（1ab1860），全量闸门 1319/0。本文行号按该树。
> **依赖边界**：健康接 TK8 实数据部分依赖体征行 `reczz28dbAZs6CY9` 联调 + owner 戒指实物；本计划只标注该依赖，不挡计划文档本身。

## 0. 先分清「历史交付」和「本计划」

台账 `reczz28kGMyWheoc` 实测值里记的 **1.29.56（commit 78c16d6）已交付** 是上一轮页面重构的既成事实，不等于本次派单的「实施计划」已经完成。本计划按 owner 12-11 **六点口径**逐条对账 1.29.101 现状，给出**已到位 / 剩余缺口 / 文件级清单 / 交互流 / 测试口径**，供 owner 与总控拍板后再决定是否实装。

## 1. 六点口径逐条现状对账（1.29.101）

| # | owner 12-11 口径 | 1.29.101 现状 | 判定 |
| --- | --- | --- | --- |
| 1 | AI 对话收可移动悬浮按钮 | `FamilyTab` 外层 `Box` 视口上挂 `FamilyChatFab`（`ui/Tabs.kt:252 / :271`）：默认右下角、可拖动、`rememberSaveable` 存偏移，点击就地展开输入条，问答仍走 `TurnScene.family` 同一份 `ConversationLog` | **已实装** |
| 2 | 模块横排 | 「亲子互动」两颗大功能按键 `KidFeatureButton("练英语"/"讲故事")` 横排（`ui/Tabs.kt:223-246 / :368`）；`CardStream(grouped = true)` 按 `CardGroup`（`Kids 亲子陪伴 / Health 健康 / Share 共享对象`）纵向分段带段名（`ui/SceneShell.kt:70`、`ui/Cards.kt:14-32`） | **部分到位**：功能入口横排已做；卡流主体仍是「三段纵向带段名」，若 owner 所指「模块横排」= 卡流本身横向滚动，需 owner 明确后再动（不建议：横滚卡流在 360dp 上会藏内容） |
| 3 | 删守护重复板块 | `FamilyTab` keys 与 `Scene.Kids.cards` 已删 `fence/position/sos/dock/vehicle.status`（`ui/Tabs.kt:208-215`、`ui/Scene.kt:116-127`）；`Scene.Health.cards` 删 `position/queue/sos`（`ui/Scene.kt:139`） | **已实装** |
| 4 | 亲子+健康两板块归并 | 健康三卡 `health.vitals / health.checkin / health.agent` 与 `share.objects` 已并入「家人」页（`ui/Tabs.kt:211-215`）；`CardGroup` 也从共用 `Family("家人")` 拆成 `Kids/Health/Share` 三段以保留可辨性 | **页面已归并**；对话页场景条里独立的 `ChatSceneId.HEALTH` 场景仍保留（页面归并与对话场景分道是两件事，建议维持） |
| 5 | 讲故事、学英语入亲子 | 「亲子互动」两颗按键直接 `setChatScene(ChatSceneId.ENGLISH/STORY)` 并跳首页对话页（`ui/Tabs.kt:237-244`）；英语人格 `Persona.EnglishTutor` / `TurnScene.english` 与故事场景在对话页生效 | **已实装** |
| 6 | 健康接 TK8 实际数据 | 代码链路全通：`core/vitals` 契约（`VitalStore` / `VitalReading` / `VitalKind` / `JsonFileVitalPersistence`，见 `docs/VITALS-DATA-CONTRACT.md`）→ `YuchengRingBridge` / `YuchengVitalSource` → `VitalBridge.sync` → `HealthVitalsCard` 画 `VitalCardModel.rows()`（`ui/SceneCards.kt:708-750`）；真源显示「测量于多久前」，Stub 显示「示意数据」角标，无数据不编数字 | **代码到位，真机实数据待联调**：依赖 `reczz28dbAZs6CY9` + owner 戒指实物；现场未称前不得宣称已接通 |

**总判定**：六点里 4 条完全到位、1 条页面归并到位（场景保留待确认）、1 条代码到位但真机待联调；第 2 条「模块横排」存在口径歧义，需 owner 拍板。因此**本轮不建议再改代码**，先由 owner 对这三条做结论。

## 2. 文件级改动清单（按拍板结论执行，本轮不动）

| 触发条件 | 文件 | 拟改动 | 不碰 |
| --- | --- | --- | --- |
| 若 owner 确认第 2 条＝「卡流横滚」 | `ui/SceneShell.kt`（`CardStream`）、`ui/Cards.kt`（`CardGroup`）、`ui/Tabs.kt`（`FamilyTab`） | 给 `grouped` 卡流加横向分段容器；保持分组段名、`CardRegistry.resolve` 缺能力跳过规则与用户自定义卡序 | 不改 `CardRegistry` 契约、不改 `ConversationLog`、不改 `SceneProfile` 场景枚举 |
| 若 owner 要求对话页「健康」场景也并入亲子 | `ui/ChatScene.kt`、`ui/Tabs.kt` | 收窄场景条枚举；把健康问答归进 `TurnScene.family` 或保持独立人格 | 不改 `TurnDatabase` 表结构 |
| TK8 真机联调（`reczz28dbAZs6CY9` + 戒指实物到位后） | `app/YuchengRingBridge.kt`、`core/vitals/YuchengVitalSource.kt`、`ui/SceneCards.kt`（`HealthVitalsCard`） | 按实测回调核对解析、落盘与「测量于」注脚；异常读数按 `VitalCardModel` 既有口径标缺，不补数 | 不改 `docs/VITALS-DATA-CONTRACT.md` 已定契约、不改卫星报文预算 |
| 悬浮球交互若需微调（位置记忆跨页等） | `ui/Tabs.kt`（`FamilyChatFab`） | 沿用 `rememberSaveable` 偏移，不新增全局状态 | 不碰首页 `AssistantHero` 与 `SceneAsk` |

## 3. 交互流草案（现状基线 + 一处待拍分支）

```
家人页（Tab2）
├─ 亲子互动卡（横排两键）
│    ├─ 练英语 ──→ setChatScene(ENGLISH) ──→ 首页对话页（EnglishTutor 人格）
│    └─ 讲故事 ──→ setChatScene(STORY)   ──→ 首页对话页（完整小故事，预流水已交付）
├─ CardStream(grouped=true)
│    ├─ 亲子陪伴：kids.control / kids.growth / kids.ai
│    ├─ 健康：health.vitals（TK8 真源或示意）/ health.checkin / health.agent
│    └─ 共享对象：share.objects
└─ FamilyChatFab（视口右下角，可拖动，点击就地输入）
     └─ 提问 → TurnScene.family → 同一份 ConversationLog（按 scene 取视图）
```

**待拍分支**：若「模块横排」确认为卡流横滚，则上面 `CardStream` 三段由纵向改为横向分段，段内卡片仍按用户排序列出；360dp 下每段至少露出一个完整卡头 + 下一个卡的边缘提示，不做无提示横滚。

**红线**：AI 不给孩子下结论、不替家长处罚（`ui/SceneCards.kt:700`）；健康读数只说实测或示意来源，绝不把 Stub 当真数据（`HealthVitalsCard` 现有口径）；文案过 §6.1 与任务红线。

## 4. 测试口径

- **现状回归（已有测试，不回归即过）**：`core` 925 + `app` 400 = 1325/0（1.29.101 1319/0 + 预流水分支 6 例基线）；重点看 `VitalCardModelTest` / `YuchengChainTest` / `VitalPersistenceTest` / `NavAndPhotoLabelsTest` / `UiCopyRedLineTest`。
- **若第 2 条实装，新增 `FamilyTabLayoutTest`**：360/384/411dp 三档下亲情互动两键不折行、悬浮球不被卡流遮挡且拖动后仍在视口内、三段段名可见、缺能力卡被跳过不占位、卡序与用户设置一致。
- **TK8 真机验收（依赖 `reczz28dbAZs6CY9` + owner 戒指实物）**：真戒指同步一轮 → `HealthVitalsCard` 显示真实数值与「测量于多久前」且无「示意数据」角标；断链/无读数时如实显示「还没读到体征」，不编数字；异常项按 `VitalCardModel` 的事实表口径呈现。
- **闸门**：core + app 全量 0 失败 0 跳过，commit 推 scratch 分支，总控合流出包后由 owner 现场称。

## 5. 待 owner / 总控拍板的三件事

1. 第 2 条「模块横排」= 现状的「两键横排 + 三段带段名」，还是要求卡流本身横滚？
2. 独立「健康」对话场景是否保留？（建议保留：页面已归并，场景分道不影响家长找卡）
3. TK8 真机联调排到 `reczz28dbAZs6CY9` 与戒指实物到位后单独一轮，本计划其余部分不阻塞。

## 6. owner 12-31 拍板结论与本轮落地（台账 reczz28kGMyWheoc / reczz28qzcsxSb3r）

| 待拍项 | owner 结论 | 本轮动作 |
| --- | --- | --- |
| 第 2 条「模块横排」 | **维持现状关闭**：两键横排 + 三段带段名，卡流不横滚 | 不改码 |
| 独立「健康」对话场景 | **保留关闭**：页面已归并，对话场景分道维持 | 不改码 |
| 其余 4 项待实装中未被关闭的 | 按计划推进；核对 1.29.103 现状：第 1 条悬浮球、第 3 条删守护重复板块、第 4 条两板块归并、第 5 条讲故事/学英语入亲子**均已实装到位** | 零新增代码，回归全量闸门确认无回退 |
| TK8 联调 | **仅知会、不实装**，仍等 `reczz28dbAZs6CY9` + 戒指实物 | 不改码、不宣称真机已接通 |

**结论**：六点口径里 4 条已实装、2 条 owner 明确关闭、1 条（TK8）仅知会；本轮亲子/健康页面零代码改动，
`FamilyTab` / `CardStream` / `CardGroup` / `ChatSceneId.HEALTH` / `HealthVitalsCard` 与 1.29.103 完全一致。
