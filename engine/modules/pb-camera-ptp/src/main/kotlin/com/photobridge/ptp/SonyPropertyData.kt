package com.photobridge.ptp

internal fun parseSonyPropertyData(data: ByteArray, extended: Boolean): Map<Int, SonyCamera.PropRecord> {
    val reader = ByteReader(data)
    val count = reader.u64()
    if (count !in 0..4096) throw ByteReader.Underrun("无效的 Sony 属性数：$count")
    val records = HashMap<Int, SonyCamera.PropRecord>(count.toInt())
    repeat(count.toInt()) {
        val code = reader.u16()
        val type = reader.u16()
        val access = reader.u8()
        val visibility = reader.u8()
        val width = when (type) {
            in 1..8 -> 1 shl ((type - 1) / 2)
            0xFFFF -> 0
            else -> throw ByteReader.Underrun("未知 Sony 属性数据类型：$type")
        }
        fun readValue(): Long {
            if (width == 0) {
                reader.skip(reader.u8() * 2)
                return 0L
            }
            var value = 0L
            repeat(width) { value = value or (reader.u8().toLong() shl (8 * it)) }
            if (type % 2 == 0 || width == 8) return value
            val shift = 64 - width * 8
            return (value shl shift) shr shift
        }
        fun readEnum(): List<Long> {
            val size = reader.u16()
            if (size > 1024) throw ByteReader.Underrun("无效的 Sony 枚举数：$size")
            return List(size) { readValue() }
        }
        readValue()
        val current = readValue()
        var range = emptyList<Long>()
        var values = emptyList<Long>()
        when (val form = reader.u8()) {
            0 -> Unit
            1 -> range = List(3) { readValue() }
            2 -> {
                values = readEnum()
                if (extended && reader.remaining >= 2 && ByteReader(data, reader.offset).u16() < 0x200) {
                    readEnum()
                }
            }
            else -> throw ByteReader.Underrun("未知 Sony 属性约束：$form")
        }
        if (width != 0) records[code] = SonyCamera.PropRecord(code, type, current, access, visibility, values, range)
    }
    if (reader.remaining != 0) throw ByteReader.Underrun("Sony 属性表剩余 ${reader.remaining} 字节")
    return records
}
