/* 把屏上真实画出来的像素回读成一张图。
 *
 * 为什么要这条：显示通路是只写的 —— flush 进 QSPI 之后就再也拿不回来了，
 * 串口只能证明"没报错"，证明不了"56px 的数字压没压住圆屏中线"。
 * 有了这条通道，电脑能直接看见圆屏，排版这种事不用只靠现场一双眼。
 *
 * 量产别开：CONFIG_SCREEN_SHOT_PORT 默认 0，为 0 时连 httpd 任务都不建。
 * 打开之后同一网段任何设备 GET 一下就能拿到整屏像素，没有鉴权 —— 它只该出现在调试机上。 */

#include <stdio.h>
#include <string.h>
#include <stdlib.h>

#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "esp_log.h"
#include "screen_shot.h"

static const char *TAG = "screen_shot";

#if CONFIG_SCREEN_SHOT_PORT > 0

#include "esp_http_server.h"
#include "bsp/esp-bsp.h"
#include "lvgl.h"

#define W  BSP_LCD_H_RES
#define H  BSP_LCD_V_RES

/* 一次发 8 行：一行 466*3=1398 字节，凑 4 字节对齐是 1400。
   一行一个 chunk 会把 466 次小发送摊在 TCP 上，看着像卡的；8 行一次刚好 11KB 一块。 */
#define ROWS_PER_CHUNK 8
#define BMP_ROW_BYTES  (((W * 3 + 3) / 4) * 4)
#define BMP_PIXEL_BYTES (BMP_ROW_BYTES * H)
#define BMP_TOTAL (54 + BMP_PIXEL_BYTES)

static void put16(uint8_t *p, uint16_t v)
{
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)(v >> 8);
}

static void put32(uint8_t *p, uint32_t v)
{
    p[0] = (uint8_t)(v & 0xFF);
    p[1] = (uint8_t)((v >> 8) & 0xFF);
    p[2] = (uint8_t)((v >> 16) & 0xFF);
    p[3] = (uint8_t)((v >> 24) & 0xFF);
}

/* BMP 的位头只有 5 字节的空间放 masks，但 24 位 BI_RGB 不需要 masks —— 直接按最老的
   BITMAPINFOHEADER 写，任何解码器都吃。行序是自下而上，所以下面 y 是从 H-1 往下走。 */
static void bmp_header(uint8_t *h)
{
    memset(h, 0, 54);
    h[0] = 'B';
    h[1] = 'M';
    put32(h + 2, BMP_TOTAL);
    put32(h + 10, 54);            /* 像素数据从第 54 字节开始 */
    put32(h + 14, 40);            /* BITMAPINFOHEADER */
    put32(h + 18, W);
    put32(h + 22, H);
    put16(h + 26, 1);             /* planes */
    put16(h + 28, 24);            /* bits per pixel */
    put32(h + 34, BMP_PIXEL_BYTES);
    put32(h + 38, 2835);          /* 72 DPI */
    put32(h + 42, 2835);
}

static esp_err_t shot_get(httpd_req_t *req)
{
    lv_display_t *disp = lv_display_get_default();
    if (disp == NULL) {
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "no display");
        return ESP_FAIL;
    }

    /* 渲染必须在 LVGL 的锁里：那个任务每 250ms 自己画一次，两个线程同时动一棵树
       会画出半新半旧的帧，甚至直接踩坏它的内部链表。 */
    if (bsp_display_lock(3000) != ESP_OK) {
        ESP_LOGW(TAG, "拿不到显示锁，放弃这次抓屏");
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "display busy");
        return ESP_FAIL;
    }
    lv_draw_buf_t *buf = lv_snapshot_take(lv_screen_active(), LV_COLOR_FORMAT_RGB565);
    bsp_display_unlock();

    if (buf == NULL) {
        ESP_LOGE(TAG, "抓屏失败（多半是内存）");
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "snapshot alloc failed");
        return ESP_FAIL;
    }

    /* 从这里开始不再持锁：buf 是我们自己一块独立的内存，边发边让 LVGL 正常画没关系。
       466x466 走 Wi-Fi 要几百毫秒，攥着锁发等于把屏冻住这么久。 */
    uint8_t *chunk = malloc(BMP_ROW_BYTES * ROWS_PER_CHUNK);
    uint8_t hdr[54];
    esp_err_t err = ESP_FAIL;
    const int row_stride = (int)buf->header.stride;
    const int shot_h = (int)buf->header.h;
    int y = shot_h - 1;      /* BMP 从最后一行开始往上写 */

    /* 快照尺寸跟着控件树走（lv_snapshot_take 里量的是 lv_screen_active()），
       而 BMP 头里的 W/H 是编译期的面板分辨率。两者对不上就发不出去了，
       所以宁可在这里明确报错，也不要发一张每行都错位的图。 */
    if ((int)buf->header.w != W || shot_h != H) {
        ESP_LOGE(TAG, "快照 %ux%u 和面板 %dx%d 不一致",
                 (unsigned)buf->header.w, (unsigned)buf->header.h, W, H);
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "size mismatch");
        goto out;
    }
    if (chunk == NULL) {
        ESP_LOGE(TAG, "中转行内存不够");
        httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, "no memory");
        goto out;
    }
    bmp_header(hdr);
    httpd_resp_set_type(req, "image/bmp");
    if (httpd_resp_send_chunk(req, (const char *)hdr, sizeof(hdr)) != ESP_OK) {
        goto out;
    }

    while (y >= 0) {
        int n = ROWS_PER_CHUNK;
        if (y + 1 < n) {
            n = y + 1;
        }
        uint32_t out_len = 0;
        for (int r = 0; r < n; r++, y--) {
            const uint16_t *src = (const uint16_t *)(buf->data + (size_t)y * row_stride);
            uint8_t *dst = chunk + (size_t)r * BMP_ROW_BYTES;
            for (int x = 0; x < W; x++) {
                uint16_t c = src[x];
                /* 5/6 位扩到 8 位用「高位再补回低位」，不用 v<<3 那种直接补零：
                   纯黑到纯白之间不会出现一条明显的台阶，看图的时候才不会误判灰度 */
                uint8_t r8 = (uint8_t)(((c >> 11) & 0x1F) * 255 / 31);
                uint8_t g8 = (uint8_t)(((c >> 5) & 0x3F) * 255 / 63);
                uint8_t b8 = (uint8_t)((c & 0x1F) * 255 / 31);
                dst[x * 3 + 2] = r8;
                dst[x * 3 + 1] = g8;
                dst[x * 3 + 0] = b8;
            }
            /* 行尾凑到 4 的倍数：466*3=1398，差 2 字节。BMP 规定这几位是 padding，清零 */
            for (int p = W * 3; p < BMP_ROW_BYTES; p++) {
                dst[p] = 0;
            }
            out_len += BMP_ROW_BYTES;
        }
        if (httpd_resp_send_chunk(req, (const char *)chunk, out_len) != ESP_OK) {
            ESP_LOGW(TAG, "对端提前断开（curl Ctrl-C 很常见）");
            goto out;
        }
    }
    err = httpd_resp_send_chunk(req, NULL, 0);   /* 0 长度块 = chunked 结束 */

out:
    free(chunk);
    if (bsp_display_lock(3000) == ESP_OK) {
        lv_draw_buf_destroy(buf);
        bsp_display_unlock();
    } else {
        /* 拿不到锁就宁可不放：LVGL 的释放走它自己的分配器，
           在别的线程正画的时候释放同一批内存，崩的位置会离这里很远，查不动。 */
        ESP_LOGE(TAG, "释放快照时拿不到锁，这块内存本次不回收");
    }
    return err;
}

void screen_shot_start(void)
{
    static httpd_handle_t s_srv;
    if (s_srv != NULL) {
        return;
    }
    httpd_config_t cfg = HTTPD_DEFAULT_CONFIG();
    cfg.server_port = CONFIG_SCREEN_SHOT_PORT;
    /* 默认 4096 是给纯业务 handler 的；这里要在 httpd 任务里跑一遍 LVGL 软渲染，栈留一倍 */
    cfg.stack_size = 8192;
    cfg.max_uri_handlers = 1;

    const httpd_uri_t uri = {
        .uri = "/shot.bmp",
        .method = HTTP_GET,
        .handler = shot_get,
        .user_ctx = NULL,
    };
    if (httpd_start(&s_srv, &cfg) != ESP_OK) {
        ESP_LOGE(TAG, "抓屏服务起不来，端口 %d", CONFIG_SCREEN_SHOT_PORT);
        return;
    }
    httpd_register_uri_handler(s_srv, &uri);
    ESP_LOGW(TAG, "抓屏已开：http://<屏的IP>:%d/shot.bmp —— 这条路没有鉴权，调试完关掉",
             CONFIG_SCREEN_SHOT_PORT);
}

#else  /* CONFIG_SCREEN_SHOT_PORT == 0 */

void screen_shot_start(void) {}

#endif
