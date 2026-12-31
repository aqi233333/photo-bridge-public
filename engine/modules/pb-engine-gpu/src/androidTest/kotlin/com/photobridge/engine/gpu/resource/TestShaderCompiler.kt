package com.photobridge.engine.gpu.resource

import android.content.res.AssetManager
import com.photobridge.engine.gpu.GpuFailure
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import java.io.IOException

internal fun interface ShaderSource {
    fun read(name: String): String
}

internal class AssetShaderSource(private val assets: AssetManager) : ShaderSource {
    override fun read(name: String): String =
        try {
            assets.open("shaders/$name").bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            throw GpuFailure(GpuFailure.Code.SHADER_COMPILE, "Missing shader asset shaders/$name", e)
        }
}

internal fun interface ShaderCompiler {
    fun compile(
        baseName: String,
        algorithmVersion: String,
    ): GlProgram
}

internal class GlShaderCompiler(
    private val source: ShaderSource,
    private val vertexShader: String = "fullscreen.vert",
) : ShaderCompiler {
    override fun compile(
        baseName: String,
        algorithmVersion: String,
    ): GlProgram {
        val key = "$baseName@$algorithmVersion"
        val vertexText = load(vertexShader)
        val fragmentText = expand(load("$baseName.glsl"), 0)
        return GlProgram(key, NativeGpu.compileProgram(vertexText, fragmentText, key))
    }

    private fun load(name: String): String =
        try {
            source.read(name)
        } catch (failure: GpuFailure) {
            throw failure
        } catch (t: Throwable) {
            throw GpuFailure(GpuFailure.Code.SHADER_COMPILE, "Cannot read shader $name", t)
        }

    private fun expand(
        text: String,
        depth: Int,
    ): String {
        if (depth > MAX_INCLUDE_DEPTH) throw GpuFailure(GpuFailure.Code.SHADER_COMPILE, "Shader include depth exceeded")
        return INCLUDE.replace(text) { match -> expand(load(match.groupValues[1]), depth + 1) }
    }

    private companion object {
        const val MAX_INCLUDE_DEPTH = 8
        val INCLUDE = Regex("""(?m)^[ \t]*#include[ \t]+"([^"]+)"[ \t]*\r?$""")
    }
}
