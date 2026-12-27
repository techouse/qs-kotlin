package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.models.DecodeOptions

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

internal fun snapshotLazyIterable(value: Any?, budget: MergeBudget?): Any? {
    if (value !is Iterable<*>) return value
    if (value is Collection<*>) {
        // Spreading leaves only the members, so record those of a caller's own type here.
        if (budget == null || !isUnwalked(value)) return value
        return copyByReading(value).also { budget.noteMembers(value, it) }
    }
    val items = copyByReading(value)
    if (budget != null && isUnwalked(value)) {
        budget.noteMembers(value, items)
    }
    return items
}

internal fun combineDuplicateValue(
    current: Any?,
    value: Any?,
    own: Boolean,
    options: DecodeOptions,
    budget: MergeBudget?,
): Any? {
    val left = if (own) current else snapshotLazyIterable(current, budget)
    val right = snapshotLazyIterable(value, budget)
    budget?.spendSpread(right)
    if (own && appendInPlace(left, right, options.listLimit)) {
        return left
    }
    // An overflow map built here is appended to; anything else is copied.
    if (!(own && left is Map<*, *>)) budget?.spendSpread(left)
    // Only a container built here is appended to in place: an overflow map
    // that the decoder returned may belong to the caller.
    val base = if (own) left else ownedCopyOfOverflow(left)
    val combined = combine(base, right, options.listLimit, options.throwOnLimitExceeded)
    if (combined is List<*>) budget?.rememberBuilt(combined)
    return combined
}

/**
 * Rebuilds paired plain and `[]` spellings in arrival order under whichever spelling came first
 * (upstream Node `qs` commit `0ca5fa89`, without JS-only `__proto__` substring exclusion because
 * Kotlin treats all string keys as data).
 */
internal fun foldBracketSpellings(
    obj: MutableMap<String, Any?>,
    logKeys: ArrayList<String>,
    logValues: ArrayList<Any?>,
    options: DecodeOptions,
    budget: MergeBudget?,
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
                Decoder.splitKeyIntoSegments(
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
            if (entryKey.endsWith("[]")) entryKey.substring(0, entryKey.length - 2) else entryKey
        val groupVals = valsByGroup[group] ?: continue
        if (!firstByGroup.containsKey(group)) {
            firstByGroup[group] = entryKey
        }
        groupVals.add(logValues[idx])
    }

    for ([group, survivor] in firstByGroup) {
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

/**
 * The input that the parts from each index on hold: the lengths of the keys that no earlier part
 * has, as written, and one value for each part, or one for each comma item. The part at [skipIndex]
 * is the charset sentinel, which is no input. [keyEndOf] splits a part where reading it would.
 */
internal fun inputSizesFrom(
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
 * The values of a query string under their keys, with what ordering and combining the values of one
 * key takes. [add] is kept out of [Decoder.parseQueryStringValues], because the JIT compiler stops
 * inlining into a method that has grown large.
 */
internal class QueryValues(
    private val options: DecodeOptions,
    private val budget: MergeBudget?,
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
                combine(emptyList<Any?>(), items, options.listLimit, options.throwOnLimitExceeded)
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
                            ?: HashMap<String, Int>().also { lazyFirstLogIndex = it })[key] = logIdx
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
