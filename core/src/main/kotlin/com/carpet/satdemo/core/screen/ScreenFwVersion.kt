package com.carpet.satdemo.core.screen

/**
 * 屏固件版本（git describe 形）的解析与比较。
 *
 * 用途只有一个：OTA 后重连验证 —— `hello.fw` 必须 **大于等于** manifest 的 latest，
 * 「ws 连上了」不算数。版本门依赖 git describe/tag（owner 12-14 拍板落点：发版必须打 tag）。
 *
 * 只认识这几种形，多一个字都返回 null，不猜：
 * - `v1.4.2` / `1.4.2` —— 正好在 tag 上
 * - `v1.4.2-3-gabc1234` —— tag 之后 3 个提交
 * - `v1.4.2-3-gabc1234-dirty` / `v1.4.2-dirty` —— 工作区有改动；**dirty 不算更新**，只用来展示
 */
data class ScreenFwVersion(
    val major: Int,
    val minor: Int,
    val patch: Int,
    /** describe 里的 `-N-` 段：tag 之后的提交数。0 = 正好在 tag 上 */
    val commits: Int = 0,
    val sha: String? = null,
    val dirty: Boolean = false,
) : Comparable<ScreenFwVersion> {

    /** 比较只看 (major, minor, patch, commits)。dirty 不参与排序 —— 脏工作区不是"更新的版本" */
    override fun compareTo(other: ScreenFwVersion): Int =
        compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch }, { it.commits })

    /** 人看的形：`1.4.2` / `1.4.2+3` / `1.4.2+3(dirty)` */
    fun display(): String = buildString {
        append(major).append('.').append(minor).append('.').append(patch)
        if (commits > 0) append('+').append(commits)
        if (dirty) append("(dirty)")
    }

    /**
     * 999.x 老基线：出厂占位版本，比任何真版本都大。两端版本闸都会把它误判成"设备更新"而拦下升级 ——
     * 屏侧 ota.c 的 version_is_newer 判"不更新"，App 侧 OtaFlow 的 lat<=cur 判 UpToDate。
     * 这类基线升级必须靠 device.ota 的 force 标志绕过两端版本闸。
     * 只认 major==999（999.0.0 / 999.1.2 / v999.0.0-3-g… 都算）；正常 semver（v0.1.x 等）恒 false。
     */
    val isLegacyForceBaseline: Boolean get() = major == 999

    companion object {
        // v?MAJOR.MINOR.PATCH[-N-gSHA][-dirty]；SHA 段只收十六进制，脏标只收字面 -dirty
        private val RE = Regex("""^v?(\d+)\.(\d+)\.(\d+)(?:-(\d+)-g([0-9a-fA-F]{4,40}))?(?:-dirty)?$""")

        /** 解析不了返回 null —— 与"版本比不上/已最新"是三件不同的事，别互相冒充 */
        fun parse(raw: String): ScreenFwVersion? {
            val m = RE.matchEntire(raw.trim()) ?: return null
            return ScreenFwVersion(
                major = m.groupValues[1].toIntOrNull() ?: return null,
                minor = m.groupValues[2].toIntOrNull() ?: return null,
                patch = m.groupValues[3].toIntOrNull() ?: return null,
                commits = m.groupValues[4].toIntOrNull() ?: 0,
                sha = m.groupValues[5].ifEmpty { null },
                dirty = m.value.endsWith("-dirty"),
            )
        }

        /**
         * 从屏报上来的 fw 原文判是不是 999 老基线（供 App 下发 device.ota 决定带不带 force）。
         * 解析不了当 false —— 读不懂的版本不冒充基线，走正常 semver 链路，不误伤。
         */
        fun isLegacyForceBaseline(raw: String?): Boolean =
            raw?.let { parse(it)?.isLegacyForceBaseline == true } ?: false
    }
}
