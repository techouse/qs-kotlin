package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.IterableValuesMap
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

/** An iterable whose items decode has not seen until it reads them. */
internal fun isLazyIterable(value: Any?): Boolean =
    value is Iterable<*> && value !is Collection<*> && value !is Map<*, *>

/**
 * Whether [MergeBudget.measure] leaves [value] alone. That is every container but the plain ones:
 * reading it, or asking its size, may run the caller's code and may only be possible once, so
 * decode counts it and records its members where it reads it itself.
 */
internal fun isUnwalked(value: Any?): Boolean {
    if (value !is Map<*, *> && value !is Iterable<*>) return false
    val cls = value.javaClass
    // What decode builds and callers pass most: settled without reading the class name.
    if (
        cls === ArrayList::class.java ||
            cls === LinkedHashMap::class.java ||
            cls === LinkedHashSet::class.java
    ) {
        return false
    }
    if (isLazyIterable(value)) return true
    if (cls in PLAIN_TYPES) return false
    val type = cls.name
    return !type.startsWith(OWN_PACKAGE) && PLAIN_NAMES.none { type.startsWith(it) }
}

// The classes that are walked: the plain containers of the JDK and of the Kotlin library, which
// hold their entries themselves. Everything else may read a container of the caller's or run
// their comparator: a type of theirs, and every view. TreeSet is left out because a range view
// of one has the same class.
private val PLAIN_TYPES: Set<Class<*>> =
    setOf(
        ArrayList::class.java,
        java.util.LinkedList::class.java,
        java.util.ArrayDeque::class.java,
        ArrayDeque::class.java,
        HashSet::class.java,
        LinkedHashSet::class.java,
        HashMap::class.java,
        LinkedHashMap::class.java,
        TreeMap::class.java,
        IdentityHashMap::class.java,
        ConcurrentHashMap::class.java,
        java.util.Arrays.asList(Unit).javaClass,
        Collections.emptyList<Any?>().javaClass,
        Collections.emptySet<Any?>().javaClass,
        Collections.emptyMap<Any?, Any?>().javaClass,
        Collections.singletonList(Unit).javaClass,
        Collections.singleton(Unit).javaClass,
        Collections.singletonMap(Unit, Unit).javaClass,
        emptyList<Any?>().javaClass,
        emptySet<Any?>().javaClass,
        emptyMap<Any?, Any?>().javaClass,
    )

// Plain containers too, by name: `List.of` and `buildList` have no class that can be named
// here.
private val PLAIN_NAMES = listOf("java.util.ImmutableCollections$", "kotlin.collections.builders.")

private val OWN_PACKAGE: String = Utils::class.java.name.substringBeforeLast('.') + "."

/** One decode may visit this many entries, or ten times its input if that is more. */
private const val MIN_VISIT_LIMIT: Long = 100_000
private const val VISIT_LIMIT_FACTOR: Long = 10

/**
 * Counts the entries one decode reads, copies or scans, and throws past the limit if its input
 * holds a container in several places. The containers are walked, for their sizes and for repeats
 * among their members, only once the count passes the limit.
 */
internal class MergeBudget {
    // The containers of the input that [measure] has yet to take: map input, what the decoder
    // returned, and the items of lazy iterables. It adds what it finds inside them.
    private var unmeasured: ArrayList<Any>? = null

    // Those it has taken, by identity.
    private var seen: MutableSet<Any>? = null

    // Iterables and collections that [measure] does not walk, once decode has read them.
    private var consumed: MutableSet<Any>? = null

    // Containers already noted that an unwalked source yields once more: the values of a map
    // that is also iterable (not IterableValuesMap), and what a search that stopped early read.
    private var mapValues: IdentityHashMap<Any, IdentityHashMap<Any, Int>>? = null

    // Those that a search began to read, and stopped early.
    private var searched: MutableSet<Any>? = null

    // The entries counted as input for each of those, maps included.
    private var readEntries: IdentityHashMap<Any, Int>? = null

    // Lists decode built itself for one key, counted as they were built: the copy a `[]`
    // segment makes of one is not counted again.
    private var built: MutableSet<Any>? = null

    var shared: Boolean = false

    /** The entries of map input that `comma` splits: their items are input too. */
    var commaInput: List<Pair<String, Any?>>? = null

    /**
     * The input the query holds further on: the lengths of its keys and its values. It is asked for
     * whenever about to throw, so that the limit does not depend on where they stand in the query.
     */
    var unreadInput: (() -> Long)? = null
    private var inputSize: Long = 0

    // The keys and values taken so far, and the least the whole query holds of them. They stay
    // apart, so that what was asked for early is not added again when it is read.
    private var textInput: Long = 0
    private var leastTextInput: Long = 0
    private var limit: Long = MIN_VISIT_LIMIT
    var visited: Long = 0
        private set

    /** Adds entries of the input as the caller or the decoder gave it, never of a copy. */
    fun addInput(entries: Int) {
        textInput += entries
    }

    fun rememberBuilt(list: Any) {
        val built =
            built ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also { built = it }
        built.add(list)
    }

    fun isBuilt(value: Any?): Boolean = value != null && built?.contains(value) == true

    /**
     * Records a container of the input, as the caller or the decoder gave it. Whether it was met
     * before is left to [measure], so that a decode that stays under the limit does not pay.
     */
    fun note(value: Any?) {
        // Most values are strings, which the class alone settles.
        if (value is String || (value !is Map<*, *> && value !is Iterable<*>)) return
        val pending = unmeasured ?: ArrayList<Any>().also { unmeasured = it }
        // A decoder that returns one container every time is not listed for every value.
        if (pending.lastOrNull() === value) shared = true else pending.add(value)
    }

    /** Adds the sizes of the recorded containers and of those inside them, noting repeats. */
    fun measure() {
        commaInput?.let { entries ->
            commaInput = null
            for ([_, value] in entries) {
                if (value is String) inputSize += value.count { it == ',' }
            }
        }
        val pending = unmeasured ?: return
        val seen =
            seen ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also { seen = it }
        while (pending.isNotEmpty()) {
            val container = pending.removeAt(pending.lastIndex)
            if (!seen.add(container)) {
                shared = true
                continue
            }
            // Decode may have dropped the value without reading it, so one that cannot be
            // read must not fail the decode here.
            try {
                measure(container)
            } catch (_: RuntimeException) {}
        }
    }

    private fun measure(container: Any) {
        // One of these is counted, and its members recorded, where decode reads it.
        if (isUnwalked(container)) return
        inputSize += entries(container)
        when (container) {
            is Map<*, *> -> {
                // Hashing a member of a set reads its keys as well.
                container.keys.forEach(::note)
                container.values.forEach(::note)
            }
            is List<*> -> container.forEachDefined { _, member -> note(member) }
            is Collection<*> -> container.forEach(::note)
        }
    }

    /** The entries [value] holds; a value that is no container is one. */
    private fun entries(value: Any?): Int =
        when (value) {
            is SparseList -> value.occupied
            is SingleSlotList -> 1
            is Map<*, *> -> value.size
            // The size of a merged set compares its members; merging only reads the candidates.
            is MergedSet -> value.mergeCandidates().size
            is Collection<*> -> value.size
            else -> 1
        }

    /**
     * Counts [count] entries that decode read from [source] as input, if [measure] does not: a
     * container of the caller's is not asked for its size, and a lazy iterable has none. Reading it
     * again adds nothing, but reading more of it does.
     */
    fun consume(source: Any?, count: Int) {
        if (source == null || !isUnwalked(source)) return
        val readEntries = readEntries ?: IdentityHashMap<Any, Int>().also { readEntries = it }
        val before = readEntries[source] ?: 0
        if (count > before) {
            readEntries[source] = count
            inputSize += count - before
        }
    }

    /**
     * Records that [value] was noted with the map entries of [source] (a map that is also iterable
     * without being an [IterableValuesMap]), so yielding the same container once from its iterator
     * does not look repeated.
     */
    fun noteMapValue(source: Any, value: Any?) {
        if (value !is Map<*, *> && value !is Iterable<*>) return
        val byMap =
            mapValues ?: IdentityHashMap<Any, IdentityHashMap<Any, Int>>().also { mapValues = it }
        val counts = byMap.getOrPut(source) { IdentityHashMap() }
        counts[value] = (counts[value] ?: 0) + 1
    }

    private fun noteIterated(source: Any, member: Any?) {
        if (member !is Map<*, *> && member !is Iterable<*>) return
        val counts = mapValues?.get(source)
        if (counts != null) {
            val left = counts[member] ?: 0
            if (left > 0) {
                counts[member] = left - 1
                return
            }
        }
        note(member)
    }

    /** Records [member], read from [source], if [measure] would not read it itself. */
    fun noteFrom(source: Any?, member: Any?) {
        if (source != null && isUnwalked(source) && consumed?.contains(source) != true) {
            noteIterated(source, member)
        }
    }

    /** Marks [source] as read so a second iteration does not record its members again. */
    fun markRead(source: Any?) {
        if (source != null && isUnwalked(source)) firstRead(source)
    }

    /** Records the [items] decode read from [source], a collection that [isUnwalked]. */
    fun noteMembers(source: Any, items: Collection<*>) {
        consume(source, items.size)
        // Folding both spellings of a key reads it again.
        if (firstRead(source)) items.forEach { noteIterated(source, it) }
    }

    /**
     * Records the first [items] of [source], where a search stopped, if [measure] would not read
     * them itself. The rest is recorded once all of it is read, which yields these again.
     */
    fun noteFirst(source: Any, items: Collection<*>) {
        if (!isUnwalked(source)) return
        consume(source, items.size)
        if (consumed?.contains(source) == true) return
        val searched =
            searched
                ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also { searched = it }
        if (!searched.add(source)) return
        items.forEach { noteIterated(source, it) }
        items.forEach { noteMapValue(source, it) }
    }

    private fun firstRead(source: Any): Boolean {
        val consumed =
            consumed
                ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also { consumed = it }
        return consumed.add(source)
    }

    /** Counts reading, copying or scanning every entry of [value]; a value is one entry. */
    fun spend(value: Any?) {
        visited += entries(value)
        if (visited > limit) check()
    }

    /**
     * Counts hashing or comparing [value], all the way down. Its own code does the reading then, so
     * only the sizes tell how much that is.
     */
    fun spendHashed(value: Any?) {
        consume(value, askedEntries(value))
        visited += deepEntries(value ?: return)
        if (visited > limit) check()
    }

    /** The size of [value]; one that throws counts nothing. */
    private fun askedEntries(value: Any?): Int =
        try {
            entries(value)
        } catch (_: RuntimeException) {
            0
        }

    // The entries of [root] and of the plain containers inside it, each as often as a hash
    // reads it. A container the caller defines hashes in its own way, and an identity map does
    // not hash what is inside: they count their own entries only. Any other collection, such as
    // a queue, is hashed by identity and not read.
    private fun deepEntries(root: Any): Long {
        class Frame(val node: Any, val children: Iterator<Any?>, var total: Long) {
            // Far above any limit, and no overflow however often it is added.
            fun add(entries: Long) {
                total = minOf(total + entries, Int.MAX_VALUE.toLong())
            }
        }

        val sizes = IdentityHashMap<Any, Long>()
        fun enter(node: Any): Frame {
            // A cycle adds nothing: the container is being sized already.
            sizes[node] = 0
            val isRead = node is Map<*, *> || node is List<*> || node is Set<*>
            val children =
                when {
                    !isRead || isUnwalked(node) || node is IdentityHashMap<*, *> -> emptyList()
                    // A key is hashed too. Most are strings.
                    node is Map<*, *> ->
                        node.keys.filter { it is Map<*, *> || it is Iterable<*> } + node.values
                    else -> node as Iterable<Any?>
                }
            val size = if (isRead) askedEntries(node) else 0
            return Frame(node, children.iterator(), size.toLong())
        }

        val stack = ArrayDeque<Frame>()
        stack.addLast(enter(root))
        while (true) {
            val frame = stack.last()
            if (frame.children.hasNext()) {
                val child = frame.children.next()
                if (child !is Map<*, *> && child !is Iterable<*>) continue
                val known = sizes[child]
                if (known == null) stack.addLast(enter(child)) else frame.add(known)
            } else {
                stack.removeLast()
                sizes[frame.node] = frame.total
                val parent = stack.lastOrNull() ?: return frame.total
                parent.add(frame.total)
            }
        }
    }

    /** Counts reading [count] entries that no container may hold: dropped ones too. */
    fun spendEntries(count: Int) {
        visited += count
        if (visited > limit) check()
    }

    private fun check() {
        measure()
        limit = limitForInput()
        if (!shared || visited <= limit) return
        unreadInput?.let {
            leastTextInput = textInput + it()
            limit = limitForInput()
            if (visited <= limit) return
        }
        throw IndexOutOfBoundsException(
            "Merge limit exceeded. Only $limit entries may be visited when a container is used in several places.",
        )
    }

    /** The whole query is read: what was asked for early is known exactly now. */
    fun endQuery() {
        unreadInput = null
        if (leastTextInput == 0L) return
        leastTextInput = 0
        limit = MIN_VISIT_LIMIT
    }

    /** Checks the limit once the query has been read and folded. */
    fun checkAfterQuery() {
        if (visited > limit) check()
    }

    private fun limitForInput(): Long =
        maxOf(MIN_VISIT_LIMIT, VISIT_LIMIT_FACTOR * (inputSize + maxOf(textInput, leastTextInput)))

    /** Takes back what was counted for a result that decode then builds again. */
    fun refund(entries: Long) {
        visited -= entries
    }

    /** Counts what combining [value] with another reads: a map that is no list is one value. */
    fun spendSpread(value: Any?) =
        spend(if (value is Map<*, *> && !isOverflow(value)) null else value)
}
