package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.DecodeOptions
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Maximum canonical numeric array/overflow/conflict index (`2^53 - 1`, the exact lossless integer
 * domain of JS `Number`).
 *
 * ### Canonical Numeric Index Domain (Decision D9)
 * - Canonical bracket, overflow, and conflict indices are strictly non-negative ASCII decimal
 *   strings without leading zeros in `0..MAX_SAFE_ARRAY_INDEX` (`9_007_199_254_740_991`).
 * - Keys `>= 2^53` stay ordinary string map keys across all sibling ports (`qs_rust`, `qs-kotlin`,
 *   `qs.dart`, `qs.py`) instead of reproducing JS IEEE-754 precision-loss overwrites (`2^53 + 1 ===
 *   2^53`).
 * - [parseCanonicalIndex] bounds length to `<= 16` ASCII digits before parsing `Long`, and
 *   [parseGeneratedIndex] bounds digit width to the active overflow `maxIndex` width.
 * - Overflow appends and scalar-first shifts use checked `Long` arithmetic (`Math.addExact`), skip
 *   any occupied explicit string key without overwriting user data, and lazily record generated
 *   indices `> MAX_SAFE_ARRAY_INDEX` (plus exact `String` key references for pure
 *   `IdentityHashMap`s) so subsequent shifts move generated slots monotonically while leaving
 *   explicit keys untouched.
 */
internal const val MAX_SAFE_ARRAY_INDEX = 9_007_199_254_740_991L

/**
 * Thread-safe, GC-safe identity-keyed weak table storing overflow/conflict metadata for unwrapped
 * nonstandard maps (`IdentityHashMap`, `HybridIdentityMap`, `TreeMap`) without ever invoking
 * `equals`/`hashCode` on map keys.
 */
internal class WeakIdentityTable<V : Any> {
    private interface Key {
        fun referent(): Any?
    }

    private class LookupKey(val target: Any) : Key {
        private val hash: Int = System.identityHashCode(target)

        override fun referent(): Any = target

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean = sameReferent(this, other)
    }

    private class WeakIdentityKey(referent: Any, queue: ReferenceQueue<Any>) :
        WeakReference<Any>(referent, queue), Key {
        private val hash: Int = System.identityHashCode(referent)

        override fun referent(): Any? = get()

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean = sameReferent(this, other)
    }

    private companion object {
        fun sameReferent(key: Key, other: Any?): Boolean {
            if (key === other) return true
            if (other !is Key) return false
            val referent = key.referent() ?: return false
            return referent === other.referent()
        }
    }

    private val queue = ReferenceQueue<Any>()
    private val map = ConcurrentHashMap<Any, V>()

    // Set before the first entry and never cleared. Most programs never make one, and then a
    // lookup needs neither a key nor an identity hash.
    @Volatile private var used = false

    private fun expungeStaleEntries() {
        while (true) {
            val ref = queue.poll() ?: break
            map.remove(ref)
        }
    }

    operator fun get(key: Any): V? {
        if (!used) return null
        expungeStaleEntries()
        return map[LookupKey(key)]
    }

    operator fun set(key: Any, value: V) {
        used = true
        expungeStaleEntries()
        val lookup = LookupKey(key)
        while (true) {
            if (map.replace(lookup, value) != null) return
            if (map.putIfAbsent(WeakIdentityKey(key, queue), value) == null) return
        }
    }

    fun remove(key: Any): V? {
        if (!used) return null
        expungeStaleEntries()
        return map.remove(LookupKey(key))
    }
}

internal class OverflowMeta(
    var maxIndex: Long,
    var generatedIndices: MutableSet<Long>? = null,
    var generatedKeyRefs: MutableSet<String>? = null,
    /** An overflow map that began as an object or holds a named key is not a list stand-in. */
    var named: Boolean = false,
)

internal class ConflictMeta(var maxIndex: Long)

private val overflowMetaTable = WeakIdentityTable<OverflowMeta>()
private val conflictMetaTable = WeakIdentityTable<ConflictMeta>()

internal class IdentityKey(val value: Any) {
    override fun hashCode(): Int = System.identityHashCode(value)

    override fun equals(other: Any?): Boolean = other is IdentityKey && other.value === value
}

/**
 * Hybrid insertion-ordered map: `String` and `null` keys compare by value equality, while
 * non-`String` non-null keys compare by reference identity (`===`). Inherits standard
 * [AbstractMap.equals] and [AbstractMap.hashCode] over unwrapped entries.
 */
internal class HybridIdentityMap : AbstractMutableMap<Any?, Any?>() {
    private val backing = LinkedHashMap<Any?, Any?>()

    private fun wrapKey(key: Any?): Any? =
        when (key) {
            null,
            is String -> key
            else -> IdentityKey(key)
        }

    private fun unwrapKey(key: Any?): Any? = if (key is IdentityKey) key.value else key

    override val size: Int
        get() = backing.size

    override fun containsKey(key: Any?): Boolean = backing.containsKey(wrapKey(key))

    override fun get(key: Any?): Any? = backing[wrapKey(key)]

    override fun put(key: Any?, value: Any?): Any? = backing.put(wrapKey(key), value)

    override fun remove(key: Any?): Any? = backing.remove(wrapKey(key))

    override fun clear() {
        backing.clear()
    }

    override val entries: MutableSet<MutableMap.MutableEntry<Any?, Any?>>
        get() =
            object : AbstractMutableSet<MutableMap.MutableEntry<Any?, Any?>>() {
                override val size: Int
                    get() = backing.size

                override fun contains(element: MutableMap.MutableEntry<Any?, Any?>): Boolean {
                    val key = wrapKey(element.key)
                    val value = element.value
                    return backing[key] == value && (value != null || backing.containsKey(key))
                }

                override fun remove(element: MutableMap.MutableEntry<Any?, Any?>): Boolean =
                    backing.remove(wrapKey(element.key), element.value)

                override fun add(element: MutableMap.MutableEntry<Any?, Any?>): Boolean =
                    throw UnsupportedOperationException()

                override fun iterator(): MutableIterator<MutableMap.MutableEntry<Any?, Any?>> {
                    val inner = backing.entries.iterator()
                    return object : MutableIterator<MutableMap.MutableEntry<Any?, Any?>> {
                        override fun hasNext(): Boolean = inner.hasNext()

                        override fun next(): MutableMap.MutableEntry<Any?, Any?> {
                            val e = inner.next()
                            return object : MutableMap.MutableEntry<Any?, Any?> {
                                override val key: Any?
                                    get() = unwrapKey(e.key)

                                override val value: Any?
                                    get() = e.value

                                override fun setValue(newValue: Any?): Any? = e.setValue(newValue)

                                override fun equals(other: Any?): Boolean {
                                    if (other !is Map.Entry<*, *>) return false
                                    return key == other.key && value == other.value
                                }

                                override fun hashCode(): Int = key.hashCode() xor value.hashCode()
                            }
                        }

                        override fun remove() {
                            inner.remove()
                        }
                    }
                }
            }
}

/**
 * Native `LinkedHashMap` tracking standard maps that exceeded [DecodeOptions.listLimit].
 * Nonstandard maps (`IdentityHashMap`, `HybridIdentityMap`, `TreeMap`) are returned unwrapped and
 * tracked in [overflowMetaTable] instead.
 */
internal class OverflowMap : LinkedHashMap<Any?, Any?>() {
    // -2 until the map stands for a list; -1 is an empty list past a negative limit.
    var maxIndex: Long = -2L
    var generatedIndices: MutableSet<Long>? = null

    /** True once this map holds a named key (or merged an object): not a list stand-in. */
    var named: Boolean = false

    fun addGeneratedIndex(index: Long) {
        val set = generatedIndices ?: LinkedHashSet<Long>().also { generatedIndices = it }
        set.add(index)
    }

    private fun pruneGeneratedKey(key: Any?) {
        val gens = generatedIndices ?: return
        if (gens.isEmpty()) return
        val parsed = parseGeneratedIndex(key, maxIndex.toString().length) ?: return
        gens.remove(parsed)
    }

    override fun remove(key: Any?): Any? {
        pruneGeneratedKey(key)
        return super.remove(key)
    }

    override fun remove(key: Any?, value: Any?): Boolean {
        val removed = super.remove(key, value)
        if (removed) pruneGeneratedKey(key)
        return removed
    }

    override fun clear() {
        generatedIndices?.clear()
        super.clear()
    }

    private fun <T> viewIterator(
        select: (MutableMap.MutableEntry<Any?, Any?>) -> T,
    ): MutableIterator<T> {
        val iterator = super.entries.iterator()
        return object : MutableIterator<T> {
            private var key: Any? = null

            override fun hasNext(): Boolean = iterator.hasNext()

            override fun next(): T {
                val entry = iterator.next()
                key = entry.key
                return select(entry)
            }

            override fun remove() {
                iterator.remove()
                pruneGeneratedKey(key)
            }
        }
    }

    override val keys: MutableSet<Any?>
        get() {
            val delegate = super.keys
            return object : AbstractMutableSet<Any?>() {
                override val size: Int
                    get() = delegate.size

                override fun contains(element: Any?): Boolean = delegate.contains(element)

                override fun iterator(): MutableIterator<Any?> = viewIterator { it.key }

                override fun add(element: Any?): Boolean = throw UnsupportedOperationException()

                override fun remove(element: Any?): Boolean {
                    val removed = delegate.remove(element)
                    if (removed) pruneGeneratedKey(element)
                    return removed
                }

                override fun clear() = this@OverflowMap.clear()
            }
        }

    override val entries: MutableSet<MutableMap.MutableEntry<Any?, Any?>>
        get() {
            val delegate = super.entries
            return object : AbstractMutableSet<MutableMap.MutableEntry<Any?, Any?>>() {
                override val size: Int
                    get() = delegate.size

                override fun contains(element: MutableMap.MutableEntry<Any?, Any?>): Boolean =
                    delegate.contains(element)

                override fun iterator(): MutableIterator<MutableMap.MutableEntry<Any?, Any?>> =
                    viewIterator {
                        it
                    }

                override fun add(element: MutableMap.MutableEntry<Any?, Any?>): Boolean =
                    throw UnsupportedOperationException()

                override fun remove(element: MutableMap.MutableEntry<Any?, Any?>): Boolean {
                    val key = element.key
                    val removed = delegate.remove(element)
                    if (removed) pruneGeneratedKey(key)
                    return removed
                }

                override fun clear() = this@OverflowMap.clear()
            }
        }

    override val values: MutableCollection<Any?>
        get() =
            object : AbstractMutableCollection<Any?>() {
                override val size: Int
                    get() = this@OverflowMap.size

                override fun contains(element: Any?): Boolean = containsValue(element)

                override fun iterator(): MutableIterator<Any?> = viewIterator { it.value }

                override fun add(element: Any?): Boolean = throw UnsupportedOperationException()

                override fun clear() = this@OverflowMap.clear()
            }
}

/** Native `LinkedHashMap` tracking standard maps produced by `strictMerge` conflicts. */
internal class ConflictMap : LinkedHashMap<Any?, Any?>() {
    var maxIndex: Long = -1L
}

/** Native `ArrayList` tracking 2+ element lists produced by object-first `strictMerge`. */
internal class ConflictList : ArrayList<Any?>()

/**
 * Parses a canonical non-negative ASCII decimal array index (`"0"` or `[1-9][0-9]*`) in
 * `0..MAX_SAFE_ARRAY_INDEX`. Returns `null` for non-`String` keys, leading zeros, non-ASCII digits,
 * or values exceeding [MAX_SAFE_ARRAY_INDEX].
 */
internal fun parseCanonicalIndex(key: Any?): Long? {
    if (key !is String || key.isEmpty()) return null
    if (key == "0") return 0L
    if (key.length > 16 || key[0] !in '1'..'9') return null
    for (i in 1 until key.length) {
        if (key[i] !in '0'..'9') return null
    }
    val value = key.toLong()
    return value.takeIf { it <= MAX_SAFE_ARRAY_INDEX }
}

/**
 * Bounded ASCII decimal parser for generated overflow indices (`> MAX_SAFE_ARRAY_INDEX`). Rejects
 * strings longer than [maxDigits] in O(1) before numeric conversion.
 */
internal fun parseGeneratedIndex(key: Any?, maxDigits: Int): Long? {
    if (key !is String || key.isEmpty() || key.length > maxDigits) return null
    if (key == "0") return 0L
    if (key[0] !in '1'..'9') return null
    for (i in 1 until key.length) {
        if (key[i] !in '0'..'9') return null
    }
    return key.toLongOrNull()
}

/**
 * Checks if the given object is an overflow map (either standard [OverflowMap] or an unwrapped
 * nonstandard map tracked in [overflowMetaTable]).
 *
 * @param value The object to check.
 * @return True if the object is an overflow map, false otherwise.
 */
internal fun isOverflow(value: Any?): Boolean =
    (value is OverflowMap && value.maxIndex >= -1L) ||
        (value is Map<*, *> && overflowMetaTable[value] != null)

internal fun getOverflowMaxIndex(map: Map<*, *>): Long? =
    if (map is OverflowMap) map.maxIndex.takeIf { it >= -1L } else overflowMetaTable[map]?.maxIndex

/** An overflow map that is an object past `listLimit`, not a stand-in for a list. */
internal fun isNamedOverflow(map: Map<*, *>): Boolean =
    if (map is OverflowMap) map.named else overflowMetaTable[map]?.named == true

internal fun markNamedOverflow(map: MutableMap<Any?, Any?>) {
    if (map is OverflowMap) {
        map.named = true
    } else {
        overflowMetaTable[map]?.named = true
    }
}

internal fun getOverflowGeneratedIndices(map: Map<*, *>): MutableSet<Long>? =
    if (map is OverflowMap) map.generatedIndices else overflowMetaTable[map]?.generatedIndices

internal fun getOverflowGeneratedKeyRefs(map: Map<*, *>): MutableSet<String>? =
    if (map is OverflowMap) null else overflowMetaTable[map]?.generatedKeyRefs

internal fun setOverflowMeta(
    map: MutableMap<Any?, Any?>,
    maxIndex: Long,
    generatedIndices: MutableSet<Long>? = null,
    generatedKeyRefs: MutableSet<String>? = null,
) {
    if (map is OverflowMap) {
        map.maxIndex = maxIndex
        map.generatedIndices = generatedIndices
    } else {
        overflowMetaTable[map] = OverflowMeta(maxIndex, generatedIndices, generatedKeyRefs)
    }
}

internal fun updateOverflowMaxIndex(map: MutableMap<Any?, Any?>, maxIndex: Long) {
    if (map is OverflowMap) {
        map.maxIndex = maxIndex
    } else {
        val meta = overflowMetaTable[map]
        if (meta != null) {
            meta.maxIndex = maxIndex
        } else {
            overflowMetaTable[map] = OverflowMeta(maxIndex)
        }
    }
}

internal fun inheritOverflowIndex(target: MutableMap<Any?, Any?>, sourceMax: Long) {
    val currentMax = getOverflowMaxIndex(target)
    if (currentMax != null) {
        if (sourceMax > currentMax) updateOverflowMaxIndex(target, sourceMax)
        return
    }

    var maxIndex = sourceMax
    for (key in target.keys) {
        val index = parseCanonicalIndex(key)
        if (index != null && index > maxIndex) maxIndex = index
    }
    setOverflowMeta(target, maxIndex)
}

internal fun recordGeneratedOverflowKey(
    map: MutableMap<Any?, Any?>,
    index: Long,
    keyStr: String,
) {
    if (map is OverflowMap) {
        map.addGeneratedIndex(index)
    } else {
        val meta =
            overflowMetaTable[map] ?: OverflowMeta(index).also { overflowMetaTable[map] = it }
        val indices =
            meta.generatedIndices ?: LinkedHashSet<Long>().also { meta.generatedIndices = it }
        indices.add(index)
        if (map is IdentityHashMap<*, *>) {
            val refs =
                meta.generatedKeyRefs
                    ?: Collections.newSetFromMap(IdentityHashMap<String, Boolean>()).also {
                        meta.generatedKeyRefs = it
                    }
            refs.add(keyStr)
        }
    }
}

internal fun isKeyInGeneratedIndices(map: Map<*, *>, key: String): Boolean {
    val gens = getOverflowGeneratedIndices(map) ?: return false
    if (gens.isEmpty()) return false
    val maxIdx = getOverflowMaxIndex(map) ?: return false
    val parsed = parseGeneratedIndex(key, maxIdx.toString().length) ?: return false
    return parsed in gens
}

internal fun isLiveGeneratedKey(map: Map<*, *>, key: Any?): Boolean {
    if (key !is String) return false
    val gens = getOverflowGeneratedIndices(map) ?: return false
    if (gens.isEmpty()) return false
    val maxIdx = getOverflowMaxIndex(map) ?: return false
    val parsed = parseGeneratedIndex(key, maxIdx.toString().length) ?: return false
    if (parsed !in gens) return false
    if (map is IdentityHashMap<*, *>) {
        val refs = getOverflowGeneratedKeyRefs(map)
        return refs != null && key in refs
    }
    return true
}

internal fun overflowIndex(source: Map<*, *>, key: Any?): Long? =
    parseCanonicalIndex(key)
        ?: if (isLiveGeneratedKey(source, key)) (key as String).toLong() else null

internal fun isConflict(value: Any?): Boolean =
    value is ConflictList ||
        (value is SparseList && value.isConflict) ||
        value is ConflictMap ||
        (value is Map<*, *> && conflictMetaTable[value] != null)

internal fun getConflictMaxIndex(map: Map<*, *>): Long? =
    if (map is ConflictMap) map.maxIndex else conflictMetaTable[map]?.maxIndex

internal fun setConflictMaxIndex(map: MutableMap<Any?, Any?>, maxIndex: Long) {
    if (map is ConflictMap) {
        map.maxIndex = maxIndex
    } else {
        val meta = conflictMetaTable[map]
        if (meta != null) {
            meta.maxIndex = maxIndex
        } else {
            conflictMetaTable[map] = ConflictMeta(maxIndex)
        }
    }
}

internal fun listLimitExceeded(limit: Int): IndexOutOfBoundsException =
    IndexOutOfBoundsException(
        "List limit exceeded. Only $limit element${if (limit == 1) "" else "s"} allowed in a list.",
    )

internal fun invalidateCompactedGeneratedKey(map: MutableMap<Any?, Any?>, key: Any?) {
    if (key !is String) return
    val genIndices = getOverflowGeneratedIndices(map) ?: return
    if (genIndices.isEmpty()) return
    val maxIdx = getOverflowMaxIndex(map) ?: return
    val maxDigits = maxIdx.toString().length
    val parsed = parseGeneratedIndex(key, maxDigits) ?: return
    if (parsed !in genIndices) return

    if (map is IdentityHashMap<*, *>) {
        val refs = getOverflowGeneratedKeyRefs(map) ?: return
        if (refs.remove(key)) {
            val stillHasIndex = refs.any { parseGeneratedIndex(it, maxDigits) == parsed }
            if (!stillHasIndex) {
                genIndices.remove(parsed)
            }
        }
    } else {
        genIndices.remove(parsed)
    }
}

internal fun buildExactStringKeys(map: Map<*, *>): HashSet<String> {
    val keys = HashSet<String>(map.size)
    for (k in map.keys) {
        if (k is String) keys.add(k)
    }
    return keys
}

/**
 * Finds the next unoccupied exact `String` numeric slot starting from `maxIndex + 1`, formatting
 * each candidate once and returning the winning `(index, keyStr)` pair.
 */
internal fun nextFreeIndex(
    target: Map<*, *>,
    startMaxIndex: Long,
    exactStringKeys: Set<String>?,
): Pair<Long, String> {
    var next = Math.addExact(startMaxIndex, 1L)
    var nextStr = next.toString()
    if (exactStringKeys != null) {
        while (nextStr in exactStringKeys) {
            next = Math.addExact(next, 1L)
            nextStr = next.toString()
        }
    } else if (target is IdentityHashMap<*, *> || target is SortedMap<*, *>) {
        val exact = buildExactStringKeys(target)
        while (nextStr in exact) {
            next = Math.addExact(next, 1L)
            nextStr = next.toString()
        }
    } else {
        while (target.containsKey(nextStr)) {
            next = Math.addExact(next, 1L)
            nextStr = next.toString()
        }
    }
    return Pair(next, nextStr)
}

/**
 * Inserts a freshly synthesized append key [keyStr] into [target]. On a [SortedMap], guards both
 * `containsKey` (comparator collision with a distinct key) and `put` (`CCE`/`NPE`, e.g. on empty or
 * incompatible `TreeMap`), widening out of `SortedMap` by inspecting all planned keys.
 */
internal fun putAppendEntry(
    target: MutableMap<Any?, Any?>,
    keyStr: String,
    value: Any?,
    isOverflow: Boolean,
): MutableMap<Any?, Any?> {
    if (target !is SortedMap<*, *>) {
        target[keyStr] = value
        return target
    }

    var collisionOrError = false
    try {
        if (target.containsKey(keyStr)) {
            collisionOrError = true
        } else {
            target[keyStr] = value
        }
    } catch (_: ClassCastException) {
        collisionOrError = true
    } catch (_: NullPointerException) {
        collisionOrError = true
    }

    if (!collisionOrError) return target

    val allPlannedKeys = ArrayList<Any?>(target.size + 1)
    allPlannedKeys.addAll(target.keys)
    allPlannedKeys.add(keyStr)

    val widened: MutableMap<Any?, Any?> =
        when {
            hasEqualDistinctStringKeys(allPlannedKeys) -> IdentityHashMap()
            hasEqualDistinctKeys(allPlannedKeys) -> HybridIdentityMap()
            isOverflow -> OverflowMap()
            else -> ConflictMap()
        }
    for ([k, v] in target) {
        widened[k] = v
    }
    widened[keyStr] = value
    copyMapMetadata(target, widened)
    return widened
}

internal fun putMapEntryGuarded(
    target: MutableMap<Any?, Any?>,
    key: Any?,
    value: Any?,
): MutableMap<Any?, Any?> {
    if (target !is SortedMap<*, *>) {
        target[key] = value
        return target
    }
    try {
        target[key] = value
        return target
    } catch (_: ClassCastException) {
        // widen below
    } catch (_: NullPointerException) {
        // widen below
    }

    val widened: MutableMap<Any?, Any?> =
        when {
            hasEqualDistinctStringKeys(target.keys) -> IdentityHashMap()
            hasEqualDistinctKeys(target.keys) -> HybridIdentityMap()
            else -> LinkedHashMap(target.size + 1)
        }
    for ([k, v] in target) {
        widened[k] = v
    }
    widened[key] = value
    return widened
}

internal fun listToOverflowMap(values: List<Any?>): OverflowMap {
    val overflow = OverflowMap()
    values.forEachDefined { index, value -> overflow[index.toString()] = value }
    overflow.maxIndex = values.lastIndex.toLong()
    return overflow
}
