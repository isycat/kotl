package com.sunnychung.lib.multiplatform.kotlite.compiler.embedded

import java.nio.charset.StandardCharsets

/**
 * Zero-dependency, deterministic, LF-only YAML 1.2 writer.
 *
 * Every document emitted strictly starts with `---\n`, ends with `\n...\n` (final 4 bytes
 * `2e 2e 2e 0a`), and never emits CR (`\r`) bytes.
 */
sealed interface YamlVal {
    data class Str(val value: String) : YamlVal
    data class Num(val value: Long) : YamlVal
    data class Bool(val value: Boolean) : YamlVal
    data object Null : YamlVal
    data class Seq(val items: List<YamlVal>) : YamlVal
    data class Map(val entries: LinkedHashMap<String, YamlVal>) : YamlVal {
        companion object {
            fun of(vararg pairs: Pair<String, YamlVal>): Map {
                val m = LinkedHashMap<String, YamlVal>(pairs.size)
                for ((k, v) in pairs) {
                    m[k] = v
                }
                return Map(m)
            }
        }
    }
}

object Yaml12Writer {

    fun emit(root: YamlVal.Map): String {
        val sb = StringBuilder(512)
        sb.append("---\n")
        if (root.entries.isEmpty()) {
            sb.append("{}\n")
        } else {
            writeMap(sb, root, indent = 0)
        }
        sb.append("...\n")
        return sb.toString()
    }

    fun emitBytes(root: YamlVal.Map): ByteArray = emit(root).toByteArray(StandardCharsets.UTF_8)

    private fun writeMap(sb: StringBuilder, map: YamlVal.Map, indent: Int) {
        val pad = " ".repeat(indent)
        for ((key, value) in map.entries) {
            sb.append(pad).append(formatKey(key)).append(':')
            when (value) {
                is YamlVal.Str -> sb.append(' ').append(formatScalarString(value.value)).append('\n')
                is YamlVal.Num -> sb.append(' ').append(value.value).append('\n')
                is YamlVal.Bool -> sb.append(' ').append(if (value.value) "true" else "false").append('\n')
                is YamlVal.Null -> sb.append(" null\n")
                is YamlVal.Seq -> {
                    if (value.items.isEmpty()) {
                        sb.append(" []\n")
                    } else {
                        sb.append('\n')
                        writeSeq(sb, value, indent + 2)
                    }
                }
                is YamlVal.Map -> {
                    if (value.entries.isEmpty()) {
                        sb.append(" {}\n")
                    } else {
                        sb.append('\n')
                        writeMap(sb, value, indent + 2)
                    }
                }
            }
        }
    }

    private fun writeSeq(sb: StringBuilder, seq: YamlVal.Seq, indent: Int) {
        val pad = " ".repeat(indent)
        for (item in seq.items) {
            when (item) {
                is YamlVal.Str -> sb.append(pad).append("- ").append(formatScalarString(item.value)).append('\n')
                is YamlVal.Num -> sb.append(pad).append("- ").append(item.value).append('\n')
                is YamlVal.Bool -> sb.append(pad).append("- ").append(if (item.value) "true" else "false").append('\n')
                is YamlVal.Null -> sb.append(pad).append("- null\n")
                is YamlVal.Seq -> {
                    if (item.items.isEmpty()) {
                        sb.append(pad).append("- []\n")
                    } else {
                        sb.append(pad).append("-\n")
                        writeSeq(sb, item, indent + 2)
                    }
                }
                is YamlVal.Map -> {
                    if (item.entries.isEmpty()) {
                        sb.append(pad).append("- {}\n")
                    } else {
                        var first = true
                        for ((k, v) in item.entries) {
                            if (first) {
                                sb.append(pad).append("- ").append(formatKey(k)).append(':')
                                first = false
                            } else {
                                sb.append(pad).append("  ").append(formatKey(k)).append(':')
                            }
                            when (v) {
                                is YamlVal.Str -> sb.append(' ').append(formatScalarString(v.value)).append('\n')
                                is YamlVal.Num -> sb.append(' ').append(v.value).append('\n')
                                is YamlVal.Bool -> sb.append(' ').append(if (v.value) "true" else "false").append('\n')
                                is YamlVal.Null -> sb.append(" null\n")
                                is YamlVal.Seq -> {
                                    if (v.items.isEmpty()) {
                                        sb.append(" []\n")
                                    } else {
                                        sb.append('\n')
                                        writeSeq(sb, v, indent + 4)
                                    }
                                }
                                is YamlVal.Map -> {
                                    if (v.entries.isEmpty()) {
                                        sb.append(" {}\n")
                                    } else {
                                        sb.append('\n')
                                        writeMap(sb, v, indent + 4)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun formatKey(key: String): String =
        if (isPlainSafeKey(key)) key else quoteDouble(key)

    private fun isPlainSafeKey(s: String): Boolean {
        if (s.isEmpty()) return false
        return s.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' } &&
            !isReservedScalar(s) && !looksNumeric(s)
    }

    private fun formatScalarString(s: String): String {
        if (isPlainSafeString(s)) return s
        return quoteDouble(s)
    }

    private fun isPlainSafeString(s: String): Boolean {
        if (s.isEmpty()) return false
        if (s.first().isWhitespace() || s.last().isWhitespace()) return false
        if (isReservedScalar(s) || looksNumeric(s)) return false
        if (s == "---" || s == "...") return false
        for (c in s) {
            if (c < ' ' || c == '\u007F') return false
            if (c in ":#{}[],&*!|>'\"%@`\\?") return false
        }
        if (s.startsWith("-")) return false
        return true
    }

    private fun isReservedScalar(s: String): Boolean = when (s.lowercase()) {
        "true", "false", "null", "~", "yes", "no", "on", "off", ".nan", ".inf", "-.inf", "+.inf" -> true
        else -> false
    }

    private fun looksNumeric(s: String): Boolean {
        val body = if (s.startsWith("+") || s.startsWith("-")) s.substring(1) else s
        if (body.isEmpty()) return false
        return body[0].isDigit() || body.startsWith(".")
    }

    private fun quoteDouble(s: String): String {
        val out = StringBuilder(s.length + 2)
        out.append('"')
        for (c in s) {
            when (c) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c.code < 0x20 || c.code == 0x7F) {
                    out.append("\\u%04x".format(c.code))
                } else {
                    out.append(c)
                }
            }
        }
        out.append('"')
        return out.toString()
    }
}
