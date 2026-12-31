package com.photobridge.ptp

import java.util.Locale

class DeviceInfo {
    var standardVersion = 0
    var vendorExtensionId = 0L
    var vendorExtensionVersion = 0
    var vendorExtensionDesc = ""
    var functionalMode = 0
    var operationsSupported = IntArray(0)
    var eventsSupported = IntArray(0)
    var devicePropertiesSupported = IntArray(0)
    var captureFormats = IntArray(0)
    var imageFormats = IntArray(0)
    var manufacturer = ""
    var model = ""
    var deviceVersion = ""
    var serialNumber = ""

    fun supportsOperation(op: Int) = operationsSupported.contains(op)
    fun supportsProperty(prop: Int) = devicePropertiesSupported.contains(prop)

    companion object {
        fun parse(data: ByteArray, consumed: (Int) -> Unit = {}): DeviceInfo {
            val r = ByteReader(data)
            val d = DeviceInfo()
            d.standardVersion = r.u16()
            d.vendorExtensionId = r.u32()
            d.vendorExtensionVersion = r.u16()
            d.vendorExtensionDesc = r.ptpString()
            d.functionalMode = r.u16()
            d.operationsSupported = r.u16Array()
            d.eventsSupported = r.u16Array()
            d.devicePropertiesSupported = r.u16Array()
            d.captureFormats = r.u16Array()
            d.imageFormats = r.u16Array()
            d.manufacturer = r.ptpString()
            d.model = r.ptpString()
            d.deviceVersion = r.ptpString()
            d.serialNumber = r.ptpString()
            consumed(r.offset)
            return d
        }
    }
}

class StorageInfo {
    var storageType = 0
    var filesystemType = 0
    var accessCapability = 0
    var maxCapacity = 0L
    var freeSpaceInBytes = 0L
    var freeSpaceInImages = 0L
    var storageDescription = ""
    var volumeLabel = ""

    companion object {
        fun parse(data: ByteArray): StorageInfo {
            val r = ByteReader(data)
            val s = StorageInfo()
            s.storageType = r.u16()
            s.filesystemType = r.u16()
            s.accessCapability = r.u16()
            s.maxCapacity = r.u64()
            s.freeSpaceInBytes = r.u64()
            s.freeSpaceInImages = r.u32()
            s.storageDescription = r.ptpString()
            s.volumeLabel = r.ptpString()
            return s
        }
    }
}

class ObjectInfo {
    var storageId = 0L
    var objectFormat = 0
    var protectionStatus = 0
    var objectCompressedSize = 0L
    var thumbFormat = 0
    var thumbCompressedSize = 0L
    var thumbPixWidth = 0L
    var thumbPixHeight = 0L
    var imagePixWidth = 0L
    var imagePixHeight = 0L
    var imageBitDepth = 0L
    var parentObject = 0L
    var associationType = 0
    var associationDesc = 0L
    var sequenceNumber = 0L
    var filename = ""
    var captureDate = ""
    var modificationDate = ""

    val isImage: Boolean
        get() {
            when (objectFormat) {
                PtpConstants.OF_JPEG, PtpConstants.OF_TIFF,
                PtpConstants.OF_NEF, PtpConstants.OF_DNG,
                PtpConstants.OF_ARW, PtpConstants.OF_RAW_GENERIC -> return true
            }
            return extFromName() in IMAGE_EXTENSIONS
        }

    val extension: String
        get() = when (objectFormat) {
            PtpConstants.OF_JPEG -> "jpg"
            PtpConstants.OF_TIFF -> "tif"
            PtpConstants.OF_NEF -> "nef"
            PtpConstants.OF_DNG -> "dng"
            PtpConstants.OF_ARW -> "arw"
            else -> extFromName().takeIf { it.isNotEmpty() && it.length <= 5 } ?: "bin"
        }

    private fun extFromName(): String =
        filename.substringAfterLast('.', "").lowercase(Locale.US)

    companion object {
        private val IMAGE_EXTENSIONS = setOf(
            "jpg", "jpeg", "tif", "tiff", "heic", "heif", "hif",
            "arw", "nef", "nrw", "cr2", "cr3", "crw", "raf", "orf",
            "rw2", "pef", "srw", "dng", "3fr", "fff", "x3f", "mos", "mef",
        )

        fun parse(data: ByteArray): ObjectInfo {
            val r = ByteReader(data)
            val o = ObjectInfo()
            o.storageId = r.u32()
            o.objectFormat = r.u16()
            o.protectionStatus = r.u16()
            o.objectCompressedSize = r.u32()
            o.thumbFormat = r.u16()
            o.thumbCompressedSize = r.u32()
            o.thumbPixWidth = r.u32()
            o.thumbPixHeight = r.u32()
            o.imagePixWidth = r.u32()
            o.imagePixHeight = r.u32()
            o.imageBitDepth = r.u32()
            o.parentObject = r.u32()
            o.associationType = r.u16()
            o.associationDesc = r.u32()
            o.sequenceNumber = r.u32()
            o.filename = r.ptpString()
            o.captureDate = r.ptpString()
            o.modificationDate = r.ptpString()
            return o
        }
    }
}
