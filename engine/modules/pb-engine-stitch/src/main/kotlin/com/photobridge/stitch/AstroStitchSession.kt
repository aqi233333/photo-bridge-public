package com.photobridge.stitch

import android.graphics.Bitmap
import com.photobridge.stitch.nativebridge.nativeAddAstro
import com.photobridge.stitch.nativebridge.nativeAddBitmap
import com.photobridge.stitch.nativebridge.nativeCloseAstro
import com.photobridge.stitch.nativebridge.nativeFinishAstro
import com.photobridge.stitch.nativebridge.nativeOpenAstro
import java.io.File
import java.util.concurrent.atomic.AtomicLong

class AstroStitchSession(
    cacheDirectory: File,
    config: StitchConfig,
    maxScratchBytes: Long = 2L * 1024 * 1024 * 1024,
) : AutoCloseable {
    init {
        require(config.mode.isAstronomy) { "An astronomy mode is required" }
    }

    private val session = StitchFileSession(cacheDirectory, config, maxScratchBytes)

    fun addFrame(frame: StitchFrame) = session.addFrame(frame)

    fun finish(
        progress: ((String, Double) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): StitchResult = session.finishInMemory(progress, isCancelled)

    fun finishToPng(
        output: File,
        progress: ((String, Double) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): StitchDiagnostics = session.finishToPng(output, progress, isCancelled)

    override fun close() = session.close()
}

class StitchFileSession(
    cacheDirectory: File,
    config: StitchConfig,
    maxScratchBytes: Long = 2L * 1024 * 1024 * 1024,
) : AutoCloseable {
    private val id: AtomicLong

    init {
        require(maxScratchBytes > 0)
        val handle = nativeOpenAstro(
            cacheDirectory.absolutePath,
            config.mode.nativeId,
            config.exposureBlend.nativeId,
            config.astroBlend.nativeId,
            config.maxFrames,
            config.workingLongEdge,
            config.featherFraction,
            config.featherMinPx,
            config.fillArgb,
            config.maxOutputPixels,
            maxScratchBytes,
            config.useGpu,
            config.requireGpu,
            config.gpuMinOutputPixels,
            NativeBridge.alignInts(config.align),
            NativeBridge.alignDoubles(config.align),
        )
        if (handle == 0L) throw StitchException("STITCH_SCRATCH_IO_FAILED", "Could not open stitch scratch storage")
        id = AtomicLong(handle)
    }

    fun addFrame(frame: StitchFrame) {
        NativeBridge.throwIfError(nativeAddAstro(id.get(), frame.width, frame.height, frame.argb))
    }

    fun addBitmap(bitmap: Bitmap, isCancelled: (() -> Boolean)? = null) {
        NativeBridge.throwIfError(nativeAddBitmap(id.get(), bitmap, 0, 0, NativeBridge.callbacks(null, isCancelled)))
    }

    fun addRegions(width: Int, height: Int, source: RegionPixels, isCancelled: () -> Boolean) {
        require(width > 0 && height > 0)
        NativeBridge.throwIfError(nativeAddBitmap(id.get(), source, width, height, NativeBridge.callbacks(null, isCancelled)))
    }

    internal fun finishInMemory(
        progress: ((String, Double) -> Unit)?,
        isCancelled: (() -> Boolean)?,
    ): StitchResult = NativeBridge.stitch(nativeFinishAstro(id.get(), null, NativeBridge.callbacks(progress, isCancelled)))

    fun finishToJpeg(output: File, isCancelled: (() -> Boolean)? = null): StitchDiagnostics {
        require(output.extension == "jpg")
        return NativeBridge.diagnostics(nativeFinishAstro(
            id.get(), output.absolutePath.toByteArray(), NativeBridge.callbacks(null, isCancelled),
        ))
    }

    fun finishToPng(
        output: File,
        progress: ((String, Double) -> Unit)? = null,
        isCancelled: (() -> Boolean)? = null,
    ): StitchDiagnostics = NativeBridge.diagnostics(nativeFinishAstro(
        id.get(), output.absolutePath.toByteArray(), NativeBridge.callbacks(progress, isCancelled),
    ))

    override fun close() {
        val handle = id.getAndSet(0)
        if (handle != 0L) nativeCloseAstro(handle)
    }
}

interface RegionPixels {
    fun getPixels(dst: IntArray, offset: Int, stride: Int, x: Int, y: Int, width: Int, height: Int)
}
