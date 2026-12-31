package com.photobridge.engine.analysis

import android.app.Application
import android.app.Service
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.facelandmarker.FaceLandmarker
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.render.RenderLimit
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class PortraitAnalysisService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    private val active = AtomicReference<String?>()
    private var lastId: String? = null
    private var engine: ImageSegmenter? = null
    private val messenger by lazy {
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(message: Message) {
                    val id = message.data.getString("id") ?: return
                    if (message.what == AnalysisWire.CANCEL) {
                        if (id == lastId) terminate()
                        return
                    }
                    if (message.what != AnalysisWire.CLASSIFY && message.what != AnalysisWire.FACES) return
                    val faceRequest = message.what == AnalysisWire.FACES
                    val reply = message.replyTo ?: return
                    val bytes = message.data.getByteArray("image")
                    val source = message.data.getString("source")
                    if (bytes == null ||
                        bytes.size !in 1..AnalysisWire.MAX_INPUT ||
                        source?.matches(Regex("[0-9a-f]{64}")) != true
                    ) {
                        send(reply, id, "INVALID_INPUT")
                        return
                    }
                    if (!active.compareAndSet(null, id)) {
                        send(reply, id, "ANALYSIS_BUSY")
                        return
                    }
                    lastId = id
                    send(reply, id, what = AnalysisWire.STARTED)
                    worker.execute {
                        try {
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                            if (faceRequest) {
                                require(bounds.outWidth in 1..512 && bounds.outHeight in 1..512 && bounds.outMimeType == "image/jpeg")
                                val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                                val coordinates =
                                    try {
                                        FaceLandmarkModel.verify { assets.open(FaceLandmarkModel.ASSET) }
                                        val options =
                                            FaceLandmarker.FaceLandmarkerOptions
                                                .builder()
                                                .setBaseOptions(
                                                    BaseOptions
                                                        .builder()
                                                        .setModelAssetPath(FaceLandmarkModel.ASSET)
                                                        .setDelegate(Delegate.CPU)
                                                        .build(),
                                                ).setRunningMode(RunningMode.IMAGE)
                                                .setNumFaces(8)
                                                .setMinFaceDetectionConfidence(0.5f)
                                                .setMinFacePresenceConfidence(0.5f)
                                                .setMinTrackingConfidence(0.5f)
                                                .setOutputFaceBlendshapes(false)
                                                .setOutputFacialTransformationMatrixes(false)
                                                .build()
                                        FaceLandmarker.createFromOptions(this@PortraitAnalysisService, options).use { landmarker ->
                                            BitmapImageBuilder(bitmap).build().use { input ->
                                                val faces = landmarker.detect(input).faceLandmarks()
                                                require(faces.size <= 8 && faces.all { it.size == 478 })
                                                faces.flatMap { points -> points.flatMap { listOf(it.x(), it.y(), it.z()) } }.toFloatArray()
                                            }
                                        }
                                    } finally {
                                        bitmap.recycle()
                                    }
                                send(
                                    reply,
                                    id,
                                    source = source,
                                    landmarks = coordinates,
                                    width = bounds.outWidth,
                                    height = bounds.outHeight,
                                    profile = FaceLandmarkModel.PROFILE,
                                )
                                return@execute
                            }
                            require(bounds.outWidth == 256 && bounds.outHeight == 256 && bounds.outMimeType == "image/png")
                            val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
                            val categories =
                                try {
                                    val segmenter = engine ?: createEngine().also { engine = it }
                                    BitmapImageBuilder(bitmap).build().use { input ->
                                        val mask =
                                            segmenter
                                                .segment(
                                                    input,
                                                ).categoryMask()
                                                .orElseThrow { IllegalStateException("CATEGORY_MASK_MISSING") }
                                        mask.use {
                                            require(mask.width == 256 && mask.height == 256)
                                            val buffer = ByteBufferExtractor.extract(mask).duplicate().apply { rewind() }
                                            require(buffer.remaining() == 256 * 256)
                                            ByteArray(
                                                256 * 256,
                                            ).also(buffer::get).also { ColorMatchSegmentation(AnalysisWire.PROFILE, 256, 256, it) }
                                        }
                                    }
                                } finally {
                                    if (!bitmap.isRecycled) bitmap.recycle()
                                }
                            send(reply, id, classes = categories, source = source)
                        } catch (t: Throwable) {
                            android.util.Log.w("PhotoBridgeAnalysis", "Portrait classification failed", t)
                            send(
                                reply,
                                id,
                                if (t is OutOfMemoryError) {
                                    "MEMORY_BUDGET_EXCEEDED"
                                } else if (t is RenderLimit) {
                                    t.code
                                } else if (faceRequest) {
                                    "FACE_ANALYSIS_FAILED"
                                } else {
                                    "PORTRAIT_ANALYSIS_FAILED"
                                },
                            )
                        } finally {
                            active.compareAndSet(id, null)
                        }
                    }
                }
            },
        )
    }

    override fun onCreate() {
        super.onCreate()
        check(Application.getProcessName() == "$packageName:analysis")
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun createEngine(): ImageSegmenter {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        assets.open(AnalysisWire.MODEL).use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val n = input.read(bytes)
                if (n <
                    0
                ) {
                    break
                }
                digest.update(bytes, 0, n)
            }
        }
        check(digest.digest().joinToString("") { "%02x".format(it) } == AnalysisWire.MODEL_HASH) { "MODEL_INTEGRITY_FAILED" }
        val options =
            ImageSegmenter.ImageSegmenterOptions
                .builder()
                .setBaseOptions(
                    BaseOptions
                        .builder()
                        .setModelAssetPath(AnalysisWire.MODEL)
                        .setDelegate(Delegate.CPU)
                        .build(),
                ).setRunningMode(RunningMode.IMAGE)
                .setOutputCategoryMask(true)
                .setOutputConfidenceMasks(false)
                .build()
        return ImageSegmenter.createFromOptions(this, options)
    }

    private fun send(
        reply: Messenger,
        id: String,
        error: String? = null,
        classes: ByteArray? = null,
        source: String? = null,
        what: Int = AnalysisWire.RESULT,
        landmarks: FloatArray? = null,
        width: Int = 0,
        height: Int = 0,
        profile: String = AnalysisWire.PROFILE,
    ) {
        runCatching {
            reply.send(
                Message.obtain(null, what).apply {
                    data =
                        Bundle().apply {
                            putString("id", id)
                            putString("error", error)
                            putByteArray("classes", classes)
                            putString("source", source)
                            putFloatArray("landmarks", landmarks)
                            putInt("width", width)
                            putInt("height", height)
                            putString("profile", profile)
                            putInt("pid", Process.myPid())
                            putString("process", Application.getProcessName())
                        }
                },
            )
        }.onFailure { if (active.get() == id) terminate() }
    }

    private fun terminate() {
        check(Application.getProcessName() == "$packageName:analysis")
        Process.killProcess(Process.myPid())
    }

    override fun onDestroy() {
        if (active.get() != null) terminate()
        worker.execute {
            engine?.close()
            engine = null
        }
        worker.shutdown()
        super.onDestroy()
    }
}

internal object AnalysisWire {
    const val CLASSIFY = 1
    const val CANCEL = 2
    const val STARTED = 3
    const val RESULT = 4
    const val FACES = 5
    const val MAX_INPUT = 512 * 1024
    const val MODEL = "portrait-analysis/selfie_multiclass_256x256.tflite"
    const val MODEL_HASH = "c6748b1253a99067ef71f7e26ca71096cd449baefa8f101900ea23016507e0e0"
    const val PROFILE = "selfie-multiclass256;sha256=$MODEL_HASH;mediapipe-1.1.1-cpu;stretch-bilinear256-v1;category-0to5-v1"
}
