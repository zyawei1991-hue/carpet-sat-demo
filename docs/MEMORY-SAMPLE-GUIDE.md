# 记忆数据契约 · 模拟样例导读

> 配套 `MEMORY-DATA-CONTRACT.md`。三份样例走一条完整链路：**原始对话 → 抽取器（含红线拦截）→ 落盘三层快照**，与 TK8 体征样例（RawRecord→parse→store）同构。
> **全部是模拟数据**，非真实会话；时间戳固定为 2026-12-13 08:30–08:34 +08（ms 见下）。

## 0. 三份样例与字段别名对照

| 文件 | 环节 | 说明 |
| --- | --- | --- |
| `memory-sample-1-raw-turns.json` | ① 输入 | 一轮对话 `turns[]`，`turnId` 供后续勾稽；故意塞入健康/凭据/精确地址三类红线内容 |
| `memory-sample-2-extracted-entries.json` | ② 抽取 | `accepted[]` 合规候选 / `rejected[]` 被拦内容(带规则) / `stub_excluded[]` 演示档 |
| `memory-sample-3-memory-store.json` | ③ 落盘 | `L1_CONTEXT`/`L2_SUMMARY`/`L3_PROFILE` 三层快照 + `_invariants` 约束自检 |

契约↔样例字段对照（大部分同名，个别别名）：

| 契约字段 | 样例字段 | 备注 |
| --- | --- | --- |
| `createdAtMs` / `lastUsedAtMs` | 同名 | Unix 毫秒；`lastUsedAtMs=0` 表示从未喂过模型 |
| `provenance` | 同名 | 存 `turnId` 字符串数组，追到样例①的具体轮次 |
| `source` | 同名 | `USER_EXPLICIT` / `DERIVED` / `STUB` |
| `egress` | 同名 | `NEVER` / `GATED_C` / `CONTEXT_ONLY` |
| `retention` | 同名 | `ROLLING` / `UNTIL_DELETED`（L1 走窗口淘汰，无该字段） |
| `structured` | 同名 | 按 `kind` 定的附加对象；无则 `null` |

## 1. 时间戳归一化

- 统一用 **Unix 毫秒**，一律来自"事件发生那一刻"，不拿 `System.currentTimeMillis()` 现补。
- 基准：`t1 = 1797121800000` = 2026-12-13 08:30:00 +08；每轮 +30s；抽取/落盘 `= 1797122040000` = 08:34:00 +08。
- 展示"多久前说的"由消费端用 `createdAtMs` 自己算，不要用收到消息的本地时间。

## 2. 沿链路逐环节看什么

**① 原始轮次**：8 轮里 6 轮是可记忆的事实（称呼/家人/地点/口味/提醒/用车），2 轮是红线（t5 健康、t6 银行卡号），另外 t3/t8 夹带精确门牌/完整车牌待脱敏。

**② 抽取候选**：
- `accepted[]`：7 条——6 条 L3（`USER_EXPLICIT`）+ 1 条 L2 摘要（`DERIVED`，`provenance` 聚合 6 个 turnId）。
- 看 `redacted`：t3 地点、t8 车牌两条为 `true`，正文/structured 已是脱敏后的值。
- 看 `rejected[]`：每条带 `rule` 和 `reason`——健康、凭据直接丢；精确门牌丢、只留自起名+粗网格；车牌掩码。**被拦内容不出现在任何落库层**。
- 看 `stub_excluded[]`：`STUB` 档 real=false，只演示、永不落库/进模型。

**③ 落盘快照**：
- `L1_CONTEXT`：窗口内轮次（样例留 4 条；红线轮次不进）。
- `L2_SUMMARY`：恰好 1 条（`_invariants.l2Count` 约束 ≤1），`supersedes=null` 说明是首条。
- `L3_PROFILE`：6 条，每条 `visible=true`/`deletable=true`/`egress=NEVER`。

## 3. 隐私边界怎么在样例里体现（自检点）

`memory-sample-3-*.json` 的 `_invariants` 给出四条自检，契约读者可据此核对：

1. `sensitiveNeverStored`：样例② `rejected` 的 t5 健康、t6 凭据、t3 精确门牌，在样例③任何层都搜不到。
2. `clearCascade`：清 L1 必须连带清 L2/L3（删聊天→AI 不得仍记得）。
3. `windowGuard`：`chatWindowOpen=false` 时摘要不许跨窗。
4. `l2Count`：L2 最多 1 条。

> 本导读与样例均为设计态演示物，不改动 core、不引外部记忆服务；验收以数据契约 §6 的"未称/未定"清单为准，未列项不得冒充已实装。
