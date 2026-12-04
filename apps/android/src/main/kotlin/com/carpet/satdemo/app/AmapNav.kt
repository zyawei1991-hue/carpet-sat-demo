package com.carpet.satdemo.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.carpet.satdemo.core.protocol.GeodeticPosition
import java.net.URLEncoder

/**
 * 把「导航」这件事交给高德 App（owner 12-03：App 里那套指引「太蠢了」，能不能拉起高德导航）。
 *
 * 只发 Intent + URI，**不引高德导航 SDK**：`core` 一行外部 SDK 都不引这条约定不破，
 * 包也不因此变大十几兆。公开的入口只有两个，所以这里是两段而不是一段：
 * - `androidamap://navi`：装了高德 App 才有人接，`lat/lon` 要 **GCJ-02**，
 *   且 `dev=0` 才是"我给的是 GCJ"；漏掉这一次转换，导航起点会偏几十到几百米。
 * - `https://uri.amap.com/navigation`：没装 App 时浏览器接，`callnative=1` 让它再试着拉一次原生。
 *
 * **诚实边界**：高德没有任何公开接口把它的实时逐向引导（HUD、剩余米数、下一步动作）
 * 交给第三方读走。所以拉起来之后圆屏上那些字仍然是我们这条 Web 服务路线 + 手机定位算出来的，
 * 不是高德的。要屏上出现"高德说的话"，只有读它通知栏那一条路（要用户授通知使用权），
 * 那个口径没定，本文件不做。
 */
object AmapNav {
    private const val SOURCE = "carpet-satdemo"

    sealed interface Outcome {
        /** 有人接了这一下：via = 高德 App / 浏览器 */
        data class Opened(val via: String, val destLabel: String) : Outcome
        /** 两段都没人接（高德没装、浏览器也打不开） */
        data object NoHandler : Outcome
    }

    /** 原生入口：坐标 GCJ-02、dev=0；`style=2` = 导航模式（1 是路线规划页） */
    fun nativeUrl(dest: GeodeticPosition): String {
        val g = AMapGeo.wgsToGcj(dest)
        return "androidamap://navi?sourceApplication=$SOURCE" +
            "&lat=%.6f&lon=%.6f&dev=0&style=2".format(g.latitude.degrees, g.longitude.degrees)
    }

    /** 网页兜底：`to` 的顺序是高德文档规定的 经度,纬度,名称，名称要 URL 编码 */
    fun webUrl(dest: GeodeticPosition, name: String): String {
        val g = AMapGeo.wgsToGcj(dest)
        val n = URLEncoder.encode(name.trim().ifEmpty { "目的地" }, "UTF-8")
        return "https://uri.amap.com/navigation?to=%.6f,%.6f,%s".format(
            g.longitude.degrees, g.latitude.degrees, n,
        ) + "&mode=car&policy=1&src=$SOURCE&coordinate=gaode&callnative=1"
    }

    /** 日志只能用这一句：URL 本身不带 key，但会带目的地名，卡上够了、日志里不必 */
    fun logLine(dest: GeodeticPosition): String {
        val g = AMapGeo.wgsToGcj(dest)
        return "amap nav %.4f,%.4f".format(g.latitude.degrees, g.longitude.degrees)
    }

    /** 先试原生、再试网页。两段都抛 ActivityNotFoundException 才算"没人接" */
    fun launch(ctx: Context, dest: GeodeticPosition, name: String): Outcome {
        if (runCatching { ctx.startActivity(viewIntent(nativeUrl(dest))) }.isSuccess) {
            return Outcome.Opened("高德 App", name)
        }
        if (runCatching { ctx.startActivity(viewIntent(webUrl(dest, name))) }.isSuccess) {
            return Outcome.Opened("浏览器（这台没装高德 App）", name)
        }
        return Outcome.NoHandler
    }

    private fun viewIntent(url: String) = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
