package org.localmesh.router.core

/**
 * Pure-Kotlin lightweight JSON parser and encoder with zero Android stub dependencies,
 * so both runtime bridge calls and JVM unit tests behave identically.
 */
object MiniJson {

    fun parse(input: String): Any? {
        val parser = Parser(input)
        val value = parser.parseValue()
        parser.skipWhitespace()
        if (!parser.isAtEnd()) {
            throw IllegalArgumentException("Unexpected trailing JSON content at index ${parser.index}")
        }
        return value
    }

    @Suppress("UNCHECKED_CAST")
    fun parseObject(input: String): Map<String, Any?> {
        val parsed = parse(input)
        return parsed as? Map<String, Any?>
            ?: throw IllegalArgumentException("Expected JSON object")
    }

    fun stringify(value: Any?): String {
        val sb = StringBuilder(128)
        appendValue(sb, value)
        return sb.toString()
    }

    fun quote(text: String): String {
        val sb = StringBuilder(text.length + 2)
        appendString(sb, text)
        return sb.toString()
    }

    private fun appendValue(sb: StringBuilder, value: Any?) {
        when (value) {
            null -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> {
                if (value is Double && (!value.isFinite())) {
                    sb.append("null")
                } else if (value is Float && (!value.isFinite())) {
                    sb.append("null")
                } else {
                    sb.append(value.toString())
                }
            }
            is String -> appendString(sb, value)
            is Map<*, *> -> {
                sb.append('{')
                var first = true
                for ((k, v) in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendString(sb, k.toString())
                    sb.append(':')
                    appendValue(sb, v)
                }
                sb.append('}')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    appendValue(sb, item)
                }
                sb.append(']')
            }
            else -> appendString(sb, value.toString())
        }
    }

    private fun appendString(sb: StringBuilder, text: String) {
        sb.append('"')
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        sb.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    private class Parser(private val src: String) {
        var index: Int = 0

        fun isAtEnd(): Boolean = index >= src.length

        fun skipWhitespace() {
            while (index < src.length) {
                when (src[index]) {
                    ' ', '\t', '\r', '\n' -> index++
                    else -> return
                }
            }
        }

        fun parseValue(): Any? {
            skipWhitespace()
            if (isAtEnd()) throw IllegalArgumentException("Unexpected end of JSON")
            return when (val ch = src[index]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> parseLiteral("true", true)
                'f' -> parseLiteral("false", false)
                'n' -> parseLiteral("null", null)
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '$ch' at index $index")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            index++ // '{'
            val map = LinkedHashMap<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                index++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') {
                    throw IllegalArgumentException("Expected string key at index $index")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at index $index")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            index++ // '['
            val list = ArrayList<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                index++
                return list
            }
            while (true) {
                list.add(parseValue())
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at index $index")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (index < src.length) {
                val ch = src[index++]
                if (ch == '"') return sb.toString()
                if (ch == '\\') {
                    if (index >= src.length) throw IllegalArgumentException("Unterminated escape sequence")
                    when (val esc = src[index++]) {
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        '/' -> sb.append('/')
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (index + 4 > src.length) {
                                throw IllegalArgumentException("Invalid unicode escape at index $index")
                            }
                            val hex = src.substring(index, index + 4)
                            index += 4
                            val code = hex.toIntOrNull(16)
                                ?: throw IllegalArgumentException("Invalid unicode hex '$hex'")
                            sb.append(code.toChar())
                        }
                        else -> throw IllegalArgumentException("Invalid escape '\\$esc' at index $index")
                    }
                } else {
                    sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated JSON string")
        }

        private fun parseNumber(): Number {
            val start = index
            if (peek() == '-') index++
            if (isAtEnd()) throw IllegalArgumentException("Invalid number at index $start")
            if (peek() == '0') {
                index++
            } else {
                if (peek() !in '1'..'9') throw IllegalArgumentException("Invalid number at index $start")
                while (!isAtEnd() && peek() in '0'..'9') index++
            }
            var isFloat = false
            if (!isAtEnd() && peek() == '.') {
                isFloat = true
                index++
                if (isAtEnd() || peek() !in '0'..'9') throw IllegalArgumentException("Invalid fraction at index $start")
                while (!isAtEnd() && peek() in '0'..'9') index++
            }
            if (!isAtEnd() && (peek() == 'e' || peek() == 'E')) {
                isFloat = true
                index++
                if (!isAtEnd() && (peek() == '+' || peek() == '-')) index++
                if (isAtEnd() || peek() !in '0'..'9') throw IllegalArgumentException("Invalid exponent at index $start")
                while (!isAtEnd() && peek() in '0'..'9') index++
            }
            val token = src.substring(start, index)
            return if (isFloat) {
                token.toDouble()
            } else {
                val asLong = token.toLongOrNull() ?: throw IllegalArgumentException("Number overflow: $token")
                if (asLong in Int.MIN_VALUE..Int.MAX_VALUE) asLong.toInt() else asLong
            }
        }

        private fun parseLiteral(expected: String, result: Any?): Any? {
            if (!src.startsWith(expected, index)) {
                throw IllegalArgumentException("Expected '$expected' at index $index")
            }
            index += expected.length
            return result
        }

        private fun peek(): Char? = if (index < src.length) src[index] else null

        private fun expect(expected: Char) {
            if (isAtEnd() || src[index] != expected) {
                throw IllegalArgumentException("Expected '$expected' at index $index")
            }
            index++
        }
    }
}

fun Map<String, Any?>.optString(key: String, default: String = ""): String =
    when (val v = this[key]) {
        null -> default
        is String -> v
        else -> v.toString()
    }

fun Map<String, Any?>.optInt(key: String, default: Int = 0): Int =
    when (val v = this[key]) {
        is Number -> v.toInt()
        is String -> v.trim().toIntOrNull() ?: default
        else -> default
    }

fun Map<String, Any?>.optLong(key: String, default: Long = 0L): Long =
    when (val v = this[key]) {
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: default
        else -> default
    }

fun Map<String, Any?>.optBoolean(key: String, default: Boolean = false): Boolean =
    when (val v = this[key]) {
        is Boolean -> v
        is String -> v.equals("true", ignoreCase = true)
        is Number -> v.toInt() != 0
        else -> default
    }

@Suppress("UNCHECKED_CAST")
fun Map<String, Any?>.optObject(key: String): Map<String, Any?>? =
    this[key] as? Map<String, Any?>

fun Map<String, Any?>.optList(key: String): List<Any?> =
    this[key] as? List<*> ?: emptyList()
