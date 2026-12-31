package com.photobridge.engine.analysis

import android.content.Context
import android.graphics.Bitmap
import android.os.Looper
import com.photobridge.core.model.ColorMatchSegmentation
import com.photobridge.core.render.ImageWorkAdmission
import com.photobridge.core.render.PortraitAnalysisPort

class IsolatedPortraitAnalysis(
    context: Context,
    private val onStarted: ((Int) -> Unit)? = null,
) : PortraitAnalysisPort {
    private val app = context.applicationContext

    override fun classify(
        bitmap: Bitmap,
        sourceHash: String,
        isCurrent: () -> Boolean,
    ): ColorMatchSegmentation {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Analysis must run on a worker" }
        return ImageWorkAdmission.run(isCurrent) {
            require(!bitmap.isRecycled && bitmap.width in 1..512 && bitmap.height in 1..512 && sourceHash.matches(Regex("[0-9a-f]{64}")))
            val scaled = Bitmap.createScaledBitmap(bitmap, 256, 256, true)
            val bytes =
                try {
                    java.io.ByteArrayOutputStream().use { out ->
                        check(scaled.compress(Bitmap.CompressFormat.PNG, 100, out))
                        out.toByteArray().also {
                            require(
                                it.size <= AnalysisWire.MAX_INPUT,
                            )
                        }
                    }
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            val data = AnalysisServiceCall(app, onStarted).call(bytes, sourceHash, AnalysisWire.PROFILE, AnalysisWire.CLASSIFY, isCurrent)
            val classes = checkNotNull(data.getByteArray("classes"))
            ColorMatchSegmentation(AnalysisWire.PROFILE, 256, 256, classes)
        }
    }
}
