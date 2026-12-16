package com.carpet.satdemo.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowBitmapFactory
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * P2 补测试（新机2 12-14）：发送前比例处理——compress/EXIF 方向纠正/裁 472×472/q85。
 *
 * 只测现有私有实现，不改业务行为。compress/turnUpRight/centerCrop 都是 private，
 * 用反射触发；Context/Uri 字节流用 ShadowContentResolver 注入，跑在 Robolectric JVM 上。
 *
 * 覆盖：正常横图/竖图 → 472×472 JPEG、无 EXIF、损坏图（返回 null）、超大图（降采样不炸）；
 * EXIF ROTATE_90/180/270 方向纠正；centerCrop 方图/横图/竖图输出边长恒定 472。
 * q85 由 compress() 里 Bitmap.compress(JPEG, 85, out) 这一行锁定，本测试验证产物确为可解码 JPEG。
 */
@RunWith(RobolectricTestRunner::class)
class PhotoPushCompressTest {

    private lateinit var context: Context
    private lateinit var push: PhotoPush

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        push = PhotoPush(server = { null }, log = {}, recentDir = null)
    }

    // ---------- 造数据 / 反射钩子 ----------

    /** 造一张纯色真实 JPEG（非方形便于观察居中裁） */
    private fun jpegBytes(w: Int, h: Int, color: Int = 0xFF336699.toInt(), quality: Int = 90): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(color)
        return ByteArrayOutputStream().also { assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, quality, it)) }.toByteArray()
    }

    /** 给一份 JPEG 字节写入 EXIF Orientation，返回带方向的字节 */
    private fun withExif(jpeg: ByteArray, orientation: Int): ByteArray {
        val f = File.createTempFile("p2-exif", ".jpg")
        f.writeBytes(jpeg)
        ExifInterface(f.absolutePath).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
        return f.readBytes()
    }

    /** 把字节注册到一个 content Uri，供 Context.contentResolver.openInputStream 读取 */
    private fun uriOf(bytes: ByteArray, tag: String): Uri {
        val uri = Uri.parse("content://p2/$tag-${System.nanoTime()}.jpg")
        Shadows.shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(bytes))
        return uri
    }

    private fun reflectCompress(uri: Uri): ByteArray? {
        val m = PhotoPush::class.java.getDeclaredMethod("compress", Context::class.java, Uri::class.java)
        m.isAccessible = true
        return m.invoke(push, context, uri) as? ByteArray
    }

    private fun reflectTurn(bitmap: Bitmap, uri: Uri): Bitmap {
        val m = PhotoPush::class.java.getDeclaredMethod("turnUpRight", Bitmap::class.java, Context::class.java, Uri::class.java)
        m.isAccessible = true
        return m.invoke(push, bitmap, context, uri) as Bitmap
    }

    private fun reflectCenterCrop(bitmap: Bitmap, size: Int): Bitmap {
        val m = PhotoPush::class.java.getDeclaredMethod("centerCrop", Bitmap::class.java, Int::class.javaPrimitiveType)
        m.isAccessible = true
        return m.invoke(push, bitmap, size) as Bitmap
    }

    private fun decodeBounds(bytes: ByteArray): BitmapFactory.Options =
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, it)
        }

    // ---------- compress 端到端 ----------

    @Test
    fun `正常横图压缩成472方JPEG`() {
        val jpeg = jpegBytes(800, 400)
        val out = reflectCompress(uriOf(jpeg, "landscape"))!!
        val b = decodeBounds(out)
        assertEquals(472, b.outWidth)
        assertEquals(472, b.outHeight)
        // Robolectric 的 decodeByteArray(inJustDecodeBounds) 不填 outMimeType，
        // 改用 JPEG magic number（FF D8）断言，真机/Robolectric 都成立
        assertTrue("产物应是 JPEG", out.size >= 2 && out[0] == 0xFF.toByte() && out[1] == 0xD8.toByte())
    }

    @Test
    fun `正常竖图压缩成472方JPEG`() {
        val out = reflectCompress(uriOf(jpegBytes(400, 800), "portrait"))!!
        val b = decodeBounds(out)
        assertEquals(472, b.outWidth)
        assertEquals(472, b.outHeight)
    }

    @Test
    fun `无EXIF的照片不因方向处理报错_仍出方图`() {
        val plain = jpegBytes(640, 480) // 不含任何 EXIF 段
        val out = reflectCompress(uriOf(plain, "noexif"))
        assertNotNull(out)
        val b = decodeBounds(out!!)
        assertEquals(472, b.outWidth)
        assertEquals(472, b.outHeight)
    }

    @Test
    fun `损坏图读不出尺寸时compress返回null`() {
        // Robolectric 默认对无效字节"宽容解码"并填正尺寸（setAllowInvalidImageData=true），
        // 与真机不同；关掉这个宽容开关后再喂坏字节，decodeByteArray 解不出 →
        // bounds.outWidth<=0 → compress 在 L277 return null，和真机截断文件同路径。
        ShadowBitmapFactory.setAllowInvalidImageData(false)
        try {
            val broken = "not a jpeg at all".toByteArray()
            assertNull(reflectCompress(uriOf(broken, "broken")))
        } finally {
            ShadowBitmapFactory.setAllowInvalidImageData(true)
        }
    }

    @Test
    fun `超大图经降采样仍压成472方且不超限`() {
        // 4000×3000：inSampleSize = 4000/944+1 = 5，降采样到 800×600 再居中裁
        val huge = jpegBytes(4000, 3000)
        val out = reflectCompress(uriOf(huge, "huge"))!!
        val b = decodeBounds(out)
        assertEquals(472, b.outWidth)
        assertEquals(472, b.outHeight)
        assertTrue("472方JPEG 不应超过 1MB 切块上限", out.size <= com.carpet.satdemo.core.ai.PhotoChunks.MAX_TOTAL_BYTES)
    }

    // ---------- EXIF 方向纠正（单独测 turnUpRight，只 open 一次 Uri） ----------

    @Test
    fun `EXIF旋转90度时宽高互换`() {
        val src = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888) // 宽600 高400
        val uri = uriOf(withExif(jpegBytes(600, 400), ExifInterface.ORIENTATION_ROTATE_90), "rot90")
        val turned = reflectTurn(src, uri)
        assertEquals(400, turned.width) // 转 90° 后 400×600
        assertEquals(600, turned.height)
    }

    @Test
    fun `EXIF旋转180度时尺寸不变`() {
        val src = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        val uri = uriOf(withExif(jpegBytes(600, 400), ExifInterface.ORIENTATION_ROTATE_180), "rot180")
        val turned = reflectTurn(src, uri)
        assertEquals(600, turned.width)
        assertEquals(400, turned.height)
    }

    @Test
    fun `EXIF旋转270度时宽高互换`() {
        val src = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        val uri = uriOf(withExif(jpegBytes(600, 400), ExifInterface.ORIENTATION_ROTATE_270), "rot270")
        val turned = reflectTurn(src, uri)
        assertEquals(400, turned.width)
        assertEquals(600, turned.height)
    }

    @Test
    fun `EXIF为NORMAL时原图尺寸不变`() {
        val src = Bitmap.createBitmap(600, 400, Bitmap.Config.ARGB_8888)
        val uri = uriOf(withExif(jpegBytes(600, 400), ExifInterface.ORIENTATION_NORMAL), "normal")
        val turned = reflectTurn(src, uri)
        assertEquals(600, turned.width)
        assertEquals(400, turned.height)
    }

    // ---------- centerCrop 边长恒定 ----------

    @Test
    fun `centerCrop对方图横图竖图都输出472乘472`() {
        val sizes = listOf(800 to 400, 400 to 800, 600 to 600, 1000 to 300)
        sizes.forEach { (w, h) ->
            val src = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val cropped = reflectCenterCrop(src, 472)
            assertEquals("$w x $h 裁后宽", 472, cropped.width)
            assertEquals("$w x $h 裁后高", 472, cropped.height)
        }
    }
}
