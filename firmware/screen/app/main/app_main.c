/*
 * 圆屏固件 app 的入口：把三件已经各自验过的事接到一起 ——
 *   1. 微雪 BSP 点亮 466x466 圆形 AMOLED（初始化步骤照厂商 bsp_display_start() 逐条抄，
 *      只有 SPI 传输上限一条是我们自己定的，原因写在 display_start() 上面）；
 *   2. screen_link 组件连上手机（Wi-Fi 那段和探针同源，探针在真板子上验过：
 *      hello → 契约 v2 → 1Hz state → 上行 dialog/event 全 ESP_OK）；
 *   3. 状态画到屏上，并且**每一句上屏的话都先过词表闸**。
 *
 * 屏上同一时刻只画一张卡（status/sat/dialog/emotion/clock），画哪张由手机在
 * `state.ui.card` 里定，固件不自己挑 —— 和 eph_fail 同一个口径：产品判断在 App 侧定稿。
 * **只有一条例外**：断链够久（`STALE_TO_CLOCK_MS`）就本地落回钟面，因为那时候没有人在
 * 定卡，而继续挂着一张不再更新的倒计时是在替手机维持一句它没法负责的话。那条写在契约里，
 * 不是这里自己加的口子。
 * ui 整块缺失（老 App、v1 会话、手机刚起还没决定）就回到 status 那张，**不许黑屏**。
 * 屏往手机发的都是请求（长按呼救、左右滑、单击、长按卡面），没有一条能指定画哪张卡。
 *
 * 线程模型只有一条规矩，别破：所有 lv_* 调用都发生在 LVGL 任务里（下面的 lv_timer），
 * 链路回调只写字段、不碰控件。链路回调要是直接画屏，就得每次套 bsp_display_lock，
 * 而锁里再撞上一棵正在被 UI 释放的控件树 —— 那种死法在串口上看不出来。
 */
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <inttypes.h>
#include <time.h>

#include "freertos/FreeRTOS.h"
#include "freertos/event_groups.h"
#include "freertos/semphr.h"
#include "freertos/task.h"
#include "esp_err.h"
#include "esp_event.h"
#include "esp_heap_caps.h"
#include "esp_log.h"
#include "esp_netif.h"
#include "esp_spiffs.h"
#include "esp_system.h"
#include "esp_timer.h"
#include "esp_wifi.h"
#include "nvs_flash.h"

#include "lvgl.h"
#include "bsp/esp-bsp.h"
#include "bsp/touch.h"

#include "screen_link.h"
#include "screen_shot.h"
#include "screen_audio.h"
#include "axp2101.h"

static const char *TAG = "screen";
#define BIT_GOT_IP BIT0

/* 一次 SPI 颜色传输的上限，单位字节。这个数字决定屏能不能亮，理由在 display_start() 上面。
   8192 是留了约 3 倍余量的经验值：实测连上 Wi-Fi 后内部 RAM 最大连续块只有 23,552 */
#define FLUSH_MAX_BYTES 8192

/* ---------------- Wi-Fi（和探针同源，改动只在配置项名字上） ---------------- */

static void wifi_event_handler(void *arg, esp_event_base_t base, int32_t id, void *data)
{
    if (base == WIFI_EVENT && id == WIFI_EVENT_STA_START) {
        esp_wifi_connect();
    } else if (base == WIFI_EVENT && id == WIFI_EVENT_STA_DISCONNECTED) {
        ESP_LOGW(TAG, "Wi-Fi 掉了，2s 后重连（这不是链路层那套退避，别混）");
        vTaskDelay(pdMS_TO_TICKS(2000));
        esp_wifi_connect();
    } else if (base == IP_EVENT && id == IP_EVENT_STA_GOT_IP) {
        ip_event_got_ip_t *ev = (ip_event_got_ip_t *)data;
        ESP_LOGI(TAG, "拿到地址 " IPSTR, IP2STR(&ev->ip_info.ip));
        xEventGroupSetBits((EventGroupHandle_t)arg, BIT_GOT_IP);
    }
}

static void wifi_start(void)
{
    EventGroupHandle_t bits = xEventGroupCreate();

    ESP_ERROR_CHECK(esp_netif_init());
    ESP_ERROR_CHECK(esp_event_loop_create_default());
    esp_netif_create_default_wifi_sta();

    wifi_config_t wc = {0};
    strlcpy((char *)wc.sta.ssid, CONFIG_SCREEN_WIFI_SSID, sizeof(wc.sta.ssid));
    strlcpy((char *)wc.sta.password, CONFIG_SCREEN_WIFI_PSK, sizeof(wc.sta.password));

    wifi_init_config_t ic = WIFI_INIT_CONFIG_DEFAULT();
    ESP_ERROR_CHECK(esp_wifi_init(&ic));
    ESP_ERROR_CHECK(esp_event_handler_instance_register(
        WIFI_EVENT, ESP_EVENT_ANY_ID, &wifi_event_handler, bits, NULL));
    ESP_ERROR_CHECK(esp_event_handler_instance_register(
        IP_EVENT, IP_EVENT_STA_GOT_IP, &wifi_event_handler, bits, NULL));
    ESP_ERROR_CHECK(esp_wifi_set_mode(WIFI_MODE_STA));
    ESP_ERROR_CHECK(esp_wifi_set_config(WIFI_IF_STA, &wc));
    ESP_ERROR_CHECK(esp_wifi_start());

    xEventGroupWaitBits(bits, BIT_GOT_IP, pdFALSE, pdTRUE, portMAX_DELAY);
}

/* ---------------- 卡片和表情：名字表就是契约里那串枚举 ---------------- */

typedef enum { CARD_STATUS, CARD_SAT, CARD_DIALOG, CARD_EMOTION, CARD_CLOCK, CARD_COUNT } card_t;
typedef enum { EM_NEUTRAL, EM_HAPPY, EM_EXCITED, EM_SAD, EM_WORRIED, EM_SLEEPY, EM_THINKING,
               EM_COUNT } emotion_t;

/* 这两张表得和 protocol/screen-link.schema.json 的 ui.card / ui.emotion 一字不差。
 * 固件这边是手写的分支表：手机多一个值而这里没跟，屏不会报错，只会默默落回兜底那一支，
 * 现场看到的就是"点了没反应"。core 的 SchemaDriftTest 里那条取值比对了这道口子 */
static const char *const CARD_NAMES[CARD_COUNT] = { "status", "sat", "dialog", "emotion", "clock" };
static const char *const EMOTION_NAMES[EM_COUNT] = { "neutral", "happy", "excited", "sad",
                                                    "worried", "sleepy", "thinking" };
/* 给屏看的那一份（EMOTION_NAMES 是协议里的键，屏上不画英文）。
 * 只有表情卡把它当字用；对话卡原来也在话底下印一个词，那个已经删了，理由见 #36 */
static const char *const EMOTION_CN[EM_COUNT] = { "平静", "开心", "兴奋", "难过", "担心", "困了", "在想" };

/* 上行指令名。屏发出去的那几条**都是请求**：切卡要手机算出下一张再写回 state.ui.card，
 * 定卡权不下放到屏 —— 一放下，同一辆车就会在手机和屏上讲两件事，而文案红线只约束得过网关那一路。
 * 请求制还留了一个拒绝对：SOS 正在走的时候 card_next 会被顶回来，观众切不走卫星卡。
 * 这张表是 schema 里 command.cmd 的**子集**（track_pull / set_demo_mode / set_fence / reboot_ui
 * 是手机侧和工程侧的，屏不发），所以 SchemaDriftTest 对它查的是"每一条都还在 enum 里"，
 * 不是逐字相等 */
enum { CMD_SOS_PRESS, CMD_SOS_CANCEL, CMD_CARD_NEXT, CMD_CARD_AUTO, CMD_POKE, CMD_COUNT };
static const char *const COMMAND_NAMES[CMD_COUNT] = { "sos_press", "sos_cancel",
                                                    "card_next", "card_auto", "poke" };

static int name_in(const char *s, const char *const *table, int n)
{
    for (int i = 0; i < n; i++) {
        if (strcmp(s, table[i]) == 0) return i;
    }
    return -1;
}

/* ---------------- 协议枚举手 → 屏上的中文 ---------------- */

/* 这两张表是给 #31 收的口子：把 `idle`、`locked`、`cell` 这种协议键名直接画到屏上，
 * 观众读到的是"一块没汉化的英文屏"，而且 locked 到底是好事还是坏事根本看不出来。
 * NAMES 必须和 schema 的 enum 一字不差、顺序一致（core 的 SchemaDriftTest 逐张比对），
 * CN 是给屏看的那一份，措辞跟 core/link/SosCopy.kt 同口径：
 * tx_ok 只说"卫星已收到"，不说"发送成功" —— 后者在 SosCopy.BANNED 里，
 * 而这张表的每一条都会被 banner_selfcheck 逐条扫 */
typedef enum {
    PH_IDLE, PH_SEARCHING, PH_LOCKED, PH_TX_PENDING, PH_TX_OK, PH_TX_FAIL, PH_TX_NO_ACK,
    PH_COUNT
} sat_phase_t;

static const char *const PHASE_NAMES[PH_COUNT] = { "idle", "searching", "locked", "tx_pending",
                                                   "tx_ok", "tx_fail", "tx_no_ack" };
static const char *const PHASE_CN[PH_COUNT] = { "待命", "对星中", "已锁定", "正在发送",
                                                "卫星已收到", "没发出去", "没等到回执" };

/* 窗口"开着"= 星已经在头顶，这一拍就能发。tx_* 也算开着：发完那几分钟星还没走，
 * 拿 next_pass_in_s==0 当"还要等 0 秒"是 #35 那条错。这张表和 core 的
 * ai/Skills.kt 里 IN_WINDOW 是同一判据，两边不一致就是手机和屏讲两件事 */
static const bool PHASE_IN_WINDOW[PH_COUNT] = {
    [PH_LOCKED] = true, [PH_TX_PENDING] = true, [PH_TX_OK] = true,
    [PH_TX_FAIL] = true, [PH_TX_NO_ACK] = true,
};

#define PRIMARY_CELL 0
#define PRIMARY_SAT 1
#define PRIMARY_COUNT 2

static const char *const PRIMARY_NAMES[PRIMARY_COUNT] = { "cell", "sat" };
static const char *const PRIMARY_CN[PRIMARY_COUNT] = { "蜂窝", "卫星" };

/* ---------------- 链路侧攒下的那一屏状态（回调写，UI 读） ---------------- */

/* 一屏行的缓冲字节数。兜底句 UTF-8 有 51 字节，闸要求 out_n >= 52，这里给足。
 * 名字不叫 LINE_MAX —— 那是 limits.h 里的 POSIX 宏，重定义它编译只是 warn，
 * 但以后谁引了 limits.h 再拿它当本意用，就是一次看不见的错 */
#define UI_LINE_BYTES 96

/* 契约里那些 "integer|null" 的数：null 和 0 是两件事。
 * 「下次过境还有 0 秒」和「现在还不知道下次过境」在演示现场完全是两种话 */
typedef struct {
    bool present;
    double v;
} opt_t;

#define TZ_NONE (-99999)   /* 手机没给时区。不是 -720，那个是真实存在的西十二区 */

typedef struct {
    /* 全部是**已经过完闸**的成品文案，UI 那边直接画。
     * link / sat_phase 存的是中文，不是协议键名 —— 见 #31 和 PHASE_CN 那段 */
    char link[UI_LINE_BYTES];
    char sat_phase[UI_LINE_BYTES];
    int phase_code;         /* PHASE_NAMES 的下标，-1 = 这一帧没给或不认识（#35 判窗口用） */
    char sat_name[UI_LINE_BYTES];
    char eph_fail[UI_LINE_BYTES];
    char fence_name[UI_LINE_BYTES];
    char talk[UI_LINE_BYTES];
    opt_t cnr, next_in, dur, max_el, aim_az, q_cap, q_drop;
    bool q_pending_present;
    double q_pending;
    bool module_ok, sat_ok, cell_ok, fence_active, fence_inside;
    card_t card;
    emotion_t emotion;
    long tz_min;
} view_t;

#define LINK_UNKNOWN_TEXT  "主链路未知"
#define PHASE_UNKNOWN_TEXT "相位未知"
#define NO_VALUE_TEXT      "-"

static SemaphoreHandle_t s_lock = NULL;
static view_t s_v;
static uint32_t s_state_seq = 0;
static volatile bool s_dirty = true;      /* true = 需要重画 */

/* 一帧 state 能改写的东西，全部清回"这一帧没说"。
 *
 * 原来这里是 memset 一次、往后每帧只覆盖读到的键 —— 于是帧里**没带**的那个字段
 * 会一直挂着上一帧的值：蜂窝掉了一分钟屏上还写"卫星已锁定"，倒计时冻在 00:07 不动，
 * 串口一个字都不报（#34，2026-11-02 实拍）。清回默认再填，缺什么屏上就写"不知道"，
 * 那种样子观众看得见，比一个看起来一切正常的旧值好。
 *
 * talk 不在这一份里：那句答走 dialog 帧，一帧 state 把它抹掉是另一种错
 * （上一轮已经修过"答句闪回"那条，别再往回改） */
static void view_clear_state(view_t *v)
{
    strlcpy(v->link, LINK_UNKNOWN_TEXT, UI_LINE_BYTES);
    strlcpy(v->sat_phase, PHASE_UNKNOWN_TEXT, UI_LINE_BYTES);
    strlcpy(v->sat_name, NO_VALUE_TEXT, UI_LINE_BYTES);
    strlcpy(v->fence_name, NO_VALUE_TEXT, UI_LINE_BYTES);
    v->eph_fail[0] = '\0';
    v->phase_code = -1;
    v->cnr = (opt_t){ .present = false, .v = 0 };
    v->next_in = v->dur = v->max_el = v->aim_az = v->q_cap = v->q_drop = v->cnr;
    v->q_pending_present = false;
    v->q_pending = 0;
    v->module_ok = v->sat_ok = v->cell_ok = false;
    v->fence_active = v->fence_inside = false;
    v->card = CARD_STATUS;
    v->emotion = EM_NEUTRAL;
    v->tz_min = TZ_NONE;
}

static void view_reset(view_t *v)
{
    memset(v, 0, sizeof(*v));
    strlcpy(v->talk, "还没有对话", UI_LINE_BYTES);
    view_clear_state(v);
}

/* 把"取字段 → 过词表闸 → 落进缓冲"合成一个动作。
 * 分开写迟早有人漏掉闸，而漏掉的那一条恰好是"救援已在路上"这种话
 *
 * 截断这件事两处都按码点截：单字段抄出来走 `screen_link_guard_copy`（screen_link_redline.c 的 copy_clip），
 * 几条拼成一句由 line_set 末尾的 clip_utf8 兜。按字节截会把 UTF-8 多字节劈成两半，
 * 屏上就是半个字/一串方块，串口日志还一切正常。
 * 这里 dst 和 guarded 同尺寸，strlcpy 不可能再截短一次。 */
static void put(char *dst, const char *raw)
{
    char guarded[UI_LINE_BYTES];
    screen_link_guard_copy(raw, guarded, sizeof(guarded));
    strlcpy(dst, guarded, UI_LINE_BYTES);
}

static void put_str(const cJSON *obj, char *dst, const char *key)
{
    const cJSON *v = cJSON_GetObjectItemCaseSensitive(obj, key);
    if (cJSON_IsString(v)) put(dst, v->valuestring);
}

/* 协议枚举 → 屏上的中文，并顺手把下标带出去（#35 判"窗口开着"要用，不能反过来猜中文）。
 * 表里没有的取值 = 手机加了枚举而这份固件没跟：屏上落"未知"那一档，
 * 但串口必须吵一声 —— 不出现协议键名和"看不见没跟上"是两件事，前者给人看，后者给改代码的人看 */
static void put_enum(const cJSON *obj, const char *key, char *dst, int *code,
                     const char *const *names, const char *const *cn, int n,
                     const char *unknown_text)
{
    const cJSON *v = cJSON_GetObjectItemCaseSensitive(obj, key);
    *code = cJSON_IsString(v) ? name_in(v->valuestring, names, n) : -1;
    if (*code >= 0) {
        put(dst, cn[*code]);
    } else {
        put(dst, unknown_text);
        if (cJSON_IsString(v)) {
            ESP_LOGW(TAG, "%s 的取值「%s」不在固件那张表里，屏上按「%s」画", key, v->valuestring, unknown_text);
        }
    }
}

static opt_t opt_of(const cJSON *obj, const char *key)
{
    const cJSON *v = cJSON_GetObjectItemCaseSensitive(obj, key);
    opt_t r = { .present = cJSON_IsNumber(v), .v = cJSON_IsNumber(v) ? v->valuedouble : 0.0 };
    return r;
}

/* 一个布尔字段。找到键才写出参 —— 出参在每帧开头已被 view_clear_state 清成 false，
 * 所以"缺了"落在离线/未锁定那一档，而不是留着上一帧的旧值（#34）。
 * module_ok / sat_ok 现在都是 schema 必填，加上 Kotlin 侧不许带默认值，缺键只会是生产者坏了，
 * 那种时候"屏说离线"比"屏说一切正常"诚实 */
static bool bool_of(const cJSON *obj, const char *key, bool *out)
{
    const cJSON *v = cJSON_GetObjectItemCaseSensitive(obj, key);
    if (cJSON_IsBool(v)) {
        *out = cJSON_IsTrue(v);
        return true;
    }
    return false;
}

static void on_state(const cJSON *state, uint32_t seq)
{
    const cJSON *link = cJSON_GetObjectItemCaseSensitive(state, "link");
    const cJSON *sat = cJSON_GetObjectItemCaseSensitive(state, "sat");
    const cJSON *fence = cJSON_GetObjectItemCaseSensitive(state, "fence");
    const cJSON *ui = cJSON_GetObjectItemCaseSensitive(state, "ui");

    /* 整段在一把锁里改 s_v。原来这里是"取锁读一份、改完再取锁写回"，
     * 中间那一下空档会让 on_dialog 刚写进去的那句话被这一帧覆盖掉 ——
     * 表现是屏上答句闪回上一句，250ms 后人眼挑得出来。
     * 回调本身跑在链路任务里，解析 cJSON 这点活不会碰锁超过微秒级，
     * 而头文件那条"不许在回调里做长活"的红线是 10 秒，差着六个数量级 */
    xSemaphoreTake(s_lock, portMAX_DELAY);

    s_state_seq = seq;
    view_clear_state(&s_v);

    if (cJSON_IsObject(link)) {
        int primary;   /* 只用来接 put_enum 的下标，主链路目前没有按值分支的地方 */
        put_enum(link, "primary", s_v.link, &primary,
                 PRIMARY_NAMES, PRIMARY_CN, PRIMARY_COUNT, LINK_UNKNOWN_TEXT);
        bool_of(link, "cell_ok", &s_v.cell_ok);
        bool_of(link, "sat_ok", &s_v.sat_ok);
    }
    if (cJSON_IsObject(sat)) {
        put_enum(sat, "phase", s_v.sat_phase, &s_v.phase_code,
                 PHASE_NAMES, PHASE_CN, PH_COUNT, PHASE_UNKNOWN_TEXT);
        put_str(sat, s_v.sat_name, "sat_name");
        put_str(sat, s_v.eph_fail, "eph_fail");
        s_v.cnr = opt_of(sat, "cnr");
        s_v.next_in = opt_of(sat, "next_pass_in_s");
        s_v.dur = opt_of(sat, "next_pass_dur_s");
        s_v.max_el = opt_of(sat, "next_pass_max_el");
        s_v.aim_az = opt_of(sat, "aim_az");
        opt_t qp = opt_of(sat, "queue_pending");
        s_v.q_pending_present = qp.present;
        s_v.q_pending = qp.v;
        s_v.q_cap = opt_of(sat, "queue_capacity");
        s_v.q_drop = opt_of(sat, "queue_dropped");
        bool_of(sat, "module_ok", &s_v.module_ok);
    }
    if (cJSON_IsObject(fence)) {
        bool_of(fence, "active", &s_v.fence_active);
        bool_of(fence, "inside", &s_v.fence_inside);
        put_str(fence, s_v.fence_name, "name");
    }

    /* ui 整块缺失 = 手机收回决定权，回到 status 那张。这里**不能**保留上一张卡，
     * 否则演示现场点错一下再也退不回来 */
    if (cJSON_IsObject(ui)) {
        const cJSON *c = cJSON_GetObjectItemCaseSensitive(ui, "card");
        int idx = cJSON_IsString(c) ? name_in(c->valuestring, CARD_NAMES, CARD_COUNT) : -1;
        s_v.card = idx >= 0 ? (card_t)idx : CARD_STATUS;
        const cJSON *e = cJSON_GetObjectItemCaseSensitive(ui, "emotion");
        idx = cJSON_IsString(e) ? name_in(e->valuestring, EMOTION_NAMES, EM_COUNT) : -1;
        s_v.emotion = idx >= 0 ? (emotion_t)idx : EM_NEUTRAL;
        opt_t tz = opt_of(ui, "tz_min");
        s_v.tz_min = tz.present ? (long)tz.v : TZ_NONE;
    } else {
        s_v.card = CARD_STATUS;
    }

    s_dirty = true;
    xSemaphoreGive(s_lock);
}

static void on_dialog(const cJSON *dialog)
{
    const cJSON *text = cJSON_GetObjectItemCaseSensitive(dialog, "text");
    if (!cJSON_IsString(text)) return;
    xSemaphoreTake(s_lock, portMAX_DELAY);
    put(s_v.talk, text->valuestring);
    s_dirty = true;
    xSemaphoreGive(s_lock);
}

/* ---------------- event → 横幅 ---------------- */

/* 这条表要和 schema 里 event.kind 那 11 个值一字不差、且顺序一致。
 * 多出来的那一格（EV_UNKNOWN）是"手机加了个 kind 而这里没跟"时的兜底：
 * 宁可在屏上承认"这条我不认识"，也不要默默当没发生 —— 前者看得出来是固件缺，
 * 后者看起来像"这块屏根本没连上手机"。 */
typedef enum {
    EV_SOS_TRIGGERED, EV_SOS_ACKED, EV_SOS_FAILED, EV_SOS_CANCELLED,
    EV_FENCE_ENTER, EV_FENCE_EXIT, EV_SENTINEL_MOTION, EV_LINK_SWITCHED,
    EV_SAT_VISIBLE, EV_DOWNLINK_MSG, EV_TRACK_RESET,
    EV_COUNT, EV_UNKNOWN = EV_COUNT
} event_kind_t;

static const char *const EVENT_NAMES[EV_COUNT] = {
    "sos_triggered", "sos_acked", "sos_failed", "sos_cancelled",
    "fence_enter", "fence_exit", "sentinel_motion", "link_switched",
    "sat_visible", "downlink_msg", "track_reset"
};

/* 两句一组：big 是给两三米外看的那五六个字，small 是把话说准。
 * 措辞三条规矩：不替平台说结果（红线一）、不把"星历没到手"说成"天上没卫星"、不猜。
 * 这些串**全部要过闸**，开机 selfcheck 逐条查 —— 闸管的是"画到屏上的话"，不问这句话谁写的。 */
static const char *const EVENT_BIG[EV_COUNT + 1] = {
    [EV_SOS_TRIGGERED]    = "呼救已按下",
    [EV_SOS_ACKED]        = "卫星应答了",
    [EV_SOS_FAILED]       = "本次没发出去",
    [EV_SOS_CANCELLED]    = "呼救撤销了",
    [EV_FENCE_ENTER]      = "回到围栏内",
    [EV_FENCE_EXIT]       = "已越界",
    [EV_SENTINEL_MOTION]  = "有动静",
    [EV_LINK_SWITCHED]    = "链路换了",
    [EV_SAT_VISIBLE]      = "卫星过境了",
    [EV_DOWNLINK_MSG]     = "收到下行消息",
    [EV_TRACK_RESET]      = "轨迹已清空",
    [EV_UNKNOWN]          = "手机推了一条事件",
};

/* small 这四条是照 core/link/SosCopy.kt 的措辞抄的，不是这里另起一套：
 * 同一件事在 App 和屏上说出两种口径，展台上的观众只会信错的那个。
 * 「卫星已收到，正等平台回执」这条尤其不能自己改写 —— 红线一禁的是把卫星 ACK
 * 说成平台受理，而 App 那句已经把两件事分开了 */
static const char *const EVENT_SMALL[EV_COUNT + 1] = {
    [EV_SOS_TRIGGERED]    = "正在双发，结果看卫星",
    [EV_SOS_ACKED]        = "卫星已收到，正等平台回执",
    [EV_SOS_FAILED]       = "原因在手机台账，屏不猜",
    [EV_SOS_CANCELLED]    = "撤销赶不赶得上前一条，看手机",
    [EV_FENCE_ENTER]      = "回来了",
    [EV_FENCE_EXIT]       = "超出设定的范围",
    [EV_SENTINEL_MOTION]  = "守望模式看到移动",
    [EV_LINK_SWITCHED]    = "蜂窝和卫星之间切了一次",
    [EV_SAT_VISIBLE]      = "这几分钟能发呼救",
    [EV_DOWNLINK_MSG]     = "正文没带过来，看手机",
    [EV_TRACK_RESET]      = "手机让屏重新拉一遍轨迹",
    [EV_UNKNOWN]          = "屏不认识这个 kind，请核对固件版本",
};

/* 横幅在 UI 任务里走完它的 ttl，链路任务只留一句话进来。
 * 不在回调里直接 lv_label_set_text：那条回调跑在链路任务上，而控件树归 LVGL 任务 */
typedef struct {
    bool armed;
    char big[UI_LINE_BYTES];
    char small[UI_LINE_BYTES];
    uint32_t left_ms;
} banner_msg_t;

static banner_msg_t s_evt_pend;

/* 帧里没给 ttl_ms 时屏自己留这么久；下限给"只剩 200ms"那种刚过期的边缘兜底：
 * 闪一下比不弹更像坏了 */
#define BANNER_DEFAULT_MS 6000
#define BANNER_MIN_MS 1200

static const char *payload_str(const cJSON *payload, const char *key)
{
    if (!cJSON_IsObject(payload)) return NULL;
    const cJSON *v = cJSON_GetObjectItemCaseSensitive(payload, key);
    return cJSON_IsString(v) ? v->valuestring : NULL;
}

static void on_event(const cJSON *event, const char *event_id, uint32_t left_ms)
{
    const cJSON *k = cJSON_GetObjectItemCaseSensitive(event, "kind");
    if (!cJSON_IsString(k)) return;
    int idx = name_in(k->valuestring, EVENT_NAMES, EV_COUNT);
    int which = idx >= 0 ? idx : EV_UNKNOWN;
    const cJSON *pl = cJSON_GetObjectItemCaseSensitive(event, "payload");

    char big[UI_LINE_BYTES], small[UI_LINE_BYTES];
    strlcpy(big, EVENT_BIG[which], sizeof(big));
    strlcpy(small, EVENT_SMALL[which], sizeof(small));

    /* 只有这两类把 payload 里的字符串补进来，而且补在固定文案后面或替掉那句兜底：
     * 围栏名和下行正文是手机给的，屏不拿它当标题 */
    char tmp[UI_LINE_BYTES];
    if (idx == EV_DOWNLINK_MSG) {
        const char *txt = payload_str(pl, "text");
        if (txt != NULL && txt[0] != '\0') {
            put(tmp, txt);
            strlcpy(small, tmp, sizeof(small));
        }
    } else if (idx == EV_FENCE_ENTER || idx == EV_FENCE_EXIT) {
        const char *nm = payload_str(pl, "name");
        if (nm != NULL && nm[0] != '\0') {
            put(tmp, nm);
            char merged[UI_LINE_BYTES];
            snprintf(merged, sizeof(merged), "%s%s", tmp, small);
            strlcpy(small, merged, sizeof(small));
        }
    }

    xSemaphoreTake(s_lock, portMAX_DELAY);
    put(s_evt_pend.big, big);
    put(s_evt_pend.small, small);
    s_evt_pend.left_ms = left_ms;
    s_evt_pend.armed = true;
    s_dirty = true;
    xSemaphoreGive(s_lock);

    if (idx < 0) ESP_LOGW(TAG, "event %s 的 kind=%s 不在表里，弹的是兜底那句", event_id, k->valuestring);
    else ESP_LOGI(TAG, "event %s kind=%s 剩 %ums", event_id, k->valuestring, (unsigned)left_ms);

    /* 每一句提示都响一下：横幅是静音的，人在车里、屏在副驾时看一眼的机会不多。
       这里不分等级 —— 想给围栏/呼救单独一个音，改这一行按 which 选频率就行，
       但别在 on_event 里等它播完：写 I2S 是按实时消耗的，链路任务等不起 */
    screen_audio_tone(880, 120);
}

static void on_connected(int negotiated)
{
    ESP_LOGI(TAG, "已连上手机，契约 v%d%s", negotiated,
             negotiated >= 2 ? " · 可对话" : " · 只能看状态");
}

static void on_disconnected(void)
{
    ESP_LOGW(TAG, "链路断了，等退避重连");
    /* 这里只改字，不清屏 —— "断链保留最后一帧"是演示现场的硬要求 */
}

static void on_contract_error(const char *raw, const char *reason)
{
    ESP_LOGE(TAG, "契约错：%s / %s", reason ? reason : "?", raw ? raw : "(null)");
}

/* ---------------- 中文字库（storage 分区里那份 carpet-noto.ttf） ---------------- */

/* 为什么不用 LVGL 内置的思源 16 就完事：那份位图实际只有 1456 个码点，
 * 「卫/救/景/湖/锁/窗」这类业务字不在里面，LV_USE_FONT_PLACEHOLDER 把缺的全画成方块。
 * 子集化那 7405 个码点的做法和理由写在 assets/make-font.py 顶上。
 *
 * 挂载→整份读进 PSRAM→立刻卸载：tiny_ttf 走 create_data，字模从内存里现取，
 * 不留文件系统在册（省掉 SPIFFS 那几 KB 内部 RAM，这块屏的内部 RAM 是紧的东西）。
 * LV_TINY_TTF_FILE_SUPPORT 那条路要再配一个 LVGL 的 FS 驱动才打得开路径，不开。 */

#define FONT_MOUNT "/spiffs"
#define FONT_PATH  FONT_MOUNT "/carpet-noto.ttf"

/* 三档，全从同一份数据现渲染 —— 这是运行时字库相对内置位图唯一的意义：字号不再要重新编译。
 * 56 = 主数值（倒计时、钟面）；32 = 中文主词和答句；24 = 正文和明细。
 * 内置思源 16 留着当"字库没读到"的兜底，那种时候屏上小但仍能用。
 *
 * 正文这一档从 22 提到 24：#33 那两个"看着像渲染 bug"的字（l 和 i 挤成一坨）实测过，
 * tiny_ttf 的推进宽度和本机 hmtx 逐字对得上（"idle  GW-07" 实测 117px，算出来 114px），
 * 不是画错了，是 22px 这一档本来就贴着可读下限。改字号不用重烧字库，只改这个数 */
#define FONT_PX_HERO 56
#define FONT_PX_MID  32
#define FONT_PX_BODY 24

static lv_font_t *s_f56;
static lv_font_t *s_f32;
static lv_font_t *s_f22;
static const void *s_font_blob;  /* 三档共用同一块，字体活着就不能释放 */

static void log_ram(const char *where);   /* 定义在 UI 那一段之后，字库这边要先用 */

static void fonts_load(void)
{
    esp_vfs_spiffs_conf_t conf = {
        .base_path = FONT_MOUNT,
        .partition_label = "storage",
        .max_files = 1,
        .format_if_mount_failed = false,  /* 没镜像就是没镜像，格式化只会把「为什么是方块」变成永久谜案 */
    };
    if (esp_vfs_spiffs_register(&conf) != ESP_OK) {
        ESP_LOGE(TAG, "storage 挂不上：中文只能用内置那 1456 个字，屏上会看见方块");
        return;
    }

    void *blob = NULL;
    size_t got = 0;
    FILE *f = fopen(FONT_PATH, "rb");
    if (f != NULL) {
        fseek(f, 0, SEEK_END);
        long n = ftell(f);
        fseek(f, 0, SEEK_SET);
        /* 必须显式点 PSRAM：这份字库 2.18MB，内部 RAM 连一次 SPI 中转站都要抢 46KB */
        if (n > 0) blob = heap_caps_malloc((size_t)n, MALLOC_CAP_SPIRAM);
        /* 分块读，不是洁癖：一次 fread 2.18MB 会把 main 卡在 SPI flash 忙等里 5 秒以上，
           IDLE0 抢不到 CPU，看门狗就在开机第一行打出 E (7409) task_wdt —— 真机上实测过。
           每 128KB 让出一拍，代价约 17 个 tick，换来开机不报狗 */
        if (blob != NULL) {
            const size_t CHUNK = 128 * 1024;
            while (got < (size_t)n) {
                size_t want = (size_t)n - got < CHUNK ? (size_t)n - got : CHUNK;
                size_t r = fread((char *)blob + got, 1, want, f);
                if (r == 0) break;
                got += r;
                vTaskDelay(1);
            }
        }
        fclose(f);
        if (got != (size_t)n) {
            ESP_LOGE(TAG, "字库只读到 %u/%ld 字节，按没读到处理", (unsigned)got, n);
            heap_caps_free(blob);
            blob = NULL;
        }
    } else {
        ESP_LOGE(TAG, "没有 %s：重跑 assets/make-font.py 再整片 idf.py flash", FONT_PATH);
    }
    esp_vfs_spiffs_unregister("storage");
    if (blob == NULL) return;

    s_font_blob = blob;
    s_f56 = lv_tiny_ttf_create_data(blob, got, FONT_PX_HERO);
    s_f32 = lv_tiny_ttf_create_data(blob, got, FONT_PX_MID);
    s_f22 = lv_tiny_ttf_create_data(blob, got, FONT_PX_BODY);
    if (s_f56 == NULL || s_f32 == NULL || s_f22 == NULL) {
        ESP_LOGE(TAG, "tiny_ttf 没能打开这份字库（格式坏了？），退回内置思源");
        if (s_f56) { lv_tiny_ttf_destroy(s_f56); s_f56 = NULL; }
        if (s_f32) { lv_tiny_ttf_destroy(s_f32); s_f32 = NULL; }
        if (s_f22) { lv_tiny_ttf_destroy(s_f22); s_f22 = NULL; }
        return;
    }
    ESP_LOGI(TAG, "中文字库 %u 字节 → %d/%d/%dpx 三档，PSRAM 余 %" PRIu32,
             (unsigned)got, FONT_PX_HERO, FONT_PX_MID, FONT_PX_BODY,
             (uint32_t)heap_caps_get_free_size(MALLOC_CAP_SPIRAM));
    /* 这一条是给"字号变大会不会把内部 RAM 挤死"留的尺：三档字形缓存虽然在 PSRAM，
       缓存节点仍旧可能落内部，而中转站要的是内部连续 8,192 */
    log_ram("字库三档");
}

/* ---------------- LVGL：一张顶栏 + 五张卡，卡片只切换显隐不重建 ---------------- */

/* 屏是黑底 AMOLED，正文一律白 */
static lv_color_t WHITE, GRAY, ACCENT, HERO;
#define BIGGER(a, b) ((a) > (b) ? (a) : (b))

typedef struct {
    lv_obj_t *lab;
    char shown[UI_LINE_BYTES];
} line_t;

static lv_obj_t *s_page[CARD_COUNT];
static line_t s_badge;

/* 每张卡两层：精简层（一个 hero + 两行说明）和明细层（全量字段，默认藏着，点卡面才出）。
 * hero 用 56px（数字）或 32px（中文词）—— 展台两三米外读的是 hero，明细是给人凑到跟前看的 */
#define DETAIL_LINES 6
typedef struct {
    line_t hero;
    line_t sub[2];
    lv_obj_t *detail;
    line_t d[DETAIL_LINES];
} card_ui_t;
static card_ui_t s_card[CARD_COUNT];

static lv_obj_t *s_face[CARD_COUNT];        /* 只有 emotion / dialog 两张卡上有脸 */
static int32_t s_face_d[CARD_COUNT];
static emotion_t s_face_drawn[CARD_COUNT];
static card_t s_shown_card = CARD_STATUS;
static bool s_detail_open;

/* 事件横幅：一张顶栏下面、卡片上面的两行，走完 ttl 自己收起。
 * 它**不是**第六张卡，也不改 s_shown_card —— "画哪张卡"仍然只由手机的 state.ui.card 定 */
static lv_obj_t *s_banner;
static line_t s_banner_big, s_banner_small;
static bool s_banner_on;
static int64_t s_banner_until_us;

/* 就地退到最后一个完整码点（只在确实发生截断时调用）。
 * UTF-8 的首字节自己说了话：0xxxxxxx 单字节、110/1110/11110 分别是 2/3/4 字节序列，
 * 10xxxxxx 是续字节 —— 所以从尾部往前数续字节，再数回那个首字节，长度对不上就整条丢。 */
static void clip_utf8(char *s, size_t cap)
{
    size_t n = strlen(s);
    if (n == 0 || n < cap - 1) return;      /* 没填满缓冲区就不可能被截断 */
    size_t i = n;
    while (i > 0 && n - i < 3 && ((unsigned char)s[i - 1] & 0xC0) == 0x80) i--;
    if (i == 0) { s[0] = '\0'; return; }    /* 整串都是续字节：进来的路已经坏了，清空比画半个字好 */
    unsigned char lead = (unsigned char)s[i - 1];
    size_t need = (lead >= 0xF0) ? 4 : (lead >= 0xE0) ? 3 : (lead >= 0xC0) ? 2 : 1;
    if (n - (i - 1) != need) s[i - 1] = '\0';
}

/* 圆屏的行宽。466 是**直径**，只有正好压在圆心那一条线能用满 466；一行字离圆心越远，
 * 它的两端就越会伸到圆外 —— framebuffer 里那个字是画全的，玻璃上那一圈根本没点亮，
 * 看上去就是"最后一个字不见了"（#32，2026-11-02 实拍：15 个 32px 汉字 = 480，比 466 还宽）。
 * LV_PCT(100) 在这里等于把方屏的宽度给了圆屏，是错的。
 *
 * 372 = 0.8 直径。居中排时半宽 186，而半弦 √(233²−dy²) 在 |dy| ≤ 140 的整段里都不小于 186，
 * 所以卡片纵向那 226 之内的任何一行都还在圆内 —— 卡 + 呼救钮的纵向预算正好落在这一段 */
#define UI_SAFE_W 372

static void line_new_w(line_t *l, lv_obj_t *parent, const lv_font_t *font, int32_t w)
{
    l->lab = lv_label_create(parent);
    l->shown[0] = '\0';
    lv_label_set_text(l->lab, "");
    if (font != NULL) lv_obj_set_style_text_font(l->lab, font, 0);
    /* 定宽 + 换行 + 居中：中文没有连字符，长句只能整行断 */
    lv_obj_set_width(l->lab, w);
    lv_label_set_long_mode(l->lab, LV_LABEL_LONG_WRAP);
    lv_obj_set_style_text_align(l->lab, LV_TEXT_ALIGN_CENTER, 0);
}

static void line_new(line_t *l, lv_obj_t *parent, const lv_font_t *font)
{
    /* 撑满父容器 —— 父容器比圆小的时候（那颗 112 的呼救钮）这是对的，
       父容器就是整块屏时要用 line_new_w 传 UI_SAFE_W，原因见上面那把尺 */
    line_new_w(l, parent, font, LV_PCT(100));
}

static void line_set(line_t *l, const char *fmt, ...)
{
    char buf[UI_LINE_BYTES];
    va_list ap;
    va_start(ap, fmt);
    int need = vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    /* 几条拼一句在这儿截断：vsnprintf 按字节切，半个 UTF-8 码点上了屏是方块或半个字，
       而串口日志里这句看着完全正常。组件里 copy_clip 守的是「从契约字段抄出来」那一路，
       这一句是拼完之后才超的，得在这儿再退一次。 */
    if (need >= (int)sizeof(buf)) clip_utf8(buf, sizeof(buf));
    /* 每 250ms 重画一次，内容没变就别动控件：LVGL 一改文本就失效重排，
       1Hz 的数据用 4Hz 的频率重排，圆屏上会看出闪 */
    if (strcmp(l->shown, buf) != 0) {
        strlcpy(l->shown, buf, sizeof(l->shown));
        lv_label_set_text(l->lab, buf);
    }
}

static lv_obj_t *page_new(lv_obj_t *parent)
{
    lv_obj_t *p = lv_obj_create(parent);
    lv_obj_remove_style_all(p);
    lv_obj_set_size(p, LV_PCT(100), LV_SIZE_CONTENT);
    lv_obj_set_flex_flow(p, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_flex_align(p, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_row(p, 4, 0);
    /* 关掉滚动：圆屏上被人一拖就把卡片推出可视区，展台上的屏会变成"没人能看"的屏。
       正文 22px、hero 最大 56px，明细层靠 page_click_cb 把脸收掉来腾地方，装不下也不能让人拖 */
    lv_obj_clear_flag(p, LV_OBJ_FLAG_SCROLLABLE);
    return p;
}

/*
 * 一张脸：圆头 + 两只眼 + 一条嘴弧，全用矢量图元现画。
 * 这正是契约里 ui.emotion 敢给七个值、而 ui.card 不敢给 image 的那个差别 ——
 * 表情不需要往屏下图，七个值一共几十行代码。
 */
typedef struct {
    uint16_t m0, m1;    /* 嘴弧起止角。LVGL 的 0° 在三点钟、往 90° 是向下，
                           所以 20..160 是"∪"（笑），190..350 是"∩"（难过） */
    int16_t mouth_dy;   /* 嘴相对脸心的下移量 */
    uint8_t eye;        /* 0=点 1=大点 2=闭（一横） 3=笑眼（∩ 弧） */
} face_cfg_t;

static const face_cfg_t FACE[EM_COUNT] = {
    [EM_NEUTRAL]  = { 70, 110, 40, 0 },
    [EM_HAPPY]    = { 15, 165, 34, 3 },
    [EM_EXCITED]  = { 5, 175, 32, 1 },
    [EM_SAD]      = { 195, 345, 52, 0 },
    [EM_WORRIED]  = { 200, 340, 56, 1 },
    [EM_SLEEPY]   = { 75, 105, 42, 2 },
    [EM_THINKING] = { 70, 110, 44, 2 },
};

/*
 * 脸的活体。上面那张 FACE[] 只决定"这一刻是哪种表情"，这一节决定"这张脸是不是活的"：
 * 呼吸（嘴整体上下 2px）、眨眼（点眼收成一条横，占一格）、说话（答句落地后 1.2s 嘴一张一合）。
 *
 * 为什么只改属性不重建树：face_show 那条注释说过，每 120ms lv_obj_clean 一次是自己找崩溃。
 * 所以 face_draw 画的时候把眼/嘴的句柄存下来，动画只在存下来的句柄上 set_size / set_bg_angles。
 */
typedef struct {
    lv_obj_t *eye[2];      /* [0]=左边那只（side=-1），[1]=右边 */
    lv_obj_t *mouth;
    int32_t d;             /* 脸的直径，眨眼那条横的长度要它 */
    int32_t eye_r;         /* 常态眼径，眨完还原成这个 */
    int32_t eye_dx, eye_y; /* 还原尺寸后要重新对齐，否则眼睛会往一边挪 */
    int32_t mouth_dy;
    uint16_t m0, m1;       /* 常态嘴弧，说话动画在它里面收窄 */
    uint8_t style;         /* FACE[e].eye 那一档：只有 0/1（点/大点）会眨 */
} face_parts_t;

static face_parts_t s_fp[CARD_COUNT];

#define FACE_ANIM_MS   120   /* 8.3Hz：眨眼占一格正好 120ms，再快只是在刷总线和内部 RAM */
#define BREATH_FRAMES   20   /* 20 格 ≈ 2.4s 一次呼吸 */
#define TALK_FRAMES     10   /* ≈1.2s：一句答句的"我在说"，和打字机同一头一尾 */

/* 呼吸那一格 1px，整表在 ±3 之间来回。用表不用 sinf：这条每 120ms 就跑一次，
   而浮点库和它那份栈帧是内部 RAM 里最不该随手要的东西 */
static const int8_t BREATH[BREATH_FRAMES] = {
     0,  1,  1,  2,  2,  3,  3,  2,  2,  1,
     1,  0, -1, -1, -2, -2, -1, -1,  0,  0,
};

static uint32_t s_anim_frame;
static uint32_t s_blink_rng = 1;    /* 固定种子就行：眨眼不需要真随机，只需要别像节拍器 */
static int32_t s_blink_in = 24;
static uint32_t s_talk_from = 0;    /* 上一次"新答句落地"是第几格 */

/* ---------------- 答句打字机 ---------------- */

static char s_talk_prev[UI_LINE_BYTES];   /* 只在 LVGL 任务里读写，不用上锁 */
static int32_t s_talk_n;

/** 从第 n 字节往后退一整码点的字节数（UTF-8 后续字节是 10xxxxxx）。
 *  按字节切会把一个汉字切成两半，上屏是方块 —— line_set 里那句 clip_utf8 防的就是这个 */
static int32_t utf8_step(const char *s, int32_t n)
{
    int32_t m = n + 1;
    while (s[m] != '\0' && ((unsigned char)s[m] & 0xC0) == 0x80) m++;
    return m - n;
}

/* 对话卡那句答：唯一一份"把 s_v.talk 画到 hero"的实现。
 * 脏帧（render_dialog）和 120ms 那拍都走这里 —— 分成两份必然在某一帧对不上，
 * 一份写全文一份写半句，屏幕上就是字闪一下又变短（#34 那笔旧账的形状） */
static void dialog_type_line(void)
{
    char full[UI_LINE_BYTES];
    xSemaphoreTake(s_lock, portMAX_DELAY);
    put(full, s_v.talk);
    xSemaphoreGive(s_lock);

    if (strcmp(full, s_talk_prev) != 0) {
        strlcpy(s_talk_prev, full, sizeof(s_talk_prev));
        s_talk_n = 0;
        s_talk_from = s_anim_frame;
        /* 响一声再打字：观众是先听见、再抬头，然后才看到字。
           screen_audio_tone 只排队列不阻塞，这一句在 LVGL 任务里也是安全的 */
        screen_audio_tone(660, 90);
        ESP_LOGI(TAG, "答句落地，开始打字：%s", full);
    }

    int32_t total = (int32_t)strlen(full);
    /* 每格两个字 ≈ 16 字/秒：一句 20 字的答正好 1.2s，和说话窗口同长 */
    for (int i = 0; i < 2 && s_talk_n < total; i++) s_talk_n += utf8_step(full, s_talk_n);
    line_set(&s_card[CARD_DIALOG].hero, "%.*s", (int)s_talk_n, full);
}

/* 脸上只用 arc 的"背景弧"（LV_PART_MAIN），所以指示器和滑块都得关掉。
   lv_arc_create 默认带 CLICKABLE，而这块屏有电容触摸 —— 不清掉的话，
   展会上有人戳一下屏幕，嘴的弧度就被自己拖改了。 */
static lv_obj_t *face_arc(lv_obj_t *box, int32_t size, int32_t width)
{
    lv_obj_t *a = lv_arc_create(box);
    lv_obj_set_size(a, size, size);
    lv_obj_remove_style(a, NULL, LV_PART_KNOB);
    lv_obj_remove_style(a, NULL, LV_PART_INDICATOR);
    lv_obj_set_style_arc_opa(a, LV_OPA_TRANSP, LV_PART_INDICATOR);
    lv_obj_set_style_arc_color(a, WHITE, LV_PART_MAIN);
    lv_obj_set_style_arc_width(a, width, LV_PART_MAIN);
    lv_obj_clear_flag(a, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    return a;
}

static void face_draw(card_t which, emotion_t e)
{
    lv_obj_t *box = s_face[which];
    int32_t d = s_face_d[which];
    lv_obj_clean(box);
    const face_cfg_t *f = &FACE[e];
    int32_t eye_y = -d / 6;
    int32_t eye_dx = d / 4;

    /* 句柄先清干净：下面只给会眨的那两档填 eye[]，
       留着上一张脸的指针会让动画去改一棵已经被 clean 掉的树 */
    face_parts_t *p = &s_fp[which];
    memset(p, 0, sizeof(*p));
    p->d = d;
    p->eye_dx = eye_dx;
    p->eye_y = eye_y;
    p->mouth_dy = f->mouth_dy;
    p->m0 = f->m0;
    p->m1 = f->m1;
    p->style = f->eye;

    lv_obj_t *head = lv_obj_create(box);
    lv_obj_remove_style_all(head);
    lv_obj_set_size(head, d, d);
    lv_obj_align(head, LV_ALIGN_CENTER, 0, 0);
    lv_obj_set_style_radius(head, LV_RADIUS_CIRCLE, 0);
    lv_obj_set_style_bg_color(head, lv_color_hex(0x101820), 0);
    lv_obj_set_style_bg_opa(head, LV_OPA_COVER, 0);
    lv_obj_set_style_border_width(head, BIGGER(2, d / 60), 0);
    lv_obj_set_style_border_color(head, ACCENT, 0);
    lv_obj_clear_flag(head, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);

    for (int side = -1; side <= 1; side += 2) {
        int slot = (side < 0) ? 0 : 1;
        lv_obj_t *eye;
        if (f->eye == 2) {                       /* 闭眼：一横 */
            eye = lv_obj_create(box);
            lv_obj_remove_style_all(eye);
            lv_obj_set_size(eye, d / 6, BIGGER(2, d / 40));
            lv_obj_set_style_bg_color(eye, WHITE, 0);
            lv_obj_set_style_bg_opa(eye, LV_OPA_COVER, 0);
            lv_obj_set_style_radius(eye, LV_RADIUS_CIRCLE, 0);
        } else if (f->eye == 3) {                /* 笑眼：向上弯的弧 */
            eye = face_arc(box, d / 4, BIGGER(2, d / 40));
            lv_arc_set_bg_angles(eye, 195, 345);
        } else {                                 /* 点 / 大点 */
            eye = lv_obj_create(box);
            lv_obj_remove_style_all(eye);
            int32_t r = (f->eye == 1) ? d / 9 : d / 12;
            lv_obj_set_size(eye, r, r);
            lv_obj_set_style_bg_color(eye, WHITE, 0);
            lv_obj_set_style_bg_opa(eye, LV_OPA_COVER, 0);
            lv_obj_set_style_radius(eye, LV_RADIUS_CIRCLE, 0);
            p->eye[slot] = eye;                  /* 只有这两档交给眨眼 */
            p->eye_r = r;
        }
        lv_obj_align(eye, LV_ALIGN_CENTER, side * eye_dx, eye_y);
    }

    lv_obj_t *mouth = face_arc(box, d / 2, BIGGER(2, d / 30));
    lv_arc_set_bg_angles(mouth, f->m0, f->m1);
    /* mouth_dy 说的是"相对脸心"，不要再拿半径去补一遍：
       上一版写成 -d/2+d/4，嘴直接压到脸的下边缘外面 */
    lv_obj_align(mouth, LV_ALIGN_CENTER, 0, f->mouth_dy);
    p->mouth = mouth;
}

/* 每 120ms 一拍，只动现在看得见的那张脸。
 * 跑在 LVGL 任务里（和 ui_tick 同一个任务，所以两块代码不会同时改同一棵树） */
static void face_anim_tick(lv_timer_t *t)
{
    (void)t;
    s_anim_frame++;

    /* 只有这两张卡上有脸（见 face_new 那两行），其余三张连句柄都没有 */
    card_t want = s_shown_card;
    if (want != CARD_DIALOG && want != CARD_EMOTION) return;
    if (s_detail_open) return;      /* 展开明细时脸被收掉了，别给隐藏对象做无用功 */

    if (want == CARD_DIALOG) dialog_type_line();

    face_parts_t *p = &s_fp[want];
    /* 没画过的脸，句柄还是全零 —— 第一次切到这张卡之前会走到这里 */
    if (p->mouth == NULL) return;

    bool talking = (s_anim_frame - s_talk_from) < TALK_FRAMES;

    /* 眨眼：只闭这一格（120ms），下一格就睁开。间隔用一条 LCG 摇，
       固定周期的眨法隔着两米看就是一台机器在打拍子 */
    bool blink = false;
    if (p->style <= 1 && p->eye[0] != NULL) {
        if (--s_blink_in <= 0) {
            blink = true;
            s_blink_rng = s_blink_rng * 1103515245u + 12345u;
            s_blink_in = 18 + (int32_t)((s_blink_rng >> 16) % 26);
        }
        for (int slot = 0; slot < 2; slot++) {
            if (p->eye[slot] == NULL) continue;
            lv_obj_set_size(p->eye[slot],
                            blink ? p->d / 6 : p->eye_r,
                            blink ? BIGGER(2, p->d / 40) : p->eye_r);
            /* 改完尺寸必须重新对齐：lv_obj_align 定的是左上角，不重排的话眼睛会往两边各挪一截 */
            lv_obj_align(p->eye[slot], LV_ALIGN_CENTER, (slot == 0 ? -1 : 1) * p->eye_dx, p->eye_y);
        }
    }

    /* 呼吸幅度跟着脸的大小走：对话卡那张 72、情绪卡那张 132，固定 ±3px 在两米外
       就是一张静止的脸。d/36 让两张卡各自约 ±6 / ±9px，嘴角移出相邻像素格才看得见 */
    int32_t dy = p->mouth_dy + BREATH[s_anim_frame % BREATH_FRAMES] * (p->d / 36);
    uint16_t m0 = p->m0, m1 = p->m1;
    if (talking) {
        /* 每两格一张一合（≈480ms 一个来回），收窄的是弧的起止角：
           对"∪"是嘴变小，对"∩"是眉头动 —— 两种都读得出"它在动"，而这是这块屏给观众的反馈 */
        uint16_t k = ((s_anim_frame / 2) & 1) ? (uint16_t)((m1 - m0) / 4) : 0;
        m0 = (uint16_t)(m0 + k);
        m1 = (uint16_t)(m1 - k);
        dy += ((s_anim_frame / 2) & 1) ? -1 : 1;
    }
    lv_arc_set_bg_angles(p->mouth, m0, m1);
    lv_obj_align(p->mouth, LV_ALIGN_CENTER, 0, dy);
}

/* 脸的容器必须在 ui_create 里就和文字一起建好，不能等第一次渲染才 append：
 * flex 列按加入顺序排，那时候再挂就把脸挤到文字下面去了 —— 而对话卡要的是"脸在话上方" */
static void face_new(card_t which, int32_t d)
{
    s_face[which] = lv_obj_create(s_page[which]);
    lv_obj_remove_style_all(s_face[which]);
    lv_obj_set_size(s_face[which], d, d);
    /* 脸是画出来的，不是控件：触摸事件一路穿透到底下那张卡，SOS 按钮不会被脸吃掉。
       OVERFLOW_VISIBLE：嘴的弧半径是 d/4、圆心还往下偏了几十像素，嘴角正好压在容器边上，
       默认那份裁剪会把"∩"的两端剪平，看着像脸被人咬了一口 */
    lv_obj_clear_flag(s_face[which], LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_add_flag(s_face[which], LV_OBJ_FLAG_OVERFLOW_VISIBLE);
    s_face_d[which] = d;
    s_face_drawn[which] = (emotion_t)-1;
}

/* 表情变了才重画。每 250ms 拆一次控件树是给自己找崩溃，而且 1Hz 的数据也撑不起那个频率 */
static void face_show(card_t which, emotion_t e)
{
    if (s_face_drawn[which] != e) {
        s_face_drawn[which] = e;
        face_draw(which, e);
    }
}

/* ---------------- 触摸：小动作本地、改语义的走 command 上行 ---------------- */

/* 按下到发出去要按住这么久。比手机侧那个长按短一点点都行，但不能短到观众擦一下屏
 * 就发出一条 SOS —— 展会上那是最难堪的那种误触。 */
#define SOS_HOLD_MS  1500
#define SOS_HOLD_STEP 60
/* 纵向预算：466 - 顶栏 24 - 提示 24 - 3 段行距 ≈ 400 给"卡 + 这颗钮"。
   120 = 钮内圈弦长 104，正好容得下"按住呼救"这类四个字的 24px 行（96）还留 8 的边；
   上一版那颗 148 + 240 的脸加起来 408，光靠算就知道装不下 —— 圆屏不会报错，只会裁。
   卡片这边最占地方的是"卫星 + 明细全开"那一档：hero 56 + 两行 24×2 + 六行 24×6 + 行距约 250，
   250 + 120 + 24 + 24 + 18 = 436 ≤ 466，装得下 */
#define SOS_SIZE     120

static lv_obj_t *s_sos_fill;      /* 进度环：按住时它一圈圈填满，是唯一的"还在按"证据 */
static line_t s_sos_lab;
static line_t s_hint;
static lv_timer_t *s_hold_timer;
static uint32_t s_hold_ms;
static bool s_hold_fired;

static void sos_lab_home(void)
{
    line_set(&s_sos_lab, "按住呼救");
    lv_arc_set_value(s_sos_fill, 0);
}

static void sos_reset_once(lv_timer_t *t)
{
    (void)t;
    sos_lab_home();
}

/* 上行只走这一条。链路没通就压根不发 —— 发一条手机解不开的帧，手机的处理是关连接、
   一句话不说（§4⑥ 那条真机教训），屏这边的现象是"按了没反应、过几秒掉线"，
   比"没连上"难查得多。args 所有权交给 send_command，这里不再管它 */
static bool send_cmd(int which, cJSON *args)
{
    if (!screen_link_connected()) {
        cJSON_Delete(args);
        ESP_LOGW(TAG, "链路没连上，command{%s} 不发", COMMAND_NAMES[which]);
        return false;
    }
    esp_err_t err = screen_link_send_command(COMMAND_NAMES[which], args);
    ESP_LOGI(TAG, "command{%s} → %s", COMMAND_NAMES[which],
             err == ESP_OK ? "已交给手机" : esp_err_to_name(err));
    return err == ESP_OK;
}

static void sos_fire(void)
{
    /* 这颗钮里的字一律四个字：24px 一行 96，而钮的内圈弦长只有 104。
       五个字就要 120，LVGL 会把它整行断成两行，圆里看起来像钮上糊了一团 */
    if (!screen_link_connected()) {
        /* 链路没通就压根不发，屏上只说"没连手机"这一段事实。
           发一条解不开的帧给手机 = 手机直接关连接（§4⑥ 那条真机教训） */
        line_set(&s_sos_lab, "没连手机");
        ESP_LOGW(TAG, "长按到位但链路没连上：不发 command");
    } else {
        bool ok = send_cmd(CMD_SOS_PRESS, NULL);
        /* 这一句只担保"屏 → 手机"这一跳。手机之后发不发、卫星收没收，
           全部由后面的 state 帧画出来 —— "已送达/发送成功"在这块屏上是不可挽回的错，
           词表和理由见 components/screen_link/screen_link_redline.c */
        line_set(&s_sos_lab, ok ? "交给手机" : "没送过去");
    }
    lv_timer_t *t = lv_timer_create(sos_reset_once, 2500, NULL);
    lv_timer_set_repeat_count(t, 1);
}

static void sos_hold_tick(lv_timer_t *t)
{
    (void)t;
    s_hold_ms += SOS_HOLD_STEP;
    if (s_hold_ms > SOS_HOLD_MS) s_hold_ms = SOS_HOLD_MS;
    lv_arc_set_value(s_sos_fill, (int)(100 * s_hold_ms / SOS_HOLD_MS));
    if (s_hold_ms < SOS_HOLD_MS) return;
    s_hold_fired = true;
    lv_timer_delete(s_hold_timer);
    s_hold_timer = NULL;
    sos_fire();
}

static void sos_event_cb(lv_event_t *e)
{
    switch (lv_event_get_code(e)) {
    case LV_EVENT_PRESSED:
        s_hold_fired = false;
        s_hold_ms = 0;
        /* 上一个还在就先把旧的拆掉。正常路径走不到这里（PRESS_LOST/RELEASED 一定先到），
           但这条的代价是"每 60ms 发一次 sos_press"，留不起那个假设 */
        if (s_hold_timer) lv_timer_delete(s_hold_timer);
        s_hold_timer = lv_timer_create(sos_hold_tick, SOS_HOLD_STEP, NULL);
        break;
    case LV_EVENT_RELEASED:
    case LV_EVENT_PRESS_LOST:
        if (s_hold_timer) {
            lv_timer_delete(s_hold_timer);
            s_hold_timer = NULL;
        }
        /* 没按到位就松手 = 什么都没发生，环退回 0。这里不写"取消"之类的字，
           因为压根还没发出去过，写"已取消"就是又一句替平台下的结论 */
        if (!s_hold_fired) lv_arc_set_value(s_sos_fill, 0);
        s_hold_ms = 0;
        break;
    default:
        break;
    }
}

static void sos_new(lv_obj_t *parent)
{
    lv_obj_t *box = lv_obj_create(parent);
    lv_obj_remove_style_all(box);
    lv_obj_set_size(box, SOS_SIZE, SOS_SIZE);
    lv_obj_set_style_bg_color(box, lv_color_hex(0x1A1214), 0);
    lv_obj_set_style_bg_opa(box, LV_OPA_COVER, 0);
    lv_obj_set_style_radius(box, LV_RADIUS_CIRCLE, 0);
    lv_obj_clear_flag(box, LV_OBJ_FLAG_SCROLLABLE);
    lv_obj_add_flag(box, LV_OBJ_FLAG_CLICKABLE);   /* 这一只是热区，别的全不接事件 */

    s_sos_fill = lv_arc_create(box);
    lv_obj_set_size(s_sos_fill, SOS_SIZE, SOS_SIZE);
    lv_obj_center(s_sos_fill);
    lv_arc_set_bg_angles(s_sos_fill, 0, 360);
    lv_arc_set_range(s_sos_fill, 0, 100);
    lv_arc_set_value(s_sos_fill, 0);
    lv_obj_set_style_arc_color(s_sos_fill, lv_color_hex(0x2A2A2A), LV_PART_MAIN);
    lv_obj_set_style_arc_color(s_sos_fill, ACCENT, LV_PART_INDICATOR);
    lv_obj_set_style_arc_width(s_sos_fill, 8, LV_PART_MAIN);
    lv_obj_set_style_arc_width(s_sos_fill, 8, LV_PART_INDICATOR);
    lv_obj_remove_style(s_sos_fill, NULL, LV_PART_KNOB);
    /* 和脸那条一样：lv_arc_create 默认带 CLICKABLE，留着就是观众把进度环拖着自己改 */
    lv_obj_clear_flag(s_sos_fill, LV_OBJ_FLAG_CLICKABLE | LV_OBJ_FLAG_SCROLLABLE);

    line_new(&s_sos_lab, box, s_f22 ? s_f22 : NULL);
    lv_obj_align(s_sos_lab.lab, LV_ALIGN_CENTER, 0, 0);
    lv_obj_set_style_text_color(s_sos_lab.lab, ACCENT, 0);
    lv_obj_add_event_cb(box, sos_event_cb, LV_EVENT_PRESSED, NULL);
    lv_obj_add_event_cb(box, sos_event_cb, LV_EVENT_RELEASED, NULL);
    lv_obj_add_event_cb(box, sos_event_cb, LV_EVENT_PRESS_LOST, NULL);
    sos_lab_home();
}

/* 明细层的开与关，唯一一份实现（上下滑、切卡、横幅三处都走它）。
   必须只有一份，因为"展开明细时把脸收掉"这条不是审美：情绪卡的脸 132px，
   加五行明细必然顶穿圆屏，结果是呼救钮被挤出可视区 —— 那块屏上最不该看不见的是按钮。
   脸是装饰，明细是数据；两者要抢位置时让装饰先走。
   这个判断要是被抄成两份，改的人只会改一处，另一处就把钮顶掉而没人看得见 ——
   上一版切卡那一段就是这么把脸丢下的：它只抹了明细的 HIDDEN，没把脸放回来 */
static void detail_set_open(card_t which, bool open)
{
    if (s_detail_open == open) return;
    s_detail_open = open;
    if (open) lv_obj_clear_flag(s_card[which].detail, LV_OBJ_FLAG_HIDDEN);
    else lv_obj_add_flag(s_card[which].detail, LV_OBJ_FLAG_HIDDEN);
    if (s_face[which] != NULL) {
        if (open) lv_obj_add_flag(s_face[which], LV_OBJ_FLAG_HIDDEN);
        else lv_obj_clear_flag(s_face[which], LV_OBJ_FLAG_HIDDEN);
    }
    ESP_LOGI(TAG, "明细层 %s：%s", CARD_NAMES[which], open ? "展开" : "收起");
}

/* ---------------- 手势：左右滑切卡 / 单击互动 / 长按交回策略 ---------------- */

/* 不用 LV_EVENT_GESTURE。这份 lvgl 9.4 的源码里那条只发给**被按住的那个对象**
   （indev/lv_indev.c 里 send_event(LV_EVENT_GESTURE, indev_act) 那一支），别的面上想收到
   得逐个人为对象加 LV_OBJ_FLAG_GESTURE_BUBBLE；而且只要链路上有一层可滚动的容器，
   滑动会被吞成滚动，事件根本不发。开源那边（小智）踩过同一坑。
   自己按按下点和松手点算差值，还顺带把阈值拿回自己手里：LVGL 那条 scroll_limit 只有 10px，
   圆屏上那是"蹭一下"，观众擦个灰就把卡切走了。60px ≈ 5.7mm（这块屏 266dpi），
   是一个手指有意滑动、但没人会不小心蹭到的距离 */
#define SWIPE_MIN_PX   60
/* 按住卡面这么久再松手 = 请求把定卡权交回手机。比 SOS 那颗的 1500ms 短：那颗要发呼救，
   误触的代价是一场假的救援；这条只是交回策略，最坏是"下一张卡由手机定"。
   但也不贴着 LVGL 的 long_press_time(400ms)：那个数是"手抖也算"，交回策略不该手抖出来 */
#define LONG_PRESS_MS  800

static lv_point_t s_press_pt;
static uint32_t s_press_tick;
static bool s_press_live;       /* 有一根手指正按在卡面上，且还没结算 */

/* 一次触摸只认一个动作。RELEASED 和 PRESS_LOST 都会到这里，谁先到谁结算，
   s_press_live 归零保证同一次触摸不算两遍。
 *
 * 明细层从这一版起**归上下滑**，单击不再切它。不是顺手改的：契约里 poke 就是单击，
 * 而手机那边一次 poke 会把卡切成表情卡并留 8 秒（CardPolicy 那一条），
 * 同一根手指既展开明细又把整张卡换掉，展开的那 6 行 1 秒内就随着旧卡一起没了 ——
 * 屏幕上看着像"我点了一下它自己乱跳"。所以：单击只负责"我在玻璃上动过"，
 * 看明细是另一条确定的手势 */
static void swipe_cb(lv_event_t *e)
{
    lv_event_code_t code = lv_event_get_code(e);
    lv_indev_t *indev = (lv_indev_t *)lv_event_get_param(e);
    if (indev == NULL) return;

    if (code == LV_EVENT_PRESSED) {
        lv_indev_get_point(indev, &s_press_pt);
        s_press_tick = lv_tick_get();
        s_press_live = true;
        /* 这一行存在的唯一理由：证明"手指确实进了这个回调"。上一轮 240 秒串口零输出，
           那份日志分不清三件事 —— 没滑 / 触摸驱动没起来 / 事件没挂到这一层。有这行就能分开 */
        ESP_LOGI(TAG, "按下卡面 (%d,%d) 当前卡=%s", s_press_pt.x, s_press_pt.y, CARD_NAMES[s_shown_card]);
        return;
    }
    if (code != LV_EVENT_RELEASED && code != LV_EVENT_PRESS_LOST) return;
    if (!s_press_live) return;
    s_press_live = false;
    uint32_t held = lv_tick_diff(lv_tick_get(), s_press_tick);

    lv_point_t up;
    lv_indev_get_point(indev, &up);
    int dx = up.x - s_press_pt.x;
    int dy = up.y - s_press_pt.y;

    /* 没到阈值的触摸也记。SWIPE_MIN_PX=60 是拿 266dpi 算出来的（≈5.7mm），从来没人量过；
       把它换成量出来的数，靠的就是这一行的 dx/dy 分布。判定写在动作日志之前，
       所以"滑了但没切卡"和"根本没滑"在日志里是两条不同的样子 */
    const char *verdict = (abs(dx) >= SWIPE_MIN_PX && abs(dx) >= abs(dy)) ? "横滑"
                        : (abs(dy) >= SWIPE_MIN_PX) ? "竖滑"
                        : (held >= LONG_PRESS_MS) ? "长按" : "单击";
    ESP_LOGI(TAG, "抬手 dx=%d dy=%d held=%ums → 判为%s（阈值 %dpx）",
             dx, dy, (unsigned)held, verdict, SWIPE_MIN_PX);

    if (abs(dx) >= SWIPE_MIN_PX && abs(dx) >= abs(dy)) {
        /* 只报"往哪边滑了"，不报"要画哪张"：五张里下一张是哪张、SOS 期间该不该顶回来，
           全是手机 CardPolicy / stepCard 的事。定卡权一次都不下发到屏 */
        cJSON *args = cJSON_CreateObject();
        cJSON_AddNumberToObject(args, "dir", dx > 0 ? 1 : -1);
        ESP_LOGI(TAG, "滑动 %dpx → card_next(dir=%d)", dx, dx > 0 ? 1 : -1);
        send_cmd(CMD_CARD_NEXT, args);
        return;
    }
    if (abs(dy) >= SWIPE_MIN_PX) {
        /* 上滑=把下面的东西拉进视野=展开，下滑=收起。这里是"定开/定关"不是 toggle：
           一次滑动该有一个确定的结果，不用猜屏记得的上一态是什么 */
        detail_set_open(s_shown_card, dy < 0);
        return;
    }
    if (held >= LONG_PRESS_MS) {
        /* 钉住之后屏上就再也不会跟着车里的事变了，而现场最容易发生的就是滑两下然后忘了。
           手机设置页那个选择器是钉住的入口，这一条是它的出口（契约「上行」那节） */
        ESP_LOGI(TAG, "按住卡面 %ums → card_auto", (unsigned)held);
        send_cmd(CMD_CARD_AUTO, NULL);
        return;
    }
    ESP_LOGI(TAG, "单击卡面 → poke");
    send_cmd(CMD_POKE, NULL);
    /* 链路没通时 send_cmd 自己会把这条咽掉并留一行日志：发一条手机解不开的帧，
       手机的处理是关连接、一句话不说（§4⑥ 那条真机教训） */
}

static void card_new(card_t which, const lv_font_t *hero_font)
{
    card_ui_t *c = &s_card[which];

    line_new_w(&c->hero, s_page[which], hero_font, UI_SAFE_W);
    lv_obj_set_style_text_color(c->hero.lab, HERO, 0);
    line_new_w(&c->sub[0], s_page[which], s_f22 ? s_f22 : NULL, UI_SAFE_W);
    line_new_w(&c->sub[1], s_page[which], s_f22 ? s_f22 : NULL, UI_SAFE_W);
    lv_obj_set_style_text_color(c->sub[1].lab, GRAY, 0);

    /* 明细层是一个容器，整块藏/显 —— 逐行设 HIDDEN 迟早漏一行 */
    c->detail = lv_obj_create(s_page[which]);
    lv_obj_remove_style_all(c->detail);
    lv_obj_set_size(c->detail, LV_PCT(100), LV_SIZE_CONTENT);
    lv_obj_set_flex_flow(c->detail, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_flex_align(c->detail, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER,
                          LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_row(c->detail, 2, 0);
    lv_obj_clear_flag(c->detail, LV_OBJ_FLAG_SCROLLABLE | LV_OBJ_FLAG_CLICKABLE);
    for (int i = 0; i < DETAIL_LINES; i++) {
        line_new_w(&c->d[i], c->detail, s_f22 ? s_f22 : NULL, UI_SAFE_W);
        lv_obj_set_style_text_color(c->d[i].lab, GRAY, 0);
    }
    lv_obj_add_flag(c->detail, LV_OBJ_FLAG_HIDDEN);
}

/* 固定文案也要过闸，而且开机就查：这张表是屏自己写的话，人改的时候只会想"这话挺准"，
 * 不会想到「平台已受理」那条禁词正好被包在一句否定里。真改错了不会崩，
 * 只会现场冒出一句越界话 —— 所以要吵在开机，不要吵在展台上 */
static void banner_selfcheck(void)
{
    for (int i = 0; i <= EV_COUNT; i++) {
        if (screen_link_copy_is_banned(EVENT_BIG[i]))
            ESP_LOGE(TAG, "横幅越界文案 big[%d]=%s", i, EVENT_BIG[i]);
        if (screen_link_copy_is_banned(EVENT_SMALL[i]))
            ESP_LOGE(TAG, "横幅越界文案 small[%d]=%s", i, EVENT_SMALL[i]);
    }
    /* 中文枚举手同样逐条查。PHASE_CN 里只要写进一句「发送成功」—— 它正好是
     * SosCopy.BANNED 里那条 —— 卫星卡就会每帧踩一次红线，而屏上看着一切正常。
     * 闸管的是"画到屏上的话"，不问这句话是谁写的，所以这几张表都在射程里 */
    for (int i = 0; i < PH_COUNT; i++) {
        if (screen_link_copy_is_banned(PHASE_CN[i]))
            ESP_LOGE(TAG, "相位越界文案 PHASE_CN[%d]=%s", i, PHASE_CN[i]);
    }
    for (int i = 0; i < PRIMARY_COUNT; i++) {
        if (screen_link_copy_is_banned(PRIMARY_CN[i]))
            ESP_LOGE(TAG, "主链路越界文案 PRIMARY_CN[%d]=%s", i, PRIMARY_CN[i]);
    }
    for (int i = 0; i < EM_COUNT; i++) {
        if (screen_link_copy_is_banned(EMOTION_CN[i]))
            ESP_LOGE(TAG, "表情越界文案 EMOTION_CN[%d]=%s", i, EMOTION_CN[i]);
    }
}

static void banner_new(lv_obj_t *parent)
{
    s_banner = lv_obj_create(parent);
    lv_obj_remove_style_all(s_banner);
    lv_obj_set_size(s_banner, LV_PCT(100), LV_SIZE_CONTENT);
    lv_obj_set_flex_flow(s_banner, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_flex_align(s_banner, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER,
                          LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_row(s_banner, 0, 0);
    /* 不接点击：观众戳横幅不该有任何后果，展开明细那套只归卡面 */
    lv_obj_clear_flag(s_banner, LV_OBJ_FLAG_SCROLLABLE | LV_OBJ_FLAG_CLICKABLE);

    line_new_w(&s_banner_big, s_banner, s_f32 ? s_f32 : NULL, UI_SAFE_W);
    lv_obj_set_style_text_color(s_banner_big.lab, ACCENT, 0);
    line_new_w(&s_banner_small, s_banner, s_f22 ? s_f22 : NULL, UI_SAFE_W);
    /* 说明行不用 GRAY：横幅是"此刻发生的事"，黑底上要跳出来；GRAY 留给不用管的数据 */
    lv_obj_set_style_text_color(s_banner_small.lab, WHITE, 0);

    /* flex 列只跳过 HIDDEN 的子对象，所以没事件时整块藏掉，一行都不占 */
    lv_obj_add_flag(s_banner, LV_OBJ_FLAG_HIDDEN);
}

static void ui_create(void)
{
    WHITE = lv_color_hex(0xF2F2F2);
    GRAY = lv_color_hex(0x8A8A8A);         /* 黑底 AMOLED，上一版 0x6B6B6B 在屏上几乎看不见 */
    ACCENT = lv_color_hex(0xFF6B5A);       /* 呼救那颗：红，别用蓝 —— 蓝在这块屏上和"在线"混 */
    HERO = lv_color_hex(0xFFF3E0);

    lv_obj_t *scr = lv_screen_active();
    lv_obj_set_style_bg_color(scr, lv_color_black(), 0);
    lv_obj_set_style_text_color(scr, WHITE, 0);
    /* 正文一律走 storage 里那份字库；读不到就保持编译期的内置思源（缺字画方块，但不至于全黑） */
    if (s_f22 != NULL) lv_obj_set_style_text_font(scr, s_f22, 0);

    /* 圆屏能用的宽度随 y 变，所以整体是一条居中的纵列：顶栏 → 卡片 → 呼救钮 → 一句提示 */
    lv_obj_t *root = lv_obj_create(scr);
    lv_obj_remove_style_all(root);
    lv_obj_set_size(root, LV_PCT(100), LV_PCT(100));
    lv_obj_set_flex_flow(root, LV_FLEX_FLOW_COLUMN);
    lv_obj_set_flex_align(root, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER, LV_FLEX_ALIGN_CENTER);
    lv_obj_set_style_pad_row(root, 6, 0);
    lv_obj_clear_flag(root, LV_OBJ_FLAG_SCROLLABLE);

    line_new(&s_badge, root, NULL);
    lv_obj_set_style_text_color(s_badge.lab, GRAY, 0);

    /* 横幅夹在顶栏和卡片之间。放在上面而不是浮在中间：
       压在卡上会盖掉 hero 那个数，而这块屏最不该被临时提示顶掉的是最底下那颗呼救钮 ——
       它跟着 flex 列一起往下挪，代价是横幅占的两行 32+22 要从卡片预算里扣，
       所以 banner_tick 弹它的时候会把展开着的明细层先收掉 */
    banner_new(root);

    for (int i = 0; i < CARD_COUNT; i++) {
        s_page[i] = page_new(root);
        lv_obj_add_flag(s_page[i], LV_OBJ_FLAG_HIDDEN);
        /* 卡面接触摸，但**不接"画哪张卡"这件事** —— 那条判据没动：手势只往手机发请求，
           下一帧的 state.ui.card 仍然是手机算出来的（明细层归上下滑，见 swipe_cb 上面那段） */
        lv_obj_add_flag(s_page[i], LV_OBJ_FLAG_CLICKABLE);
        lv_obj_set_style_bg_opa(s_page[i], LV_OPA_TRANSP, 0);
        /* 手势挂在卡面这三条事件上，不挂 LV_EVENT_GESTURE（原因见 swipe_cb 上面那段）。
           呼救那颗是页的兄弟节点、有自己的 PRESSED/RELEASED，手指落在它身上不会冒到这一层 */
        lv_obj_add_event_cb(s_page[i], swipe_cb, LV_EVENT_PRESSED, NULL);
        lv_obj_add_event_cb(s_page[i], swipe_cb, LV_EVENT_RELEASED, NULL);
        lv_obj_add_event_cb(s_page[i], swipe_cb, LV_EVENT_PRESS_LOST, NULL);
    }
    /* 先脸后字：flex 列按加入顺序排，那两张卡要的是脸在话上方。
       直径是拿 466 的纵向预算倒推的：顶栏 22 + 卡 + 呼救钮 112 + 提示 22 + 三段行距，
       留给卡的是 ~226；情绪卡 150 的脸 + hero 32 + 两行 22 已经 238，所以脸收到 132。
       圆屏装不下不会报错，只会把上下两头裁掉 —— 而最底下那颗钮被裁掉就等于没有交互 */
    face_new(CARD_DIALOG, 72);
    card_new(CARD_DIALOG, s_f32 ? s_f32 : NULL);
    face_new(CARD_EMOTION, 132);
    card_new(CARD_EMOTION, s_f32 ? s_f32 : NULL);
    card_new(CARD_STATUS, s_f32 ? s_f32 : NULL);       /* 主词是中文，56px 的中文比 32px 更难读 */
    card_new(CARD_SAT, s_f56 ? s_f56 : &lv_font_montserrat_48);
    card_new(CARD_CLOCK, s_f56 ? s_f56 : &lv_font_montserrat_48);

    sos_new(root);

    line_new(&s_hint, root, NULL);
    lv_obj_set_style_text_color(s_hint.lab, GRAY, 0);

    lv_obj_clear_flag(s_page[CARD_STATUS], LV_OBJ_FLAG_HIDDEN);

    /* 首帧就写中文：这一屏同时证明两件事 —— 面板点亮了，以及那份字库真的画得出汉字。
       用 Montserrat 的话汉字会全变方块，而那种失败在串口日志里一点痕迹都没有 */
    banner_selfcheck();
    line_set(&s_badge, "车宠 · 展示端");
    line_set(&s_card[CARD_STATUS].hero, "等手机接入");
    /* 这一行离圆边最近：466 的直径在这一条弦上只剩约 250px，十个字是上限
       （#32 那个"最后一个字不见了"就是在这行上量出来的，超了会折行、把呼救钮顶出圆）。
       四个手势里只写观众要用的两个，长按交回策略是给演示操作员看的 */
    line_set(&s_hint, "滑动切卡 · 上滑看明细");
}

/* 把 "还有多少秒" 说成 mm:ss。没有那个数就说"星历没算出来"，绝不显示 -1 */
static void fmt_mmss(char *out, size_t n, opt_t sec)
{
    if (!sec.present) {
        strlcpy(out, "--:--", n);
        return;
    }
    long s = (long)(sec.v < 0 ? 0 : sec.v);
    snprintf(out, n, "%02ld:%02ld", s / 60, s % 60);
}

static void fmt_num(char *out, size_t n, const char *unit, opt_t v, int decimals)
{
    if (!v.present) {
        strlcpy(out, "-", n);
        return;
    }
    if (decimals == 0) {
        snprintf(out, n, "%ld%s", (long)(v.v + 0.5), unit);
    } else {
        snprintf(out, n, "%.*f%s", decimals, v.v, unit);
    }
}

/* 判据第 2 条：>3s 没帧就把顶栏变灰并写"链路中断 mm:ss"，画面**保留最后一帧**。
 * 这里只改顶栏，正文一个字不清 —— 清屏在展会上是最难看的那种错 */
static void render_badge(void)
{
    bool up = screen_link_connected();
    uint32_t gap = screen_link_state_gap_s();
    char buf[UI_LINE_BYTES];

    if (!up && s_state_seq == 0) {
        /* 一次都没连上过。gap 此时是头文件写明的哨兵 UINT32_MAX，
           不先问这一句就会显示"中断 4294967295 秒" —— 探针踩过这个坑 */
        strlcpy(buf, "等手机接入", sizeof(buf));
    } else if (!up) {
        snprintf(buf, sizeof(buf), "链路离线 重连中");
    } else if (gap > 3) {
        snprintf(buf, sizeof(buf), "链路中断 %02lu:%02lu",
                 (unsigned long)(gap / 60), (unsigned long)(gap % 60));
    } else {
        /* 原来是「在线 #412 v2」—— 帧号和契约版本是调试位，不是给观众读的话：
         * 它俩变了不代表任何事变了，而"在线"这一件事下面那颗卡和顶栏颜色已经说了。
         * 数还留着，在 log_ui 那条串口日志里，只是不印到玻璃上（#31） */
        snprintf(buf, sizeof(buf), "在线");
    }
    line_set(&s_badge, "%s", buf);
    lv_obj_set_style_text_color(s_badge.lab, (up && gap <= 3) ? WHITE : GRAY, 0);
}

/* 明细层整块重画：把要全量字段的行一次写完，没写完的抹成空串。
 * 逐行判断"这行要不要更新"迟早漏一行 —— 而漏的那一行恰好是过期数据，
 * 在展会上就是"屏上写着待补发 3，手机早清了"那种没人报错的错 */
static void detail_set(card_ui_t *c, int used, const char *const lines[DETAIL_LINES])
{
    for (int i = 0; i < DETAIL_LINES; i++) {
        bool has = i < used && lines[i] != NULL && lines[i][0] != '\0';
        line_set(&c->d[i], "%s", has ? lines[i] : "");
        /* 空行必须真藏掉：flex 列只会跳过 HIDDEN 的子对象，留着就是一行行距。
           圆屏纵向就那么点，明细层多占的 30px 最后是从呼救钮身上扣的 */
        if (has) lv_obj_clear_flag(c->d[i].lab, LV_OBJ_FLAG_HIDDEN);
        else lv_obj_add_flag(c->d[i].lab, LV_OBJ_FLAG_HIDDEN);
    }
}

static void render_status(const view_t *v)
{
    card_ui_t *c = &s_card[CARD_STATUS];
    char fence[UI_LINE_BYTES], link[UI_LINE_BYTES], sat[UI_LINE_BYTES];

    /* hero 只放一个词，且是"观众隔两米该先看到的那个"：围栏越界压过一切，
       其次才是链路。完整链路名放明细，别塞进 hero —— 塞进去就等于没做大字 */
    if (v->fence_active && !v->fence_inside) {
        line_set(&c->hero, "已越界");
    } else if (v->fence_active) {
        line_set(&c->hero, "围栏内");
    } else {
        line_set(&c->hero, "%s", v->link);
    }
    line_set(&c->sub[0], "蜂窝%s   卫星%s", v->cell_ok ? "在" : "无",
             v->sat_ok ? "已锁定" : "未锁定");
    /* 这一行原来是协议原值「idle  GW-07」：星名可以当名字画，相位不行 ——
       它是个状态机取值，观众读不出"locked"是好是坏（#31） */
    line_set(&c->sub[1], "%s  卫星 %s", v->sat_phase, v->sat_name);

    if (v->fence_active) {
        snprintf(fence, sizeof(fence), "围栏 %s（%s）", v->fence_inside ? "内" : "外",
                 v->fence_name);
    } else {
        strlcpy(fence, "围栏未启用", sizeof(fence));
    }
    snprintf(link, sizeof(link), "主链路 %s", v->link);
    snprintf(sat, sizeof(sat), "卫星 %s", v->sat_name);
    const char *d[DETAIL_LINES] = { link, fence, sat, v->sat_phase, NULL, NULL };
    detail_set(c, 4, d);
}

static void render_sat(const view_t *v, char *mmss)
{
    card_ui_t *c = &s_card[CARD_SAT];
    char dur[32], el[32], az[32], cnr[32], pend[40], drop[40];
    char l2[UI_LINE_BYTES], l3[UI_LINE_BYTES], l4[UI_LINE_BYTES], l5[UI_LINE_BYTES];
    fmt_num(dur, sizeof(dur), "s", v->dur, 0);
    fmt_num(el, sizeof(el), "°", v->max_el, 0);
    fmt_num(az, sizeof(az), "°", v->aim_az, 0);
    fmt_num(cnr, sizeof(cnr), "", v->cnr, 1);

    /* 掉线和等过顶是两件事，不能挤在同一句里（schema 特意这么写的） */
    if (!v->module_ok) {
        line_set(&c->hero, "--:--");
        line_set(&c->sub[0], "卫星终端离线");
        line_set(&c->sub[1], "心跳只能留在手机队列");
        const char *d0[DETAIL_LINES] = { "终端离线", v->eph_fail, NULL, NULL, NULL, NULL };
        detail_set(c, 2, d0);
        return;
    }

    /* #35：窗口真的开着的时候，next_pass_in_s 就是 0，而上一版照"倒计时"画，
       于是屏上永远写着「00:00 下次过境」—— 0 秒到底是"还要等 0 秒"还是"已经不用等了"，
       现场没人读得出来。判据用协议给的 phase，不拿 0 猜：in-window 的那几个取值
       和 core/ai/Skills.kt 的 IN_WINDOW 同一份（2026-11-02 实拍第 4~6 步就是这个画面） */
    bool in_window = v->phase_code >= 0 && v->phase_code < PH_COUNT
                     && PHASE_IN_WINDOW[v->phase_code];

    if (in_window) {
        line_set(&c->hero, "窗口开着");
        /* 和横幅 sat_visible 那一句同一个口径：这几天里就这几分钟能发 */
        line_set(&c->sub[0], "现在这几分钟能发呼救");
    } else if (v->next_in.present) {
        /* hero 是那个倒计时数字：卫星卡上观众唯一想知道的是"还要等多久能发" */
        line_set(&c->hero, "%s", mmss);
        line_set(&c->sub[0], "下次过境");
    } else {
        line_set(&c->hero, "--:--");
        /* 星历算不出来 ≠ 天上没卫星：这句在 App 侧就定稿了，屏只负责画 */
        line_set(&c->sub[0], "%s", v->eph_fail[0] ? v->eph_fail : "星历还没算出窗口");
    }
    line_set(&c->sub[1], "%s  卫星 %s", v->sat_phase, v->sat_name);

    if (v->q_pending_present) {
        if (v->q_cap.present) {
            snprintf(pend, sizeof(pend), "待补发 %.0f / %.0f", v->q_pending, v->q_cap.v);
        } else {
            snprintf(pend, sizeof(pend), "待补发 %.0f", v->q_pending);
        }
    } else {
        /* 没这个数和"队里 0 条"是两句话：前者是手机还没算，后者是确实都发出去了 */
        strlcpy(pend, "待补发 -", sizeof(pend));
    }
    /* 丢了条数就如实报，不能假装没丢（schema 那条注释是这么要求的） */
    if (v->q_drop.present) {
        snprintf(drop, sizeof(drop), "已丢掉 %.0f 条", v->q_drop.v);
    } else {
        strlcpy(drop, "队列没挤掉过一条", sizeof(drop));
    }
    snprintf(l2, sizeof(l2), "窗口 %s", dur);
    snprintf(l3, sizeof(l3), "最大仰角 %s  方位 %s", el, az);
    snprintf(l4, sizeof(l4), "CNR %s dB-Hz  %s", cnr, pend);
    snprintf(l5, sizeof(l5), "下次过境 %s", v->next_in.present ? mmss : "未知");
    const char *d[DETAIL_LINES] = { v->sat_name, l5, l2, l3, l4, drop };
    detail_set(c, 6, d);
}

static void render_dialog(const view_t *v)
{
    card_ui_t *c = &s_card[CARD_DIALOG];

    face_show(CARD_DIALOG, v->emotion);
    /* 对话卡的 hero 是那句"话"本身，32px 换行显示；两行说明留给"这句话从哪来"。
       行宽现在是 UI_SAFE_W 那把尺：上一版撑满 466，15 个 32px 汉字 = 480，
       两端伸到圆外面去了（#32 —— framebuffer 里字是全的，玻璃上没点亮） */
    dialog_type_line();   /* 逐字出现，不是整句砸上去：观众要看见"这是刚说出来的" */
    /* 板子有麦（BSP_CAPS_AUDIO_MIC=1），但这份固件没接采集，screen_link_send_dialog_up
       也没有调用者。所以这句不能写"屏上按住说话"——上一版写了，观众照着戳屏，
       什么都不发生，那就是"完全不知道怎么用"的来源之一 */
    line_set(&c->sub[0], "屏还没接麦：话在手机上说");
    /* #36 原来这一行是 EMOTION_CN[v->emotion]，也就是把内部那七个取值之一印在话下面。
       表情已经用那张脸画了，再配一个词就是多余，而且它会说错：掉线的那句答句
       配一个"开心"，观众先怀疑的是这块屏。字清了，脸归手机 */
    line_set(&c->sub[1], "");

    const char *d[DETAIL_LINES] = { v->link, NULL, NULL, NULL, NULL, NULL };
    detail_set(c, 1, d);
}

static void render_emotion(const view_t *v)
{
    card_ui_t *c = &s_card[CARD_EMOTION];

    face_show(CARD_EMOTION, v->emotion);
    /* 这张卡靠脸说话，字只有一句：表情名当 hero（32px 中文），链路放次行 */
    line_set(&c->hero, "%s", EMOTION_CN[v->emotion]);
    line_set(&c->sub[0], "主链路 %s", v->link);
    line_set(&c->sub[1], "表情由手机定");

    const char *d[DETAIL_LINES] = { v->link, v->sat_phase, NULL, NULL, NULL, NULL };
    detail_set(c, 2, d);
}

static void render_clock(const view_t *v)
{
    card_ui_t *c = &s_card[CARD_CLOCK];
    int64_t ts = screen_link_state_ts_ms();
    uint32_t age = screen_link_state_age_ms();
    long tz = v->tz_min;
    char tzn[UI_LINE_BYTES], age_s[UI_LINE_BYTES];

    if (ts == 0) {
        line_set(&c->hero, "--:--");
        line_set(&c->sub[0], "还没有一帧");
        line_set(&c->sub[1], "时间来自手机");
        const char *d0[DETAIL_LINES] = { NULL, NULL, NULL, NULL, NULL, NULL };
        detail_set(c, 0, d0);
        return;
    }
    /* 手机时间 + 本地过了多少毫秒。断线时 age 是 UINT32_MAX，那就冻结在最后一帧 ——
       钟停住是可接受的，跳成一个随机的未来时间不是 */
    int64_t ms = ts + (age == UINT32_MAX ? 0 : age);
    if (tz != TZ_NONE) ms += (int64_t)tz * 60000;
    time_t t = (time_t)(ms / 1000);
    struct tm tmv;
    gmtime_r(&t, &tmv);
    /* hero 只到分（56px 的时:分是这块圆屏上能读两米远的那个数），秒放次行 */
    line_set(&c->hero, "%02d:%02d", tmv.tm_hour, tmv.tm_min);
    line_set(&c->sub[0], "%02d秒  %04d-%02d-%02d", tmv.tm_sec, tmv.tm_year + 1900,
             tmv.tm_mon + 1, tmv.tm_mday);
    /* 没给时区就明确标 UTC。屏上悄悄按 UTC 画一个本地人看的钟，是那种没人报错的错。
       印度 +5:30、尼泊尔 +5:45 这些 tz_min 不是整小时，只报小时会差半小时 —— 演示现场
       钟面对不上手机，观众第一反应是这块屏不准 */
    if (tz == TZ_NONE) {
        strlcpy(tzn, "UTC（手机没给时区）", sizeof(tzn));
    } else if (labs(tz) % 60 != 0) {
        snprintf(tzn, sizeof(tzn), "UTC%c%ld:%02ld", tz >= 0 ? '+' : '-',
                 labs(tz) / 60, labs(tz) % 60);
    } else {
        snprintf(tzn, sizeof(tzn), "UTC%c%ld", tz >= 0 ? '+' : '-', labs(tz) / 60);
    }
    line_set(&c->sub[1], "%s", age == UINT32_MAX ? "链路停了 · 停在最后一帧" : tzn);

    if (age == UINT32_MAX) strlcpy(age_s, "链路离线，钟停在最后一帧", sizeof(age_s));
    else snprintf(age_s, sizeof(age_s), "这一帧过来 %.1fs", (double)age / 1000.0);
    const char *d[DETAIL_LINES] = { tzn, age_s, "时间来自手机", NULL, NULL, NULL };
    detail_set(c, 3, d);
}

/*
 * 这两条日志是给"用电脑模拟手机测"那轮留的唯一一双眼睛：屏焊在板子上，人在 PC 这边
 * 看不见画面，只能从串口推断"切卡这个动作真的执行了"和"1Hz 重画没有把堆吃掉"。
 *
 * 后面那三个 internal/DMA 的数是第二次上板才加的，因为第一次上板暴露了一件纯看代码看不出来的事：
 * 每一次 flush 都返回 ESP_ERR_NO_MEM（`lcd_panel.io.spi: spi transmit (queue) color failed`），
 * 也就是屏上其实什么都没画出来。总堆 6.9MB 空着，所以漏的不是 PSRAM —— QSPI 屏的画缓冲在 PSRAM，
 * 而 S3 的 SPI DMA 不能直接读 PSRAM，驱动必须按**整块**现malloc一块内部 DMA 内存当中转站。
 * 决定屏能不能亮的就是内部堆，特别是"最大连续块"这一项，而 total free 那个数完全骗人。
 */
static uint32_t s_ticks;

/* 决定屏能不能亮的不是总堆（6.9MB 全空着），是内部 RAM 里**最大那一块连续**的 DMA 内存：
   QSPI 屏的画缓冲在 PSRAM，而 S3 的 SPI 驱动明确写着外部内存不能直接 DMA
   （esp_driver_spi/src/gpspi/spi_common.c 里那句 "external memory is not supported now"），
   所以每次 flush 都要按整块现malloc一块内部内存当中转站。 */
static void log_ram(const char *where)
{
    /* 中转站要多大 = 一段的字节数。BSP 那份参数是「整屏一次传」，所以 50 行高的画缓冲
       一次 flush 就是一整块 46,600；我们自己初始化时把上限压到 FLUSH_MAX_BYTES，
       esp_lcd_panel_io_spi 会把一次 flush 切成几段送，每段只要一块这么大的中转站 */
    const unsigned flush_bytes = BSP_LCD_H_RES * 50 * 2;
    ESP_LOGI(TAG, "内存[%s] 内部 free=%u 最大块=%u / DMA free=%u 最大块=%u（一次 flush %u 字节，切 %u 段，每段中转站要 %u）",
             where,
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL),
             (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_INTERNAL),
             (unsigned)heap_caps_get_free_size(MALLOC_CAP_DMA),
             (unsigned)heap_caps_get_largest_free_block(MALLOC_CAP_DMA),
             flush_bytes,
             (flush_bytes + FLUSH_MAX_BYTES - 1) / FLUSH_MAX_BYTES,
             (unsigned)FLUSH_MAX_BYTES);
}

static void log_ui(const view_t *v)
{
    ESP_LOGI(TAG, "屏：卡=%s 表情=%s 帧#%lu free=%u 低=%u", CARD_NAMES[v->card],
             EMOTION_NAMES[v->emotion], (unsigned long)s_state_seq,
             (unsigned)esp_get_free_heap_size(), (unsigned)esp_get_minimum_free_heap_size());
    log_ram("切卡");
}

/* 横幅自己走完 ttl：只动显隐和文本，**不碰画哪张卡**（那条归属仍然只在手机的 state.ui.card）。
 * 每拍都要跑，所以调用点在 ui_tick 那个"没新帧就返回"之前 —— 否则一条横幅会因为
 * 手机停推而永远挂在屏上，那比不弹更糟：观众会以为那句话是常态。 */
static void banner_tick(void)
{
    banner_msg_t pend;

    xSemaphoreTake(s_lock, portMAX_DELAY);
    pend = s_evt_pend;
    s_evt_pend.armed = false;
    xSemaphoreGive(s_lock);

    int64_t now = esp_timer_get_time();

    if (pend.armed) {
        uint32_t left = pend.left_ms != 0 ? pend.left_ms : BANNER_DEFAULT_MS;
        if (left < BANNER_MIN_MS) left = BANNER_MIN_MS;
        line_set(&s_banner_big, "%s", pend.big);
        line_set(&s_banner_small, "%s", pend.small);
        lv_obj_clear_flag(s_banner, LV_OBJ_FLAG_HIDDEN);
        s_banner_on = true;
        s_banner_until_us = now + (int64_t)left * 1000;
        /* 展开着的明细先收掉：明细 6 行 22px 加横幅两行 32+22，情绪卡那张脸还在，
           三样一起顶出去，圆屏不会报错，只会把最底下那颗呼救钮裁到看不见 */
        detail_set_open(s_shown_card, false);
        ESP_LOGI(TAG, "横幅：%s / %s（%ums）", pend.big, pend.small, (unsigned)left);
    } else if (s_banner_on && now >= s_banner_until_us) {
        lv_obj_add_flag(s_banner, LV_OBJ_FLAG_HIDDEN);
        s_banner_on = false;
    }
}

/* ui_tick 的节拍，毫秒。下面那个"多久没听到 state"的累计按这个数加，
   所以两处必须用同一个常量 —— 改节拍忘了改累计，落回钟面就变成永远到不了或者秒到 */
#define UI_TICK_MS 250

/* 断链落回钟面。这是整份固件里**唯一**允许屏自己挑卡的一档，契约里写死了它
 * （protocol/screen-link.md「上行：屏只能请求，不能决定」）。
 * 为什么是钟：链路一断，屏上挂着的是一张不再更新的卫星倒计时 —— 冻在 00:07 的那个数
 * 是在替一个已经联系不上的手机，维持一句它没法负责的话。钟至少还是屏自己给得出的东西
 * （虽然也停在最后一帧，钟面那一行会说）。为什么不是状态盘：那张盘上每个数都来自手机，
 * 断了就全是旧的，看着比钟更像"一切正常"。
 * 计时不用 screen_link_state_gap_s()：那条一断开就直接返回 UINT32_MAX，
 * 于是掉线第一秒就"超时"，重连那几轮里卡会在钟和手机要的那张之间来回跳。
 * 这里按拍累计，把契约里两种"没声"算进同一个数：连着但超过 3s 没帧（顶栏已经变灰）、
 * 以及套接字断了正在退避重连。10s 是组件自己掐线重连那个数，屏在这一刻跟上它 */
#define STALE_TO_CLOCK_MS 10000

static uint32_t s_stale_ms;
static bool s_offline_clock;

/* 只在 LVGL 任务里调（ui_tick），所以这两个 static 不需要锁 */
static bool offline_clock_due(bool connected, bool ever_state)
{
    bool fresh = connected && screen_link_state_gap_s() <= 3;
    if (fresh) {
        s_stale_ms = 0;
    } else if (ever_state) {
        s_stale_ms += UI_TICK_MS;
    }
    /* 一次都没连上过不走这一档：那时钟面上只有 "--:-- 还没有一帧"，
       而状态卡那句"等手机接入"才是观众能照着做的事（#43） */
    bool want = ever_state && s_stale_ms >= STALE_TO_CLOCK_MS;
    if (want != s_offline_clock) {
        ESP_LOGW(TAG, "断链落回钟面%s（%ums 没听到 state）", want ? "进" : "出", (unsigned)s_stale_ms);
        s_offline_clock = want;
    }
    return s_offline_clock;
}

/* 跑在 LVGL 任务里，所以这里可以安全地碰控件 */
static void ui_tick(lv_timer_t *t)
{
    (void)t;

    view_t v;
    bool connected = screen_link_connected();

    xSemaphoreTake(s_lock, portMAX_DELAY);
    bool dirty = s_dirty;
    v = s_v;
    s_dirty = false;
    xSemaphoreGive(s_lock);

    /* 顶栏和横幅每 250ms 都要动：倒计时、"中断 mm:ss"、横幅的 ttl 都是连续的，脏标记跟不上。
       正文只在有新帧时重排 */
    render_badge();
    banner_tick();

    char mmss[16];
    fmt_mmss(mmss, sizeof(mmss), v.next_in);

    /* 手机那一层的决定，加一个屏自己的一档；除钟以外屏不挑卡 */
    card_t want = offline_clock_due(connected, s_state_seq != 0) ? CARD_CLOCK : v.card;

    if (s_shown_card != want) {
        /* 切卡一定收起明细：否则新卡一上来就带着上一张的展开状态，
           而那 6 行还是旧数据 —— 展会上"卫星卡写着时钟的数"就是从这里来的。
           走 detail_set_open 而不是自己抹 HIDDEN：展开明细时那张脸是被藏起来的，
           只收明细不放脸，下一轮再切回情绪卡就成了一张没有脸的表情感应卡 */
        detail_set_open(s_shown_card, false);
        lv_obj_add_flag(s_page[s_shown_card], LV_OBJ_FLAG_HIDDEN);
        lv_obj_clear_flag(s_page[want], LV_OBJ_FLAG_HIDDEN);
        s_shown_card = want;
        log_ui(&v);
    } else if (++s_ticks % (10000 / UI_TICK_MS) == 0) {
        log_ui(&v);      /* 10s 一次，展会上跑一晚也才 300 行 */
        /* 电池跟着这条 10s 一起打。量底座放电时要的是"电压随时间怎么走"，
           250ms 一条会把串口刷满，10s 一条正好能在日志里画出放电曲线 */
        if (axp2101_battery_present()) {
            ESP_LOGI(TAG, "电池 %d%% %dmV %s",
                     axp2101_battery_percent(), axp2101_battery_mv(),
                     axp2101_is_charging() ? "充电中" : "未充电");
        }
    }

    /* 钟面这张卡不能跟着脏标记走：手机 1Hz 来一帧，而秒是本地按 age 推出来的，
       只在来帧时重画会让秒看起来抖（有时停一秒有时跳两秒）。其余四张照旧等脏 */
    if (!dirty && connected && want != CARD_CLOCK) return;

    switch (want) {
    case CARD_STATUS:  render_status(&v); break;
    case CARD_SAT:     render_sat(&v, mmss); break;
    case CARD_DIALOG:  render_dialog(&v); break;
    case CARD_EMOTION: render_emotion(&v); break;
    case CARD_CLOCK:   render_clock(&v); break;
    default:           render_status(&v); break;
    }
}

static void rounder_event_cb(lv_event_t *e)
{
    lv_area_t *area = (lv_area_t *)lv_event_get_param(e);
    area->x1 = (area->x1 >> 1) << 1;
    area->y1 = (area->y1 >> 1) << 1;
    area->x2 = ((area->x2 >> 1) << 1) + 1;
    area->y2 = ((area->y2 >> 1) << 1) + 1;
}

/* 圆屏的初始化：不改厂商代码，用它的公开 API 自己走一遍 bsp_display_start() 同样的五步
   （adapter init → 面板 → 注册显示 → 触摸 → 亮度 → adapter start）。
   非改不可的原因是那一条 `max_transfer_sz = 整屏` —— SPI 的 DMA 不能直接吃 PSRAM，
   每段传输都要在内部 RAM 现malloc一块同样大的中转站，而这块 RAM 是全片最紧张的资源。
   厂商自己的 02_lvgl_demo_v9 不开 Wi-Fi，中转站从 94,208 的空白里划走 46,600 无所谓；
   这份固件要联网，实测压到 23,552，于是每一次 flush 都 ESP_ERR_NO_MEM、整片屏全黑。
   顺手一条：`bsp/touch.h` 没被 `bsp/esp-bsp.h` 带进来，得自己 include。
   还有两条必须逐字抄对 —— 画缓冲 50 行高、双缓冲、PSRAM，以及触摸的 mirror_x/mirror_y=1，
   少抄一条就是「屏上内容左右反的」或「点左上偏到右下」这种很难查的现象 */
static lv_display_t *display_start(void)
{
    bsp_display_cfg_t cfg = {
        .lv_adapter_cfg = ESP_LV_ADAPTER_DEFAULT_CONFIG(),
        .rotation = ESP_LV_ADAPTER_ROTATE_0,
        .tear_avoid_mode = ESP_LV_ADAPTER_TEAR_AVOID_MODE_NONE,
        .touch_flags = {.swap_xy = 0, .mirror_x = 1, .mirror_y = 1},
    };
    esp_lcd_panel_handle_t panel = NULL;
    esp_lcd_panel_io_handle_t io = NULL;
    esp_lcd_touch_handle_t tp = NULL;

    ESP_ERROR_CHECK(esp_lv_adapter_init(&cfg.lv_adapter_cfg));

    const bsp_display_config_t disp_config = { .max_transfer_sz = FLUSH_MAX_BYTES };
    ESP_ERROR_CHECK(bsp_display_new(&disp_config, &panel, &io));

    const esp_lv_adapter_display_config_t lv_disp_config = {
        .panel = panel,
        .panel_io = io,
        .profile = {
            .interface = ESP_LV_ADAPTER_PANEL_IF_OTHER,
            .rotation = cfg.rotation,
            .hor_res = BSP_LCD_H_RES,
            .ver_res = BSP_LCD_V_RES,
            .buffer_height = 50,
            .use_psram = true,
            .enable_ppa_accel = false,
            .require_double_buffer = true,
        },
        .tear_avoid_mode = cfg.tear_avoid_mode,
    };
    lv_display_t *disp = esp_lv_adapter_register_display(&lv_disp_config);
    if (disp == NULL) {
        return NULL;
    }
    /* 圆屏的坐标取整：起始边向下凑偶数、结束边向上凑奇数。少了这段，
       一次 flush 的宽度可能是奇数，而 QSPI 屏一次传 2 字节，右边会缺一列 */
    lv_display_add_event_cb(disp, rounder_event_cb, LV_EVENT_INVALIDATE_AREA, NULL);

    ESP_ERROR_CHECK(bsp_touch_new(&cfg, &tp));
    const esp_lv_adapter_touch_config_t touch_config = ESP_LV_ADAPTER_TOUCH_DEFAULT_CONFIG(disp, tp);
    if (esp_lv_adapter_register_touch(&touch_config) == NULL) {
        return NULL;
    }

    ESP_ERROR_CHECK(bsp_display_brightness_init());
    ESP_ERROR_CHECK(esp_lv_adapter_start());
    return disp;
}

/* hello 在建链那一刻现读电压，所以断开重连之后带上去的是新值；
   中途换电池要等下一次重连才报得出去 —— 契约里 battery_mv 只在 hello，不在 state */
static int battery_mv_for_hello(void)
{
    return axp2101_battery_mv();
}

void app_main(void)
{
    esp_err_t nvs = nvs_flash_init();
    if (nvs == ESP_ERR_NVS_NO_FREE_PAGES || nvs == ESP_ERR_NVS_NEW_VERSION_FOUND) {
        ESP_ERROR_CHECK(nvs_flash_erase());
        ESP_ERROR_CHECK(nvs_flash_init());
    }

    s_lock = xSemaphoreCreateMutex();
    ESP_ERROR_CHECK(s_lock == NULL ? ESP_FAIL : ESP_OK);
    view_reset(&s_v);

    ESP_LOGI(TAG, "接入点 %s  screen_id=%s", CONFIG_SCREEN_LINK_URL, CONFIG_SCREEN_LINK_ID);

    /* 先点屏：配网会阻塞到拿到地址，中间这段时间屏上有东西人才知道固件活着。
       display_start() 里已经把 LVGL 任务和 100% 亮度起好了，所以建控件树必须拿锁 ——
       超时必须给非 0：任务可能正画到一半，timeout 0 拿不到就往下走，等于两线程同时改一棵树 */
    lv_display_t *disp = display_start();
    ESP_ERROR_CHECK(disp == NULL ? ESP_FAIL : ESP_OK);
    ESP_ERROR_CHECK(bsp_display_lock(1000));
    fonts_load();   /* lv_tiny_ttf_create_data 会动 LVGL 的分配器和缓存，所以必须在锁里 */
    ui_create();
    lv_timer_create(ui_tick, UI_TICK_MS, NULL);
    /* 脸的活体单独一条：250ms 那条是给数据用的，眨眼要 120ms 才不像抽搐。
       两条都在 LVGL 任务里跑，所以碰同一棵树不用互相等 */
    lv_timer_create(face_anim_tick, FACE_ANIM_MS, NULL);
    bsp_display_unlock();
    log_ram("刚点屏");    // 这一行和后面那条「切卡」的差值就是 Wi-Fi + websocket 吃掉的内部 RAM

    /* 电源芯片挂在 BSP 那条 I2C 上（GPIO14/15），所以必须排在点屏之后 —— 总线是
       display_start() 里的 bsp_touch_new 才建起来的。这一步失败只关掉电量读数，
       不许带崩屏：没装电池的板子现在照样要能亮 */
    if (axp2101_start() != ESP_OK) {
        ESP_LOGW(TAG, "没有电源遥测：手机那一侧会一直显示「外接供电」");
    }

    /* 喇叭：只建队列和任务，codec 的实际初始化在任务里做，所以这里不等 I2C 往返。
       起不来只少一路提示音，屏照常 —— 和电量那一条同一个道理 */
    if (screen_audio_start() != ESP_OK) {
        ESP_LOGW(TAG, "提示音没起来（内存不够）");
    }

    wifi_start();

    /* 抓屏的 HTTP 只在 CONFIG_SCREEN_SHOT_PORT>0 时真的起服务；放在 wifi_start 之后
       是因为它要等 IP —— wifi_start 本身阻塞到拿到地址，所以这里不用自己轮询。
       端口 0 时这是个空函数，量产镜像不带这条路。 */
    screen_shot_start();
#if CONFIG_SCREEN_SHOT_PORT > 0
    /* 这行不是装饰：httpd 那个任务要 8KB 栈，而这块屏最怕的就是内部连续块不够
       （一次 SPI 中转站要 8,192，实测连上 Wi-Fi 后只剩 23,552）。
       端口一开就把这条打在串口，抓屏把屏画黑之前能先从这儿看出苗头。 */
    log_ram("抓屏服务起好后");
#endif

    const screen_link_cfg_t cfg = {
        .url = CONFIG_SCREEN_LINK_URL,
        .screen_id = CONFIG_SCREEN_LINK_ID,
        .fw = CONFIG_SCREEN_LINK_FW,
        .dock_type = CONFIG_SCREEN_LINK_DOCK_TYPE,
        .read_battery_mv = battery_mv_for_hello,
    };
    const screen_link_callbacks_t cb = {
        .on_state = on_state,
        .on_dialog = on_dialog,
        .on_event = on_event,
        .on_command = NULL,
        .on_ack = NULL,
        .on_connected = on_connected,
        .on_disconnected = on_disconnected,
        .on_contract_error = on_contract_error,
    };
    ESP_ERROR_CHECK(screen_link_start(&cfg, &cb));
}
