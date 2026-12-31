package com.photobridge.engine.gpu.nativebridge

import android.graphics.Bitmap
import android.content.res.AssetManager
import java.util.concurrent.FutureTask

internal object NativeGpu {
    @JvmStatic external fun buildWarpGrid(centerX: Double, centerY: Double, faceWidth: Double, faceHeight: Double,
                                          controls: DoubleArray, isCurrent: () -> Boolean): DoubleArray
    fun interface RenderStepAction {
        fun execute(rank: Int, stage: Int, inputIndex: Int)
    }
    fun interface RenderAssetSource {
        fun obtain(lutIndex: Int): Long
    }

    @JvmStatic external fun runRenderSteps(faces: IntArray, lutCount: Int, warp: Boolean, viewport: Boolean,
                                          sharpen: Boolean, isCurrent: () -> Boolean, action: RenderStepAction)
    @JvmStatic external fun runProductionSteps(
        isCurrent: () -> Boolean, cache: Long, programs: Long,
        tone: DoubleArray, sharpenIndex: Int, floatSmall: Boolean, toneVersion: String, sharpenVersion: String,
        source: Bitmap, revision: String, decoder: String, decodeWidth: Int, decodeHeight: Int,
        viewportGeometry: IntArray, viewportCrop: DoubleArray, viewportHasAspect: Boolean,
        lutKeys: Array<String>, lutAmounts: DoubleArray, lutSizes: IntArray,
        warpKeys: Array<String>, warpDimensions: IntArray, warpMetadata: DoubleArray, assets: RenderAssetSource,
        faceKeys: Array<String>, faceCoordinates: Array<FloatArray>, faceAmounts: DoubleArray,
        faceMasks: Array<NativeMaskInput>, blemishMasks: Array<NativeMaskInput>, healVersion: Int, wrinkleVersion: Int,
    ): LongArray
    @JvmStatic external fun createSourceCache(budget: Long): Long
    @JvmStatic external fun destroySourceCache(handle: Long)
    @JvmStatic external fun getSourceBitmap(handle: Long, revision: String, width: Int, height: Int, decoder: String): Bitmap?
    @JvmStatic external fun putSourceBitmap(handle: Long, revision: String, width: Int, height: Int, decoder: String, bitmap: Bitmap, bytes: Long)
    init { System.loadLibrary("photobridge_gpu") }

    @JvmStatic external fun createContext(): Long
    @JvmStatic external fun makeCurrent(handle: Long)
    @JvmStatic external fun destroyContext(handle: Long)
    @JvmStatic external fun capabilities(): Array<String>
    @JvmStatic external fun compileProgram(vertex: String, fragment: String, label: String): Int
    @JvmStatic external fun deleteProgram(program: Int)
    @JvmStatic external fun deleteTexture(texture: Int, framebuffer: Int)
    @JvmStatic external fun initializeSession()
    @JvmStatic external fun draw(
        program: Int, framebuffer: Int, width: Int, height: Int,
        textureNames: Array<String>, textures: IntArray, targets: IntArray,
        uniformNames: Array<String>, types: IntArray, counts: IntArray,
        integers: IntArray, floats: FloatArray,
    )
    @JvmStatic external fun uploadBitmap(texture: Int, bitmap: Bitmap)
    @JvmStatic external fun readBitmap(framebuffer: Int, width: Int, height: Int, isCurrent: () -> Boolean): Bitmap
    @JvmStatic external fun readFloats(framebuffer: Int, width: Int, height: Int, isCurrent: () -> Boolean): FloatArray
    @JvmStatic external fun uploadFloats(texture: Int, width: Int, height: Int, components: Int, data: FloatArray)
    @JvmStatic external fun createFloatTexture(width: Int, height: Int, format: Int, components: Int, data: FloatArray): Int
    @JvmStatic external fun createLut(hash: String, size: Int, rgb: FloatArray): Int
    @JvmStatic external fun linearFilter(texture: Int)
    @JvmStatic external fun takeError(): Int
    @JvmStatic external fun finish()
    @JvmStatic external fun createPool(budget: Long): Long
    @JvmStatic external fun acquireTexture(pool: Long, width: Int, height: Int, format: Int, label: String): LongArray
    @JvmStatic external fun describeTexture(pool: Long, texture: Long): LongArray
    @JvmStatic external fun releaseTexture(pool: Long, texture: Long)
    @JvmStatic external fun textureInUse(pool: Long, texture: Long): Boolean
    @JvmStatic external fun poolBytes(pool: Long): Long
    @JvmStatic external fun trimPool(pool: Long, target: Long): LongArray
    @JvmStatic external fun clearPool(pool: Long)
    @JvmStatic external fun createStageCache(pool: Long, budget: Long): Long
    @JvmStatic external fun lookupStage(cache: Long, stage: String, version: String, digest: String): Long
    @JvmStatic external fun putStage(cache: Long, stage: String, version: String, digest: String, texture: Long, rank: Int): Boolean
    @JvmStatic external fun containsStage(cache: Long, stage: String, version: String, digest: String): Boolean
    @JvmStatic external fun stageCacheBytes(cache: Long): Long
    @JvmStatic external fun stageCacheKeys(cache: Long): Array<String>
    @JvmStatic external fun stageCacheStats(cache: Long): Array<String>
    @JvmStatic external fun resetStageStats(cache: Long)
    @JvmStatic external fun clearStageCache(cache: Long)

    @JvmStatic external fun createProgramCache(assets: AssetManager?): Long
    @JvmStatic external fun lookupProgram(cache: Long, key: String): Int
    @JvmStatic external fun adoptProgram(cache: Long, key: String, program: Int): Int
    @JvmStatic external fun obtainAssetProgram(cache: Long, base: String, version: String): Int
    @JvmStatic external fun programCacheSize(cache: Long): Int
    @JvmStatic external fun clearProgramCache(cache: Long)

    @JvmStatic external fun cachedLut(hash: String): Int
    @JvmStatic external fun cachedWarpAtlas(hash: String): Int
    @JvmStatic external fun createWarpAtlas(hash: String, columns: IntArray, rows: IntArray, values: Array<DoubleArray>): Int

    @JvmStatic external fun createToneTable(parameters: DoubleArray): Int
    @JvmStatic external fun createHslTable(parameters: DoubleArray): IntArray
    @JvmStatic external fun planDehaze(framebuffer: Int, width: Int, height: Int, strength: Double, isCurrent: () -> Boolean): FloatArray?
    @JvmStatic external fun repairBlemish(
        pixels: IntArray, roiWidth: Int, roiHeight: Int, roiX: Int, roiY: Int, imageWidth: Int, imageHeight: Int,
        skin: FloatArray, protectLow: BooleanArray, candidates: IntArray, strength: Double, faceWidth: Double,
        corrected: Boolean, isCurrent: () -> Boolean,
    ): IntArray

    @JvmStatic external fun wrinkleRoi(xyz: FloatArray, width: Int, height: Int, regions: IntArray, version: Int, isCurrent: () -> Boolean): IntArray?
    @JvmStatic external fun repairWrinkle(
        pixels: IntArray, roiWidth: Int, roiHeight: Int, roiX: Int, roiY: Int, imageWidth: Int, imageHeight: Int,
        skin: FloatArray, protect: FloatArray, xyz: FloatArray, regions: IntArray, amounts: DoubleArray,
        faceAmount: Double, isCurrent: () -> Boolean,
    )
    @JvmStatic external fun resampleSkinMask(weights: FloatArray, maskWidth: Int, maskHeight: Int, roiX: Int, roiY: Int, roiWidth: Int, roiHeight: Int, imageWidth: Int, imageHeight: Int): FloatArray
    @JvmStatic external fun roiLandmarks(xyz: FloatArray, roiX: Int, roiY: Int, roiWidth: Int, roiHeight: Int, imageWidth: Int, imageHeight: Int): FloatArray

    @JvmStatic external fun blemishCandidates(framebuffer: Int, width: Int, height: Int, offsetX: Int, offsetY: Int, isCurrent: () -> Boolean): DoubleArray

    @JvmStatic external fun executeToneChain(pool: Long, programs: Long, source: Long, tone: DoubleArray,
                                            version: String, floatSmall: Boolean, isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeUsm(pool: Long, programs: Long, source: Long, sharpen: Double,
                                      version: String, isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeLut(pool: Long, programs: Long, source: Long, table: Int, size: Int,
                                      amount: Double, version: String, isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeViewport(pool: Long, programs: Long, source: Long, baseWidth: Int, baseHeight: Int,
                                           width: Int, height: Int, turns: Int, flipH: Boolean, flipV: Boolean,
                                           crop: DoubleArray, version: String, isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeWarp(pool: Long, programs: Long, source: Long, atlas: Int, baseWidth: Int, baseHeight: Int,
                                       metadata: DoubleArray, version: String, isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeProtection(pool: Long, programs: Long, roiX: Int, roiY: Int, width: Int, height: Int,
                                             imageWidth: Int, imageHeight: Int, coordinates: FloatArray, version: String,
                                             isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeSourceUpload(pool: Long, programs: Long, bitmap: Bitmap, label: String,
                                               version: String, isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeBlemish(pool: Long, programs: Long, cache: Long, source: Long, coordinates: FloatArray,
                                          amounts: DoubleArray, identity: String, upstream: String, rank: Int, healVersion: Int,
                                          precise: Boolean, version: String, mask: NativeMaskInput,
                                          isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun lastBlemishCandidates(pool: Long): DoubleArray
    @JvmStatic external fun executeWrinkle(pool: Long, programs: Long, cache: Long, source: Long, coordinates: FloatArray,
                                          amounts: DoubleArray, identity: String, upstream: String, rank: Int, regionVersion: Int,
                                          version: String, mask: NativeMaskInput,
                                          isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeSkin(pool: Long, programs: Long, cache: Long, source: Long, coordinates: FloatArray,
                                       amounts: DoubleArray, identity: String, upstream: String, faceId: String, rank: Int,
                                       version: String, mask: NativeMaskInput,
                                       isCurrent: () -> Boolean): LongArray
    @JvmStatic external fun executeDetails(pool: Long, programs: Long, cache: Long, source: Long, coordinates: FloatArray,
                                          amounts: DoubleArray, identity: String, upstream: String, faceId: String, rank: Int,
                                          version: String, mask: NativeMaskInput,
                                          isCurrent: () -> Boolean): LongArray

    @JvmStatic external fun buildSkinMask(
        bitmap: Bitmap, xyz: FloatArray, classes: ByteArray, classWidth: Int, classHeight: Int,
        budget: Long, isCurrent: () -> Boolean,
    ): com.photobridge.engine.color.PortraitSkinMaskWeights
    @JvmStatic external fun cachedMaskWeights(input: NativeMaskInput, xyz: FloatArray,
                                              isCurrent: () -> Boolean): com.photobridge.engine.color.PortraitSkinMaskWeights

    @JvmStatic external fun createWorker(): Long
    @JvmStatic external fun postFuture(worker: Long, future: FutureTask<*>): Boolean
    @JvmStatic external fun workerIsCurrent(worker: Long): Boolean
    @JvmStatic external fun closeWorker(worker: Long, timeoutMillis: Long): Boolean

}
