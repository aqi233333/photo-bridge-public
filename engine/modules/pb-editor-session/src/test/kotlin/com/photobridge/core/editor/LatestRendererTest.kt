package com.photobridge.core.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.ArrayDeque
import java.util.concurrent.Executor

class LatestRendererTest {
    private val published = mutableListOf<String>()
    private val discarded = mutableListOf<String>()
    private val failures = mutableListOf<String>()
    private val direct = Executor { it.run() }
    private val inline = { block: () -> Unit -> block() }

    private fun renderer(
        executor: Executor = direct,
        render: (String, () -> Boolean) -> String,
    ) = LatestRenderer<String, String>(executor, inline, render, { _, frame ->
        published += frame
    }, { request, _ -> failures += request }, {
        discarded += it
    })

    @Test fun errorFromRenderResetsTheMachine() {
        var first = true
        val renderer =
            renderer { request, _ ->
                if (first) {
                    first = false
                    throw OutOfMemoryError("render allocation failed")
                }
                request
            }
        assertThrows(OutOfMemoryError::class.java) { renderer.submit("a") }
        renderer.submit("b")
        assertEquals(listOf("b"), published)
    }

    @Test fun supersededFrameIsDiscardedNotPublished() {
        lateinit var renderer: LatestRenderer<String, String>
        renderer =
            LatestRenderer(direct, inline, { request, _ ->
                renderer.invalidate()
                request
            }, { _, frame -> published += frame }, { _, e ->
                failures +=
                    e.message ?: "failed"
            }, { discarded += it })
        renderer.submit("a")
        assertEquals(listOf("a"), discarded)
        assertTrue(published.isEmpty())
    }

    @Test fun queuedSubmitsCoalesceToTheLatestRequest() {
        val queue = ArrayDeque<Runnable>()
        val rendered = mutableListOf<String>()
        val renderer =
            renderer(Executor { queue.addLast(it) }) { request, _ ->
                rendered += request
                request
            }
        renderer.submit("a")
        renderer.submit("b")
        renderer.submit("c")
        while (queue.isNotEmpty()) queue.removeFirst().run()
        assertEquals(listOf("c"), rendered)
        assertEquals(listOf("c"), published)
    }

    @Test fun submitFromPublishRunsOnTheSameDrain() {
        lateinit var renderer: LatestRenderer<String, String>
        renderer =
            LatestRenderer(direct, inline, { request, _ -> request }, { _, frame ->
                published += frame
                if (frame == "a") renderer.submit("c")
            }, { _, e -> failures += e.message ?: "failed" }, { discarded += it })
        renderer.submit("a")
        assertEquals(listOf("a", "c"), published)
        assertTrue(discarded.isEmpty())
    }

    @Test fun closeDuringRenderDiscardsTheFrame() {
        lateinit var renderer: LatestRenderer<String, String>
        renderer =
            LatestRenderer(direct, inline, { request, _ ->
                renderer.close()
                request
            }, { _, frame -> published += frame }, { _, e ->
                failures +=
                    e.message ?: "failed"
            }, { discarded += it })
        renderer.submit("a")
        assertEquals(listOf("a"), discarded)
        assertTrue(published.isEmpty())
        assertThrows(IllegalStateException::class.java) { renderer.submit("b") }
        renderer.close()
    }

    @Test fun closeIsIdempotentAndSubmitAfterCloseIsRejected() {
        val renderer = renderer { request, _ -> request }
        renderer.close()
        renderer.close()
        assertThrows(IllegalStateException::class.java) { renderer.submit("a") }
        assertTrue(published.isEmpty())
    }
}
