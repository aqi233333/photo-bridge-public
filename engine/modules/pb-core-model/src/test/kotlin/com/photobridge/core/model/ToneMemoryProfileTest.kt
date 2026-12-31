package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ToneMemoryProfileTest {
    @Test fun defaultToneCostsNothing() {
        assertEquals(0, ToneCodec.read(RecipeDocument.empty()).scratchBytesPerPixel())
    }

    @Test fun singleAlgorithmCostsMatchTheNativeBuffers() {
        assertEquals(4, ToneCodec.read(document("denoise", 50.0)).scratchBytesPerPixel())
        assertEquals(12, ToneCodec.read(document("sharpen", 50.0)).scratchBytesPerPixel())
        assertEquals(8, ToneCodec.read(document("dehaze", 50.0)).scratchBytesPerPixel())
    }

    @Test fun liftGroupCountsOneSharedBuffer() {
        var doc = document("highlights", 40.0)
        doc = ToneCodec.update(doc, "shadows", -40.0)
        doc = ToneCodec.update(doc, "clarity", 40.0)
        doc = ToneCodec.update(doc, "lightLift", 40.0)
        assertEquals(8, ToneCodec.read(doc).scratchBytesPerPixel())
    }

    @Test fun independentGroupsAddUp() {
        var doc = document("denoise", 50.0)
        doc = ToneCodec.update(doc, "sharpen", 50.0)
        doc = ToneCodec.update(doc, "dehaze", 50.0)
        doc = ToneCodec.update(doc, "clarity", 50.0)
        assertEquals(32, ToneCodec.read(doc).scratchBytesPerPixel())
    }

    @Test fun signedLiftKeysAtZeroStayInactive() {
        var doc = document("highlights", 0.0)
        doc = ToneCodec.update(doc, "shadows", 0.0)
        assertEquals(0, ToneCodec.read(doc).scratchBytesPerPixel())
    }

    private fun document(
        key: String,
        value: Double,
    ) = ToneCodec.update(RecipeDocument.empty(), key, value)
}
