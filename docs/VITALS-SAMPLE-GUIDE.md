# TK8 体征模拟数据样例 · 全链路导读

> 配套 `VITALS-DATA-CONTRACT.md`。三份样例全部用**真实协议代码**跑出来（`YuchengProtocol.parse` → `VitalStore` → `JsonFileVitalPersistence` 的序列化格式），不是手写猜的。
> 日期：2026-12-11。固定的测量时刻统一取 **2026-12-10 08:30:00 +08:00**（Unix 毫秒 `1796862600000`）。

---

## 三份样例文件

| 文件 | 对应链路环节 | 说明 |
|---|---|---|
| `vitals-sample-1-rawrecords.json` | ① SDK 回调的 `RawRecord` | 5 种 type 各一条，模拟 SDK 一次同步返回的一批历史 |
| `vitals-sample-2-readings.json` | ② `parse` 后的 `VitalReading` 列表 | 7 条（血压 1 条拆 2 条），按解析顺序，pretty 格式便于读 |
| `vitals-sample-3-vitals.json` | ③ 落盘 `vitals.json` | 走 `VitalStore` 规整后按枚举序的整份快照，compact 格式=真实落盘字节 |

> 链路：`RawRecord`（SDK 回调 HashMap）→ `YuchengVitalSource.enqueueAll` → `YuchengProtocol.parse` → `VitalBridge.sync` → `VitalStore.upsertAll` → `JsonFileVitalPersistence.save`。

---

## ① 原始记录（SDK 回调侧）

`vitals-sample-1-rawrecords.json`：

```json
[
  {"type": 0, "fields": {"step": 8234, "startTimeStamp": 1796862600000}},
  {"type": 1, "fields": {"startTimeStamp": 1796833800, "endTimeStamp": 1796862600}},
  {"type": 2, "fields": {"heartRate": 72, "startTimeStamp": 1796862600000}},
  {"type": 3, "fields": {"systolicBloodPressure": 118, "diastolicBloodPressure": 76, "startTimeStamp": 1796862600000}},
  {"type": 4, "fields": {"bloodOxygen": 98, "temperature": 36.5, "startTimeStamp": 1796862600000}}
]
```

type 常量：`0` 步数 / `1` 睡眠 / `2` 心率 / `3` 血压 / `4` 组合（血氧+皮温）。`fields` 就是 SDK 回调 HashMap 的原样字段。

---

## ② 解析后的读数（`parse` 输出）

`vitals-sample-2-readings.json`（7 条，摘要）：

| kind | value | source | takenAtMs | 来自哪条 |
|---|---|---|---|---|
| Steps | 8234.0 | Device | 1796862600000 | type0 |
| SleepMinutes | 480.0 | Device | 1796862600000 | type1（8 小时→480 分钟） |
| HeartRate | 72.0 | Device | 1796862600000 | type2 |
| SystolicPressure | 118.0 | Device | 1796862600000 | type3（收缩） |
| DiastolicPressure | 76.0 | Device | 1796862600000 | type3（舒张） |
| BloodOxygen | 98.0 | Device | 1796862600000 | type4 |
| SkinTemperature | 36.5 | Device | 1796862600000 | type4 |

验证点：
- **血压一条记录拆两条**，收缩压/舒张压 `takenAtMs` 完全相同（同一测量时刻），符合 owner 12-10 拍板。
- 睡眠 `endTimeStamp - startTimeStamp = 28800` 秒 → 480 分钟。
- 毫秒时间戳（`>1e11`）归一化后正确还原，`takenAtMs` 与输入毫秒一致。
- 全部 `source=Device`（真源）——协议层凡真戒指 SDK 解析出来的都是 Device，不产 Stub。

---

## ③ 落盘格式（`vitals.json`）

`vitals-sample-3-vitals.json` = 走 `VitalStore.upsertAll` 规整后的整份快照，按 `VitalKind` 枚举序排列（心率→血氧→步数→睡眠→皮温→收缩压→舒张压），compact 单行使节。这就是 `filesDir/vitals.json` 里的真实字节形态，APP 可直接拿来解析测试。

注意 ② 和 ③ **顺序不同**：② 是 parse 产出顺序（按输入记录序），③ 是 store 快照顺序（按枚举序）。这是 `VitalStore.rebuildLocked()` 刻意固定的，模型/比对都按这个序。

---

## 附 A：字段别名对照（协议层认这些 key）

| kind | 协议 type | 认的字段名（按优先级取第一个 >0 的） |
|---|---|---|
| Steps | 0 | `step` / `sportStep` / `stepValue` |
| SleepMinutes | 1 | 时刻 `endTimeStamp`/`endTime`、`startTimeStamp`/`startTime`；退化 `deepSleepTotal`+`lightSleepTotal`+`rapidEyeMovementTotal`（秒求和÷60） |
| HeartRate | 2 | `heartRate` / `heartValue` |
| SystolicPressure | 3 | `systolicBloodPressure` / `bloodSBP` / `SBPValue` |
| DiastolicPressure | 3 | `diastolicBloodPressure` / `bloodDBP` / `DBPValue` |
| BloodOxygen | 4 | `bloodOxygen` / `OOValue` |
| SkinTemperature | 4 | `temperature`；或 `tempIntValue`+`tempFloatValue`（整数+小数/10） |

- 时间戳别名统一：`startTimeStamp` / `startTime`（血压另认 `bloodStartTime`，睡眠另认 `endTimeStamp`/`endTime`）。
- 值允许 `Number` 或数字字符串（有的固件把值塞成 String）；`NaN`/无穷大丢弃。
- 缺可靠时刻（归一化后 ≤0）的读数整条丢弃，不现补 now。

## 附 B：时间戳归一化规则（`normalizeTimestampSeconds`）

照抄 owner 老工程 `YuchengRingPlugin`，三种输入都归一到**秒**，最后 `×1000` 存成 `takenAtMs`：

| 原始值 | 判定 | 处理 |
|---|---|---|
| `raw > 100_000_000_000` | 毫秒时间戳 | `raw / 1000` |
| `raw < 946_684_800` | 2000-01-01 起的相对秒 | `raw + 946_684_800` |
| 其它（Unix 秒） | 已是标准秒 | 原样 |
| `raw <= 0` | 无效 | 丢弃 |

> 样例里 type0/2/3/4 用的是毫秒形态（`1796862600000`），type1 用的是秒形态（`1796833800`/`1796862600`）——两种都覆盖到了，验证归一化两条分支。

---

## 怎么复现/改样例

样例由临时测试 `SampleDataGenerator`（跑完已删，不进提交）产出。APP 侧联调时若要新样例，改 `RawRecord` 输入重跑同一条链即可；契约本身（字段/单位/来源/时序）见 `VITALS-DATA-CONTRACT.md`，不随样例数值变动。
