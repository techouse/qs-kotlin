package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap

internal const val MAX_DENSE_GAP = 16

/** [budget], if given, counts what this reads of [values] when it is no list. */
internal fun positionalMembers(values: Iterable<*>, budget: MergeBudget? = null): List<*>? {
    if (values is SingleSlotList) return values.takeIf { it.element is Map<*, *> }
    if (values is SparseList) return values.takeIf { it.allSlots { item -> item is Map<*, *> } }
    if (values is List<*>)
        return values.takeIf { it.all { item -> item is Map<*, *> || item is Undefined } }
    val items = ArrayList<Any?>()
    var positional = true
    for (value in values) {
        items.add(value)
        if (value !is Map<*, *> && value !is Undefined) {
            positional = false
            break
        }
    }
    // What was read counts, the member that ended the search included.
    if (positional) budget?.consume(values, items.size) else budget?.noteFirst(values, items)
    budget?.spendEntries(items.size)
    return if (positional) items else null
}

internal fun hasUndefinedHoles(list: List<*>): Boolean =
    when (list) {
        is SingleSlotList -> list.slot > 0 || list.element is Undefined
        is SparseList -> list.occupied < list.size
        else -> list.any { it is Undefined }
    }

internal fun countDefined(values: List<Any?>): Int {
    if (values is SparseList) return values.occupied
    if (values is SingleSlotList) return if (values.element is Undefined) 0 else 1
    var count = 0
    for (v in values) {
        if (v !is Undefined) count++
    }
    return count
}

internal fun limitedPair(first: Any?, second: Any?, options: DecodeOptions): Any {
    if (2 > options.listLimit) {
        if (options.throwOnLimitExceeded) {
            throw listLimitExceeded(options.listLimit)
        }
        return OverflowMap().apply {
            this["0"] = first
            this["1"] = second
            maxIndex = 1L
        }
    }
    return mutableListOf(first, second)
}

/**
 * Reference-identity key for active `(target, source)` container pairs during structured-input
 * merges (post-`v6.17.1` safety exception derived from upstream `6b64e77`, Decision D6). Never
 * invokes `equals` or `hashCode` on the merged containers.
 */
internal class MergePairKey(val target: Any, val source: Any) {
    private val hash: Int = 31 * System.identityHashCode(target) + System.identityHashCode(source)

    override fun hashCode(): Int = hash

    override fun equals(other: Any?): Boolean =
        other is MergePairKey && other.target === target && other.source === source
}

internal fun isContainerForCycleGuard(value: Any?): Boolean =
    value is Map<*, *> || value is Iterable<*>

internal enum class MergePhase {
    START,
    LIST_ITER,
    MAP_ITER,
    OVERFLOW_ITER,
}

internal data class MergeFrame(
    var target: Any?,
    var source: Any?,
    val options: DecodeOptions,
    val onResult: (Any?) -> Unit,
    var phase: MergePhase = MergePhase.START,
    var activePairKey: MergePairKey? = null,
    var targetList: MutableList<Any?>? = null,
    var sourceList: List<Any?>? = null,
    var sourceListLength: Int = 0,
    var sourceListIndices: IntArray? = null,
    var listIndex: Int = 0,
    var targetIsSet: Boolean = false,
    var sawUndefined: Boolean = false,
    // The target's entries are already counted for this merge step, so no later pass is.
    var countedTarget: Boolean = false,
    var mergeTarget: MutableMap<Any?, Any?>? = null,
    var sourceMap: Map<*, *>? = null,
    var lastCheckedSourceMap: Map<*, *>? = null,
    var sourceRequiresPureIdentity: Boolean = false,
    var sourceRequiresHybridIdentity: Boolean = false,
    var sourceKeys: List<Any?>? = null,
    var sourceKeyIndex: Int = 0,
    var hasPendingWriteKey: Boolean = false,
    var pendingWriteKey: Any? = null,
    var preExistingUniqueStringKeys: Map<String, String>? = null,
    var overflowTarget: OverflowMap? = null,
    var overflowEntries: List<Pair<String, Any?>>? = null,
    var overflowIndex: Int = 0,
)

internal fun isObjectLike(value: Any?): Boolean =
    value is Map<*, *> || value is Iterable<*> || isOpaqueObject(value)

/**
 * An overflow map stands for a list past `listLimit`, so a list (or another overflow map) merged
 * into it is merged as a list: a free index takes the value, two objects at the same index merge,
 * and any other value at a taken index is appended after the highest one. Returns the overflow map
 * to merge into (converting a list target), or `null` when the pair is not two list-like values, so
 * that the generic object merge applies. An overflow map that holds a named key, or that merged an
 * object, is an object past the limit, not a list stand-in.
 */
internal fun listLikeOverflowTarget(
    target: Any?,
    source: Any?,
    copyState: CopyState?,
): OverflowMap? {
    val sourceIsList = source is List<*>
    val sourceIsOverflow = source is OverflowMap && isOverflow(source)
    if (!sourceIsList && !sourceIsOverflow) return null
    if (!sourceIsList && isConflict(target)) return null
    return when {
        target is OverflowMap && isOverflow(target) && !target.named ->
            writableTrackedMap(target, copyState) as? OverflowMap
        target is List<*> && !isConflict(target) && sourceIsOverflow -> listToOverflowMap(target)
        else -> null
    }
}

private fun writableTrackedMap(map: Map<*, *>, copyState: CopyState?): Map<*, *> =
    if (copyState != null && map !in copyState.copiedContainers) {
        copyInputValue(map, copyState) as Map<*, *>
    } else {
        map
    }

/** The entries of a list or overflow map in the order JavaScript walks them (indices first). */
internal fun listLikeEntries(source: Any?, copyState: CopyState?): List<Pair<String, Any?>> {
    if (source is List<*>) {
        val entries = ArrayList<Pair<String, Any?>>()
        source.forEachDefined { i, value ->
            entries.add(i.toString() to resolveReplacement(value, copyState))
        }
        return entries
    }
    val indexed = ArrayList<Pair<Long, Pair<String, Any?>>>()
    val named = ArrayList<Pair<String, Any?>>()
    for ([key, value] in source as Map<*, *>) {
        val text = key.toString()
        val index = overflowIndex(source, key)
        val entry = text to resolveReplacement(value, copyState)
        if (index != null) indexed.add(index to entry) else named.add(entry)
    }
    indexed.sortBy { it.first }
    return indexed.map { it.second } + named
}

internal fun isFalsyPrimitiveForMerge(value: Any?): Boolean =
    when (value) {
        null -> true
        is Undefined -> true
        is String -> value.isEmpty()
        is Boolean -> !value
        is Byte -> value.toInt() == 0
        is Short -> value.toInt() == 0
        is Int -> value == 0
        is Long -> value == 0L
        is Float -> value == 0f || value.isNaN()
        is Double -> value == 0.0 || value.isNaN()
        else -> false
    }

/**
 * A built-in object that merges as a value, like a primitive: [Merge.merge] neither merges into it
 * nor reads its keys (the Kotlin counterpart of a JavaScript `Date`, `RegExp` or `Buffer`).
 */
internal fun isOpaqueObject(value: Any?): Boolean =
    value != null &&
        value !is CharSequence &&
        value !is Number &&
        value !is Boolean &&
        value !is Char &&
        value !is Enum<*> &&
        value !is Map<*, *> &&
        value !is Iterable<*> &&
        value !is Undefined

internal fun enforceListLimit(values: List<Any?>, options: DecodeOptions): Any {
    // Parsed lists stay sparse until compaction, so count the elements, not the holes.
    if (values.size <= options.listLimit || countDefined(values) <= options.listLimit) {
        return values
    }
    if (options.throwOnLimitExceeded) throw listLimitExceeded(options.listLimit)
    return listToOverflowMap(values)
}

internal fun isNumericStartingString(key: Any?): Boolean =
    key is String && key.isNotEmpty() && key[0] in '0'..'9'

private fun buildUniqueStringKeyMap(map: Map<*, *>): HashMap<String, String?> {
    val unique = HashMap<String, String?>()
    for (k in map.keys) {
        if (k is String) {
            if (unique.containsKey(k)) {
                unique[k] = null
            } else {
                unique[k] = k
            }
        }
    }
    return unique
}

/** Per-invocation state and helper operations for [Merge.merge]. */
internal class MergeContext(
    val copyState: CopyState?,
    val activePairs: MutableSet<MergePairKey>?,
    val owned: MutableSet<Any>?,
) {
    val budget: MergeBudget? = copyState?.budget
    val stack = ArrayDeque<MergeFrame>()
    private val framesByActiveObj: IdentityHashMap<Any, ArrayList<MergeFrame>>? =
        if (activePairs != null) IdentityHashMap() else null
    private val liveUniqueNumericKeys = IdentityHashMap<Map<*, *>, HashMap<String, String?>>()
    val identityMapsWithStringKeys: MutableSet<Map<*, *>> =
        Collections.newSetFromMap(IdentityHashMap())
    private val identityMapsWithoutStringKeys: MutableSet<Map<*, *>> =
        Collections.newSetFromMap(IdentityHashMap())

    // Containers created by this decode may be updated in place instead of being copied again.
    fun isOwned(container: Any): Boolean =
        owned?.contains(container) == true ||
            copyState?.copiedContainers?.contains(container) == true

    fun indexActiveFrame(obj: Any, frame: MergeFrame) {
        val map = framesByActiveObj ?: return
        val bucket = map[obj] ?: ArrayList<MergeFrame>(2).also { map[obj] = it }
        bucket.add(frame)
    }

    private fun unindexActiveFrame(obj: Any, frame: MergeFrame) {
        val map = framesByActiveObj ?: return
        val bucket = map[obj] ?: return
        for (i in bucket.lastIndex downTo 0) {
            if (bucket[i] === frame) {
                val last = bucket.removeAt(bucket.lastIndex)
                if (i < bucket.size) {
                    bucket[i] = last
                }
                break
            }
        }
        if (bucket.isEmpty()) {
            map.remove(obj)
        }
    }

    fun finishFrame(frame: MergeFrame, value: Any?) {
        stack.removeLast()
        val pair = frame.activePairKey
        if (pair != null && activePairs != null) {
            activePairs.remove(pair)
            unindexActiveFrame(pair.target, frame)
            if (pair.target !== pair.source) {
                unindexActiveFrame(pair.source, frame)
            }
            frame.activePairKey = null
        }
        frame.onResult(value)
    }

    fun identityMapHasStringKey(map: IdentityHashMap<*, *>): Boolean {
        if (map in identityMapsWithStringKeys) return true
        if (map in identityMapsWithoutStringKeys) return false
        // For a map this decode made the answer outlasts this call: every merge would scan it
        // again, and nothing takes its String keys away while merging.
        val state = copyState?.takeIf { isOwned(map) }
        val hasStr = state?.withStringKey?.contains(map) == true || map.keys.any { it is String }
        if (hasStr) {
            identityMapsWithStringKeys.add(map)
            state?.withStringKey?.add(map)
        } else {
            identityMapsWithoutStringKeys.add(map)
        }
        return hasStr
    }

    /** Whether choosing the key policy reads every key of [map], as for a `TreeMap`. */
    fun scansKeys(map: Map<*, *>): Boolean =
        !isStandardValueEqualityMap(map) &&
            map !is HybridIdentityMap &&
            !(map is IdentityHashMap<*, *> && identityMapHasStringKey(map))

    private fun getLiveUniqueNumericKeys(map: Map<*, *>): HashMap<String, String?> =
        liveUniqueNumericKeys[map]
            ?: HashMap<String, String?>().also { unique ->
                copyState?.budget?.spend(map)
                for (k in map.keys) {
                    if (isNumericStartingString(k)) {
                        val s = k as String
                        if (unique.containsKey(s)) {
                            unique[s] = null
                        } else {
                            unique[s] = s
                        }
                    }
                }
                liveUniqueNumericKeys[map] = unique
            }

    /** The keys an appended index must avoid, or null if [nextFreeIndex] looks them up. */
    fun exactKeysToAvoid(map: Map<*, *>): Set<String>? {
        if (map is IdentityHashMap<*, *>) return getLiveUniqueNumericKeys(map).keys
        // A sorted map is read for them each time.
        if (map is SortedMap<*, *>) copyState?.budget?.spend(map)
        return null
    }

    fun recordWrittenKey(map: Map<*, *>, key: Any?) {
        if (key is String && map is IdentityHashMap<*, *>) {
            identityMapsWithoutStringKeys.remove(map)
            identityMapsWithStringKeys.add(map)
        }
        if (!isNumericStartingString(key)) return
        val unique = liveUniqueNumericKeys[map] ?: return
        val s = key as String
        if (!unique.containsKey(s)) {
            unique[s] = s
        } else if (unique[s] !== s) {
            unique[s] = null
        }
    }

    fun sourceNeedsPureIdentity(source: Map<*, *>): Boolean =
        (source is IdentityHashMap<*, *> && identityMapHasStringKey(source)) ||
            mapHasEqualDistinctStringKeys(source)

    fun sourceNeedsHybridIdentity(source: Map<*, *>): Boolean =
        source is IdentityHashMap<*, *> ||
            source is HybridIdentityMap ||
            (source !is SortedMap<*, *> && mapHasEqualDistinctKeys(source))

    fun onTargetWidened(oldMap: Map<*, *>, newMap: MutableMap<Any?, Any?>) {
        if (oldMap === newMap) return
        liveUniqueNumericKeys.remove(oldMap)
        liveUniqueNumericKeys.remove(newMap)
        identityMapsWithStringKeys.remove(oldMap)
        identityMapsWithoutStringKeys.remove(oldMap)
        val indexMap = framesByActiveObj ?: return
        val affected = indexMap.remove(oldMap) ?: return
        val oldIsStandard =
            oldMap !is IdentityHashMap<*, *> &&
                oldMap !is HybridIdentityMap &&
                oldMap !is SortedMap<*, *>
        val newIsIdentity = newMap is IdentityHashMap<*, *>
        val newIsStandard =
            newMap !is IdentityHashMap<*, *> &&
                newMap !is HybridIdentityMap &&
                newMap !is SortedMap<*, *>
        val becameIdentity = newIsIdentity && oldMap !is IdentityHashMap<*, *>
        val remapStringPending =
            (oldIsStandard && !newIsStandard) || (oldMap is HybridIdentityMap && newIsIdentity)
        val remapObjectPending = oldIsStandard && !newIsStandard
        var preWideningStringKeys: HashMap<String, String?>? = null
        var preWideningObjectKeys: HashMap<Any?, Any?>? = null

        for (f in affected) {
            if (f.mergeTarget === oldMap) {
                if (becameIdentity && f.preExistingUniqueStringKeys == null) {
                    val liveSrc =
                        f.sourceMap?.let { resolveReplacement(it, copyState) as Map<*, *> }
                    val remainingSourceKeys = f.sourceKeys
                    if (liveSrc !is IdentityHashMap<*, *> && remainingSourceKeys != null) {
                        var hasNumericRemaining = false
                        for (i in f.sourceKeyIndex until remainingSourceKeys.size) {
                            if (isNumericStartingString(remainingSourceKeys[i])) {
                                hasNumericRemaining = true
                                break
                            }
                        }
                        if (hasNumericRemaining) {
                            val fullSnapshot =
                                preWideningStringKeys
                                    ?: buildUniqueStringKeyMap(oldMap).also {
                                        preWideningStringKeys = it
                                    }
                            var scoped: HashMap<String, String>? = null
                            for (i in f.sourceKeyIndex until remainingSourceKeys.size) {
                                val rk = remainingSourceKeys[i]
                                if (isNumericStartingString(rk)) {
                                    val rs = rk as String
                                    val stored = fullSnapshot[rs]
                                    if (stored != null) {
                                        if (scoped == null) scoped = HashMap()
                                        scoped[rs] = stored
                                    }
                                }
                            }
                            f.preExistingUniqueStringKeys = scoped
                        }
                    }
                }
                if (f.hasPendingWriteKey) {
                    val pendingKey = f.pendingWriteKey
                    if (pendingKey is String) {
                        if (remapStringPending) {
                            val snapshot =
                                preWideningStringKeys
                                    ?: buildUniqueStringKeyMap(oldMap).also {
                                        preWideningStringKeys = it
                                    }
                            val stored = snapshot[pendingKey]
                            if (stored != null) {
                                f.pendingWriteKey = stored
                            }
                        }
                    } else if (remapObjectPending) {
                        val objSnapshot =
                            preWideningObjectKeys
                                ?: HashMap<Any?, Any?>().also { map ->
                                    for (k in oldMap.keys) {
                                        if (k !is String && !map.containsKey(k)) {
                                            map[k] = k
                                        }
                                    }
                                    preWideningObjectKeys = map
                                }
                        if (objSnapshot.containsKey(pendingKey)) {
                            f.pendingWriteKey = objSnapshot[pendingKey]
                        }
                    }
                }
                f.mergeTarget = newMap
            }

            val pair = f.activePairKey ?: continue
            activePairs!!.remove(pair)
            val nextTarget = if (pair.target === oldMap) newMap else pair.target
            val nextSource = if (pair.source === oldMap) newMap else pair.source
            val migrated = MergePairKey(nextTarget, nextSource)
            activePairs.add(migrated)
            f.activePairKey = migrated
            indexActiveFrame(newMap, f)
        }
    }

    fun onListPromoted(oldList: List<*>, newList: SparseList) {
        val indexMap = framesByActiveObj ?: return
        val affected = indexMap.remove(oldList) ?: return
        for (f in affected) {
            if (f.targetList === oldList) {
                f.targetList = newList
            }
            val pair = f.activePairKey ?: continue
            activePairs!!.remove(pair)
            val nextTarget = if (pair.target === oldList) newList else pair.target
            val nextSource = if (pair.source === oldList) newList else pair.source
            val migrated = MergePairKey(nextTarget, nextSource)
            activePairs.add(migrated)
            f.activePairKey = migrated
            indexActiveFrame(newList, f)
        }
    }

    fun applyPostKeyMetadata(
        activeTarget: MutableMap<Any?, Any?>,
        liveSourceMap: Map<*, *>?,
        rawKey: Any?,
        writeKey: Any?,
    ) {
        if (liveSourceMap != null && isOverflow(liveSourceMap)) {
            val srcMax = getOverflowMaxIndex(liveSourceMap)!!
            inheritOverflowIndex(activeTarget, srcMax)
            if (rawKey is String && isLiveGeneratedKey(liveSourceMap, rawKey)) {
                val srcMaxDigits = srcMax.toString().length
                val parsedGen = parseGeneratedIndex(rawKey, srcMaxDigits)
                if (parsedGen != null) {
                    if (writeKey is String) {
                        recordGeneratedOverflowKey(activeTarget, parsedGen, writeKey)
                    }
                    val curMax = getOverflowMaxIndex(activeTarget)
                    if (curMax == null || parsedGen > curMax) {
                        updateOverflowMaxIndex(activeTarget, parsedGen)
                    }
                }
            }
        }
        val canonIdx = parseCanonicalIndex(writeKey)
        if (canonIdx != null) {
            if (isOverflow(activeTarget)) {
                val curMax = getOverflowMaxIndex(activeTarget)
                if (curMax == null || canonIdx > curMax) {
                    updateOverflowMaxIndex(activeTarget, canonIdx)
                }
            } else if (isConflict(activeTarget)) {
                val curConflict = getConflictMaxIndex(activeTarget)
                if (curConflict == null || canonIdx > curConflict) {
                    setConflictMaxIndex(activeTarget, canonIdx)
                }
            }
        }
    }

    /** Makes a map this merge built known to the copy state: see [CopyState.rememberMade]. */
    fun <T> made(value: T): T {
        if (value is Map<*, *>) copyState?.rememberMade(value)
        return value
    }

    /** Counts the [read] entries of [source], some of which decode may have dropped. */
    fun spendReadEntries(source: Any?, read: Int) {
        budget?.consume(source, read)
        budget?.spendEntries(read)
    }

    /** Counts a source or target that may only be measured after decode has read it. */
    fun spendRead(source: Any?, items: Collection<*>) {
        budget?.consume(source, items.size)
        budget?.spend(items)
    }

    /**
     * Whether decode may ask [value] for its size to count it. A collection of the caller's own
     * type is counted by what was read of it instead: decode itself may never need its size.
     */
    fun hasKnownSize(value: Collection<*>): Boolean =
        budget == null || value is List<*> || !isUnwalked(value)

    /** Copies an item of a non-list [from] so that merging does not write to the caller's. */
    fun unpackIfNeeded(value: Any?, fromNonListIterable: Boolean, from: Any?): Any? {
        if (copyState == null || !fromNonListIterable) return value
        copyState.budget?.noteFrom(from, value)
        return copyInputValue(value, copyState)
    }

    fun writableTrackedMutableMap(map: Map<*, *>): MutableMap<Any?, Any?> {
        // Overflow and conflict metadata is attached only to mutable maps.
        val writable =
            if (copyState != null && map !in copyState.copiedContainers) {
                copyInputValue(map, copyState)
            } else {
                map
            }
        @Suppress("UNCHECKED_CAST")
        return writable as MutableMap<Any?, Any?>
    }

    fun buildUniquePreExistingStringKeys(
        mergeTarget: MutableMap<Any?, Any?>,
        currentSource: Map<*, *>?,
        sourceKeys: List<Any?>,
    ): Map<String, String>? {
        if (mergeTarget !is IdentityHashMap<*, *> || currentSource is IdentityHashMap<*, *>) {
            return null
        }
        var hasNumeric = false
        for (k in sourceKeys) {
            if (isNumericStartingString(k)) {
                hasNumeric = true
                break
            }
        }
        if (!hasNumeric) return null
        val live = getLiveUniqueNumericKeys(mergeTarget)
        var scoped: HashMap<String, String>? = null
        for (k in sourceKeys) {
            if (isNumericStartingString(k)) {
                val s = k as String
                val existing = live[s]
                if (existing != null) {
                    if (scoped == null) scoped = HashMap()
                    scoped[s] = existing
                }
            }
        }
        return scoped
    }

    fun startMapSource(
        frame: MergeFrame,
        currentTarget: Any?,
        currentSource: Map<*, *>,
        targetIterable: Iterable<*>?,
    ) {
        val options = frame.options
        // Source is a Map
        val sourceIterable = iterableFacet(currentSource, copyState)
        if (currentTarget == null || currentTarget !is Map<*, *>) {
            if (currentTarget is Iterable<*>) {
                val wasConflict = isConflict(currentTarget)
                val indexed = made(LinkedHashMap<Any?, Any?>())
                var totalLen = 0
                if (currentTarget is List<*>) {
                    currentTarget.forEachDefined { i, value -> indexed[i.toString()] = value }
                    totalLen = currentTarget.size
                } else {
                    for (v in currentTarget) {
                        if (v !is Undefined) {
                            indexed[totalLen.toString()] = unpackIfNeeded(v, true, currentTarget)
                        }
                        totalLen++
                    }
                    budget?.markRead(currentTarget)
                }
                if (currentTarget is Collection<*> && hasKnownSize(currentTarget)) {
                    // Not asked for its size: a merged set hashes its members to tell it.
                    budget?.consume(currentTarget, totalLen)
                    budget?.spend(currentTarget)
                } else {
                    spendReadEntries(currentTarget, totalLen)
                }
                frame.countedTarget = true
                if (wasConflict) {
                    val conflictObj = made(ConflictMap())
                    conflictObj.putAll(indexed)
                    conflictObj.maxIndex = (totalLen - 1).toLong()
                    frame.target = conflictObj
                } else {
                    frame.target = indexed
                }
                return
            }

            if (isOverflow(currentSource)) {
                budget?.spend(currentSource)
                val resultMap = made(shiftOverflowMap(currentTarget, currentSource))
                finishFrame(frame, resultMap)
                return
            }

            // With `strictMerge`, a conflict that starts with the primitive also
            // appends later conflicts, so mark the pair like an object-first conflict.
            val mutableTarget: MutableList<Any?> =
                if (options.strictMerge && sourceIterable == null && currentTarget !is Undefined) {
                    ConflictList()
                } else {
                    mutableListOf()
                }
            if (currentTarget !is Undefined) {
                mutableTarget.add(currentTarget)
            }
            if (sourceIterable != null) {
                val fromNonList = sourceIterable !is List<*>
                var read = 0
                val items =
                    sourceIterable
                        .filterNot {
                            read++
                            it is Undefined
                        }
                        .map { unpackIfNeeded(it, fromNonList, sourceIterable) }
                if (fromNonList) budget?.markRead(sourceIterable)
                spendReadEntries(sourceIterable, read)
                mutableTarget.addAll(items)
            } else {
                budget?.spend(null)
                mutableTarget.add(currentSource)
            }
            finishFrame(frame, made(enforceListLimit(mutableTarget, options)))
            return
        }

        val targetIsOverflow = isOverflow(currentTarget)
        val sourceIsOverflow = isOverflow(currentSource)
        val resultIsOverflow = targetIsOverflow || sourceIsOverflow
        val resultIsConflict = !resultIsOverflow && isConflict(currentTarget)

        @Suppress("UNCHECKED_CAST")
        val normalizedTarget: Map<Any?, Any?> =
            if (targetIterable != null && sourceIterable == null) {
                val map = LinkedHashMap<Any?, Any?>()
                var read = 0
                targetIterable.forEachIndexed { index, v ->
                    read++
                    if (v !is Undefined) {
                        map[index.toString()] =
                            unpackIfNeeded(v, targetIterable !is List<*>, targetIterable)
                    }
                }
                if (targetIterable !is List<*>) budget?.markRead(targetIterable)
                budget?.spendEntries(read - map.size)
                map
            } else {
                currentTarget as Map<Any?, Any?>
            }

        // A conversion or a key scan; a list turned into a map above is counted once. With a
        // sorted source, choosing the key policy tries each of the target's keys in its order.
        if (
            currentTarget !== normalizedTarget ||
                scansKeys(normalizedTarget) ||
                (currentSource is SortedMap<*, *> &&
                    normalizedTarget !is IdentityHashMap<*, *> &&
                    normalizedTarget !is HybridIdentityMap)
        ) {
            budget?.spend(normalizedTarget)
            frame.countedTarget = true
        }
        budget?.spend(currentSource)
        val targetIsCopied = currentTarget === normalizedTarget && isOwned(currentTarget)
        val keyPolicy =
            mapKeyPolicy(
                normalizedTarget,
                currentSource,
                resultIsOverflow,
                ::identityMapHasStringKey,
            )
        val reusedInPlace =
            targetIsCopied &&
                currentTarget is MutableMap<*, *> &&
                canReuseMapInPlace(currentTarget, keyPolicy)

        if (!reusedInPlace && !frame.countedTarget) budget?.spend(normalizedTarget)

        @Suppress("UNCHECKED_CAST")
        val mergeTarget: MutableMap<Any?, Any?> =
            if (reusedInPlace) {
                currentTarget as MutableMap<Any?, Any?>
            } else {
                createMergeTarget(
                    left = normalizedTarget,
                    right = currentSource,
                    isOverflow = resultIsOverflow,
                    isConflict = resultIsConflict,
                    policy = keyPolicy,
                )
            }
        if (!reusedInPlace) {
            made(mergeTarget)
            owned?.add(mergeTarget)
            if (targetIsCopied) {
                recordWidened(currentTarget, mergeTarget, copyState)
                onTargetWidened(currentTarget, mergeTarget)
            }

            if (targetIsOverflow || resultIsConflict) {
                copyMapMetadata(currentTarget, mergeTarget, normalizedTarget.keys)
            }
        }

        frame.mergeTarget = mergeTarget
        frame.sourceMap = currentSource
        frame.lastCheckedSourceMap = currentSource
        val srcPure = sourceNeedsPureIdentity(currentSource)
        frame.sourceRequiresPureIdentity = srcPure
        frame.sourceRequiresHybridIdentity = !srcPure && sourceNeedsHybridIdentity(currentSource)
        frame.sourceList = null
        frame.sourceListIndices = null
        val snapshotKeys = currentSource.keys.toList()
        frame.sourceKeys = snapshotKeys
        frame.sourceKeyIndex = 0
        frame.preExistingUniqueStringKeys =
            buildUniquePreExistingStringKeys(mergeTarget, currentSource, snapshotKeys)
        frame.phase = MergePhase.MAP_ITER
    }

    fun startMapTargetNonMapSource(
        frame: MergeFrame,
        currentTarget: Map<*, *>,
        currentSource: Any?,
    ) {
        val options = frame.options
        if (currentSource is List<*>) {
            budget?.spend(currentSource)
            val definedIndices = ArrayList<Int>()
            val definedKeys = ArrayList<String>()
            currentSource.forEachDefined { i, _ ->
                definedIndices.add(i)
                definedKeys.add(i.toString())
            }
            val targetIsOverflow = isOverflow(currentTarget)
            val targetIsConflict = !targetIsOverflow && isConflict(currentTarget)
            val keyCheckMap: Map<*, *>? =
                if (currentTarget is SortedMap<*, *>) {
                    LinkedHashMap<String, Any?>(definedKeys.size).apply {
                        for (k in definedKeys) put(k, null)
                    }
                } else {
                    null
                }
            val targetIsCopied = isOwned(currentTarget)
            val keyPolicy = keyCheckMap?.let {
                mapKeyPolicy(currentTarget, it, targetIsOverflow, ::identityMapHasStringKey)
            }
            val reusedInPlace =
                targetIsCopied &&
                    currentTarget is MutableMap<*, *> &&
                    (keyPolicy == null || canReuseMapInPlace(currentTarget, keyPolicy))
            if (!reusedInPlace || scansKeys(currentTarget)) {
                budget?.spend(currentTarget)
            }
            @Suppress("UNCHECKED_CAST")
            val mergeTarget: MutableMap<Any?, Any?> =
                if (reusedInPlace) {
                    currentTarget as MutableMap<Any?, Any?>
                } else {
                    createMergeTarget(
                            left = currentTarget,
                            right = keyCheckMap,
                            isOverflow = targetIsOverflow,
                            isConflict = targetIsConflict,
                            policy =
                                keyPolicy
                                    ?: mapKeyPolicy(
                                        currentTarget,
                                        null,
                                        targetIsOverflow,
                                        ::identityMapHasStringKey,
                                    ),
                        )
                        .also {
                            copyMapMetadata(currentTarget, it)
                            made(it)
                            owned?.add(it)
                        }
                }
            if (!reusedInPlace && targetIsCopied) {
                recordWidened(currentTarget, mergeTarget, copyState)
                onTargetWidened(currentTarget, mergeTarget)
            }
            frame.mergeTarget = mergeTarget
            frame.sourceMap = null
            frame.lastCheckedSourceMap = null
            frame.sourceRequiresPureIdentity = false
            frame.sourceRequiresHybridIdentity = false
            frame.sourceList = currentSource
            frame.sourceListIndices = definedIndices.toIntArray()
            frame.sourceKeys = definedKeys
            frame.sourceKeyIndex = 0
            frame.preExistingUniqueStringKeys =
                buildUniquePreExistingStringKeys(mergeTarget, null, definedKeys)
            frame.phase = MergePhase.MAP_ITER
            return
        }
        if (currentSource is Iterable<*>) {
            val indexedSource = linkedMapOf<String, Any?>()
            var read = 0
            currentSource.forEachIndexed { index, item ->
                read++
                if (item !is Undefined) {
                    indexedSource[index.toString()] = unpackIfNeeded(item, true, currentSource)
                }
            }
            budget?.markRead(currentSource)
            // The map is counted as a source, so these items are input. What
            // was dropped on the way is counted here.
            budget?.consume(currentSource, read)
            budget?.spendEntries(read - indexedSource.size)
            frame.source = indexedSource
            return
        }
        // Appending reads the value; the target only if it is copied first.
        val copiesTarget =
            when {
                isOverflow(currentTarget) ||
                    (frame.options.strictMerge && isConflict(currentTarget)) ->
                    copyState != null && currentTarget !in copyState.copiedContainers
                // A conflict list refers to the map without reading it.
                frame.options.strictMerge -> false
                else -> !(currentTarget is MutableMap<*, *> && isOwned(currentTarget))
            }
        budget?.spend(if (copiesTarget) currentTarget else currentSource)
        if (isOverflow(currentTarget)) {
            var targetMap = writableTrackedMutableMap(currentTarget)
            val oldTargetMap = targetMap
            val curMax = getOverflowMaxIndex(targetMap)!!
            val exactKeys = exactKeysToAvoid(targetMap)
            val [next, nextStr] = nextFreeIndex(targetMap, curMax, exactKeys)
            targetMap =
                putAppendEntry(
                    target = targetMap,
                    keyStr = nextStr,
                    value = currentSource,
                    isOverflow = true,
                )
            recordWrittenKey(targetMap, nextStr)
            recordWidened(oldTargetMap, targetMap, copyState)
            onTargetWidened(oldTargetMap, targetMap)
            updateOverflowMaxIndex(targetMap, next)
            if (next > MAX_SAFE_ARRAY_INDEX) {
                recordGeneratedOverflowKey(targetMap, next, nextStr)
            }
            finishFrame(frame, targetMap)
            return
        }
        if (frame.options.strictMerge && isConflict(currentTarget)) {
            var targetMap = writableTrackedMutableMap(currentTarget)
            val oldTargetMap = targetMap
            val curConflictMax = getConflictMaxIndex(targetMap)!!
            val exactKeys = exactKeysToAvoid(targetMap)
            val [next, nextStr] = nextFreeIndex(targetMap, curConflictMax, exactKeys)
            if (frame.options.throwOnLimitExceeded && next >= frame.options.listLimit.toLong()) {
                throw listLimitExceeded(frame.options.listLimit)
            }
            targetMap =
                putAppendEntry(
                    target = targetMap,
                    keyStr = nextStr,
                    value = currentSource,
                    isOverflow = false,
                )
            recordWrittenKey(targetMap, nextStr)
            recordWidened(oldTargetMap, targetMap, copyState)
            onTargetWidened(oldTargetMap, targetMap)
            setConflictMaxIndex(targetMap, next)
            finishFrame(frame, targetMap)
            return
        }
        if (frame.options.strictMerge) {
            val conflict =
                if (2 > frame.options.listLimit) {
                    if (frame.options.throwOnLimitExceeded) {
                        throw listLimitExceeded(frame.options.listLimit)
                    }
                    made(OverflowMap()).apply {
                        this["0"] = currentTarget
                        this["1"] = currentSource
                        maxIndex = 1L
                    }
                } else {
                    ConflictList().apply {
                        add(currentTarget)
                        add(currentSource)
                    }
                }
            finishFrame(frame, conflict)
            return
        }

        @Suppress("UNCHECKED_CAST")
        var mutableTarget: MutableMap<Any?, Any?> =
            if (currentTarget is MutableMap<*, *> && isOwned(currentTarget)) {
                currentTarget as MutableMap<Any?, Any?>
            } else {
                made(
                    createMergeTarget(
                        left = currentTarget,
                        right = null,
                        isOverflow = false,
                        isConflict = false,
                    ),
                )
            }
        val oldMutableTarget = mutableTarget
        // A value that is not a string key (an opaque object) is kept
        // as a value, and an empty or `null` value adds no key.
        if (isOpaqueObject(currentSource)) {
            finishFrame(frame, made(limitedPair(currentTarget, currentSource, options)))
            return
        }
        if (currentSource == null || currentSource == "") {
            finishFrame(frame, currentTarget)
            return
        }
        val legacyKey = currentSource.toString()
        mutableTarget = putMapEntryGuarded(mutableTarget, legacyKey, true)
        recordWrittenKey(mutableTarget, legacyKey)
        recordWidened(oldMutableTarget, mutableTarget, copyState)
        onTargetWidened(oldMutableTarget, mutableTarget)
        finishFrame(frame, mutableTarget)
    }
}
