# 车载页横向排列切换按钮强化方案（2026-12-29）

台账 `reczz28kGMyWeO2d`｜owner 现场反馈「横向排列切换按钮不明显」｜批二之⑤

> 按台账「下一步」要求：**先出重构方案再动工**，并与「App 界面文案与交互统一整治」合并去漏，改版后过一遍文案口径。本文只定方案，待 owner/总控拍板后落代码。

## 一、现状与根因

现状代码：`apps/android/src/main/kotlin/com/carpet/satdemo/app/ui/Tabs.kt` → `VehicleSectionTabs`，三枚 `Chip("车况 N" / "出行 N" / "守护 N")`：

| 维度 | 现状 | 为什么「不明显」 |
|---|---|---|
| 形态 | 通用 `Chip`（`Primitives.kt:745`） | 和页面里其他筛选 chip 长得一样，读不出「这是页面主分段切换」 |
| 字重/字号 | `Type.Caption` | 比正文小一档，没有主分段权重 |
| 未选中态 | `Ink.Sunk` 填底 + `1dp Ink.Track` 描边 | 比卡底还沉、对比度低，在 Mate60 强光下几乎融进背景 |
| 选中态 | 仅 `Ink.Sat` 实底变色 | 无下划线/指示条、无图标、无状态语义，一眼扫不出「当前在哪一段」 |
| 宽度 | 按字数自适应 + `spacedBy(Grid.x8)` | 三段不等宽，排布松散，不像一组切换器 |
| 无障碍 | 无 `selected`/`tab` semantics |  TalkBack 读不出「已选中」 |

## 二、改版方案（A 档：独立分段切换条）

在 `Primitives.kt` 新增共用组件 `SectionTabBar(items, selectedIndex, onSelect)`，车载页先接入，后续统一整治时其他分段页复用：

1. **三段等宽**：`Row` + 每枚 `Modifier.weight(1f)`，总高 `48dp`，`RoundedCornerShape(Round.Chip)` 容器包一层 `Ink.Sunk` 底，段间 1dp `Ink.Track` 分界。
2. **选中态三重编码**（不只靠颜色）：实底 `Ink.Sat` + `Type.Body` 加粗 + 底部 3dp `Ink.TextHigh` 指示条；未选中 `Ink.TextMid` 常规字重，保证色弱/强光下仍可辨。
3. **文案统一**：标签仍是「车况 / 出行 / 守护」三词（不新增第四词），计数用 `N` 跟在词后并保持同一口径；「守护」段含义已在注释中明确为 Guard+Satellite，卡面不改分组。
4. **触摸与无障碍**：整段 48dp 可点，`semantics { selected = ...; role = Role.Tab }`，切换后保持 `rememberSaveable` 选中下标（转屏/重组不丢）。
5. **不越界**：不动卡片排序（仍走 `orderedCards`）、不新造卡片、不碰 SOS/紧急卡面、不改跳转与圆屏链路。

## 三、验收判据

- `VehicleSectionTabsRenderTest`（新增）：360dp / 384dp / 411dp 三档视口下，三段文字不缺字不折成三行；默认停「车况」；点「守护」后卡片流切到 Guard+Satellite 分组且选中态语义翻转；`Role.Tab` + `selected` 可读。
- 文案口径过一遍：`车况 / 出行 / 守护` 与 `Tabs.kt` 顶部说明、`Cards.kt` 分组名一致，无「卫星」与「守护」混用。
- 全量闸门不回归；commit 推远端；未合流未出包，等总控统一合流与 owner 真机称。

## 四、待拍板

- A 档（独立分段条，推荐）vs B 档（仅把现有 `Chip` 加粗 + 提亮描边，改动最小）。默认按 A 档准备，owner 一句「按 A」即动工。
