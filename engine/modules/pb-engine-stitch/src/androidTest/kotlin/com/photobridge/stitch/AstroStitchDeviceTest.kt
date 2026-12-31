package com.photobridge.stitch

import android.system.Os
import android.graphics.BitmapFactory
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@RunWith(AndroidJUnit4::class)
class AstroStitchDeviceTest {
    private val width = 340
    private val height = 274
    private val poses = listOf(
        AffineTransform.identity(),
        pose(3.3, -6.4, 5.2),
        pose(-4.1, 2.8, -3.4),
        pose(2.0, 4.6, 1.5),
    )

    @Test
    fun gpuOnlyStreamingCompositesBothAstronomyModesAndRefusesUnavailableGpu() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        for (mode in listOf(StitchMode.LUNAR_STACK, StitchMode.STAR_STACK)) {
            val frames = poses.mapIndexed { index, transform ->
                if (mode == StitchMode.LUNAR_STACK) moon(transform, index) else stars(transform, index, trail = false)
            }
            val config = StitchConfig(mode = mode, requireGpu = true)
            AstroStitchSession(cache, config).use { session ->
                frames.forEach { session.addFrame(it) }
                val result = session.finish()
                assertEquals(mode.name, "gpu", result.diagnostics.backend)
                assertEquals(width, result.image.width)
            }
            AstroStitchSession(cache, StitchConfig(mode = mode, gpuMinOutputPixels = Long.MAX_VALUE, requireGpu = true)).use { session ->
                frames.forEach { session.addFrame(it) }
                try {
                    session.finish()
                    fail("GPU-only astronomy must refuse the same request")
                } catch (error: StitchException) {
                    assertEquals("STITCH_GPU_UNAVAILABLE", error.code)
                }
            }
        }
    }

    @Test
    fun fileSessionMatchesStreamedGpuForBothAstronomyModes() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        for (mode in listOf(StitchMode.LUNAR_STACK, StitchMode.STAR_STACK)) {
            val frames = poses.mapIndexed { index, transform ->
                if (mode == StitchMode.LUNAR_STACK) moon(transform, index) else stars(transform, index)
            }
            val config = StitchConfig(mode = mode)
            val output = java.io.File.createTempFile("astro-tile-", ".png", cache)
            try {
                AstroStitchSession(cache, config).use { session ->
                    frames.forEach(session::addFrame)
                    val expected = session.finish()
                    assertEquals("gpu", session.finishToPng(output).backend)
                    val bitmap = requireNotNull(BitmapFactory.decodeFile(output.path))
                    try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        assertTrue(mode.name, expected.image.argb.contentEquals(pixels))
                    } finally {
                        bitmap.recycle()
                    }
                }
            } finally {
                output.delete()
            }
        }
    }

    @Test
    fun lunarDiskUsesItsOwnAlignmentAndRejectsBlurredFrames() {
        val frames = poses.mapIndexed { i, transform -> moon(transform, i, blurred = i == poses.lastIndex) }
        val config = StitchConfig(mode = StitchMode.LUNAR_STACK)
        val plan = StitchEngine.plan(frames, config)
        val result = verifyGpu(frames, plan, config, 1.0)
        assertEquals(listOf(3), result.diagnostics.rejectedFrameIndices)
        assertRegistration(result, 0.32, listOf(126.0 to 124.0, 190.0 to 147.0))
        val ref = requireNotNull(result.diagnostics.canvas.referenceIndex)
        val clean = moon(poses[ref], null)
        val mse = moonNoise(result.image, clean, poses[ref])
        val original = moonNoise(frames[ref], clean, poses[ref])
        Log.i("StitchAstro", "lunar noise MSE $mse versus $original")
        assertTrue("Stack must reduce lunar noise: $mse vs $original", mse < original)
    }

    @Test
    fun starAsterismsAndRobustReductionPreserveStarsAndRemoveBrightTrail() {
        val frames = poses.mapIndexed { i, transform -> stars(transform, i, trail = i == 2) } +
            StitchFrame(width, height, IntArray(width * height) { opaque(14) })
        val sigma = StitchConfig(mode = StitchMode.STAR_STACK, astroBlend = AstroBlend.SIGMA_CLIP)
        val plan = StitchEngine.plan(frames, sigma)
        assertEquals(width, plan.canvas.width)
        assertEquals(height, plan.canvas.height)
        val clipped = verifyGpu(frames, plan, sigma, 1.0)
        assertRegistration(clipped, 0.30, listOf(61.0 to 68.0, 218.0 to 177.0))
        assertEquals(listOf(4), clipped.diagnostics.rejectedFrameIndices)
        val ref = requireNotNull(plan.canvas.referenceIndex)
        val clean = stars(poses[ref], null)
        val reduced = darkNoise(clipped.image, clean)
        val original = darkNoise(frames[0], stars(poses[0], null))
        assertTrue("Stack must reduce starfield background noise: $reduced vs $original", reduced < original)

        val median = verifyGpu(frames, plan, StitchConfig(mode = StitchMode.STAR_STACK, astroBlend = AstroBlend.MEDIAN), 1.0)
        val mean = verifyGpu(frames, plan, StitchConfig(mode = StitchMode.STAR_STACK, astroBlend = AstroBlend.MEAN), 1.0)
        val trailPoint = clipped.diagnostics.transforms[2]
        val probeX = trailPoint.mapX(164.5, 46.5).toInt()
        val probeY = trailPoint.mapY(164.5, 46.5).toInt()
        val probe = probeY * width + probeX
        val averageValue = mean.image.argb[probe] and 255
        val clippedValue = clipped.image.argb[probe] and 255
        Log.i("StitchAstro", "star trace mean=$averageValue sigma=$clippedValue")
        assertTrue("The mean fixture must visibly contain the single-frame trail", averageValue > 85)
        assertTrue("Median and sigma clipping must remove the trail", clippedValue < 26 && (median.image.argb[probe] and 255) < 26)

        var cancelled = false
        try {
            StitchEngine.stitch(frames, sigma, progress = { stage, _ ->
                if (stage == "gpu") cancelled = true
                if (stage == "composite") fail("Cancellation entered CPU fallback")
            }, isCancelled = { cancelled })
            fail("Expected GPU cancellation")
        } catch (error: StitchException) {
            assertEquals("STITCH_CANCELLED", error.code)
            assertTrue("Must reach the first rendered tile", cancelled)
        }
        assertEquals("gpu", StitchEngine.stitch(frames, sigma).diagnostics.backend)
    }

    @Test
    fun diskBackedAstronomyProcesses64FramesAndReleasesStorage() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val inputs = poses.mapIndexed { index, pose -> stars(pose, index, trail = index == 2) }
        val blank = StitchFrame(width, height, IntArray(width * height) { opaque(14) })
        val before = openScratchFiles()
        val plan = StitchConfig(mode = StitchMode.STAR_STACK, maxFrames = 64)
        val gpu = AstroStitchSession(cache, plan).use { session ->
            assertEquals(before + 1, openScratchFiles())
            repeat(63) { session.addFrame(inputs[it % inputs.size]) }
            session.addFrame(blank)
            try {
                session.addFrame(blank)
                fail("A 65th input must be refused")
            } catch (error: StitchException) {
                assertEquals("STITCH_TOO_MANY_FRAMES", error.code)
            }
            session.finish()
        }
        assertEquals(before, openScratchFiles())
        assertEquals(gpu.diagnostics.fallbackReason, "gpu", gpu.diagnostics.backend)
        assertEquals(63, gpu.diagnostics.pairs.size)
        assertEquals(listOf(63), gpu.diagnostics.rejectedFrameIndices)
        val cpu = AstroStitchSession(
            cache,
            StitchConfig(mode = StitchMode.STAR_STACK, maxFrames = 64, gpuMinOutputPixels = Long.MAX_VALUE, requireGpu = false),
        ).use { session ->
            repeat(63) { session.addFrame(inputs[it % inputs.size]) }
            session.addFrame(blank)
            session.finish()
        }
        assertEquals("cpu", cpu.diagnostics.backend)
        assertTrue(cpu.diagnostics.fallbackReason.orEmpty().contains("gpuMinOutputPixels"))
        assertEquals(gpu.diagnostics.canvas, cpu.diagnostics.canvas)
        assertEquals(before, openScratchFiles())
        val error = gpu.image.argb.indices.sumOf { i -> abs((gpu.image.argb[i] and 255) - (cpu.image.argb[i] and 255)) }
        assertTrue("Streaming GPU and CPU must agree", error.toDouble() / cpu.image.argb.size < 0.7)

        val oneFrameBytes = inputs.first().argb.size * 4L
        AstroStitchSession(cache, plan, maxScratchBytes = oneFrameBytes).use { session ->
            session.addFrame(inputs.first())
            try {
                session.addFrame(inputs[1])
                fail("The disk budget must be enforced before appending")
            } catch (error: StitchException) {
                assertEquals("STITCH_BUDGET_EXCEEDED", error.code)
            }
            try {
                session.finish()
                fail("A refused frame must not commit to the session")
            } catch (error: StitchException) {
                assertEquals("STITCH_TOO_FEW_FRAMES", error.code)
            }
            session.close()
            session.close()
        }
        assertEquals(before, openScratchFiles())
    }

    @LargeTest
    @Test
    fun fullHd64FrameBenchmark() {
        val w = 1920
        val h = 1080
        val pixels = IntArray(w * h)
        val frame = StitchFrame(w, h, pixels)
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val start = System.nanoTime()
        val baseline = rssHighWaterKiB()
        val source = Random(7201)
        val anchors = (0 until 70).map { source.nextInt(24, w - 24) to source.nextInt(24, h - 24) }
        var uploadNs = 0L
        val output = AstroStitchSession(cache, StitchConfig(mode = StitchMode.STAR_STACK, maxFrames = 64)).use { session ->
            repeat(64) { n ->
                pixels.fill(opaque(14))
                for ((i, point) in anchors.withIndex()) {
                    val x = point.first
                    val y = point.second
                    val dx = (n % 7) * 0.16 - 0.45
                    val dy = (n % 5) * 0.18 - 0.35
                    for (v in -4..4) for (u in -4..4) {
                        val r = (u - dx) * (u - dx) + (v - dy) * (v - dy)
                        pixels[(y + v) * w + x + u] = opaque((14 + (62 + i % 80) * exp(-r / 3.3)).roundToInt())
                    }
                }
                val opened = System.nanoTime()
                session.addFrame(frame)
                uploadNs += System.nanoTime() - opened
            }
            session.finish()
        }
        assertEquals(output.diagnostics.fallbackReason, "gpu", output.diagnostics.backend)
        assertEquals(emptyList<Int>(), output.diagnostics.rejectedFrameIndices)
        assertEquals(63, output.diagnostics.pairs.size)
        assertEquals(w, output.image.width)
        assertEquals(h, output.image.height)
        val totalMs = (System.nanoTime() - start) / 1_000_000
        Log.i("StitchAstro", "Full HD 64: totalMs=$totalMs nativeFinishMs=${output.diagnostics.totalMs} " +
            "scratchWriteMs=${uploadNs / 1_000_000} scratchBytes=${pixels.size.toLong() * 64 * 4} " +
            "processRssHighWaterBeforeKiB=$baseline afterKiB=${rssHighWaterKiB()}")
    }

    private fun rssHighWaterKiB(): Long =
        File("/proc/self/status").useLines { lines ->
            lines.first { it.startsWith("VmHWM:") }.substringAfter(':').trim().substringBefore(' ').toLong()
        }

    @Test
    fun closingStreamInsideGpuCallbackCancelsAndReleasesTheOperation() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val config = StitchConfig(mode = StitchMode.STAR_STACK)
        val before = openScratchFiles()
        AstroStitchSession(cache, config).use { session ->
            session.addFrame(stars(poses[0], 0))
            session.addFrame(stars(poses[1], 1))
            var visited = false
            try {
                session.finish(progress = { stage, _ ->
                    if (stage == "gpu") {
                        visited = true
                        try {
                            session.addFrame(stars(poses[2], 2))
                            fail("Reentrant append must refuse a busy session")
                        } catch (error: StitchException) {
                            assertEquals("STITCH_SESSION_UNAVAILABLE", error.code)
                        }
                        session.close()
                    }
                })
                fail("A session closed during GPU execution must cancel")
            } catch (error: StitchException) {
                assertEquals("STITCH_CANCELLED", error.code)
                assertTrue(visited)
            }
        }
        assertEquals(before, openScratchFiles())
    }

    private fun openScratchFiles(): Int = File("/proc/self/fd").list().orEmpty().count { id ->
        runCatching { Os.readlink("/proc/self/fd/$id").contains("/pbstitch-astro-") }.getOrDefault(false)
    }

    @Test
    fun astronomyRefusesFramesWithoutTheRequiredTarget() {
        val blank = StitchFrame(width, height, IntArray(width * height) { opaque(15) })
        for ((mode, code) in listOf(
            StitchMode.STAR_STACK to "STITCH_STAR_MATCH_INSUFFICIENT",
            StitchMode.LUNAR_STACK to "STITCH_LUNAR_DISK_NOT_FOUND",
        )) {
            try {
                StitchEngine.stitch(listOf(blank, blank), StitchConfig(mode = mode))
                fail("Expected $mode to refuse a blank sky")
            } catch (error: StitchException) {
                assertEquals(code, error.code)
            }
        }
    }

    @Test
    fun reflectedSkyCannotPassAsACameraShift() {
        val normal = stars(poses.first(), null)
        val reflected = StitchFrame(normal.width, normal.height, IntArray(normal.argb.size) { index ->
            val x = index % normal.width
            val y = index / normal.width
            normal.argb[(normal.height - 1 - y) * normal.width + x]
        })
        try {
            StitchEngine.plan(listOf(normal, reflected), StitchConfig(mode = StitchMode.STAR_STACK))
            fail("Sky reflection must not pass a shift and rotation fit")
        } catch (error: StitchException) {
            assertEquals("STITCH_STAR_MATCH_INSUFFICIENT", error.code)
        }
    }

    private fun verifyGpu(
        frames: List<StitchFrame>,
        plan: StitchPlan,
        config: StitchConfig,
        tolerance: Double,
    ): StitchResult {
        val gpu = StitchEngine.stitch(frames, config)
        val cpu = StitchEngine.compositeCpu(plan, config)
        assertEquals(gpu.diagnostics.fallbackReason, "gpu", gpu.diagnostics.backend)
        assertEquals(plan.canvas, gpu.diagnostics.canvas)
        assertEquals(cpu.width, gpu.image.width)
        assertEquals(cpu.height, gpu.image.height)
        val error = cpu.argb.indices.sumOf { i -> abs((cpu.argb[i] and 255) - (gpu.image.argb[i] and 255)) }.toDouble() / cpu.argb.size
        Log.i("StitchAstro", "${config.mode} ${config.astroBlend} CPU/GPU mean $error pairs=${gpu.diagnostics.pairs}")
        assertTrue("CPU/GPU error $error", error < tolerance)
        return gpu
    }

    private fun assertRegistration(result: StitchResult, tolerance: Double, points: List<Pair<Double, Double>>) {
        val ref = requireNotNull(result.diagnostics.canvas.referenceIndex)
        val reference = poses[ref].inverse()
        for (i in poses.indices) {
            if (i in result.diagnostics.rejectedFrameIndices) continue
            val wanted = poses[i].then(reference)
            val actual = result.diagnostics.transforms[i]
            for ((x, y) in points) {
                val error = hypot(wanted.mapX(x, y) - actual.mapX(x, y), wanted.mapY(x, y) - actual.mapY(x, y))
                assertTrue("frame $i -> $ref reprojection error $error", error < tolerance)
            }
        }
        assertTrue(result.diagnostics.pairs.filter { it.trusted }.all { (it.refinementRms ?: 1.0) <= 0.3 })
    }

    private fun pose(deg: Double, tx: Double, ty: Double) =
        AffineTransform.translation(-width * 0.5, -height * 0.5)
            .then(AffineTransform.rotation(deg * PI / 180))
            .then(AffineTransform.translation(width * 0.5 + tx, height * 0.5 + ty))

    private fun moon(map: AffineTransform, seed: Int?, blurred: Boolean = false): StitchFrame {
        val noise = seed?.let { Random(it + 3) }
        return StitchFrame(width, height, IntArray(width * height) { i ->
            val x = i % width + 0.5
            val y = i / width + 0.5
            val u = map.mapX(x, y) - width * 0.5
            val v = map.mapY(x, y) - height * 0.5
            val radius = hypot(u, v)
            val edge = ((83.7 - radius) / 1.4).coerceIn(0.0, 1.0)
            val craters = 56 * exp(-((u + 21) * (u + 21) + (v - 16) * (v - 16)) / 77) +
                40 * exp(-((u - 16) * (u - 16) + (v + 33) * (v + 33)) / 180)
            val relief = if (blurred) 0.0 else 18 * sin(u * 0.51 + v * 0.13) +
                12 * cos(v * 0.43 - u * 0.18) + 12 * sin(v * 0.33 + cos(u * 0.36)) - craters
            val value = 16 + edge * (151 + 0.40 * u - 0.50 * radius + relief) +
                (noise?.nextDouble(-2.5, 2.5) ?: 0.0)
            opaque(value.roundToInt())
        })
    }

    private data class Glow(val x: Double, val y: Double, val strength: Double)

    private val constellations = Random(710).let { seed ->
        (0 until 6).flatMap { row ->
            (0 until 8).map { col ->
                Glow(24.0 + 41 * col + seed.nextDouble(-10.0, 10.0),
                     23.0 + row * 43 + seed.nextDouble(-10.0, 10.0), seed.nextDouble(57.0, 216.0))
            }
        }
    }

    private fun stars(map: AffineTransform, seed: Int?, trail: Boolean = false): StitchFrame {
        val noise = seed?.let { Random(500 + it) }
        val pixels = DoubleArray(width * height) { 14.0 + (noise?.nextDouble(-2.0, 2.0) ?: 0.0) }
        val inverse = map.inverse()
        for (star in constellations) {
            val cx = inverse.mapX(star.x, star.y)
            val cy = inverse.mapY(star.x, star.y)
            for (y in maxOf(0, cy.toInt() - 4)..minOf(height - 1, cy.toInt() + 4)) {
                for (x in maxOf(0, cx.toInt() - 4)..minOf(width - 1, cx.toInt() + 4)) {
                    val dx = x + 0.5 - cx
                    val dy = y + 0.5 - cy
                    pixels[y * width + x] += star.strength * exp(-(dx * dx + dy * dy) / 3.3)
                }
            }
        }
        if (trail) for (y in 45..47) for (x in 65..278) pixels[y * width + x] = 249.0
        return StitchFrame(width, height, IntArray(pixels.size) { opaque(pixels[it].roundToInt()) })
    }

    private fun moonNoise(result: StitchFrame, clean: StitchFrame, map: AffineTransform): Double =
        mse(result, clean) { x, y -> hypot(map.mapX(x, y) - width / 2, map.mapY(x, y) - height / 2) < 68 }

    private fun darkNoise(result: StitchFrame, clean: StitchFrame): Double =
        mse(result, clean) { x, y -> (clean.argb[y.toInt() * width + x.toInt()] and 255) == 14 }

    private fun mse(result: StitchFrame, clean: StitchFrame, include: (Double, Double) -> Boolean): Double {
        var sum = 0L
        var count = 0
        for (y in 12 until height - 12) for (x in 12 until width - 12) {
            if (!include(x + 0.5, y + 0.5)) continue
            val i = y * width + x
            val diff = (result.argb[i] and 255) - (clean.argb[i] and 255)
            sum += diff * diff
            ++count
        }
        return sum.toDouble() / count
    }

    private fun opaque(value: Int): Int = 0xFF000000.toInt() or (value.coerceIn(0, 255) * 0x10101)
}
