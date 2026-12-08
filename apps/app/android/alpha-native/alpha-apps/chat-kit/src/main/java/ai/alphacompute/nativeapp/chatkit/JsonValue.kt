package ai.alphacompute.nativeapp.chatkit

import java.util.Locale

sealed interface JsonValue

data class JsonObject(val fields: Map<String, JsonValue>) : JsonValue {
    fun stringOrNull(key: String): String? = (fields[key] as? JsonString)?.value

    fun nonBlankStringOrNull(key: String): String? =
        stringOrNull(key)?.trim()?.takeIf { it.isNotEmpty() }

    fun intOrNull(key: String): Int? = (fields[key] as? JsonNumber)?.asIntOrNull()

    fun longOrNull(key: String): Long? = (fields[key] as? JsonNumber)?.asLongOrNull()

    fun doubleOrNull(key: String): Double? = (fields[key] as? JsonNumber)?.value

    fun boolOrNull(key: String): Boolean? = (fields[key] as? JsonBoolean)?.value

    fun objectOrNull(key: String): JsonObject? = fields[key] as? JsonObject

    fun arrayOrNull(key: String): JsonArray? = fields[key] as? JsonArray
}

data class JsonArray(val items: List<JsonValue>) : JsonValue {
    fun objects(): List<JsonObject> = items.mapNotNull { it as? JsonObject }

    fun strings(): List<String> = items.mapNotNull { (it as? JsonString)?.value }
}

data class JsonString(val value: String) : JsonValue

data class JsonNumber(val raw: String, val value: Double) : JsonValue {
    fun asLongOrNull(): Long? =
        raw.toLongOrNull() ?: if (value.isFinite() && value >= Long.MIN_VALUE.toDouble() && value <= Long.MAX_VALUE.toDouble()) {
            value.toLong()
        } else {
            null
        }

    fun asIntOrNull(): Int? =
        raw.toIntOrNull() ?: asLongOrNull()?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()
}

data class JsonBoolean(val value: Boolean) : JsonValue

data object JsonNull : JsonValue

object JsonParser {
    private const val MAX_DEPTH = 64

    fun parseOrNull(input: String?): JsonValue? {
        if (input.isNullOrBlank()) return null
        return runCatching { ParserState(input).parseRoot() }.getOrNull()
    }

    fun parseObjectOrNull(input: String?): JsonObject? = parseOrNull(input) as? JsonObject

    fun parseArrayOrNull(input: String?): JsonArray? = parseOrNull(input) as? JsonArray

    private class ParserState(private val src: String) {
        private var pos = 0

        fun parseRoot(): JsonValue {
            skipWhitespace()
            val value = parseValue(0)
            skipWhitespace()
            if (pos != src.length) throw IllegalArgumentException("Trailing JSON content at $pos")
            return value
        }

        private fun parseValue(depth: Int): JsonValue {
            if (depth > MAX_DEPTH) throw IllegalArgumentException("JSON nesting depth exceeded")
            skipWhitespace()
            if (pos >= src.length) throw IllegalArgumentException("Unexpected end of JSON")
            return when (src[pos]) {
                '{' -> parseObject(depth + 1)
                '[' -> parseArray(depth + 1)
                '"' -> JsonString(parseString())
                't' -> parseLiteral("true", JsonBoolean(true))
                'f' -> parseLiteral("false", JsonBoolean(false))
                'n' -> parseLiteral("null", JsonNull)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '${src[pos]}' at $pos")
            }
        }

        private fun parseObject(depth: Int): JsonObject {
            pos += 1
            skipWhitespace()
            val map = LinkedHashMap<String, JsonValue>()
            if (pos < src.length && src[pos] == '}') {
                pos += 1
                return JsonObject(map)
            }
            while (true) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') {
                    throw IllegalArgumentException("Expected object key at $pos")
                }
                val key = parseString()
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') {
                    throw IllegalArgumentException("Expected ':' at $pos")
                }
                pos += 1
                map[key] = parseValue(depth)
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated object")
                when (src[pos]) {
                    ',' -> pos += 1
                    '}' -> {
                        pos += 1
                        return JsonObject(map)
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
        }

        private fun parseArray(depth: Int): JsonArray {
            pos += 1
            skipWhitespace()
            val list = ArrayList<JsonValue>()
            if (pos < src.length && src[pos] == ']') {
                pos += 1
                return JsonArray(list)
            }
            while (true) {
                list.add(parseValue(depth))
                skipWhitespace()
                if (pos >= src.length) throw IllegalArgumentException("Unterminated array")
                when (src[pos]) {
                    ',' -> pos += 1
                    ']' -> {
                        pos += 1
                        return JsonArray(list)
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
        }

        private fun parseString(): String {
            pos += 1
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos]
                if (ch == '"') {
                    pos += 1
                    return sb.toString()
                }
                if (ch == '\\') {
                    pos += 1
                    if (pos >= src.length) throw IllegalArgumentException("Unterminated escape")
                    when (val esc = src[pos]) {
                        '"' -> { sb.append('"'); pos += 1 }
                        '\\' -> { sb.append('\\'); pos += 1 }
                        '/' -> { sb.append('/'); pos += 1 }
                        'b' -> { sb.append('\b'); pos += 1 }
                        'f' -> { sb.append('\u000C'); pos += 1 }
                        'n' -> { sb.append('\n'); pos += 1 }
                        'r' -> { sb.append('\r'); pos += 1 }
                        't' -> { sb.append('\t'); pos += 1 }
                        'u' -> {
                            if (pos + 4 >= src.length) throw IllegalArgumentException("Invalid unicode escape")
                            val hex = src.substring(pos + 1, pos + 5)
                            val code = hex.toIntOrNull(16) ?: throw IllegalArgumentException("Invalid hex escape")
                            sb.append(code.toChar())
                            pos += 5
                        }
                        else -> throw IllegalArgumentException("Unknown escape '\\$esc'")
                    }
                } else if (ch.code < 0x20) {
                    throw IllegalArgumentException("Unescaped control char in string")
                } else {
                    sb.append(ch)
                    pos += 1
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseLiteral(expected: String, result: JsonValue): JsonValue {
            if (!src.startsWith(expected, pos)) {
                throw IllegalArgumentException("Expected $expected at $pos")
            }
            pos += expected.length
            return result
        }

        private fun parseNumber(): JsonNumber {
            val start = pos
            if (src[pos] == '-') pos += 1
            if (pos >= src.length || src[pos] !in '0'..'9') {
                throw IllegalArgumentException("Invalid number at $start")
            }
            if (src[pos] == '0') {
                pos += 1
            } else {
                while (pos < src.length && src[pos] in '0'..'9') pos += 1
            }
            if (pos < src.length && src[pos] == '.') {
                pos += 1
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid fraction at $pos")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos += 1
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos += 1
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos += 1
                if (pos >= src.length || src[pos] !in '0'..'9') {
                    throw IllegalArgumentException("Invalid exponent at $pos")
                }
                while (pos < src.length && src[pos] in '0'..'9') pos += 1
            }
            val raw = src.substring(start, pos)
            val parsed = raw.toDoubleOrNull() ?: throw IllegalArgumentException("Unparseable number $raw")
            return JsonNumber(raw, parsed)
        }

        private fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\n', '\r', '\t' -> pos += 1
                    else -> return
                }
            }
        }
    }
}

object JsonWriter {
    fun escape(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).lowercase(Locale.ROOT).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    fun stringify(value: JsonValue): String = when (value) {
        is JsonNull -> "null"
        is JsonBoolean -> if (value.value) "true" else "false"
        is JsonNumber -> value.raw
        is JsonString -> "\"${escape(value.value)}\""
        is JsonArray -> value.items.joinToString(prefix = "[", postfix = "]", separator = ",") { stringify(it) }
        is JsonObject -> value.fields.entries.joinToString(prefix = "{", postfix = "}", separator = ",") { (k, v) ->
            "\"${escape(k)}\":${stringify(v)}"
        }
    }

    fun obj(block: JsonObjectBuilder.() -> Unit): String {
        val builder = JsonObjectBuilder()
        builder.block()
        return stringify(builder.build())
    }

    fun arr(items: List<JsonValue>): JsonArray = JsonArray(items)
}

class JsonObjectBuilder {
    private val map = LinkedHashMap<String, JsonValue>()

    fun put(key: String, value: String?) {
        map[key] = if (value == null) JsonNull else JsonString(value)
    }

    fun putIfNotNull(key: String, value: String?) {
        if (value != null) map[key] = JsonString(value)
    }

    fun put(key: String, value: Int) {
        map[key] = JsonNumber(value.toString(), value.toDouble())
    }

    fun put(key: String, value: Long) {
        map[key] = JsonNumber(value.toString(), value.toDouble())
    }

    fun put(key: String, value: Boolean) {
        map[key] = JsonBoolean(value)
    }

    fun put(key: String, value: JsonValue) {
        map[key] = value
    }

    fun putArray(key: String, block: JsonArrayBuilder.() -> Unit) {
        val builder = JsonArrayBuilder()
        builder.block()
        map[key] = builder.build()
    }

    fun build(): JsonObject = JsonObject(map)
}

class JsonArrayBuilder {
    private val items = ArrayList<JsonValue>()

    fun add(value: JsonValue) {
        items.add(value)
    }

    fun addObject(block: JsonObjectBuilder.() -> Unit) {
        val builder = JsonObjectBuilder()
        builder.block()
        items.add(builder.build())
    }

    fun build(): JsonArray = JsonArray(items)
}
