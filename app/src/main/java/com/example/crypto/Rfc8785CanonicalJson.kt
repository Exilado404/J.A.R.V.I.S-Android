package com.example.crypto

import org.json.JSONArray
import org.json.JSONObject

/**
 * Serialização JSON canônica determinística conforme RFC 8785 (JCS).
 */
object Rfc8785CanonicalJson {

    fun canonicalize(jsonObject: JSONObject): String {
        val sb = StringBuilder()
        writeObject(jsonObject, sb)
        return sb.toString()
    }

    fun canonicalize(rawJson: String): String {
        val trimmed = rawJson.trim()
        return when {
            trimmed.startsWith("{") -> canonicalize(JSONObject(trimmed))
            trimmed.startsWith("[") -> {
                val sb = StringBuilder()
                writeArray(JSONArray(trimmed), sb)
                sb.toString()
            }
            else -> trimmed
        }
    }

    private fun writeObject(obj: JSONObject, sb: StringBuilder) {
        sb.append('{')
        val keys = obj.keys().asSequence().toList().sorted()
        keys.forEachIndexed { index, key ->
            if (index > 0) sb.append(',')
            writeEscapedString(key, sb)
            sb.append(':')
            writeValue(obj.get(key), sb)
        }
        sb.append('}')
    }

    private fun writeArray(arr: JSONArray, sb: StringBuilder) {
        sb.append('[')
        for (i in 0 until arr.length()) {
            if (i > 0) sb.append(',')
            writeValue(arr.get(i), sb)
        }
        sb.append(']')
    }

    private fun writeValue(value: Any?, sb: StringBuilder) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is JSONObject -> writeObject(value, sb)
            is JSONArray -> writeArray(value, sb)
            is Boolean -> sb.append(if (value) "true" else "false")
            is Int -> sb.append(value.toString())
            is Long -> sb.append(value.toString())
            is Double -> {
                if (value.isNaN() || value.isInfinite()) {
                    throw IllegalArgumentException("Valores NaN/Infinity não são válidos em RFC 8785.")
                }
                if (value == -0.0 || value == 0.0) {
                    sb.append("0")
                } else if (value % 1.0 == 0.0 && value in Long.MIN_VALUE.toDouble()..Long.MAX_VALUE.toDouble()) {
                    sb.append(value.toLong().toString())
                } else {
                    sb.append(value.toString())
                }
            }
            is Float -> writeValue(value.toDouble(), sb)
            is Number -> sb.append(value.toString())
            else -> writeEscapedString(value.toString(), sb)
        }
    }

    private fun writeEscapedString(str: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in str) {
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
                        sb.append("\\u%04x".format(ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }
}
