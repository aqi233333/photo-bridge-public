package com.photobridge.engine.analysis

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import com.photobridge.core.model.FaceAnalysisKey
import com.photobridge.core.model.FaceAnalysisResult
import com.photobridge.core.model.FaceMesh
import com.photobridge.core.render.FaceAnalysisPort
import com.photobridge.core.render.ImageWorkAdmission
import java.util.concurrent.CancellationException

class IsolatedFaceAnalysis(
    context: Context,
    private val onStarted: ((Int) -> Unit)? = null,
) : FaceAnalysisPort {
    private val app = context.applicationContext

    override fun detect(
        bitmap: Bitmap,
        key: FaceAnalysisKey,
        isCurrent: () -> Boolean,
    ): FaceAnalysisResult {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Face analysis must run on a worker" }
        return ImageWorkAdmission.run(isCurrent) {
            require(!bitmap.isRecycled && bitmap.width in 1..512 && bitmap.height in 1..512)
            if (!isCurrent()) throw CancellationException()
            val bytes =
                java.io.ByteArrayOutputStream().use { out ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out))
                    out.toByteArray().also { require(it.size <= AnalysisWire.MAX_INPUT) }
                }
            val data = AnalysisServiceCall(app, onStarted).call(bytes, key.digest, FaceLandmarkModel.PROFILE, AnalysisWire.FACES, isCurrent)
            val coordinates = checkNotNull(data.getFloatArray("landmarks"))
            val stride = FaceMesh.POINTS * 3
            require(coordinates.size % stride == 0 && coordinates.size <= 8 * stride)
            require(data.getInt("width") == bitmap.width && data.getInt("height") == bitmap.height)
            FaceAnalysisResult(
                key,
                FaceLandmarkModel.PROFILE,
                bitmap.width,
                bitmap.height,
                (coordinates.indices step stride).map { FaceMesh(coordinates.copyOfRange(it, it + stride)) },
            )
        }
    }
}
