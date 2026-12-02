# BSP 和 LVGL 不在这里写 —— 它们由 idf_component.yml 声明，组件管理器会自动当成 main 的依赖。
#
# 但 IDF 自带的组件必须点齐：一旦写了 REQUIRES/PRIV_REQUIRES，就**不再**自动拿到那一整包
# 公共依赖，漏一个就在编译期以"fatal error: xxx.h: No such file or directory"露头
# （第一次构建栽在 esp_netif.h 上，串口都到不了，纯属这行没写全）。
idf_component_register(
    SRCS "app_main.c" "screen_shot.c" "axp2101.c" "screen_audio.c"
    INCLUDE_DIRS "."
    PRIV_REQUIRES screen_link esp_wifi esp_netif esp_event nvs_flash spiffs esp_http_server esp_driver_i2c
)
