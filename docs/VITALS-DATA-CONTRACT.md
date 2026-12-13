# 车宠 APP 健康板块 · 体征数据对外契约（TK8）

> 供 APP 健康板块接入 TK8 戒指体征数据用。**实测数据接口口径**，非设计草案。
> 数据来源：`:core` 的 `VitalStore` / `VitalReading` / `VitalKind` / `VitalSource` / `JsonFileVitalPersistence`（53c7e24 + 83a9aa3 + e84c90d 已实装）。
> 日期：2026-12-11。真机戒指实测仍等 owner，本文描述的是**数据契约**，与硬件到货与否无关。

---

## 1. 数据从哪拿：两个对外入口

### 1.1 拉快照 —— `VitalStore.current()`

- 返回 `List<VitalReading>`，代表"当前手上每类体征的最新一条"。
- **每类只留最新一条**（`VitalStore` 内部 `LinkedHashMap<VitalKind, VitalReading>`，同 kind 整条覆盖），**不是历史日志、不攒序列**。
- 顺序固定：按 `VitalKind` 枚举声明序（心率→血氧→步数→睡眠→皮温→收缩压→舒张压），缺失的 kind 跳过。
- 按单类取：`byKind(kind)`；只取真源（可进模型正文）：`trustworthy()`（过滤 `source.real`）。

### 1.2 订阅推送 —— `VitalStore.subscribe(listener)`

- 注册即**立刻回调一次当前快照**，此后每次 `upsert` / `upsertAll` 后整份快照推送一次。
- 推送单位始终是**整份快照**，不是增量——APP 侧拿到就整体替换，不要做 patch 合并。
- `unsubscribe(listener)` 取消。线程：SDK 回调线程写、APP 主线程读，store 内部同步块保证整份换，不会半新半旧。

> 不需要"APP 主动定时去拉"。数据是**事件驱动**的：戒指 SDK 回调 → `YuchengVitalSource.enqueue` → `VitalBridge.sync` → store 整份换 → 推送订阅者。

### 1.3 本地落盘 —— `vitals.json`

- AppRuntime 里 `vitalStore = VitalStore(JsonFileVitalPersistence(filesDir/vitals.json))`。
- 每次快照变更**整份覆盖写**（临时文件 + 原子替换，不会留半截 JSON）。
- 格式：`VitalReading` 列表的 JSON 数组，见 §3。启动时 `load()` 读回；坏文件/无文件当空，不崩 APP。

---

## 2. 一条读数 `VitalReading` 的字段

| 字段 | 类型 | 说明 | 示例 |
|---|---|---|---|
| `kind` | enum `VitalKind` | 体征类型，7 类见 §2.1。序列化为枚举名字符串 | `"HeartRate"` |
| `value` | `Double` | 数值本体。**单位不跟着走**，单位钉在 `kind` 上（见 §2.1） | `72.0` |
| `source` | enum `VitalSource` | 来源档位，见 §2.2。序列化为枚举名字符串 | `"Device"` |
| `takenAtMs` | `Long` | **测量那一刻**的 Unix 毫秒时间戳。不是写入时刻、不是 `System.currentTimeMillis()` 现补 | `1796862600000` |

> `takenAtMs` 是硬性口径：没有可靠测量时刻的读数会被协议层直接丢弃，绝不拿"现在"冒充"测的时候"。APP 展示新鲜度请用这个字段自己算，不要用收到消息的本地时间。

### 2.1 体征类型 `VitalKind`（7 类）

| 枚举名 | 中文 label | 单位 | RCS 短键 | 戒指协议来源 |
|---|---|---|---|---|
| `HeartRate` | 心率 | bpm | `hr` | type2 `heartRate`/`heartValue` |
| `BloodOxygen` | 血氧 | % | `spo2` | type4 `bloodOxygen`/`OOValue` |
| `Steps` | 步数 | 步 | `steps` | type0 `step`/`sportStep`/`stepValue` |
| `SleepMinutes` | 睡眠 | 分钟 | `sleep` | type1 end−start 秒差，或深睡+浅睡+REM 之和 |
| `SkinTemperature` | 皮温 | ℃ | `temp` | type4 `temperature`，或 `tempIntValue`+`tempFloatValue` |
| `SystolicPressure` | 收缩压 | mmHg | `sbp` | type3 `systolicBloodPressure`/`bloodSBP`/`SBPValue` |
| `DiastolicPressure` | 舒张压 | mmHg | `dbp` | type3 `diastolicBloodPressure`/`bloodDBP`/`DBPValue` |

- **单位只在 `kind` 上有一份**（`VitalKind.unit`），APP 做单位展示请按 kind 查表，不要解析 `value` 猜。
- 血压是**两个单值 Kind**，共用同一条记录的 `takenAtMs`；不做复合值。一条血压记录解析出两条读数。
- RCS 短键用于拼进模型上下文前缀：`([vital hr=72,spo2=98])`，只收真源、带新鲜度上限。

### 2.2 来源档位 `VitalSource`

| 枚举名 | `real` | badge（UI 角标文案） | 说明 |
|---|---|---|---|
| `Device` | true | 无 | 戒指 SDK / BLE 真读到的。本批 TK8 戒指线产出的读数**全部是这一档** |
| `User` | true | `"你填的"` | 用户自己填的，没被测过但是问出来的。预留档位，TK8 戒指线当前不产出 |
| `Stub` | false | `"示意数字 · 未接戒指"` | 演示编的值。**永远不许洗成 Device**，不进模型正文（`trustworthy()` / RCS 前缀都会挡掉） |

- APP 展示规则：`Device` 直接显示（真机数据**不带角标**）；`User` 带"你填的"角标；`Stub` 必须带"示意数字"角标且不得当真数据用。
- **空态（未接戒指/无读数）：显示「—」+「未接戒指」**——这与 `Stub`（演示编造值）是两回事，别混成一个状态（2026-12-13 拍板，见 §5）。
- `real=true` 才进模型事实表；这一闸在 core 里已经把死，APP 侧不用再判。

---

## 3. `vitals.json` 落盘格式

整份快照是一个 JSON 数组，元素为 `VitalReading` 的四个字段。示例（真实样例，见 `vitals-sample-3-vitals.json`）：

```json
[{"kind":"HeartRate","value":72.0,"source":"Device","takenAtMs":1796862600000},{"kind":"BloodOxygen","value":98.0,"source":"Device","takenAtMs":1796862600000},{"kind":"Steps","value":8234.0,"source":"Device","takenAtMs":1796862600000},{"kind":"SleepMinutes","value":480.0,"source":"Device","takenAtMs":1796862600000},{"kind":"SkinTemperature","value":36.5,"source":"Device","takenAtMs":1796862600000},{"kind":"SystolicPressure","value":118.0,"source":"Device","takenAtMs":1796862600000},{"kind":"DiastolicPressure","value":76.0,"source":"Device","takenAtMs":1796862600000}]
```

- `kind` / `source` 是**枚举名字符串**（不是数字下标），APP 解析按字符串枚举。
- 数组顺序按 §2.1 枚举序固定；某类没数据就不出现在数组里。
- 整份覆盖写，APP 若自行读这个文件，按"最新快照"语义处理，不要当增量日志累积。

---

## 4. 更新频率与时序（重要，联调前先对齐）

- **事件驱动，非定时轮询**：没有固定刷新周期。数据在戒指 SDK 回调 / 历史同步到达时才更新。
- 一次同步往往返回一整段历史 → `enqueueAll` 批量入队 → `read()` 一次性解析 → `upsertAll` 整批换快照 → **推送一次**（不是每条推一次）。
- 因此 APP 侧**不要假设固定刷新间隔**，也不要自己起定时器去拉；订阅 `subscribe` 即可，有数据会推。
- 每类只保留最新一条：APP 拿到的是"当前值"，**不是历史序列**。若健康板块要做趋势图/日曲线，现有 store 给不了，需要另加历史层——这不在本次接口契约内，联调时单独排期讨论。
- 新鲜度由 `takenAtMs` 决定：APP 展示"多久前测的"自行计算；过老的数据是否显示由 APP 策略定（core 侧 RCS 前缀有 `maxAgeMs` 上限，但那是给模型的，不约束 UI）。

---

## 5. 联调三问 · 已拍板口径（2026-12-13）

> 本节原为"联调前 APP 侧需要确认的三件事"，owner 2026-12-13 已拍板，记录如下。联调不再等口径，只等 APP 健康板块就绪 + owner 真机实测。

1. **消费方式**：优先 `subscribe` 实时订阅（整份快照语义、事件驱动）；若 APP 健康板块现架构只支持拉取，就先用 `current()` 轮询跑通演示，**不阻塞**——两条路都返回整份快照（§1.1/§1.2），APP 侧无需为订阅改架构。
2. **历史趋势**：本轮演示**不做历史趋势，仅当前值/最近一次**（本契约已覆盖）。若健康板块界面已有趋势区，只填真实数据、**不为它扩功能**；日曲线/趋势需另加历史层，另排期（§4）。
3. **User/Stub 角标**：按已拍板口径——**演示桩数据带角标、真机数据不带**；**未接戒指显示「—」+「未接戒指」**（空态，与 `Stub` 的"示意数字"角标是两回事）。档位与角标仍按 §2.2 落地，`Stub` 绝不洗成 `Device`、绝不当真数据显示。

> 真机 BLE 扫描/连接/实时回调订阅仍等 owner 拿戒指实测闭合；本契约描述的数据链路（SDK 回调→parse→store→落盘）已由 53c7e24/83a9aa3/e84c90d 实装并通过 JVM 门。
