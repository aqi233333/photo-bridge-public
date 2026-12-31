package com.photobridge.engine.gpu

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.model.CubeLut
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.model.LutAsset
import com.photobridge.core.model.LutCodec
import com.photobridge.core.model.PortraitAnalysisAsset
import com.photobridge.core.model.PortraitAnalysisAssetPort
import com.photobridge.core.model.PortraitAnalysisData
import com.photobridge.core.model.PortraitAnalysisIdentity
import com.photobridge.core.model.PortraitAnalysisPacket
import com.photobridge.core.model.PortraitCodec
import com.photobridge.core.model.PortraitFace
import com.photobridge.core.model.PortraitSkinBinding
import com.photobridge.core.model.PortraitSkinParameters
import com.photobridge.core.model.PortraitSkinSpec
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.model.ToneCodec
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import com.photobridge.engine.jpeg.JpegBackend
import com.photobridge.engine.jpeg.PortraitSkinProcessor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@RunWith(AndroidJUnit4::class)
class PortraitChainDeviceTest {
    private lateinit var source: File
    private lateinit var sourceHash: String
    private val opened = mutableListOf<GpuRenderBackend>()
    private val assets = LinkedHashMap<String, CubeLut>()

    private val resolver: (String, String) -> CubeLut = { _, hash ->
        assets[hash] ?: throw IllegalStateException("missing LUT $hash")
    }

    @Before
    fun setUp() {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawRect(0f, 0f, WIDTH.toFloat(), HEIGHT.toFloat(), Paint().apply {
            shader = RadialGradient(
                WIDTH * 0.5f, HEIGHT * 0.55f, WIDTH * 0.45f,
                intArrayOf(Color.rgb(238, 198, 168), Color.rgb(150, 112, 88), Color.rgb(88, 62, 48)),
                floatArrayOf(0f, 0.65f, 1f), Shader.TileMode.CLAMP,
            )
        })
        val blemish = Paint(Paint.ANTI_ALIAS_FLAG)
        var seed = 777
        repeat(46) {
            seed = seed * 1103515245 + 12345
            val x = WIDTH * 0.33f + ((seed ushr 9) % (WIDTH * 0.33f)).toFloat()
            seed = seed * 1103515245 + 12345
            val y = HEIGHT * 0.30f + ((seed ushr 9) % (HEIGHT * 0.40f)).toFloat()
            seed = seed * 1103515245 + 12345
            val radius = WIDTH / 90f + ((seed ushr 8) % (WIDTH / 100)).toFloat()
            blemish.color = if ((seed ushr 4) and 1 == 0) Color.rgb(122, 78, 62) else Color.rgb(140, 96, 76)
            canvas.drawCircle(x, y, radius, blemish)
        }
        val underEye = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(118, 86, 82)
            shader = LinearGradient(
                cx(LEFT_EYE_X), cy(EYE_Y), cx(LEFT_EYE_X), cy(EYE_Y + 48),
                Color.argb(150, 96, 66, 72), Color.argb(0, 96, 66, 72), Shader.TileMode.CLAMP,
            )
        }
        for (eye in doubleArrayOf(LEFT_EYE_X, RIGHT_EYE_X)) {
            canvas.save()
            canvas.translate(cx(eye), cy(EYE_Y + 22))
            canvas.drawCircle(0f, 0f, WIDTH * 0.045f, underEye)
            canvas.restore()
        }
        val sclera = Paint().apply { color = Color.rgb(190, 190, 190) }
        val pupil = Paint().apply { color = Color.rgb(30, 30, 30) }
        for (eye in doubleArrayOf(LEFT_EYE_X, RIGHT_EYE_X)) {
            canvas.drawOval(
                RectF(cx(eye - 28), cy(EYE_Y - 11), cx(eye + 28), cy(EYE_Y + 11)), sclera,
            )
            canvas.drawCircle(cx(eye), cy(EYE_Y), WIDTH * 0.008f, pupil)
        }
        val lips = Paint().apply { color = Color.rgb(150, 70, 70) }
        val mouth = Paint().apply { color = Color.rgb(135, 135, 135) }
        canvas.drawOval(RectF(cx(MOUTH_X - 52), cy(MOUTH_Y - 18), cx(MOUTH_X + 52), cy(MOUTH_Y + 24)), lips)
        canvas.drawOval(RectF(cx(MOUTH_X - 44), cy(MOUTH_Y - 12), cx(MOUTH_X + 44), cy(MOUTH_Y + 18)), mouth)

        source = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "t16-portrait-2k.jpg")
        FileOutputStream(source).use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        bitmap.recycle()
        sourceHash = sha256(source.readBytes())
    }

    @After
    fun tearDown() {
        opened.forEach { it.close() }
        opened.clear()
        source.delete()
    }

    private fun cx(x: Double) = (x / REF_WIDTH * WIDTH).toFloat()

    private fun cy(y: Double) = (y / REF_HEIGHT * HEIGHT).toFloat()

    private fun assetManager(): AssetManager = InstrumentationRegistry.getInstrumentation().targetContext.assets

    private fun faceMesh(): FaceMesh {
        val c = FloatArray(FaceMesh.POINTS * 3)
        for (i in c.indices step 3) {
            c[i] = 0.5f
            c[i + 1] = 0.45f
        }
        FACE_OVAL.forEachIndexed { k, index ->
            val angle = 2.0 * Math.PI * k / FACE_OVAL.size
            c[index * 3] = (0.5 + 0.22 * cos(angle)).toFloat()
            c[index * 3 + 1] = (0.45 + 0.27 * sin(angle)).toFloat()
        }
        fun put(index: Int, x: Double, y: Double) {
            c[index * 3] = (x / REF_WIDTH).toFloat()
            c[index * 3 + 1] = (y / REF_HEIGHT).toFloat()
        }
        put(152, 450.0, 864.0)
        LEFT_EYE.forEachIndexed { k, index ->
            put(index, LEFT_EYE_X + EYE_OFFSETS[k * 2], EYE_Y + EYE_OFFSETS[k * 2 + 1])
        }
        RIGHT_EYE.forEachIndexed { k, index ->
            put(index, RIGHT_EYE_X + EYE_OFFSETS[k * 2], EYE_Y + EYE_OFFSETS[k * 2 + 1])
        }
        MOUTH.forEachIndexed { k, index ->
            put(index, MOUTH_X + MOUTH_OFFSETS[k * 2], MOUTH_Y + MOUTH_OFFSETS[k * 2 + 1])
        }
        put(10, 450.0, 190.0)
        put(129, 410.0, 585.0)
        put(61, 400.0, 660.0)
        put(358, 490.0, 585.0)
        put(291, 500.0, 660.0)
        put(159, LEFT_EYE_X - 40.0, EYE_Y)
        put(386, RIGHT_EYE_X + 40.0, EYE_Y)
        put(105, LEFT_EYE_X - 55.0, EYE_Y - 55.0)
        put(334, RIGHT_EYE_X + 55.0, EYE_Y - 55.0)
        return FaceMesh(c)
    }

    private fun segmentation(): ColorMatchSegmentation {
        val width = 256
        val height = 256
        val classes = ByteArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val dx = (x + 0.5 - 128) / 70.0
                val dy = (y + 0.5 - 128) / 83.0
                classes[y * width + x] = if (dx * dx + dy * dy <= 1.0) 3 else 0
            }
        }
        return ColorMatchSegmentation("dev-portrait-chain-seg-v1", width, height, classes)
    }

    private class Fixture(
        val recipe: RecipeDocument,
        val port: PortraitAnalysisAssetPort,
    )

    private val faceId = UUID.randomUUID().toString()
    private val personId = UUID.randomUUID().toString()

    private val analysisData by lazy {
        PortraitAnalysisData(
            sourceHash,
            PortraitAnalysisIdentity.developHash(RecipeDocument.empty()),
            BASE_PROFILE,
            WIDTH,
            HEIGHT,
            FACE_PROFILE,
            120,
            160,
            listOf(PortraitFace(faceId, faceMesh())),
            segmentation(),
        )
    }
    private val analysisHash by lazy { sha256(PortraitAnalysisPacket.encode(analysisData)) }
    private val port by lazy {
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
                require(expectedHash == analysisHash) { "unexpected analysis hash" }
                return analysisData
            }
        }
    }

    private fun fixture(
        parameters: PortraitSkinParameters,
        extra: RecipeDocument,
    ): Fixture {
        val spec =
            PortraitSkinSpec(
                PortraitAnalysisAsset(UUID.randomUUID().toString(), "t16-portrait-fixture", analysisHash),
                listOf(PortraitSkinBinding(personId, faceId, parameters)),
                enabled = true,
                autoHealVersion = 3,
                wrinkleVersion = 4,
                detailVersion = 4,
            )
        return Fixture(PortraitCodec.update(extra, spec), port)
    }

    private fun parameters() =
        PortraitSkinParameters(
            smooth = 0.55, texture = 0.45, whiten = 0.25, rosy = 0.2, temperature = 0.3,
            unify = 0.5, matte = 0.4, clarity = 0.3, faceAmount = 0.9, neckAmount = 0.7,
            forehead = 0.7, glabella = 0.6, nasolabial = 0.5, eyeWrinkle = 0.6,
            heal = 0.8, healTone = 0.5,
            darkCircle = 0.8, teeth = 0.9, sclera = 0.7, eyeClarity = 0.8,
        )

    private fun extraRecipe(): RecipeDocument {
        val lut = build(17) { r, g, b -> floatArrayOf(1f - r, 1f - g, 1f - b) }
        var document = RecipeDocument.empty()
        document = ToneCodec.update(document, "exposure", 0.08)
        document = ToneCodec.update(document, "contrast", 6.0)
        document = ToneCodec.update(document, "saturation", 1.04)
        val hash = UUID.randomUUID().toString().replace("-", "").repeat(2)
        assets[hash] = lut
        val added = LutCodec.add(document, LutAsset(UUID.randomUUID().toString(), "t16-portrait-lut", hash, lut.size))
        return LutCodec.amount(added, LutCodec.instances(added).last().instanceId, 0.6)
    }

    private fun build(
        n: Int,
        f: (Float, Float, Float) -> FloatArray,
    ): CubeLut {
        val step = 1f / (n - 1)
        val samples = FloatArray(n * n * n * 3)
        var o = 0
        for (bi in 0 until n) {
            for (gi in 0 until n) {
                for (ri in 0 until n) {
                    val rgb = f(ri * step, gi * step, bi * step)
                    samples[o++] = rgb[0]
                    samples[o++] = rgb[1]
                    samples[o++] = rgb[2]
                }
            }
        }
        return CubeLut.fromSamples(n, samples)
    }

    private fun cpuBackend(port: PortraitAnalysisAssetPort) =
        JpegBackend(
            budgetBytes = 1024L * 1024 * 1024,
            resolveLut = resolver,
            processors = listOf(PortraitSkinProcessor(port) { BASE_PROFILE }),
        )

    private fun gpuBackend(
        port: PortraitAnalysisAssetPort,
        config: GpuBackendConfig =
            GpuBackendConfig(
                stageCacheBytes = 768L * 1024 * 1024,
                sourceCacheBytes = 128L * 1024 * 1024,
                gpuBudgetBytes = 1024L * 1024 * 1024,
            ),
    ): GpuRenderBackend {
        val backend =
            GpuRenderBackend(
                cpuFallback = cpuBackend(port),
                resolveLut = resolver,
                assets = port,
                baseProfile = { BASE_PROFILE },
                shaderAssets = assetManager(),
                config = config,
                supportedFaceProfile = FACE_PROFILE,
            )
        opened.add(backend)
        return backend
    }

    private fun request(
        fixture: Fixture,
        maxSide: Int = WIDTH,
    ) = RenderRequest(source, "dev:t16:portrait:$sourceHash", fixture.recipe, maxSide, RenderPurpose.PREVIEW)

    @Test
    fun fullPortraitChainMatchesCpu() {
        val fixture = fixture(parameters(), extraRecipe())
        val req = request(fixture)
        val cpu = cpuBackend(fixture.port).render(req)
        val gpu = gpuBackend(fixture.port)
        val frame = gpu.render(req)
        assertEquals("route ${gpu.lastRoute}", GpuRoute.GPU, gpu.lastRoute)
        assertEquals(cpu.bitmap.width, frame.bitmap.width)
        assertEquals(cpu.bitmap.height, frame.bitmap.height)
        val w = cpu.bitmap.width
        val h = cpu.bitmap.height
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        cpu.bitmap.getPixels(a, 0, w, 0, 0, w, h)
        frame.bitmap.getPixels(b, 0, w, 0, 0, w, h)
        var maxDiff = 0
        var sum = 0L
        for (i in a.indices) {
            for (shift in CHANNELS) {
                val diff = abs(((a[i] ushr shift) and 255) - ((b[i] ushr shift) and 255))
                maxDiff = maxOf(maxDiff, diff)
                sum += diff
            }
        }
        val mean = sum.toDouble() / (a.size * CHANNELS.size)
        println("t16 portrait chain parity: max=$maxDiff mean=$mean")
        assertTrue("portrait chain max $maxDiff exceeds ±10", maxDiff <= 10)
        assertTrue("portrait chain mean $mean exceeds 1.0", mean <= 1.0)
    }

    @Test
    fun fullPortraitChainLatency() {
        val full = fixture(parameters(), extraRecipe())
        val gpu = gpuBackend(full.port)
        fun render(fixture: Fixture): Pair<Long, Bitmap> {
            val req = request(fixture)
            val start = System.nanoTime()
            val frame = gpu.render(req)
            android.opengl.GLES30.glFinish()
            return System.nanoTime() - start to frame.bitmap
        }
        render(full)
        gpu.measureStageChainForTest = true
        render(full)
        gpu.measureStageChainForTest = false
        val first = gpu.lastStageChainNanos

        val toneRecipe = fixture(parameters().copy(healTone = 0.35), full.recipe).recipe
        val changes = LongArray(3) { render(Fixture(toneRecipe, full.port)).first }
        changes.sort()
        val change = changes[1]

        val healRecipe = fixture(parameters().copy(heal = 0.6), full.recipe).recipe
        val healRuns = LongArray(3) { render(Fixture(healRecipe, full.port)).first }
        healRuns.sort()
        val heal = healRuns[1]

        println(
            "T16 bench model=${Build.MODEL} portrait chain 2K first=${first / 1e6}ms " +
                "tone=${change / 1e6}ms heal=${heal / 1e6}ms",
        )
        assertTrue("portrait first ${first / 1e6}ms exceeds 300ms", first <= 300_000_000L)
        assertTrue("portrait tone change ${change / 1e6}ms exceeds 120ms", change <= 120_000_000L)
        assertTrue("portrait heal change ${heal / 1e6}ms exceeds 120ms", heal <= 120_000_000L)
    }

    private companion object {
        const val REF_WIDTH = 900.0
        const val REF_HEIGHT = 1200.0
        const val WIDTH = 2048
        const val HEIGHT = 1536
        const val BASE_PROFILE = "test-base-profile"
        val FACE_PROFILE = PortraitCodec.FOREHEAD_FACE_PROFILE
        val CHANNELS = intArrayOf(0, 8, 16)

        const val LEFT_EYE_X = 342.0
        const val RIGHT_EYE_X = 558.0
        const val EYE_Y = 504.0
        const val MOUTH_X = 450.0
        const val MOUTH_Y = 636.0
        val EYE_OFFSETS =
            doubleArrayOf(-30.0, 0.0, -15.0, -11.0, 6.0, -13.0, 30.0, 0.0, 6.0, 11.0, -15.0, 11.0)
        val MOUTH_OFFSETS =
            doubleArrayOf(-44.0, 0.0, -26.0, -12.0, 0.0, -18.0, 26.0, -12.0, 44.0, 0.0, 26.0, 18.0, 0.0, 24.0, -26.0, 18.0)
        val LEFT_EYE = intArrayOf(33, 160, 158, 133, 153, 144)
        val RIGHT_EYE = intArrayOf(362, 385, 387, 263, 373, 380)
        val MOUTH = intArrayOf(78, 81, 13, 311, 308, 402, 14, 178)
        val FACE_OVAL =
            intArrayOf(
                10, 338, 297, 332, 284, 251, 389, 356, 454, 323, 361, 288,
                397, 365, 379, 378, 400, 377, 152, 148, 176, 149, 150, 136,
                172, 58, 132, 93, 234, 127, 162, 21, 54, 103, 67, 109,
            )

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
