#!/usr/bin/env python3
"""App 侧小墨 v4 生成器：复用屏侧 bake 同源管线，派生 sleepy/thinking，
铃铛按屏侧 draw_bell 几何作为运行时常量输出（不进索引）。产出预览图 + Kotlin 数据。"""

from collections import Counter
from pathlib import Path
from PIL import Image, ImageDraw

REPO = Path(__file__).resolve().parents[3]          # .dkwt 仓库根
SCREEN = REPO / "firmware" / "screen"
SOURCE = SCREEN / "muse" / "avatar" / "source"
OUT_KT = REPO / "apps" / "android" / "src" / "main" / "kotlin" / "com" / "carpet" / "satdemo" / "app" / "ui" / "XiaomoAvatarData.kt"
PREVIEW = REPO / "apps" / "android" / "build" / "xiaomo-app-preview.png"

# 与 bake_xiaomo.py 完全一致的 20 色板（顺序 = XIAOMO_PALETTE 枚举）
PALETTE = [
    ("C_BG", 0x000000), ("C_OUT", 0x3A2B22), ("C_OUT2", 0x8C8268),
    ("C_BD", 0xB3A98F), ("C_BM", 0xD3C9AE), ("C_BL", 0xEAE2CA), ("C_BH", 0xFBF5E6),
    ("C_SKIND", 0x10151E), ("C_SKIN", 0x1B2330), ("C_SKINL", 0x262F40),
    ("C_IRIS", 0xEFE6D0), ("C_SHINE", 0xFFFFFF), ("C_BROW", 0xC9C0AB),
    ("C_BLUSH", 0xF4AAA0), ("C_BLUSHD", 0xEA8F8E), ("C_MOUTH", 0xD8C9AC),
    ("C_TONGUE", 0xE86A7A), ("C_BELL", 0xFFC94A), ("C_BELLD", 0xC98A2A), ("C_EDGE", 0x8A93A6),
]
IDX = {name: i for i, (name, _) in enumerate(PALETTE)}
HEX = {name: v for name, v in PALETTE}


def rgb(v):
    return ((v >> 16) & 255, (v >> 8) & 255, v & 255)


def nearest(color):
    return min(range(len(PALETTE)), key=lambda i: sum((a - b) ** 2 for a, b in zip(color, rgb(PALETTE[i][1]))))


def indexed(im):
    return [nearest(im.getpixel((x, y))) for y in range(64) for x in range(64)]


def load(name):
    return Image.open(SOURCE / f"xiaomo_{name}.png").convert("RGB").resize((64, 64), Image.Resampling.LANCZOS)


def remove_bell(im):
    im = im.copy()
    for y in range(37, 50):
        left, right = im.getpixel((28, y)), im.getpixel((36, y))
        for x in range(29, 36):
            t = (x - 28) / 8
            im.putpixel((x, y), tuple(round(a + (b - a) * t) for a, b in zip(left, right)))
    return im


# 五官坐标（从 idle 网格实测）
EYE_L = (22, 24, 25, 26)   # x0,x1,y0,y1
EYE_R = (39, 41, 25, 26)
MOUTH = (30, 33, 37, 39)


def make_happy(idle, speaking):
    im = idle.copy()
    im.paste(speaking.crop((20, 20, 44, 35)), (20, 20))
    return im


def make_error(idle):
    im = idle.copy()
    d = ImageDraw.Draw(im)
    brow, mouth, blush = rgb(HEX["C_BROW"]), rgb(HEX["C_MOUTH"]), rgb(HEX["C_BLUSHD"])
    for y in range(28, 34):
        for x in range(29, 36):
            im.putpixel((x, y), idle.getpixel((x, 26)))
    d.line((23, 21, 26, 20), fill=brow); d.line((38, 20, 41, 21), fill=brow)
    for x, y in [(30, 31), (31, 32), (32, 31), (33, 32), (34, 31)]:
        d.point((x, y), fill=mouth)
    for x, y in [(22, 28), (23, 27), (41, 27), (42, 28)]:
        d.point((x, y), fill=blush)
    return im


def _close_eyes(im, box):
    x0, x1, y0, y1 = box
    lid = rgb(HEX["C_IRIS"])
    for x in range(x0, x1 + 1):
        im.putpixel((x, y1), lid)          # 眼闭成一条下沿水平线
    for y in range(y0, y1):
        for x in range(x0, x1 + 1):
            im.putpixel((x, y), rgb(HEX["C_SKIN"]))


def make_sleepy(idle):
    im = idle.copy()
    _close_eyes(im, EYE_L); _close_eyes(im, EYE_R)
    return im


def make_thinking(idle):
    im = idle.copy()
    d = ImageDraw.Draw(im)
    brow, mouth = rgb(HEX["C_BROW"]), rgb(HEX["C_MOUTH"])
    # 单侧挑眉 + 抿嘴偏左
    d.line((38, 20, 42, 19), fill=brow)
    x0, x1, y0, y1 = MOUTH
    for y in range(y0, y1 + 1):
        for x in range(x0, x1 + 1):
            im.putpixel((x, y), idle.getpixel((x, y0 - 3)))
    for x, y in [(x0 - 1, y0 + 1), (x0, y0 + 1), (x0 + 1, y0 + 1)]:
        d.point((x, y), fill=mouth)
    return im


# 每档状态的 accent（屏侧 SCHEMES acc，从真屏实拍铃铛采样族）
ACCENT = {
    "IDLE": 0x7C72D0, "HAPPY": 0x7C72D0, "SLEEPY": 0x7C72D0,
    "LISTENING": 0x39A1FF, "THINKING": 0x39A1FF, "SPEAKING": 0x6AF2BD, "ERROR": 0xEE697B,
}

# 情绪→姿态照屏侧 README 映射表（happy/excited→HAPPY、worried/thinking→THINKING、
# sad→IDLE+低level、sleepy→OFF）：App 不许自造额外脸凑七格。
STATES = {
    "IDLE": None, "LISTENING": None, "SPEAKING": None,
    "HAPPY": None, "ERROR": None, "SLEEPY": None, "THINKING": None,
}


def main():
    idle = remove_bell(load("idle"))
    listening = remove_bell(load("listening"))
    speaking = remove_bell(load("speaking"))
    grids = {
        "IDLE": indexed(idle),
        "LISTENING": indexed(listening),
        "SPEAKING": indexed(speaking),
        "HAPPY": indexed(make_happy(idle, speaking)),
        "ERROR": indexed(make_error(idle)),
        "SLEEPY": indexed(make_sleepy(idle)),
        "THINKING": indexed(make_thinking(idle)),
    }
    for name, g in grids.items():
        c = Counter(g)
        assert c[0] > 0, name  # 有透明背景，顶/底边才空

    # 预览：身体 + 静态铃铛（金身 + accent 舌 + 白高光），scale 4
    S, pad = 4, 10
    cols = 4
    rows = (len(grids) + cols - 1) // cols
    cell = 64 * S
    w = cols * cell + (cols + 1) * pad
    h = rows * cell + (rows + 1) * pad
    sheet = Image.new("RGB", (w, h), 0x0A0A12)
    for i, (name, g) in enumerate(grids.items()):
        body = Image.new("RGB", (64, 64))
        for y in range(64):
            for x in range(64):
                idx = g[y * 64 + x]
                body.putpixel((x, y), (0, 0, 0) if idx == 0 else rgb(PALETTE[idx][1]))
        stamp_bell_pil(body, ACCENT[name])
        r, cc = divmod(i, cols)
        ox, oy = pad + cc * (cell + pad), pad + r * (cell + pad)
        sheet.paste(body.resize((cell, cell), Image.Resampling.NEAREST), (ox, oy))
    PREVIEW.parent.mkdir(parents=True, exist_ok=True)
    sheet.save(PREVIEW)
    print("preview:", PREVIEW)

    write_kotlin(grids)
    print("kotlin:", OUT_KT)


def stamp_bell_pil(im, accent):
    """按屏侧 draw_bell 几何：cx=32, chin≈38, by=chin+6=44, stamp 5×4 at (30,42)."""
    BELL = [".###.", "##o##", "#####", ".ooo."]
    gold, acc, cord = rgb(HEX["C_BELL"]), rgb(accent), rgb(HEX["C_CORD"]) if "C_CORD" in HEX else rgb(HEX["C_OUT"])
    bx, by = 32, 44
    for y in range(38, by - 1):
        im.putpixel((bx, y), rgb(HEX["C_OUT"]))
    for row, line in enumerate(BELL):
        for col, ch in enumerate(line):
            if ch == "#":
                im.putpixel((bx - 2 + col, by - 2 + row), gold)
            elif ch == "o":
                im.putpixel((bx - 2 + col, by - 2 + row), acc)
    im.putpixel((bx - 1, by - 1), (255, 255, 255))


def enc(g):
    return "".join(chr(i + 48) for i in g)


def write_kotlin(grids):
    pal_argb = ["0x00000000"] + [f"0xFF{PALETTE[i][1]:06X}.toInt()" for i in range(1, len(PALETTE))]
    accents = {name: f"0xFF{ACCENT[name]:06X}.toInt()" for name in grids}
    lines = [
        "package com.carpet.satdemo.app.ui",
        "",
        "/*",
        " * 小墨 v4（原创角色，owner 2026-11-23 定稿）—— App 侧形象数据。",
        " *",
        " * 由 apps/android/tools/gen_xiaomo_avatar.py 从屏侧同源图生成，勿手改。",
        " * 身体 7 姿态 = 屏侧烤图 5 态(idle/listening/speaking/happy/error) 逐像素原样",
        " * + App 侧派生 2 态(sleepy/thinking)，全部走同一 20 色板与同一 nearest 规则。",
        " * 情绪→姿态照屏侧 README §5.4 建议表（屏侧未上板验完，有出入以屏侧为准再同步）：",
        " * sad 不另造脸，落 IDLE+低level（铃铛压暗），见 PixelAvatar。",
        " * 铃铛是这块屏的链路灯：屏侧运行时画、烤图里没有，这里也留到渲染时按 draw_bell 同几何补，",
        " * 铃舌吃状态 accent —— dim（未接入）时 accent 退灰，见 PixelAvatar。",
        " *",
        " * 像素编码：调色板下标 i → chr(i+48)，0=透明。",
        " */",
        "internal object XiaomoAvatarData {",
        "",
        "    const val G = 64",
        "    private const val BIAS = 48",
        "",
        "    fun decode(s: String): IntArray = IntArray(G * G) { s[it].code - BIAS }",
        "",
        "    /** 20 色板，下标 0（C_BG）作透明处理 */",
        "    internal val PALETTE: IntArray = intArrayOf(",
    ]
    for k in range(0, len(pal_argb), 5):
        lines.append("        " + ",".join(pal_argb[k:k + 5]) + ",")
    lines += [
        "    )",
        "",
        "    /** 铃铛用色（屏侧 FIXED 表同名项，金身/暗部/挂绳/高光） */",
        "    internal const val GOLD = 0xFFFFC94A.toInt()",
        "    internal const val GOLD_D = 0xFFC98A2A.toInt()",
        "    internal const val CORD = 0xFF3A2B22.toInt()",
        "    internal const val SHINE = 0xFFFFFFFF.toInt()",
        "",
        "    /** dim 灰四档（亮/中/暗/最深），PALETTE 尾部追加 */",
        "    internal val GREY_BASE = PALETTE.size",
        "    internal val GREYS = intArrayOf(0xFFC8C8C8.toInt(), 0xFFA0A0A0.toInt(), 0xFF787878.toInt(), 0xFF505050.toInt())",
        "    internal val PALETTE_FULL: IntArray = PALETTE + GREYS",
        "",
        "    internal fun greyIndex(c: Int): Int {",
        "        val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF",
        "        val l = (r * 3 + g * 6 + b) / 10",
        "        val q = when { l > 200 -> 0; l > 150 -> 1; l > 100 -> 2; else -> 3 }",
        "        return GREY_BASE + q",
        "    }",
        "",
        "    /** 链路灯 accent：铃舌/底沿的状态色。dim 时退灰 */",
        "    internal val ACCENT: Map<String, Int> = mapOf(",
    ]
    for name in ["IDLE", "HAPPY", "SLEEPY", "LISTENING", "THINKING", "SPEAKING", "ERROR"]:
        lines.append(f'        "{name}" to {accents[name]},')
    lines += [
        "    )",
        "    /** 所有 accent 的去重集 = 语义色表（dim 红线据此退灰） */",
        "    internal val SCHEME_COLORS: Set<Int> = ACCENT.values.toSet()",
        "",
        "    /** 铃铛几何（对齐屏侧 draw_bell）：cx=32, 挂绳 y38→42, stamp 5×4 于 (30,42) */",
        "    const val BELL_CX = 32",
        "    const val BELL_BY = 44",
        "    const val BELL_TOP = 38",
        "    val BELL_PATTERN = listOf(\".###.\", \"##o##\", \"#####\", \".ooo.\")",
        "",
    ]
    for name, g in grids.items():
        lines.append(f'    internal val {name}: IntArray by lazy {{ decode("{enc(g)}") }}')
    lines += ["", "}"]
    OUT_KT.parent.mkdir(parents=True, exist_ok=True)
    OUT_KT.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
