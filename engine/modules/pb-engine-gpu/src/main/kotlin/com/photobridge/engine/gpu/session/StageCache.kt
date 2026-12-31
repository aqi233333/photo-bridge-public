package com.photobridge.engine.gpu.session

import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.TexturePool

internal class StageCache(
    private val pool: TexturePool,
    budgetBytes: Long,
) {
    init { require(budgetBytes >= 0) { "Stage cache budget must be non-negative" } }
    private val handle = NativeGpu.createStageCache(pool.nativeHandle(), budgetBytes)
    internal fun nativeHandle(): Long = handle
    val bytes: Long get() = NativeGpu.stageCacheBytes(handle)

    fun lookup(key: StageKey): GlTexture? =
        NativeGpu.lookupStage(handle, key.stageId, key.algorithmVersion, key.digest)
            .takeIf { it != 0L }?.let(pool::texture)

    fun put(key: StageKey, texture: GlTexture, rank: Int): Boolean {
        check(texture.poolHandle == pool.nativeHandle()) { "Cached texture belongs to a different pool" }
        return NativeGpu.putStage(handle, key.stageId, key.algorithmVersion, key.digest, texture.resourceId, rank)
    }

    fun contains(key: StageKey): Boolean = NativeGpu.containsStage(handle, key.stageId, key.algorithmVersion, key.digest)

    fun keys(): Set<StageKey> = NativeGpu.stageCacheKeys(handle).asList().chunked(3)
        .map { StageKey(it[0], it[1], it[2]) }.toSet()

    fun stats(): Stats {
        val hits = HashMap<String, Int>()
        val misses = HashMap<String, Int>()
        NativeGpu.stageCacheStats(handle).asList().chunked(3).forEach { item ->
            val hit = item[1].toLong().toInt()
            val miss = item[2].toLong().toInt()
            if (hit != 0) hits[item[0]] = hit
            if (miss != 0) misses[item[0]] = miss
        }
        return Stats(hits, misses)
    }

    fun resetStats() = NativeGpu.resetStageStats(handle)
    fun clear() = NativeGpu.clearStageCache(handle)

    data class Stats(val hits: Map<String, Int>, val misses: Map<String, Int>)
}
