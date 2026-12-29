# OTA 入口显性化 + BOOT 确认提示（批二④ · 台账 reczz28lHlsXPJqM）

> 分支 scratch/ydywb-orders-1229，未合流未出包。

## 现场问题

owner 12-23 反馈「OTA 之前测通过，APP 上好像还没看到过 OTA 的交互」；
12-24 拍板直接修两件：confirm_required 映射 + OTA 入口产品页显性可达。

## 改动

1. **入口显性化**
   - `ScreenOtaSection` 从「我的设备」卡（配对表单 + 配对说明折叠之后）提到「我的」页首屏
     独立卡「圆屏固件升级」，紧跟「我的设备」卡；查版本 / 升级 / 重试一眼可见。
   - 卡内说明：查版本、升级都在这；升级时圆屏会重启一次。
   - 进度纪律不变：只给阶段，不编百分比。
2. **confirm_required 映射**
   - `ScreenOtaBleProtocol.parseReply` 认裸明文 `confirm_required`（含 status 键），
     映射为 `CommandError("error_pairing_confirm_required")` → 状态机 `PAIRING_REQUIRED`。
   - `OtaCopy.CONFIRM_REQUIRED`：「请在圆屏上按开机键（BOOT）确认升级（旧版英文卡 Press the
     boot button，新版中文卡按 boot 键）」；`reasonLine` 当 detail 含 confirm 时显示此句，
     否则仍用原 `PAIRING_REQUIRED`。
3. **error_operation_in_progress 文案**
   - `OtaCopy.OPERATION_IN_PROGRESS`：「圆屏正忙（另一个操作还在进行），稍后再点重试」，
     `OtaFailReason.BUSY` 使用该句；detail 仍如实附在「没成：…（原文）」后面留证。
4. 文案红线照旧：不含「对方收到/已送达/已读」；新增两句均入 `OtaCopy.ALL` 供审计遍历。

## 新增测试

- core `OtaConfirmRequiredTest` 4 例：裸明文 confirm_required 解析、error_operation_in_progress
  解析成 BUSY、AwaitingReceipt 收到两类错误的状态机迁移。
- 既有 `ScreenOtaRenderTest`（6 例）/ `OtaCopyTest`（3 例）全过。

## 待 owner 真机

- 「我的」页首屏应直接看到「圆屏固件升级」卡和「检查新版本」按钮；
- 屏回 confirm_required 时应显示「请在圆屏上按开机键（BOOT）确认升级」；
- 屏回 error_operation_in_progress 时应显示「圆屏正忙（另一个操作还在进行），稍后再点重试」。
