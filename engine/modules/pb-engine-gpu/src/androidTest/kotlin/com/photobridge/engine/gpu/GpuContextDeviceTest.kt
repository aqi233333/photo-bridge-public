package com.photobridge.engine.gpu

import android.content.res.AssetManager
import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.resource.GlShaderCompiler
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.ShaderSource
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class GpuContextDeviceTest {
    @Test
    fun createsContextCompilesShaderAndRendersOnePixel() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        GpuThread.open().use { thread ->
            val pixel =
                thread.submit { context ->
                    assertTrue("GLES >= 3.0", context.capabilities.glesVersion >= 30)
                    assertTrue("max texture size >= 2048", context.capabilities.maxTextureSize >= 2048)
                    assertTrue("renderer is reported", context.capabilities.renderer.isNotEmpty())
                    val session = GpuSession(context, TexturePool(16L * 1024 * 1024), ProgramCache(compiler(assets)::compile))
                    val target = session.acquire(1, 1, TextureFormat.RGBA8, "probe")
                    session.pass(session.programs.get("probe", "test-v1"), target)
                    readRgba8(target)
                }
            val smooth = pixel[0].toInt() and 0xFF
            assertTrue("sstep01(0.5) ≈ 128, got $smooth", abs(smooth - 128) <= 1)
            assertTrue("luma709(1,1,1) = 255, got ${pixel[1].toInt() and 0xFF}", pixel[1].toInt() and 0xFF == 255)
            assertTrue("blue = 0", pixel[2].toInt() and 0xFF == 0)
            assertTrue("alpha = 255", pixel[3].toInt() and 0xFF == 255)
        }
    }

    @Test
    fun recoversAfterContextLoss() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        GpuThread.open().use { thread ->
            val generationBefore = thread.submit { it.generation }
            thread.simulateContextLoss()
            val generationAfter = thread.submit { it.generation }
            assertTrue("generation increments after loss", generationAfter == generationBefore + 1)

            val pixel =
                thread.submit { context ->
                    val session = GpuSession(context, TexturePool(4L * 1024 * 1024), ProgramCache(compiler(assets)::compile))
                    val target = session.acquire(1, 1, TextureFormat.RGBA8, "recovered")
                    session.pass(session.programs.get("probe", "test-v1"), target)
                    readRgba8(target)
                }
            assertTrue("render works after recovery", pixel[1].toInt() and 0xFF == 255)
        }
    }

    @Test
    fun recoversWhenBindingAnExistingContextReportsLoss() {
        var failNextBind = true
        GpuThread.open { context ->
            if (failNextBind) {
                failNextBind = false
                throw GpuFailure(GpuFailure.Code.CONTEXT_LOST, "Injected EGL binding failure")
            }
            context.makeCurrent()
        }.use { thread ->
            try {
                thread.submit { error("Task must not run after a failed bind") }
            } catch (failure: GpuFailure) {
                assertEquals(GpuFailure.Code.CONTEXT_LOST, failure.code)
            }
            thread.submit { context ->
                assertEquals(1, context.generation)
                assertTrue(context.capabilities.glesVersion >= 30)
            }
        }
    }

    private fun compiler(assets: AssetManager): GlShaderCompiler =
        GlShaderCompiler(
            object : ShaderSource {
                override fun read(name: String): String =
                    if (name == "probe.glsl") {
                        PROBE_FRAGMENT
                    } else {
                        assets.open("shaders/$name").bufferedReader().use { it.readText() }
                    }
            },
        )

    private fun readRgba8(texture: GlTexture): ByteArray {
        val buffer = ByteBuffer.allocateDirect(4).order(ByteOrder.nativeOrder())
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, texture.framebuffer)
        GLES30.glReadPixels(0, 0, 1, 1, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buffer)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        return ByteArray(4).also { buffer.get(it) }
    }

    private companion object {
        val PROBE_FRAGMENT =
            """
            #version 300 es
            precision highp float;
            precision highp sampler2D;
            precision highp sampler3D;
            out vec4 fragColor;
            #include "common.glsl"
            void main() {
                float smoothValue = sstep01(0.5);
                float white = luma709(vec3(1.0));
                fragColor = vec4(smoothValue, white, 0.0, 1.0);
            }
            """.trimIndent()
    }
}
