"""把 Maven Central 上那个 com.amap.api:3dmap 的 **jar** 封成 AGP 认的 **aar**。

为什么必须封：高德这个 jar 把 `lib/<abi>/*.so` 和 `assets/map_assets/*` 塞在同一个 jar 里，
而 AGP 对**普通 jar 依赖**只做 dex —— 里面的 .so 不会进 APK 的 lib/，assets 也不会并进 APK。
表现是"编译过、装得上、地图区纯白"，正是最难查的那一类。aar 才会走 jni/ 和 assets/ 的合并。

只搬 arm64-v8a：仓库的 abiFilters 只有这一档，v7a 那颗 13 MB 是白占。
"""
import sys
import zipfile

src, dst = sys.argv[1], sys.argv[2]
z = zipfile.ZipFile(src)
names = z.namelist()

manifest = """<?xml version="1.0" encoding="utf-8"?>
<!--
  **这个 package 不能写成 com.amap.api.map3d**，虽然 jar 里那份 R 就在那个包下
  （com/amap/api/map3d/R.class 连同 R$id / R$styleable 一共 9 个类，是 jar 自带的）。
  AGP 处理 aar 时会按 aar 自己的包名再生成一份 R 塞进 transform 出来的 jar，
  两边同名就撞车：AarToClassTransform 直接报
  "already contains entry 'com/amap/api/map3d/R.class', cannot overwrite"。
  所以这里另起一个不重叠的包名，让 jar 里那 9 个 R 类原样通过（它们是死的：
  jar 里根本没有 res/，SDK 用的图都在 assets/map_assets 下）。
  这里也**不声明任何权限**：App 自己的 manifest 已有 INTERNET / ACCESS_NETWORK_STATE / 定位，
  SDK 用到的 WifiManager 只读连接信息，不需要额外档位。
-->
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.amap.api.map3d.bundle">
    <uses-sdk android:minSdkVersion="21" />
</manifest>
"""

out = zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED)
out.writestr("AndroidManifest.xml", manifest)
out.writestr("R.txt", "")

# classes.jar：只留字节码，lib/ 与 assets/ 从这里剔除（改走 aar 的 jni/ 和 assets/）
class_entries = [n for n in names if n.startswith("com/") or n == "build.properties"]
import io

inner = io.BytesIO()
with zipfile.ZipFile(inner, "w", zipfile.ZIP_DEFLATED) as cj:
    for n in class_entries:
        cj.writestr(n, z.read(n))
out.writestr("classes.jar", inner.getvalue())

moved_so = [n for n in names if n.startswith("lib/arm64-v8a/") and n.endswith(".so")]
for n in moved_so:
    out.writestr("jni/" + n[len("lib/"):], z.read(n))

asset_entries = [n for n in names if n.startswith("assets/") and not n.endswith("/")]
for n in asset_entries:
    out.writestr(n, z.read(n))

out.close()
print("classes_entries", len(class_entries))
print("so", moved_so)
print("assets", len(asset_entries))
import os
print("aar_bytes", os.path.getsize(dst))
