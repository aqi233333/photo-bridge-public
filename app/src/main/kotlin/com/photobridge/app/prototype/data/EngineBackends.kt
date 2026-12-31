package com.photobridge.app.prototype.data

import android.app.ActivityManager
import android.content.Context
import android.content.res.AssetManager
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.dcp.DcpProfile
import com.photobridge.core.render.EffectProcessor
import com.photobridge.engine.gpu.GpuBackendConfig
import com.photobridge.engine.gpu.GpuRenderBackend
import com.photobridge.engine.jpeg.JpegBackend
import com.photobridge.engine.jpeg.PortraitShapeProcessor
import com.photobridge.engine.jpeg.PortraitSkinProcessor
import com.photobridge.engine.raw.RawBackend

class EngineBackends(
    private val assets: PortraitAnalysisAssetPort,
    private val resolveLut: (String, String) -> CubeLut,
    private val budgetBytes: Long = minOf(256L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 2),
    private val gpuConfig: GpuBackendConfig? = null,
    private val shaderAssets: AssetManager? = null,
    private val resolveDcp: ((String, String) -> DcpProfile)? = null,
) {
    val jpeg: JpegBackend by lazy {
        JpegBackend(
            budgetBytes = budgetBytes,
            resolveLut = { id, hash -> resolveLut(id, hash) },
            processors = processors { jpeg.profileId },
        )
    }

    val raw: RawBackend by lazy {
        RawBackend(
            budgetBytes = budgetBytes,
            nativeBudget = budgetBytes,
            resolveLut = { id, hash -> resolveLut(id, hash) },
            processors = processors { raw.profileId },
            resolveDcp = resolveDcp,
        )
    }

    val gpu: GpuRenderBackend? by lazy {
        val config = gpuConfig ?: return@lazy null
        val shaderManager = shaderAssets ?: return@lazy null
        GpuRenderBackend(
            cpuFallback = null,
            rawSource = raw,
            resolveLut = { id, hash -> resolveLut(id, hash) },
            assets = assets,
            baseProfile = { jpeg.profileId },
            shaderAssets = shaderManager,
            config = config,
            supportedFaceProfile = PortraitCodec.FOREHEAD_FACE_PROFILE,
        )
    }

    private fun processors(profile: () -> String): List<EffectProcessor> =
        listOf(
            PortraitSkinProcessor(assets, profile),
            PortraitShapeProcessor(assets, PortraitCodec.FOREHEAD_FACE_PROFILE, profile),
        )

    companion object {
        private const val MB = 1024L * 1024

        private const val MAX_GPU_WORKING_SIDE = 32768

        fun workingBudgetFor(context: Context): Long {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
            return maxOf(256 * MB, info.totalMem / 3)
        }

        fun gpuConfigFor(context: Context): GpuBackendConfig {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val info = ActivityManager.MemoryInfo().also(am::getMemoryInfo)
            val gib = info.totalMem / (1024.0 * 1024 * 1024)
            return when {
                gib >= 12 -> GpuBackendConfig(
                    maxWorkingSide = MAX_GPU_WORKING_SIDE,
                    stageCacheBytes = 1024 * MB,
                    sourceCacheBytes = 192 * MB,
                    gpuBudgetBytes = workingBudgetFor(context),
                )
                gib >= 8 -> GpuBackendConfig(
                    maxWorkingSide = MAX_GPU_WORKING_SIDE,
                    stageCacheBytes = 768 * MB,
                    sourceCacheBytes = 128 * MB,
                    gpuBudgetBytes = workingBudgetFor(context),
                )
                gib >= 6 -> GpuBackendConfig(
                    maxWorkingSide = MAX_GPU_WORKING_SIDE,
                    stageCacheBytes = 512 * MB,
                    sourceCacheBytes = 96 * MB,
                    gpuBudgetBytes = workingBudgetFor(context),
                )
                else -> GpuBackendConfig(
                    maxWorkingSide = MAX_GPU_WORKING_SIDE,
                    stageCacheBytes = 256 * MB,
                    sourceCacheBytes = 64 * MB,
                    gpuBudgetBytes = workingBudgetFor(context),
                )
            }
        }
    }
}
