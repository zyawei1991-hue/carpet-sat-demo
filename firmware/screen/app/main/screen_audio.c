#include "screen_audio.h"

#include <math.h>

#include "bsp/esp32_s3_touch_amoled_1_75.h"
#include "esp_codec_dev.h"
#include "esp_log.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "freertos/task.h"

static const char *TAG = "audio";

/*
 * 22050/16bit/单声道不是挑的，是被 BSP 钉死的：
 * bsp_audio_codec_speaker_init() 内部走 bsp_audio_init(NULL)，而那份默认值就是
 * BSP_I2S_DUPLEX_MONO_CFG(22050)。I2S 外设的时钟建好之后没法改，
 * codec 这边要是报了别的采样率，两边对不上，现象是"音是有的但音调全跑偏"。
 */
#define AUDIO_RATE 22050
#define AUDIO_CHUNK_SAMPLES (AUDIO_RATE / 50)   /* 20ms 一块，一次只占 882 字节 */
#define AUDIO_MS_MAX 1500
#define AUDIO_VOL 60                            /* esp_codec_dev 的量程是 0-100，0 是静音 */
#define AUDIO_AMPLE 12000                       /* 不到满量程：满幅推这块板的小喇叭会劈 */

#define FADE_SAMPLES 221                        /* 10ms 淡入淡出，不淡会有"咔" */
#define LUT_N 128
#define PHASE_FULL 65536u                       /* 一圈记成 0..65535，Q16 */

static QueueHandle_t s_q;
static esp_codec_dev_handle_t s_dev;

static int16_t s_lut[LUT_N];

typedef struct {
    int16_t freq;
    int16_t ms;
} tone_req_t;

static void build_lut(void)
{
    for (int i = 0; i < LUT_N; i++) {
        s_lut[i] = (int16_t)(sinf(2.0f * (float)M_PI * i / LUT_N) * AUDIO_AMPLE);
    }
}

/** 把一段正弦写进 I2S。整块音都在这一个函数里算完再交出去，不留状态 */
static void play_one(const tone_req_t *req)
{
    static int16_t buf[AUDIO_CHUNK_SAMPLES];
    const int total = (int)((int64_t)AUDIO_RATE * req->ms / 1000);
    const uint32_t phase_step = (uint32_t)((uint64_t)req->freq * PHASE_FULL / AUDIO_RATE);
    uint32_t phase = 0;

    for (int done = 0; done < total; done += AUDIO_CHUNK_SAMPLES) {
        int n = total - done < AUDIO_CHUNK_SAMPLES ? total - done : AUDIO_CHUNK_SAMPLES;
        for (int i = 0; i < n; i++) {
            int g = 256;   /* Q8 包络，1.0 */
            int into = done + i;
            if (into < FADE_SAMPLES) {
                g = into * 256 / FADE_SAMPLES;
            } else if (total - into < FADE_SAMPLES) {
                g = (total - into) * 256 / FADE_SAMPLES;
            }
            /* 查表下标 = 相位对一圈取余再摊到 128 格；phase 自己越过 65536 不要紧，
               512 整除得干净，掩码那一步就把圈数丢掉了 */
            buf[i] = (int16_t)((s_lut[(phase >> 9) & (LUT_N - 1)] * g) >> 8);
            phase += phase_step;
        }
        if (esp_codec_dev_write(s_dev, buf, n * (int)sizeof(buf[0])) != ESP_CODEC_DEV_OK) {
            ESP_LOGW(TAG, "写 I2S 失败，这一声断在这里");
            return;
        }
    }
}

static void audio_task(void *arg)
{
    (void)arg;
    build_lut();

    s_dev = bsp_audio_codec_speaker_init();
    if (s_dev == NULL) {
        ESP_LOGW(TAG, "喇叭没起来：底座那路提示音不会有，屏照常");
        vTaskDelete(NULL);
        return;
    }
    /* mclk_multiple 留 0 = 采样率×256，和 BSP 建 I2S 时用的那一份一致。
       不能写成 const：esp_codec_dev_open 收的是可变指针，它要往里读 mclk 那一项 */
    esp_codec_dev_sample_info_t fs = {
        .bits_per_sample = 16,
        .channel = 1,
        .sample_rate = AUDIO_RATE,
    };
    if (esp_codec_dev_open(s_dev, &fs) != ESP_CODEC_DEV_OK) {
        ESP_LOGW(TAG, "codec 打不开，提示音关闭");
        s_dev = NULL;
        vTaskDelete(NULL);
        return;
    }
    esp_codec_dev_set_out_vol(s_dev, AUDIO_VOL);
    ESP_LOGI(TAG, "喇叭就绪：%dHz 单声道 16bit，音量 %d", AUDIO_RATE, AUDIO_VOL);

    tone_req_t req;
    for (;;) {
        if (xQueueReceive(s_q, &req, portMAX_DELAY) == pdTRUE) {
            play_one(&req);
        }
    }
}

esp_err_t screen_audio_start(void)
{
    s_q = xQueueCreate(6, sizeof(tone_req_t));
    if (s_q == NULL) {
        return ESP_ERR_NO_MEM;
    }
    /* 优先级压在 UI 任务之下：DMA 自己有缓冲，音断一下比画面卡住轻得多 */
    if (xTaskCreate(audio_task, "audio", 4096, NULL, 4, NULL) != pdPASS) {
        vQueueDelete(s_q);
        s_q = NULL;
        return ESP_FAIL;
    }
    return ESP_OK;
}

void screen_audio_tone(int freq_hz, int ms)
{
    if (s_q == NULL || freq_hz <= 0 || ms <= 0) {
        return;
    }
    tone_req_t req = {
        .freq = (int16_t)freq_hz,
        .ms = (int16_t)(ms > AUDIO_MS_MAX ? AUDIO_MS_MAX : ms),
    };
    if (xQueueSend(s_q, &req, 0) != pdTRUE) {
        ESP_LOGW(TAG, "提示音队列满了，%dHz 这一声丢掉", freq_hz);
    }
}
