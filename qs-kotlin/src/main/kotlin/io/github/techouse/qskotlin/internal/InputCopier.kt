package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.IterableValuesMap
import io.github.techouse.qskotlin.models.Undefined
import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap

internal class CopyState(
    val memo: IdentityHashMap<Any, Any> = IdentityHashMap(),
    val copiedContainers: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap()),
    val widenedReplacements: IdentityHashMap<Any, Any> = IdentityHashMap(),
    val budget: MergeBudget? = null,
) {
    private var iterableMaps: IdentityHashMap<Map<*, *>, Iterable<*>>? = null

    // Shared by every copy of one decode, and empty between them.
    val copyQueue by lazy(LazyThreadSafetyMode.NONE) { ArrayDeque<CopyTask>() }

    // A detached list shared with a Set member may have to keep its identity while
    // receiving indexed writes. Visit it at compaction even if only the Set reaches it.
    val paddedLists: MutableSet<Any> by
        lazy(LazyThreadSafetyMode.NONE) { Collections.newSetFromMap(IdentityHashMap()) }

    var mergedSetOwner: Any? = null
        private set

    // Identity maps this decode made that hold a String key.
    val withStringKey: MutableSet<Any> by
        lazy(LazyThreadSafetyMode.NONE) { Collections.newSetFromMap(IdentityHashMap()) }

    private var mergeMade: MutableSet<Any>? = null

    /**
     * Records a map a merge built. Other places may hold it, so a later copy has to take its place
     * everywhere: the memo would otherwise hand back what the map held when copied.
     */
    fun rememberMade(map: Any) {
        val made =
            mergeMade
                ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also {
                    mergeMade = it
                }
        made.add(map)
    }

    fun isMade(map: Any): Boolean = mergeMade?.contains(map) == true

    fun rememberIterableMap(copy: Map<*, *>, iterable: Iterable<*>) {
        val maps =
            iterableMaps ?: IdentityHashMap<Map<*, *>, Iterable<*>>().also { iterableMaps = it }
        maps[copy] = iterable
    }

    fun transferIterableMap(from: Any, to: Map<*, *>) {
        val maps = iterableMaps ?: return
        val facet = maps.remove(from) ?: return
        maps[to] = facet
    }

    fun iterableMap(copy: Map<*, *>): Iterable<*>? =
        when (val original = iterableMaps?.get(copy)) {
            is IterableValuesMap<*, *> -> CopiedValues(copy)
            else -> original
        }

    fun mergeSet(elements: List<Any?>): Set<Any?> {
        if (elements.isEmpty()) return emptySet()
        val owner = mergedSetOwner ?: Any().also { mergedSetOwner = it }
        return MergedSet(owner, elements, budget)
    }
}

/** The values of a map decode copied: they were counted and recorded with that map. */
private class CopiedValues(private val map: Map<*, *>) : AbstractCollection<Any?>() {
    override val size: Int
        get() = map.size

    override fun iterator(): Iterator<Any?> = map.values.iterator()
}

private enum class CollectionShape {
    MAP,
    LIST,
    SET,
}

// These implementations use the JVM collection contracts for both equality and hashing.
// Leave caller-defined implementations and comparator/identity key policies to their owners.
private val standardListClasses =
    setOf<Class<*>>(
        ArrayList::class.java,
        java.util.LinkedList::class.java,
        ConflictList::class.java,
        emptyList<Any?>().javaClass,
        listOf(Unit).javaClass,
        listOf(Unit, Unit).javaClass,
    )

private val standardSetClasses =
    setOf<Class<*>>(
        HashSet::class.java,
        LinkedHashSet::class.java,
        emptySet<Any?>().javaClass,
        setOf(Unit).javaClass,
    )

private val emptyMapClass = emptyMap<Any?, Any?>().javaClass
private val singletonMapClass = mapOf(Unit to Unit).javaClass

private fun collectionShape(value: Any?): CollectionShape? =
    when (value) {
        is Map<*, *> ->
            if (
                isStandardValueEqualityMap(value) ||
                    value.javaClass === emptyMapClass ||
                    value.javaClass === singletonMapClass
            )
                CollectionShape.MAP
            else null
        is List<*> -> if (value.javaClass in standardListClasses) CollectionShape.LIST else null
        is Set<*> -> if (value.javaClass in standardSetClasses) CollectionShape.SET else null
        else -> null
    }

/**
 * Computes ordinary JVM collection hashes once per identity while building a Set index, and counts
 * what that reads.
 */
internal class SetContentHashes(private val budget: MergeBudget? = null) {
    private val memo = IdentityHashMap<Any, Int>()
    private val active = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

    private val hash =
        DeepRecursiveFunction<Any?, Int> { element ->
            val value =
                when (element) {
                    is SingletonValueKey -> element.value
                    is SetContentKey -> element.value
                    else -> element
                }
            if (value == null) return@DeepRecursiveFunction 0
            memo[value]?.let {
                return@DeepRecursiveFunction it
            }
            val shape =
                if (value is MergedSet) CollectionShape.SET
                else collectionShape(value) ?: return@DeepRecursiveFunction ownHash(value)
            // Indexing already excludes cycles. Guard the public hash operation as well in
            // case a caller mutates an acyclic member after insertion.
            if (!active.add(value)) return@DeepRecursiveFunction System.identityHashCode(value)
            if (value !is MergedSet) budget?.spend(value)
            var result = if (shape == CollectionShape.LIST) 1 else 0
            when (shape) {
                CollectionShape.MAP ->
                    for ([key, item] in value as Map<*, *>) {
                        result += callRecursive(key) xor callRecursive(item)
                    }
                CollectionShape.LIST ->
                    for (item in value as List<*>) result = 31 * result + callRecursive(item)
                CollectionShape.SET -> {
                    // The index keys encode which members contribute identity hashes.
                    val members = if (value is MergedSet) value.indexKeys() else value as Set<*>
                    for (member in members) result += callRecursive(member)
                }
            }
            active.remove(value)
            memo[value] = result
            result
        }

    fun of(value: Any?): Int = hash(value)

    /** The hash of a value itself; one that is a container reads its members for it. */
    private fun ownHash(value: Any): Int {
        if (value !is Map<*, *> && value !is Collection<*>) return value.hashCode()
        budget?.spendHashed(value)
        return value.hashCode().also { memo[value] = it }
    }
}

private fun contentEquals(left: Any?, right: Any?, budget: MergeBudget? = null): Boolean {
    if (left === right) return true
    val shape = collectionShape(left)
    fun ownEquals(a: Any?, b: Any?): Boolean {
        if (a is Map<*, *> || a is Collection<*>) budget?.spendHashed(a)
        return a == b
    }
    if (shape == null || shape != collectionShape(right)) return ownEquals(left, right)

    val compared = IdentityHashMap<Any?, IdentityHashMap<Any?, Boolean>>()
    val hashes = SetContentHashes(budget)
    val compare =
        DeepRecursiveFunction<Pair<Any?, Any?>, Boolean> { [a, b] ->
            if (a === b) return@DeepRecursiveFunction true
            val kind = collectionShape(a)
            if (kind == null || kind != collectionShape(b))
                return@DeepRecursiveFunction ownEquals(a, b)
            val previous = compared.getOrPut(a) { IdentityHashMap() }
            previous[b]?.let {
                return@DeepRecursiveFunction it
            }

            // Remember active comparisons in case the caller changes an indexed member.
            // Cyclic members normally use identity keys.
            previous[b] = true
            budget?.spend(a)
            val equal =
                when (kind) {
                    CollectionShape.MAP -> {
                        val first = a as Map<*, *>
                        val second = b as Map<*, *>
                        first.size == second.size &&
                            first.entries.all { [key, value] ->
                                val other = second[key]
                                (other != null || second.containsKey(key)) &&
                                    callRecursive(value to other)
                            }
                    }
                    CollectionShape.LIST -> {
                        val first = a as List<*>
                        val second = b as List<*>
                        val other = second.iterator()
                        first.size == second.size && first.all { callRecursive(it to other.next()) }
                    }
                    CollectionShape.SET -> {
                        val first = a as Set<*>
                        val second = b as Set<*>
                        when {
                            first.size != second.size -> false
                            first.none(::isContainerForCycleGuard) &&
                                second.none(::isContainerForCycleGuard) -> first.containsAll(second)
                            else -> {
                                val byHash = HashMap<Int, MutableList<Any?>>()
                                for (item in first) byHash
                                    .getOrPut(hashes.of(item)) { ArrayList() }
                                    .add(item)
                                second.all { item ->
                                    val bucket = byHash[hashes.of(item)] ?: return@all false
                                    val match = bucket.indexOfFirst { callRecursive(item to it) }
                                    if (match < 0) false
                                    else {
                                        bucket.removeAt(match)
                                        true
                                    }
                                }
                            }
                        }
                    }
                }
            previous[b] = equal
            equal
        }
    return compare(left to right)
}

/** [set] is the merged set indexing [value], whose budget counts the comparisons. */
private class SetContentKey(val value: Any, private val hash: Int, private val set: MergedSet?) {
    override fun hashCode(): Int = hash

    override fun equals(other: Any?): Boolean =
        other is SetContentKey && contentEquals(value, other.value, set?.budget)
}

private fun setContentKey(
    value: Any?,
    hashes: SetContentHashes = SetContentHashes(),
    set: MergedSet? = null,
): Any? =
    when (value) {
        is Map<*, *>,
        is List<*>,
        is Set<*> -> SetContentKey(value, hashes.of(value), set)
        else -> value
    }

// A one-member Set does not need to hash its element until a second member is added.
private class SingletonValueKey(val value: Any?) {
    override fun hashCode(): Int = 0

    override fun equals(other: Any?): Boolean =
        other is SingletonValueKey && contentEquals(value, other.value)
}

// Keep candidates whose equality may change until the graph stops changing. Consumers
// that convert a Set to another collection see its distinct members at that point.
internal class MergedSet(val owner: Any, elements: List<Any?>, budget: MergeBudget?) :
    AbstractMutableSet<Any?>() {
    val candidates = retainSetCandidates(elements)

    // Dropped once the members are final: a returned set counts nothing and never throws.
    var budget: MergeBudget? = budget
        private set

    private var members: LinkedHashMap<Any?, Any?>? = null
    private var singletonKeyMode = false

    override val size: Int
        get() = currentIndex().size

    override fun iterator(): MutableIterator<Any?> = currentIndex().values.iterator()

    fun mergeCandidates(): Collection<Any?> = members?.values ?: candidates

    private fun currentIndex(): LinkedHashMap<Any?, Any?> {
        members?.let {
            return it
        }
        val graph = SetMemberGraph()
        return indexCandidates(SetContentHashes(budget)) {
            val read = graph.visit(it)
            val cyclic = graph.reachesCycle(it)
            // Hashing a member counts what it holds. One that is not hashed was read here.
            if (cyclic || candidates.size == 1) budget?.spendEntries(read)
            cyclic
        }
    }

    private fun indexCandidates(
        hashes: SetContentHashes,
        reachesCycle: (Any?) -> Boolean,
    ): LinkedHashMap<Any?, Any?> {
        val index = LinkedHashMap<Any?, Any?>()
        for (value in candidates) {
            val key =
                when {
                    value != null && reachesCycle(value) -> IdentityKey(value)
                    candidates.size == 1 -> SingletonValueKey(value)
                    else -> setContentKey(value, hashes, this)
                }
            index.putIfAbsent(key, value)
        }
        return index
    }

    private fun lookupKey(value: Any?, index: Map<Any?, Any?>): Any? {
        if (value is Map<*, *> || value is List<*> || value is Set<*>) {
            val identity = IdentityKey(value)
            if (index.containsKey(identity)) return identity
            val graph = SetMemberGraph()
            graph.visit(value)
            if (graph.reachesCycle(value)) return identity
        }
        val singleton = if (members == null) candidates.size == 1 else singletonKeyMode
        return if (singleton) SingletonValueKey(value) else setContentKey(value)
    }

    override fun contains(element: Any?): Boolean {
        val index = currentIndex()
        return index.containsKey(lookupKey(element, index))
    }

    override fun add(element: Any?): Boolean {
        val index = checkNotNull(members)
        val key = lookupKey(element, index)
        if (index.containsKey(key)) return false

        if (singletonKeyMode && index.isNotEmpty()) {
            // Promote only when the caller adds a second distinct member.
            val entry = index.entries.single()
            val hashes = SetContentHashes()
            val memberKey =
                if (entry.key is SingletonValueKey) setContentKey(entry.value, hashes)
                else entry.key
            val promotedKey = if (key is SingletonValueKey) setContentKey(element, hashes) else key
            members = linkedMapOf(memberKey to entry.value, promotedKey to element)
            singletonKeyMode = false
        } else {
            index[key] = element
        }
        return true
    }

    override fun remove(element: Any?): Boolean {
        val index = checkNotNull(members)
        return index.keys.remove(lookupKey(element, index))
    }

    fun indexKeys(): Set<Any?> = currentIndex().keys

    override fun hashCode(): Int = SetContentHashes().of(this)

    fun finalizeMembers(hashes: SetContentHashes, reachesCycle: (Any?) -> Boolean) {
        singletonKeyMode = candidates.size == 1
        members = indexCandidates(hashes, reachesCycle)
        candidates.clear()
        budget = null
    }
}

private fun retainSetCandidates(elements: List<Any?>): MutableList<Any?> {
    val seen = HashSet<Any?>()
    return elements.filterTo(ArrayList(elements.size)) { element ->
        when (element) {
            null,
            is Undefined,
            is String,
            is Boolean,
            is Char,
            is Enum<*>,
            is Byte,
            is Short,
            is Int,
            is Long,
            is Float,
            is Double -> seen.add(element)
            else -> true
        }
    }
}

internal fun setMergeCandidates(value: Set<*>): Collection<*> =
    if (value is MergedSet) value.mergeCandidates() else value

internal fun iterableFacet(value: Any?, state: CopyState?): Iterable<*>? =
    when (val current = resolveReplacement(value, state)) {
        is Iterable<*> -> current
        is Map<*, *> -> state?.iterableMap(current)
        else -> null
    }

internal fun resolveReplacement(value: Any?, copyState: CopyState?): Any? {
    if (copyState == null || copyState.widenedReplacements.isEmpty() || value == null) {
        return value
    }
    var cur: Any = value
    var next = copyState.widenedReplacements[cur] ?: return cur
    while (true) {
        cur = next
        next = copyState.widenedReplacements[cur] ?: break
    }
    copyState.widenedReplacements[value] = cur
    return cur
}

internal fun recordWidened(oldMap: Any, newMap: MutableMap<Any?, Any?>, copyState: CopyState?) {
    if (copyState != null && oldMap !== newMap && oldMap in copyState.copiedContainers) {
        copyState.copiedContainers.add(newMap)
        copyState.widenedReplacements[oldMap] = newMap
        copyState.transferIterableMap(oldMap, newMap)
    }
}

internal sealed interface CopyTask {
    /** [read] is what the one reading of [source] gave. */
    class MapTask(
        val source: Map<*, *>,
        val read: Map<*, *>,
        val target: MutableMap<Any?, Any?>,
    ) : CopyTask

    class ListTask(val source: List<*>, val target: MutableList<Any?>) : CopyTask
}

internal fun copyTopLevelInputEntries(
    input: Map<*, *>,
    state: CopyState,
): List<Pair<String, Any?>> {
    val entries = ArrayList<Pair<String, Any?>>(input.size)
    val coercedKeys = HashSet<String>()
    val unwalked = state.budget?.takeIf { isUnwalked(input) }
    for ([k, v] in input) {
        unwalked?.note(k)
        unwalked?.note(v)
        val key = k.toString()
        entries.add(key to v)
        if (k !is String) coercedKeys.add(key)
        state.budget?.addInput(key.length)
    }
    state.budget?.note(input)
    unwalked?.consume(input, entries.size)

    if (coercedKeys.isEmpty()) {
        entries.replaceAll { [key, value] -> key to copyInputValue(value, state) }
        return entries
    }

    // Preserve mapKeys' last-value rule when coercion is involved. Equal-text
    // String identities still enter the structured merge separately.
    val coercedValues = HashMap<String, Any?>()
    for ([key, value] in entries) {
        if (key in coercedKeys) coercedValues[key] = value
    }
    return buildList(entries.size) {
        for ([key, value] in entries) {
            if (key !in coercedKeys) {
                add(key to copyInputValue(value, state))
            } else if (coercedValues.containsKey(key)) {
                add(key to copyInputValue(coercedValues.remove(key), state))
            }
        }
    }
}

/**
 * A map of the caller's may only be readable once, and choosing how to copy it reads it too: it is
 * read once here, and copied from what that gave.
 */
private fun readOnce(map: Map<*, *>): Map<*, *> {
    // A sorted or identity map keeps its own key rules, and can be read again.
    if (map is SortedMap<*, *> || map is IdentityHashMap<*, *> || !isUnwalked(map)) return map
    // Equal keys stay apart, as the choice between key rules needs them.
    // Not `map`, which asks `map.entries` for its size.
    val read =
        map.entries.mapTo(ArrayList()) {
            java.util.AbstractMap.SimpleImmutableEntry(it.key, it.value)
        }
    return object : AbstractMap<Any?, Any?>() {
        override val entries: Set<Map.Entry<Any?, Any?>> =
            object : AbstractSet<Map.Entry<Any?, Any?>>() {
                override val size: Int = read.size

                override fun iterator(): Iterator<Map.Entry<Any?, Any?>> = read.iterator()
            }
    }
}

/** [record] marks an item of a container that is [isUnwalked], for the [MergeBudget]. */
internal fun copyInputValue(
    rootValue: Any?,
    state: CopyState,
    record: Boolean = false,
): Any? {
    if (record) state.budget?.note(rootValue)
    if (rootValue !is Map<*, *> && rootValue !is List<*>) return rootValue
    if (rootValue in state.copiedContainers) return resolveReplacement(rootValue, state)
    state.memo[rootValue]?.let {
        return resolveReplacement(it, state)
    }

    val queue = state.copyQueue

    fun scheduleContainer(value: Any?): Any? {
        if (value !is Map<*, *> && value !is List<*>) return value
        if (value is SingleSlotList || value is SparseList || value in state.copiedContainers)
            return resolveReplacement(value, state)
        state.memo[value]?.let {
            return it
        }
        return when (value) {
            is Map<*, *> -> {
                val read = readOnce(value)
                val target =
                    createMergeTarget(
                        left = read,
                        right = null,
                        isOverflow = isOverflow(value),
                        isConflict = isConflict(value),
                        populateLeft = false,
                    )
                state.memo[value] = target
                state.copiedContainers.add(target)
                if (state.isMade(value)) state.widenedReplacements[value] = target
                if (value is Iterable<*>) state.rememberIterableMap(target, value)
                queue.addLast(CopyTask.MapTask(value, read, target))
                target
            }

            is List<*> -> {
                val target: MutableList<Any?> =
                    when {
                        value is ConflictList -> ConflictList()
                        // A list of the caller's own type need not tell its size.
                        isUnwalked(value) -> ArrayList()
                        else -> ArrayList(value.size)
                    }
                state.memo[value] = target
                state.copiedContainers.add(target)
                queue.addLast(CopyTask.ListTask(value, target))
                target
            }

            else -> value
        }
    }

    val rootCopy = scheduleContainer(rootValue)

    while (queue.isNotEmpty()) {
        when (val task = queue.removeFirst()) {
            is CopyTask.MapTask -> {
                val unwalked = state.budget?.takeIf { isUnwalked(task.source) }
                val dualMap =
                    unwalked != null &&
                        task.source is Iterable<*> &&
                        task.source !is IterableValuesMap<*, *>
                var entries = 0
                for ([k, v] in task.read) {
                    unwalked?.note(k)
                    unwalked?.note(v)
                    if (dualMap) {
                        unwalked.noteMapValue(task.source, k)
                        unwalked.noteMapValue(task.source, v)
                    }
                    entries++
                    task.target[k] = scheduleContainer(v)
                }
                unwalked?.consume(task.source, entries)
                val read = task.read.takeIf { it !== task.source }
                copyMapMetadata(task.source, task.target, read?.keys)
            }

            is CopyTask.ListTask -> {
                val unwalked = state.budget?.takeIf { isUnwalked(task.source) }
                for (item in task.source) {
                    unwalked?.note(item)
                    task.target.add(scheduleContainer(item))
                }
                unwalked?.consume(task.source, task.target.size)
            }
        }
    }

    return rootCopy
}

internal fun copyMapMetadata(
    source: Map<*, *>,
    target: MutableMap<Any?, Any?>,
    retainedKeys: Set<*>? = null,
) {
    if (isOverflow(source)) {
        val maxIdx = getOverflowMaxIndex(source)!!
        val srcGen = getOverflowGeneratedIndices(source)
        if (!srcGen.isNullOrEmpty()) {
            val maxDigits = maxIdx.toString().length
            val srcRefs = getOverflowGeneratedKeyRefs(source)
            val liveGen = LinkedHashSet<Long>()
            val liveRefs =
                if (target is IdentityHashMap<*, *>) {
                    Collections.newSetFromMap(IdentityHashMap<String, Boolean>())
                } else {
                    null
                }
            for (k in retainedKeys ?: source.keys) {
                if (k is String) {
                    val parsed = parseGeneratedIndex(k, maxDigits)
                    if (
                        parsed != null &&
                            parsed in srcGen &&
                            (source !is IdentityHashMap<*, *> || (srcRefs != null && k in srcRefs))
                    ) {
                        liveGen.add(parsed)
                        liveRefs?.add(k)
                    }
                }
            }
            setOverflowMeta(target, maxIdx, liveGen.ifEmpty { null }, liveRefs?.ifEmpty { null })
        } else {
            setOverflowMeta(target, maxIdx, null, null)
        }
    }
    if (isOverflow(source) && isNamedOverflow(source)) markNamedOverflow(target)
    if (isConflict(source) && !isOverflow(target)) {
        val conflictMax = getConflictMaxIndex(source)
        if (conflictMax != null) {
            setConflictMaxIndex(target, conflictMax)
        }
    }
}
