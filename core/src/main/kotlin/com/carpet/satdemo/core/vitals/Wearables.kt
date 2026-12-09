package com.carpet.satdemo.core.vitals

import com.carpet.satdemo.core.devices.Device
import com.carpet.satdemo.core.devices.DeviceBus
import com.carpet.satdemo.core.devices.DeviceKind
import com.carpet.satdemo.core.devices.DeviceLink
import com.carpet.satdemo.core.devices.Transport

/**
 * 把戒指接进设备总线的入口。
 *
 * Wearable 这个槽位 [DeviceKind.Wearable] 早就在总线里留好了（§3.4）——
 * 这里只是给它一条**唯一的登记函数**，免得 App 侧各页面各写一遍、又长出第二套
 * "我现在连没连戒指"的解释（digivita 就是这么长歪的）。
 */
object Wearables {

    /** 台账里戒指那一行的固定 id。换供应商也不换 id —— 用户认的是"我的戒指"这一行 */
    const val DEVICE_ID: String = "wearable:ring"

    /**
     * 构造一条台账记录。
     *
     * [link] 由接入层给：SDK 连上给 Online、扫描中给 Connecting、断连给 Offline（带 why）、
     * 没硬件给 Absent。**四态照旧**，戒指不另起一套布尔。
     */
    fun device(
        link: DeviceLink,
        detail: List<String> = emptyList(),
        actions: List<String> = emptyList(),
    ): Device = Device(
        id = DEVICE_ID,
        kind = DeviceKind.Wearable,
        title = "TK8 健康戒指",
        transport = Transport.Ble,
        link = link,
        detail = detail,
        actions = actions,
    )

    /** 没接硬件时不要留下幽灵行：Absent 的卡片本来就不渲染 */
    fun absent(): Device = device(link = DeviceLink.Absent)

    /** 登记/覆盖；id 固定，整条换掉 */
    fun register(bus: DeviceBus, device: Device) = bus.upsert(device)

    /** 只改链路状态，保留 detail（断连时用户还要看得见型号和固件） */
    fun relink(bus: DeviceBus, link: DeviceLink) = bus.relink(DEVICE_ID, link)
}
