package com.photobridge.core.model

import java.math.BigDecimal
import java.util.Collections

sealed interface JsonValue {
    fun canonical(): String
}

class JsonObject(
    values: Map<String, JsonValue>,
) : JsonValue {
    val members: Map<String, JsonValue> = Collections.unmodifiableMap(LinkedHashMap(values))

    operator fun get(key: String): JsonValue? = members[key]

    override fun canonical() =
        members.toSortedMap().entries.joinToString(",", "{", "}") {
            JsonString(it.key).canonical() + ":" + it.value.canonical()
        }
}

class JsonArray(
    values: List<JsonValue>,
) : JsonValue {
    val values: List<JsonValue> = Collections.unmodifiableList(values.toList())

    override fun canonical() = values.joinToString(",", "[", "]") { it.canonical() }
}

data class JsonString(
    val value: String,
) : JsonValue {
    override fun canonical(): String =
        buildString {
            append('"')
            for (c in value) {
                when (c) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    else -> if (c.code < 32 || c.isSurrogate()) append("\\u" + c.code.toString(16).padStart(4, '0')) else append(c)
                }
            }
            append('"')
        }
}

class JsonNumber(
    token: String,
) : JsonValue {
    val value: BigDecimal

    init {
        require(token.length <= 256 && NUMBER.matches(token)) { "Invalid JSON number" }
        value = BigDecimal(token).stripTrailingZeros()
        require(kotlin.math.abs(value.scale().toLong()) <= 10000 && value.precision() <= 256) { "Numeric complexity limit" }
    }

    override fun canonical() = if (value.signum() == 0) "0" else value.toString()

    companion object {
        private val NUMBER = Regex("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")
    }
}

data class JsonBoolean(
    val value: Boolean,
) : JsonValue {
    override fun canonical() = value.toString()
}

data object JsonNull : JsonValue {
    override fun canonical() = "null"
}

object FrozenJson {
    fun parse(text: String): JsonValue {
        require(text.length <= 2_000_000)
        return Parser(text).parse()
    }

    private class Parser(
        private val text: String,
    ) {
        private var offset = 0

        fun parse(): JsonValue {
            val result = value(0)
            whitespace()
            require(offset == text.length) { "Trailing JSON data" }
            return result
        }

        private fun whitespace() {
            while (offset < text.length && text[offset] in " \r\n\t") offset++
        }

        private fun value(depth: Int): JsonValue {
            require(depth <= 64)
            whitespace()
            require(offset < text.length)
            return when (text[offset]) {
                '{' -> {
                    offset++
                    whitespace()
                    val entries = linkedMapOf<String, JsonValue>()
                    if (take('}')) {
                        JsonObject(entries)
                    } else {
                        do {
                            whitespace()
                            val key = string()
                            whitespace()
                            require(take(':'))
                            require(!entries.containsKey(key)) { "Duplicate JSON key" }
                            entries[key] = value(depth + 1)
                            whitespace()
                        } while (take(','))
                        require(take('}'))
                        JsonObject(entries)
                    }
                }
                '[' -> {
                    offset++
                    whitespace()
                    val entries = mutableListOf<JsonValue>()
                    if (take(']')) {
                        JsonArray(entries)
                    } else {
                        do {
                            entries += value(depth + 1)
                            whitespace()
                        } while (take(','))
                        require(take(']'))
                        JsonArray(entries)
                    }
                }
                '"' -> JsonString(string())
                't' -> {
                    literal("true")
                    JsonBoolean(true)
                }
                'f' -> {
                    literal("false")
                    JsonBoolean(false)
                }
                'n' -> {
                    literal("null")
                    JsonNull
                }
                else -> {
                    val start = offset
                    while (offset < text.length && text[offset] in "-+0123456789.eE") offset++
                    require(offset > start)
                    JsonNumber(text.substring(start, offset))
                }
            }
        }

        private fun literal(value: String) {
            require(text.startsWith(value, offset))
            offset += value.length
        }

        private fun take(c: Char): Boolean =
            if (offset < text.length && text[offset] == c) {
                offset++
                true
            } else {
                false
            }

        private fun string(): String {
            require(take('"'))
            return buildString {
                var closed = false
                while (offset < text.length) {
                    val c = text[offset++]
                    if (c == '"') {
                        closed = true
                        break
                    }
                    require(c.code >= 32)
                    if (c != '\\') {
                        append(c)
                    } else {
                        require(offset < text.length)
                        when (val escape = text[offset++]) {
                            '"', '\\', '/' -> append(escape)
                            'b' -> append('\b')
                            'f' -> append('\u000c')
                            'n' -> append('\n')
                            'r' -> append('\r')
                            't' -> append('\t')
                            'u' -> {
                                require(offset + 4 <= text.length)
                                require(text.substring(offset, offset + 4).all { it in "0123456789abcdefABCDEF" })
                                append(text.substring(offset, offset + 4).toInt(16).toChar())
                                offset += 4
                            }
                            else -> error("Invalid JSON escape")
                        }
                    }
                }
                require(closed) { "Unterminated JSON string" }
            }
        }
    }
}
