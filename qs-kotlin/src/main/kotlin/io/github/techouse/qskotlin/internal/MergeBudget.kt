package io.github.techouse.qskotlin.internal

import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap

/** One decode may visit this many entries, or ten times its input if that is more. */
private const val MIN_VISIT_LIMIT: Long = 100_000
private const val VISIT_LIMIT_FACTOR: Long = 10

private val OWN_PACKAGE: String = MergeBudget::class.java.name.substringBeforeLast('.') + "."

// The classes that [MergeBudget] walks: the plain containers of the JDK and of the Kotlin library,
// which hold their entries themselves. Everything else may read a container of the caller's or run
// their comparator: a type of theirs, and every view. TreeSet is left out because a range view of
// one has the same class.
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
        java.util.TreeMap::class.java,
        IdentityHashMap::class.java,
        java.util.concurrent.ConcurrentHashMap::class.java,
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

// Plain containers too, by name: `List.of` and `buildList` have no class that can be named here.
private val PLAIN_NAMES = listOf("java.util.ImmutableCollections\$", "kotlin.collections.builders.")

// What a `[]` key wraps its value in.
private val SINGLE_ITEM_LIST: Class<*> = Collections.singletonList(Unit).javaClass

private fun newIdentitySet(): MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

internal fun isContainer(value: Any?): Boolean = value is Map<*, *> || value is Iterable<*>

/** The size of a map or collection, and nothing for another value. */
internal fun sizeOf(value: Any): Int =
    when (value) {
        is Map<*, *> -> value.size
        is Collection<*> -> value.size
        else -> 0
    }

/**
 * [sizeOf] for what hashing or comparing [value] is about to read, where nothing else tells how
 * much that is. A size that throws counts nothing: the reading does not ask it, so it must not fail
 * here.
 */
internal fun askedSize(value: Any): Int =
    try {
        sizeOf(value)
    } catch (_: RuntimeException) {
        0
    }

/**
 * Whether [MergeBudget] leaves [value] alone until decode reads it itself. That is every container
 * but the plain ones: reading it, or asking its size, may run the caller's code and may only be
 * possible once.
 */
internal fun isUnwalked(value: Any?): Boolean {
    if (value !is Map<*, *> && value !is Iterable<*>) return false
    val cls = value.javaClass
    if (
        cls === ArrayList::class.java ||
            cls === LinkedHashMap::class.java ||
            cls === LinkedHashSet::class.java ||
            cls === SINGLE_ITEM_LIST
    ) {
        return false
    }
    if (value !is Collection<*> && value !is Map<*, *>) return true
    if (cls in PLAIN_TYPES) return false
    val type = cls.name
    return !type.startsWith(OWN_PACKAGE) && PLAIN_NAMES.none { type.startsWith(it) }
}

/**
 * Counts the entries of the input that one decode reads, copies or scans while merging, and throws
 * past the limit if the input holds a container in several places. There is one per decode, for Map
 * input or a custom decoder.
 *
 * A container of the input, as the caller or the decoder gave it, holds only entries of the input.
 * A container decode builds is recorded with how many it holds, which a copy of it takes over, so
 * that strings of the query itself are never counted. Map input has no such strings: see [source].
 */
internal class MergeBudget(private val mapInput: Boolean = false) {
    /** Whether a container could be in several places; nothing needs counting before that. */
    var mayShare: Boolean = false

    /** The entries of Map input that `comma` splits: their items are input too. */
    var commaInput: List<Pair<String, Any?>>? = null

    /**
     * The input the query holds further on: the lengths of its keys and its values. It is asked for
     * whenever about to throw, so that the limit does not depend on where they stand in the query.
     */
    var unreadInput: (() -> Long)? = null

    // Containers of the input that [measure] has yet to take. It adds what it finds inside them.
    private var unmeasured: ArrayList<Any>? = null
    // Those it has taken, by identity.
    private var measured: MutableSet<Any>? = null
    // The containers the decoder returned, until one of them may be in several places.
    private var returned: MutableSet<Any>? = null
    // Unwalked containers whose members decode recorded where it read them.
    private var read: MutableSet<Any>? = null
    // Containers already noted that an unwalked source yields once more: the values of a map
    // that is also iterable (not IterableValuesMap), and what a search that stopped early read.
    private var mapValues: IdentityHashMap<Any, IdentityHashMap<Any, Int>>? = null
    // Unwalked containers that a search began to read, and stopped early.
    private var searched: MutableSet<Any>? = null
    // The entries counted as input for each unwalked map or collection that decode read.
    private var readEntries: IdentityHashMap<Any, Int>? = null
    // The containers of the input by the copy decode made of each.
    private var originals: IdentityHashMap<Any, Any>? = null
    // How many entries of the input each container built by decode holds.
    private var built: Utils.WeakIdentityTable<Int>? = null
    // What the keys of Map input wrap their values in, until a merge has read it.
    private var wrappers: MutableSet<Any>? = null
    // Lists that combining a repeated key built, which the next value can join in place.
    private var combined: MutableSet<Any>? = null
    // What hashing a member of a set reads, by member.
    private var deepSizes: IdentityHashMap<Any, Long>? = null

    private var shared = false
    private var inputSize: Long = 0
    // The keys and values taken so far, and the least the whole query holds of them. They stay
    // apart, so that what was asked for early is not added again when it is read.
    private var textInput: Long = 0
    private var leastTextInput: Long = 0
    private var limit: Long = MIN_VISIT_LIMIT
    private var visited: Long = 0

    /** Adds entries of the input as the caller or the decoder gave it, never of a copy. */
    fun addInput(entries: Int) {
        textInput += entries
    }

    /** The whole query is read: what was asked for early is known exactly now. */
    fun endQuery() {
        unreadInput = null
        if (leastTextInput == 0L) return
        leastTextInput = 0
        limit = MIN_VISIT_LIMIT
        if (visited > limit) check()
    }

    /** Counts one value of the query as input, whatever it was decoded to. */
    fun addValue(value: Any?) {
        addInput(1)
        noteReturned(value)
    }

    /** Records a value as the decoder returned it. */
    fun noteReturned(value: Any?) {
        // Most are strings: no need to look for the interfaces of a container.
        if (value is String || !isContainer(value)) return
        if (!mayShare) {
            val returned = returned ?: newIdentitySet().also { returned = it }
            mayShare = !returned.add(value!!) || isUnwalked(value) || holdsContainer(value)
        }
        note(value)
    }

    private fun holdsContainer(value: Any): Boolean =
        when (value) {
            is Map<*, *> -> value.keys.any(::isContainer) || value.values.any(::isContainer)
            else -> (value as Iterable<*>).any(::isContainer)
        }

    /**
     * Records a container of the input. Whether it was met before is left to [measure], so that a
     * decode that stays under the limit does not pay.
     */
    fun note(value: Any?) {
        if (!isContainer(value)) return
        val pending = unmeasured ?: ArrayList<Any>().also { unmeasured = it }
        // A decoder that returns one container every time is not listed for every value.
        if (pending.lastOrNull() === value) shared = true else pending.add(value!!)
    }

    /**
     * Records that [copy] was made of [original]. Only the original is ever recorded as a container
     * of the input: what a copy shares with it must not look as if it were met twice.
     */
    fun detached(copy: Any, original: Any) {
        val originals = originals ?: IdentityHashMap<Any, Any>().also { originals = it }
        originals[copy] = original
    }

    /** Records [member], read from [source], if [measure] would not read it itself. */
    fun noteFrom(source: Any?, member: Any?) {
        if (source != null && isUnwalked(source) && read?.contains(source) != true) {
            noteIterated(source, member)
        }
    }

    /** Marks [source] as read so iterating it again does not record its members a second time. */
    fun markRead(source: Any?) {
        if (source == null || !isUnwalked(source)) return
        val read = read ?: newIdentitySet().also { read = it }
        read.add(source)
    }

    /**
     * Counts [entries] that decode read from [container] as input, if [measure] would not count it:
     * a map or collection of the caller's is not asked for its size, and a lazy iterable has none.
     * Reading it again adds nothing, but reading more of it does.
     */
    fun countInput(container: Any?, entries: Int) {
        if (container == null || !isUnwalked(container)) return
        val readEntries = readEntries ?: IdentityHashMap<Any, Int>().also { readEntries = it }
        val before = readEntries[container] ?: 0
        if (entries > before) {
            readEntries[container] = entries
            inputSize += entries - before
        }
    }

    /**
     * Records that [value] was noted with the map entries of [source] (a map that is also iterable
     * without being an [io.github.techouse.qskotlin.models.IterableValuesMap]), so yielding the
     * same container once from its iterator does not look repeated.
     */
    fun noteMapValue(source: Any, value: Any?) {
        if (!isContainer(value)) return
        val byMap =
            mapValues ?: IdentityHashMap<Any, IdentityHashMap<Any, Int>>().also { mapValues = it }
        val counts = byMap.getOrPut(source) { IdentityHashMap() }
        counts[value!!] = (counts[value] ?: 0) + 1
    }

    private fun noteIterated(source: Any, member: Any?) {
        if (!isContainer(member)) return
        val target = originals?.get(member!!) ?: member!!
        val counts = mapValues?.get(source)
        if (counts != null) {
            val left = counts[target] ?: 0
            if (left > 0) {
                counts[target] = left - 1
                return
            }
        }
        note(target)
    }

    /** Records the [members] read from [source], if [measure] would not read them itself. */
    fun noteMembers(source: Any?, members: Collection<*>) {
        if (source == null || !isUnwalked(source)) return
        val read = read ?: newIdentitySet().also { read = it }
        // Reading a container again adds nothing.
        if (read.add(source)) members.forEach { noteIterated(source, it) }
    }

    /**
     * Records the first [members] of [source], where a search stopped. The rest is recorded once
     * all of it is read, which yields these again.
     */
    fun noteFirst(source: Any, members: Collection<*>) {
        if (!isUnwalked(source) || read?.contains(source) == true) return
        val searched = searched ?: newIdentitySet().also { searched = it }
        if (!searched.add(source)) return
        members.forEach { noteIterated(source, it) }
        members.forEach { noteMapValue(source, it) }
    }

    /**
     * The entries of the input that [container], of [size] entries, holds. What joined it may have
     * replaced entries instead of adding some, so never more than it has.
     */
    fun held(container: Any?, size: Int): Int =
        if (container == null) size else minOf(built?.get(container) ?: size, size)

    /** Records a container decode built that holds [entries] entries of the input. */
    fun built(container: Any, entries: Int) {
        val built = built ?: Utils.WeakIdentityTable<Int>().also { built = it }
        built[container] = entries
    }

    /** Records a container that a key of Map input wraps its value in. */
    fun wrapped(value: Any?) {
        if (!mapInput || !isContainer(value)) return
        val wrappers = wrappers ?: newIdentitySet().also { wrappers = it }
        wrappers.add(value!!)
    }

    /**
     * Takes all of [value] as entries of the input, now that a merge reads it as its source. With
     * Map input only what a key wraps its value in is new there, and only once. Anything else that
     * decode built is part of a shared container, and what merging added to it is read again.
     */
    fun source(value: Any?) {
        if (!mapInput || value == null || built?.get(value) == null) return
        if (wrappers?.remove(value) == true) return
        // The size of a set that merging built would hash all of its members.
        built(value, if (value is Set<*>) Utils.setMergeCandidates(value).size else sizeOf(value))
    }

    /** Whether [value] is a list that combining a repeated key built. */
    fun isCombined(value: Any): Boolean = combined?.contains(value) == true

    /** Records that [copy] holds what [source], of [size] entries, does. */
    fun copied(source: Any, size: Int, copy: Any) {
        if (copy !== source) built(copy, held(source, size))
    }

    /** Records that the entries of [source], of [size] entries, join [target]. */
    fun joined(target: Map<*, *>, source: Any?, size: Int) {
        if (built?.get(target) == null) return
        built(target, held(target, target.size) + held(source, size))
    }

    /** Counts one read, copy or scan of all [size] entries of [container]. */
    fun spend(container: Any?, size: Int) {
        countInput(container, size)
        spend(held(container, size).toLong())
    }

    private fun spend(entries: Long) {
        visited += entries
        if (visited > limit) check()
    }

    /**
     * Counts reading [members] from [source] and returns how many of them are of the input. [read]
     * also counts the entries that were read and dropped.
     */
    fun spendRead(source: Any, members: Collection<*>, read: Int = members.size): Int {
        noteMembers(source, members)
        countInput(source, read)
        spend(held(source, read).toLong())
        return held(source, members.size)
    }

    /** Counts making [copy] out of [source], whose [members] it took of the [read] entries. */
    fun copyOf(source: Any, members: Collection<*>, copy: Any, read: Int = members.size) {
        val entries = spendRead(source, members, read)
        if (copy !== source) built(copy, entries)
    }

    /**
     * Counts a merge of the lists [target] and [source] into [targetList]. [sourceSize] is the size
     * of [sourceList], as the merge asked it, and [scanned] how many entries of [target] were read
     * if not all of them.
     */
    fun mergedLists(
        target: Any,
        targetList: Collection<*>,
        source: Any,
        sourceList: Collection<*>,
        sourceSize: Int,
        scanned: Int? = null,
    ) {
        val entries =
            (if (scanned == null) spendRead(target, targetList)
            else held(target, targetList.size).also { spend(minOf(it, scanned).toLong()) }) +
                // A list of the caller's that the merge has yet to read is left to it: [noteFrom]
                // records each member there, and nothing here asks for its size.
                if (sourceList === source && isUnwalked(source)) {
                    countInput(source, sourceSize)
                    spend(held(source, sourceSize).toLong())
                    held(source, sourceSize)
                } else {
                    spendRead(source, sourceList)
                }
        // A list taken over in place needs a new count only if it has one; its size serves if not.
        if (targetList !== target || built?.get(targetList) != null) built(targetList, entries)
    }

    /**
     * Counts a value appended to the list [target], which gave [result]: nothing when appended in
     * place, unless the list had to be searched for holes.
     */
    fun appended(target: List<*>, result: Any, listLimit: Int) {
        if (result !== target) {
            // A list turned into a map is read in full, gaps included. The value takes the index
            // after them, so the map tells how many there were and the list is not asked again.
            if (result is Utils.OverflowMap) {
                copyOf(target, result.values, result, result.maxIndex.toInt())
            } else {
                copyOf(target, result as List<*>, result)
            }
        } else if (target.size > listLimit) {
            spend(target, target.size)
        }
    }

    /** Counts a value appended to the overflow or conflict map [target], which gave [result]. */
    fun appended(target: Map<*, *>, result: Map<*, *>) {
        // Finding a free index reads all keys of a sorted map.
        if (target is SortedMap<*, *>) spend(target, target.size)
        if (result !== target) copyOf(target, result.values, result)
    }

    /**
     * Counts [made], which combines [a], the first [fromA] items of [items], with [b], the rest.
     * Either one is spread into the items if it is iterable, and is one of them if not.
     */
    fun combined(a: Any?, b: Any?, items: List<Any?>, fromA: Int, made: Any) {
        var entries = 0
        if (a is Iterable<*>) entries += spendRead(a, items.subList(0, fromA))
        if (b is Iterable<*>) entries += spendRead(b, items.subList(fromA, items.size))
        built(made, entries)
    }

    /**
     * [Utils.combine] for a repeated key. The list it built for the first repeat takes further
     * values in place instead of being copied for each, so that it is not counted again and again.
     */
    fun combineRepeated(a: Any?, b: Any?, limit: Int, throwOnLimitExceeded: Boolean): Any {
        if (a == null || combined?.contains(a) != true) {
            val result = Utils.combine(a, b, limit, throwOnLimitExceeded, this)
            if (result is List<*>) {
                val combined = combined ?: newIdentitySet().also { combined = it }
                combined.add(result)
            }
            return result
        }

        @Suppress("UNCHECKED_CAST") val list = a as MutableList<Any?>
        val from = list.size
        if (b is Iterable<*>) list.addAll(b) else list.add(b)
        val overflows = list.size > limit
        if (overflows && throwOnLimitExceeded) throw Utils.listLimitExceeded(limit)
        if (b is Iterable<*>) {
            val entries = spendRead(b, list.subList(from, list.size))
            built(list, held(list, from) + entries)
        }
        if (!overflows) return list

        val map = Utils.listToOverflowMap(list)
        copyOf(list, map.values, map)
        return map
    }

    /** Counts what hashing the containers among [members] reads: each of them, all the way down. */
    fun spendHashing(members: Collection<*>) {
        for (member in members) {
            if (!isContainer(member)) continue
            val sizes = deepSizes ?: IdentityHashMap<Any, Long>().also { deepSizes = it }
            spend(deepSize(member!!, sizes))
        }
    }

    /**
     * Counts what the hashCode or equals of [container] itself is about to read, all the way down.
     * Merging may have changed what is inside since the last time.
     */
    fun spendOwnHash(container: Any) {
        spend(deepSize(container, IdentityHashMap()))
    }

    // The entries a hash of [root] reads. A container the caller defines hashes in its own way, and
    // counts its own entries only.
    private fun deepSize(root: Any, sizes: IdentityHashMap<Any, Long>): Long {
        sizes[root]?.let {
            return it
        }

        class Frame(val node: Any, val children: Iterator<Any?>, var total: Long)

        fun enter(node: Any): Frame {
            // A cycle adds nothing: the container is being sized already.
            sizes[node] = 0
            // Any other collection, such as a queue, is hashed by identity and not read.
            val isRead = node is Map<*, *> || node is List<*> || node is Set<*>
            val size = if (isRead) askedSize(node) else 0
            val children =
                when {
                    !isRead -> emptyList<Any?>()
                    // An identity map hashes only what tells its entries apart.
                    isUnwalked(node) || node is IdentityHashMap<*, *> -> emptyList<Any?>()
                    // A key is hashed too. Most are strings.
                    node is Map<*, *> -> node.keys.filter(::isContainer) + node.values
                    else -> node as Iterable<Any?>
                }
            return Frame(node, children.iterator(), size.toLong())
        }

        val stack = ArrayDeque<Frame>()
        stack.add(enter(root))
        while (true) {
            val frame = stack.last()
            if (frame.children.hasNext()) {
                val child = frame.children.next()
                if (isContainer(child)) {
                    val known = sizes[child!!]
                    if (known == null) stack.add(enter(child))
                    else frame.total = plus(frame.total, known)
                }
            } else {
                stack.removeLast()
                sizes[frame.node] = frame.total
                val parent = stack.lastOrNull() ?: return frame.total
                parent.total = plus(parent.total, frame.total)
            }
        }
    }

    // Far above any limit, and no overflow however often it is added.
    private fun plus(a: Long, b: Long): Long = minOf(a + b, Int.MAX_VALUE.toLong())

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

    private fun limitForInput(): Long =
        maxOf(
            MIN_VISIT_LIMIT,
            VISIT_LIMIT_FACTOR * (inputSize + maxOf(textInput, leastTextInput)),
        )

    /** Adds the sizes of the recorded containers and of those inside them, noting repeats. */
    private fun measure() {
        commaInput?.let { entries ->
            commaInput = null
            for ((_, value) in entries) {
                if (value is String) inputSize += value.count { it == ',' }
            }
        }
        val pending = unmeasured ?: return
        val measured = measured ?: newIdentitySet().also { measured = it }
        while (pending.isNotEmpty()) {
            val container = pending.removeAt(pending.lastIndex)
            if (!measured.add(container)) {
                shared = true
                continue
            }
            // Decode may have dropped the value without reading it, so one that cannot be read
            // must not fail the decode here.
            try {
                measure(container)
            } catch (_: RuntimeException) {}
        }
    }

    private fun measure(container: Any) {
        // One of these is counted, and its members recorded, where decode reads it.
        if (isUnwalked(container)) return
        when (container) {
            is Map<*, *> -> {
                inputSize += container.size
                // Hashing a member of a set reads its keys as well.
                container.keys.forEach(::note)
                container.values.forEach(::note)
            }
            else -> {
                // Any other iterable is unwalked.
                container as Collection<*>
                inputSize += container.size
                container.forEach(::note)
            }
        }
    }
}
