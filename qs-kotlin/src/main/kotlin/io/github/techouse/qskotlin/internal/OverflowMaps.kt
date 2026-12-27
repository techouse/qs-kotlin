package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.Undefined
import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap
import java.util.TreeMap

internal fun isStandardValueEqualityMap(map: Map<*, *>): Boolean {
    val cls = map.javaClass
    return cls === LinkedHashMap::class.java ||
        cls === HashMap::class.java ||
        cls === OverflowMap::class.java ||
        cls === ConflictMap::class.java
}

internal fun mapHasEqualDistinctStringKeys(map: Map<*, *>): Boolean {
    if (isStandardValueEqualityMap(map) || map is HybridIdentityMap || hasOneKeyAtMost(map)) {
        return false
    }
    return hasEqualDistinctStringKeys(map.keys)
}

internal fun mapHasEqualDistinctKeys(map: Map<*, *>): Boolean {
    if (isStandardValueEqualityMap(map) || hasOneKeyAtMost(map)) {
        return false
    }
    return hasEqualDistinctKeys(map.keys)
}

// A shortcut only: a map of the caller's own type is not asked for its size.
private fun hasOneKeyAtMost(map: Map<*, *>): Boolean = !isUnwalked(map) && map.size < 2

internal fun hasEqualDistinctStringKeys(keys: Iterable<Any?>): Boolean {
    val seen = HashSet<String>()
    for (k in keys) {
        if (k is String && !seen.add(k)) return true
    }
    return false
}

internal fun hasEqualDistinctKeys(keys: Iterable<Any?>): Boolean {
    val seen = HashSet<Any?>()
    for (k in keys) {
        if (!seen.add(k)) return true
    }
    return false
}

internal fun hasEqualDistinctNonStringKeys(
    first: Iterable<Any?>,
    second: Iterable<Any?>,
): Boolean {
    val seen = HashMap<Any, Any>()
    for (k in first) {
        if (k != null && k !is String) {
            val prev = seen.putIfAbsent(k, k)
            if (prev != null && prev !== k) return true
        }
    }
    for (k in second) {
        if (k != null && k !is String) {
            val prev = seen.putIfAbsent(k, k)
            if (prev != null && prev !== k) return true
        }
    }
    return false
}

internal enum class MapKeyPolicy {
    IDENTITY,
    LEFT_SORTED,
    RIGHT_SORTED,
    HYBRID,
    STANDARD,
}

/** Select the key policy before allocating a merge target or reusing the existing one. */
internal fun mapKeyPolicy(
    left: Map<*, *>,
    right: Map<*, *>?,
    isOverflow: Boolean,
    identityHasStringKey: (IdentityHashMap<*, *>) -> Boolean,
): MapKeyPolicy {
    // Step 1: Pure identity (IdentityHashMap, unwrapped)
    val leftIsIdentity = left is IdentityHashMap<*, *>
    val rightIsIdentity = right is IdentityHashMap<*, *>
    if (
        (right == null && leftIsIdentity) ||
            (leftIsIdentity && identityHasStringKey(left)) ||
            (rightIsIdentity && identityHasStringKey(right)) ||
            mapHasEqualDistinctStringKeys(left) ||
            (right != null && mapHasEqualDistinctStringKeys(right))
    ) {
        return MapKeyPolicy.IDENTITY
    }

    // Step 2: Left-hand SortedMap (unwrapped, preserving comparator first)
    var sortedRejected = false
    if (
        left is SortedMap<*, *> &&
            (right == null ||
                (right !is IdentityHashMap<*, *> &&
                    right !is HybridIdentityMap &&
                    !mapHasEqualDistinctKeys(right)))
    ) {
        @Suppress("UNCHECKED_CAST") val cmp = left.comparator() as Comparator<Any?>?
        if (
            right == null ||
                sortedMapAcceptsPair(
                    cmp = cmp,
                    left = left,
                    right = right,
                    resultIsOverflow = isOverflow,
                    requireDistinctLeft = false,
                )
        ) {
            return MapKeyPolicy.LEFT_SORTED
        }
        sortedRejected = true
    }

    // Step 3: Right-hand compatible SortedMap (unwrapped, collision-checked priming)
    if (
        right is SortedMap<*, *> &&
            !leftIsIdentity &&
            left !is HybridIdentityMap &&
            !mapHasEqualDistinctKeys(left)
    ) {
        @Suppress("UNCHECKED_CAST") val cmp = right.comparator() as Comparator<Any?>?
        if (
            sortedMapAcceptsPair(
                cmp = cmp,
                left = left,
                right = right,
                resultIsOverflow = isOverflow,
                requireDistinctLeft = true,
            )
        ) {
            return MapKeyPolicy.RIGHT_SORTED
        }
        sortedRejected = true
    }

    // Step 4: Hybrid identity (HybridIdentityMap, unwrapped)
    if (
        leftIsIdentity ||
            rightIsIdentity ||
            left is HybridIdentityMap ||
            right is HybridIdentityMap ||
            mapHasEqualDistinctKeys(left) ||
            (right != null && mapHasEqualDistinctKeys(right)) ||
            (sortedRejected &&
                right != null &&
                hasEqualDistinctNonStringKeys(left.keys, right.keys))
    ) {
        return MapKeyPolicy.HYBRID
    }

    // Step 5: Standard (LinkedHashMap / OverflowMap / ConflictMap)
    return MapKeyPolicy.STANDARD
}

internal fun createMergeTarget(
    left: Map<*, *>,
    right: Map<*, *>?,
    isOverflow: Boolean,
    isConflict: Boolean,
    populateLeft: Boolean = true,
    policy: MapKeyPolicy =
        mapKeyPolicy(left, right, isOverflow) { map -> map.keys.any { it is String } },
): MutableMap<Any?, Any?> {
    val target: MutableMap<Any?, Any?> =
        when (policy) {
            MapKeyPolicy.IDENTITY -> IdentityHashMap()
            MapKeyPolicy.LEFT_SORTED,
            MapKeyPolicy.RIGHT_SORTED -> {
                val sorted = if (policy == MapKeyPolicy.LEFT_SORTED) left else right
                @Suppress("UNCHECKED_CAST")
                TreeMap((sorted as SortedMap<*, *>).comparator() as Comparator<Any?>?)
            }
            MapKeyPolicy.HYBRID -> HybridIdentityMap()
            MapKeyPolicy.STANDARD ->
                when {
                    isOverflow -> OverflowMap()
                    isConflict -> ConflictMap()
                    else -> LinkedHashMap(left.size)
                }
        }
    if (populateLeft) {
        for ([key, value] in left) target[key] = value
    }
    return target
}

internal fun canReuseMapInPlace(left: Map<*, *>, policy: MapKeyPolicy): Boolean =
    when (policy) {
        MapKeyPolicy.IDENTITY -> left is IdentityHashMap<*, *>
        MapKeyPolicy.LEFT_SORTED -> true
        MapKeyPolicy.RIGHT_SORTED -> false
        MapKeyPolicy.HYBRID -> left is HybridIdentityMap
        MapKeyPolicy.STANDARD -> left !is SortedMap<*, *>
    }

@Suppress("UNCHECKED_CAST")
internal fun findSortedMapMatchedKey(map: SortedMap<*, *>, key: Any?): Any? {
    val sorted = map as SortedMap<Any?, Any?>
    val tail = sorted.tailMap(key)
    return if (tail.isEmpty()) null else tail.firstKey()
}

/**
 * Simulates inserting every key from [left] and [right] into a probe [TreeMap] with [cmp] to detect
 * `CCE`/`NPE`, `left` self-collisions (when [requireDistinctLeft] is true), and D9 overflow
 * comparator collisions (between [left] and [right] OR between two incoming keys in [right])
 * upfront before any container is mutated.
 */
private fun sortedMapAcceptsPair(
    cmp: Comparator<Any?>?,
    left: Map<*, *>,
    right: Map<*, *>,
    resultIsOverflow: Boolean,
    requireDistinctLeft: Boolean,
): Boolean {
    val probe = TreeMap<Any?, Any?>(cmp)
    val probeGeneratedKeys =
        if (resultIsOverflow) Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()) else null
    val leftIsOverflow = isOverflow(left)
    val rightIsOverflow = isOverflow(right)

    try {
        for (k in left.keys) {
            if (requireDistinctLeft && probe.containsKey(k)) {
                return false
            }
            probe[k] = k
            if (resultIsOverflow && leftIsOverflow && k != null && isLiveGeneratedKey(left, k)) {
                probeGeneratedKeys!!.add(k)
            }
        }
        if (requireDistinctLeft && probe.size != left.size) {
            return false
        }
        for (rawKey in right.keys) {
            val incomingGenerated =
                resultIsOverflow && rightIsOverflow && isLiveGeneratedKey(right, rawKey)
            if (probe.containsKey(rawKey)) {
                val matchedKey = probe[rawKey]
                if (resultIsOverflow && matchedKey != rawKey) {
                    val matchedGenerated =
                        matchedKey != null && probeGeneratedKeys!!.contains(matchedKey)
                    if (
                        incomingGenerated ||
                            matchedGenerated ||
                            parseCanonicalIndex(rawKey) != null ||
                            parseCanonicalIndex(matchedKey) != null
                    ) {
                        return false
                    }
                }
                if (incomingGenerated && matchedKey != null) {
                    probeGeneratedKeys!!.add(matchedKey)
                }
            } else {
                probe[rawKey] = rawKey
                if (incomingGenerated && rawKey != null) {
                    probeGeneratedKeys!!.add(rawKey)
                }
            }
        }
    } catch (_: ClassCastException) {
        return false
    } catch (_: NullPointerException) {
        return false
    }
    return true
}

private fun allocateEmptyTargetForShift(source: Map<*, *>): MutableMap<Any?, Any?> =
    when {
        source is IdentityHashMap<*, *> || hasEqualDistinctStringKeys(source.keys) ->
            IdentityHashMap()
        source is SortedMap<*, *> -> {
            @Suppress("UNCHECKED_CAST") TreeMap(source.comparator() as Comparator<Any?>?)
        }
        source is HybridIdentityMap || hasEqualDistinctKeys(source.keys) -> HybridIdentityMap()
        else -> OverflowMap()
    }

// Metadata records list origin, not ownership in this decode. Only the map itself is copied:
// `decode` detaches what it holds once, together with the other places that hold it.
internal fun ownedCopyOfOverflow(value: Any?): Any? {
    if (value !is Map<*, *> || !isOverflow(value)) return value
    val copy =
        createMergeTarget(
            left = value,
            right = null,
            isOverflow = true,
            isConflict = isConflict(value),
        )
    copyMapMetadata(value, copy)
    return copy
}

private data class ShiftEntry(val oldIdx: Long, val entryPos: Int)

private class ShiftPlan(
    val keys: Array<String?>,
    val indices: LongArray,
    val maxIndex: Long,
    val generated: MutableSet<Long>?,
)

// Plan before writing. A generated index above the cap moves with the list, while an
// explicit key with the same spelling reserves its position, even if visited last.
private fun planShift(
    currentSource: Map<*, *>,
    sourceEntries: List<Map.Entry<*, *>>,
    shift: Long,
    occupied: (String) -> Boolean,
): ShiftPlan {
    val sourceMax = getOverflowMaxIndex(currentSource)!!
    val explicitStringKeys = HashSet<String>()
    val shiftable = ArrayList<ShiftEntry>(sourceEntries.size)

    for (entryPos in sourceEntries.indices) {
        val k = sourceEntries[entryPos].key
        val index = overflowIndex(currentSource, k)
        if (index != null) {
            shiftable.add(ShiftEntry(index, entryPos))
            continue
        }
        if (k is String) {
            explicitStringKeys.add(k)
        }
    }

    shiftable.sortWith(compareBy({ it.oldIdx }, { it.entryPos }))

    val destKeyByEntryPos = arrayOfNulls<String>(sourceEntries.size)
    val destIdxByEntryPos = LongArray(sourceEntries.size) { -1L }
    var lastAssignedDest: Long? = null
    var resultMax = Math.addExact(sourceMax, shift)
    var resultGeneratedIndices: MutableSet<Long>? = null

    for ((oldIdx, entryPos) in shiftable) {
        val base = Math.addExact(oldIdx, shift)
        var dest =
            if (lastAssignedDest != null) {
                val minNext = Math.addExact(lastAssignedDest, 1L)
                if (base > minNext) base else minNext
            } else {
                base
            }
        var destStr = dest.toString()
        while (destStr in explicitStringKeys || occupied(destStr)) {
            dest = Math.addExact(dest, 1L)
            destStr = dest.toString()
        }
        destKeyByEntryPos[entryPos] = destStr
        destIdxByEntryPos[entryPos] = dest
        lastAssignedDest = dest
        if (dest > resultMax) {
            resultMax = dest
        }
        if (dest > MAX_SAFE_ARRAY_INDEX) {
            val gens =
                resultGeneratedIndices ?: LinkedHashSet<Long>().also { resultGeneratedIndices = it }
            gens.add(dest)
        }
    }

    return ShiftPlan(destKeyByEntryPos, destIdxByEntryPos, resultMax, resultGeneratedIndices)
}

internal fun shiftOverflowMap(
    currentTarget: Any?,
    currentSource: Map<*, *>,
): MutableMap<Any?, Any?> {
    if (currentTarget is Undefined) {
        val resultMap = allocateEmptyTargetForShift(currentSource)
        for ([k, v] in currentSource) {
            resultMap[k] = v
        }
        copyMapMetadata(currentSource, resultMap)
        return resultMap
    }
    // The target goes at 0. A source that already holds 0 is an appended list and shifts by 1,
    // but one without 0 (like `a[20]` past `listLimit`) keeps the indices it was given.
    val shift = if (currentSource.keys.any { parseCanonicalIndex(it) == 0L }) 1L else 0L
    val sourceEntries = currentSource.entries.toList()
    val plan = planShift(currentSource, sourceEntries, shift) { it == "0" }
    val plannedEntries = ArrayList<Pair<Any?, Any?>>(sourceEntries.size + 1)
    plannedEntries.add("0" to currentTarget)
    for (entryPos in sourceEntries.indices) {
        val entry = sourceEntries[entryPos]
        val outKey = plan.keys[entryPos] ?: entry.key
        plannedEntries.add(outKey to entry.value)
    }

    var resultMap = allocateEmptyTargetForShift(currentSource)
    if (resultMap !is SortedMap<*, *>) {
        for ([k, v] in plannedEntries) {
            resultMap[k] = v
        }
    } else {
        var widenNeeded = false
        for ([k, v] in plannedEntries) {
            try {
                if (resultMap.containsKey(k)) {
                    widenNeeded = true
                    break
                }
                resultMap[k] = v
            } catch (_: ClassCastException) {
                widenNeeded = true
                break
            } catch (_: NullPointerException) {
                widenNeeded = true
                break
            }
        }
        if (widenNeeded) {
            val allPlannedKeys = plannedEntries.map { it.first }
            resultMap =
                when {
                    hasEqualDistinctStringKeys(allPlannedKeys) -> IdentityHashMap()
                    hasEqualDistinctKeys(allPlannedKeys) -> HybridIdentityMap()
                    else -> OverflowMap()
                }
            for ([k, v] in plannedEntries) {
                resultMap[k] = v
            }
        }
    }

    val resultGeneratedKeyRefs =
        if (resultMap is IdentityHashMap<*, *> && !plan.generated.isNullOrEmpty()) {
            val refs = Collections.newSetFromMap(IdentityHashMap<String, Boolean>())
            for (entryPos in sourceEntries.indices) {
                if (plan.indices[entryPos] > MAX_SAFE_ARRAY_INDEX) {
                    refs.add(plan.keys[entryPos]!!)
                }
            }
            refs.ifEmpty { null }
        } else {
            null
        }

    setOverflowMeta(resultMap, plan.maxIndex, plan.generated, resultGeneratedKeyRefs)
    return resultMap
}

private class DisplacedSlot(val index: Long, val key: String, val value: Any?)

/**
 * Finds the live generated slots of [target] that an explicit key in [explicitStringKeys] would
 * overwrite, in ascending index order. Explicit keys are never canonical indices, so a match is
 * always a generated key above the safe-integer cap.
 */
private fun findDisplacedSlots(
    target: Map<*, *>,
    explicitStringKeys: Set<String>,
): List<DisplacedSlot> {
    if (explicitStringKeys.isEmpty() || getOverflowGeneratedIndices(target).isNullOrEmpty()) {
        return emptyList()
    }
    val displaced = ArrayList<DisplacedSlot>()
    fun consider(key: String, value: Any?) {
        val index = overflowIndex(target, key) ?: return
        displaced.add(DisplacedSlot(index, key, value))
    }
    if (target is IdentityHashMap<*, *> || target is SortedMap<*, *>) {
        // Keep the exact key reference: identity and comparator lookups need it.
        for ([key, value] in target) {
            if (key is String && key in explicitStringKeys) consider(key, value)
        }
    } else {
        for (key in explicitStringKeys) {
            if (target.containsKey(key)) consider(key, target[key])
        }
    }
    displaced.sortBy { it.index }
    return displaced
}

/**
 * Preflights every surviving target key and planned append key against a [SortedMap]'s comparator
 * before mutating [target], returning `false` when distinct spellings coalesce or when the
 * comparator rejects a key with a type or null error.
 */
private fun sortedMapAcceptsAppend(
    target: SortedMap<*, *>,
    displaced: List<DisplacedSlot>,
    relocatedKeys: Array<String?>,
    entries: List<Map.Entry<*, *>>,
    plan: ShiftPlan,
): Boolean {
    @Suppress("UNCHECKED_CAST") val cmp = target.comparator() as Comparator<Any?>?
    val probe = TreeMap<Any?, Any?>(cmp)
    val displacedRefs =
        if (displaced.isEmpty()) null
        else
            Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>()).apply {
                for (slot in displaced) add(slot.key)
            }

    return try {
        for (key in target.keys) {
            if (displacedRefs != null && key in displacedRefs) continue
            probe[key] = key
        }
        for (i in displaced.indices) {
            val destKey = relocatedKeys[i]!!
            if (probe.containsKey(destKey)) return false
            probe[destKey] = destKey
        }
        for ([i, entry] in entries.withIndex()) {
            val plannedKey = plan.keys[i]
            if (plannedKey == null) {
                val key = entry.key
                if (probe.containsKey(key)) {
                    if (probe[key] != key) return false
                } else {
                    probe[key] = key
                }
            } else {
                if (probe.containsKey(plannedKey)) return false
                probe[plannedKey] = plannedKey
            }
        }
        true
    } catch (_: ClassCastException) {
        false
    } catch (_: NullPointerException) {
        false
    }
}

/**
 * Appends the entries of the overflow map [source] to [target] after [offset], keeping each entry's
 * position relative to the others, and records the new highest index.
 *
 * An explicit key of [source] keeps its spelling. When it lands on a live generated slot of
 * [target], that slot's value moves to the next free index from [offset] instead of being
 * overwritten. Every destination is planned with checked arithmetic before [target] changes.
 */
private fun appendOverflow(
    target: MutableMap<Any?, Any?>,
    offset: Long,
    source: Map<*, *>,
): MutableMap<Any?, Any?> {
    var result = target
    val entries = source.entries.toList()
    val reserved = HashSet<String>()
    for (entry in entries) {
        val key = entry.key
        if (key is String && overflowIndex(source, key) == null) reserved.add(key)
    }
    val displaced = findDisplacedSlots(target, reserved)
    val targetKeys =
        if (target is IdentityHashMap<*, *> || target is SortedMap<*, *>)
            buildExactStringKeys(target)
        else target.keys
    val occupied: (String) -> Boolean = { it in reserved || it in targetKeys }

    val relocatedKeys = arrayOfNulls<String>(displaced.size)
    val relocatedIndices = LongArray(displaced.size)
    var maxRelocated = -1L
    var dest = offset
    for (i in displaced.indices) {
        var destStr = dest.toString()
        while (occupied(destStr)) {
            dest = Math.addExact(dest, 1L)
            destStr = dest.toString()
        }
        reserved.add(destStr)
        relocatedKeys[i] = destStr
        relocatedIndices[i] = dest
        maxRelocated = dest
    }
    val plan = planShift(source, entries, offset, occupied)

    if (
        result is SortedMap<*, *> &&
            !sortedMapAcceptsAppend(result, displaced, relocatedKeys, entries, plan)
    ) {
        val widened = LinkedHashMap<Any?, Any?>(target.size + entries.size)
        for ([key, value] in target) widened[key] = value
        copyMapMetadata(target, widened)
        result = widened
    }

    for ([i, slot] in displaced.withIndex()) {
        result.remove(slot.key)
        invalidateCompactedGeneratedKey(result, slot.key)
        val destStr = relocatedKeys[i]!!
        result = putAppendEntry(result, destStr, slot.value, isOverflow = true)
        recordGeneratedOverflowKey(result, relocatedIndices[i], destStr)
    }
    for ([i, entry] in entries.withIndex()) {
        val key = plan.keys[i]
        if (key == null) {
            val previous = result
            result = putMapEntryGuarded(result, entry.key, entry.value)
            if (previous !== result) copyMapMetadata(previous, result)
            invalidateCompactedGeneratedKey(result, entry.key)
            markNamedOverflow(result)
        } else {
            result = putAppendEntry(result, key, entry.value, isOverflow = true)
            if (plan.indices[i] > MAX_SAFE_ARRAY_INDEX) {
                recordGeneratedOverflowKey(result, plan.indices[i], key)
            }
        }
    }
    updateOverflowMaxIndex(result, maxOf(plan.maxIndex, maxRelocated))
    return result
}

/**
 * Combines two objects into a list or a map if the list limit is exceeded.
 *
 * @param a The first object to combine.
 * @param b The second object to combine.
 * @param limit The maximum number of elements allowed in a list.
 * @param throwOnLimitExceeded Throw instead of returning an overflow map.
 * @return A list or a map containing the combined elements.
 */
internal fun combine(a: Any?, b: Any?, limit: Int, throwOnLimitExceeded: Boolean = false): Any {
    // If 'a' is already an overflow object, add to it
    if (a is MutableMap<*, *> && isOverflow(a)) {
        if (throwOnLimitExceeded) throw listLimitExceeded(limit)

        @Suppress("UNCHECKED_CAST") var targetMap = a as MutableMap<Any?, Any?>
        var curMax = getOverflowMaxIndex(targetMap)!!
        // An overflow map stands for a list past the limit: append its values the way
        // `addAll` spreads a list.
        if (b is Map<*, *> && isOverflow(b)) {
            return appendOverflow(targetMap, Math.addExact(curMax, 1L), b)
        }
        val exactKeys =
            if (targetMap is IdentityHashMap<*, *> || targetMap is SortedMap<*, *>) {
                buildExactStringKeys(targetMap)
            } else {
                null
            }
        val items: Iterable<Any?> = b as? Iterable<*> ?: listOf(b)
        for (value in items) {
            val [next, nextStr] = nextFreeIndex(targetMap, curMax, exactKeys)
            targetMap =
                putAppendEntry(
                    target = targetMap,
                    keyStr = nextStr,
                    value = value,
                    isOverflow = true,
                )
            exactKeys?.add(nextStr)
            curMax = next
            updateOverflowMaxIndex(targetMap, curMax)
            if (curMax > MAX_SAFE_ARRAY_INDEX) {
                recordGeneratedOverflowKey(targetMap, curMax, nextStr)
            }
        }
        return targetMap
    }

    val result = mutableListOf<Any?>()

    @Suppress("UNCHECKED_CAST")
    when (a) {
        is Iterable<*> -> result.addAll(a)
        else -> result.add(a)
    }

    if (b is Map<*, *> && isOverflow(b)) {
        return appendOverflow(listToOverflowMap(result), result.size.toLong(), b)
    }

    @Suppress("UNCHECKED_CAST")
    when (b) {
        is Iterable<*> -> result.addAll(b)
        else -> result.add(b)
    }

    if (result.size > limit) {
        if (throwOnLimitExceeded) throw listLimitExceeded(limit)

        val map = OverflowMap()
        result.forEachIndexed { index, item ->
            if (item !is Undefined) {
                map[index.toString()] = item
            }
        }
        map.maxIndex = result.lastIndex.toLong()
        return map
    }

    return result
}

/**
 * [combine] for a list the caller itself built with [combine]: appends `b` to it, so that a run of
 * duplicate keys does not copy the list each time. Returns `false`, leaving the list as it was,
 * when the result would not be that same list (it is not a list, `b` is an overflow map, or the
 * limit would be exceeded).
 */
internal fun appendInPlace(a: Any?, b: Any?, limit: Int): Boolean {
    if (a !is MutableList<*> || (b is Map<*, *> && isOverflow(b))) return false
    @Suppress("UNCHECKED_CAST") val list = a as MutableList<Any?>
    if (b is Iterable<*>) {
        if (b !is Collection<*> || b.size > limit - list.size) return false
        list.addAll(b)
    } else {
        if (list.size >= limit) return false
        list.add(b)
    }
    return true
}

/**
 * Combines two objects into a list. If either object is an Iterable, its elements are added to the
 * list. If either object is a primitive, it is added as a single element.
 *
 * @param a The first object to combine.
 * @param b The second object to combine.
 * @return A list containing the combined elements.
 */
internal fun <T> combine(a: Any?, b: Any?): List<T> {
    val result = mutableListOf<T>()

    @Suppress("UNCHECKED_CAST")
    when (a) {
        is Iterable<*> -> result.addAll(a as Iterable<T>)
        else -> result.add(a as T)
    }

    @Suppress("UNCHECKED_CAST")
    when (b) {
        is Iterable<*> -> result.addAll(b as Iterable<T>)
        else -> result.add(b as T)
    }

    return result
}
