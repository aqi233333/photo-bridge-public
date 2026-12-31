package com.photobridge.engine.gpu.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StageKeysTest {
    @Test
    fun keysIncludeStageIdVersionAndDigest() {
        val first = StageKeys.of("S5.tone", "v1", "a", 1)
        val second = StageKeys.of("S5.tone", "v1", "a", 2)
        assertEquals("S5.tone", first.stageId)
        assertEquals(64, first.digest.length)
        assertTrue(first.digest != second.digest)
    }
}
