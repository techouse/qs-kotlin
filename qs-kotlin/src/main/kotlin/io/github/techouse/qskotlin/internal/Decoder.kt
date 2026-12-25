package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.enums.Sentinel
import io.github.techouse.qskotlin.internal.Decoder.dotToBracketTopLevel
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Delimiter
import io.github.techouse.qskotlin.models.RegexDelimiter
import io.github.techouse.qskotlin.models.StringDelimiter
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/** A helper object for decoding query strings into structured data. */
internal object Decoder {
    private const val MAX_PREALLOCATED_SPLIT_PARTS = 1_024
    private val SENTINEL_CHARSET_LOWER = Sentinel.CHARSET.toString().lowercase()
    private val SENTINEL_ISO_LOWER = Sentinel.ISO.toString().lowercase()

    /**
     * Parses a list value from a string or any other type, applying the options provided.
     *
     * @param value The value to parse, which can be a String or any other type.
     * @param options The decoding options that affect how the value is parsed.
     * @param currentListLength The current length of the list being parsed, used for limit checks.
     * @return The parsed value, which may be a List or the original value if no parsing is needed.
     */
    private fun parseListValue(
        value: Any?,
        options: DecodeOptions,
        currentListLength: Int,
    ): Any? {
        if (value is String && value.isNotEmpty() && options.comma && value.contains(',')) {
            if (options.throwOnLimitExceeded) {
                if (options.listLimit < 0 || commaCountReachesLimit(value, options.listLimit)) {
                    throw Utils.listLimitExceeded(options.listLimit)
                }
            }
            return splitCommaValue(value)
        }

        if (
            options.throwOnLimitExceeded &&
                currentListLength > 0 &&
                currentListLength >= options.listLimit
        ) {
            throw Utils.listLimitExceeded(options.listLimit)
        }

        return value
    }

    private tailrec fun commaCountReachesLimit(
        value: String,
        limit: Int,
        from: Int = 0,
        count: Int = 0,
    ): Boolean {
        val commaIndex = value.indexOf(',', from)
        if (commaIndex < 0) return false
        if (count + 1 >= limit) return true
        return commaCountReachesLimit(value, limit, commaIndex + 1, count + 1)
    }

    private fun splitCommaValue(value: String): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        while (true) {
            val comma = value.indexOf(',', start)
            val end = if (comma == -1) value.length else comma
            parts.add(value.substring(start, end))

            if (comma == -1) break
            start = comma + 1
        }

        return parts
    }

    private fun collectNonEmptyParts(
        input: String,
        delimiter: Delimiter,
        maxParts: Int?,
    ): List<String> =
        when (delimiter) {
            is StringDelimiter -> collectNonEmptyStringParts(input, delimiter.value, maxParts)
            is RegexDelimiter ->
                collectNonEmptyIterableParts(input, delimiter.split(input), maxParts)
        }

    private fun collectNonEmptyStringParts(
        input: String,
        delimiter: String,
        maxParts: Int?,
    ): List<String> {
        val parts = newSplitBuffer(input, maxParts)
        var start = 0
        while (true) {
            if (maxParts != null && parts.size >= maxParts) break

            val next = input.indexOf(delimiter, start)
            val end = if (next == -1) input.length else next

            if (end > start) {
                parts.add(input.substring(start, end))
            }

            if (next == -1) break
            start = next + delimiter.length
        }

        return parts
    }

    private fun collectNonEmptyIterableParts(
        input: String,
        parts: Iterable<String>,
        maxParts: Int?,
    ): List<String> {
        val out = newSplitBuffer(input, maxParts)
        for (part in parts) {
            if (part.isEmpty()) continue
            out.add(part)
            if (maxParts != null && out.size >= maxParts) break
        }
        return out
    }

    /** Sized for parts of about eight characters, so a short query does not clear a long array. */
    private fun newSplitBuffer(input: String, maxParts: Int?): ArrayList<String> =
        if (maxParts == null) ArrayList()
        else ArrayList(minOf(maxParts, MAX_PREALLOCATED_SPLIT_PARTS, input.length / 8 + 4))

    private fun sentinelCharset(sentinel: String, declared: Charset): Charset =
        // Percent escapes are case-insensitive, so the sentinel matches in either hex case.
        when (sentinel.lowercase()) {
            SENTINEL_CHARSET_LOWER -> StandardCharsets.UTF_8
            SENTINEL_ISO_LOWER -> StandardCharsets.ISO_8859_1
            else -> declared
        }

    private fun interpretEntities(value: Any?): Any? =
        if (Utils.isFalsyPrimitiveForMerge(value)) value
        else
            Utils.apply<Any?>(value) { element ->
                if (Utils.isFalsyPrimitiveForMerge(element)) element
                else Utils.interpretNumericEntities(element.toString())
            }

    private fun decodeQueryGroup(
        group: List<*>,
        options: DecodeOptions,
        charset: Charset,
        budget: Utils.MergeBudget?,
    ): List<Any?> = group.map { decodeQueryValue(it as String?, options, charset, budget) }

    /** Decodes one value of the query, which is input, whatever it was decoded to. */
    private fun decodeQueryValue(
        value: String?,
        options: DecodeOptions,
        charset: Charset,
        budget: Utils.MergeBudget?,
    ): Any? {
        val decoded = options.decodeValue(value, charset)
        budget?.addInput(1)
        budget?.note(decoded)
        return decoded
    }

    /**
     * Parses a query string into a map of key-value pairs, handling various options for decoding.
     * Percent-encoded brackets (`%5B`, `%5D`) are normalized to literal brackets before splitting.
     *
     * @param str The query string to parse.
     * @param options The decoding options that affect how the string is parsed.
     * @return A mutable map containing the parsed key-value pairs.
     * @throws IndexOutOfBoundsException if the parameter limit is exceeded and
     *   `throwOnLimitExceeded` is true.
     */
    private class KeyTreeNode {
        var ends: Int = 0
        var passes: Int = 0
        val next: HashMap<String, KeyTreeNode> = HashMap()
    }

    private fun isBracketedAsciiDigits(segment: String): Boolean {
        if (segment.length < 3 || segment[0] != '[' || segment[segment.length - 1] != ']') {
            return false
        }
        for (i in 1 until segment.length - 1) {
            val ch = segment[i]
            if (ch < '0' || ch > '9') return false
        }
        return true
    }

    /** Copies [value] without asking for its size, which the caller's own type need not tell. */
    private fun copyByReading(value: Iterable<*>): ArrayList<Any?> {
        val items = ArrayList<Any?>()
        for (item in value) items.add(item)
        return items
    }

    private fun snapshotLazyIterable(value: Any?, budget: Utils.MergeBudget?): Any? {
        if (value !is Iterable<*>) return value
        if (value is Collection<*>) {
            // Spreading leaves only the members, so record those of a caller's own type here.
            if (budget == null || !Utils.isUnwalked(value)) return value
            return copyByReading(value).also { budget.noteMembers(value, it) }
        }
        val items = copyByReading(value)
        if (budget != null && Utils.isUnwalked(value)) {
            budget.noteMembers(value, items)
        }
        return items
    }

    private fun combineDuplicateValue(
        current: Any?,
        value: Any?,
        own: Boolean,
        options: DecodeOptions,
        budget: Utils.MergeBudget?,
    ): Any? {
        val left = if (own) current else snapshotLazyIterable(current, budget)
        val right = snapshotLazyIterable(value, budget)
        budget?.spendSpread(right)
        if (own && Utils.appendInPlace(left, right, options.listLimit)) {
            return left
        }
        // An overflow map built here is appended to; anything else is copied.
        if (!(own && left is Map<*, *>)) budget?.spendSpread(left)
        // Only a container built here is appended to in place: an overflow map
        // that the decoder returned may belong to the caller.
        val base = if (own) left else Utils.ownedCopyOfOverflow(left)
        val combined = Utils.combine(base, right, options.listLimit, options.throwOnLimitExceeded)
        if (combined is List<*>) budget?.rememberBuilt(combined)
        return combined
    }

    /**
     * Rebuilds paired plain and `[]` spellings in arrival order under whichever spelling came first
     * (upstream Node `qs` commit `0ca5fa89`, without JS-only `__proto__` substring exclusion
     * because Kotlin treats all string keys as data).
     */
    private fun foldBracketSpellings(
        obj: MutableMap<String, Any?>,
        logKeys: ArrayList<String>,
        logValues: ArrayList<Any?>,
        options: DecodeOptions,
        budget: Utils.MergeBudget?,
        countedFor: Map<String, Long>?,
    ) {
        val keys = ArrayList(obj.keys)
        val bases = ArrayList<String>()
        for (key in keys) {
            if (key.length > 2 && key.endsWith("[]")) {
                val base = key.substring(0, key.length - 2)
                if (!base.endsWith("[]") && obj.containsKey(base)) {
                    bases.add(base)
                }
            }
        }
        if (bases.isEmpty()) return

        val segmentsOf = HashMap<String, List<String>>(keys.size * 2)
        val root = KeyTreeNode()
        try {
            for (key in keys) {
                val segments =
                    splitKeyIntoSegments(
                        originalKey = key,
                        allowDots = options.getAllowDots,
                        maxDepth = options.depth,
                        strictDepth = options.strictDepth,
                    )
                segmentsOf[key] = segments
                var node = root
                for (seg in segments) {
                    var child = node.next[seg]
                    if (child == null) {
                        child = KeyTreeNode()
                        node.next[seg] = child
                    }
                    node = child
                    node.passes++
                }
                node.ends++
            }
        } catch (_: IndexOutOfBoundsException) {
            // `strictDepth` throws here; leave keys intact so `parseKeys` throws in original order.
            return
        }

        val valsByGroup = LinkedHashMap<String, ArrayList<Any?>>()
        for (base in bases) {
            val baseSegments = segmentsOf[base]!!
            val bracketKey = "$base[]"
            val bracketSegments = segmentsOf[bracketKey]!!
            var foldable =
                bracketSegments.size == baseSegments.size + 1 &&
                    bracketSegments[baseSegments.size] == "[]" &&
                    !isBracketedAsciiDigits(baseSegments[baseSegments.size - 1])
            var node = root
            if (foldable) {
                for (s in baseSegments.indices) {
                    val seg = baseSegments[s]
                    if (seg == "[]" || (s > 0 && node.ends != 0)) {
                        foldable = false
                        break
                    }
                    node = node.next[seg]!!
                }
            }
            val bracketVal = obj[bracketKey]
            if (
                foldable &&
                    node.passes == 2 &&
                    !(options.allowEmptyLists &&
                        (bracketVal == "" || (options.strictNullHandling && bracketVal == null)))
            ) {
                valsByGroup[base] = ArrayList()
            }
        }
        if (valsByGroup.isEmpty()) return

        val firstByGroup = LinkedHashMap<String, String>(valsByGroup.size * 2)
        for (idx in logKeys.indices) {
            val entryKey = logKeys[idx]
            val group =
                if (entryKey.endsWith("[]")) entryKey.substring(0, entryKey.length - 2)
                else entryKey
            val groupVals = valsByGroup[group] ?: continue
            if (!firstByGroup.containsKey(group)) {
                firstByGroup[group] = entryKey
            }
            groupVals.add(logValues[idx])
        }

        for ((group, survivor) in firstByGroup) {
            val vals = valsByGroup[group]!!
            budget?.refund((countedFor?.get(group) ?: 0L) + (countedFor?.get("$group[]") ?: 0L))
            var folded = vals[0]
            for (v in 1 until vals.size) {
                // `vals[0]` can belong to a custom decoder, so only append in place after `v == 1`.
                folded = combineDuplicateValue(folded, vals[v], v > 1, options, budget)
            }
            val otherKey = if (survivor == group) "$group[]" else group
            obj.remove(otherKey)
            obj[survivor] = folded
        }
    }

    internal fun parseQueryStringValues(
        str: String,
        options: DecodeOptions = DecodeOptions(),
        budget: Utils.MergeBudget? = null,
    ): MutableMap<String, Any?> {
        val baseStr = if (options.ignoreQueryPrefix) str.removePrefix("?") else str
        val cleanStr =
            if (baseStr.indexOf('%') >= 0) {
                baseStr
                    .replace("%5B", "[", ignoreCase = true)
                    .replace("%5D", "]", ignoreCase = true)
            } else {
                baseStr
            }

        val limit = if (options.parameterLimit == Int.MAX_VALUE) null else options.parameterLimit

        val takeCount =
            if (limit != null) {
                if (options.throwOnLimitExceeded) limit + 1 else limit
            } else {
                null
            }
        val parts = collectNonEmptyParts(cleanStr, options.delimiter, takeCount)

        if (options.throwOnLimitExceeded && limit != null && parts.size > limit) {
            throw IndexOutOfBoundsException(
                "Parameter limit exceeded. Only $limit parameter${if (limit == 1) "" else "s"} allowed.",
            )
        }

        // Only a literal `]=` still ends the key after the first `=`; splitting the raw string
        // (before `%5B`/`%5D` were normalized) is deferred to the rare part that needs it.
        var rawParts: List<String>? = null

        fun hasLiteralBracketEquals(index: Int): Boolean {
            val raw =
                rawParts
                    ?: (if (cleanStr === baseStr) parts
                        else collectNonEmptyParts(baseStr, options.delimiter, takeCount))
                        .also { rawParts = it }
            return raw.size != parts.size || raw[index].contains("]=")
        }

        /** Where the key of part [index] ends, at its `=`, or -1 if it is a bare key. */
        fun keyEndOf(index: Int): Int {
            val part = parts[index]
            // `]=` lets a bracket group contain `=` (`a[>=]=23`), but only a group that opens
            // before the first `=`, or a literal `]=` in the raw input, moves the split point.
            val equalsPos = part.indexOf('=')
            val bracketEqualsPos = part.indexOf("]=")
            return if (
                bracketEqualsPos == -1 ||
                    bracketEqualsPos + 1 == equalsPos ||
                    (part.lastIndexOf('[', equalsPos) == -1 && !hasLiteralBracketEquals(index))
            ) {
                equalsPos
            } else {
                bracketEqualsPos + 1
            }
        }

        // Where the utf8 sentinel was found, and the charset it names.
        val skipIndex =
            if (options.charsetSentinel) parts.indexOfFirst { it.startsWith("utf8=") } else -1
        val charset =
            if (skipIndex < 0) options.charset
            else sentinelCharset(parts[skipIndex], options.charset)

        // The log orders the values of a key that is sent both plain and with `[]`. The library's
        // own decoder cannot write `[]` into a key unless the text holds it.
        val trackLog =
            options.duplicates == Duplicates.COMBINE &&
                options.parseLists &&
                (options.hasCustomDecoder || cleanStr.contains("[]"))
        val values = QueryValues(options, budget, trackLog, parts.size)
        val obj = values.obj
        var reading = 0
        var inputSizes: LongArray? = null
        budget?.unreadInput = {
            val sizes =
                inputSizes
                    ?: inputSizesFrom(parts, skipIndex, options.comma, ::keyEndOf).also {
                        inputSizes = it
                    }
            sizes[reading]
        }

        for (i in parts.indices) {
            if (i == skipIndex) continue

            val part = parts[i]
            val pos = keyEndOf(i)
            val keySlice = if (pos == -1) part else part.substring(0, pos)
            // `[]` belongs to the key, so look for it at the split point, not anywhere in the
            // part. A bare `a[]` (no `=`) is an empty-bracket key too.
            val keyEnd = if (pos == -1) part.length else pos
            val isEmptyBracketKey = keyEnd > 1 && part[keyEnd - 2] == '[' && part[keyEnd - 1] == ']'

            // A decoder that returns null for the key drops the parameter.
            var key: String = options.decodeKey(keySlice, charset) ?: continue
            // These escapes are decoded case-insensitively later, so give each one a single
            // spelling for `duplicates`.
            if (options.getDecodeDotInKeys && key.contains("%2e")) {
                key = key.replace("%2e", "%2E")
            }

            var value: Any?

            if (pos == -1) {
                value = if (options.strictNullHandling) null else ""
                budget?.addInput(1)
            } else {
                val rawValue = part.substring(pos + 1)
                val held =
                    if (options.duplicates == Duplicates.COMBINE || isEmptyBracketKey) obj[key]
                    else null
                val currentListLength = if (held is List<*>) held.size else 0
                val parsedValue = parseListValue(rawValue, options, currentListLength)
                value =
                    if (parsedValue is List<*>) {
                        decodeQueryGroup(parsedValue, options, charset, budget)
                    } else {
                        decodeQueryValue(parsedValue as String?, options, charset, budget)
                    }
            }
            // This part is in the input size from here on, so it is not taken again as unread.
            reading = i + 1
            if (key.isEmpty()) continue

            if (options.interpretNumericEntities && charset == StandardCharsets.ISO_8859_1) {
                value = interpretEntities(value)
            }

            if (isEmptyBracketKey) {
                value = if (value is Iterable<*>) listOf(value) else value
            }

            values.add(key, value, isEmptyBracketKey)
        }

        budget?.endQuery()
        values.foldSpellings()
        budget?.checkAfterQuery()
        return obj
    }

    /**
     * The input that the parts from each index on hold: the lengths of the keys that no earlier
     * part has, as written, and one value for each part, or one for each comma item. The part at
     * [skipIndex] is the charset sentinel, which is no input. [keyEndOf] splits a part where
     * reading it would.
     */
    private fun inputSizesFrom(
        parts: List<String>,
        skipIndex: Int,
        comma: Boolean,
        keyEndOf: (Int) -> Int,
    ): LongArray {
        val keys = HashSet<String>()
        val sizes = LongArray(parts.size + 1)
        for (i in parts.indices) {
            if (i == skipIndex) continue
            val part = parts[i]
            val end = keyEndOf(i)
            val key = if (end == -1) part else part.take(end)
            var size = 1
            if (keys.add(key)) size += key.length
            if (comma && end != -1) size += (end + 1 until part.length).count { part[it] == ',' }
            sizes[i] = size.toLong()
        }
        for (i in parts.indices.reversed()) sizes[i] += sizes[i + 1]
        return sizes
    }

    /**
     * The values of a query string under their keys, with what ordering and combining the values of
     * one key takes. [add] is kept out of [parseQueryStringValues], because the JIT compiler stops
     * inlining into a method that has grown large.
     */
    private class QueryValues(
        private val options: DecodeOptions,
        private val budget: Utils.MergeBudget?,
        trackLog: Boolean,
        size: Int,
    ) {
        val obj = mutableMapOf<String, Any?>()

        // Keys whose list or overflow map was built by `combine` here, so later duplicates can
        // append to it.
        private var combinedKeys: HashSet<String>? = null
        private val logKeys = if (trackLog) ArrayList<String>(size) else null
        private val logValues = if (trackLog) ArrayList<Any?>(size) else null
        private var lazyFirstLogIndex: HashMap<String, Int>? = null
        // What the values of each key counted while being read. Folding `a` with `a[]` builds both
        // again from the log, so those counts are taken back first.
        private val countedFor = if (budget != null && trackLog) HashMap<String, Long>() else null
        private var hasBracketKey = false
        private var hasPair = false

        fun add(key: String, decoded: Any?, isEmptyBracketKey: Boolean) {
            var value = decoded
            // Logged before soft comma-overflow promotion below, since later duplicates grow that
            // overflow map in place.
            val logIdx = logValues?.size ?: -1
            if (logKeys != null && logValues != null) {
                logKeys.add(key)
                logValues.add(value)
            }

            val countedBefore = budget?.visited ?: 0L
            val existing = obj.containsKey(key)
            // Before anything is combined: the key is input as soon as its part is read.
            if (!existing) budget?.addInput(key.length)
            // A group that joins an earlier value, or is dropped for it, needs no overflow map of
            // its own: combining makes one. Making it first would read the list twice.
            val joins =
                existing &&
                    !options.throwOnLimitExceeded &&
                    (isEmptyBracketKey || options.duplicates != Duplicates.LAST)

            // Strict limits on a raw comma group were checked before splitting. What the decoder
            // returned, or the group wrapped by `[]=`, is checked here, as Node qs does.
            var madeMap = false
            if (!joins && options.comma && value is List<*> && value.size > options.listLimit) {
                madeMap = true
                // A list of the caller's is counted by the copy that reads it.
                val items = snapshotLazyIterable(value, budget)
                budget?.spend(items)
                value =
                    Utils.combine(
                        emptyList<Any?>(),
                        items,
                        options.listLimit,
                        options.throwOnLimitExceeded,
                    )
            }

            if (logKeys != null && !existing && !hasPair) {
                if (key.endsWith("[]")) {
                    hasBracketKey = true
                    hasPair = obj.containsKey(key.substring(0, key.length - 2))
                } else if (hasBracketKey) {
                    hasPair = obj.containsKey("$key[]")
                }
            }
            when {
                existing && (options.duplicates == Duplicates.COMBINE || isEmptyBracketKey) -> {
                    val own = combinedKeys?.contains(key) == true
                    var current = obj[key]
                    if (!own && current is Iterable<*> && current !is Collection<*>) {
                        current = snapshotLazyIterable(current, budget)
                        val firstIdx = lazyFirstLogIndex?.remove(key)
                        if (firstIdx != null && logValues != null) {
                            logValues[firstIdx] = current
                        }
                    }
                    var incoming = value
                    if (incoming is Iterable<*> && incoming !is Collection<*>) {
                        incoming = snapshotLazyIterable(incoming, budget)
                        if (logValues != null) {
                            logValues[logIdx] = incoming
                        }
                    }
                    obj[key] = combineDuplicateValue(current, incoming, own, options, budget)
                    (combinedKeys ?: HashSet<String>().also { combinedKeys = it }).add(key)
                }

                !existing || options.duplicates == Duplicates.LAST -> {
                    obj[key] = value
                    // A map just made of a comma group is decode's own: later values go into it.
                    if (madeMap) {
                        (combinedKeys ?: HashSet<String>().also { combinedKeys = it }).add(key)
                    } else {
                        combinedKeys?.remove(key)
                    }
                    if (logValues != null) {
                        if (value is Iterable<*> && value !is Collection<*>) {
                            (lazyFirstLogIndex
                                ?: HashMap<String, Int>().also { lazyFirstLogIndex = it })[key] =
                                logIdx
                        } else {
                            lazyFirstLogIndex?.remove(key)
                        }
                    }
                }
            }

            if (countedFor != null && budget != null && budget.visited > countedBefore) {
                countedFor[key] = (countedFor[key] ?: 0L) + budget.visited - countedBefore
            }
        }

        /** Folds the two spellings of the keys that were sent both plain and with `[]`. */
        fun foldSpellings() {
            val keys = logKeys
            val values = logValues
            if (hasPair && keys != null && values != null) {
                foldBracketSpellings(obj, keys, values, options, budget, countedFor)
            }
        }
    }

    /**
     * Parses a chain of keys into an object, handling nested structures and lists.
     *
     * @param chain The list of keys representing the structure to parse.
     * @param value The value to assign to the last key in the chain.
     * @param options The decoding options that affect how the object is parsed.
     * @param valuesParsed Indicates whether the values have already been parsed.
     * @return The resulting object after parsing the chain.
     */
    private fun parseObject(
        chain: List<String>,
        value: Any?,
        options: DecodeOptions,
        valuesParsed: Boolean,
        copyState: Utils.CopyState?,
    ): Any? {
        val resolvedValue = Utils.resolveReplacement(value, copyState)
        val currentListLength =
            if (chain.isNotEmpty() && chain.last() == "[]") {
                val parentKey = Utils.parseCanonicalIndex(chain.dropLast(1).joinToString(""))
                if (
                    parentKey != null &&
                        resolvedValue is List<*> &&
                        parentKey < resolvedValue.size.toLong()
                ) {
                    when (
                        val entry =
                            Utils.resolveReplacement(resolvedValue[parentKey.toInt()], copyState)
                    ) {
                        is List<*> -> entry.size
                        is String -> entry.length
                        else -> 0
                    }
                } else 0
            } else 0

        var leaf =
            if (valuesParsed) resolvedValue
            else parseListValue(resolvedValue, options, currentListLength)
        val budget = copyState?.budget
        // What the last `[]` segment made.
        var made: Any? = null
        // Object input splits a comma value here, so an oversized group becomes an overflow map
        // exactly as string input does.
        if (leaf !== resolvedValue && leaf is List<*> && leaf.size > options.listLimit) {
            budget?.spend(leaf)
            leaf =
                Utils.combine(
                    emptyList<Any?>(),
                    leaf,
                    options.listLimit,
                    options.throwOnLimitExceeded,
                )
        }

        for (i in chain.size - 1 downTo 0) {
            val root: String = chain[i]
            val obj: Any?

            if (root == "[]" && options.parseLists) {
                obj =
                    when {
                        options.allowEmptyLists &&
                            (leaf == "" || (options.strictNullHandling && leaf == null)) ->
                            mutableListOf<Any?>()

                        Utils.isOverflow(leaf) || leaf is SingleSlotList -> leaf
                        leaf is SparseList -> {
                            if (leaf.size > options.listLimit) {
                                if (options.throwOnLimitExceeded) {
                                    throw Utils.listLimitExceeded(options.listLimit)
                                }
                                budget?.spend(leaf)
                                Utils.listToOverflowMap(leaf)
                            } else if (leaf.origin != null || leaf.isConflict) {
                                budget?.spend(leaf)
                                // Detach a promoted/conflict list with ordinary list semantics,
                                // matching dense `Utils.combine` and Node `[].concat(s)`.
                                leaf.cloneDetached(preserveConflict = false)
                            } else {
                                leaf
                            }
                        }

                        else -> {
                            val iterable = Utils.iterableFacet(leaf, copyState)
                            val unpackedLeaf =
                                if (copyState != null && iterable != null && iterable !is List<*>) {
                                    // Not `map`, which asks a collection for its size.
                                    iterable
                                        .mapTo(ArrayList()) {
                                            budget?.noteFrom(iterable, it)
                                            Utils.resolveReplacement(
                                                Utils.copyInputValue(it, copyState),
                                                copyState,
                                            )
                                        }
                                        .also {
                                            budget?.markRead(iterable)
                                            budget?.consume(iterable, it.size)
                                        }
                                } else {
                                    leaf
                                }
                            if (unpackedLeaf is List<*> && unpackedLeaf === made) {
                                // Nothing else holds it: copying it again would change nothing.
                                unpackedLeaf
                            } else {
                                // A list combined for this key was counted as it was built.
                                if (budget?.isBuilt(unpackedLeaf) != true) {
                                    budget?.spendSpread(unpackedLeaf)
                                }
                                Utils.combine(
                                        emptyList<Any?>(),
                                        unpackedLeaf,
                                        options.listLimit,
                                        options.throwOnLimitExceeded,
                                    )
                                    .also { made = it }
                            }
                        }
                    }
            } else {
                // Always build *string-keyed* maps here
                val mutableObj = LinkedHashMap<String, Any?>(1)

                val cleanRoot = stripWrappingBrackets(root)

                val decodedRoot =
                    if (options.getDecodeDotInKeys && cleanRoot.contains("%2E", ignoreCase = true))
                        cleanRoot.replace("%2E", ".", ignoreCase = true)
                    else cleanRoot

                val idx: Long? = Utils.parseCanonicalIndex(decodedRoot)
                val isBracketedNumeric = idx != null && root != decodedRoot

                when {
                    // If list parsing is disabled, always make a map with string key.
                    !options.parseLists -> {
                        val keyForMap = if (decodedRoot == "") "0" else decodedRoot
                        mutableObj[keyForMap] = leaf
                        obj = mutableObj
                    }

                    // Proper list index (e.g., "[3]") and allowed by listLimit -> build a list.
                    isBracketedNumeric && idx < options.listLimit.toLong() -> {
                        obj = SingleSlotList(idx.toInt(), leaf)
                    }

                    isBracketedNumeric && options.throwOnLimitExceeded -> {
                        throw Utils.listLimitExceeded(options.listLimit)
                    }

                    isBracketedNumeric -> {
                        val overflow = Utils.OverflowMap()
                        overflow[decodedRoot] = leaf
                        overflow.maxIndex = idx
                        obj = overflow
                    }

                    // Otherwise, treat it as a map with *string* key (even if numeric)
                    else -> {
                        mutableObj[decodedRoot] = leaf
                        obj = mutableObj
                    }
                }
            }

            leaf = obj
        }

        return leaf
    }

    internal fun stripWrappingBrackets(key: String): String =
        if (key.length >= 2 && key.startsWith('[') && key.endsWith(']')) {
            key.substring(1, key.length - 1)
        } else {
            key
        }

    /**
     * Parses a key and its associated value into an object, handling nested structures and lists.
     *
     * @param givenKey The key to parse, which may contain nested structures.
     * @param value The value associated with the key.
     * @param options The decoding options that affect how the key-value pair is parsed.
     * @param valuesParsed Indicates whether the values have already been parsed.
     * @return The resulting object after parsing the key-value pair.
     */
    internal fun parseKeys(
        givenKey: String?,
        value: Any?,
        options: DecodeOptions,
        valuesParsed: Boolean,
        copyState: Utils.CopyState? = null,
    ): Any? {
        if (givenKey.isNullOrEmpty()) return null

        val segments =
            splitKeyIntoSegments(
                originalKey = givenKey,
                allowDots = options.getAllowDots,
                maxDepth = options.depth,
                strictDepth = options.strictDepth,
            )

        return parseObject(segments, value, options, valuesParsed, copyState)
    }

    /**
     * Convert top-level dot segments into bracket segments, preserving dots inside brackets and
     * ignoring degenerate top-level dots.
     *
     * Rules:
     * - Only dots at depth == 0 split. Dots inside `\[\]` are preserved.
     * - Percent-encoded dots (`%2E`/`%2e`) never split here (they may map to '.' later).
     * - Dot edge cases:
     *     * leading `.` before a regular segment → bracket notation (e.g., `".a"` becomes `"[a]"`),
     *     * double dots `"a..b"` → the first dot is preserved (`"a.\[b]"`),
     *     * a dot before a bracket `"a.\[b]"` → the dot is preserved (the key is `"a."`),
     *     * trailing dot `"a."` → trailing '.' is preserved and ignored by the splitter.
     *
     * Examples:
     * - `user.email.name` → `user\[email]\[name]`
     * - `a\[b].c` → `a\[b]\[c]`
     * - `a\[.].c` → `a\[.]\[c]`
     * - `a%2E\[b]` → remains `a%2E\[b]` (no split here)
     */
    private fun dotToBracketTopLevel(s: String): String =
        rewriteTopLevelDots(s, 0, 0, StringBuilder(s.length))

    private tailrec fun rewriteTopLevelDots(
        s: String,
        i: Int,
        depth: Int,
        sb: StringBuilder,
    ): String {
        if (i >= s.length) return sb.toString()

        val ch = s[i]
        return when {
            ch == '[' -> {
                sb.append(ch)
                rewriteTopLevelDots(s, i + 1, depth + 1, sb)
            }

            ch == ']' -> {
                sb.append(ch)
                rewriteTopLevelDots(s, i + 1, if (depth > 0) depth - 1 else 0, sb)
            }

            ch != '.' -> {
                // Includes '%': percent sequences are preserved verbatim at top level. Encoded dots
                // (%2E/%2e) are *not* used as separators here; they may be mapped to '.' later
                // when parsing segments (see DecodeOptions.defaultDecode/parseObject).
                sb.append(ch)
                rewriteTopLevelDots(s, i + 1, depth, sb)
            }

            depth > 0 -> {
                sb.append('.')
                rewriteTopLevelDots(s, i + 1, depth, sb)
            }

            // Top-level dot: look ahead to decide what to do with it.
            // Preserve the literal dot for "a." (trailing), for "a..b" (the first dot) and for
            // "a.[b]", which stays `{"a." => {"b" => ...}}` (Node qs 6.17.2).
            i + 1 >= s.length || s[i + 1] == '.' || s[i + 1] == '[' -> {
                sb.append('.')
                rewriteTopLevelDots(s, i + 1, depth, sb)
            }

            else -> {
                // Normal split: convert a.b → a[b] at top level
                val end = dotSegmentEnd(s, i + 1)
                sb.append('[').append(s, i + 1, end).append(']')
                rewriteTopLevelDots(s, end, depth, sb)
            }
        }
    }

    /** Index of the first `.` or `[` at or after [from], or the end of [s] if there is none. */
    private tailrec fun dotSegmentEnd(s: String, from: Int): Int =
        if (from < s.length && s[from] != '.' && s[from] != '[') dotSegmentEnd(s, from + 1)
        else from

    /**
     * Split a key into segments based on balanced brackets.
     *
     * Notes:
     * - Top-level dot splitting (`a.b` → `a\[b]`) happens earlier via [dotToBracketTopLevel] when
     *   [allowDots] is true.
     * - Unterminated '[': the entire key is treated as a single literal segment (qs semantics).
     * - If [strictDepth] is false and depth is exceeded, the remainder is kept as one final bracket
     *   segment.
     *
     * @param originalKey The original key to split.
     * @param allowDots Whether to allow top-level dot splitting (already applied upstream).
     * @param maxDepth The maximum number of bracket segments to collect.
     * @param strictDepth When true, exceeding [maxDepth] throws; when false, the remainder is a
     *   single trailing segment.
     */
    internal fun splitKeyIntoSegments(
        originalKey: String,
        allowDots: Boolean,
        maxDepth: Int,
        strictDepth: Boolean,
    ): List<String> {
        val key: String = if (allowDots) dotToBracketTopLevel(originalKey) else originalKey

        // Depth 0 semantics: normalize dots first, then keep the key as a single segment.
        if (maxDepth <= 0) {
            return listOf(key)
        }

        val segments = ArrayList<String>(key.count { it == '[' } + 1)

        val first = key.indexOf('[')
        val parent = if (first >= 0) key.take(first) else key
        if (parent.isNotEmpty()) segments.add(parent)

        var open = first
        var unterminated = false
        var depth = 0
        while (open >= 0 && depth < maxDepth) {
            // Balance nested '[' and ']' within the same group,
            // so "[with[inner]]" is treated as one segment.
            val close = closingBracket(key, open + 1)

            if (close < 0) {
                unterminated = true
                break // unterminated group; stop collecting
            }

            segments.add(key.substring(open, close + 1)) // includes the surrounding [ ]
            depth++
            open = key.indexOf('[', close + 1)
        }

        if (open >= 0) {
            // When depth > 0, strictDepth can apply to a *well-formed* remainder.
            // Unterminated remainder is wrapped without throwing.
            if (strictDepth && !unterminated) {
                throw IndexOutOfBoundsException(
                    "Input depth exceeded depth option of $maxDepth and strictDepth is true",
                )
            }
            // Stash the remainder—unterminated or overflow—as a single segment.
            segments.add("[" + key.substring(open) + "]")
        }

        return segments
    }

    /** Index of the `]` closing a group already opened at [level] 1, or -1 if unterminated. */
    private tailrec fun closingBracket(key: String, from: Int, level: Int = 1): Int =
        when {
            from >= key.length -> -1
            key[from] == '[' -> closingBracket(key, from + 1, level + 1)
            key[from] != ']' -> closingBracket(key, from + 1, level)
            level == 1 -> from
            else -> closingBracket(key, from + 1, level - 1)
        }
}
