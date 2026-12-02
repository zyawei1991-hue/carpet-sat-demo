/* 抓屏通道的对外接口 —— 只有一个开启动作，端口由 Kconfig 决定，0 就是彻底不起。 */
#pragma once

/* 由 app_main 在拿到 IP 之后调用一次。
   CONFIG_SCREEN_SHOT_PORT 为 0 时这个函数什么都不做（连 httpd 任务都不建），
   所以量产镜像里不带这条只读像素的路。 */
void screen_shot_start(void);
