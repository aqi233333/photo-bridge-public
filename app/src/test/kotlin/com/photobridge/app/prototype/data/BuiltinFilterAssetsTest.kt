package com.photobridge.app.prototype.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import javax.imageio.ImageIO

class BuiltinFilterAssetsTest {
    private val assetsDir: File =
        listOf(File("src/main/assets"), File("app/src/main/assets")).firstOrNull { it.isDirectory }
            ?: error("找不到 app/src/main/assets")

    private fun catalogEntries(): List<JSONObject> {
        val text = File(assetsDir, "filters/catalog.json").readText(Charsets.UTF_8)
        val array = JSONObject(text).getJSONArray("entries")
        return (0 until array.length()).map { array.getJSONObject(it) }
    }

    private fun pngChunks(file: File): Pair<List<String>, Int> {
        val bytes = file.readBytes()
        assertTrue(
            "PNG 签名不正确：${file.name}",
            bytes.size > 8 && bytes.copyOfRange(0, 8).contentEquals(
                byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A),
            ),
        )
        val types = mutableListOf<String>()
        var offset = 8
        while (offset + 8 <= bytes.size) {
            val length = ByteBuffer.wrap(bytes, offset, 4).int
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            types += type
            offset += 12 + length
            if (type == "IEND") break
        }
        return types to (bytes.size - offset)
    }

    private fun assertCleanPng(file: File) {
        assertTrue("缺少文件：${file.path}", file.isFile)
        val (types, trailing) = pngChunks(file)
        assertTrue("PNG 块顺序异常：${file.name} -> $types", types.size >= 3)
        assertEquals("IHDR", types.first())
        assertEquals("IEND", types.last())
        assertTrue("PNG 含非像素块：${file.name} -> $types", types.subList(1, types.size - 1).all { it == "IDAT" })
        assertEquals("IEND 后存在多余数据：${file.name}", 0, trailing)
    }

    @Test
    fun catalogContainsElevenChineseBuiltinFilters() {
        val entries = catalogEntries()
        assertEquals(11, entries.size)
        assertEquals(listOf("精选"), entries.map { it.getString("category") }.distinct())
        val names = entries.map { it.getString("name") }
        assertEquals(
            listOf(
                "生活", "肖像", "街头", "柔和", "清新", "粉白",
                "胶片", "蓝调", "赛博", "青橙", "黑金",
            ),
            names,
        )
        assertTrue(names.all { name -> name.length == 2 && name.all { it.code in 0x4E00..0x9FFF } })
        assertEquals(11, entries.map { it.getString("id") }.toSet().size)
        assertEquals(11, entries.map { it.getString("lut") }.toSet().size)
        for (entry in entries) {
            val thumb = File(assetsDir, entry.getString("thumb"))
            assertCleanPng(thumb)
            assertNotNull(ImageIO.read(thumb))
        }
    }

    @Test
    fun bundledLutsAreCleanAndDecodable() {
        val entries = catalogEntries()
        assertEquals(11, entries.size)
        for (entry in entries) {
            val lutId = entry.getString("lut").removePrefix("builtin:")
            val png = File(assetsDir, "luts/$lutId.png")
            assertTrue("内置 LUT 文件缺失：$lutId", png.isFile)
            assertCleanPng(png)
            val image = ImageIO.read(png)
            assertNotNull(image)
            assertEquals("$lutId 应为 64³ 8×8 平铺 PNG", 512, image.width)
            assertEquals("$lutId 应为 64³ 8×8 平铺 PNG", 512, image.height)
        }
    }
}
