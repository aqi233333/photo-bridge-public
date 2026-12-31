package com.photobridge.engine.gpu

import android.graphics.Bitmap
import com.photobridge.core.render.RenderLimit
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.opengl.GLES30
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.GeometryFrame
import com.photobridge.core.model.GeometryIdentity
import com.photobridge.core.model.GeometrySpace
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.OrderedWarpField
import com.photobridge.core.model.PersonWarp
import com.photobridge.core.model.PortraitAnalysisAsset
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitAnalysisIdentity
import com.photobridge.core.model.PortraitAnalysisPacket
import com.photobridge.core.model.PortraitFace
import com.photobridge.core.model.PortraitShapeBinding
import com.photobridge.core.model.PortraitShapeCodec
import com.photobridge.core.model.PortraitShapeParameters
import com.photobridge.core.model.PortraitShapeSource
import com.photobridge.core.model.PortraitShapeSpec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.model.ViewportCodec
import com.photobridge.core.model.ViewportSpec
import com.photobridge.core.plan.WarpPlan
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.PreparedGeometryEffect
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.color.PortraitFaceShapeV2
import com.photobridge.engine.color.PortraitWarpGrid
import com.photobridge.engine.gpu.context.GpuThread
import com.photobridge.engine.gpu.resource.ProgramCache
import com.photobridge.engine.gpu.resource.TextureFormat
import com.photobridge.engine.gpu.resource.TexturePool
import com.photobridge.engine.gpu.session.GpuSession
import com.photobridge.engine.gpu.stage.warp.WarpAtlasCache
import com.photobridge.engine.gpu.stage.warp.WarpStage
import com.photobridge.engine.jpeg.JpegBackend
import com.photobridge.engine.jpeg.PortraitShapeProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class WarpDeviceTest {
    private lateinit var source: File
    private val opened = mutableListOf<GpuRenderBackend>()
    private val lutTable: CubeLut by lazy { buildLut(17) }
    private val resolver: (String, String) -> CubeLut = { _, _ -> lutTable }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        source = File(context.cacheDir, "warp-960x1280.jpg")
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawRect(
                0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader =
                        LinearGradient(
                            0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(),
                            intArrayOf(Color.rgb(24, 42, 88), Color.rgb(212, 120, 62), Color.rgb(240, 236, 224)),
                            null,
                            Shader.TileMode.CLAMP,
                        )
                },
            )
            for (i in 0 until 9) {
                drawCircle(
                    (96 + i * 104).toFloat(),
                    (140 + i * 132).toFloat(),
                    34f,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (i % 2 == 0) Color.WHITE else Color.BLACK },
                )
            }
            drawRect(180f, 420f, 780f, 980f, Paint().apply { color = Color.rgb(120, 190, 140) })
        }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it) }
        bitmap.recycle()
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        source.delete()
    }

    @Test
    fun singleFaceWarpMatchesCpu() {
        val fixture = fixture(listOf(faceMesh(0.5, 0.45)), listOf(PortraitShapeParameters(smallFace = 0.9, faceWidth = 0.8)))
        assertParity(fixture, fixture.recipe, maxSide = 0, tolerance = 2)
    }

    @Test
    fun singleFaceWarpAtPreviewScaleMatchesCpu() {
        val fixture = fixture(listOf(faceMesh(0.5, 0.45)), listOf(PortraitShapeParameters(smallFace = 0.9, faceWidth = 0.8)))
        assertParity(fixture, fixture.recipe, maxSide = 640, tolerance = 2)
    }

    @Test
    fun downsampledPreviewCannotBeUsedAsShapeBase() {
        val fixture = fixture(
            listOf(faceMesh(0.5, 0.45)), listOf(PortraitShapeParameters(smallFace = 0.9)),
            baseWidth = WIDTH / 2, baseHeight = HEIGHT / 2,
        )
        val request = RenderRequest(source, fixture.sourceRevision, fixture.recipe, HEIGHT / 2, RenderPurpose.PREVIEW)
        val failure = runCatching { backend(fixture).render(request) }.exceptionOrNull()
        assertEquals("WARP_GEOMETRY_MISMATCH", (failure as? RenderLimit)?.code)
    }

    @Test
    fun twoFacesReversedCompositionMatchesCpu() {
        val fixture =
            fixture(
                listOf(faceMesh(0.32, 0.38), faceMesh(0.68, 0.62)),
                listOf(
                    PortraitShapeParameters(smallFace = 0.8, faceWidth = 0.6),
                    PortraitShapeParameters(smallFace = 0.7, faceWidth = 0.5),
                ),
            )
        assertParity(fixture, fixture.recipe, maxSide = 700, tolerance = 2)
    }

    @Test
    fun warpRunsBeforeLutAndSharpenWithViewportLast() {
        val fixture = fixture(listOf(faceMesh(0.5, 0.45)), listOf(PortraitShapeParameters(smallFace = 0.8, faceWidth = 0.7)))
        var recipe = fixture.recipe
        recipe = ToneCodec.update(recipe, "exposure", 0.2)
        recipe = ToneCodec.update(recipe, "contrast", 18.0)
        recipe = ToneCodec.update(recipe, "sharpen", 40.0)
        val asset = LutAsset(UUID.randomUUID().toString(), "warp-test-17", "b".repeat(64), 17)
        val added = LutCodec.add(recipe, asset)
        recipe = LutCodec.amount(added, LutCodec.instances(added).last().instanceId, 0.8)
        recipe = ViewportCodec.update(recipe, ViewportSpec(turns = 1, flipH = true, left = 0.08, top = 0.1, right = 0.92, bottom = 0.9))
        assertParity(fixture, recipe, maxSide = 700, tolerance = 10)
    }

    @Test
    fun twoKWarpPassStaysWithinBudget() {
        val plan = timingPlan()
        GpuThread.open().use { thread ->
            thread.submit { context ->
                val session =
                    GpuSession(
                        context,
                        TexturePool(96L * 1024 * 1024),
                        ProgramCache.assets(InstrumentationRegistry.getInstrumentation().context.assets),
                    )
                val stage = WarpStage(session.programs, WARP_VERSION, WarpAtlasCache())
                val texture = session.acquire(2048, 1152, TextureFormat.RGBA8, "warp_budget")
                try {
                    repeat(3) { session.release(stage.apply(session, texture, plan) { true }) }
                    GLES30.glFinish()
                    var best = Long.MAX_VALUE
                    repeat(5) {
                        val start = System.nanoTime()
                        val output = stage.apply(session, texture, plan) { true }
                        GLES30.glFinish()
                        best = minOf(best, System.nanoTime() - start)
                        session.release(output)
                    }
                    assertTrue("2K warp pass took $best ns (>= 8ms)", best < 8_000_000L)
                } finally {
                    session.release(texture)
                }
            }
        }
    }

    private class Fixture(
        val recipe: RecipeDocument,
        val port: PortraitAnalysisAssetPort,
        val sourceRevision: String,
    )

    private fun fixture(
        faces: List<FaceMesh>,
        parameters: List<PortraitShapeParameters>,
        baseWidth: Int = WIDTH,
        baseHeight: Int = HEIGHT,
    ): Fixture {
        val sourceHash = sha256(source.readBytes())
        val developHash = PortraitAnalysisIdentity.developHash(RecipeDocument.empty())
        val faceIds = faces.map { UUID.randomUUID().toString() }
        val personIds = faces.map { UUID.randomUUID().toString() }
        val data =
            PortraitAnalysisData(
                sourceHash,
                developHash,
                BASE_PROFILE,
                baseWidth,
                baseHeight,
                FACE_PROFILE,
                120,
                160,
                faceIds.mapIndexed { i, id -> PortraitFace(id, faces[i]) },
                segmentation(),
            )
        val assetHash = sha256(PortraitAnalysisPacket.encode(data))
        val port =
            object : PortraitAnalysisAssetPort {
                override fun install(
                    name: String,
                    data: PortraitAnalysisData,
                    isCurrent: () -> Boolean,
                ): PortraitAnalysisAsset = error("fixture is read-only")

                override fun resolve(
                    versionId: String,
                    expectedHash: String,
                    isCurrent: () -> Boolean,
                ): PortraitAnalysisData {
                    require(expectedHash == assetHash) { "unexpected analysis hash" }
                    return data
                }
            }
        val spec =
            PortraitShapeSpec(
                PortraitAnalysisAsset(UUID.randomUUID().toString(), "warp-fixture", assetHash),
                PortraitShapeSource(sourceHash, developHash, BASE_PROFILE, baseWidth, baseHeight),
                faceIds.mapIndexed { i, faceId -> PortraitShapeBinding(personIds[i], faceId, parameters[i]) },
                legacySkin = false,
                enabled = true,
                algorithmVersion = 2,
            )
        return Fixture(PortraitShapeCodec.update(RecipeDocument.empty(), spec), port, "dev:$sourceHash")
    }

    @Test
    fun allTwelveShapeVersionsMatchCpuGridAndRenderedPixels() {
        val fixture = fixture(listOf(faceMesh(0.5, 0.45)), listOf(PortraitShapeParameters(smallFace = 0.8)))
        val initial = checkNotNull(PortraitShapeCodec.read(fixture.recipe))
        val processor = PortraitShapeProcessor(fixture.port, FACE_PROFILE) { BASE_PROFILE }
        val cpuBackend = JpegBackend(resolveLut = resolver, processors = listOf(processor))
        val builder = com.photobridge.engine.gpu.stage.warp.ShapeWarpBuilder(FACE_PROFILE)
        val gpu = backend(fixture)

        for (version in 1..12) {
            fun amount(since: Int) = if (version >= since) 0.4 else 0.0
            val parameters = PortraitShapeParameters(
                smallFace = amount(1), faceWidth = amount(2), temple = amount(3), cheek = amount(4),
                jaw = amount(5), shortFace = amount(6), vFace = amount(7), chinLength = amount(8),
                chinTuck = amount(9), chinPoint = amount(10), doubleChin = amount(11), jawline = amount(12),
            )
            val spec = PortraitShapeSpec(initial.asset, initial.source,
                initial.bindings.map { it.copy(parameters = parameters) }, algorithmVersion = version)
            val recipe = PortraitShapeCodec.update(RecipeDocument.empty(), spec)
            val request = RenderRequest(source, fixture.sourceRevision, recipe, 320, RenderPurpose.PREVIEW)
            val cpuField = (processor.compile(recipe, request).prepared as PreparedGeometryEffect).grid as OrderedWarpField
            val gpuField = checkNotNull(builder.compile(request, fixture.port, { BASE_PROFILE }) { true }).grid as OrderedWarpField
            val cpuGrid = cpuField.people.single().grid
            val gpuGrid = gpuField.people.single().grid
            assertEquals("v$version dimensions", cpuGrid.columns to cpuGrid.rows, gpuGrid.columns to gpuGrid.rows)
            assertEquals("v$version bounds",
                listOf(cpuGrid.left, cpuGrid.top, cpuGrid.width, cpuGrid.height),
                listOf(gpuGrid.left, gpuGrid.top, gpuGrid.width, gpuGrid.height))
            val cpuNodes = cpuGrid.copyDisplacements()
            val gpuNodes = gpuGrid.copyDisplacements()
            val maxError = cpuNodes.indices.maxOf { abs(cpuNodes[it] - gpuNodes[it]) }
            val differentDoubles = cpuNodes.indices.count { cpuNodes[it].toBits() != gpuNodes[it].toBits() }
            val differentFloats = cpuNodes.indices.count { cpuNodes[it].toFloat().toBits() != gpuNodes[it].toFloat().toBits() }
            assertTrue("v$version max node error $maxError", maxError <= 1e-11)
            val cpuFrame = cpuBackend.render(request)
            try {
                val gpuFrame = gpu.render(request)
                try {
                    assertEquals("v$version route", GpuRoute.GPU, gpu.lastRoute)
                    val pixelError = assertPixelsClose(cpuFrame, gpuFrame, 2)
                    android.util.Log.i("PhotoBridgeWarpParity", "v$version maxNode=$maxError doubleBits=$differentDoubles " +
                        "floatBits=$differentFloats hashEqual=${cpuField.contentHash == gpuField.contentHash} maxChannel=$pixelError")
                } finally {
                    gpuFrame.bitmap.recycle()
                }
            } finally {
                cpuFrame.bitmap.recycle()
            }
        }
    }

    private fun assertParity(
        fixture: Fixture,
        recipe: RecipeDocument,
        maxSide: Int,
        tolerance: Int,
    ) {
        val request = RenderRequest(source, fixture.sourceRevision, recipe, maxSide, RenderPurpose.PREVIEW)
        val cpu =
            JpegBackend(resolveLut = resolver, processors = listOf(PortraitShapeProcessor(fixture.port, FACE_PROFILE) { BASE_PROFILE }))
                .render(request)
        val gpu = backend(fixture)
        val frame = gpu.render(request)
        assertEquals("route", GpuRoute.GPU, gpu.lastRoute)
        assertPixelsClose(cpu, frame, tolerance)
    }

    private fun backend(fixture: Fixture): GpuRenderBackend {
        val cpuFallback =
            JpegBackend(resolveLut = resolver, processors = listOf(PortraitShapeProcessor(fixture.port, FACE_PROFILE) { BASE_PROFILE }))
        val backend =
            GpuRenderBackend(
                cpuFallback = cpuFallback,
                resolveLut = resolver,
                assets = fixture.port,
                baseProfile = { BASE_PROFILE },
                shaderAssets = InstrumentationRegistry.getInstrumentation().targetContext.assets,
                config = GpuBackendConfig(),
                supportedFaceProfile = FACE_PROFILE,
            )
        opened.add(backend)
        return backend
    }

    private fun timingPlan(): WarpPlan {
        val base = GeometryFrame(GeometrySpace.BASE, 2048, 1152)
        val identity = GeometryIdentity("dev:warp:timing", "a".repeat(64), PortraitWarpGrid.VERSION)
        val grids =
            listOf(faceMesh(0.32, 0.4), faceMesh(0.68, 0.6)).map { mesh ->
                PortraitFaceShapeV2.build(base, identity, mesh, PortraitShapeParameters(smallFace = 0.8, faceWidth = 0.6))
            }
        val field =
            OrderedWarpField(
                base,
                base.copy(space = GeometrySpace.EDIT),
                identity.copy(algorithm = OrderedWarpField.VERSION),
                grids.mapIndexed { i, grid -> PersonWarp(UUID.randomUUID().toString(), grid) },
            )
        return WarpPlan(field, PreparedGeometryEffect.ORDERED_PROFILE, base, base.copy(space = GeometrySpace.EDIT))
    }

    private fun segmentation(): ColorMatchSegmentation {
        val width = 256
        val height = 256
        val classes = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = (x + 0.5 - 128) / 70.0
                val dy = (y + 0.5 - 128) / 95.0
                classes[y * width + x] = if (dx * dx + dy * dy <= 1.0) 3 else 0
            }
        }
        return ColorMatchSegmentation("dev-seg-v1", width, height, classes)
    }

    private fun faceMesh(
        cx: Double,
        cy: Double,
        rx: Double = 0.15,
        ry: Double = 0.21,
    ): FaceMesh {
        val c = FloatArray(FaceMesh.POINTS * 3)
        for (i in c.indices step 3) {
            c[i] = cx.toFloat()
            c[i + 1] = cy.toFloat()
        }
        FACE_OVAL.forEachIndexed { k, index ->
            val angle = 2.0 * Math.PI * k / FACE_OVAL.size
            c[index * 3] = (cx + rx * cos(angle)).toFloat()
            c[index * 3 + 1] = (cy + ry * sin(angle)).toFloat()
        }
        fun put(index: Int, x: Double, y: Double) {
            c[index * 3] = x.toFloat()
            c[index * 3 + 1] = y.toFloat()
        }
        put(152, cx, cy + ry * 1.1)
        put(33, cx - 0.08, cy - 0.07)
        put(133, cx - 0.02, cy - 0.07)
        put(362, cx + 0.08, cy - 0.07)
        put(263, cx + 0.02, cy - 0.07)
        put(61, cx - 0.05, cy + 0.10)
        put(291, cx + 0.05, cy + 0.10)
        put(13, cx - 0.01, cy + 0.10)
        put(14, cx + 0.01, cy + 0.10)
        put(1, cx, cy + 0.02)
        put(4, cx, cy + 0.05)
        return FaceMesh(c)
    }

    private fun buildLut(n: Int): CubeLut {
        val step = 1f / (n - 1)
        val samples = FloatArray(n * n * n * 3)
        var o = 0
        for (bi in 0 until n) {
            for (gi in 0 until n) {
                for (ri in 0 until n) {
                    samples[o++] = 1f - (ri * step) * (ri * step)
                    samples[o++] = 0.2f + 0.7f * gi * step
                    samples[o++] = bi * step
                }
            }
        }
        return CubeLut.fromSamples(n, samples)
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun assertPixelsClose(
        expected: BitmapFrame,
        actual: BitmapFrame,
        tolerance: Int,
    ): Int {
        val width = expected.bitmap.width
        val height = expected.bitmap.height
        assertEquals(width, actual.bitmap.width)
        assertEquals(height, actual.bitmap.height)
        val a = IntArray(width * height)
        val b = IntArray(width * height)
        expected.bitmap.getPixels(a, 0, width, 0, 0, width, height)
        actual.bitmap.getPixels(b, 0, width, 0, 0, width, height)
        var maxDiff = 0
        var worst = -1
        for (index in a.indices) {
            for (shift in intArrayOf(0, 8, 16, 24)) {
                val diff = abs(((a[index] ushr shift) and 0xFF) - ((b[index] ushr shift) and 0xFF))
                if (diff > maxDiff) {
                    maxDiff = diff
                    worst = index
                }
            }
        }
        assertTrue("max channel diff $maxDiff > $tolerance (pixel $worst)", maxDiff <= tolerance)
        return maxDiff
    }

    private companion object {
        const val WIDTH = 960
        const val HEIGHT = 1280
        const val FACE_PROFILE = "test-face-profile-478"
        const val BASE_PROFILE = "test-base-profile"
        const val WARP_VERSION = "warp-ordered-single-tap-v1"
        val FACE_OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )
    }
}
