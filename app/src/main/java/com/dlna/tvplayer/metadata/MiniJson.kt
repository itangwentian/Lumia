package com.dlna.tvplayer.metadata

/**
 * 精简 JSON 解析与序列化（纯 Kotlin，无 Android 依赖，便于单测与本地元数据持久化）。
 * 解析结果统一为 Map<String, Any?>、List<Any?>、String、Double、Boolean、null。
 */
object MiniJson {

    fun parse(text: String): Any? {
        val parser = Parser(text)
        parser.skipWhitespace()
        if (parser.atEnd()) return null
        val value = parser.readValue()
        parser.skipWhitespace()
        return value
    }

    fun stringify(value: Any?): String = StringBuilder().also { write(it, value) }.toString()

    private fun write(out: StringBuilder, value: Any?) {
        when (value) {
            null -> out.append("null")
            is String -> writeString(out, value)
            is Boolean -> out.append(if (value) "true" else "false")
            is Int, is Long -> out.append(value.toString())
            is Float, is Double -> {
                val number = (value as Number).toDouble()
                if (number.isFinite()) out.append(number.toString()) else out.append("null")
            }
            is Map<*, *> -> {
                out.append('{')
                var first = true
                for ((key, item) in value) {
                    if (!first) out.append(',')
                    first = false
                    writeString(out, key.toString())
                    out.append(':')
                    write(out, item)
                }
                out.append('}')
            }
            is Iterable<*> -> {
                out.append('[')
                var first = true
                for (item in value) {
                    if (!first) out.append(',')
                    first = false
                    write(out, item)
                }
                out.append(']')
            }
            else -> writeString(out, value.toString())
        }
    }

    private fun writeString(out: StringBuilder, value: String) {
        out.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> {
                    if (ch < ' ') {
                        out.append("\\u")
                        out.append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        out.append(ch)
                    }
                }
            }
        }
        out.append('"')
    }

    private class Parser(private val text: String) {
        private var index = 0

        fun atEnd(): Boolean = index >= text.length

        fun skipWhitespace() {
            while (index < text.length && text[index].isWhitespace()) index++
        }

        fun readValue(): Any? {
            skipWhitespace()
            if (atEnd()) return null
            return when (val ch = text[index]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't' -> readLiteral("true", true)
                'f' -> readLiteral("false", false)
                'n' -> readLiteral("null", null)
                else -> if (ch == '-' || ch.isDigit()) readNumber() else {
                    index++
                    null
                }
            }
        }

        private fun readObject(): Map<String, Any?> {
            val result = LinkedHashMap<String, Any?>()
            index++ // {
            skipWhitespace()
            if (peek() == '}') {
                index++
                return result
            }
            while (index < text.length) {
                skipWhitespace()
                if (peek() != '"') {
                    if (!skipToNextEntry('}')) break
                    continue
                }
                val key = readString()
                skipWhitespace()
                if (peek() == ':') index++
                result[key] = readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    '}' -> {
                        index++
                        break
                    }
                    else -> {
                        if (!skipToNextEntry('}')) break
                    }
                }
            }
            return result
        }

        private fun readArray(): List<Any?> {
            val result = ArrayList<Any?>()
            index++ // [
            skipWhitespace()
            if (peek() == ']') {
                index++
                return result
            }
            while (index < text.length) {
                skipWhitespace()
                result += readValue()
                skipWhitespace()
                when (peek()) {
                    ',' -> index++
                    ']' -> {
                        index++
                        break
                    }
                    else -> {
                        if (!skipToNextEntry(']')) break
                    }
                }
            }
            return result
        }

        /** 容错跳过非法片段，避免某处脏数据导致整份 JSON 解析失败。 */
        private fun skipToNextEntry(terminator: Char): Boolean {
            var inString = false
            var escaped = false
            while (index < text.length) {
                val ch = text[index]
                index++
                if (inString) {
                    when {
                        escaped -> escaped = false
                        ch == '\\' -> escaped = true
                        ch == '"' -> inString = false
                    }
                    continue
                }
                when (ch) {
                    '"' -> inString = true
                    ',' -> return true
                    terminator -> {
                        index--
                        return false
                    }
                }
            }
            return false
        }

        private fun peek(): Char? = if (index < text.length) text[index] else null

        private fun readString(): String {
            val out = StringBuilder()
            index++ // opening quote
            while (index < text.length) {
                val ch = text[index++]
                when (ch) {
                    '"' -> return out.toString()
                    '\\' -> {
                        if (atEnd()) break
                        when (val escaped = text[index++]) {
                            '"' -> out.append('"')
                            '\\' -> out.append('\\')
                            '/' -> out.append('/')
                            'b' -> out.append('\b')
                            'f' -> out.append('\u000C')
                            'n' -> out.append('\n')
                            'r' -> out.append('\r')
                            't' -> out.append('\t')
                            'u' -> {
                                if (index + 4 <= text.length) {
                                    val hex = text.substring(index, index + 4)
                                    val code = hex.toIntOrNull(16)
                                    if (code != null) {
                                        out.append(code.toChar())
                                        index += 4
                                    } else {
                                        out.append(escaped)
                                    }
                                }
                            }
                            else -> out.append(escaped)
                        }
                    }
                    else -> out.append(ch)
                }
            }
            return out.toString()
        }

        private fun readLiteral(literal: String, value: Any?): Any? {
            if (text.startsWith(literal, index)) {
                index += literal.length
                return value
            }
            index++
            return null
        }

        private fun readNumber(): Double? {
            val start = index
            if (peek() == '-') index++
            while (index < text.length) {
                val ch = text[index]
                if (ch.isDigit() || ch == '.' || ch == 'e' || ch == 'E' || ch == '+' || ch == '-') {
                    index++
                } else {
                    break
                }
            }
            return text.substring(start, index).toDoubleOrNull()
        }
    }
}

internal fun Any?.asJsonMap(): Map<String, Any?>? = this as? Map<String, Any?>

internal fun Map<String, Any?>.jsonString(key: String): String? = when (val value = this[key]) {
    is String -> value
    is Number -> {
        val number = value.toDouble()
        if (number == number.toLong().toDouble()) number.toLong().toString() else value.toString()
    }
    else -> null
}

internal fun Map<String, Any?>.jsonObject(key: String): Map<String, Any?>? = this[key] as? Map<String, Any?>

internal fun Map<String, Any?>.jsonArray(key: String): List<Any?>? = this[key] as? List<Any?>

internal fun Map<String, Any?>.jsonDouble(key: String): Double? = when (val value = this[key]) {
    is Number -> value.toDouble()
    is String -> value.trim().toDoubleOrNull()
    else -> null
}

internal fun Map<String, Any?>.jsonInt(key: String): Int? = when (val value = this[key]) {
    is Number -> value.toInt()
    is String -> value.trim().toIntOrNull()
    else -> null
}

internal fun Map<String, Any?>.jsonStringList(key: String): List<String> {
    return when (val value = this[key]) {
        is List<*> -> value.mapNotNull { item ->
            when (item) {
                is String -> item.trim().takeIf { it.isNotEmpty() }
                else -> null
            }
        }
        is String -> listOf(value.trim()).filter { it.isNotEmpty() }
        else -> emptyList()
    }
}
