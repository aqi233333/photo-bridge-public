package com.photobridge.stitch

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class StitchInstrumentedTest {

    private val block = 30

    @Test
    fun jniCpuStitchTranslatesSyntheticFrames() {
        val scene = syntheticScene(1000, 800, seed = 7)
        val frameA = crop(scene, 1000, x = 200, y = 150, w = 600, h = 450)
        val frameB = crop(scene, 1000, x = 260, y = 150, w = 600, h = 450)
        val frames = listOf(
            StitchFrame(600, 450, frameA),
            StitchFrame(600, 450, frameB),
        )

        val result = StitchEngine.stitch(frames, StitchConfig(useGpu = false, workingLongEdge = 1024))

        assertEquals("cpu", result.diagnostics.backend)
        val pair = result.diagnostics.pairs.single()
        assertTrue("pair must be trusted: $pair", pair.trusted)
        val relative = result.diagnostics.transforms[1]
        assertEquals("dx", 60.0, relative.tx, 1.0)
        assertEquals("dy", 0.0, relative.ty, 1.0)
        assertEquals(660.0, result.diagnostics.canvas.width.toDouble(), 2.0)
        assertEquals(450.0, result.diagnostics.canvas.height.toDouble(), 2.0)

        val image = result.image
        val offsetX = Math.round(result.diagnostics.canvas.offsetX).toInt()
        val offsetY = Math.round(result.diagnostics.canvas.offsetY).toInt()
        var worst = 0
        var blocks = 0
        var y0 = 0
        while (y0 + block <= image.height - block) {
            var x0 = 0
            while (x0 + block <= image.width - block) {
                val got = blockMean(image.argb, image.width, x0, y0, block)
                val want = blockMean(
                    scene, 1000,
                    x0 - offsetX + 200, y0 - offsetY + 150, block,
                )
                for (c in 0..2) {
                    worst = maxOf(worst, abs(got[c] - want[c]))
                }
                blocks++
                x0 += block
            }
            y0 += block
        }
        Log.i("StitchTest", "cpu block worst=$worst blocks=$blocks tx=${"%.3f".format(relative.tx)} ty=${"%.3f".format(relative.ty)} ms=${"%.1f".format(result.diagnostics.totalMs)}")
        assertTrue("blocks compared: $blocks", blocks >= 100)
        assertTrue("worst block-mean channel diff $worst", worst <= 8)
    }

    @Test
    fun stitchOutputsOriginalResolution() {
        val scene = syntheticScene(1600, 1200, seed = 17)
        val frames = listOf(
            StitchFrame(800, 600, crop(scene, 1600, x = 200, y = 200, w = 800, h = 600)),
            StitchFrame(800, 600, crop(scene, 1600, x = 260, y = 200, w = 800, h = 600)),
        )
        val result = StitchEngine.stitch(
            frames,
            StitchConfig(useGpu = false, workingLongEdge = 400),
        )

        val diagnostics = result.diagnostics
        assertEquals(400, diagnostics.workingWidth)
        assertEquals(300, diagnostics.workingHeight)
        assertEquals(60.0, diagnostics.transforms[1].tx, 2.0)
        assertEquals(860.0, diagnostics.canvas.width.toDouble(), 2.0)
        assertEquals(600.0, diagnostics.canvas.height.toDouble(), 2.0)
        assertEquals(diagnostics.canvas.width, result.image.width)
        assertEquals(diagnostics.canvas.height, result.image.height)

        val offsetX = Math.round(diagnostics.canvas.offsetX).toInt()
        val offsetY = Math.round(diagnostics.canvas.offsetY).toInt()
        var worst = 0
        var x0 = 0
        while (x0 + block <= result.image.width - block) {
            var y0 = 0
            while (y0 + block <= result.image.height - block) {
                val got = blockMean(result.image.argb, result.image.width, x0, y0, block)
                val want = blockMean(
                    scene, 1600,
                    x0 - offsetX + 200, y0 - offsetY + 200, block,
                )
                for (c in 0..2) worst = maxOf(worst, abs(got[c] - want[c]))
                y0 += block
            }
            x0 += block
        }
        Log.i(
            "StitchTest",
            "full-res canvas=${result.image.width}x${result.image.height} " +
                "working=${diagnostics.workingWidth}x${diagnostics.workingHeight} " +
                "tx=${"%.3f".format(diagnostics.transforms[1].tx)} worst=$worst",
        )
        assertTrue("full-res block worst $worst", worst <= 8)
    }

    @Test
    fun gpuTiledCompositeMatchesCpu() {
        val scene = syntheticScene(1600, 1200, seed = 23)
        val frames = listOf(
            StitchFrame(900, 700, crop(scene, 1600, x = 100, y = 150, w = 900, h = 700)),
            StitchFrame(900, 700, crop(scene, 1600, x = 760, y = 150, w = 900, h = 700)),
        )
        val config = StitchConfig(useGpu = true, workingLongEdge = 1024)

        val cpu = StitchEngine.stitch(frames, StitchConfig(useGpu = false, workingLongEdge = 1024))
        StitchEngine.stitch(frames, config)
        val gpu = StitchEngine.stitch(frames, config)

        if (gpu.diagnostics.backend != "gpu") {
            fail("GPU compositor not used: ${gpu.diagnostics.fallbackReason}")
        }
        assertTrue("canvas must span multiple tiles: ${gpu.image.width}", gpu.image.width > 1024)
        assertEquals(cpu.image.width, gpu.image.width)
        assertEquals(cpu.image.height, gpu.image.height)

        val n = cpu.image.width * cpu.image.height
        var sum = 0.0
        var over8 = 0
        for (i in 0 until n) {
            val a = cpu.image.argb[i]
            val b = gpu.image.argb[i]
            var d = 0
            for (shift in intArrayOf(16, 8, 0)) {
                d += abs(((a ushr shift) and 0xFF) - ((b ushr shift) and 0xFF))
            }
            sum += d
            if (d > 3 * 8) over8++
        }
        val mean = sum / (3.0 * n)
        val outOfRange = over8.toDouble() / n
        Log.i(
            "StitchTest",
            "tiled gpu-vs-cpu mean=${"%.3f".format(mean)} " +
                "over8=${"%.2f".format(outOfRange * 100)}%% " +
                "canvas=${gpu.image.width}x${gpu.image.height}",
        )
        assertTrue("mean abs diff $mean", mean <= 3.0)
        assertTrue("fraction over 8: $outOfRange", outOfRange <= 0.10)
    }

    @Test
    fun gpuCompositeMatchesCpu() {
        val scene = syntheticScene(1000, 800, seed = 11)
        val frames = listOf(
            StitchFrame(600, 450, crop(scene, 1000, x = 200, y = 150, w = 600, h = 450)),
            StitchFrame(600, 450, crop(scene, 1000, x = 260, y = 150, w = 600, h = 450)),
        )
        val config = StitchConfig(useGpu = true, workingLongEdge = 1024)

        val cpu = StitchEngine.stitch(frames, StitchConfig(useGpu = false, workingLongEdge = 1024))
        StitchEngine.stitch(frames, config)
        val gpu = StitchEngine.stitch(frames, config)

        if (gpu.diagnostics.backend != "gpu") {
            fail("GPU compositor not used: ${gpu.diagnostics.fallbackReason}")
        }
        assertEquals(cpu.image.width, gpu.image.width)
        assertEquals(cpu.image.height, gpu.image.height)

        val n = cpu.image.width * cpu.image.height
        var sum = 0.0
        var over8 = 0
        for (i in 0 until n) {
            val a = cpu.image.argb[i]
            val b = gpu.image.argb[i]
            var d = 0
            for (shift in intArrayOf(16, 8, 0)) {
                d += abs(((a ushr shift) and 0xFF) - ((b ushr shift) and 0xFF))
            }
            sum += d
            if (d > 3 * 8) over8++
        }
        val mean = sum / (3.0 * n)
        val outOfRange = over8.toDouble() / n
        Log.i("StitchTest", "gpu-vs-cpu mean=${"%.3f".format(mean)} over8=${"%.2f".format(outOfRange * 100)}%% cpuMs=${"%.1f".format(cpu.diagnostics.totalMs)} gpuMs=${"%.1f".format(gpu.diagnostics.totalMs)}")
        assertTrue("mean abs diff $mean", mean <= 3.0)
        assertTrue("mean $mean fraction over 8: $outOfRange", outOfRange <= 0.10)
    }

    @Test
    fun nativeGpuCancellationAndCallbackFailureAllowNextRender() {
        val scene = syntheticScene(1000, 800, seed = 11)
        val frames = listOf(
            StitchFrame(600, 450, crop(scene, 1000, x = 200, y = 150, w = 600, h = 450)),
            StitchFrame(600, 450, crop(scene, 1000, x = 260, y = 150, w = 600, h = 450)),
        )
        var cancelled = false
        try {
            StitchEngine.stitch(
                frames,
                progress = { stage, _ ->
                    if (stage == "gpu") cancelled = true
                    if (stage == "composite") fail("Cancellation reached CPU fallback")
                },
                isCancelled = { cancelled },
            )
            fail("Expected GPU cancellation")
        } catch (error: StitchException) {
            assertEquals("STITCH_CANCELLED", error.code)
            assertTrue("GPU progress was never reached", cancelled)
        }

        val callbackError = IllegalStateException("progress callback failed")
        try {
            StitchEngine.stitch(frames, progress = { stage, _ ->
                if (stage == "gpu") throw callbackError
                if (stage == "composite") fail("Callback exception reached CPU fallback")
            })
            fail("Expected original callback exception")
        } catch (error: IllegalStateException) {
            assertTrue("JNI replaced the callback exception", error === callbackError)
        }

        val recovered = StitchEngine.stitch(frames)
        assertEquals(recovered.diagnostics.fallbackReason, "gpu", recovered.diagnostics.backend)
        val forcedCpu = StitchEngine.stitch(frames, StitchConfig(gpuMinOutputPixels = Long.MAX_VALUE, requireGpu = false))
        assertEquals("cpu", forcedCpu.diagnostics.backend)
        assertTrue(forcedCpu.diagnostics.fallbackReason.orEmpty().contains("below gpuMinOutputPixels"))
        assertEquals(recovered.image.width, forcedCpu.image.width)
        assertEquals(recovered.image.height, forcedCpu.image.height)
    }

    @Test
    fun gpuOnlyCompositesFourModesAndRefusesUnavailableGpu() {
        val scene = syntheticScene(1000, 800, seed = 11)
        val frames = listOf(
            StitchFrame(600, 450, crop(scene, 1000, x = 200, y = 150, w = 600, h = 450)),
            StitchFrame(600, 450, crop(scene, 1000, x = 260, y = 150, w = 600, h = 450)),
        )
        val panorama = StitchEngine.stitch(frames, StitchConfig(requireGpu = true))
        assertEquals("gpu", panorama.diagnostics.backend)
        assertTrue(panorama.image.width > frames.first().width)
        val burst = listOf(stackFixture(260, 200), stackFixture(260, 200, dx = 0.38, dy = -0.31))
        for (mode in listOf(StitchMode.MULTI_EXPOSURE, StitchMode.FOCUS_STACK, StitchMode.PIXEL_SHIFT)) {
            val composite = StitchEngine.stitch(burst, StitchConfig(mode = mode, workingLongEdge = 192, requireGpu = true))
            assertEquals(mode.name, "gpu", composite.diagnostics.backend)
            assertEquals(260, composite.image.width)
        }
        try {
            StitchEngine.stitch(frames, StitchConfig(gpuMinOutputPixels = Long.MAX_VALUE, requireGpu = true))
            throw AssertionError("GPU-only stitch must refuse the same request")
        } catch (error: StitchException) {
            assertEquals("STITCH_GPU_UNAVAILABLE", error.code)
        }
    }

    @Test
    fun fileSessionMatchesGpuPixelsForFourModesAndCancelsBeforePublishing() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val scene = syntheticScene(1740, 800, seed = 11)
        val panorama = listOf(180, 430).map { x ->
            StitchFrame(1150, 490, crop(scene, 1740, x, 150, 1150, 490))
        }
        val burst = listOf(stackFixture(260, 200), stackFixture(260, 200, dx = 0.38, dy = -0.31))
        for (mode in listOf(StitchMode.PANORAMA, StitchMode.MULTI_EXPOSURE, StitchMode.FOCUS_STACK, StitchMode.PIXEL_SHIFT)) {
            val frames = if (mode == StitchMode.PANORAMA) panorama else burst
            val config = StitchConfig(mode = mode, workingLongEdge = if (mode == StitchMode.PANORAMA) 1024 else 192)
            val expected = StitchEngine.stitch(frames, config)
            val file = File.createTempFile("stitch-tile-", ".png", cache)
            try {
                StitchFileSession(cache, config).use { session ->
                    for (frame in frames) {
                        val bitmap = Bitmap.createBitmap(frame.argb, frame.width, frame.height, Bitmap.Config.ARGB_8888)
                        try {
                            session.addBitmap(bitmap)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                    val actual = session.finishToPng(file)
                    assertEquals("gpu", actual.backend)
                    assertEquals(expected.diagnostics.canvas, actual.canvas)
                }
                val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path))
                try {
                    val pixels = IntArray(bitmap.width * bitmap.height)
                    bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    assertTrue(mode.name, pixels.contentEquals(expected.image.argb))
                } finally {
                    bitmap.recycle()
                }
            } finally {
                file.delete()
            }
        }

        val target = File.createTempFile("stitch-cancel-", ".png", cache)
        try {
            target.writeText("existing")
            StitchFileSession(cache, StitchConfig()).use { session ->
                panorama.forEach(session::addFrame)
                var cancelled = false
                try {
                    session.finishToPng(target, progress = { stage, _ -> if (stage == "encode") cancelled = true },
                        isCancelled = { cancelled })
                    fail("PNG encoding must cancel")
                } catch (failure: StitchException) {
                    assertEquals("STITCH_CANCELLED", failure.code)
                }
                assertEquals("existing", target.readText())
                assertEquals("gpu", session.finishToPng(target).backend)
            }
        } finally {
            target.delete()
        }
    }

    @Test
    @androidx.test.filters.LargeTest
    fun fileSessionProducesPanoramaBeyond32Megapixels() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val sceneWidth = 1600
        val proxy = syntheticScene(sceneWidth, 1220, seed = 28)
        val width = 5200
        val height = 5200
        val file = File.createTempFile("large-stitch-tile-", ".png", cache)
        val diagnostic: StitchDiagnostics
        try {
            StitchFileSession(cache, StitchConfig(maxOutputPixels = 42_000_000)).use { session ->
                for (offset in listOf(60, 410)) {
                    val pixels = IntArray(width * height)
                    for (y in 0 until height) {
                        val sourceRow = (y / 5 + 80) * sceneWidth + offset
                        for (x in 0 until width) pixels[y * width + x] = proxy[sourceRow + x / 5]
                    }
                    session.addFrame(StitchFrame(width, height, pixels))
                }
                diagnostic = session.finishToPng(file)
            }
            assertEquals("gpu", diagnostic.backend)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            val count = bounds.outWidth.toLong() * bounds.outHeight
            assertTrue("PNG is only ${bounds.outWidth} × ${bounds.outHeight}", count > 32_000_000)
            assertEquals(diagnostic.canvas.width, bounds.outWidth)
            assertEquals(diagnostic.canvas.height, bounds.outHeight)
            Log.i("StitchTileTest", "large PNG ${bounds.outWidth}x${bounds.outHeight}, $count pixels, ${file.length()} bytes; ${diagnostic.totalMs} ms")
        } finally {
            file.delete()
        }
    }

    @Test
    fun referenceCropModesMatchCpuAndKeepKnownSubpixelMotion() {
        val w = 260
        val h = 200
        val shiftX = 0.38
        val shiftY = -0.31
        val truth = stackFixture(w, h)
        val shifts = listOf(0.0 to 0.0, shiftX to shiftY, -0.32 to 0.3, 0.12 to 0.39)
        val burst = shifts.mapIndexed { i, (dx, dy) -> stackFixture(w, h, dx = dx, dy = dy, noiseSeed = 41 + 35 * i) }
        val denoised = verifyStack(burst, StitchMode.PIXEL_SHIFT, 1.4)
        val referenceIndex = requireNotNull(denoised.diagnostics.canvas.referenceIndex)
        val (refX, refY) = shifts[referenceIndex]
        for ((i, transform) in denoised.diagnostics.transforms.withIndex()) {
            val (dx, dy) = shifts[i]
            val centerX = transform.mapX(w * 0.5, h * 0.5)
            val centerY = transform.mapY(w * 0.5, h * 0.5)
            assertEquals(dx - refX, centerX - w * 0.5, 0.13)
            assertEquals(dy - refY, centerY - h * 0.5, 0.13)
        }
        assertTrue(denoised.diagnostics.pairs.all { it.refinementRms!! <= 0.2 })
        val clean = stackFixture(w, h, dx = refX, dy = refY)
        val remainingNoise = kotlin.math.sqrt(grayMse(denoised.image, clean) / grayMse(burst[referenceIndex], clean))
        Log.i("StitchTest", "PIXEL_SHIFT relative noise RMS=$remainingNoise")
        assertTrue("Registered average must reduce noise RMS by at least 30%: $remainingNoise", remainingNoise < 0.70)

        val normal = stackFixture(w, h)
        val dark = stackFixture(w, h, dx = shiftX, dy = shiftY, brightness = 0.55)
        val light = stackFixture(w, h, dx = -shiftX, dy = -shiftY, brightness = 1.5)
        val average = verifyStack(listOf(normal, dark, light), StitchMode.MULTI_EXPOSURE, 1.4)
        assertEquals(0, average.diagnostics.canvas.referenceIndex)
        assertTrue(average.diagnostics.pairs.all { it.refinementRms!! <= 0.2 })
        assertTrue("Exposure compensation must preserve mid exposure", grayMse(normal, average.image) < 20.0)
        val lighten = verifyStack(listOf(normal, dark, light), StitchMode.MULTI_EXPOSURE, 1.4, ExposureBlend.LIGHTEN)
        assertTrue("Lighten must retain brighter content", grayMean(lighten.image) > grayMean(average.image) + 12.0)

        val focusA = stackFixture(w, h, softHalf = -1)
        val focusB = stackFixture(w, h, dx = shiftX, dy = shiftY, softHalf = 1)
        val focus = verifyStack(listOf(focusA, focusB), StitchMode.FOCUS_STACK, 2.0)
        val focusTruth = if (focus.diagnostics.canvas.referenceIndex == 0) truth
                         else stackFixture(w, h, dx = shiftX, dy = shiftY)
        val referenceSoft = if (focus.diagnostics.canvas.referenceIndex == 0) focusA
                            else stackFixture(w, h, dx = shiftX, dy = shiftY, softHalf = 1)
        val fusedError = grayMse(focus.image, focusTruth)
        val referenceError = grayMse(referenceSoft, focusTruth)
        Log.i("StitchTest", "FOCUS_STACK fused MSE=$fusedError reference MSE=$referenceError")
        assertTrue("Fusing complementary focus regions must recover detail: $fusedError vs $referenceError",
                   fusedError < referenceError * 0.82)
        for (range in listOf(12 until w / 2 - 12, w / 2 + 12 until w - 12)) {
            val retainedEnergy = gradientEnergy(focus.image, range) / gradientEnergy(focusTruth, range)
            assertTrue("Focused detail energy $retainedEnergy", retainedEnergy >= 0.90)
        }
    }

    @Test
    fun referenceCropRejectsAnUnrelatedFrameAndSupportsPlanningCancellation() {
        val first = stackFixture(260, 200)
        val unrelated = StitchFrame(260, 200, syntheticScene(260, 200, 672))
        val config = StitchConfig(mode = StitchMode.PIXEL_SHIFT)
        try {
            StitchEngine.stitch(listOf(first, unrelated), config)
            fail("An unrelated frame must not be fused")
        } catch (e: StitchException) {
            assertEquals("STITCH_ALIGNMENT_UNTRUSTED", e.code)
        }
        var polls = 0
        try {
            StitchEngine.plan(listOf(first, first), config, isCancelled = { ++polls > 5 })
            fail("Cancellation during stack planning must be propagated")
        } catch (e: StitchException) {
            assertEquals("STITCH_CANCELLED", e.code)
        }
    }

    @Test
    fun sameSceneModesRefuseWhenOnlyOneQuadrantAgrees() {
        val w = 320
        val h = 240
        val reference = stackFixture(w, h)
        val changed = syntheticScene(w, h, 921)
        for (y in 0 until h / 2) for (x in 0 until w / 2) changed[y * w + x] = reference.argb[y * w + x]
        val frames = listOf(reference, StitchFrame(w, h, changed))
        for (mode in listOf(StitchMode.MULTI_EXPOSURE, StitchMode.FOCUS_STACK, StitchMode.PIXEL_SHIFT)) {
            try {
                StitchEngine.plan(frames, StitchConfig(mode = mode, workingLongEdge = w))
                fail("$mode trusted a match confined to one quadrant")
            } catch (error: StitchException) {
                assertEquals(mode.name, "STITCH_ALIGNMENT_UNTRUSTED", error.code)
            }
        }
    }

    private fun verifyStack(
        frames: List<StitchFrame>,
        mode: StitchMode,
        maxMean: Double,
        blend: ExposureBlend = ExposureBlend.AVERAGE,
    ): StitchResult {
        val config = StitchConfig(mode = mode, exposureBlend = blend, workingLongEdge = 192)
        val plan = StitchEngine.plan(frames, config)
        val cpu = StitchEngine.compositeCpu(plan)
        val gpu = StitchEngine.stitch(frames, config)
        assertEquals("$mode $blend fallback ${gpu.diagnostics.fallbackReason}", "gpu", gpu.diagnostics.backend)
        assertEquals(plan.canvas, gpu.diagnostics.canvas)
        assertEquals(frames.first().width, gpu.image.width)
        assertEquals(frames.first().height, gpu.image.height)
        assertTrue(gpu.diagnostics.pairs.all { it.trusted && it.refinementRms != null })
        val mean = cpu.argb.indices.sumOf { i ->
            val a = cpu.argb[i]
            val b = gpu.image.argb[i]
            abs((a and 255) - (b and 255)) + abs((a ushr 24) - (b ushr 24))
        }.toDouble() / cpu.argb.size
        Log.i("StitchTest", "$mode $blend mean=$mean rms=${gpu.diagnostics.pairs.map { it.refinementRms }}")
        assertTrue("$mode $blend mean diff $mean", mean <= maxMean)
        return gpu
    }

    private fun stackFixture(
        width: Int,
        height: Int,
        dx: Double = 0.0,
        dy: Double = 0.0,
        brightness: Double = 1.0,
        noiseSeed: Int? = null,
        softHalf: Int = 0,
    ): StitchFrame {
        val noise = noiseSeed?.let { Random(it) }
        return StitchFrame(width, height, IntArray(width * height) { i ->
            val x = i % width + dx
            val y = i / width + dy
            val low = 0.28 + 0.068 * sin(x * 0.14 + y * 0.08) + 0.047 * cos(x * 0.069 - y * 0.158) +
                0.045 * sin(x * 0.109 - y * 0.22) + 0.023 * cos(y * 0.29 + sin(x * 0.07))
            val detail = 0.033 * sin(x * 0.58 + y * 0.32) + 0.02 * cos(y * 0.68 - x * 0.33)
            val blurred = softHalf < 0 && x < width * 0.5 || softHalf > 0 && x >= width * 0.5
            val value = ((low + (if (blurred) 0.15 else 1.0) * detail) * brightness +
                (noise?.nextDouble(-0.018, 0.018) ?: 0.0)).coerceIn(0.0, 1.0)
            val encoded = ((1.055 * value.pow(1.0 / 2.4) - 0.055) * 255.0).roundToInt().coerceIn(0, 255)
            0xFF000000.toInt() or (encoded * 0x10101)
        })
    }

    private fun grayMean(frame: StitchFrame) = frame.argb.sumOf { it and 255 }.toDouble() / frame.argb.size

    private fun gradientEnergy(image: StitchFrame, columns: IntRange): Double {
        var energy = 0.0
        for (y in 12 until image.height - 12) {
            for (x in columns) {
                val i = y * image.width + x
                val gray = image.argb[i] and 255
                val dx = (image.argb[i + 1] and 255) - gray
                val dy = (image.argb[i + image.width] and 255) - gray
                energy += dx * dx + dy * dy
            }
        }
        return energy
    }

    private fun grayMse(image: StitchFrame, truth: StitchFrame): Double {
        var sum = 0L
        var count = 0
        for (y in 8 until image.height - 8) {
            for (x in 8 until image.width - 8) {
                val i = y * image.width + x
                val d = (image.argb[i] and 255) - (truth.argb[i] and 255)
                sum += d * d
                ++count
            }
        }
        return sum.toDouble() / count
    }

    private fun blockMean(argb: IntArray, width: Int, x0: Int, y0: Int, size: Int): IntArray {
        var r = 0L
        var g = 0L
        var b = 0L
        for (y in y0 until y0 + size) {
            var index = y * width + x0
            for (x in 0 until size) {
                val p = argb[index++]
                r += (p ushr 16) and 0xFF
                g += (p ushr 8) and 0xFF
                b += p and 0xFF
            }
        }
        val n = (size * size).toLong()
        return intArrayOf((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun crop(scene: IntArray, sceneWidth: Int, x: Int, y: Int, w: Int, h: Int): IntArray {
        val out = IntArray(w * h)
        for (row in 0 until h) {
            System.arraycopy(scene, (y + row) * sceneWidth + x, out, row * w, w)
        }
        return out
    }

    private fun syntheticScene(width: Int, height: Int, seed: Int): IntArray {
        val px = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val v = (x * 160 / width + y * 120 / height + 40).coerceIn(0, 255)
                px[y * width + x] = 0xFF000000.toInt() or (v shl 16) or (v shl 8) or v
            }
        }
        val rnd = Random(seed)
        repeat(150) {
            val x0 = rnd.nextInt(width)
            val y0 = rnd.nextInt(height)
            val w = 12 + rnd.nextInt(90)
            val h = 10 + rnd.nextInt(70)
            val color = 0xFF000000.toInt() or rnd.nextInt(0x1000000)
            for (y in maxOf(0, y0) until minOf(height, y0 + h)) {
                for (x in maxOf(0, x0) until minOf(width, x0 + w)) {
                    px[y * width + x] = color
                }
            }
        }
        repeat(220) {
            val cx = rnd.nextDouble() * width
            val cy = rnd.nextDouble() * height
            val r = 2.5 + rnd.nextDouble() * 11.0
            val color = 0xFF000000.toInt() or rnd.nextInt(0x1000000)
            val minY = maxOf(0, (cy - r).toInt())
            val maxY = minOf(height - 1, (cy + r).toInt())
            val minX = maxOf(0, (cx - r).toInt())
            val maxX = minOf(width - 1, (cx + r).toInt())
            for (y in minY..maxY) {
                for (x in minX..maxX) {
                    val dx = x + 0.5 - cx
                    val dy = y + 0.5 - cy
                    if (dx * dx + dy * dy <= r * r) {
                        px[y * width + x] = color
                    }
                }
            }
        }
        return px
    }
}
