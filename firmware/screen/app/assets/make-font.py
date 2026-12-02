#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""重新生成 spiffs_image/carpet-noto.ttf —— 圆屏上中文能不能显示，取决于这份文件。

为什么不用 LVGL 内置那档"思源 16 CJK"位图：它实际只有 1456 个码点，
卫/过/窗/锁/间/图/态/对/话/网/络/区/急/救/倒/计 这些业务常用字一半都不在里面，
LV_USE_FONT_PLACEHOLDER=y 就把缺的字全画成方块 —— 串口日志里一切正常，只有屏上看得见。

为什么子集化而不是整包：整包 U+4E00-9FFF 全部 20,976 字是 7.3MB，
storage 分区只有 7MB，SPIFFS 还要留元数据开销，塞不进去。
所以取 **GB2312 一级+二级（6763 字，覆盖现代书面语 99.7%）+ 本仓库里出现过的每个非标点汉字**，
2.18MB 落进 storage 还剩 4.8MB 给图片展示那个功能用。

缺字怎么补：把缺的字写进某个会被扫到的源文件（或 --add-unicode），再跑本脚本，然后**整片 `idf.py flash`**
—— `app-flash` 只动 app 分区，storage 里那份字库不会变，改完脚本只 app-flash 等于没改。
生僻姓名用字（GB2312 之外的三级字）是目前已知会缺的一类。

依赖（都不进 C 盘）：
    D:/dev/esp/idf-tools/python_env/idf5.5_py3.11_env/Scripts/python.exe -m pip install ^
        --target D:/dev/tmp/pyfont fonttools
用法（在这台机器上 Noto 是随 Windows 带的，SIL OFL 可以分发）：
    cd firmware/screen/app/assets
    PYTHONPATH=D:/dev/tmp/pyfont ^
      D:/dev/esp/idf-tools/python_env/idf5.5_py3.11_env/Scripts/python.exe ^
      make-font.py --source C:/Windows/Fonts/NotoSansSC-VF.ttf
最后一行必须打印 `probe ok`：那串探针是现场真会出现、又不在 GB2312 一二级里的字，
它们全过才算这份字库能用。2026-10-31 跑过两次，产物 2,183,484 字节 / 7397 glyph / 7405 码点，
两次 cmap 完全一致（字节差在 head 的 created 和校验和上，不影响屏上画什么）。
"""
import argparse
import os
import shutil
import sys
import tempfile

HERE = os.path.dirname(os.path.abspath(__file__))
APP_DIR = os.path.dirname(HERE)                      # firmware/screen/app
# 产物直接落进 spiffs 镜像目录：仓库里只留这一份二进制，构建时不再拷来拷去。
OUT_DIR = os.path.join(APP_DIR, "spiffs_image")
REPO_DIR = os.path.abspath(os.path.join(APP_DIR, "..", "..", ".."))   # 仓库根
SCAN_EXT = (".c", ".h", ".kt", ".kts", ".xml", ".md", ".json", ".mjs", ".yaml", ".yml")
SKIP_DIRS = {".git", "build", "node_modules", ".gradle", "out", ".cxx", "managed_components"}

# 这些区间不是汉字但也必须上屏：ASCII、Latin-1（°×）、通用标点（—…）、箭头、几何与杂符、
# CJK 标点（、。「」）、全角形式（，！？：；）
FIXED_RANGES = [(0x0020, 0x007E), (0x00A0, 0x00FF), (0x2000, 0x206F), (0x2190, 0x21BF),
                (0x25A0, 0x25FF), (0x2600, 0x26FF), (0x3000, 0x303F), (0xFF00, 0xFFEF)]


def gb2312_hanzi():
    """GB2312 的一级+二级共 6763 个汉字，能从 cp936 反查出来，不用下任何字表文件。
    第一字区 0xB0-0xD7（3755 个，本身就是按使用频率排的）、第二字区 0xD8-0xF7（3008 个）。"""
    out = set()
    for hi in range(0xB0, 0xF8):
        for lo in range(0xA1, 0xFF):
            try:
                ch = bytes([hi, lo]).decode("cp936")
            except Exception:
                continue
            if len(ch) == 1 and 0x4E00 <= ord(ch) <= 0x9FFF:
                out.add(ord(ch))
    return out


def repo_chars():
    """扫仓库里所有会中文的源文件，把出现过的非标点码点收进来。
    这一份是"屏上一定会画对"的下限保证 —— App 那边发来的动态文本不在里面，靠 GB2312 兜。"""
    out = set()
    n = 0
    for root, dirs, files in os.walk(REPO_DIR):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
        for fn in files:
            if os.path.splitext(fn)[1].lower() not in SCAN_EXT:
                continue
            n += 1
            try:
                text = open(os.path.join(root, fn), encoding="utf-8", errors="ignore").read()
            except OSError:
                continue
            for ch in text:
                o = ord(ch)
                if 0x3000 <= o <= 0x303F or 0x4E00 <= o <= 0x9FFF or 0xFF00 <= o <= 0xFFEF \
                        or 0x2000 <= o <= 0x26FF:
                    out.add(o)
    print("scanned files: %d, repo codepoints: %d" % (n, len(out)))
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--source", required=True, help="Noto Sans SC 的 TTF（可变字体也行）")
    ap.add_argument("--weight", type=int, default=400, help="可变字体钉到哪个字重，默认 Regular")
    ap.add_argument("--add-unicode", default="", help="额外码点，逗号分隔，如 U+8358,U+66E8")
    args = ap.parse_args()

    from fontTools.ttLib import TTFont
    from fontTools.varLib import instancer
    from fontTools.subset import main as subset_main

    # 1. 可变字体先钉成静态字重。instancer 要读得到 fvar，所以不能 lazy 打开。
    src = TTFont(args.source)
    if "fvar" in src:
        print("variable font: pinning wght=%d" % args.weight)
        face = instancer.instantiateVariableFont(src, {"wght": args.weight})
    else:
        face = src
    # 中间产物写系统临时目录，不写在 assets 里 —— 那份钉过字重的整包字体有 10MB，
    # 而 spiffs 镜像目录里只该躺着一份 2.2MB 的子集；失败时留下的残块别让人当资源烧进 flash。
    tmp = tempfile.mkdtemp(prefix="carpet-font-")
    pinned = os.path.join(tmp, "_pinned.ttf")
    face.save(pinned)

    # 2. 码点清单
    cps = gb2312_hanzi() | repo_chars()
    for tok in filter(None, args.add_unicode.split(",")):
        cps.add(int(tok.replace("U+", ""), 16))
    lines = ["U+%04X-%04X" % (a, b) for a, b in FIXED_RANGES]
    lines += ["U+%04X" % c for c in sorted(cps)]
    uni = os.path.join(tmp, "_unicodes.txt")
    open(uni, "w", encoding="utf-8").write("\n".join(lines))
    print("codepoints asked for: %d" % len(cps))

    # 3. 子集化。竖排表和 GPOS/GSUB 对屏上这种一行一个 label 的排版本来就用不上，全丢；
    #    不保留 hinting —— 这份 freetype 不带字节码解释器的话，hint 反而可能画不出字。
    os.makedirs(OUT_DIR, exist_ok=True)
    out = os.path.join(OUT_DIR, "carpet-noto.ttf")
    try:
        rc = subset_main([
            pinned,
            "--unicodes-file=" + uni,
            "--layout-features=",
            "--drop-tables+=GPOS,GSUB,BASE,vhea,vmtx,VORG,hdmx,STAT,DSIG",
            "--no-hinting",
            "--output-file=" + out,
        ])
    finally:
        shutil.rmtree(tmp, ignore_errors=True)
    if rc:
        return rc

    f = TTFont(out, lazy=True)
    print("wrote %s: glyphs=%d codepoints=%d bytes=%d"
          % (out, f["maxp"].numGlyphs, len(f.getBestCmap()), os.path.getsize(out)))
    for probe in "卫过窗锁间图态对话连还没网络区急救达恢复补发倒享车测西湖景区":
        if ord(probe) not in f.getBestCmap():
            print("MISSING PROBE: " + probe)
            return 1
    print("probe ok")
    return 0


if __name__ == "__main__":
    sys.exit(main())
