#include "axp2101.h"

#include "bsp/esp32_s3_touch_amoled_1_75.h"
#include "driver/i2c_master.h"
#include "esp_log.h"

static const char *TAG = "axp2101";

#define AXP_I2C_ADDR       0x34
#define AXP_I2C_TIMEOUT_MS 100

/*
 * 下面这些地址和位序是逐条抄自厂商例程自带的那份 XPowersLib
 * （examples/esp-idf/01_AXP2101/components/XPowersLib/src/REG/AXP2101Constants.h
 *   与 XPowersAXP2101.tpp / XPowersCommon.tpp），不是按数据手册的记忆写的。
 * 要改就先和那份对一遍：这里错一个位，现象是"电量数字看着正常但全是假的"。
 */
#define REG_STATUS1        0x00   /* bit3 = 电池在位 */
#define REG_STATUS2        0x01   /* bits[7:5] = 充电状态，1 是在充 */
#define REG_IC_TYPE        0x03   /* 读出来应当是 0x4A，用它认芯片 */
#define REG_ADC_CTRL       0x30   /* bit0 VBAT bit1 TS bit2 VBUS bit3 SYS bit4 温度 */
#define REG_VBAT_H         0x34
#define REG_VBAT_L         0x35
#define REG_BAT_PERCENT    0xA4
#define IC_TYPE_AXP2101    0x4A

#define ADC_BIT_VBAT  0
#define ADC_BIT_TS    1
#define ADC_BIT_VBUS  2
#define ADC_BIT_SYS   3
#define ADC_BIT_TEMP  4

static i2c_master_dev_handle_t s_dev;
static bool s_present;

static int reg_read(uint8_t reg)
{
    uint8_t val = 0;
    if (i2c_master_transmit_receive(s_dev, &reg, 1, &val, 1, AXP_I2C_TIMEOUT_MS) != ESP_OK) {
        return -1;
    }
    return val;
}

static bool reg_write(uint8_t reg, uint8_t val)
{
    uint8_t buf[2] = { reg, val };
    return i2c_master_transmit(s_dev, buf, sizeof(buf), AXP_I2C_TIMEOUT_MS) == ESP_OK;
}

/** 只动 mask 里那几位，其余位保持原样 —— PMU 的寄存器一半都是别人在用的 */
static bool reg_bits(uint8_t reg, uint8_t mask, bool on)
{
    int cur = reg_read(reg);
    if (cur < 0) return false;
    uint8_t next = on ? (uint8_t)(cur | mask) : (uint8_t)(cur & (uint8_t)~mask);
    if (next == (uint8_t)cur) return true;
    return reg_write(reg, next);
}

esp_err_t axp2101_start(void)
{
    i2c_master_bus_handle_t bus = bsp_i2c_get_handle();
    if (bus == NULL) {
        ESP_LOGW(TAG, "BSP 的 I2C 总线还没起来，电量读取关闭");
        return ESP_FAIL;
    }
    const i2c_device_config_t dev_cfg = {
        .dev_addr_length = I2C_ADDR_BIT_LEN_7,
        .device_address = AXP_I2C_ADDR,
        .scl_speed_hz = 400000,   /* 和 BSP 建总线时用的同一条速率，别在总线上开两套时序 */
    };
    if (i2c_master_bus_add_device(bus, &dev_cfg, &s_dev) != ESP_OK) {
        ESP_LOGW(TAG, "0x%02x 挂不上总线，电量读取关闭", AXP_I2C_ADDR);
        return ESP_FAIL;
    }

    int id = reg_read(REG_IC_TYPE);
    if (id != IC_TYPE_AXP2101) {
        ESP_LOGW(TAG, "IC_TYPE 读到 0x%02X（期望 0x%02X），当作没有电源芯片",
                 id, IC_TYPE_AXP2101);
        i2c_master_bus_rm_device(s_dev);
        s_dev = NULL;
        return ESP_ERR_NOT_FOUND;
    }

    /* 打开测量通道。这几位默认是不是开着的没查，所以不假设，直接写 */
    const uint8_t want = (uint8_t)((1 << ADC_BIT_VBAT) | (1 << ADC_BIT_VBUS) |
                                  (1 << ADC_BIT_SYS) | (1 << ADC_BIT_TEMP));
    if (!reg_bits(REG_ADC_CTRL, want, true)) {
        ESP_LOGW(TAG, "写 ADC 通道控制失败");
        return ESP_FAIL;
    }
    /*
     * TS 引脚检测必须关掉。板上的电池座是 MX1.25 的 2 芯，压根没有温度线，
     * TS 悬空又被使能的话充电会走异常分支 —— 厂商例程 port_axp2101.cpp 第 112-114 行
     * 就是专门为这条留的注释。这里不关，接上电池后表现为"充不进电"，很难查到固件外面。
     */
    if (!reg_bits(REG_ADC_CTRL, (uint8_t)(1 << ADC_BIT_TS), false)) {
        ESP_LOGW(TAG, "关 TS 检测失败，充电可能异常");
    }

    s_present = true;
    ESP_LOGI(TAG, "AXP2101 就绪：电池%s，%d%%，raw=%d ≈%dmV，%s",
             axp2101_battery_present() ? "已插" : "未插",
             axp2101_battery_percent(), axp2101_battery_raw(), axp2101_battery_mv(),
             axp2101_is_charging() ? "在充电" : "未充电");
    return ESP_OK;
}

bool axp2101_present(void)
{
    return s_present;
}

bool axp2101_battery_present(void)
{
    int s1 = s_present ? reg_read(REG_STATUS1) : -1;
    return s1 >= 0 && (s1 & (1 << 3)) != 0;
}

int axp2101_battery_percent(void)
{
    if (!s_present || !axp2101_battery_present()) return -1;
    return reg_read(REG_BAT_PERCENT);
}

int axp2101_battery_raw(void)
{
    if (!s_present || !axp2101_battery_present()) return -1;
    int h = reg_read(REG_VBAT_H);
    int l = reg_read(REG_VBAT_L);
    if (h < 0 || l < 0) return -1;
    /* XPowersCommon.tpp 的 readRegisterH5L8：高字节只用低 5 位 */
    return ((h & 0x1F) << 8) | l;
}

int axp2101_battery_mv(void)
{
    int raw = axp2101_battery_raw();
    if (raw < 0) return -1;
    /*
     * 1.1mV/LSB，用整数算避免浮点。**这个系数没拿万用表对过表**：厂商例程把同一个
     * 原始值直接当 mV 打印（少乘了 1.1），两份说法我只能取一个，所以接上电池后要拿表
     * 量 BAT 座两端，和串口那条 raw= / ≈mV 对一次，对不上就改这一行。
     */
    return (int)((raw * 11) / 10);
}

bool axp2101_is_charging(void)
{
    int s2 = s_present ? reg_read(REG_STATUS2) : -1;
    return s2 >= 0 && ((s2 >> 5) & 0x07) == 1;
}
