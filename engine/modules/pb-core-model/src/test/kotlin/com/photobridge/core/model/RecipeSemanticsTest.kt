package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeSemanticsTest {
    @Test fun futureSchemaQueriesAreDefensiveAndWritesAreRejected() {
        val future = RecipeDocument.parse("""{"schema":2}""")
        assertFalse(future.schemaSupported)
        assertFalse(future.immutable)
        assertFalse(future.writable)
        assertEquals(emptyList<String>(), future.enabledNodeTypes())
        assertThrows(IllegalArgumentException::class.java) { ToneCodec.read(future) }
        assertThrows(IllegalArgumentException::class.java) { ToneCodec.update(future, "exposure", 1.0) }
    }

    @Test fun immutableDocumentStillReadsAndKeepsIdentity() {
        val base = RecipeDocument.empty()
        val readOnly = base.asReadOnly()
        assertTrue(readOnly.immutable)
        assertTrue(readOnly.schemaSupported)
        assertFalse(readOnly.writable)
        assertEquals(base.canonicalJson, readOnly.canonicalJson)
        assertEquals(base.hash, readOnly.hash)
        assertEquals(emptyList<String>(), readOnly.enabledNodeTypes())
        assertEquals(0.0, ToneCodec.read(readOnly).value("exposure"), 0.0)
        assertEquals(0.0, ToneCodec.compile(readOnly).value("exposure"), 0.0)
    }

    private fun assertThrows(
        type: Class<out Throwable>,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (t: Throwable) {
            if (type.isInstance(t)) return
            throw AssertionError("Expected ${type.simpleName} but got ${t::class.simpleName}", t)
        }
        throw AssertionError("Expected ${type.simpleName} but nothing was thrown")
    }
}
