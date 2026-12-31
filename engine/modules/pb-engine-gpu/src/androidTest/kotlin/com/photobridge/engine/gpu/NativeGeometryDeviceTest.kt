package com.photobridge.engine.gpu

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.*
import com.photobridge.core.plan.RenderPlan
import com.photobridge.core.plan.ViewportGeometry
import com.photobridge.core.plan.WarpPlan
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.readback.Readback
import com.photobridge.engine.gpu.reference.LegacyLutStage
import com.photobridge.engine.gpu.reference.LegacyViewportStage
import com.photobridge.engine.gpu.reference.LegacyWarpStage
import com.photobridge.engine.gpu.resource.GlTexture
import com.photobridge.engine.gpu.resource.LutTextureCache
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.source.SourceUpload
import com.photobridge.engine.gpu.stage.lut.LutStage
import com.photobridge.engine.gpu.stage.viewport.ViewportStage
import com.photobridge.engine.gpu.stage.warp.WarpAtlasCache
import com.photobridge.engine.gpu.stage.warp.WarpStage
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class NativeGeometryDeviceTest {
    @Test fun allViewportOrientationsAndCropsMatchLegacyExactly() = onGpu { session, source ->
        val recipe = RecipeDocument.empty()
        val request = RenderRequest(File("unused-native-geometry.jpg"), "dev:geometry", recipe, 128, RenderPurpose.PREVIEW)
        for (turns in 0..3) for (flipH in listOf(false, true)) for (flipV in listOf(false, true)) {
            for (bounds in listOf(doubleArrayOf(0.0, 0.0, 1.0, 1.0), doubleArrayOf(.29, .13, .88, .91))) {
                val spec = ViewportSpec(turns, flipH, flipV, bounds[0], bounds[1], bounds[2], bounds[3])
                val plan = RenderPlan(request, ToneCodec.read(recipe), emptyList(), spec,
                    ViewportGeometry(274, 182, source.width, source.height, 83, 65), null, null, "native-geometry-test")
                exact(session,
                    LegacyViewportStage.apply(session, session.programs, "viewport-parity", source, plan),
                    ViewportStage.apply(session, session.programs, "viewport-parity", source, plan))
            }
        }
    }

    @Test fun orderedWarpMetadataMatchesLegacyExactly() = onGpu { session, source ->
        val base = GeometryFrame(GeometrySpace.BASE, 274, 182)
        val edit = base.copy(space = GeometrySpace.EDIT)
        val identity = GeometryIdentity("dev:geometry", "a".repeat(64), DisplacementGrid.VERSION)
        val data = DoubleArray(3 * 3 * 2)
        data[8] = 3.25; data[9] = -1.75
        val grid = DisplacementGrid(base, edit, identity, 10.0, 5.0, 240.0, 170.0, 3, 3, data)
        val grid2 = DisplacementGrid(base, edit, identity, 30.0, 15.0, 200.0, 150.0, 3, 3, DoubleArray(data.size) { -data[it] * .3 })
        val field = OrderedWarpField(base, edit, identity.copy(algorithm = OrderedWarpField.VERSION), listOf(
            PersonWarp("00000000-0000-0000-0000-000000000001", grid), PersonWarp("00000000-0000-0000-0000-000000000002", grid2)))
        val plan = WarpPlan(field, "test-profile", base, edit)
        val atlas = WarpAtlasCache()
        exact(session,
            LegacyWarpStage(session.programs, "warp-parity", atlas).apply(session, source, plan) { true },
            WarpStage(session.programs, "warp-parity", atlas).apply(session, source, plan) { true })
    }

    @Test fun lutAmountsAndZeroAmountKeepLegacyBehavior() = onGpu { session, source ->
        val size = 17
        val table = CubeLut.fromSamples(size, FloatArray(size * size * size * 3) { i ->
            val node = i / 3
            when (i % 3) { 0 -> (node % size).toFloat() / (size - 1); 1 -> ((node / size) % size).toFloat() / (size - 1); else -> (node / (size * size)).toFloat() / (size - 1) } * .85f + .05f
        })
        val cache = LutTextureCache()
        val native = LutStage(session.programs, "lut-parity", cache)
        val legacy = LegacyLutStage(session.programs, "lut-parity", cache)
        for (amount in listOf(.1, .55, 1.0)) {
            val instance = LutInstance("test-instance", "test-version", "b".repeat(64), amount, true)
            exact(session, legacy.apply(session, source, instance, table), native.apply(session, source, instance, table))
        }
        assertSame(source, native.apply(session, source, LutInstance("test", "test", "b".repeat(64), 0.0, true), table))
    }

    private fun exact(session: GpuSession, expected: GlTexture, actual: GlTexture) {
        val a = Readback.toImmutableBitmap(session, expected) { true }
        val b = Readback.toImmutableBitmap(session, actual) { true }
        try {
            fun pixels(bitmap: Bitmap) = IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height) }
            assertArrayEquals(pixels(a), pixels(b))
        } finally { a.recycle(); b.recycle(); session.release(expected); session.release(actual) }
    }

    private fun onGpu(block: (GpuSession, GlTexture) -> Unit) {
        GpuThread.open().use { gpu -> gpu.submit { context ->
            val session = GpuSession(context, TexturePool(64L * 1024 * 1024), ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets))
            val bitmap = Bitmap.createBitmap(137, 91, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(137 * 91) { i -> ((if (i % 11 == 0) 96 else 255) shl 24) or
                (((i * 17) and 255) shl 16) or (((i * 7) and 255) shl 8) or ((i * 3) and 255) }
            bitmap.setPixels(pixels, 0, 137, 0, 0, 137, 91)
            val source = SourceUpload.upload(session, bitmap)
            try { block(session, source) } finally { session.release(source); session.pool.clear(); bitmap.recycle() }
        } }
    }
}
