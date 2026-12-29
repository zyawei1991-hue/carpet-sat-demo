# 断联提醒「目前还是没有弹窗/推送」排查与自检（2026-12-29）

台账 `reczz28dbAZs86Vj`｜分支 `scratch/ydywb-orders-1229`｜基线 `e6cc545` 之后

## 一、现场复现路径（真机）

1. 我的 → 守护开关 → 展开「权限管理 · 一般不用动」→ 打开「断联提醒（遗留车内）」。
2. 手机带定位权限、圆屏连着手机时，切回首页 → 走远出 80 米停车圈 → 关掉圆屏（或断 Wi-Fi）→ 等 60 秒。
3. 预期：通知栏出现 `IMPORTANCE_HIGH` 的「遗留告警」，顶部钉红条「断联提醒：… 没跟着你走」。
4. 现场：「目前还是没有」（owner 12-24 反馈，12-11 起一直未见过实际弹窗/推送）。

## 二、代码链路与四道闸（任一不过即静默）

判定在 `core/guard/LeaveBehindWatch.kt`，每拍由 `DemoRuntime.noteLeaveBehind(now)` 喂入 `tickOnce`，回调到 `AppRuntime.onLeaveBehind` 后同时写 `App 内红条 leaveBehindAlarm` 与 `LeaveBehindNotifier.fire()`（通知栏 `IMPORTANCE_HIGH`）。

| 闸门 | 代码位置 | 不过时的表现 |
|---|---|---|
| ① 布防时手机有 GPS fix | `DemoRuntime.armLeaveBehind` 读 `engine.currentFix` | `setLeaveBehind(true)` 直接 `say("手机此刻没有定位，画不出停车圈；断联提醒先不开")`，开关回弹为关 |
| ② 车内设备在线 | `LeaveBehindWatch.arm` 只收 `DisplayScreen/ChildDevice/Wearable/Vehicle` 且 `Online` | `say("现在没有连着手机的车内设备…")`，开关回弹为关 |
| ③ 守护 1Hz 在跑 + 前台服务 | `setGuard(true)` → `retryGuard()` 需 `DemoGuardService.canHold`（定位权限已批） | 权限未批时只在 App 内跑，锁屏后台易被系统杀，1Hz 停判；`setGuard(false)` 会连带撤防断联 |
| ④ 60 秒断链 + 走出 80 米圈 | `LeaveBehindWatch.tick` + `DemoRuntime.noteLeaveBehind` | `outsideM = engine.currentFix 到 lbCenter 距离 − 80m`；无定位或 `≤80m` 只记 `InPlace` 日志，不响 |

**根因结论**：告警出口（红条 + 通知）1.29.57 已实装且畅通；现场「没有」不是出口坏了，而是上面四道闸里至少一道没过——最常见是 ① 布防时没有手机 GPS fix（室内/权限未批）与 ④ 短线/短距离测试没满足 60s+80m，且这两处失败都只在 Snackbar 或 runtime 日志里留痕，用户看不到「为什么没响」。

## 三、本次修复

- `AppRuntime.selfTestLeaveBehindAlarm()`：走真 `runtime.onLeaveBehind(LeaveBehindWatch.Note.Fire(...))` 同一条回调，直接验「通知栏 + App 内红条」出口；`clearLeaveBehindAlarm()` 一并撤通知与红条。
- `EngineerScreen` 新增「断联提醒自检」分组：摊开四道闸实时状态（定位 / 守护 / 车内设备 / 通知权限 / 布防），一键推自检告警，明确提示回产品界面看红条。只挂工程页，产品路径零变化。
- 新增 `LeaveBehindSelfTest` 钉住自检按钮 → 告警态 → 清除全链路。

## 四、真机自验步骤（给 owner）

1. 我的 → 工程模式（底栏「我的」→ 关于页附近入口）→「断联提醒自检」：先看那一行的定位/守护/车内设备/通知权限四格，哪格是「无/停/被拒」就是现场没响的根因。
2. 点「推一条自检告警」：通知栏应立刻出现「遗留告警」；点「返回产品界面」看顶部红条两行文案。若这一步能出，说明出口没问题，按第 1 步补齐闸门即可。
3. 点「清掉自检告警」收净，不污染后续现场验收。

## 五、待总控/owner 确认

- 若希望放宽「60 秒 + 80 米」判据或允许用网络定位兜底布防，需 owner 拍板（当前宁可不报也不误报，属 §6.1 红线口径）。
- 真机自验结果待 owner 现场称；本分支未合流未出包。
