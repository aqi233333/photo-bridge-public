package com.photobridge.engine.gpu

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.engine.gpu.nativebridge.NativeGpu
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.StageCache
import com.photobridge.engine.gpu.session.StageKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeResourcesDeviceTest {
    @Test
    fun malformedIndependentStagePacketDoesNotReleaseBorrowedInput() {
        GpuThread.open().use { thread ->
            thread.submit {
                val pool = TexturePool(1024)
                val input = pool.acquire(4, 4, TextureFormat.RGBA8, "borrowed")
                try {
                    org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                        pool.adoptNative(longArrayOf(input.resourceId), "broken", borrowedInput = input)
                    }
                    assertTrue(input.inUse)
                    val output = pool.acquire(4, 4, TextureFormat.RGBA8, "owned")
                    org.junit.Assert.assertThrows(IllegalStateException::class.java) {
                        pool.adoptNative(longArrayOf(output.resourceId), "broken")
                    }
                    assertFalse(output.inUse)
                } finally {
                    pool.release(input)
                    pool.trimTo(0)
                    assertEquals(0L, pool.bytes)
                }
            }
        }
    }

    @Test
    fun assetTextureCacheEvictsLeastRecentlyUsedAndKeepsRecentlyUsedTexture() {
        GpuThread.open().use { thread ->
            thread.submit {
                val rgb = FloatArray(2 * 2 * 2 * 3)
                val first = NativeGpu.createLut("first", 2, rgb)
                repeat(127) { NativeGpu.createLut("lut-$it", 2, rgb) }
                assertEquals(first, NativeGpu.cachedLut("first"))
                NativeGpu.createLut("next", 2, rgb)
                assertEquals(0, NativeGpu.cachedLut("lut-0"))
                assertEquals(first, NativeGpu.cachedLut("first"))
                assertEquals(0, NativeGpu.takeError())
            }
        }
    }

    @Test
    fun nativeAssetProgramsCacheByVersionAndRebuildAfterClear() {
        GpuThread.open().use { thread ->
            thread.submit {
                val programs = ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets)
                val first = programs.get("tone_apply", "native-cache-v1")
                assertSame(first, programs.get("tone_apply", "native-cache-v1"))
                assertNotSame(first, programs.get("tone_apply", "native-cache-v2"))
                assertEquals(2, programs.size)
                programs.clear()
                assertEquals(0, programs.size)
                assertNotSame(first, programs.get("tone_apply", "native-cache-v1"))
                assertEquals(1, programs.size)
                programs.clear()
                assertEquals(0, NativeGpu.takeError())
            }
        }
    }

    @Test
    fun invalidNativeShaderReportsCompilationFailureAndRecovers() {
        GpuThread.open().use { thread ->
            thread.submit {
                try {
                    NativeGpu.compileProgram(
                        "#version 300 es\nvoid main() { gl_Position = vec4(0.0); }",
                        "#version 300 es\nthis is not valid GLSL", "injected-invalid-shader",
                    )
                    fail("Malformed GLSL must fail through the native error contract")
                } catch (failure: GpuFailure) {
                    assertEquals(GpuFailure.Code.SHADER_COMPILE, failure.code)
                    assertTrue(failure.message.orEmpty().contains("injected-invalid-shader"))
                }
                assertEquals(0, NativeGpu.takeError())
                val programs = ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets)
                assertTrue(programs.get("tone_apply", "after-failure").handle != 0)
                programs.clear()
            }
        }
    }

    @Test
    fun budgetFailureAndGlNameReuseDoNotResurrectRetiredDescriptors() {
        GpuThread.open().use { thread ->
            thread.submit {
                val pool = TexturePool(8L * 8 * 4 * 2)
                val first = pool.acquire(8, 8, TextureFormat.RGBA8, "first")
                val held = pool.acquire(8, 8, TextureFormat.RGBA8, "held")
                pool.release(first)
                try {
                    pool.acquire(16, 8, TextureFormat.RGBA8, "too-large-with-held")
                    fail("Borrowed allocations must remain within the pool budget")
                } catch (failure: GpuFailure) {
                    assertEquals(GpuFailure.Code.RESOURCE_BUDGET, failure.code)
                }
                assertFalse(first.inUse)
                assertTrue(held.inUse)
                pool.release(held)
                val wide = pool.acquire(16, 8, TextureFormat.RGBA8, "wide")
                assertNotSame(first, wide)
                assertNotSame(held, wide)
                assertEquals(16, wide.width)
                assertTrue(wide.inUse)
                assertFalse(first.inUse)
                assertFalse(held.inUse)
                pool.clear()
                assertFalse(wide.inUse)
                assertEquals(0L, pool.bytes)
            }
        }
    }

    @Test
    fun cacheMetadataIsSafeOffGlThreadAndTrimRequiresOwnerThread() {
        GpuThread.open().use { thread ->
            val key = StageKeys.of("probe", "v1", "source")
            val (pool, cache, texture) = thread.submit {
                val pool = TexturePool(1024 * 1024)
                val cache = StageCache(pool, 1024 * 1024)
                val texture = pool.acquire(8, 8, TextureFormat.RGBA8, "cached")
                assertTrue(cache.put(key, texture, 0))
                cache.lookup(key)
                Triple(pool, cache, texture)
            }
            assertEquals(256L, cache.bytes)
            assertEquals(setOf(key), cache.keys())
            assertEquals(1, cache.stats().hits["probe"])
            cache.clear()
            assertFalse(texture.inUse)
            try {
                pool.trimTo(0)
                fail("GL deletion must run on the native context owner")
            } catch (failure: GpuFailure) {
                assertEquals(GpuFailure.Code.EGL_INIT, failure.code)
            }
            thread.submit { pool.trimTo(0) }
            assertEquals(0L, pool.bytes)
        }
    }

    @Test
    fun contextLossInvalidatesNativePoolsAndTextureLeases() {
        GpuThread.open().use { thread ->
            val (pool, texture) = thread.submit {
                val pool = TexturePool(1024 * 1024)
                pool to pool.acquire(8, 8, TextureFormat.RGBA8, "old-context")
            }
            thread.simulateContextLoss()
            assertFalse(texture.inUse)
            try {
                pool.bytes
                fail("A stale native pool must be rejected")
            } catch (failure: GpuFailure) {
                assertEquals(GpuFailure.Code.CONTEXT_LOST, failure.code)
            }
            thread.submit {
                val replacement = TexturePool(1024 * 1024)
                val fresh = replacement.acquire(8, 8, TextureFormat.RGBA8, "new-context")
                assertTrue(fresh.inUse)
                assertFalse(texture.inUse)
                replacement.clear()
            }
        }
    }

    @Test
    fun cacheRejectsTextureFromAnotherNativePool() {
        GpuThread.open().use { thread ->
            thread.submit {
                val first = TexturePool(1024 * 1024)
                val second = TexturePool(1024 * 1024)
                val cache = StageCache(first, 1024 * 1024)
                val foreign = second.acquire(8, 8, TextureFormat.RGBA8, "foreign")
                try {
                    cache.put(StageKeys.of("probe", "v1"), foreign, 0)
                    fail("Pool identity must be checked even when local texture IDs collide")
                } catch (_: IllegalStateException) {
                    assertTrue(foreign.inUse)
                    assertEquals(0L, cache.bytes)
                }
                first.clear()
                second.clear()
            }
        }
    }
}
