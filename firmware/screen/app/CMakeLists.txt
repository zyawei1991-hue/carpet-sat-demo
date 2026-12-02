cmake_minimum_required(VERSION 3.16)

# 这一份是**真正跑在板子上的工程**（components/ 里那个 screen_link 是它的依赖，
# examples/ 那份是给人抄的文档、不参与编译）。
#
# 组件目录指到上一级的 components，不做副本 —— 副本一落地，验的就不是正主了。
list(APPEND EXTRA_COMPONENT_DIRS "${CMAKE_CURRENT_LIST_DIR}/../components")

include($ENV{IDF_PATH}/tools/cmake/project.cmake)

# 厂商那两层（BSP + LVGL）过不了 -Werror=all，微雪自己的例程也是这么关掉的；
# 我们这两个目录里的文件照旧严格，别跟着一起松。
add_compile_options(-Wno-format -Wno-error=attributes)

project(carpet_screen)

# storage 分区（partitions.csv 里那 7M spiffs）灌这份镜像：里面只有一文件中文字库。
# FLASH_IN_PROJECT 让 `idf.py flash` 连它一起烧；`app-flash` 不动它 —— 改字库要重跑 make-font.py
# 再整片烧，改代码只 app-flash 就够。
spiffs_create_partition_image(storage "${CMAKE_CURRENT_LIST_DIR}/spiffs_image" FLASH_IN_PROJECT)
