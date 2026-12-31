package com.photobridge.engine.gpu

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.AutoWhiteBalanceSelection
import com.photobridge.core.model.KelvinTintWhitePoint
import com.photobridge.core.model.RawDevelopCodec
import com.photobridge.core.model.RawDevelopSpec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.dcp.DcpDualIlluminant
import com.photobridge.core.model.dcp.DcpKernel
import com.photobridge.core.model.dcp.DcpProfile
import com.photobridge.core.model.dcp.DcpReference
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.RenderLimit
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.core.render.RenderResourceLimit
import com.photobridge.engine.raw.NativeRaw
import com.photobridge.engine.raw.RawBackend
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class NativeRawDeviceTest {
    private lateinit var source: File
    private val opened = mutableListOf<GpuRenderBackend>()
    private lateinit var raw: RawBackend

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "native-raw-a410.dng")
        if (source.length() == 0L) copyAsset("raw/canon-a410-cc0.dng", source)
        raw = RawBackend()
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        source.delete()
    }

    @Test
    fun rawPreviewMatchesCpu() {
        val info = requireNotNull(NativeRaw.probe(source)) { "fixture must probe as RAW" }
        assertTrue("fixture must be a real RAW", info.make.isNotBlank() && info.model.isNotBlank())
        val recipe =
            recipe(
                "exposure" to 0.4,
                "contrast" to 24.0,
                "saturation" to 1.2,
                "vibrance" to 30.0,
                "shadows" to 30.0,
                "highlights" to -20.0,
            )
        val maxSide = 1600
        val request = RenderRequest(source, revision(maxSide), recipe, maxSide, RenderPurpose.PREVIEW)
        val cpu = raw.render(request)
        val gpu = backend()
        val frame = gpu.render(request)
        assertEquals(GpuRoute.GPU, gpu.lastRoute)
        assertEquals(maxSide, maxOf(frame.bitmap.width, frame.bitmap.height))
        assertParity(cpu, frame)
    }

    @Test
    fun gpuOnlyRendersRawFixedOutputAndRefusesGpuErrors() {
        val gpu = GpuRenderBackend(
            cpuFallback = null,
            rawSource = raw,
            resolveLut = null,
            assets = null,
            baseProfile = { raw.profileId },
            shaderAssets = InstrumentationRegistry.getInstrumentation().targetContext.assets,
        ).also { opened += it }
        val request = RenderRequest(source, revision(480), recipe("contrast" to 12.0), 480, RenderPurpose.FIXED_OUTPUT)
        val rendered = gpu.render(request)
        try {
            assertEquals(GpuRoute.GPU, gpu.lastRoute)
            assertEquals(480, maxOf(rendered.bitmap.width, rendered.bitmap.height))
            assertTrue(!rendered.approximate)
        } finally {
            rendered.bitmap.recycle()
        }

        gpu.failNextGpuForTest = GpuFailure(GpuFailure.Code.GL_ERROR, "forced failure")
        try {
            gpu.render(request)
            throw AssertionError("The GPU-only editor must refuse the failed render")
        } catch (limit: RenderLimit) {
            assertEquals("GPU_RENDER_UNAVAILABLE", limit.code)
            assertTrue(limit.cause is GpuFailure)
        }
    }

    @Test
    fun rawCacheSeparatesDevelopSettingsUnderTheSameSourceRevision() {
        val gpu = backend()
        val request = RenderRequest(source, revision(480), RecipeDocument.empty(), 480, RenderPurpose.PREVIEW)
        val brighter = request.copy(recipe = RawDevelopCodec.write(request.recipe, RawDevelopSpec(exposureEv = 0.8)))
        val first = gpu.render(request)
        val second = gpu.render(brighter)
        val cpu = raw.render(brighter)
        val replay = gpu.render(request)
        try {
            assertEquals(GpuRoute.GPU, gpu.lastRoute)
            assertTrue("Changing RAW exposure must invalidate source pixels", !first.bitmap.sameAs(second.bitmap))
            assertParity(cpu, second)
            assertTrue("The original RAW cache entry can still be reused", first.bitmap.sameAs(replay.bitmap))
        } finally {
            listOf(first.bitmap, second.bitmap, cpu.bitmap, replay.bitmap).distinct().forEach(Bitmap::recycle)
        }
    }

    @Test
    fun gpuRejectsRawAdjustmentsForRasterSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val jpeg = File.createTempFile("raster-for-raw-", ".jpg", context.cacheDir)
        val bitmap = Bitmap.createBitmap(48, 36, Bitmap.Config.ARGB_8888)
        try {
            jpeg.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            val recipe = RawDevelopCodec.write(RecipeDocument.empty(), RawDevelopSpec(exposureEv = 0.4))
            val request = RenderRequest(jpeg, "native-raw-invalid-raster", recipe, 48, RenderPurpose.PREVIEW)
            try {
                backend().render(request).bitmap.recycle()
                throw AssertionError("A raster source must not silently ignore an explicit RAW recipe")
            } catch (error: RenderLimit) {
                assertEquals("RECIPE_UNSUPPORTED", error.code)
            }
        } finally {
            bitmap.recycle()
            jpeg.delete()
        }
    }

    @Test
    fun rawHalfSizeGateMatchesCpu() {
        val info = requireNotNull(NativeRaw.probe(source)) { "fixture must probe as RAW" }
        val longest = maxOf(info.width, info.height)
        val halfMaxSide = maxOf(1, longest / 2 - 100)
        val fullMaxSide = longest / 2 + 200
        val gpu = backend()
        for (maxSide in intArrayOf(halfMaxSide, fullMaxSide)) {
            val request = RenderRequest(source, revision(maxSide), RecipeDocument.empty(), maxSide, RenderPurpose.PREVIEW)
            val cpu = raw.render(request)
            val frame = gpu.render(request)
            assertEquals("route at maxSide=$maxSide", GpuRoute.GPU, gpu.lastRoute)
            assertEquals("side at maxSide=$maxSide", maxSide, maxOf(frame.bitmap.width, frame.bitmap.height))
            assertParity(cpu, frame)
        }
    }

    @Test
    fun nativeDcpCompilerMatchesLegacyPixelsAndIlluminantPolicy() {
        val info = requireNotNull(NativeRaw.probe(source))
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        val second = floatArrayOf(0.9f, 0.02f, 0f, 0f, 1f, 0.01f, 0.02f, 0f, 0.95f)
        val profile = DcpProfile(
            profileName = "Native DCP parity",
            cameraModel = info.model,
            copyright = null,
            colorMatrix1 = identity,
            colorMatrix2 = second,
            illuminant1 = 17,
            illuminant2 = 21,
            forwardMatrix1 = null,
            forwardMatrix2 = null,
            hueSatMapDim = intArrayOf(2, 2, 1),
            hueSatMap1 = FloatArray(12) { if (it % 3 == 0) 0f else 1f },
            hueSatMap2 = FloatArray(12) { if (it % 3 == 0) 5f else 1.1f },
            lookTableDim = intArrayOf(2, 2, 1),
            lookTable = FloatArray(12) { if (it % 3 == 0) -2f else 1f },
            toneCurve = floatArrayOf(0.1f, 0.03f, 0.5f, 0.53f, 0.91f, 0.87f),
            baselineExposure = 0.1f,
            baselineOffset = null,
            baselineExposureOffset = 0.2f,
            hueSatMapEncoding = true,
        )
        val ref = DcpReference(
            versionId = "12345678-1234-1234-1234-123456789abc",
            hash = "a".repeat(64),
            name = profile.profileName,
            cameraModel = info.model,
            sourceMake = info.make,
            sourceModel = info.model,
            matrixMix = 0.32,
            matrixMixReason = DcpDualIlluminant.USER,
        )
        var activeProfile = profile
        val backend = RawBackend(resolveDcp = { _, _ -> activeProfile })
        fun native(spec: RawDevelopSpec) =
            backend.decodeSource(
                source, RawDevelopCodec.write(RecipeDocument.empty(), spec), { _, _ -> 320 to 240 },
                { true }, RenderResourceLimit(),
            )

        fun compare(spec: RawDevelopSpec, effectiveMix: Float) {
            val current = native(spec)
            try {
                val legacy = NativeRaw.render(
                    source, current.width, current.height, 768L * 1024 * 1024, spec,
                    DcpKernel(activeProfile, effectiveMix).exportState(), { true },
                )
                try {
                    assertTrue("Native DCP compilation changed RAW output pixels", legacy.sameAs(current))
                } finally {
                    legacy.recycle()
                }
            } finally {
                current.recycle()
            }
        }

        val spec = RawDevelopSpec(exposureEv = 0.15, profile = ref)
        compare(spec, 0.32f)
        activeProfile = profile.copy(forwardMatrix1 = identity, forwardMatrix2 = second)
        compare(spec, 0.32f)
        activeProfile = profile.copy(colorMatrix2 = null, illuminant2 = null, hueSatMap2 = null)
        compare(spec.copy(profile = ref.copy(matrixMixReason = DcpDualIlluminant.FIXED_VALUE)), 0f)
        try {
            native(spec).recycle()
            throw AssertionError("Missing second illuminant must refuse an explicit selection")
        } catch (error: RenderLimit) {
            assertEquals(DcpDualIlluminant.SECOND_ILLUMINANT_MISSING, error.code)
        }

        val bound = spec.copy(profile = ref.copy(matrixMix = 0.0))
        fun refuses(code: String, selected: RawDevelopSpec = bound) {
            try {
                native(selected).recycle()
                throw AssertionError("Expected RAW refusal $code")
            } catch (error: RenderLimit) {
                assertEquals(code, error.code)
            }
        }
        activeProfile = profile.copy(cameraModel = "Unrelated Camera")
        refuses("DCP_CAMERA_BINDING_MISMATCH")
        activeProfile = profile
        refuses("DCP_CAMERA_BINDING_MISMATCH", bound.copy(profile = requireNotNull(bound.profile).copy(sourceMake = "Unrelated Make")))
        activeProfile = profile.copy(colorMatrix1 = FloatArray(12))
        refuses("DCP_FOUR_CHANNEL_UNSUPPORTED")
        activeProfile = profile.copy(colorMatrix1 = FloatArray(8))
        refuses("DCP_MATRIX_SHAPE_UNSUPPORTED")
        activeProfile = profile.copy(hueSatMap1 = profile.hueSatMap1!!.copyOf().apply { this[1] = -0.1f })
        refuses("DCP_INVALID")
    }

    @Test
    fun nativeRecipePreservesDefaultManualAndFrozenAutoPixels() {
        val empty = RecipeDocument.empty()
        val manualRgb = RawDevelopCodec.write(
            empty,
            RawDevelopSpec(exposureEv = 0.75, red = 1.2, green = 0.87, blue = 1.46, lowLight = true),
        )
        val manualKelvin = RawDevelopCodec.withKelvin(empty, kelvin = 2000.0, tint = -0.002)
        val frozen = RawDevelopCodec.withAutoKelvin(
            empty,
            AutoWhiteBalanceSelection(
                KelvinTintWhitePoint(6300.0, 0.003),
                AutoWhiteBalanceSelection.METHOD,
                AutoWhiteBalanceSelection.REASON,
            ),
        )
        for (document in listOf(empty, manualRgb, manualKelvin, frozen)) {
            val spec = RawDevelopCodec.read(document)
            val legacy = NativeRaw.render(source, 320, 240, 768L * 1024 * 1024, spec, null) { true }
            try {
                val native = raw.decodeSource(source, document, { _, _ -> 320 to 240 }, { true }, RenderResourceLimit())
                try {
                    assertTrue("Native recipe changed RAW output pixels: $spec", legacy.sameAs(native))
                } finally {
                    native.recycle()
                }
            } finally {
                legacy.recycle()
            }
        }
    }

    @Test
    fun nativeRecipeRefusesTamperingAndPreservesCancellation() {
        val kelvin = RawDevelopCodec.withKelvin(RecipeDocument.empty(), kelvin = 5200.0, tint = 0.002)
        val tampered = kelvin.canonicalJson.replace(
            Regex(""""gains":\[[^\]]+\]"""),
            """"gains":[1,1,1]""",
        )
        assertTrue(tampered != kelvin.canonicalJson)
        try {
            raw.decodeSource(
                source, RecipeDocument.parse(tampered),
                { _, _ -> throw AssertionError("Invalid RAW recipes must fail before target planning") },
                { true }, RenderResourceLimit(),
            ).recycle()
            throw AssertionError("Expected mismatched fixed gains to be refused")
        } catch (error: IllegalArgumentException) {
            assertEquals("KELVIN_GAINS_NOT_FIXED", error.message)
        }

        try {
            raw.decodeSource(
                source, kelvin,
                { _, _ -> throw AssertionError("Cancelled RAW recipes must not plan") },
                { false }, RenderResourceLimit(),
            ).recycle()
            throw AssertionError("Expected RAW cancellation")
        } catch (_: CancellationException) {
        }

        try {
            raw.decodeSource(source, kelvin, { _, _ -> 320 to 240 }, { true }, RenderResourceLimit(maxPixels = 10)).recycle()
            throw AssertionError("Expected output budget refusal")
        } catch (error: RenderLimit) {
            assertEquals("MEMORY_BUDGET_EXCEEDED", error.code)
        }
        val decoded = raw.decodeSource(source, kelvin, { _, _ -> 320 to 240 }, { true }, RenderResourceLimit())
        assertEquals(320, decoded.width)
        decoded.recycle()
    }

    @Test
    fun lowKelvinRawWhiteBalanceWorksInBothNativeOutputs() {
        val recipe = RawDevelopCodec.withKelvin(RecipeDocument.empty(), kelvin = 2000.0, tint = 0.0)
        val spec = RawDevelopCodec.read(recipe)
        assertTrue("The fixture must exercise the widened RAW gain range", spec.blue > 4.0)
        val bitmap = raw.decodeSource(source, recipe, { _, _ -> 320 to 240 }, { true }, RenderResourceLimit())
        try {
            assertEquals(320, bitmap.width)
            assertEquals(240, bitmap.height)
            val linear = NativeRaw.renderLinear16(source, 320, 240, 768L * 1024 * 1024, spec) { true }
            assertEquals(320 * 240 * 3, linear.samples.size)
            assertTrue("Linear RAW must contain decoded pixels", linear.samples.any { it != 0.toShort() })
        } finally {
            bitmap.recycle()
        }
    }

    private fun backend(): GpuRenderBackend {
        val shaderAssets = InstrumentationRegistry.getInstrumentation().targetContext.assets
        val backend = GpuRenderBackend(raw, null, null, { "" }, shaderAssets, GpuBackendConfig())
        opened.add(backend)
        return backend
    }

    private fun revision(maxSide: Int) = "dev:raw:${source.length()}:$maxSide"

    private fun recipe(vararg entries: Pair<String, Double>): RecipeDocument {
        var document = RecipeDocument.empty()
        entries.forEach { (key, value) -> document = ToneCodec.update(document, key, value) }
        return document
    }

    private fun copyAsset(name: String, target: File) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (assets in listOf(instrumentation.context.assets, instrumentation.targetContext.assets)) {
            val stream = runCatching { assets.open(name) }.getOrNull() ?: continue
            stream.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            return
        }
        throw AssertionError("missing test asset $name")
    }

    private fun assertParity(
        expected: BitmapFrame,
        actual: BitmapFrame,
    ) {
        assertEquals(expected.bitmap.width, actual.bitmap.width)
        assertEquals(expected.bitmap.height, actual.bitmap.height)
        val width = expected.bitmap.width
        val height = expected.bitmap.height
        val a = IntArray(width * height)
        val b = IntArray(width * height)
        expected.bitmap.getPixels(a, 0, width, 0, 0, width, height)
        actual.bitmap.getPixels(b, 0, width, 0, 0, width, height)
        var maxDiff = 0
        var total = 0L
        var worst = -1
        for (index in a.indices) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                val diff = abs(((a[index] ushr shift) and 0xFF) - ((b[index] ushr shift) and 0xFF))
                total += diff
                if (diff > maxDiff) {
                    maxDiff = diff
                    worst = index
                }
            }
        }
        val mean = total.toDouble() / (a.size * 4)
        assertTrue("max channel diff $maxDiff > 1 (pixel $worst)", maxDiff <= 1)
        assertTrue("mean channel diff $mean > 0.5", mean <= 0.5)
    }
}
