@file:JvmName("QS")
@file:JvmMultifileClass

package io.github.techouse.qskotlin

import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.enums.Sentinel
import io.github.techouse.qskotlin.internal.Decoder
import io.github.techouse.qskotlin.internal.Encoder
import io.github.techouse.qskotlin.internal.JsNumber
import io.github.techouse.qskotlin.internal.MergeBudget
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.github.techouse.qskotlin.models.ValueEncoder
import java.nio.charset.StandardCharsets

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
 *   [DecodeOptions.throwOnLimitExceeded], or if the input holds one container in several places and
 *   merging visits too many entries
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
    // Only these inputs can hold a container twice.
    val budget =
        if (!decodeFromString || options.hasCustomDecoder) MergeBudget(!decodeFromString) else null
    val copyState: Utils.CopyState? =
        if (!decodeFromString) Utils.CopyState(budget = budget) else null

    val tempObj: MutableMap<String, Any?>? =
        if (input is String) Decoder.parseQueryStringValues(input, options, budget) else null
    val structuredEntries: List<Pair<String, Any?>>? =
        if (input is Map<*, *>) Utils.copyTopLevelInputEntries(input, copyState!!) else null

    // Nothing needs counting while merging if no container can be in two places.
    val merging = budget?.takeIf { it.mayShare }
    copyState?.budget = merging
    if (options.comma) merging?.commaInput = structuredEntries

    if (decodeFromString && tempObj?.isNotEmpty() == true) {
        val allowDots = options.getAllowDots
        val hasAnyStructuredSyntax = tempObj.keys.any { key -> hasStructuredSyntax(key, allowDots) }
        if (!hasAnyStructuredSyntax) {
            return Utils.compact(tempObj, options.allowSparseLists)
        }
    }

    var obj = mutableMapOf<String, Any?>()

    val hasEntries =
        if (decodeFromString) tempObj?.isNotEmpty() == true
        else structuredEntries?.isNotEmpty() == true

    if (hasEntries) {
        val structuredRoots =
            if (decodeFromString) {
                fun leadingStructuredRoot(key: String): String {
                    val segments =
                        Decoder.splitKeyIntoSegments(
                            originalKey = key,
                            allowDots = options.getAllowDots,
                            maxDepth = options.depth,
                            strictDepth = options.strictDepth,
                        )
                    val first = segments.firstOrNull() ?: return key
                    if (!first.startsWith('[')) return first

                    val cleanRoot = Decoder.stripWrappingBrackets(first)
                    // `[]` parses as a top-level list, which merges through index "0".
                    return cleanRoot.ifEmpty { "0" }
                }

                buildSet {
                    for (key in tempObj!!.keys) {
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
                                add(leadingStructuredRoot(key))
                            } else {
                                add(key.substring(0, splitAt))
                            }
                        }
                    }
                }
            } else {
                emptySet()
            }

        fun processEntry(key: String, value: Any?) {
            if (decodeFromString) {
                val hasStructuredKeySyntax = hasStructuredSyntax(key, options.getAllowDots)

                if (!hasStructuredKeySyntax && key !in structuredRoots) {
                    obj[key] = value
                    return
                }
            }

            val parsed =
                Decoder.parseKeys(key, value, options, decodeFromString, copyState, merging)

            if (obj.isEmpty() && parsed is MutableMap<*, *>) {
                @Suppress("UNCHECKED_CAST")
                obj = parsed as MutableMap<String, Any?>
                return
            }

            // Structured-input active-pair cycle guard (post-v6.17.1 safety exception from
            // 6b64e77, Decision D6); disabled (null) on query-string decodes.
            val activePairs = if (!decodeFromString) HashSet<Utils.MergePairKey>() else null
            @Suppress("UNCHECKED_CAST")
            obj =
                Utils.merge(obj, parsed, options, copyState, activePairs, merging)
                    as MutableMap<String, Any?>
        }

        if (decodeFromString) {
            for ((key, value) in tempObj!!) {
                processEntry(key, value)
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
 * Encode a [Map] or [Iterable] into a query string.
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

    var obj: Map<String, Any?> =
        when (data) {
            is Map<*, *> -> data.mapKeys { JsNumber.toJsString(it.key) }
            is Iterable<*> ->
                buildMap {
                    var i = 0
                    for (v in data) put((i++).toString(), v)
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
            options.getListFormat == ListFormat.COMMA && options.encodeValuesOnly ->
                options::encodeCommaElement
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
                serializeDate = { date -> options.getDateSerializer(date) },
                filter = effectiveFilter,
                sort = options.sort,
                allowDots = options.getAllowDots,
                format = options.format,
                formatter = options.formatter,
                encodeValuesOnly = options.encodeValuesOnly,
                charset = options.charset,
                addQueryPrefix = options.addQueryPrefix,
                depth = options.depth,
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
        if (payloadHasText) out.append(options.delimiter.value)
    }

    if (payloadHasText) {
        out.append(payload)
    }

    return out.toString()
}
