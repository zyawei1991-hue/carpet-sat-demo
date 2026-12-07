# 交互地图 · 高德 SDK 现状与缺口（2026-12-05，1.29.40）

出处：owner 实测「交互地图功能太少——只能看路线、看不到当前所在位置」。本篇说清三件事：
这轮补了什么、现有高德接入还缺哪些、后续还能加什么。

## 一、这轮补了什么（1.29.40）

定位链路其实**早就在跑**（LocationMonitor：GPS 2s + 网络 5s 双源 → core 引擎快照 →
静态底图的 "M" 徽标一直在画），缺的只是 SDK 可拖动地图这一档没接上。1.29.40 补齐：

| 改动 | 文件 | 说明 |
|---|---|---|
| 手机定位推式 StateFlow | AppRuntime.kt `selfFix` | LocationMonitor 每颗 fix 直接推，MapLive 观察它画 M 徽标 |
| SDK 图上画 M 徽标 | MapLive.kt | 字母 M + COLOR_SELF，和静态图图例同一套读法（C=车/D=终点/S=起点/M=手机） |
| 首颗定位自动居中 | MapLive.kt | 只居中一次，之后用户拖到哪就是哪 |
| 「重新定位」按钮 | MapLive.kt | 有定位→相机移过去+播报；没定位→说清下一步（权限/露天等） |
| 定位状态行 | MapLive.kt | 顶角 mono 小字：`定位中 ±Xm` / `定位：还没拿到（检查位置权限，或到露天处等几秒）` |

权限无需新申请：`ACCESS_FINE_LOCATION` 已在 Manifest，MainActivity 启动即申请。

## 二、高德 SDK 现有接入还缺的

1. **`amap.android.key`（Android 平台档 key）—— 最大的一档，卡在 owner**。
   本机 `local.properties` 从来没有这把 key（12-04 实称），所以 1.29.36 起 SDK 可交互地图
   在 owner 手机上**从来没真渲染过**，一直停在「静态底图」那格——他说"只能看路线"时
   看到的多半是静态图。解锁动作在 owner：高德控制台建 Android 平台 key
   （包名 `com.carpet.satdemo.app` + SHA-1 `9f500fdb34b5fe4be70b2522ded66009a308d7c8`），
   写进发布机 local.properties 的 `amap.android.key` 重出包。填错档不崩不报错，只是白屏。
2. **定位蓝点（SDK 自带 my-location 层）**：需要 amap-location SDK 才能开 SDK 的蓝点圆层；
   现在用的是平台 LocationManager + 自绘 M 徽标，不引新 SDK 也能看，只是没有蓝点和方向锥。
3. **室内图 / 3D 罗盘 / 阴影层**：3dmap aar 内置但未开启，属观感项。

## 三、后续还能加什么（按代价排序）

| 能力 | 代价 | 说明 |
|---|---|---|
| 位置共享到圆屏 | 小 | 手机 fix 已经在 `selfFix`，按协议加一帧下行即可——**涉及协议变更，先两端对齐再动** |
| 蓝点定位层 | 中 | 引 amap-location aar（约 1MB），换 SDK 蓝点+方向锥 |
| 周边搜索（POI） | 中 | amap-search SDK 或 Web 服务 REST（现在算路已走 REST，同一把 Web key 就能用） |
| 步行/骑行路线 | 小 | 同一把 Web 服务 key，改 `extensions` 与 strategy 参数即可 |
| 真 SDK 导航（语音播报+自动偏航重算） | 大 | amap-navi SDK 十兆量级且生命周期重；现在的"Web 算路+自投影"方案已覆盖演示口径，现场够用 |

## 四、验收口径

- 装上带 `amap.android.key` 的包 → 地图卡「打开全屏地图（可拖动缩放）」→ 真底图；
- M 徽标在用户所在位置；点「重新定位」相机移过去；
- 没定位权限时状态行明说原因，不是空白。
