package com.carpet.satdemo.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import com.carpet.satdemo.core.ai.PhotoChunks
import com.carpet.satdemo.core.screen.ScreenLinkServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.StateFlow

/**
 * 一次推图的结果。**每支因各一条**（owner 11-29："选取照片发送后没反应"）：
 * 之前所有分支只进 runtime.log —— 那条只在工程模式页显示，普通用户在相册卡上看到的
 * 永远是同一句话，"没连上"和"固件收不了图"这两种完全不同的下一步被压成了同一个"没反应"。
 */
enum class PhotoOutcome {
    /**
     * 帧**写进了至少一块屏的发送通道**。这一层不 ack（契约里 `photo_chunk` 不回执行结果），
     * 所以屏真画没画出来由 screenPage 那一格另说 —— 卡上两句分开念，不许并成一句「已推」。
     */
    pushed,

    /**
     * 连接在手、帧也切好了，可一块屏都没写进去（刚掉线、连接不可写、这条连接的固件根本不收图）。
     * 单独立一条：把它算成 pushed，卡上那句「已经推过去了」就是谎 —— owner 两次「发图没反应」
     * 全都查不下去，正因为谎在这一格。
     */
    notWritten,

    /** 一条连接都没有 */
    notConnected,

    /** 连上了但契约只谈到 v<3：这块屏的固件不带相册收图 */
    firmwareTooOld,

    /** 超 1 MB，一张都放不下 */
    tooBig,

    /** URI 读不出像素（云端相册/已删文件） */
    unreadable,

    /** 编码/广播当场抛了 */
    failed,
}

/**
 * 推图结果 + 现场需要的下一步。[version] 只在 firmwareTooOld 有意义；[detail] 给 failed。
 */
data class PhotoReport(
    val outcome: PhotoOutcome,
    val frames: Int = 0,
    val bytes: Int = 0,
    val version: Int = 0,
    val detail: String? = null,
    /** 每一帧都写进了发送通道的屏有几台（这一层不 ack，写进 ≠ 画上）。pushed 必 >0，notWritten 必 =0 */
    val writtenTo: Int = 0,
    val tsMs: Long,
    /** 台账键（消息管理页·会话化第二批）：气泡 turnId 挂 "satphoto-id-ts"，查这两格用 */
    val id: Int = 0,
    /** 这条是「重推最近几张」那把按钮发的批次，不是新选的一张 —— 气泡措辞要分得开 */
    val repush: Boolean = false,
)

/**
 * 相册推图（11-11 清单 §8.3 / B §5）：把用户在手机上选的照片压成 472×472 JPEG，
 * 按 [PhotoChunks.commands] 切成 `photo_chunk` 推给圆屏。
 *
 * **照片不打包进 APK**：每一张都是推的那一刻从相册 URI 现读现压，包里一张图都没有。
 * 推成功的最近三张落一份 JPEG 到应用私有目录（filesDir/recent-photos）——
 * 进程死了、重装覆盖都不丢，「重推最近这几张」才一直有用（#13，12-12：
 * 原来只留内存，进程一死 3 张就没了，按钮跟着变灰）。
 *
 * 压到 472×472 的理由：屏是 472×472 的圆屏（星轨底图那一条的口径），
 * 原图 4000×3000 直推一帧都放不下，白占链路。屏显示时按圆裁，方图即圆形比例。
 */
class PhotoPush(
    private val server: () -> ScreenLinkServer?,
    private val log: (String) -> Unit,
    /** 最近照片的落盘目录。null = 不落盘（单测/彩排台没有 Context 的时候） */
    private val recentDir: File? = null,
) {
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "photo-push").apply { isDaemon = true }
    }

    /** 最近一次推图的结果，相册卡直接读它 —— 失败原因必须在页面上分得出来，不许只剩"没反应" */
    private val _last = MutableStateFlow<PhotoReport?>(null)
    val last: StateFlow<PhotoReport?> = _last

    /**
     * 推图台账（消息管理页·会话化第二批）：新的在前，最多 8 条。相册卡读 [last] 那一格，
     * 会话气泡按 turnId 里的 id+ts 查这本 —— 只靠 last，第二次推图会把第一张气泡的两格顶掉。
     * 8 条的理由和预设台账同一句：演示一场翻不出这么多，再多就是让老气泡挂过期状态还不承认。
     */
    private val _log = MutableStateFlow<List<PhotoReport>>(emptyList())
    /** 取名 entries 而非 log：构造参数 [log] 已是那条日志回调，撞名编不过 */
    val entries: StateFlow<List<PhotoReport>> = _log
    private var seq = 0

    /** 所有结果的唯一落点：盖台账号、顶 last、进台账。worker 线程和调用线程都会走这 */
    private fun emit(base: PhotoReport): PhotoReport {
        val e = synchronized(this) { base.copy(id = ++seq) }
        _last.value = e
        _log.update { (listOf(e) + it).take(PHOTO_LOG_MAX) }
        return e
    }

    /** 屏上有没有人在（至少一条 v3 连接）。没有就白压一遍 JPEG */
    fun screenReady(): Boolean {
        val live = server() ?: return false
        return live.negotiatedVersion >= 3 && live.audioReady
    }

    /**
     * 最近**真推成功**的几张（≤3 张、每张 ≤1 MB）。内存一份管本进程，落盘一份管进程死亡。
     *
     * 留这一份的理由很具体：owner 说「相册功能看到了但是没看到历史图片」—— 屏那一侧到底把图
     * 留多久、掉电还留不留，我没称过（屏侧文档里没这一句），但**手机这侧此前一张都不留**，
     * 所以屏只要清了就无从补回去，只能重新选一遍照片。这颗按钮补的是手机这一半。
     *
     * 12-12 改落盘（#13）：PhotoPicker 的临时 URI 进程一死就读不回来，内存那份也一起没 ——
     * 落一份 JPEG 到应用私有目录（filesDir/recent-photos，其他应用读不到），
     * 「敏感信息只在本机」的口径不变：它没出本机，只是换了个地方待。
     */
    private val recent = ArrayDeque<ByteArray>()

    // 12-14 修复（P0）：restoreRecent() 依赖 recent 字段，Kotlin 按声明顺序初始化，
    // init 必须放在 recent 之后。原先 init 写在最前，构造时 recent 尚未赋值，
    // restoreRecent() 里 synchronized(recent) 抛 NPE 被 runCatching 静默吞掉，
    // 导致"进程死后重发"实际恢复 0 张（PhotoPushRecheckTest 3 红复现）。
    init {
        // 上一次进程推成的那几张接回来（#13 落盘）：没有这一步，落盘只是占地方
        restoreRecent()
    }

    val recentCount: Int get() = recent.size

    private fun remember(jpeg: ByteArray) {
        synchronized(recent) {
            recent.addLast(jpeg)
            while (recent.size > 3) recent.removeFirst()
        }
        persistRecent()
    }

    /** 内存那份写回磁盘。worker 线程串行调，不加第二把锁；坏了只记日志，不响推图主流程 */
    private fun persistRecent() {
        val dir = recentDir ?: return
        runCatching {
            dir.listFiles()?.forEach { it.delete() }
            synchronized(recent) {
                recent.forEachIndexed { i, jpeg ->
                    File(dir, "recent-$i.jpg").writeBytes(jpeg)
                }
            }
        }.onFailure { log("最近照片落盘失败：${it.message ?: it.javaClass.simpleName}（重推按钮在进程死后不可用）") }
    }

    /** 启动时把上一次进程留下的三张接回来，重推按钮不断档 */
    private fun restoreRecent() {
        val dir = recentDir ?: return
        runCatching {
            val files = dir.listFiles { f -> f.isFile && f.extension == "jpg" }
                ?.sortedBy { it.name } ?: return
            synchronized(recent) { recent.clear() }
            files.forEach { f ->
                runCatching { f.readBytes() }.getOrNull()?.let { jpeg ->
                    synchronized(recent) { recent.addLast(jpeg) }
                }
            }
            while (recent.size > 3) synchronized(recent) { recent.removeFirst() }
        }
    }

    /**
     * 把最近那几张再推一遍（屏断电重开、或刚连上时用）。成败同样落在 [last]。
     *
     * @return 有没有受理。false = 当场就能判定推不成，原因已写进 [last]。
     */
    fun repushRecent(): Boolean {
        val snapshot = synchronized(recent) { recent.toList() }
        if (snapshot.isEmpty()) {
            log("本机还没推成过照片，没什么可重推的；先选一张")
            return false
        }
        val live = server()
        val ver = live?.negotiatedVersion ?: 0
        if (live == null || ver < 3 || !live.audioReady) {
            emit(PhotoReport(if (ver == 0) PhotoOutcome.notConnected else PhotoOutcome.firmwareTooOld, version = ver, tsMs = System.currentTimeMillis(), repush = true))
            log(if (ver == 0) "圆屏还没连上，重推不了；连上后再点一次" else "圆屏协议只有 v$ver，收图要 v3 以上固件，重推没走")
            return false
        }
        worker.execute {
            var ok = 0
            var frames = 0
            var bytes = 0
            snapshot.forEach { jpeg ->
                val fs = runCatching { PhotoChunks.commands("p-${UUID.randomUUID()}", jpeg, System.currentTimeMillis()) }.getOrNull().orEmpty()
                frames += fs.size
                bytes += jpeg.size
                if ((server()?.broadcast(fs) ?: 0) > 0) ok++
            }
            emit(PhotoReport(
                if (ok > 0) PhotoOutcome.pushed else PhotoOutcome.notWritten,
                frames = frames, bytes = bytes, version = ver, writtenTo = ok, tsMs = System.currentTimeMillis(), repush = true,
            ))
            log(if (ok > 0) "重推 $ok/${snapshot.size} 张，帧都写进了发送通道（这层不 ack，屏上有没有再看屏报的那一页）" else "重推没写进去：$frames 帧 0 台连接可写")
        }
        return true
    }

    /**
     * 推一张相册照片。压缩和切块都在后台线程（大图解码要一两秒，不能卡主线程）。
     *
     * @return 受理与否。false = 当场就能判定推不成，原因已写进 [last]；真推的成败同样落在 [last]。
     */
    fun push(context: Context, uri: android.net.Uri): Boolean {
        val live = server()
        val ver = live?.negotiatedVersion ?: 0
        if (live == null || ver < 3) {
            // 谈到的版本摆出来：v0=没连上（去配对），v1/v2=连着但固件不带收图（去刷 11-27 之后固件）
            emit(PhotoReport(if (ver == 0) PhotoOutcome.notConnected else PhotoOutcome.firmwareTooOld, version = ver, tsMs = System.currentTimeMillis()))
            log(if (ver == 0) "圆屏还没连上，照片没推；连上后再试一次" else "圆屏协议只有 v$ver，收图要 v3 以上固件，照片没推")
            return false
        }
        if (!live.audioReady) {
            emit(PhotoReport(PhotoOutcome.notConnected, version = ver, tsMs = System.currentTimeMillis()))
            log("连接还没握手完（v$ver 但通道未就绪），照片没推；稍后再试")
            return false
        }
        worker.execute {
            try {
                val jpeg = compress(context, uri)
                if (jpeg == null) {
                    emit(PhotoReport(PhotoOutcome.unreadable, tsMs = System.currentTimeMillis()))
                    log("这张照片读不出来（可能是云端相册的），换一张本地的")
                    return@execute
                }
                val frames = PhotoChunks.commands("p-${UUID.randomUUID()}", jpeg, System.currentTimeMillis())
                if (frames.isEmpty()) {
                    emit(PhotoReport(PhotoOutcome.tooBig, bytes = jpeg.size, tsMs = System.currentTimeMillis()))
                    log("这张照片太大了，圆屏一次放不下；换一张小点的试试")
                    return@execute
                }
                val written = server()?.broadcast(frames) ?: 0
                if (written == 0) {
                    emit(PhotoReport(PhotoOutcome.notWritten, frames = frames.size, bytes = jpeg.size, version = ver, tsMs = System.currentTimeMillis()))
                    log("${frames.size} 帧一块屏都没写进去（连接在，当下不可写）—— 多半刚掉，重连后点「重推最近这几张」")
                } else {
                    remember(jpeg)
                    emit(PhotoReport(PhotoOutcome.pushed, frames = frames.size, bytes = jpeg.size, version = ver, writtenTo = written, tsMs = System.currentTimeMillis()))
                    log("照片写进了 $written 台屏的发送通道（这层不 ack，屏上有没有看屏报的那一页）")
                }
            } catch (e: Exception) {
                emit(PhotoReport(PhotoOutcome.failed, detail = e.message ?: e.javaClass.simpleName, tsMs = System.currentTimeMillis()))
                log("推图失败：${e.message ?: e.javaClass.simpleName}")
            }
        }
        return true
    }

    /**
     * URI → 472×472 JPEG 字节。EXIF 方向先转正（相册里的竖拍照片按像素存是横的），
     * 再等比缩到覆盖 472 后居中裁方 —— 圆屏只显示方图，留黑边比裁边更难看。
     */
    private fun compress(context: Context, uri: android.net.Uri): ByteArray? {
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // 先降采样到 944（2×472，缩放要的过采样余量），省内存也省缩放时间
        val opts = BitmapFactory.Options().apply {
            inSampleSize = maxOf(bounds.outWidth, bounds.outHeight) / 944 + 1
        }
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return null
        val turned = turnUpRight(decoded, context, uri)
        val square = centerCrop(turned, 472)
        val out = ByteArrayOutputStream()
        // 质量 85：屏上那张的观看距离下，85 和 95 几乎看不出，字节数差一倍
        square.compress(Bitmap.CompressFormat.JPEG, 85, out)
        return out.toByteArray()
    }

    private fun turnUpRight(bitmap: Bitmap, context: Context, uri: android.net.Uri): Bitmap {
        val exif = runCatching {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
        }.getOrNull() ?: return bitmap
        val rotation = when (
            exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        ) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (rotation == 0f) return bitmap
        val m = Matrix().apply { postRotate(rotation) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }

    private fun centerCrop(bitmap: Bitmap, size: Int): Bitmap {
        val scale = size.toFloat() / minOf(bitmap.width, bitmap.height)
        val w = (bitmap.width * scale).toInt().coerceAtLeast(size)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(size)
        val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val x = (w - size) / 2
        val y = (h - size) / 2
        return Bitmap.createBitmap(scaled, x, y, size, size)
    }
}

/** 推图台账封底条数（会话气泡回查用），口径同 DemoEngine.PRESET_LOG_MAX */
private const val PHOTO_LOG_MAX = 8

/**
 * 会话气泡正文（消息管理页·会话化第二批）：只陈述"这一条是什么、多大"，
 * 成败两格挂气泡下面（[PhotoOutcome] 口径同 albumPushLine，写进≠画上、屏报才算到）。
 * 帧数/字节按台账现值写，没走成的（事前被挡或帧数为 0）不摆"0 帧成功"的假账。
 */
fun photoBubbleText(r: PhotoReport): String {
    val kb = (r.bytes + 1023) / 1024
    return when {
        r.repush && r.frames > 0 -> "重推最近照片（${r.frames} 帧 · 约 $kb KB）"
        r.repush -> "重推最近照片（没走成）"
        r.frames > 0 -> "给圆屏推了一张照片（${r.frames} 帧 · 约 $kb KB）"
        else -> "推了一张照片没走成（原因见下）"
    }
}
