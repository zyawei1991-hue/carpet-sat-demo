## 12-01 台账 dump 的三个坑（下次别照着这份改代码）

本轮为了核台账行名，撞上 `lark-cli base` 三个不报错的坑。**都记成事实，不猜**：

1. **`--json` 不是布尔开关。** 它要一个值；`--record-id X --json` 直接报
   `flag needs an argument: --json`，而 `--json true` 又报
   `--record-id and --json are mutually exclusive`。带 `--record-id` 时**什么也别加**，
   命令会在**当前目录**落一个 `tblXXXX_YYYYMMDD_HHMMSS_NNN.ndjson` + `.manifest.json`，
   真数据在那个工作区文件里（`record_file` 字段给了绝对路径）。顺手清掉，别留在仓库根目录。
2. **`+record-list --json` 的 `data.data` 是按 `field_id_list` 排的位置数组，`record_id_list` 与它同序。**
   我一度按「每行第一项是事项名」自己 zip，得出过**错的行名**（同一个 id 在两个读法里指向不同行）。
   要用 list 就核对 `len(record_id_list) == len(data)` 且**不过滤 None**；
   只要行名/id 对应关系重要，就用 `+record-get` 单条读 ndjson，别用 list 的位置数组。
3. **`+record-get --jq` 不可信**（会给出一棵看起来对但字段不全的树）。要字段就落 ndjson。

### 表结构（核过的）

base `EuY0b8fnbaQfTIsH0EPcOaeLnIV` 五张表：任务台账 `tbl4UV7rpYeFEd8n`(36)、
疑案与缺陷 `tblD4ZDTcPNUX5Oc`(6)、现场验收单 `tbl9OI3eR22nEjha`(12)、
待拍板 `tblKY5ZtZNtqqlUQ`(12)、每日跟进 `tbliPwBPqByLpSSD`(9)。
**任务台账的字段是**：`事项 / 状态 / 优先级 / 出处 / 归属侧 / 下一步 / 证据与口径` ——
**没有「进展记录」这个字段**。往不存在的字段写，`+record-batch-update` 会明确报错（这条是好事），
但它同时提示「there are 2 more fields not shown」，**别照提示猜字段名**。
本轮进度一律追加写进 `下一步`（先读旧值再拼，**不许覆盖历史**）。

### 本轮用到的行（id → 行名，单条读出来的）

| id | 行名 | 优先级 |
| --- | --- | --- |
| `reczz28g9sgt6zv1` | AI 对话判停改造：借 Pipecat 的 Smart Turn（8MB ONNX）替掉尾静音超时 | P1 |
| `reczz28dbAZs4wq1` | 数字分身（完整记忆） | P2 |
| `reczz28damGo10mI` | 家长端管控三件套 | P1 |
| `reczz28dbAZs6CY9` | 体征同步：接 TK8 健康戒指 | P2 |
| `reczz28damLsqxtY` | 英语陪练人格/提示词 | P2 |
| `reczz28damLssJFh` | 广告对话自然嵌入 | P2 |
| `reczz28damLsqpA0` | 遥测收集 | P1 |
| `reczz28damLsqhCD` | 守护灯点（#69 屏渲染） | P1 |

**一条没核到的**：`reczz28dbAZs5o2V` —— 在任务台账里读出来**所有字段为空**，
而 12-01 上午说的「高德路线接入（导航真实化）」那行**不在这张表**（36 行里没有高德）。
所以**高德的进度这一轮没有写进台账**，只写进了仓库（`docs/AMAP-ROUTE-2026-11-30.md` §6.1、
`docs/APP-CHANGES-2026-11-30.md` §6）。要么 owner 告我这行在哪张表，要么下次重建时补一行；
**不算已同步**。
