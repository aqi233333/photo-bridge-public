package com.photobridge.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class FrozenJsonTest {
    @Test
    fun canonicalSortsKeys() {
        assertEquals("""{"a":2,"b":1}""", FrozenJson.parse("""{"b":1,"a":2}""").canonical())
    }

    @Test
    fun nestedContainersCanonicalize() {
        assertEquals("""{"a":[1,{"b":true}]}""", FrozenJson.parse("""{ "a": [1, {"b": true}] }""").canonical())
    }

    @Test
    fun duplicateKeysAreRejected() {
        assertRejected("""{"a":1,"a":2}""")
    }

    @Test
    fun trailingDataIsRejected() {
        assertRejected("""{} {}""")
    }

    @Test
    fun depthLimitIsEnforced() {
        assertRejected("[".repeat(65) + "0" + "]".repeat(65))
    }

    @Test
    fun controlCharactersAreEscaped() {
        assertEquals("\"\\u0001\"", JsonString("\u0001").canonical())
    }

    @Test
    fun numbersKeepValueNotSpelling() {
        assertEquals("2.5", JsonNumber("2.50").canonical())
        assertEquals("0", JsonNumber("-0").canonical())
    }

    private fun assertRejected(text: String) {
        try {
            FrozenJson.parse(text)
            org.junit.Assert.fail("expected rejection: $text")
        } catch (expected: IllegalArgumentException) {
        }
    }
}
