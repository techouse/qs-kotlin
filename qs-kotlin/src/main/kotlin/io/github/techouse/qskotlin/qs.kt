@file:JvmName("QS")
@file:JvmMultifileClass

package io.github.techouse.qskotlin

import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.enums.Sentinel
import io.github.techouse.qskotlin.internal.ArrayView
import io.github.techouse.qskotlin.internal.Decoder
import io.github.techouse.qskotlin.internal.Encoder
import io.github.techouse.qskotlin.internal.JsNumber
import io.github.techouse.qskotlin.internal.SparseList
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.internal.isPath
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.github.techouse.qskotlin.models.Undefined
import io.github.techouse.qskotlin.models.ValueEncoder
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.IdentityHashMap

private fun hasStructuredSyntax(key: String, allowDots: Boolean): Boolean =
    when {
        key.indexOf('[') >= 0 -> true
        !allowDots -> false
        key.indexOf('.') >= 0 -> true
        key.indexOf('%') < 0 -> false
        else -> key.contains("%2E") || key.contains("%2e")
    }

/**
 * Decode a query [String] or a [Map] into a [Map<String, Any?>].
 *
 * Top-level map keys are converted to strings. When a non-string key collides after conversion, the
 * last value wins. Distinct equal-text string keys from identity maps are merged in the map's
 * iteration order.
 *
 * @param input [Any?] the query string or Map to decode
 * @param options [DecodeOptions] optional decoder settings
 * @return [Map<String, Any?>] the decoded Map
 * @throws IllegalArgumentException if the input is not a String or Map
 * @throws IndexOutOfBoundsException if a limit is exceeded with
 *   [DecodeOptions.throwOnLimitExceeded], or if merging repeated references to one container visits
 *   too many entries
 */
@Throws(IllegalArgumentException::class, IndexOutOfBoundsException::class)
@JvmOverloads
fun decode(input: Any?, options: DecodeOptions? = null): Map<String, Any?> {
    val options = options ?: DecodeOptions()

    if (input !is String? && input !is Map<*, *>?) {
        throw IllegalArgumentException("The input must be a String or a Map<String, Any?>")
    }

    if (
        input == null ||
            (input is String && input.isEmpty()) ||
            (input is Map<*, *> && input.isEmpty())
    ) {
        return emptyMap()
    }

    val decodeFromString = input is String

    // Only input or a custom decoder can put one container in several places.
    val budget = if (input is Map<*, *> || options.hasCustomDecoder) Utils.MergeBudget() else null

    val tempObj: MutableMap<String, Any?>? =
        if (input is String) Decoder.parseQueryStringValues(input, options, budget) else null
    // Callback values can be borrowed containers, including cyclic graphs and results of
    // previous decodes. Give their merges the same ownership and cycle tracking as Map input.
    var holdsContainer = false
    var holdsUndefined = false
    if (tempObj != null) {
        for (value in tempObj.values) {
            if (value is String) continue
            if (value is Map<*, *> || value is Iterable<*>) holdsContainer = true
            else if (value is Undefined) holdsUndefined = true
        }
    }
    val copyState =
        if (tempObj == null || holdsContainer)
            Utils.CopyState(budget = budget, decoderMaps = tempObj != null)
        else null
    if (decodeFromString && tempObj != null && options.hasCustomDecoder && copyState != null) {
        // Detach custom-decoder Maps and Lists together through one CopyState before either
        // compaction or merging, preserving aliases, cycles, metadata, and untouched Sets.
        for (entry in tempObj.entries) {
            val value = entry.value
            if (value is Map<*, *> || value is List<*>) {
                val copy = Utils.copyInputValue(value, copyState)
                if (copy != null && budget?.isBuilt(value) == true) budget.rememberBuilt(copy)
                entry.setValue(copy)
            }
        }
    }
    val structuredEntries: List<Pair<String, Any?>>? =
        if (input is Map<*, *>) Utils.copyTopLevelInputEntries(input, copyState!!) else null
    // The items `comma` splits a value of map input into are input too.
    if (options.comma) budget?.commaInput = structuredEntries

    if (decodeFromString && tempObj?.isNotEmpty() == true) {
        val allowDots = options.getAllowDots
        val hasAnyStructuredSyntax = tempObj.keys.any { key -> hasStructuredSyntax(key, allowDots) }
        if (!hasAnyStructuredSyntax) {
            // Compaction removes `Undefined` and rewrites containers; a map with neither is done.
            return if (copyState == null && !holdsUndefined) tempObj
            else Utils.compact(tempObj, options.allowSparseLists, copyState)
        }
    }

    var obj = mutableMapOf<String, Any?>()
    // Containers this decode created, which merging may update in place instead of copying again.
    val owned: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

    val hasEntries =
        if (decodeFromString) tempObj?.isNotEmpty() == true
        else structuredEntries?.isNotEmpty() == true

    if (hasEntries) {
        val structuredRoots =
            if (decodeFromString) {
                val entries = tempObj!!
                val scannedContainers: MutableSet<Any> =
                    Collections.newSetFromMap(IdentityHashMap())
                // Highest list length an all-empty `[]` chain may spread over slots 0 until n.
                var maxDenseEmptyListLen = 0

                fun decodeDots(segment: String): String =
                    if (options.getDecodeDotInKeys && segment.contains("%2E", ignoreCase = true))
                        segment.replace("%2E", ".", ignoreCase = true)
                    else segment

                fun MutableSet<String>.addLeadingStructuredRoots(key: String) {
                    // Depth errors must surface from parseKeys in input order, not from here.
                    val segments =
                        Decoder.splitKeyIntoSegments(
                            originalKey = key,
                            allowDots = options.getAllowDots,
                            maxDepth = options.depth,
                            strictDepth = false,
                        )
                    val first =
                        segments.firstOrNull()
                            ?: run {
                                add(key)
                                return
                            }
                    if (!first.startsWith('[')) {
                        add(first)
                        return
                    }
                    if (first != "[]") {
                        add(decodeDots(Decoder.stripWrappingBrackets(first)).ifEmpty { "0" })
                        return
                    }
                    // Without list parsing, `[]` is the object key "0".
                    if (!options.parseLists) {
                        add("0")
                        return
                    }

                    var m = 0
                    while (m < segments.size && segments[m] == "[]") m++
                    if (m < segments.size) {
                        // `[][n]...` merges into root slot n; anything else into slot "0".
                        val next = segments[m]
                        val decodedNext = decodeDots(Decoder.stripWrappingBrackets(next))
                        val isBracketedNumeric =
                            Utils.parseCanonicalIndex(decodedNext) != null && next != decodedNext
                        add(if (isBracketedNumeric) decodedNext else "0")
                        return
                    }

                    // An all-empty chain spreads its (combined) value over root slots.
                    val value = entries[key]
                    when {
                        options.allowEmptyLists &&
                            (value == "" || (options.strictNullHandling && value == null)) -> Unit
                        value is Map<*, *> && Utils.isOverflow(value) ->
                            if (scannedContainers.add(value)) {
                                for (k in value.keys) {
                                    if (k is String && Utils.parseCanonicalIndex(k) != null) add(k)
                                }
                            }
                        value is SparseList ->
                            if (scannedContainers.add(value)) {
                                for (index in value.definedIndices()) add(index.toString())
                            }
                        value is List<*> ->
                            maxDenseEmptyListLen = maxOf(maxDenseEmptyListLen, value.size)
                        // Scalars, plain Maps and other Iterables (never iterated) fill slot "0".
                        else -> maxDenseEmptyListLen = maxOf(maxDenseEmptyListLen, 1)
                    }
                }

                buildSet {
                    for (key in entries.keys) {
                        val bracketIndex = key.indexOf('[').takeIf { it >= 0 } ?: Int.MAX_VALUE
                        val hasPercent = key.indexOf('%') >= 0
                        val dotIndex =
                            if (options.getAllowDots) {
                                key.indexOf('.').takeIf { it >= 0 } ?: Int.MAX_VALUE
                            } else {
                                Int.MAX_VALUE
                            }
                        val encodedDotIndex =
                            if (options.getAllowDots && hasPercent) {
                                minOf(
                                    key.indexOf("%2E").takeIf { it >= 0 } ?: Int.MAX_VALUE,
                                    key.indexOf("%2e").takeIf { it >= 0 } ?: Int.MAX_VALUE,
                                )
                            } else {
                                Int.MAX_VALUE
                            }

                        val splitAt = minOf(bracketIndex, dotIndex, encodedDotIndex)
                        if (splitAt != Int.MAX_VALUE) {
                            if (splitAt == 0) {
                                addLeadingStructuredRoots(key)
                            } else {
                                add(key.substring(0, splitAt))
                            }
                        }
                    }
                    if (maxDenseEmptyListLen > 0) {
                        for (key in entries.keys) {
                            val index = Utils.parseCanonicalIndex(key) ?: continue
                            if (index < maxDenseEmptyListLen) add(key)
                        }
                    }
                }
            } else {
                emptySet()
            }

        fun processEntry(key: String, value: Any?) {
            if (decodeFromString) {
                val hasStructuredKeySyntax = hasStructuredSyntax(key, options.getAllowDots)

                if (!hasStructuredKeySyntax && key !in structuredRoots && key !in obj) {
                    obj[key] = value
                    return
                }
            }

            // An empty key adds nothing. (Its `null` must not be merged as a value.)
            val parsed =
                Decoder.parseKeys(key, value, options, decodeFromString, copyState) ?: return

            // A leading [index] beyond the limit is an overflow list fragment. Merge it
            // into the root object so later root collisions combine by key instead of
            // appending to that fragment as though the entire query were a list.
            if (obj.isEmpty() && parsed is MutableMap<*, *> && !Utils.isOverflow(parsed)) {
                @Suppress("UNCHECKED_CAST")
                obj = parsed as MutableMap<String, Any?>
                owned.add(obj)
                return
            }

            val activePairs = if (copyState != null) HashSet<Utils.MergePairKey>() else null
            @Suppress("UNCHECKED_CAST")
            obj =
                Utils.merge(obj, parsed, options, copyState, activePairs, owned)
                    as MutableMap<String, Any?>
        }

        if (decodeFromString) {
            // JavaScript visits array-index property names in ascending order before bracket
            // and dot keys. Move only the plain names that collide with a structured root
            // (canonical indices are always plain). Preserve Kotlin order for unrelated keys.
            val entries = tempObj!!
            val first =
                entries.keys
                    .mapNotNull { key ->
                        val index = Utils.parseCanonicalIndex(key)
                        if (index != null && index < 4_294_967_295L && key in structuredRoots) {
                            index to key
                        } else {
                            null
                        }
                    }
                    .sortedBy { it.first }
                    .mapTo(LinkedHashSet()) { it.second }
            for (key in first) processEntry(key, entries[key])
            for ((key, value) in entries) {
                if (key !in first) processEntry(key, value)
            }
        } else {
            for ((key, value) in structuredEntries!!) {
                processEntry(key, value)
            }
        }
    }

    return Utils.compact(obj, options.allowSparseLists, copyState)
}

/**
 * Encode a [Map], [Iterable] or array into a query string.
 *
 * Arrays are written like lists. A [ByteArray] is one value, its bytes decoded as text. A
 * [java.nio.file.Path] is one value too, written as its `toString()` although it is an [Iterable].
 *
 * @param data [Any?] the data to encode
 * @param options [EncodeOptions] optional encoder settings
 * @return [String] the encoded query string
 */
@Throws(IndexOutOfBoundsException::class)
@JvmOverloads
fun encode(data: Any?, options: EncodeOptions? = null): String {
    val options = options ?: EncodeOptions()

    if (data == null) return ""

    // An array is read like a List. A Path, although Iterable, is a single value like any other.
    val root: Any = ArrayView.of(data) ?: data
    var obj: Map<String, Any?> =
        when {
            root is Map<*, *> -> root.mapKeys { JsNumber.toJsString(it.key) }
            root is Iterable<*> && !isPath(root) ->
                buildMap {
                    var i = 0
                    for (v in root) put((i++).toString(), v)
                }

            else -> emptyMap()
        }

    val payload = StringBuilder()
    var hasPayload = false

    fun appendPart(part: Any?) {
        if (hasPayload) {
            payload.append(options.delimiter.value)
        }
        payload.append(part.toString())
        hasPayload = true
    }

    if (obj.isEmpty()) {
        return ""
    }

    var objKeys: List<*>? = null
    var effectiveFilter = options.filter

    when (val filter = options.filter) {
        is FunctionFilter -> {
            try {
                val filtered = filter.function("", obj)
                @Suppress("UNCHECKED_CAST")
                if (filtered is Map<*, *>) {
                    obj = filtered as Map<String, Any?>
                }
            } catch (_: Exception) {
                // Handle function execution error
            }
        }

        is IterableFilter -> {
            val copied = filter.iterable.toList()
            objKeys = if (options.sort != null) copied.sortedWith(options.sort) else copied
            effectiveFilter = IterableFilter(objKeys)
        }

        else -> {
            // No filter applied
        }
    }

    if (objKeys == null) {
        objKeys = obj.keys.toList()
        if (options.sort != null) {
            objKeys = objKeys.sortedWith(options.sort)
        }
    }

    val valueEncoder: ValueEncoder? =
        when {
            !options.encode -> null
            options.getListFormat == ListFormat.COMMA -> options::encodeCommaElement
            else -> options::getEncoder
        }

    for (i: Int in objKeys.indices) {
        val key: Any? = objKeys[i]

        if (key !is String? || (obj[key] == null && options.skipNulls)) {
            continue
        }

        val encodedKey = if (options.encodeDotInKeys) key?.replace(".", "%2E") else key
        val encoded: Any =
            Encoder.encode(
                data = obj[key],
                undefined = !obj.containsKey(key),
                prefix = encodedKey,
                generateArrayPrefix = options.getListFormat.generator,
                commaRoundTrip =
                    options.getListFormat.generator == ListFormat.COMMA.generator &&
                        options.commaRoundTrip == true,
                commaCompactNulls =
                    options.getListFormat.generator == ListFormat.COMMA.generator &&
                        options.commaCompactNulls,
                allowEmptyLists = options.allowEmptyLists,
                strictNullHandling = options.strictNullHandling,
                skipNulls = options.skipNulls,
                encodeDotInKeys = options.encodeDotInKeys,
                encoder = valueEncoder,
                serializeDate = options.customDateSerializer,
                filter = effectiveFilter,
                sort = options.sort,
                allowDots = options.getAllowDots,
                format = options.format,
                formatter = options.formatter,
                encodeValuesOnly = options.encodeValuesOnly,
                charset = options.charset,
                addQueryPrefix = options.addQueryPrefix,
                depth = options.depth,
                hasCustomEncoder = options.hasCustomEncoder,
            )

        when (encoded) {
            is Iterable<*> -> {
                for (part in encoded) {
                    appendPart(part)
                }
            }
            else -> appendPart(encoded)
        }
    }

    val payloadHasText = payload.isNotEmpty()
    // Nothing was serialized, so there is no prefix and no sentinel either (as in Node qs).
    if (!payloadHasText) return ""

    val out: StringBuilder = StringBuilder()

    if (options.addQueryPrefix) {
        out.append('?')
    }

    if (options.charsetSentinel) {
        when (options.charset) {
            // encodeURIComponent('&#10003') - numeric entity checkmark
            StandardCharsets.ISO_8859_1 -> out.append(Sentinel.ISO)
            // encodeURIComponent('✓')
            StandardCharsets.UTF_8 -> out.append(Sentinel.CHARSET)
        }
        out.append(options.delimiter.value)
    }

    out.append(payload)

    return out.toString()
}
