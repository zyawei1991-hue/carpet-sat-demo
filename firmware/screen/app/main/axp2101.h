#pragma once

#include <stdbool.h>

#include "esp_err.h"

/**
 * AXP2101 电池遥测的只读通道。链路层不认电源芯片，所以这里只提供读数，
 * 由 app 把读数交给 screen_link 的 hello。
 *
 * 一律不开新的 I2C 总线 —— 屏/触摸/codec/PMU 共用 BSP 那一条（GPIO14/15），
 * 再起一条会和触摸的轮询抢线。
 */

/** 探测 0x34、开 ADC 通道、关 TS 引脚检测。找不到芯片不报错，只是电量一直是"不知道" */
esp_err_t axp2101_start(void);

/** 芯片在不在。找不到时后面几个读数一律 -1 */
bool axp2101_present(void);

/** STATUS1 bit3：电池插没插。没插时电压和百分比都不该信 */
bool axp2101_battery_present(void);

/** 0xA4，芯片内置库仑计给的 0-100；-1 = 不知道 */
int axp2101_battery_percent(void);

/** 0x34/0x35 拼出来的原始计数，未折算；-1 = 不知道 */
int axp2101_battery_raw(void);

/** 折算成毫伏（1.1mV/LSB，这个系数还没拿万用表对过表）；-1 = 不知道 */
int axp2101_battery_mv(void);

/** STATUS2 bits[7:5] == 1 */
bool axp2101_is_charging(void);
