package com.photobridge.app.prototype.ui

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.photobridge.core.editor.LatestRenderer
import com.photobridge.core.model.RecipeDocument
import com.photobridge.core.render.BitmapFrame
import com.photobridge.core.render.ImageBackend
import com.photobridge.core.render.RenderPurpose
import com.photobridge.core.render.RenderRequest
import java.io.File
import java.util.concurrent.Executors

class EnginePreview(
    private val backendFor: (raw: Boolean) -> ImageBackend,
    private val onFrame: (PreviewJob, BitmapFrame) -> Unit,
    private val onError: (PreviewJob, Throwable) -> Unit,
) {

    data class PreviewJob(
        val photoId: String,
        val signature: String,
        val source: File,
        val sourceRevision: String,
        val recipe: RecipeDocument,
        val maxSide: Int,
        val raw: Boolean,
    )

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "pb-preview") }

    private val renderer: LatestRenderer<PreviewJob, BitmapFrame> =
        LatestRenderer(
            executor = executor,
            dispatch = { block -> main.post(block) },
            render = { job, isCurrent ->
                val started = System.currentTimeMillis()
                backendFor(job.raw).render(
                    RenderRequest(
                        source = job.source,
                        sourceRevision = job.sourceRevision,
                        recipe = job.recipe,
                        maxSide = job.maxSide,
                        purpose = RenderPurpose.PREVIEW,
                    ),
                    isCurrent,
                ).also {
                    Log.d("PhotoBridge", "preview render ${job.maxSide}px ${System.currentTimeMillis() - started}ms")
                }
            },
            publish = { job, frame -> onFrame(job, frame) },
            failed = { job, error -> onError(job, error) },
            discard = { frame -> frame.bitmap.recycle() },
        )

    fun submit(job: PreviewJob) {
        renderer.submit(job)
    }

    fun close() {
        renderer.close()
        executor.shutdownNow()
        main.removeCallbacksAndMessages(null)
    }
}
