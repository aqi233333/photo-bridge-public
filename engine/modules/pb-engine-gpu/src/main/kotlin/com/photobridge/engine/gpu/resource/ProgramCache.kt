package com.photobridge.engine.gpu.resource

import android.content.res.AssetManager
import com.photobridge.engine.gpu.nativebridge.NativeGpu

internal class GlProgram(val key: String, val handle: Int)

internal class ProgramCache private constructor(
    private val assets: AssetManager?,
    private val compiler: ((String, String) -> GlProgram)?,
) {
    constructor(compiler: (String, String) -> GlProgram) : this(null, compiler)

    private var handle = 0L
    private val descriptors = HashMap<Int, GlProgram>()

    internal fun nativeHandle(): Long {
        if (handle == 0L) handle = NativeGpu.createProgramCache(assets)
        return handle
    }

    fun get(baseName: String, algorithmVersion: String): GlProgram {
        val key = "$baseName@$algorithmVersion"
        val cache = nativeHandle()
        val program = if (assets != null) {
            NativeGpu.obtainAssetProgram(cache, baseName, algorithmVersion)
        } else {
            NativeGpu.lookupProgram(cache, key).takeIf { it != 0 } ?: run {
                val compiled = requireNotNull(compiler).invoke(baseName, algorithmVersion)
                try {
                    NativeGpu.adoptProgram(cache, key, compiled.handle)
                } catch (failure: Throwable) {
                    NativeGpu.deleteProgram(compiled.handle)
                    throw failure
                }
            }
        }
        return descriptors.getOrPut(program) { GlProgram(key, program) }
    }

    val size: Int get() = if (handle == 0L) 0 else NativeGpu.programCacheSize(handle)

    fun clear() {
        if (handle != 0L) NativeGpu.clearProgramCache(handle)
        descriptors.clear()
    }

    companion object {
        fun assets(assets: AssetManager): ProgramCache = ProgramCache(assets, null)
    }
}
