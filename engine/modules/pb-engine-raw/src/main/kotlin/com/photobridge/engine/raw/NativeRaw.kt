package com.photobridge.engine.raw

import android.graphics.Bitmap
import com.photobridge.core.model.JsonObject
import com.photobridge.core.model.PipelineLimits
import com.photobridge.core.model.RawDevelopSpec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.dcp.DcpKernel
import com.photobridge.core.model.dcp.DcpProfile
import com.photobridge.core.render.ImageWorkAdmission
import com.photobridge.core.render.RenderLimit
import java.io.File
import java.util.concurrent.CancellationException

fun interface RawProgress {
    fun current(): Boolean
}

internal interface RawRecipeCallbacks : RawProgress {
    fun resolveProfile(version: String, hash: String): RawDcpInput?
    fun size(width: Int, height: Int): Long
    fun allocate(width: Int, height: Int): Bitmap
    fun fail(code: String, message: String)
}

data class RawInfo(
    val width: Int,
    val height: Int,
    val rawWidth: Int,
    val rawHeight: Int,
    val orientation: Int,
    val make: String,
    val model: String,
    val version: String,
)

class LinearRgb16(
    val width: Int,
    val height: Int,
    val samples: ShortArray,
    val colorSpace: String = "linear-sRGB-D65",
) {
    fun ushort(
        pixel: Int,
        channel: Int,
    ): Int = samples[pixel * 3 + channel].toInt() and 0xFFFF
}

object NativeRaw {
    init {
        System.loadLibrary("photobridge_raw")
    }

    private external fun probeNative(path: String): Array<String>?

    private external fun renderNative(
        path: String,
        bitmap: Bitmap,
        budget: Long,
        ev: Double,
        red: Double,
        green: Double,
        blue: Double,
        lowLight: Boolean,
        dcp: FloatArray?,
        progress: RawProgress,
    ): Int

    private external fun rawSourceIdentityNative(revision: String, schema: Int, developNode: String?): String

    fun sourceIdentity(revision: String, recipe: RecipeDocument): String =
        rawSourceIdentityNative(
            revision, recipe.schema, (recipe.root["develop"] as? JsonObject)?.get("raw")?.canonical(),
        )

    private external fun renderRecipeNative(
        path: String,
        schema: Int,
        developNode: String?,
        budget: Long,
        maxPixels: Long,
        callbacks: RawRecipeCallbacks,
    ): Bitmap?

    private external fun validateNative(
        path: String,
        budget: Long,
        progress: RawProgress,
    ): Int

    private external fun renderLinearNative(
        path: String,
        out: ShortArray,
        width: Int,
        height: Int,
        budget: Long,
        red: Double,
        green: Double,
        blue: Double,
        cameraRgb: Boolean,
        progress: RawProgress,
    ): Int

    fun probe(file: File): RawInfo? {
        val values = probeNative(file.absolutePath) ?: return null
        return RawInfo(
            values[0].toInt(),
            values[1].toInt(),
            values[2].toInt(),
            values[3].toInt(),
            values[4].toInt(),
            values[5],
            values[6],
            values[7],
        )
    }

    fun validatedHeader(
        file: File,
        budget: Long = 768L * 1024 * 1024,
        isCurrent: () -> Boolean = { true },
    ): RawInfo? = ImageWorkAdmission.run(isCurrent) { validatedHeaderAdmitted(file, budget, isCurrent) }

    private fun validatedHeaderAdmitted(
        file: File,
        budget: Long,
        isCurrent: () -> Boolean,
    ): RawInfo? {
        val info = probe(file) ?: return null
        when (validateNative(file.absolutePath, budget, RawProgress(isCurrent))) {
            0 -> return info
            1 -> throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "RAW validation exceeds native memory budget")
            2 -> throw CancellationException()
            else -> throw RenderLimit("RAW_INVALID", "RAW sensor payload is incomplete or corrupt")
        }
    }

    fun renderLinear16(
        file: File,
        width: Int,
        height: Int,
        budget: Long,
        spec: RawDevelopSpec,
        cameraRgb: Boolean = false,
        isCurrent: () -> Boolean,
    ): LinearRgb16 {
        require(width > 0 && height > 0 && budget > 0)
        require(!spec.lowLight) { "LINEAR_JNI_UNSUPPORTED_SPEC" }
        val out = ShortArray(width * height * 3)
        return ImageWorkAdmission.run(isCurrent) {
            when (
                val code =
                    renderLinearNative(
                        file.absolutePath,
                        out,
                        width,
                        height,
                        budget,
                        spec.red,
                        spec.green,
                        spec.blue,
                        cameraRgb,
                        RawProgress(isCurrent),
                    )
            ) {
                0 -> {
                    if (!isCurrent()) throw CancellationException()
                    LinearRgb16(width, height, out)
                }
                1 -> throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "RAW linear decode exceeds native memory budget")
                2 -> throw CancellationException()
                -11 -> throw RenderLimit("PRECISION_SIZE_UNSUPPORTED", "linear output array is too small")
                else -> throw RenderLimit("RAW_DECODE_FAILED", "LibRaw linear decode failed ($code)")
            }
        }
    }

    fun render(
        file: File,
        width: Int,
        height: Int,
        budget: Long,
        isCurrent: () -> Boolean,
    ) = render(file, width, height, budget, RawDevelopSpec(), null, isCurrent)

    fun render(
        file: File,
        width: Int,
        height: Int,
        budget: Long,
        spec: RawDevelopSpec,
        state: DcpKernel.State?,
        isCurrent: () -> Boolean,
    ): Bitmap = ImageWorkAdmission.run(isCurrent) { renderAdmitted(file, width, height, budget, spec, state, isCurrent) }

    internal fun renderRecipe(
        file: File,
        schema: Int,
        developNode: String?,
        budget: Long,
        maxPixels: Long,
        target: (Int, Int) -> Pair<Int, Int>,
        resolver: ((String, String) -> DcpProfile)?,
        isCurrent: () -> Boolean,
    ): Bitmap = ImageWorkAdmission.run(isCurrent) {
        var allocated: Bitmap? = null
        val callbacks =
            object : RawRecipeCallbacks {
                override fun current() = isCurrent()

                override fun resolveProfile(version: String, hash: String): RawDcpInput? =
                    try {
                        resolver?.invoke(version, hash)?.let(::RawDcpInput)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (unavailable: Exception) {
                        null
                    }

                override fun size(width: Int, height: Int): Long {
                    val (w, h) = target(width, height)
                    return (w.toLong() shl 32) or (h.toLong() and 0xffffffffL)
                }

                override fun allocate(width: Int, height: Int): Bitmap =
                    Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { allocated = it }

                override fun fail(code: String, message: String) {
                    when (code) {
                        "RAW_CANCELLED" -> throw CancellationException()
                        "RAW_RECIPE_INVALID", "RAW_SIZE_INVALID" -> throw IllegalArgumentException(message)
                        else -> throw RenderLimit(code, message)
                    }
                }
            }
        try {
            val output = renderRecipeNative(file.absolutePath, schema, developNode, budget, maxPixels, callbacks)
                ?: error("Native RAW renderer returned no image or error")
            if (!isCurrent()) throw CancellationException()
            allocated = null
            output
        } finally {
            allocated?.recycle()
        }
    }

    private fun renderAdmitted(
        file: File,
        width: Int,
        height: Int,
        budget: Long,
        spec: RawDevelopSpec,
        state: DcpKernel.State?,
        isCurrent: () -> Boolean,
    ): Bitmap {
        require(width > 0 && height > 0 && budget > 0)
        require((spec.profile != null) == (state != null)) { "An explicit DCP requires profile data" }
        if (width.toLong() * height > PipelineLimits.MAX_PIXELS ||
            width.toLong() * height * 4 > budget
        ) {
            throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "RAW output bitmap exceeds budget")
        }
        if (!isCurrent()) throw CancellationException()
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            when (
                val result =
                    renderNative(
                        file.absolutePath,
                        output,
                        budget,
                        spec.exposureEv,
                        spec.red,
                        spec.green,
                        spec.blue,
                        spec.lowLight,
                        state?.let {
                            DcpPacket.encode(it)
                        },
                        RawProgress(isCurrent),
                    )
            ) {
                0 -> {
                    if (!isCurrent()) throw CancellationException()
                    return output
                }
                1 -> throw RenderLimit("MEMORY_BUDGET_EXCEEDED", "RAW development exceeds native working memory budget")
                2 -> throw CancellationException()
                else -> throw RenderLimit("RAW_DECODE_FAILED", "LibRaw development failed ($result)")
            }
        } catch (t: Throwable) {
            output.recycle()
            throw t
        }
    }
}
