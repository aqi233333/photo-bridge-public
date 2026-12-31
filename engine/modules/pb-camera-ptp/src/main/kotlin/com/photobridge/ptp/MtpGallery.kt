package com.photobridge.ptp

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.min

object MtpObjectProp {
    const val OBJECT_SIZE = 0xDC04
    const val OBJECT_FILE_NAME = 0xDC07
    const val DATE_CREATED = 0xDC08
    const val WIDTH = 0xDC87
    const val HEIGHT = 0xDC88
}

const val MTP_OPEN_PROMPT = "请打开相机的MTP功能"

private const val TAG = "MtpGallery"
private const val MTP_STRING_TYPE = 0xFFFF
private const val ROOT_PTP_PARENT = 0xFFFFFFFFL
private const val MTP_CHUNK = 512 * 1024
private const val FULL_GET_LIMIT = 2 * 1024 * 1024
private val RAW_EXTENSIONS = setOf("arw", "cr2", "cr3", "nef", "nrw", "raf", "dng", "orf", "rw2")
private val IMAGE_EXTENSIONS = RAW_EXTENSIONS + setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "tif", "tiff")

data class MtpPhoto(
    val handle: Long,
    val name: String,
    val size: Long,
    val createdAt: String = "",
    val width: Int = 0,
    val height: Int = 0,
) {
    val isRaw: Boolean
        get() = name.substringAfterLast('.', "").lowercase(Locale.US) in RAW_EXTENSIONS
}

data class MtpListResult(
    val available: Boolean,
    val photos: List<MtpPhoto> = emptyList(),
    val deviceName: String = "",
    val message: String = "",
)

data class MtpFolder(
    val handle: Long,
    val name: String,
)

data class MtpFolderListResult(
    val available: Boolean,
    val folders: List<MtpFolder> = emptyList(),
    val deviceName: String = "",
    val message: String = "",
)

data class MtpDownloadResult(
    val ok: Boolean,
    val message: String = "",
    val file: File? = null,
)

data class MtpPhotoDetail(
    val photo: MtpPhoto? = null,
    val thumbnail: ByteArray? = null,
)

data class MtpPropRecord(
    val handle: Long,
    val propCode: Int,
    val dataType: Int,
    val raw: ByteArray,
)

private class MtpSessionException(message: String) : Exception(message)

internal fun parseMtpPropList(data: ByteArray): List<MtpPropRecord> {
    val out = ArrayList<MtpPropRecord>()
    if (data.size < 8) return out
    var pos = 4
    while (pos + 8 <= data.size) {
        val handle = u32At(data, pos)
        val prop = u16At(data, pos + 4)
        val dataType = u16At(data, pos + 6)
        val valueStart = pos + 8
        when (dataType) {
            0x0001, 0x0002 -> {
                if (valueStart + 1 > data.size) return out
                out.add(MtpPropRecord(handle, prop, dataType, data.copyOfRange(valueStart, valueStart + 1)))
                pos = valueStart + 1
            }
            0x0003, 0x0004 -> {
                if (valueStart + 2 > data.size) return out
                out.add(MtpPropRecord(handle, prop, dataType, data.copyOfRange(valueStart, valueStart + 2)))
                pos = valueStart + 2
            }
            0x0005, 0x0006 -> {
                if (valueStart + 4 > data.size) return out
                out.add(MtpPropRecord(handle, prop, dataType, data.copyOfRange(valueStart, valueStart + 4)))
                pos = valueStart + 4
            }
            0x0007, 0x0008 -> {
                if (valueStart + 8 > data.size) return out
                out.add(MtpPropRecord(handle, prop, dataType, data.copyOfRange(valueStart, valueStart + 8)))
                pos = valueStart + 8
            }
            MTP_STRING_TYPE -> {
                if (valueStart >= data.size) return out
                val count = data[valueStart].toInt() and 0xFF
                val length = 1 + count * 2
                if (valueStart + length > data.size) return out
                out.add(MtpPropRecord(handle, prop, dataType, data.copyOfRange(valueStart, valueStart + length)))
                pos = valueStart + length
            }
            else -> return out
        }
    }
    return out
}

internal fun decodeMtpString(data: ByteArray?): String {
    if (data == null || data.isEmpty()) return ""
    val count = data[0].toInt() and 0xFF
    val available = min(count, (data.size - 1) / 2)
    val sb = StringBuilder(available)
    for (i in 0 until available) {
        val lo = data[1 + i * 2].toInt() and 0xFF
        val hi = data[2 + i * 2].toInt() and 0xFF
        val unit = lo or (hi shl 8)
        if (unit == 0) break
        sb.append(unit.toChar())
    }
    return sb.toString().trimEnd('\u0000')
}

internal fun decodeMtpU32(data: ByteArray?): Long? {
    if (data == null || data.size < 4) return null
    return u32At(data, 0)
}

private fun u16At(data: ByteArray, pos: Int): Int =
    (data[pos].toInt() and 0xFF) or ((data[pos + 1].toInt() and 0xFF) shl 8)

private fun u32At(data: ByteArray, pos: Int): Long {
    var v = 0L
    for (i in 3 downTo 0) v = (v shl 8) or (data[pos + i].toLong() and 0xFF)
    return v
}

internal fun sanitizeMtpFileName(name: String, handle: Long): String {
    val cleaned = name.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]"), "_").trim().trim('.')
    if (cleaned.isNotBlank() && cleaned.substringAfterLast('.', "").lowercase(Locale.US) in IMAGE_EXTENSIONS) {
        return cleaned
    }
    val fallback = "IMG_${String.format(Locale.US, "%08X", handle)}.jpg"
    return if (cleaned.isBlank()) fallback else "$cleaned.jpg"
}

internal fun uniqueMtpTarget(dir: File, name: String): File {
    dir.mkdirs()
    var target = File(dir, name)
    if (!target.exists()) return target
    val base = target.nameWithoutExtension
    val ext = target.extension
    var i = 1
    while (true) {
        target = File(dir, if (ext.isBlank()) "$base ($i)" else "$base ($i).$ext")
        if (!target.exists()) return target
        i++
    }
}

private fun isImageName(name: String): Boolean =
    name.substringAfterLast('.', "").lowercase(Locale.US) in IMAGE_EXTENSIONS

class MtpGalleryClient internal constructor(
    private val s: PtpSession,
    private val supportsPropValue: Boolean = true,
) {
    fun listFolders(): List<MtpFolder> {
        val started = System.currentTimeMillis()
        val storages = getStorageIds().filter { it != 0L }
        val folders = LinkedHashMap<Long, MtpFolder>()
        for (sid in storages) {
            val roots = getObjectHandles(sid, 0, ROOT_PTP_PARENT).filter { it != 0L }.distinct()
            for (handle in roots) {
                val name = readObjectName(handle).orEmpty()
                if (name.isBlank() || isImageName(name)) continue
                folders.putIfAbsent(handle, MtpFolder(handle = handle, name = name))
            }
        }
        if (folders.isEmpty()) {
            val r = s.execute(
                PtpConstants.MTP_GET_OBJ_PROP_LIST,
                longArrayOf(ROOT_PTP_PARENT, 0x3001, MtpObjectProp.OBJECT_FILE_NAME.toLong(), 0, 1),
                null,
                15000,
            )
            if (r.ok && r.data.isNotEmpty()) {
                parseMtpPropList(r.data)
                    .filter { it.propCode == MtpObjectProp.OBJECT_FILE_NAME && it.dataType == MTP_STRING_TYPE }
                    .forEach { rec ->
                        val name = decodeMtpString(rec.raw)
                        if (name.isNotBlank() && !isImageName(name)) {
                            folders.putIfAbsent(rec.handle, MtpFolder(rec.handle, name))
                        }
                    }
            }
        }
        val sorted = folders.values.sortedWith(
            compareByDescending<MtpFolder> { it.name }.thenByDescending { it.handle },
        )
        PtpLog.i(TAG, "MTP 目录完成: folders=${sorted.size} cost=${System.currentTimeMillis() - started}ms")
        return sorted
    }

    fun listFolderPhotos(folderHandle: Long): List<MtpPhoto> {
        val started = System.currentTimeMillis()
        val storages = getStorageIds().filter { it != 0L }
        val photos = LinkedHashMap<Long, MtpPhoto>()
        var handleCount = 0
        var namedCount = 0
        for (sid in storages) {
            val handles = getObjectHandles(sid, 0, folderHandle)
                .filter { it != 0L && it != folderHandle }
                .distinct()
            handleCount += handles.size
            for (handle in handles) {
                val name = readObjectName(handle).orEmpty()
                if (name.isBlank()) continue
                namedCount++
                if (isImageName(name)) {
                    photos.putIfAbsent(handle, MtpPhoto(handle = handle, name = name, size = 0L))
                }
            }
        }
        val sorted = photos.values
            .filter { it.isUsablePhoto() }
            .sortedByDescending { it.handle }
        PtpLog.i(TAG, "MTP 文件夹照片: folder=0x%X handles=%d named=%d photos=%d cost=%dms".format(
            folderHandle, handleCount, namedCount, sorted.size, System.currentTimeMillis() - started))
        return sorted
    }

    fun listFolderPhotosFast(folderHandle: Long): List<MtpPhoto> {
        val started = System.currentTimeMillis()
        val r = s.execute(
            PtpConstants.MTP_GET_OBJ_PROP_LIST,
            longArrayOf(folderHandle, 0, MtpObjectProp.OBJECT_FILE_NAME.toLong(), 0, 2),
            null,
            20000,
        )
        if (r.ioFailed) {
            s.resync()
            throw MtpSessionException("读取目录属性 IO 失败：${r.ioError}")
        }
        val photos = LinkedHashMap<Long, MtpPhoto>()
        if (r.ok && r.data.isNotEmpty()) {
            parseMtpPropList(r.data)
                .filter { it.propCode == MtpObjectProp.OBJECT_FILE_NAME && it.dataType == MTP_STRING_TYPE }
                .forEach { rec ->
                    val name = decodeMtpString(rec.raw)
                    if (name.isNotBlank() && isImageName(name)) {
                        photos.putIfAbsent(rec.handle, MtpPhoto(handle = rec.handle, name = name, size = 0L))
                    }
                }
        }
        val sorted = photos.values
            .filter { it.isUsablePhoto() }
            .sortedByDescending { it.handle }
        PtpLog.i(TAG, "MTP 目录补齐: folder=0x%X photos=%d cost=%dms".format(
            folderHandle, sorted.size, System.currentTimeMillis() - started))
        return sorted
    }

    fun readThumbnail(handle: Long): ByteArray? {
        val r = s.execute(PtpConstants.OP_GET_THUMB, longArrayOf(handle), null, 15000)
        if (r.ioFailed) {
            PtpLog.w(TAG, "GetThumb(0x100A) IO 失败: ${r.ioError}")
            s.resync()
            return null
        }
        return if (r.ok && r.data.isNotEmpty()) r.data else null
    }

    fun downloadToFile(handle: Long, expectedSize: Long, target: File): MtpDownloadResult {
        val dir = target.parentFile ?: File(".")
        if (!dir.exists() && !dir.mkdirs()) {
            return MtpDownloadResult(false, "无法创建暂存目录")
        }
        val temp = File(dir, target.name + ".part")
        temp.delete()
        val started = System.currentTimeMillis()
        try {
            val expected = if (expectedSize > 0L) expectedSize else
                singleProp(handle, MtpObjectProp.OBJECT_SIZE)?.let(::decodeMtpU32) ?: 0L
            val fullOk = if (expected <= 0 || expected <= FULL_GET_LIMIT) {
                val r = s.execute(PtpConstants.OP_GET_OBJECT, longArrayOf(handle), null, 120000)
                if (r.ioFailed) s.resync()
                val sizeOk = expected <= 0 || r.data.size.toLong() == expected
                if (r.ok && r.data.isNotEmpty() && sizeOk) {
                    BufferedOutputStream(FileOutputStream(temp)).use { out -> out.write(r.data) }
                    PtpLog.i(TAG, "MTP 下载: GetObject ${r.data.size}B ${System.currentTimeMillis() - started}ms")
                    true
                } else {
                    if (r.ok || r.ioFailed) {
                        PtpLog.w(TAG, "GetObject 未完成: rc=0x${Integer.toHexString(r.response)} " +
                            "bytes=${r.data.size} expect=$expected io=${r.ioError}")
                    }
                    false
                }
            } else {
                false
            }
            if (!fullOk) {
                if (!downloadPartial(handle, expected, temp)) {
                    temp.delete()
                    return MtpDownloadResult(false, "相机未返回完整照片")
                }
                PtpLog.i(TAG, "MTP 下载: GetPartialObject ${temp.length()}B ${System.currentTimeMillis() - started}ms")
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            return MtpDownloadResult(true, file = target)
        } catch (e: Exception) {
            temp.delete()
            PtpLog.w(TAG, "MTP 下载异常: ${e.javaClass.simpleName}")
            return MtpDownloadResult(false, "下载失败：${e.message ?: "未知错误"}")
        }
    }

    private fun downloadPartial(handle: Long, expectedSize: Long, temp: File): Boolean {
        if (expectedSize <= 0) {
            return false
        }
        var offset = 0L
        var retries = 0
        BufferedOutputStream(FileOutputStream(temp)).use { out ->
            while (offset < expectedSize) {
                val want = min(MTP_CHUNK.toLong(), expectedSize - offset).toInt()
                val r = s.execute(
                    PtpConstants.OP_GET_PARTIAL_OBJECT,
                    longArrayOf(handle, offset, want.toLong()),
                    null,
                    60000,
                )
                if (!r.ok || r.data.isEmpty()) {
                    if (r.ioFailed) s.resync()
                    if (retries < 1) {
                        retries++
                        PtpLog.w(TAG, "GetPartialObject 重试 offset=$offset want=$want rc=0x${Integer.toHexString(r.response)} io=${r.ioError}")
                        continue
                    }
                    PtpLog.w(TAG, "GetPartialObject 失败 offset=$offset want=$want rc=0x${Integer.toHexString(r.response)} io=${r.ioError}")
                    return false
                }
                retries = 0
                if (offset + r.data.size > expectedSize) {
                    PtpLog.w(TAG, "GetPartialObject 超长 offset=$offset got=${r.data.size} expect=$expectedSize")
                    return false
                }
                out.write(r.data)
                offset += r.data.size
            }
        }
        return temp.length() == expectedSize
    }

    private fun readObjectName(handle: Long): String? {
        if (!supportsPropValue) return null
        val r = s.execute(
            PtpConstants.MTP_GET_OBJECT_PROP_VALUE,
            longArrayOf(handle, MtpObjectProp.OBJECT_FILE_NAME.toLong()),
            null,
            6000,
        )
        if (r.ioFailed) {
            PtpLog.w(TAG, "0x9803(0xDC07) h=0x%X IO 失败: %s".format(handle, r.ioError))
            s.resync()
            return null
        }
        return if (r.ok && r.data.isNotEmpty()) decodeMtpString(r.data) else null
    }

    fun readPhotoInfo(handle: Long, name: String): MtpPhoto? {
        val r = s.execute(PtpConstants.OP_GET_OBJECT_INFO, longArrayOf(handle), null, 8000)
        if (r.ioFailed) {
            PtpLog.w(TAG, "0x1008 h=0x%X IO 失败: %s".format(handle, r.ioError))
            s.resync()
            throw MtpSessionException("读取对象信息 IO 失败：${r.ioError}")
        }
        val info = if (r.ok && r.data.isNotEmpty()) runCatching { ObjectInfo.parse(r.data) }.getOrNull() else null
        val size = info?.objectCompressedSize?.takeIf { it > 0L }
            ?: singleProp(handle, MtpObjectProp.OBJECT_SIZE)?.let(::decodeMtpU32)
            ?: return null
        val date = info?.captureDate?.takeIf { it.isNotBlank() }
            ?: info?.modificationDate?.takeIf { it.isNotBlank() }
            ?: singleProp(handle, MtpObjectProp.DATE_CREATED)?.let(::decodeMtpString)
            ?: ""
        val width = info?.imagePixWidth?.takeIf { it > 0L }?.toInt()
            ?: singleProp(handle, MtpObjectProp.WIDTH)?.let(::decodeMtpU32)?.toInt() ?: 0
        val height = info?.imagePixHeight?.takeIf { it > 0L }?.toInt()
            ?: singleProp(handle, MtpObjectProp.HEIGHT)?.let(::decodeMtpU32)?.toInt() ?: 0
        return MtpPhoto(
            handle = handle,
            name = name,
            size = size,
            createdAt = date.take(32),
            width = width.coerceAtLeast(0),
            height = height.coerceAtLeast(0),
        )
    }

    private fun singleProp(handle: Long, prop: Int): ByteArray? {
        if (!supportsPropValue) return null
        val r = s.execute(
            PtpConstants.MTP_GET_OBJECT_PROP_VALUE,
            longArrayOf(handle, prop.toLong()),
            null,
            12000,
        )
        if (r.ioFailed) {
            PtpLog.w(TAG, "0x9803 h=0x%X prop=0x%04X IO 失败: %s".format(handle, prop, r.ioError))
            s.resync()
            throw MtpSessionException("读取对象属性 IO 失败：${r.ioError}")
        }
        return if (r.ok && r.data.isNotEmpty()) r.data else null
    }

    private fun getStorageIds(): List<Long> {
        val r = s.execute(PtpConstants.OP_GET_STORAGE_IDS, LongArray(0), null, 12000)
        if (r.ioFailed) {
            s.resync()
            throw MtpSessionException("读取存储卡 IO 失败：${r.ioError}")
        }
        if (!r.ok) throw MtpSessionException("GetStorageIDs 返回 0x${Integer.toHexString(r.response)}")
        return try {
            val rd = ByteReader(r.data)
            val n = rd.u32().toInt().coerceIn(0, 64)
            (0 until n).map { rd.u32() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun getObjectHandles(storageId: Long, format: Int, parent: Long): List<Long> {
        val r = s.execute(
            PtpConstants.OP_GET_OBJECT_HANDLES,
            longArrayOf(storageId, format.toLong(), parent),
            null,
            12000,
        )
        if (r.ioFailed) {
            s.resync()
            throw MtpSessionException("读取目录 IO 失败：${r.ioError}")
        }
        if (!r.ok) return emptyList()
        return try {
            val rd = ByteReader(r.data)
            val n = rd.u32().toInt().coerceIn(0, 10000)
            (0 until n).map { rd.u32() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun MtpPhoto.isUsablePhoto(): Boolean {
        if (isImageName(name)) return true
        if (size <= 0L) return false
        return width > 0 && height > 0
    }
}
