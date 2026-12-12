package ai.alphacompute.os.settings.bridge

sealed class SettingsJsonValue {
    data class Obj(val entries: Map<String, SettingsJsonValue>) : SettingsJsonValue() {
        fun get(key: String): SettingsJsonValue? = entries[key]
        fun obj(key: String): Obj? = entries[key] as? Obj
        fun arr(key: String): Arr? = entries[key] as? Arr
        fun str(key: String): String? = (entries[key] as? Str)?.value
        fun bool(key: String): Boolean? = (entries[key] as? Bool)?.value
        fun long(key: String): Long? = (entries[key] as? Num)?.toLongOrNull()
        fun int(key: String): Int? = (entries[key] as? Num)?.toIntOrNull()
        fun double(key: String): Double? = (entries[key] as? Num)?.toDoubleOrNull()
    }

    data class Arr(val items: List<SettingsJsonValue>) : SettingsJsonValue() {
        fun objects(): List<Obj> = items.mapNotNull { it as? Obj }
        fun strings(): List<String> = items.mapNotNull { (it as? Str)?.value }
    }

    data class Str(val value: String) : SettingsJsonValue()

    data class Num(val raw: String) : SettingsJsonValue() {
        fun toLongOrNull(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.toLong()
        fun toIntOrNull(): Int? = raw.toIntOrNull() ?: toLongOrNull()?.toInt()
        fun toDoubleOrNull(): Double? = raw.toDoubleOrNull()
    }

    data class Bool(val value: Boolean) : SettingsJsonValue()
    data object Null : SettingsJsonValue()
}

object SettingsJson {
    fun parse(raw: String?): SettingsJsonValue? {
        if (raw.isNullOrBlank()) return null
        val parser = Parser(raw)
        val value = parser.parseValue() ?: return null
        parser.skipWhitespace()
        return if (parser.isAtEnd()) value else null
    }

    fun parseObject(raw: String?): SettingsJsonValue.Obj? = parse(raw) as? SettingsJsonValue.Obj

    fun parseArray(raw: String?): SettingsJsonValue.Arr? = parse(raw) as? SettingsJsonValue.Arr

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
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        return sb.toString()
    }

    fun quote(value: String): String = "\"${escape(value)}\""

    fun obj(vararg pairs: Pair<String, String?>): String = buildString {
        append('{')
        var first = true
        for ((key, encodedValue) in pairs) {
            if (encodedValue == null) continue
            if (!first) append(',')
            first = false
            append(quote(key))
            append(':')
            append(encodedValue)
        }
        append('}')
    }

    fun stringArray(values: List<String>): String = buildString {
        append('[')
        values.forEachIndexed { index, item ->
            if (index > 0) append(',')
            append(quote(item))
        }
        append(']')
    }

    fun encode(value: SettingsJsonValue): String = when (value) {
        is SettingsJsonValue.Null -> "null"
        is SettingsJsonValue.Bool -> if (value.value) "true" else "false"
        is SettingsJsonValue.Num -> value.raw
        is SettingsJsonValue.Str -> quote(value.value)
        is SettingsJsonValue.Arr -> value.items.joinToString(prefix = "[", postfix = "]") { encode(it) }
        is SettingsJsonValue.Obj -> value.entries.entries.joinToString(prefix = "{", postfix = "}") { (k, v) ->
            "${quote(k)}:${encode(v)}"
        }
    }

    private class Parser(private val src: String) {
        private var pos = 0

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length && src[pos] in " \r\n\t") {
                pos += 1
            }
        }

        fun parseValue(depth: Int = 0): SettingsJsonValue? {
            if (depth > 64) return null
            skipWhitespace()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> parseObj(depth + 1)
                '[' -> parseArr(depth + 1)
                '"' -> parseString()?.let { SettingsJsonValue.Str(it) }
                't' -> parseLiteral("true", SettingsJsonValue.Bool(true))
                'f' -> parseLiteral("false", SettingsJsonValue.Bool(false))
                'n' -> parseLiteral("null", SettingsJsonValue.Null)
                '-', in '0'..'9' -> parseNumber()
                else -> null
            }
        }

        private fun parseObj(depth: Int): SettingsJsonValue.Obj? {
            pos += 1
            skipWhitespace()
            val map = LinkedHashMap<String, SettingsJsonValue>()
            if (pos < src.length && src[pos] == '}') {
                pos += 1
                return SettingsJsonValue.Obj(map)
            }
            while (pos < src.length) {
                skipWhitespace()
                if (pos >= src.length || src[pos] != '"') return null
                val key = parseString() ?: return null
                if (key in map) return null
                skipWhitespace()
                if (pos >= src.length || src[pos] != ':') return null
                pos += 1
                val value = parseValue(depth) ?: return null
                map[key] = value
                skipWhitespace()
                if (pos >= src.length) return null
                when (src[pos]) {
                    ',' -> pos += 1
                    '}' -> {
                        pos += 1
                        return SettingsJsonValue.Obj(map)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseArr(depth: Int): SettingsJsonValue.Arr? {
            pos += 1
            skipWhitespace()
            val items = mutableListOf<SettingsJsonValue>()
            if (pos < src.length && src[pos] == ']') {
                pos += 1
                return SettingsJsonValue.Arr(items)
            }
            while (pos < src.length) {
                val value = parseValue(depth) ?: return null
                items.add(value)
                skipWhitespace()
                if (pos >= src.length) return null
                when (src[pos]) {
                    ',' -> pos += 1
                    ']' -> {
                        pos += 1
                        return SettingsJsonValue.Arr(items)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun parseString(): String? {
            if (pos >= src.length || src[pos] != '"') return null
            pos += 1
            val sb = StringBuilder()
            while (pos < src.length) {
                val ch = src[pos]
                pos += 1
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= src.length) return null
                        val esc = src[pos]
                        pos += 1
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > src.length) return null
                                val hex = src.substring(pos, pos + 4)
                                if (hex.any { it !in "0123456789ABCDEFabcdef" }) return null
                                sb.append(hex.toInt(16).toChar())
                                pos += 4
                            }
                            else -> return null
                        }
                    }
                    else -> {
                        if (ch.code < 0x20) return null
                        sb.append(ch)
                    }
                }
            }
            return null
        }

        private fun parseLiteral(expected: String, result: SettingsJsonValue): SettingsJsonValue? {
            if (src.startsWith(expected, pos)) {
                pos += expected.length
                return result
            }
            return null
        }

        private fun parseNumber(): SettingsJsonValue.Num? {
            val start = pos
            if (pos < src.length && src[pos] == '-') pos += 1
            if (pos >= src.length || src[pos] !in '0'..'9') return null
            if (src[pos] == '0') {
                pos += 1
            } else {
                while (pos < src.length && src[pos] in '0'..'9') pos += 1
            }
            if (pos < src.length && src[pos] == '.') {
                pos += 1
                if (pos >= src.length || src[pos] !in '0'..'9') return null
                while (pos < src.length && src[pos] in '0'..'9') pos += 1
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                pos += 1
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos += 1
                if (pos >= src.length || src[pos] !in '0'..'9') return null
                while (pos < src.length && src[pos] in '0'..'9') pos += 1
            }
            return SettingsJsonValue.Num(src.substring(start, pos))
        }
    }
}
