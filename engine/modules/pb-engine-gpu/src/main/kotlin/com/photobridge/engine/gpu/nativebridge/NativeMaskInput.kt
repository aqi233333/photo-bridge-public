package com.photobridge.engine.gpu.nativebridge

import android.graphics.Bitmap
import com.photobridge.engine.color.PortraitSkinMaskWeights

internal class NativeMaskInput(
    @JvmField val token: Long,
    @JvmField val cacheBytes: Long,
    @JvmField val identity: String,
    @JvmField val bitmap: Bitmap,
    @JvmField val classes: ByteArray,
    @JvmField val classWidth: Int,
    @JvmField val classHeight: Int,
    @JvmField val workingBytes: Long,
    @JvmField val testProvider: (() -> PortraitSkinMaskWeights)?,
)
