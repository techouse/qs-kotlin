package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.constants.HexTable
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime

/** A collection of utility methods used by the library. */
internal object Utils {
    internal const val MAX_SAFE_ARRAY_INDEX =
        io.github.techouse.qskotlin.internal.MAX_SAFE_ARRAY_INDEX

    internal typealias WeakIdentityTable<V> =
        io.github.techouse.qskotlin.internal.WeakIdentityTable<V>

    internal typealias OverflowMeta = io.github.techouse.qskotlin.internal.OverflowMeta

    internal typealias ConflictMeta = io.github.techouse.qskotlin.internal.ConflictMeta

    internal typealias HybridIdentityMap = io.github.techouse.qskotlin.internal.HybridIdentityMap

    internal typealias OverflowMap = io.github.techouse.qskotlin.internal.OverflowMap

    internal typealias ConflictMap = io.github.techouse.qskotlin.internal.ConflictMap

    internal typealias ConflictList = io.github.techouse.qskotlin.internal.ConflictList

    internal typealias MergeBudget = io.github.techouse.qskotlin.internal.MergeBudget

    internal typealias CopyState = io.github.techouse.qskotlin.internal.CopyState

    internal typealias CopyTask = io.github.techouse.qskotlin.internal.CopyTask

    internal typealias MergePairKey = io.github.techouse.qskotlin.internal.MergePairKey

    internal fun parseCanonicalIndex(key: Any?): Long? =
        io.github.techouse.qskotlin.internal.parseCanonicalIndex(key)

    internal fun parseGeneratedIndex(key: Any?, maxDigits: Int): Long? =
        io.github.techouse.qskotlin.internal.parseGeneratedIndex(key, maxDigits)

    internal fun isLazyIterable(value: Any?): Boolean =
        io.github.techouse.qskotlin.internal.isLazyIterable(value)

    internal fun isUnwalked(value: Any?): Boolean =
        io.github.techouse.qskotlin.internal.isUnwalked(value)

    internal fun setMergeCandidates(value: Set<*>): Collection<*> =
        io.github.techouse.qskotlin.internal.setMergeCandidates(value)

    internal fun iterableFacet(value: Any?, state: CopyState?): Iterable<*>? =
        io.github.techouse.qskotlin.internal.iterableFacet(value, state)

    internal fun resolveReplacement(value: Any?, copyState: CopyState?): Any? =
        io.github.techouse.qskotlin.internal.resolveReplacement(value, copyState)

    internal fun copyTopLevelInputEntries(
        input: Map<*, *>,
        state: CopyState,
    ): List<Pair<String, Any?>> =
        io.github.techouse.qskotlin.internal.copyTopLevelInputEntries(input, state)

    internal fun copyInputValue(
        rootValue: Any?,
        state: CopyState,
        record: Boolean = false,
    ): Any? = io.github.techouse.qskotlin.internal.copyInputValue(rootValue, state, record)

    internal fun getOverflowMaxIndex(map: Map<*, *>): Long? =
        io.github.techouse.qskotlin.internal.getOverflowMaxIndex(map)

    internal fun isNamedOverflow(map: Map<*, *>): Boolean =
        io.github.techouse.qskotlin.internal.isNamedOverflow(map)

    internal fun markNamedOverflow(map: MutableMap<Any?, Any?>) =
        io.github.techouse.qskotlin.internal.markNamedOverflow(map)

    internal fun getOverflowGeneratedIndices(map: Map<*, *>): MutableSet<Long>? =
        io.github.techouse.qskotlin.internal.getOverflowGeneratedIndices(map)

    internal fun getOverflowGeneratedKeyRefs(map: Map<*, *>): MutableSet<String>? =
        io.github.techouse.qskotlin.internal.getOverflowGeneratedKeyRefs(map)

    internal fun setOverflowMeta(
        map: MutableMap<Any?, Any?>,
        maxIndex: Long,
        generatedIndices: MutableSet<Long>? = null,
        generatedKeyRefs: MutableSet<String>? = null,
    ) =
        io.github.techouse.qskotlin.internal.setOverflowMeta(
            map,
            maxIndex,
            generatedIndices,
            generatedKeyRefs,
        )

    internal fun isConflict(value: Any?): Boolean =
        io.github.techouse.qskotlin.internal.isConflict(value)

    internal fun getConflictMaxIndex(map: Map<*, *>): Long? =
        io.github.techouse.qskotlin.internal.getConflictMaxIndex(map)

    internal fun setConflictMaxIndex(map: MutableMap<Any?, Any?>, maxIndex: Long) =
        io.github.techouse.qskotlin.internal.setConflictMaxIndex(map, maxIndex)

    internal fun listToOverflowMap(values: List<Any?>): OverflowMap =
        io.github.techouse.qskotlin.internal.listToOverflowMap(values)

    internal fun ownedCopyOfOverflow(value: Any?): Any? =
        io.github.techouse.qskotlin.internal.ownedCopyOfOverflow(value)

    internal fun isFalsyPrimitiveForMerge(value: Any?): Boolean =
        io.github.techouse.qskotlin.internal.isFalsyPrimitiveForMerge(value)

    internal fun listLimitExceeded(limit: Int): IndexOutOfBoundsException =
        io.github.techouse.qskotlin.internal.listLimitExceeded(limit)

    internal fun isOpaqueObject(value: Any?): Boolean =
        io.github.techouse.qskotlin.internal.isOpaqueObject(value)

    fun merge(
        target: Any?,
        source: Any?,
        options: DecodeOptions = DecodeOptions(),
        copyState: CopyState? = null,
        activePairs: MutableSet<MergePairKey>? = null,
        owned: MutableSet<Any>? = null,
    ): Any? = Merge.merge(target, source, options, copyState, activePairs, owned)

    fun compact(
        root: MutableMap<String, Any?>,
        allowSparseLists: Boolean = false,
        copyState: CopyState? = null,
    ): MutableMap<String, Any?> =
        io.github.techouse.qskotlin.internal.compact(root, allowSparseLists, copyState)

    fun isOverflow(value: Any?): Boolean = io.github.techouse.qskotlin.internal.isOverflow(value)

    fun combine(a: Any?, b: Any?, limit: Int, throwOnLimitExceeded: Boolean = false): Any =
        io.github.techouse.qskotlin.internal.combine(a, b, limit, throwOnLimitExceeded)

    fun appendInPlace(a: Any?, b: Any?, limit: Int): Boolean =
        io.github.techouse.qskotlin.internal.appendInPlace(a, b, limit)

    fun <T> combine(a: Any?, b: Any?): List<T> = io.github.techouse.qskotlin.internal.combine(a, b)

    /**
     * A Kotlin representation of the deprecated JavaScript escape function
     * https://developer.mozilla.org/en-US/docs/web/javascript/reference/global_objects/escape
     */
    @Deprecated("Use URLEncoder.encode instead")
    fun escape(str: String, format: Format = Format.RFC3986): String {
        val buffer = StringBuilder()

        for (i in str.indices) {
            val c = str[i].code

            // These 69 characters are safe for escaping
            // ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@*_+-./
            if (
                (c in 0x30..0x39) || // 0-9
                    (c in 0x41..0x5A) || // A-Z
                    (c in 0x61..0x7A) || // a-z
                    c == 0x40 || // @
                    c == 0x2A || // *
                    c == 0x5F || // _
                    c == 0x2D || // -
                    c == 0x2B || // +
                    c == 0x2E || // .
                    c == 0x2F || // /
                    (format == Format.RFC1738 && (c == 0x28 || c == 0x29)) // ( )
            ) {
                buffer.append(str[i])
                continue
            }

            if (c < 256) {
                buffer.append('%')
                buffer.append(c.toString(16).padStart(2, '0').uppercase())
                continue
            }

            buffer.append("%u")
            buffer.append(c.toString(16).padStart(4, '0').uppercase())
        }

        return buffer.toString()
    }

    /**
     * A Kotlin representation of the deprecated JavaScript unescape function
     * https://developer.mozilla.org/en-US/docs/web/javascript/reference/global_objects/unescape
     */
    @Deprecated("Use URLDecoder.decode instead")
    fun unescape(str: String): String = unescapeFrom(str, 0, StringBuilder(str.length))

    private tailrec fun unescapeFrom(str: String, i: Int, buffer: StringBuilder): String {
        if (i >= str.length) return buffer.toString()

        if (str[i] == '%') {
            val unicode = str.getOrNull(i + 1) == 'u'
            val end = i + if (unicode) 6 else 3 // "%uXXXX" or "%XX"
            // Truncated or non-hex escapes leave '%' as a literal.
            val code =
                if (end <= str.length) {
                    str.substring(if (unicode) i + 2 else i + 1, end).toIntOrNull(16)
                } else null
            if (code != null) {
                buffer.append(code.toChar())
                return unescapeFrom(str, end, buffer)
            }
        }

        buffer.append(str[i])
        return unescapeFrom(str, i + 1, buffer)
    }

    /** The maximum length of a segment to encode in a single pass. */
    private const val SEGMENT_LIMIT = 1024

    /** Decode raw bytes to a String using the supplied charset, replacing malformed input. */
    private fun decodeBytes(bytes: ByteArray, charset: Charset): String =
        if (charset == StandardCharsets.UTF_8) {
            val decoder =
                charset
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } else {
            String(bytes, charset)
        }

    /** Extract bytes from a ByteBuffer without mutating its position. */
    private fun byteBufferToArray(buffer: ByteBuffer): ByteArray {
        val dup = buffer.duplicate()
        val out = ByteArray(dup.remaining())
        dup.get(out)
        return out
    }

    /** Coerce ByteArray/ByteBuffer to String using the supplied charset; null otherwise. */
    internal fun bytesToString(value: Any?, charset: Charset): String? =
        when (value) {
            is ByteArray -> decodeBytes(value, charset)
            is ByteBuffer -> decodeBytes(byteBufferToArray(value), charset)
            else -> null
        }

    /**
     * ISO-8859-1 percent-encoding, like the JavaScript `escape` that Node `qs` builds on: ASCII
     * letters, digits and `@*_-./` stay, `+` becomes `%2B` (a literal `+` decodes back to a space),
     * and every other Latin-1 character becomes `%XX`. Parentheses are always encoded, in every
     * [Format]. A character outside Latin-1 becomes one numeric entity per code point, the way
     * browsers write it (`&#128512;` for a surrogate pair), and a lone surrogate becomes U+FFFD.
     */
    private fun encodeLatin1(str: String): String {
        val out = StringBuilder(str.length + 16)
        var i = 0
        while (i < str.length) {
            val ch = str[i]
            val c = ch.code
            when {
                c == 0x2B -> out.append("%2B")
                (c in 0x30..0x39) ||
                    (c in 0x41..0x5A) ||
                    (c in 0x61..0x7A) ||
                    c == 0x40 || // @
                    c == 0x2A || // *
                    c == 0x5F || // _
                    c == 0x2D || // -
                    c == 0x2E || // .
                    c == 0x2F -> out.append(ch) // /
                c < 0x100 -> out.append(HexTable[c])
                else -> {
                    var codePoint = c
                    if (ch.isHighSurrogate() && i + 1 < str.length && str[i + 1].isLowSurrogate()) {
                        codePoint = Character.toCodePoint(ch, str[i + 1])
                        i++
                    } else if (ch.isSurrogate()) {
                        codePoint = 0xFFFD
                    }
                    out.append("%26%23").append(codePoint).append("%3B")
                }
            }
            i++
        }
        return out.toString()
    }

    /** Whether [encode] writes the code unit [c] as it is. */
    private fun keptAsIs(c: Int, format: Format): Boolean =
        when (c) {
            0x2D, // -
            0x2E, // .
            0x5F, // _
            in 0x30..0x39, // 0-9
            in 0x41..0x5A, // A-Z
            in 0x61..0x7A -> true // a-z
            0x7E -> format != Format.WHATWG // ~
            0x2A -> format == Format.WHATWG // *
            0x28,
            0x29 -> format == Format.RFC1738 // ( )
            else -> false
        }

    /**
     * Encodes a value into a URL-encoded string.
     *
     * @param value The value to encode.
     * @param charset The character set to use for encoding. Defaults to UTF-8.
     * @param format The encoding format to use. Defaults to RFC 3986.
     * @return The encoded string.
     */
    fun encode(
        value: Any?,
        charset: Charset? = StandardCharsets.UTF_8,
        format: Format? = Format.RFC3986,
    ): String {
        val charset = charset ?: StandardCharsets.UTF_8
        val format = format ?: Format.RFC3986

        // These cannot be encoded; a Path is written as its text
        if ((value is Iterable<*> && !isPath(value)) || value is Map<*, *> || value is Undefined) {
            return ""
        }

        val str =
            when (value) {
                is ByteBuffer -> bytesToString(value, charset)
                is ByteArray -> bytesToString(value, charset)
                null -> null
                else -> JsNumber.toJsString(value)
            }

        if (str.isNullOrEmpty()) {
            return ""
        }

        if (charset == StandardCharsets.ISO_8859_1) {
            return encodeLatin1(str)
        }

        // Most strings need no escapes, and are returned as they are.
        var kept = 0
        while (kept < str.length && keptAsIs(str[kept].code, format)) kept++
        if (kept == str.length) return str

        val buffer = StringBuilder().append(str, 0, kept)

        var j = kept
        while (j < str.length) {
            var end = minOf(j + SEGMENT_LIMIT, str.length)
            if (end < str.length) {
                val last = str[end - 1]
                val next = str[end]
                // Avoid splitting a surrogate pair across segment boundaries.
                if (last in '\uD800'..'\uDBFF' && next in '\uDC00'..'\uDFFF') {
                    end -= 1 // keep surrogate pair together
                }
            }
            val segment = str.substring(j, end)

            var i = 0
            while (i < segment.length) {
                val c = segment[i].code

                if (keptAsIs(c, format)) {
                    buffer.append(segment[i])
                    i++
                    continue
                }

                when {
                    c < 0x80 -> { // ASCII
                        buffer.append(HexTable[c])
                        i++
                        continue
                    }

                    c < 0x800 -> { // 2 bytes
                        buffer.append(HexTable[0xC0 or (c shr 6)])
                        buffer.append(HexTable[0x80 or (c and 0x3F)])
                        i++
                        continue
                    }

                    c in 0xD800..0xDBFF -> { // high surrogate
                        if (i + 1 < segment.length) {
                            val nextC = segment[i + 1].code
                            if (nextC in 0xDC00..0xDFFF) {
                                val codePoint =
                                    0x10000 + (((c - 0xD800) shl 10) or (nextC - 0xDC00))
                                buffer.append(HexTable[0xF0 or (codePoint shr 18)])
                                buffer.append(HexTable[0x80 or ((codePoint shr 12) and 0x3F)])
                                buffer.append(HexTable[0x80 or ((codePoint shr 6) and 0x3F)])
                                buffer.append(HexTable[0x80 or (codePoint and 0x3F)])
                                i += 2
                                continue
                            }
                        }
                        // Lone high surrogate: emit U+FFFD replacement bytes without consuming
                        // the next code unit (matching URLSearchParams and TextEncoder).
                        buffer.append("%EF%BF%BD")
                        i++
                        continue
                    }

                    c in 0xDC00..0xDFFF -> { // lone low surrogate
                        buffer.append("%EF%BF%BD")
                        i++
                        continue
                    }

                    else -> { // 3 bytes
                        buffer.append(HexTable[0xE0 or (c shr 12)])
                        buffer.append(HexTable[0x80 or ((c shr 6) and 0x3F)])
                        buffer.append(HexTable[0x80 or (c and 0x3F)])
                        i++
                        continue
                    }
                }
            }

            j = end
        }

        return buffer.toString()
    }

    /**
     * Decodes a URL-encoded string into its original form.
     *
     * @param str The URL-encoded string to decode.
     * @param charset The character set to use for decoding. Defaults to UTF-8.
     * @return The decoded string, or null if the input is null.
     */
    fun decode(str: String?, charset: Charset? = StandardCharsets.UTF_8): String? {
        if (str == null) return null

        // With no '%' there is no escape to expand in either charset, so only '+' -> ' ' remains.
        if (str.indexOf('%') == -1) {
            return if (str.indexOf('+') == -1) str else str.replace('+', ' ')
        }

        val strWithoutPlus = str.replace('+', ' ')

        if (charset == StandardCharsets.ISO_8859_1) {
            return try {
                @Suppress("DEPRECATION")
                strWithoutPlus.replace(Regex("%[0-9a-f]{2}", RegexOption.IGNORE_CASE)) { match ->
                    unescape(match.value)
                }
            } catch (_: Exception) {
                strWithoutPlus
            }
        }

        return try {
            URLDecoder.decode(strWithoutPlus, charset?.name() ?: StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            strWithoutPlus
        }
    }

    /**
     * Applies a function to a value or each element in an Iterable. If the value is an Iterable,
     * the function is applied to each element. If the value is a single item, the function is
     * applied directly.
     *
     * @param value The value or Iterable to apply the function to.
     * @param fn The function to apply.
     * @return The result of applying the function, or null if the input is null.
     */
    fun <T> apply(value: Any?, fn: (T) -> T): Any? =
        when (value) {
            is Iterable<*> -> {
                @Suppress("UNCHECKED_CAST") (value as Iterable<T>).map(fn)
            }

            else -> {
                @Suppress("UNCHECKED_CAST") fn(value as T)
            }
        }

    /**
     * Checks if a value is a non-nullish primitive type. A non-nullish primitive is defined as a
     * String, Number, Boolean, Enum, Instant, LocalDateTime, or URI. If `skipNulls` is true, empty
     * Strings and URIs are also considered non-nullish.
     *
     * @param value The value to check.
     * @param skipNulls If true, empty Strings and URIs are not considered non-nullish.
     * @return True if the value is a non-nullish primitive, false otherwise.
     */
    fun isNonNullishPrimitive(value: Any?, skipNulls: Boolean = false): Boolean =
        when (value) {
            is String -> if (skipNulls) value.isNotEmpty() else true
            is Number,
            is Boolean,
            is Enum<*>,
            is Instant,
            is LocalDateTime -> true
            is URI -> if (skipNulls) value.toString().isNotEmpty() else true
            // a Path is one value, although it iterates over its names
            is Iterable<*> -> isPath(value)
            is Map<*, *>,
            is Undefined -> false
            null -> false
            // any other array is written item by item
            else -> value is ByteArray || !value.javaClass.isArray
        }

    /**
     * Checks if a value is empty. A value is considered empty if it is null, Undefined, an empty
     * String, an empty Iterable, or an empty Map.
     *
     * @param value The value to check.
     * @return True if the value is empty, false otherwise.
     */
    fun isEmpty(value: Any?): Boolean =
        when (value) {
            null,
            is Undefined -> true
            is String -> value.isEmpty()
            is Iterable<*> -> !value.iterator().hasNext()
            is Map<*, *> -> value.isEmpty()
            else -> false
        }

    /**
     * Interpret numeric entities in a string, converting them to their Unicode characters.
     *
     * Follows Node `qs` `6.17.2` (Decision A): a number above U+10FFFF, and a surrogate half that
     * is not part of a pair, decode to U+FFFD, as HTML does. Two entities that write a high and a
     * low surrogate (older ISO-8859-1 `stringify` output) combine into one code point. Digit runs
     * are parsed with a bound, so an entity with thousands of digits cannot overflow.
     *
     * @param str The input string potentially containing numeric entities.
     * @return A new string with numeric entities replaced by their corresponding characters.
     */
    fun interpretNumericEntities(str: String): String {
        if (str.length < 4) return str
        val first = str.indexOf("&#")
        if (first == -1) return str

        return interpretEntitiesFrom(str, 0, StringBuilder(str.length))
    }

    private const val MAX_UNICODE_CODE_POINT = 0x10FFFF
    private const val REPLACEMENT_CHARACTER = '\uFFFD'

    /** A decimal numeric entity (`&#digits;`): its bounded value and the end index. */
    private class NumericEntity(val value: Int, val end: Int)

    /**
     * Reads `&#digits;` at [i]. The value is `-1` when it is above U+10FFFF, however many digits it
     * has. Returns `null` when there is no entity at [i].
     */
    private fun numericEntityAt(str: String, i: Int): NumericEntity? {
        if (i + 2 >= str.length || str[i] != '&' || str[i + 1] != '#') return null
        val start = i + 2
        val end = digitsEnd(str, start)
        // Needs at least one ASCII digit and a terminating ';'.
        if (end == start || end >= str.length || str[end] != ';') return null
        return NumericEntity(digitsValue(str, start, end), end + 1)
    }

    private tailrec fun interpretEntitiesFrom(str: String, i: Int, sb: StringBuilder): String {
        val n = str.length
        if (i >= n) return sb.toString()

        val entity = if (str[i] == '&') numericEntityAt(str, i) else null
        if (entity == null) {
            sb.append(str[i])
            return interpretEntitiesFrom(str, i + 1, sb)
        }

        val code = entity.value
        var next = entity.end
        when {
            code < 0 -> sb.append(REPLACEMENT_CHARACTER)
            code > 0xFFFF -> sb.appendCodePoint(code)
            code in 0xD800..0xDFFF -> {
                // Older ISO-8859-1 `stringify` output wrote an astral character as two
                // surrogate-half entities. A lone surrogate half is not a character.
                val low = if (code <= 0xDBFF) numericEntityAt(str, next) else null
                if (low != null && low.value in 0xDC00..0xDFFF) {
                    sb.append(code.toChar()).append(low.value.toChar())
                    next = low.end
                } else {
                    sb.append(REPLACEMENT_CHARACTER)
                }
            }
            else -> sb.append(code.toChar())
        }
        return interpretEntitiesFrom(str, next, sb)
    }

    private tailrec fun digitsEnd(str: String, j: Int): Int =
        if (j < str.length && str[j] in '0'..'9') digitsEnd(str, j + 1) else j

    // Bounded ASCII decimal accumulation; short-circuits past 0x10FFFF before Int overflow.
    private tailrec fun digitsValue(str: String, from: Int, end: Int, acc: Int = 0): Int {
        if (from >= end) return acc
        val next = acc * 10 + (str[from] - '0')
        return if (next > MAX_UNICODE_CODE_POINT) -1 else digitsValue(str, from + 1, end, next)
    }
}
