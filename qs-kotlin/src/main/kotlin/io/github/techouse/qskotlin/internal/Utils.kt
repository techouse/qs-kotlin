package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.constants.HexTable
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.IterableValuesMap
import io.github.techouse.qskotlin.models.Undefined
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.net.URI
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

/** A collection of utility methods used by the library. */
internal object Utils {
    /**
     * Maximum canonical numeric array/overflow/conflict index (`2^53 - 1`, the exact lossless
     * integer domain of JS `Number`).
     *
     * ### Canonical Numeric Index Domain (Decision D9)
     * - Canonical bracket, overflow, and conflict indices are strictly non-negative ASCII decimal
     *   strings without leading zeros in `0..MAX_SAFE_ARRAY_INDEX` (`9_007_199_254_740_991`).
     * - Keys `>= 2^53` stay ordinary string map keys across all sibling ports (`qs_rust`,
     *   `qs-kotlin`, `qs.dart`, `qs.py`) instead of reproducing JS IEEE-754 precision-loss
     *   overwrites (`2^53 + 1 === 2^53`).
     * - [parseCanonicalIndex] bounds length to `<= 16` ASCII digits before parsing `Long`, and
     *   [parseGeneratedIndex] bounds digit width to the active overflow `maxIndex` width.
     * - Overflow appends and scalar-first shifts use checked `Long` arithmetic (`Math.addExact`),
     *   skip any occupied explicit string key without overwriting user data, and lazily record
     *   generated indices `> MAX_SAFE_ARRAY_INDEX` (plus exact `String` key references for pure
     *   `IdentityHashMap`s) so subsequent shifts move generated slots monotonically while leaving
     *   explicit keys untouched.
     */
    internal const val MAX_SAFE_ARRAY_INDEX = 9_007_199_254_740_991L

    /**
     * Thread-safe, GC-safe identity-keyed weak table storing overflow/conflict metadata for
     * unwrapped nonstandard maps (`IdentityHashMap`, `HybridIdentityMap`, `TreeMap`) without ever
     * invoking `equals`/`hashCode` on map keys.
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

    private class IdentityKey(val value: Any) {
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

                                    override fun setValue(newValue: Any?): Any? =
                                        e.setValue(newValue)

                                    override fun equals(other: Any?): Boolean {
                                        if (other !is Map.Entry<*, *>) return false
                                        return key == other.key && value == other.value
                                    }

                                    override fun hashCode(): Int =
                                        (key?.hashCode() ?: 0) xor (value?.hashCode() ?: 0)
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
     * Parses a canonical non-negative ASCII decimal array index (`"0"` or `[1-9][0-9]*`) in
     * `0..MAX_SAFE_ARRAY_INDEX`. Returns `null` for non-`String` keys, leading zeros, non-ASCII
     * digits, or values exceeding [MAX_SAFE_ARRAY_INDEX].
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
     * Bounded ASCII decimal parser for generated overflow indices (`> MAX_SAFE_ARRAY_INDEX`).
     * Rejects strings longer than [maxDigits] in O(1) before numeric conversion.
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

    /** An iterable whose items decode has not seen until it reads them. */
    internal fun isLazyIterable(value: Any?): Boolean =
        value is Iterable<*> && value !is Collection<*> && value !is Map<*, *>

    /**
     * Whether [MergeBudget.measure] leaves [value] alone. That is every container but the plain
     * ones: reading it, or asking its size, may run the caller's code and may only be possible
     * once, so decode counts it and records its members where it reads it itself.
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

    // Plain containers too, by name: `List.of` and `buildList` have no class that can be named
    // here.
    private val PLAIN_NAMES =
        listOf("java.util.ImmutableCollections\$", "kotlin.collections.builders.")

    private val OWN_PACKAGE: String = Utils::class.java.name.substringBeforeLast('.') + "."

    /** One decode may visit this many entries, or ten times its input if that is more. */
    private const val MIN_VISIT_LIMIT: Long = 100_000
    private const val VISIT_LIMIT_FACTOR: Long = 10

    /**
     * Counts the entries one decode reads, copies or scans, and throws past the limit if its input
     * holds a container in several places. The containers are walked, for their sizes and for
     * repeats among their members, only once the count passes the limit.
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
         * The input the query holds further on: the lengths of its keys and its values. It is asked
         * for whenever about to throw, so that the limit does not depend on where they stand in the
         * query.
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
                built
                    ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also {
                        built = it
                    }
            built.add(list)
        }

        fun isBuilt(value: Any?): Boolean = value != null && built?.contains(value) == true

        /**
         * Records a container of the input, as the caller or the decoder gave it. Whether it was
         * met before is left to [measure], so that a decode that stays under the limit does not
         * pay.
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
                for ((_, value) in entries) {
                    if (value is String) inputSize += value.count { it == ',' }
                }
            }
            val pending = unmeasured ?: return
            val seen =
                seen
                    ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also { seen = it }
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
         * container of the caller's is not asked for its size, and a lazy iterable has none.
         * Reading it again adds nothing, but reading more of it does.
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
         * Records that [value] was noted with the map entries of [source] (a map that is also
         * iterable without being an [IterableValuesMap]), so yielding the same container once from
         * its iterator does not look repeated.
         */
        fun noteMapValue(source: Any, value: Any?) {
            if (value !is Map<*, *> && value !is Iterable<*>) return
            val byMap =
                mapValues
                    ?: IdentityHashMap<Any, IdentityHashMap<Any, Int>>().also { mapValues = it }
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
         * Records the first [items] of [source], where a search stopped, if [measure] would not
         * read them itself. The rest is recorded once all of it is read, which yields these again.
         */
        fun noteFirst(source: Any, items: Collection<*>) {
            if (!isUnwalked(source)) return
            consume(source, items.size)
            if (consumed?.contains(source) == true) return
            val searched =
                searched
                    ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also {
                        searched = it
                    }
            if (!searched.add(source)) return
            items.forEach { noteIterated(source, it) }
            items.forEach { noteMapValue(source, it) }
        }

        private fun firstRead(source: Any): Boolean {
            val consumed =
                consumed
                    ?: Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).also {
                        consumed = it
                    }
            return consumed.add(source)
        }

        /** Counts reading, copying or scanning every entry of [value]; a value is one entry. */
        fun spend(value: Any?) {
            visited += entries(value)
            if (visited > limit) check()
        }

        /**
         * Counts hashing or comparing [value], all the way down. Its own code does the reading
         * then, so only the sizes tell how much that is.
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
                        !isRead || isUnwalked(node) || node is IdentityHashMap<*, *> ->
                            emptyList<Any?>()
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
            maxOf(
                MIN_VISIT_LIMIT,
                VISIT_LIMIT_FACTOR * (inputSize + maxOf(textInput, leastTextInput)),
            )

        /** Takes back what was counted for a result that decode then builds again. */
        fun refund(entries: Long) {
            visited -= entries
        }

        /** Counts what combining [value] with another reads: a map that is no list is one value. */
        fun spendSpread(value: Any?) =
            spend(if (value is Map<*, *> && !isOverflow(value)) null else value)
    }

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
            lazy(LazyThreadSafetyMode.NONE) {
                Collections.newSetFromMap(IdentityHashMap())
            }

        var mergedSetOwner: Any? = null
            private set

        // Identity maps this decode made that hold a String key.
        val withStringKey: MutableSet<Any> by
            lazy(LazyThreadSafetyMode.NONE) { Collections.newSetFromMap(IdentityHashMap()) }

        private var mergeMade: MutableSet<Any>? = null

        /**
         * Records a map a merge built. Other places may hold it, so a later copy has to take its
         * place everywhere: the memo would otherwise hand back what the map held when copied.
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
     * Computes ordinary JVM collection hashes once per identity while building a Set index, and
     * counts what that reads.
     */
    private class SetContentHashes(private val budget: MergeBudget? = null) {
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
                        for ((key, item) in value as Map<*, *>) {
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
            DeepRecursiveFunction<Pair<Any?, Any?>, Boolean> { (a, b) ->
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
                                first.entries.all { (key, value) ->
                                    val other = second[key]
                                    (other != null || second.containsKey(key)) &&
                                        callRecursive(value to other)
                                }
                        }
                        CollectionShape.LIST -> {
                            val first = a as List<*>
                            val second = b as List<*>
                            val other = second.iterator()
                            first.size == second.size &&
                                first.all { callRecursive(it to other.next()) }
                        }
                        CollectionShape.SET -> {
                            val first = a as Set<*>
                            val second = b as Set<*>
                            when {
                                first.size != second.size -> false
                                first.none(::isContainerForCycleGuard) &&
                                    second.none(::isContainerForCycleGuard) ->
                                    first.containsAll(second)
                                else -> {
                                    val byHash = HashMap<Int, MutableList<Any?>>()
                                    for (item in first) byHash
                                        .getOrPut(hashes.of(item)) { ArrayList() }
                                        .add(item)
                                    second.all { item ->
                                        val bucket = byHash[hashes.of(item)] ?: return@all false
                                        val match = bucket.indexOfFirst {
                                            callRecursive(item to it)
                                        }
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
    private class SetContentKey(
        val value: Any,
        private val hash: Int,
        private val set: MergedSet?,
    ) {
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
    private class MergedSet(val owner: Any, elements: List<Any?>, budget: MergeBudget?) :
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
                val promotedKey =
                    if (key is SingletonValueKey) setContentKey(element, hashes) else key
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

    private fun recordWidened(oldMap: Any, newMap: MutableMap<Any?, Any?>, copyState: CopyState?) {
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
        for ((k, v) in input) {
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
            entries.replaceAll { (key, value) -> key to copyInputValue(value, state) }
            return entries
        }

        // Preserve mapKeys' last-value rule when coercion is involved. Equal-text
        // String identities still enter the structured merge separately.
        val coercedValues = HashMap<String, Any?>()
        for ((key, value) in entries) {
            if (key in coercedKeys) coercedValues[key] = value
        }
        return buildList(entries.size) {
            for ((key, value) in entries) {
                if (key !in coercedKeys) {
                    add(key to copyInputValue(value, state))
                } else if (coercedValues.containsKey(key)) {
                    add(key to copyInputValue(coercedValues.remove(key), state))
                }
            }
        }
    }

    /**
     * A map of the caller's may only be readable once, and choosing how to copy it reads it too: it
     * is read once here, and copied from what that gave.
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
                    for ((k, v) in task.read) {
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

    private fun copyMapMetadata(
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
                                (source !is IdentityHashMap<*, *> ||
                                    (srcRefs != null && k in srcRefs))
                        ) {
                            liveGen.add(parsed)
                            liveRefs?.add(k)
                        }
                    }
                }
                setOverflowMeta(
                    target,
                    maxIdx,
                    liveGen.ifEmpty { null },
                    liveRefs?.ifEmpty { null },
                )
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

    private fun isStandardValueEqualityMap(map: Map<*, *>): Boolean {
        val cls = map.javaClass
        return cls === LinkedHashMap::class.java ||
            cls === HashMap::class.java ||
            cls === OverflowMap::class.java ||
            cls === ConflictMap::class.java
    }

    private fun mapHasEqualDistinctStringKeys(map: Map<*, *>): Boolean {
        if (isStandardValueEqualityMap(map) || map is HybridIdentityMap || hasOneKeyAtMost(map)) {
            return false
        }
        return hasEqualDistinctStringKeys(map.keys)
    }

    private fun mapHasEqualDistinctKeys(map: Map<*, *>): Boolean {
        if (isStandardValueEqualityMap(map) || hasOneKeyAtMost(map)) {
            return false
        }
        return hasEqualDistinctKeys(map.keys)
    }

    // A shortcut only: a map of the caller's own type is not asked for its size.
    private fun hasOneKeyAtMost(map: Map<*, *>): Boolean = !isUnwalked(map) && map.size < 2

    private fun hasEqualDistinctStringKeys(keys: Iterable<Any?>): Boolean {
        val seen = HashSet<String>()
        for (k in keys) {
            if (k is String && !seen.add(k)) return true
        }
        return false
    }

    private fun hasEqualDistinctKeys(keys: Iterable<Any?>): Boolean {
        val seen = HashSet<Any?>()
        for (k in keys) {
            if (!seen.add(k)) return true
        }
        return false
    }

    private fun hasEqualDistinctNonStringKeys(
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

    private enum class MapKeyPolicy {
        IDENTITY,
        LEFT_SORTED,
        RIGHT_SORTED,
        HYBRID,
        STANDARD,
    }

    /** Select the key policy before allocating a merge target or reusing the existing one. */
    private fun mapKeyPolicy(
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

    private fun createMergeTarget(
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
            for ((key, value) in left) target[key] = value
        }
        return target
    }

    private fun canReuseMapInPlace(left: Map<*, *>, policy: MapKeyPolicy): Boolean =
        when (policy) {
            MapKeyPolicy.IDENTITY -> left is IdentityHashMap<*, *>
            MapKeyPolicy.LEFT_SORTED -> true
            MapKeyPolicy.RIGHT_SORTED -> false
            MapKeyPolicy.HYBRID -> left is HybridIdentityMap
            MapKeyPolicy.STANDARD -> left !is SortedMap<*, *>
        }

    @Suppress("UNCHECKED_CAST")
    private fun findSortedMapMatchedKey(map: SortedMap<*, *>, key: Any?): Any? {
        val sorted = map as SortedMap<Any?, Any?>
        val tail = sorted.tailMap(key)
        return if (tail.isEmpty()) null else tail.firstKey()
    }

    private fun isLiveGeneratedKey(map: Map<*, *>, key: Any?): Boolean {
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

    /**
     * Simulates inserting every key from [left] and [right] into a probe [TreeMap] with [cmp] to
     * detect `CCE`/`NPE`, `left` self-collisions (when [requireDistinctLeft] is true), and D9
     * overflow comparator collisions (between [left] and [right] OR between two incoming keys in
     * [right]) upfront before any container is mutated.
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
            if (resultIsOverflow) Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
            else null
        val leftIsOverflow = isOverflow(left)
        val rightIsOverflow = isOverflow(right)

        try {
            for (k in left.keys) {
                if (requireDistinctLeft && probe.containsKey(k)) {
                    return false
                }
                probe[k] = k
                if (
                    resultIsOverflow && leftIsOverflow && k != null && isLiveGeneratedKey(left, k)
                ) {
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

    internal fun getOverflowMaxIndex(map: Map<*, *>): Long? =
        if (map is OverflowMap) map.maxIndex.takeIf { it >= -1L }
        else overflowMetaTable[map]?.maxIndex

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

    private fun updateOverflowMaxIndex(map: MutableMap<Any?, Any?>, maxIndex: Long) {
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

    private fun inheritOverflowIndex(target: MutableMap<Any?, Any?>, sourceMax: Long) {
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

    private fun recordGeneratedOverflowKey(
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

    private fun isKeyInGeneratedIndices(map: Map<*, *>, key: String): Boolean {
        val gens = getOverflowGeneratedIndices(map) ?: return false
        if (gens.isEmpty()) return false
        val maxIdx = getOverflowMaxIndex(map) ?: return false
        val parsed = parseGeneratedIndex(key, maxIdx.toString().length) ?: return false
        return parsed in gens
    }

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

    private fun buildExactStringKeys(map: Map<*, *>): HashSet<String> {
        val keys = HashSet<String>(map.size)
        for (k in map.keys) {
            if (k is String) keys.add(k)
        }
        return keys
    }

    /**
     * Finds the next unoccupied exact `String` numeric slot starting from `maxIndex + 1`,
     * formatting each candidate once and returning the winning `(index, keyStr)` pair.
     */
    private fun nextFreeIndex(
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
     * Inserts a freshly synthesized append key [keyStr] into [target]. On a [SortedMap], guards
     * both `containsKey` (comparator collision with a distinct key) and `put` (`CCE`/`NPE`, e.g. on
     * empty or incompatible `TreeMap`), widening out of `SortedMap` by inspecting all planned keys.
     */
    private fun putAppendEntry(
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
        for ((k, v) in target) {
            widened[k] = v
        }
        widened[keyStr] = value
        copyMapMetadata(target, widened)
        return widened
    }

    private fun putMapEntryGuarded(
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
        for ((k, v) in target) {
            widened[k] = v
        }
        widened[key] = value
        return widened
    }

    /** [budget], if given, counts what this reads of [values] when it is no list. */
    private fun positionalMembers(values: Iterable<*>, budget: MergeBudget? = null): List<*>? {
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

    private fun hasUndefinedHoles(list: List<*>): Boolean =
        when (list) {
            is SingleSlotList -> list.slot > 0 || list.element is Undefined
            is SparseList -> list.occupied < list.size
            else -> list.any { it is Undefined }
        }

    private const val MAX_DENSE_GAP = 16

    private fun countDefined(values: List<Any?>): Int {
        if (values is SparseList) return values.occupied
        if (values is SingleSlotList) return if (values.element is Undefined) 0 else 1
        var count = 0
        for (v in values) {
            if (v !is Undefined) count++
        }
        return count
    }

    internal fun listToOverflowMap(values: List<Any?>): OverflowMap {
        val overflow = OverflowMap()
        values.forEachDefined { index, value -> overflow[index.toString()] = value }
        overflow.maxIndex = values.lastIndex.toLong()
        return overflow
    }

    private fun limitedPair(first: Any?, second: Any?, options: DecodeOptions): Any {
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

        shiftable.sortWith(compareBy<ShiftEntry>({ it.oldIdx }, { it.entryPos }))

        val destKeyByEntryPos = arrayOfNulls<String>(sourceEntries.size)
        val destIdxByEntryPos = LongArray(sourceEntries.size) { -1L }
        var lastAssignedDest: Long? = null
        var resultMax = Math.addExact(sourceMax, shift)
        var resultGeneratedIndices: MutableSet<Long>? = null

        for (se in shiftable) {
            val base = Math.addExact(se.oldIdx, shift)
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
            destKeyByEntryPos[se.entryPos] = destStr
            destIdxByEntryPos[se.entryPos] = dest
            lastAssignedDest = dest
            if (dest > resultMax) {
                resultMax = dest
            }
            if (dest > MAX_SAFE_ARRAY_INDEX) {
                val gens =
                    resultGeneratedIndices
                        ?: LinkedHashSet<Long>().also { resultGeneratedIndices = it }
                gens.add(dest)
            }
        }

        return ShiftPlan(destKeyByEntryPos, destIdxByEntryPos, resultMax, resultGeneratedIndices)
    }

    private fun shiftOverflowMap(
        currentTarget: Any?,
        currentSource: Map<*, *>,
    ): MutableMap<Any?, Any?> {
        if (currentTarget is Undefined) {
            val resultMap = allocateEmptyTargetForShift(currentSource)
            for ((k, v) in currentSource) {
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
            for ((k, v) in plannedEntries) {
                resultMap[k] = v
            }
        } else {
            var widenNeeded = false
            for ((k, v) in plannedEntries) {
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
                for ((k, v) in plannedEntries) {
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

    /**
     * Reference-identity key for active `(target, source)` container pairs during structured-input
     * merges (post-`v6.17.1` safety exception derived from upstream `6b64e77`, Decision D6). Never
     * invokes `equals` or `hashCode` on the merged containers.
     */
    internal class MergePairKey(val target: Any, val source: Any) {
        private val hash: Int =
            31 * System.identityHashCode(target) + System.identityHashCode(source)

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean =
            other is MergePairKey && other.target === target && other.source === source
    }

    private fun isContainerForCycleGuard(value: Any?): Boolean =
        value is Map<*, *> || value is Iterable<*>

    private enum class MergePhase {
        START,
        LIST_ITER,
        MAP_ITER,
        OVERFLOW_ITER,
    }

    private data class MergeFrame(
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

    private fun isObjectLike(value: Any?): Boolean =
        value is Map<*, *> || value is Iterable<*> || isOpaqueObject(value)

    /**
     * An overflow map stands for a list past `listLimit`, so a list (or another overflow map)
     * merged into it is merged as a list: a free index takes the value, two objects at the same
     * index merge, and any other value at a taken index is appended after the highest one. Returns
     * the overflow map to merge into (converting a list target), or `null` when the pair is not two
     * list-like values, so that the generic object merge applies. An overflow map that holds a
     * named key, or that merged an object, is an object past the limit, not a list stand-in.
     */
    private fun listLikeOverflowTarget(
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
            target is List<*> && !isConflict(target) && sourceIsOverflow ->
                listToOverflowMap(target)
            else -> null
        }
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

    private fun writableTrackedMap(map: Map<*, *>, copyState: CopyState?): Map<*, *> =
        if (copyState != null && map !in copyState.copiedContainers) {
            copyInputValue(map, copyState) as Map<*, *>
        } else {
            map
        }

    private fun overflowIndex(source: Map<*, *>, key: Any?): Long? =
        parseCanonicalIndex(key)
            ?: if (isLiveGeneratedKey(source, key)) (key as String).toLong() else null

    /** The entries of a list or overflow map in the order JavaScript walks them (indices first). */
    private fun listLikeEntries(source: Any?, copyState: CopyState?): List<Pair<String, Any?>> {
        if (source is List<*>) {
            val entries = ArrayList<Pair<String, Any?>>()
            source.forEachDefined { i, value ->
                entries.add(i.toString() to resolveReplacement(value, copyState))
            }
            return entries
        }
        val indexed = ArrayList<Pair<Long, Pair<String, Any?>>>()
        val named = ArrayList<Pair<String, Any?>>()
        for ((key, value) in source as Map<*, *>) {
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

    internal fun listLimitExceeded(limit: Int): IndexOutOfBoundsException =
        IndexOutOfBoundsException(
            "List limit exceeded. Only $limit element${if (limit == 1) "" else "s"} allowed in a list.",
        )

    /**
     * A built-in object that merges as a value, like a primitive: [merge] neither merges into it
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

    private fun enforceListLimit(values: List<Any?>, options: DecodeOptions): Any {
        // Parsed lists stay sparse until compaction, so count the elements, not the holes.
        if (values.size <= options.listLimit || countDefined(values) <= options.listLimit) {
            return values
        }
        if (options.throwOnLimitExceeded) throw listLimitExceeded(options.listLimit)
        return listToOverflowMap(values)
    }

    /**
     * Merges two objects, where the source object overrides or extends the target object.
     * - If the source is a Map, it will merge its entries into the target.
     * - If the source is an Iterable, it will append or merge its items by index.
     * - If the source is a primitive, it will combine with the target following qs semantics
     *   (including overflow and strictMerge conflict tracking).
     *
     * @param target The target object to merge into.
     * @param source The source object to merge from.
     * @param options Optional decode options for merging behavior.
     * @param copyState Optional structured-input copy memo for copy-on-unpack and copy-on-write.
     * @param activePairs Optional active-pair identity guard for structured-input merges (null on
     *   query-string decodes; post-`v6.17.1` safety exception derived from `6b64e77`, Decision D6).
     * @return The merged object.
     */
    fun merge(
        target: Any?,
        source: Any?,
        options: DecodeOptions = DecodeOptions(),
        copyState: CopyState? = null,
        activePairs: MutableSet<MergePairKey>? = null,
        owned: MutableSet<Any>? = null,
    ): Any? {
        // Containers created by this decode may be updated in place instead of being copied again.
        fun isOwned(container: Any): Boolean =
            owned?.contains(container) == true ||
                copyState?.copiedContainers?.contains(container) == true

        var result: Any? = null
        val stack = ArrayDeque<MergeFrame>()
        val framesByActiveObj: IdentityHashMap<Any, ArrayList<MergeFrame>>? =
            if (activePairs != null) IdentityHashMap() else null

        fun indexActiveFrame(obj: Any, frame: MergeFrame) {
            val map = framesByActiveObj ?: return
            val bucket = map[obj] ?: ArrayList<MergeFrame>(2).also { map[obj] = it }
            bucket.add(frame)
        }

        fun unindexActiveFrame(obj: Any, frame: MergeFrame) {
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

        val liveUniqueNumericKeys = IdentityHashMap<Map<*, *>, HashMap<String, String?>>()
        val identityMapsWithStringKeys: MutableSet<Map<*, *>> =
            Collections.newSetFromMap(IdentityHashMap())
        val identityMapsWithoutStringKeys: MutableSet<Map<*, *>> =
            Collections.newSetFromMap(IdentityHashMap())

        fun identityMapHasStringKey(map: IdentityHashMap<*, *>): Boolean {
            if (map in identityMapsWithStringKeys) return true
            if (map in identityMapsWithoutStringKeys) return false
            // For a map this decode made the answer outlasts this call: every merge would scan it
            // again, and nothing takes its String keys away while merging.
            val state = copyState?.takeIf { isOwned(map) }
            val hasStr =
                state?.withStringKey?.contains(map) == true || map.keys.any { it is String }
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

        fun isNumericStartingString(key: Any?): Boolean =
            key is String && key.isNotEmpty() && key[0] in '0'..'9'

        fun buildUniqueStringKeyMap(map: Map<*, *>): HashMap<String, String?> {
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

        fun getLiveUniqueNumericKeys(map: Map<*, *>): HashMap<String, String?> =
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

        stack.add(
            MergeFrame(
                target = target,
                source = source,
                options = options,
                onResult = { value -> result = value },
            ),
        )

        val budget = copyState?.budget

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

        fun writableTrackedMap(map: Map<*, *>): MutableMap<Any?, Any?> {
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
            // Source is a Map
            val sourceIterable = iterableFacet(currentSource, copyState)
            if (currentTarget == null || currentTarget !is Map<*, *>) {
                if (currentTarget is Iterable<*>) {
                    val wasConflict = isConflict(currentTarget)
                    val indexed = made(LinkedHashMap<Any?, Any?>())
                    var totalLen = 0
                    if (currentTarget is List<*>) {
                        currentTarget.forEachDefined { i, value ->
                            indexed[i.toString()] = value
                        }
                        totalLen = currentTarget.size
                    } else {
                        for (v in currentTarget) {
                            if (v !is Undefined) {
                                indexed[totalLen.toString()] =
                                    unpackIfNeeded(v, true, currentTarget)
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
                    if (
                        options.strictMerge && sourceIterable == null && currentTarget !is Undefined
                    ) {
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
                                unpackIfNeeded(
                                    v,
                                    targetIterable !is List<*>,
                                    targetIterable,
                                )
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
            frame.sourceRequiresHybridIdentity =
                !srcPure && sourceNeedsHybridIdentity(currentSource)
            frame.sourceList = null
            frame.sourceListIndices = null
            val snapshotKeys = currentSource.keys.toList()
            frame.sourceKeys = snapshotKeys
            frame.sourceKeyIndex = 0
            frame.preExistingUniqueStringKeys =
                buildUniquePreExistingStringKeys(
                    mergeTarget,
                    currentSource,
                    snapshotKeys,
                )
            frame.phase = MergePhase.MAP_ITER
            return
        }

        fun startFrame(frame: MergeFrame) {
            val currentTarget = resolveReplacement(frame.target, copyState)
            val currentSource = resolveReplacement(frame.source, copyState)

            // Only a hole (`undefined`) is the absence of a value. `null`, `""`, `0`, and
            // `false` are values to merge (Node qs 6.17.2).
            if (currentSource is Undefined) {
                finishFrame(frame, currentTarget)
                return
            }

            if (
                activePairs != null &&
                    frame.activePairKey == null &&
                    isContainerForCycleGuard(currentTarget) &&
                    isContainerForCycleGuard(currentSource)
            ) {
                val pairKey = MergePairKey(currentTarget!!, currentSource!!)
                if (!activePairs.add(pairKey)) {
                    finishFrame(frame, currentTarget)
                    return
                }
                frame.activePairKey = pairKey
                indexActiveFrame(currentTarget, frame)
                if (currentTarget !== currentSource) {
                    indexActiveFrame(currentSource, frame)
                }
            }

            val listLikeTarget =
                made(listLikeOverflowTarget(currentTarget, currentSource, copyState))
            if (listLikeTarget != null) {
                budget?.spend(currentSource)
                if (listLikeTarget !== currentTarget) budget?.spend(currentTarget)
                frame.overflowTarget = listLikeTarget
                frame.overflowEntries = listLikeEntries(currentSource, copyState)
                frame.overflowIndex = 0
                frame.phase = MergePhase.OVERFLOW_ITER
                return
            }

            val targetIterable = iterableFacet(currentTarget, copyState)
            if (currentSource !is Map<*, *>) {
                when {
                    currentTarget is List<*> -> {
                        @Suppress("UNCHECKED_CAST")
                        fun writableList(): MutableList<Any?> {
                            val list =
                                when {
                                    currentTarget is MutableList<*> && isOwned(currentTarget) ->
                                        currentTarget as MutableList<Any?>
                                    currentTarget is ConflictList ->
                                        ConflictList().apply { addAll(currentTarget) }
                                    // Copy what it holds, not the gap before a far index.
                                    currentTarget is SparseList -> currentTarget.cloneDetached()
                                    currentTarget is SingleSlotList ||
                                        currentSource is SingleSlotList ||
                                        currentSource is SparseList ->
                                        SparseList(
                                                isConflict = currentTarget is ConflictList,
                                            )
                                            .apply {
                                                currentTarget.forEachDefined(::write)
                                                if (currentTarget.size > size) {
                                                    extendLength(currentTarget.size)
                                                }
                                            }
                                    else -> ArrayList(currentTarget)
                                }
                            owned?.add(list)
                            return list
                        }
                        if (currentSource is Iterable<*>) {
                            val sized =
                                currentSource is Collection<*> && hasKnownSize(currentSource)
                            if (sized) budget?.spend(currentSource)
                            val targetList = writableList()
                            frame.countedTarget = targetList !== currentTarget
                            if (frame.countedTarget) budget?.spend(currentTarget)
                            val rawSourceList: List<Any?> =
                                if (currentSource is List<*>) {
                                    currentSource
                                } else {
                                    currentSource
                                        .map { unpackIfNeeded(it, true, currentSource) }
                                        .also { budget?.markRead(currentSource) }
                                }
                            if (!sized) spendRead(currentSource, rawSourceList)
                            // Snapshot a self-merge so in-place writes to targetList do
                            // not disturb source reads.
                            val sourceList: List<Any?> =
                                if (rawSourceList === targetList) {
                                    if (rawSourceList is SparseList) {
                                        rawSourceList.cloneDetached()
                                    } else {
                                        ArrayList(rawSourceList)
                                    }
                                } else {
                                    rawSourceList
                                }
                            frame.targetList = targetList
                            frame.sourceList = sourceList
                            if (sourceList is SparseList) {
                                val indices = sourceList.definedIndices()
                                frame.sourceListIndices = indices
                                frame.sourceListLength = indices.size
                                frame.listIndex = 0
                            } else {
                                frame.sourceListIndices = null
                                frame.sourceListLength = sourceList.size
                                frame.listIndex = (sourceList as? SingleSlotList)?.slot ?: 0
                            }
                            frame.targetIsSet = false
                            if (!options.parseLists && !frame.countedTarget) {
                                budget?.spend(targetList)
                                frame.countedTarget = true
                            }
                            // Only read when lists are disabled, so skip the scan
                            // otherwise.
                            frame.sawUndefined =
                                !options.parseLists &&
                                    (hasUndefinedHoles(targetList) || hasUndefinedHoles(sourceList))
                            frame.phase = MergePhase.LIST_ITER
                            return
                        }

                        // List + Scalar (U21: count occupied elements, not Undefined holes)
                        // The whole list is read to copy it, or to scan it for holes at
                        // the limit. A sparse list knows how many values it holds.
                        val readsTarget =
                            !(currentTarget is MutableList<*> && isOwned(currentTarget)) ||
                                (currentTarget.size >= options.listLimit &&
                                    currentTarget !is SparseList)
                        budget?.spend(if (readsTarget) currentTarget else currentSource)
                        val merged: Any =
                            if (
                                (currentTarget.size >= options.listLimit &&
                                    countDefined(currentTarget) >= options.listLimit) ||
                                    currentTarget.size == Int.MAX_VALUE
                            ) {
                                if (options.throwOnLimitExceeded) {
                                    throw listLimitExceeded(options.listLimit)
                                }
                                // The copy into a map, unless it was counted above.
                                if (!readsTarget) budget?.spend(currentTarget)
                                val nextIndex = currentTarget.size.toLong()
                                val overflow = made(listToOverflowMap(currentTarget))
                                overflow[nextIndex.toString()] = currentSource
                                overflow.maxIndex = nextIndex
                                overflow
                            } else {
                                writableList().apply { add(currentSource) }
                            }
                        finishFrame(frame, merged)
                        return
                    }

                    targetIterable != null -> {
                        // Only a set is always read whole. Another collection is joined to the
                        // source as one entry, unless its members turn out to be positional.
                        val countsTargetRead =
                            currentTarget is Set<*> && !hasKnownSize(currentTarget)
                        if (currentTarget is Set<*> && !countsTargetRead) {
                            budget?.spend(currentTarget)
                        }
                        val targetValues =
                            if (currentTarget is Set<*>) setMergeCandidates(currentTarget)
                            else targetIterable
                        if (currentSource is Iterable<*>) {
                            val sourceValues =
                                if (currentTarget is Set<*> && currentSource is Set<*>)
                                    setMergeCandidates(currentSource)
                                else currentSource
                            val sourceItems =
                                if (sourceValues is List<*>) sourceValues else sourceValues.toList()
                            spendRead(currentSource, sourceItems)
                            val targetItems =
                                if (currentTarget is Set<*>) targetValues.toList() else null
                            val positionalTarget =
                                if (positionalMembers(sourceItems) != null) {
                                    positionalMembers(
                                        targetItems ?: targetValues,
                                        budget.takeIf { currentTarget !is Set<*> },
                                    )
                                } else {
                                    null
                                }
                            if (countsTargetRead) {
                                spendRead(currentTarget, checkNotNull(targetItems))
                            }
                            if (positionalTarget != null) {
                                val normalizeToMap =
                                    !frame.options.parseLists &&
                                        (hasUndefinedHoles(positionalTarget) ||
                                            hasUndefinedHoles(sourceItems))
                                val targetEntries =
                                    if (normalizeToMap && currentTarget is MergedSet) currentTarget
                                    else positionalTarget
                                val sourceEntries =
                                    if (normalizeToMap && currentSource is MergedSet) currentSource
                                    else sourceItems
                                val targetList =
                                    targetEntries
                                        .mapTo(ArrayList()) {
                                            unpackIfNeeded(it, true, targetIterable)
                                        }
                                        .also { budget?.markRead(targetIterable) }
                                val fromNonList = currentSource !is List<*>
                                val sourceList =
                                    if (
                                        sourceEntries is SingleSlotList ||
                                            sourceEntries is SparseList
                                    )
                                        sourceEntries
                                    else
                                        sourceEntries
                                            .map {
                                                unpackIfNeeded(it, fromNonList, currentSource)
                                            }
                                            .also {
                                                if (fromNonList) budget?.markRead(currentSource)
                                            }
                                frame.targetList = targetList
                                frame.sourceList = sourceList
                                if (sourceList is SparseList) {
                                    val indices = sourceList.definedIndices()
                                    frame.sourceListIndices = indices
                                    frame.sourceListLength = indices.size
                                    frame.listIndex = 0
                                } else {
                                    frame.sourceListIndices = null
                                    frame.sourceListLength = sourceList.size
                                    frame.listIndex = (sourceList as? SingleSlotList)?.slot ?: 0
                                }
                                frame.targetIsSet = currentTarget is Set<*>
                                frame.countedTarget = true
                                frame.sawUndefined =
                                    !frame.options.parseLists &&
                                        (hasUndefinedHoles(targetList) ||
                                            hasUndefinedHoles(sourceList))
                                frame.phase = MergePhase.LIST_ITER
                                return
                            }

                            val fromNonList = currentSource !is List<*>
                            val filteredSource =
                                when (sourceItems) {
                                    is SingleSlotList ->
                                        if (sourceItems.element is Undefined) emptyList()
                                        else
                                            listOf(
                                                resolveReplacement(
                                                    sourceItems.element,
                                                    copyState,
                                                ),
                                            )
                                    is SparseList -> {
                                        val out = ArrayList<Any?>(sourceItems.occupied)
                                        sourceItems.forEachSlot { _, v ->
                                            out.add(resolveReplacement(v, copyState))
                                        }
                                        out
                                    }
                                    else ->
                                        sourceItems
                                            .filterNot { it is Undefined }
                                            .map {
                                                resolveReplacement(
                                                    unpackIfNeeded(
                                                        it,
                                                        fromNonList,
                                                        currentSource,
                                                    ),
                                                    copyState,
                                                )
                                            }
                                            .also {
                                                if (fromNonList) budget?.markRead(currentSource)
                                            }
                                }
                            val merged =
                                when (currentTarget) {
                                    is Set<*> -> {
                                        val base =
                                            checkNotNull(targetItems)
                                                .filterNot { it is Undefined }
                                                .map {
                                                    unpackIfNeeded(
                                                        it,
                                                        true,
                                                        currentTarget,
                                                    )
                                                }
                                                .also { budget?.markRead(currentTarget) }
                                        val elements = base + filteredSource
                                        copyState?.mergeSet(elements) ?: elements.toSet()
                                    }

                                    else ->
                                        enforceListLimit(
                                            listOf(currentTarget) + filteredSource,
                                            options,
                                        )
                                }
                            finishFrame(frame, merged)
                            return
                        }

                        budget?.spend(currentSource)
                        val merged =
                            when (currentTarget) {
                                is Set<*> -> {
                                    var read = 0
                                    val base =
                                        targetValues
                                            .filterNot {
                                                read++
                                                it is Undefined
                                            }
                                            .map {
                                                unpackIfNeeded(
                                                    it,
                                                    true,
                                                    currentTarget,
                                                )
                                            }
                                            .also { budget?.markRead(currentTarget) }
                                    if (countsTargetRead) spendReadEntries(currentTarget, read)
                                    val elements = base + currentSource
                                    copyState?.mergeSet(elements) ?: elements.toSet()
                                }

                                else -> made(limitedPair(currentTarget, currentSource, options))
                            }
                        finishFrame(frame, merged)
                        return
                    }

                    currentTarget is Map<*, *> -> {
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
                                mapKeyPolicy(
                                    currentTarget,
                                    it,
                                    targetIsOverflow,
                                    ::identityMapHasStringKey,
                                )
                            }
                            val reusedInPlace =
                                targetIsCopied &&
                                    currentTarget is MutableMap<*, *> &&
                                    (keyPolicy == null ||
                                        canReuseMapInPlace(currentTarget, keyPolicy))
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
                                buildUniquePreExistingStringKeys(
                                    mergeTarget,
                                    null,
                                    definedKeys,
                                )
                            frame.phase = MergePhase.MAP_ITER
                            return
                        }
                        if (currentSource is Iterable<*>) {
                            val indexedSource = linkedMapOf<String, Any?>()
                            var read = 0
                            currentSource.forEachIndexed { index, item ->
                                read++
                                if (item !is Undefined) {
                                    indexedSource[index.toString()] =
                                        unpackIfNeeded(item, true, currentSource)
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
                                    copyState != null &&
                                        currentTarget !in copyState.copiedContainers
                                // A conflict list refers to the map without reading it.
                                frame.options.strictMerge -> false
                                else ->
                                    !(currentTarget is MutableMap<*, *> && isOwned(currentTarget))
                            }
                        budget?.spend(if (copiesTarget) currentTarget else currentSource)
                        if (isOverflow(currentTarget)) {
                            var targetMap = writableTrackedMap(currentTarget)
                            val oldTargetMap = targetMap
                            val curMax = getOverflowMaxIndex(targetMap)!!
                            val exactKeys = exactKeysToAvoid(targetMap)
                            val (next, nextStr) = nextFreeIndex(targetMap, curMax, exactKeys)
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
                            var targetMap = writableTrackedMap(currentTarget)
                            val oldTargetMap = targetMap
                            val curConflictMax = getConflictMaxIndex(targetMap)!!
                            val exactKeys = exactKeysToAvoid(targetMap)
                            val (next, nextStr) =
                                nextFreeIndex(targetMap, curConflictMax, exactKeys)
                            if (
                                frame.options.throwOnLimitExceeded &&
                                    next >= frame.options.listLimit.toLong()
                            ) {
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
                            finishFrame(
                                frame,
                                made(limitedPair(currentTarget, currentSource, options)),
                            )
                            return
                        }
                        if (currentSource == null || currentSource == "") {
                            finishFrame(frame, currentTarget)
                            return
                        }
                        val legacyKey = currentSource.toString()
                        mutableTarget =
                            putMapEntryGuarded(
                                mutableTarget,
                                legacyKey,
                                true,
                            )
                        recordWrittenKey(mutableTarget, legacyKey)
                        recordWidened(oldMutableTarget, mutableTarget, copyState)
                        onTargetWidened(oldMutableTarget, mutableTarget)
                        finishFrame(frame, mutableTarget)
                        return
                    }

                    else -> {
                        val countsSourceRead =
                            currentSource is Iterable<*> &&
                                !(currentSource is Collection<*> && hasKnownSize(currentSource))
                        if (!countsSourceRead) budget?.spend(currentSource)
                        // Stays 0 unless the branch below that drops holes runs.
                        var read = 0
                        val merged =
                            when (currentSource) {
                                is Iterable<*> -> {
                                    val fromNonList = currentSource !is List<*>
                                    val targetPrefix =
                                        if (currentTarget is Undefined) emptyList()
                                        else listOf(currentTarget)
                                    val combined =
                                        when (currentSource) {
                                            is SingleSlotList -> {
                                                val prefixLen = targetPrefix.size.toLong()
                                                val shiftedIndex =
                                                    prefixLen + currentSource.slot.toLong()
                                                if (shiftedIndex >= Int.MAX_VALUE.toLong()) {
                                                    if (options.throwOnLimitExceeded) {
                                                        throw listLimitExceeded(
                                                            options.listLimit,
                                                        )
                                                    }
                                                    made(OverflowMap()).apply {
                                                        if (currentTarget !is Undefined) {
                                                            this["0"] = currentTarget
                                                        }
                                                        if (currentSource.element !is Undefined) {
                                                            this[shiftedIndex.toString()] =
                                                                currentSource.element
                                                        }
                                                        maxIndex = shiftedIndex
                                                    }
                                                } else {
                                                    SparseList().apply {
                                                        addAll(targetPrefix)
                                                        write(
                                                            shiftedIndex.toInt(),
                                                            currentSource.element,
                                                        )
                                                        owned?.add(this)
                                                    }
                                                }
                                            }

                                            is SparseList -> {
                                                val prefixLen = targetPrefix.size.toLong()
                                                val shiftedSize =
                                                    prefixLen + currentSource.size.toLong()
                                                if (shiftedSize > Int.MAX_VALUE.toLong()) {
                                                    if (options.throwOnLimitExceeded) {
                                                        throw listLimitExceeded(
                                                            options.listLimit,
                                                        )
                                                    }
                                                    made(OverflowMap()).apply {
                                                        if (currentTarget !is Undefined) {
                                                            this["0"] = currentTarget
                                                        }
                                                        currentSource.forEachSlot { i, v ->
                                                            this[
                                                                (prefixLen + i.toLong())
                                                                    .toString()] = v
                                                        }
                                                        maxIndex = shiftedSize - 1L
                                                    }
                                                } else {
                                                    SparseList().apply {
                                                        addAll(targetPrefix)
                                                        currentSource.forEachSlot { i, v ->
                                                            write(prefixLen.toInt() + i, v)
                                                        }
                                                        if (shiftedSize.toInt() > size) {
                                                            extendLength(
                                                                shiftedSize.toInt(),
                                                            )
                                                        }
                                                        owned?.add(this)
                                                    }
                                                }
                                            }

                                            else ->
                                                if (fromNonList) {
                                                    targetPrefix +
                                                        currentSource
                                                            .filterNot {
                                                                read++
                                                                it is Undefined
                                                            }
                                                            .map {
                                                                unpackIfNeeded(
                                                                    it,
                                                                    true,
                                                                    currentSource,
                                                                )
                                                            }
                                                            .also {
                                                                budget?.markRead(currentSource)
                                                            }
                                                } else {
                                                    targetPrefix + currentSource
                                                }
                                        }
                                    // A source that is no list is always filtered above.
                                    if (countsSourceRead) {
                                        spendReadEntries(currentSource, read)
                                    }
                                    if (combined is List<*>) {
                                        made(enforceListLimit(combined, options))
                                    } else {
                                        combined
                                    }
                                }

                                else ->
                                    if (currentTarget is Undefined) {
                                        made(
                                            enforceListLimit(
                                                listOf(currentSource),
                                                options,
                                            ),
                                        )
                                    } else {
                                        made(
                                            limitedPair(
                                                currentTarget,
                                                currentSource,
                                                options,
                                            ),
                                        )
                                    }
                            }
                        finishFrame(frame, merged)
                        return
                    }
                }
            }

            startMapSource(frame, currentTarget, currentSource, targetIterable)
        }

        while (stack.isNotEmpty()) {
            val frame = stack.last()

            when (frame.phase) {
                MergePhase.START -> startFrame(frame)

                MergePhase.MAP_ITER -> {
                    @Suppress("UNCHECKED_CAST")
                    var mergeTarget =
                        resolveReplacement(frame.mergeTarget!!, copyState) as MutableMap<Any?, Any?>
                    frame.mergeTarget = mergeTarget
                    val liveSourceMap =
                        frame.sourceMap?.let { resolveReplacement(it, copyState) as Map<*, *> }
                    if (liveSourceMap != null && liveSourceMap !== frame.lastCheckedSourceMap) {
                        frame.lastCheckedSourceMap = liveSourceMap
                        val livePure = sourceNeedsPureIdentity(liveSourceMap)
                        frame.sourceRequiresPureIdentity = livePure
                        frame.sourceRequiresHybridIdentity =
                            !livePure && sourceNeedsHybridIdentity(liveSourceMap)
                    }
                    if (
                        !frame.sourceRequiresPureIdentity &&
                            identityMapsWithStringKeys.isNotEmpty() &&
                            liveSourceMap is IdentityHashMap<*, *> &&
                            liveSourceMap in identityMapsWithStringKeys
                    ) {
                        frame.sourceRequiresPureIdentity = true
                        frame.sourceRequiresHybridIdentity = false
                    }
                    val needsPureIdentity =
                        frame.sourceRequiresPureIdentity && mergeTarget !is IdentityHashMap<*, *>
                    val needsHybridIdentity =
                        !needsPureIdentity &&
                            frame.sourceRequiresHybridIdentity &&
                            mergeTarget !is IdentityHashMap<*, *> &&
                            mergeTarget !is HybridIdentityMap
                    if (needsPureIdentity || needsHybridIdentity) {
                        budget?.spend(mergeTarget)
                        val widened: MutableMap<Any?, Any?> =
                            if (needsPureIdentity) IdentityHashMap() else HybridIdentityMap()
                        for ((k, v) in mergeTarget) {
                            widened[k] = v
                        }
                        copyMapMetadata(mergeTarget, widened)
                        made(widened)
                        recordWidened(mergeTarget, widened, copyState)
                        onTargetWidened(mergeTarget, widened)
                        mergeTarget = widened
                        frame.mergeTarget = widened
                    }
                    val sourceIsOverflow = liveSourceMap != null && isOverflow(liveSourceMap)
                    val targetIsOverflow = isOverflow(mergeTarget)
                    val targetIsConflict = !targetIsOverflow && isConflict(mergeTarget)
                    val sourceKeys = frame.sourceKeys!!
                    if (frame.sourceKeyIndex < sourceKeys.size) {
                        val keyPos = frame.sourceKeyIndex++
                        val key = sourceKeys[keyPos]
                        val rawEntryValue =
                            if (liveSourceMap != null) {
                                liveSourceMap[key]
                            } else {
                                frame.sourceList!![frame.sourceListIndices!![keyPos]]
                            }
                        val entryValue = resolveReplacement(rawEntryValue, copyState)

                        val sourceKeyIsGenerated =
                            sourceIsOverflow && isLiveGeneratedKey(liveSourceMap, key)

                        var effectiveKey: Any? = key
                        val uniquePre = frame.preExistingUniqueStringKeys
                        if (
                            uniquePre != null &&
                                liveSourceMap !is IdentityHashMap<*, *> &&
                                key is String &&
                                !mergeTarget.containsKey(key) &&
                                (frame.sourceMap == null ||
                                    targetIsOverflow ||
                                    sourceIsOverflow ||
                                    targetIsConflict) &&
                                (parseCanonicalIndex(key) != null ||
                                    sourceKeyIsGenerated ||
                                    isKeyInGeneratedIndices(mergeTarget, key))
                        ) {
                            val existingRef = uniquePre[key]
                            if (existingRef != null) {
                                effectiveKey = existingRef
                            }
                        }

                        var contains = false
                        var matchedSortedKey: Any? = null
                        var widenNeeded = false
                        if (mergeTarget is SortedMap<*, *>) {
                            try {
                                contains = mergeTarget.containsKey(effectiveKey)
                            } catch (_: ClassCastException) {
                                widenNeeded = true
                            } catch (_: NullPointerException) {
                                widenNeeded = true
                            }
                            if (!widenNeeded && contains) {
                                matchedSortedKey =
                                    try {
                                        findSortedMapMatchedKey(mergeTarget, effectiveKey)
                                    } catch (_: ClassCastException) {
                                        widenNeeded = true
                                        null
                                    } catch (_: NullPointerException) {
                                        widenNeeded = true
                                        null
                                    }
                                if (
                                    !widenNeeded &&
                                        (targetIsOverflow || sourceIsOverflow) &&
                                        matchedSortedKey != effectiveKey
                                ) {
                                    val targetIsGenerated =
                                        matchedSortedKey is String &&
                                            isKeyInGeneratedIndices(mergeTarget, matchedSortedKey)
                                    if (
                                        sourceKeyIsGenerated ||
                                            targetIsGenerated ||
                                            parseCanonicalIndex(effectiveKey) != null ||
                                            parseCanonicalIndex(matchedSortedKey) != null
                                    ) {
                                        widenNeeded = true
                                    }
                                }
                            }
                        } else {
                            contains = mergeTarget.containsKey(effectiveKey)
                        }

                        if (!widenNeeded && !contains && mergeTarget is SortedMap<*, *>) {
                            try {
                                mergeTarget[effectiveKey] = entryValue
                                recordWrittenKey(mergeTarget, effectiveKey)
                            } catch (_: ClassCastException) {
                                widenNeeded = true
                            } catch (_: NullPointerException) {
                                widenNeeded = true
                            }
                        } else if (!widenNeeded && !contains) {
                            mergeTarget[effectiveKey] = entryValue
                            recordWrittenKey(mergeTarget, effectiveKey)
                        }

                        if (widenNeeded) {
                            budget?.spend(mergeTarget)
                            frame.sourceKeyIndex--
                            val remainingKeys =
                                sourceKeys.subList(frame.sourceKeyIndex, sourceKeys.size)
                            val widened: MutableMap<Any?, Any?> =
                                when {
                                    hasEqualDistinctStringKeys(mergeTarget.keys) ||
                                        hasEqualDistinctStringKeys(remainingKeys) ->
                                        IdentityHashMap()
                                    hasEqualDistinctKeys(mergeTarget.keys) ||
                                        hasEqualDistinctKeys(remainingKeys) ||
                                        hasEqualDistinctNonStringKeys(
                                            mergeTarget.keys,
                                            remainingKeys,
                                        ) -> HybridIdentityMap()
                                    targetIsOverflow || sourceIsOverflow -> OverflowMap()
                                    targetIsConflict -> ConflictMap()
                                    else -> LinkedHashMap(mergeTarget.size + remainingKeys.size)
                                }
                            for ((k, v) in mergeTarget) {
                                widened[k] = v
                            }
                            if (targetIsOverflow || (targetIsConflict && !sourceIsOverflow)) {
                                copyMapMetadata(mergeTarget, widened)
                            }
                            made(widened)
                            recordWidened(mergeTarget, widened, copyState)
                            onTargetWidened(mergeTarget, widened)
                            frame.mergeTarget = widened
                            if (frame.preExistingUniqueStringKeys == null) {
                                frame.preExistingUniqueStringKeys =
                                    buildUniquePreExistingStringKeys(
                                        widened,
                                        liveSourceMap,
                                        remainingKeys,
                                    )
                            }
                            continue
                        }

                        if (contains) {
                            val targetKey =
                                if (mergeTarget is SortedMap<*, *>) matchedSortedKey
                                else effectiveKey
                            val childTarget = mergeTarget[targetKey]
                            frame.hasPendingWriteKey = true
                            frame.pendingWriteKey = targetKey
                            stack.add(
                                MergeFrame(
                                    target = childTarget,
                                    source = entryValue,
                                    options = frame.options,
                                    onResult = { value ->
                                        val writeKey = frame.pendingWriteKey
                                        frame.hasPendingWriteKey = false
                                        frame.pendingWriteKey = null
                                        @Suppress("UNCHECKED_CAST")
                                        val activeTarget =
                                            resolveReplacement(frame.mergeTarget!!, copyState)
                                                as MutableMap<Any?, Any?>
                                        frame.mergeTarget = activeTarget
                                        activeTarget[writeKey] = value
                                        recordWrittenKey(activeTarget, writeKey)
                                        val activeSource =
                                            frame.sourceMap?.let {
                                                resolveReplacement(it, copyState) as Map<*, *>
                                            }
                                        applyPostKeyMetadata(
                                            activeTarget,
                                            activeSource,
                                            key,
                                            writeKey,
                                        )
                                    },
                                ),
                            )
                            continue
                        }

                        applyPostKeyMetadata(mergeTarget, liveSourceMap, key, effectiveKey)
                        continue
                    }

                    if (liveSourceMap != null && isOverflow(liveSourceMap)) {
                        inheritOverflowIndex(mergeTarget, getOverflowMaxIndex(liveSourceMap)!!)
                    }
                    // An overflow map that absorbed an object is an object past the limit now.
                    if (sourceKeys.isNotEmpty() && isOverflow(mergeTarget)) {
                        markNamedOverflow(mergeTarget)
                    }

                    finishFrame(frame, mergeTarget)
                    continue
                }

                MergePhase.OVERFLOW_ITER -> {
                    val target = frame.overflowTarget!!
                    val entries = frame.overflowEntries!!
                    if (frame.overflowIndex >= entries.size) {
                        finishFrame(frame, target)
                        continue
                    }

                    val (key, item) = entries[frame.overflowIndex++]
                    if (target.containsKey(key)) {
                        val targetItem = resolveReplacement(target[key], copyState)
                        if (isObjectLike(targetItem) && isObjectLike(item)) {
                            stack.add(
                                MergeFrame(
                                    target = targetItem,
                                    source = item,
                                    options = frame.options,
                                    onResult = { value -> target[key] = value },
                                ),
                            )
                        } else {
                            // Any other value at a taken index goes after the highest one.
                            val (next, nextStr) =
                                nextFreeIndex(target, getOverflowMaxIndex(target)!!, null)
                            target[nextStr] = item
                            target.maxIndex = next
                            if (next > MAX_SAFE_ARRAY_INDEX) {
                                recordGeneratedOverflowKey(target, next, nextStr)
                            }
                        }
                    } else {
                        target[key] = item
                        val sourceMap = frame.source as? Map<*, *>
                        val index =
                            if (sourceMap == null) parseCanonicalIndex(key)
                            else overflowIndex(sourceMap, key)
                        if (index == null) {
                            target.named = true
                        } else {
                            if (index > target.maxIndex) target.maxIndex = index
                            if (index > MAX_SAFE_ARRAY_INDEX)
                                recordGeneratedOverflowKey(target, index, key)
                        }
                    }
                    continue
                }

                MergePhase.LIST_ITER -> {
                    val sourceList = frame.sourceList!!
                    var targetList = frame.targetList!!

                    if (frame.listIndex >= frame.sourceListLength) {
                        // The scan for the limit, or the copy into a set or map. A sparse
                        // list knows how many values it holds, so it is only read to copy it.
                        if (
                            !frame.countedTarget &&
                                (frame.targetIsSet ||
                                    frame.sawUndefined ||
                                    (targetList.size > frame.options.listLimit &&
                                        (targetList !is SparseList ||
                                            targetList.occupied > frame.options.listLimit)))
                        ) {
                            budget?.spend(targetList)
                        }
                        if (!frame.options.parseLists && frame.sawUndefined) {
                            val normalized = made(LinkedHashMap<String, Any?>())
                            targetList.forEachDefined { i, v -> normalized[i.toString()] = v }
                            finishFrame(frame, normalized)
                            continue
                        }

                        val merged: Any =
                            if (frame.targetIsSet) {
                                copyState?.mergeSet(targetList) ?: targetList.toSet()
                            } else if (
                                targetList.size > frame.options.listLimit &&
                                    countDefined(targetList) > frame.options.listLimit
                            ) {
                                if (frame.options.throwOnLimitExceeded) {
                                    throw listLimitExceeded(frame.options.listLimit)
                                }
                                made(listToOverflowMap(targetList))
                            } else {
                                targetList
                            }
                        finishFrame(frame, merged)
                        continue
                    }

                    val pos = frame.listIndex++
                    val idx = frame.sourceListIndices?.get(pos) ?: pos
                    val item = resolveReplacement(sourceList[idx], copyState)
                    if (item is Undefined) {
                        continue
                    }

                    if (idx < targetList.size && targetList[idx] !is Undefined) {
                        val childTarget = targetList[idx]
                        if (isObjectLike(childTarget) && isObjectLike(item)) {
                            stack.add(
                                MergeFrame(
                                    target = childTarget,
                                    source = item,
                                    options = frame.options,
                                    onResult = { value -> frame.targetList!![idx] = value },
                                ),
                            )
                            continue
                        }

                        if (targetList.size == Int.MAX_VALUE) {
                            if (frame.options.throwOnLimitExceeded) {
                                throw listLimitExceeded(frame.options.listLimit)
                            }
                            val overflow = made(listToOverflowMap(targetList))
                            val nextIndex = targetList.size.toLong()
                            overflow[nextIndex.toString()] = item
                            overflow.maxIndex = nextIndex
                            val remaining = ArrayList<Pair<String, Any?>>()
                            while (frame.listIndex < frame.sourceListLength) {
                                val nextPos = frame.listIndex++
                                val nextIdx = frame.sourceListIndices?.get(nextPos) ?: nextPos
                                val nextItem = resolveReplacement(sourceList[nextIdx], copyState)
                                if (nextItem !is Undefined) {
                                    remaining.add(nextIdx.toString() to nextItem)
                                }
                            }
                            if (remaining.isEmpty()) {
                                finishFrame(frame, overflow)
                            } else {
                                frame.overflowTarget = overflow
                                frame.overflowEntries = remaining
                                frame.overflowIndex = 0
                                frame.phase = MergePhase.OVERFLOW_ITER
                            }
                            continue
                        }
                        targetList.add(item)
                        continue
                    }

                    if (targetList is SparseList) {
                        targetList.write(idx, item)
                        continue
                    }
                    // Sets have encounter order but no empty positions.
                    if (frame.targetIsSet && idx >= targetList.size) {
                        targetList.add(item)
                        continue
                    }
                    // Keep wide gaps (or strided writes past MAX_DENSE_GAP) sparse so structured
                    // input lists stay linear in occupied entries while retaining identity via
                    // origin.
                    if (
                        !frame.targetIsSet &&
                            isOwned(targetList) &&
                            (idx - targetList.size > MAX_DENSE_GAP ||
                                (idx > targetList.size && targetList.size >= MAX_DENSE_GAP))
                    ) {
                        val oldList = targetList
                        if (!frame.countedTarget) {
                            budget?.spend(oldList)
                            frame.countedTarget = true
                        }
                        val isInputCopy = copyState != null && oldList in copyState.copiedContainers
                        val sparse =
                            SparseList(
                                    origin = if (isInputCopy) oldList else null,
                                    isConflict = oldList is ConflictList,
                                )
                                .apply {
                                    oldList.forEachDefined(::write)
                                    if (oldList.size > size) extendLength(oldList.size)
                                }
                        owned?.add(sparse)
                        if (isInputCopy) {
                            copyState.copiedContainers.add(sparse)
                            copyState.widenedReplacements[oldList] = sparse
                            onListPromoted(oldList, sparse)
                        }
                        targetList = sparse
                        frame.targetList = sparse
                        sparse.write(idx, item)
                        continue
                    }
                    if (idx > targetList.size) copyState?.paddedLists?.add(targetList)
                    while (targetList.size <= idx) {
                        targetList.add(Undefined.Companion())
                    }
                    targetList[idx] = item
                    continue
                }
            }
        }

        return result
    }

    /**
     * A Kotlin representation of the deprecated JavaScript escape function
     * https://developer.mozilla.org/en-US/docs/web/javascript/reference/global_objects/escape
     */
    @Deprecated("Use URLEncoder.encode instead")
    fun escape(str: String, format: Format = Format.RFC3986): String {
        val buffer = StringBuilder()

        for (i in str.indices) {
            val c = str[i].code

            // These 69 characters are safe for escaping
            // ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@*_+-./
            if (
                (c in 0x30..0x39) || // 0-9
                    (c in 0x41..0x5A) || // A-Z
                    (c in 0x61..0x7A) || // a-z
                    c == 0x40 || // @
                    c == 0x2A || // *
                    c == 0x5F || // _
                    c == 0x2D || // -
                    c == 0x2B || // +
                    c == 0x2E || // .
                    c == 0x2F || // /
                    (format == Format.RFC1738 && (c == 0x28 || c == 0x29)) // ( )
            ) {
                buffer.append(str[i])
                continue
            }

            if (c < 256) {
                buffer.append('%')
                buffer.append(c.toString(16).padStart(2, '0').uppercase())
                continue
            }

            buffer.append("%u")
            buffer.append(c.toString(16).padStart(4, '0').uppercase())
        }

        return buffer.toString()
    }

    /**
     * A Kotlin representation of the deprecated JavaScript unescape function
     * https://developer.mozilla.org/en-US/docs/web/javascript/reference/global_objects/unescape
     */
    @Deprecated("Use URLDecoder.decode instead")
    fun unescape(str: String): String = unescapeFrom(str, 0, StringBuilder(str.length))

    private tailrec fun unescapeFrom(str: String, i: Int, buffer: StringBuilder): String {
        if (i >= str.length) return buffer.toString()

        if (str[i] == '%') {
            val unicode = str.getOrNull(i + 1) == 'u'
            val end = i + if (unicode) 6 else 3 // "%uXXXX" or "%XX"
            // Truncated or non-hex escapes leave '%' as a literal.
            val code =
                if (end <= str.length) {
                    str.substring(if (unicode) i + 2 else i + 1, end).toIntOrNull(16)
                } else null
            if (code != null) {
                buffer.append(code.toChar())
                return unescapeFrom(str, end, buffer)
            }
        }

        buffer.append(str[i])
        return unescapeFrom(str, i + 1, buffer)
    }

    /** The maximum length of a segment to encode in a single pass. */
    private const val SEGMENT_LIMIT = 1024

    /** Decode raw bytes to a String using the supplied charset, replacing malformed input. */
    private fun decodeBytes(bytes: ByteArray, charset: Charset): String =
        if (charset == StandardCharsets.UTF_8) {
            val decoder =
                charset
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } else {
            String(bytes, charset)
        }

    /** Extract bytes from a ByteBuffer without mutating its position. */
    private fun byteBufferToArray(buffer: ByteBuffer): ByteArray {
        val dup = buffer.duplicate()
        val out = ByteArray(dup.remaining())
        dup.get(out)
        return out
    }

    /** Coerce ByteArray/ByteBuffer to String using the supplied charset; null otherwise. */
    internal fun bytesToString(value: Any?, charset: Charset): String? =
        when (value) {
            is ByteArray -> decodeBytes(value, charset)
            is ByteBuffer -> decodeBytes(byteBufferToArray(value), charset)
            else -> null
        }

    /**
     * ISO-8859-1 percent-encoding, like the JavaScript `escape` that Node `qs` builds on: ASCII
     * letters, digits and `@*_-./` stay, `+` becomes `%2B` (a literal `+` decodes back to a space),
     * and every other Latin-1 character becomes `%XX`. Parentheses are always encoded, in every
     * [Format]. A character outside Latin-1 becomes one numeric entity per code point, the way
     * browsers write it (`&#128512;` for a surrogate pair), and a lone surrogate becomes U+FFFD.
     */
    private fun encodeLatin1(str: String): String {
        val out = StringBuilder(str.length + 16)
        var i = 0
        while (i < str.length) {
            val ch = str[i]
            val c = ch.code
            when {
                c == 0x2B -> out.append("%2B")
                (c in 0x30..0x39) ||
                    (c in 0x41..0x5A) ||
                    (c in 0x61..0x7A) ||
                    c == 0x40 || // @
                    c == 0x2A || // *
                    c == 0x5F || // _
                    c == 0x2D || // -
                    c == 0x2E || // .
                    c == 0x2F -> out.append(ch) // /
                c < 0x100 -> out.append(HexTable[c])
                else -> {
                    var codePoint = c
                    if (ch.isHighSurrogate() && i + 1 < str.length && str[i + 1].isLowSurrogate()) {
                        codePoint = Character.toCodePoint(ch, str[i + 1])
                        i++
                    } else if (ch.isSurrogate()) {
                        codePoint = 0xFFFD
                    }
                    out.append("%26%23").append(codePoint).append("%3B")
                }
            }
            i++
        }
        return out.toString()
    }

    /** Whether [encode] writes the code unit [c] as it is. */
    private fun keptAsIs(c: Int, format: Format): Boolean =
        when (c) {
            0x2D, // -
            0x2E, // .
            0x5F, // _
            in 0x30..0x39, // 0-9
            in 0x41..0x5A, // A-Z
            in 0x61..0x7A -> true // a-z
            0x7E -> format != Format.WHATWG // ~
            0x2A -> format == Format.WHATWG // *
            0x28,
            0x29 -> format == Format.RFC1738 // ( )
            else -> false
        }

    /**
     * Encodes a value into a URL-encoded string.
     *
     * @param value The value to encode.
     * @param charset The character set to use for encoding. Defaults to UTF-8.
     * @param format The encoding format to use. Defaults to RFC 3986.
     * @return The encoded string.
     */
    fun encode(
        value: Any?,
        charset: Charset? = StandardCharsets.UTF_8,
        format: Format? = Format.RFC3986,
    ): String {
        val charset = charset ?: StandardCharsets.UTF_8
        val format = format ?: Format.RFC3986

        // These cannot be encoded; a Path is written as its text
        if ((value is Iterable<*> && !isPath(value)) || value is Map<*, *> || value is Undefined) {
            return ""
        }

        val str =
            when (value) {
                is ByteBuffer -> bytesToString(value, charset)
                is ByteArray -> bytesToString(value, charset)
                null -> null
                else -> JsNumber.toJsString(value)
            }

        if (str.isNullOrEmpty()) {
            return ""
        }

        if (charset == StandardCharsets.ISO_8859_1) {
            return encodeLatin1(str)
        }

        // Most strings need no escapes, and are returned as they are.
        var kept = 0
        while (kept < str.length && keptAsIs(str[kept].code, format)) kept++
        if (kept == str.length) return str

        val buffer = StringBuilder().append(str, 0, kept)

        var j = kept
        while (j < str.length) {
            var end = minOf(j + SEGMENT_LIMIT, str.length)
            if (end < str.length) {
                val last = str[end - 1]
                val next = str[end]
                // Avoid splitting a surrogate pair across segment boundaries.
                if (last in '\uD800'..'\uDBFF' && next in '\uDC00'..'\uDFFF') {
                    end -= 1 // keep surrogate pair together
                }
            }
            val segment = str.substring(j, end)

            var i = 0
            while (i < segment.length) {
                val c = segment[i].code

                if (keptAsIs(c, format)) {
                    buffer.append(segment[i])
                    i++
                    continue
                }

                when {
                    c < 0x80 -> { // ASCII
                        buffer.append(HexTable[c])
                        i++
                        continue
                    }

                    c < 0x800 -> { // 2 bytes
                        buffer.append(HexTable[0xC0 or (c shr 6)])
                        buffer.append(HexTable[0x80 or (c and 0x3F)])
                        i++
                        continue
                    }

                    c in 0xD800..0xDBFF -> { // high surrogate
                        if (i + 1 < segment.length) {
                            val nextC = segment[i + 1].code
                            if (nextC in 0xDC00..0xDFFF) {
                                val codePoint =
                                    0x10000 + (((c - 0xD800) shl 10) or (nextC - 0xDC00))
                                buffer.append(HexTable[0xF0 or (codePoint shr 18)])
                                buffer.append(HexTable[0x80 or ((codePoint shr 12) and 0x3F)])
                                buffer.append(HexTable[0x80 or ((codePoint shr 6) and 0x3F)])
                                buffer.append(HexTable[0x80 or (codePoint and 0x3F)])
                                i += 2
                                continue
                            }
                        }
                        // Lone high surrogate: emit U+FFFD replacement bytes without consuming
                        // the next code unit (matching URLSearchParams and TextEncoder).
                        buffer.append("%EF%BF%BD")
                        i++
                        continue
                    }

                    c in 0xDC00..0xDFFF -> { // lone low surrogate
                        buffer.append("%EF%BF%BD")
                        i++
                        continue
                    }

                    else -> { // 3 bytes
                        buffer.append(HexTable[0xE0 or (c shr 12)])
                        buffer.append(HexTable[0x80 or ((c shr 6) and 0x3F)])
                        buffer.append(HexTable[0x80 or (c and 0x3F)])
                        i++
                        continue
                    }
                }
            }

            j = end
        }

        return buffer.toString()
    }

    /**
     * Decodes a URL-encoded string into its original form.
     *
     * @param str The URL-encoded string to decode.
     * @param charset The character set to use for decoding. Defaults to UTF-8.
     * @return The decoded string, or null if the input is null.
     */
    fun decode(str: String?, charset: Charset? = StandardCharsets.UTF_8): String? {
        if (str == null) return null

        // With no '%' there is no escape to expand in either charset, so only '+' -> ' ' remains.
        if (str.indexOf('%') == -1) {
            return if (str.indexOf('+') == -1) str else str.replace('+', ' ')
        }

        val strWithoutPlus = str.replace('+', ' ')

        if (charset == StandardCharsets.ISO_8859_1) {
            return try {
                @Suppress("DEPRECATION")
                strWithoutPlus.replace(Regex("%[0-9a-f]{2}", RegexOption.IGNORE_CASE)) { match ->
                    unescape(match.value)
                }
            } catch (_: Exception) {
                strWithoutPlus
            }
        }

        return try {
            URLDecoder.decode(strWithoutPlus, charset?.name() ?: StandardCharsets.UTF_8.name())
        } catch (_: Exception) {
            strWithoutPlus
        }
    }

    /**
     * Compact a nested Map or List structure by removing all Undefined values. This function
     * traverses the structure and removes any Undefined values, ensuring that the structure remains
     * intact.
     *
     * @param root The root of the Map or List structure to compact.
     * @param allowSparseLists If true, allows sparse Lists (i.e., Lists with Undefined values). If
     *   false, removes all Undefined values from Lists.
     * @return The compacted Map or List structure.
     */
    fun compact(
        root: MutableMap<String, Any?>,
        allowSparseLists: Boolean = false,
        copyState: CopyState? = null,
    ): MutableMap<String, Any?> {
        val hasReplacements = copyState != null && copyState.widenedReplacements.isNotEmpty()
        val materializedSparse = IdentityHashMap<Any, MutableList<Any?>>()
        val stack = ArrayDeque<Any>()
        stack.add(root)

        // Identity-based visited set to prevent cycles
        val visited: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())

        visited.add(root)
        if (hasReplacements) {
            for (replacement in copyState.widenedReplacements.values) {
                if (replacement is SparseList) {
                    val dense = materializeSlots(replacement, allowSparseLists, materializedSparse)
                    if (dense != null && visited.add(dense)) stack.add(dense)
                }
            }
        }
        if (copyState?.mergedSetOwner != null) {
            for (list in copyState.paddedLists) {
                val resolved =
                    materializeSlots(
                        resolveReplacement(list, copyState),
                        allowSparseLists,
                        materializedSparse,
                    )
                if (resolved != null && visited.add(resolved)) stack.add(resolved)
            }
        }

        while (stack.isNotEmpty()) {
            when (val node = stack.removeLast()) {
                is MutableMap<*, *> -> {
                    @Suppress("UNCHECKED_CAST") val m = node as MutableMap<Any?, Any?>
                    val it = m.entries.iterator()
                    while (it.hasNext()) {
                        val e = it.next()
                        var v = e.value
                        if (hasReplacements) {
                            val resolved = resolveReplacement(v, copyState)
                            if (resolved !== v) {
                                e.setValue(resolved)
                                v = resolved
                            }
                        }
                        if (v is SingleSlotList || v is SparseList) {
                            v = materializeSlots(v, allowSparseLists, materializedSparse)
                            e.setValue(v)
                        }
                        when (v) {
                            is Undefined -> {
                                val removedKey = e.key
                                it.remove()
                                invalidateCompactedGeneratedKey(m, removedKey)
                            }

                            is MutableMap<*, *> -> {
                                if (visited.add(v)) {
                                    stack.add(v)
                                }
                            }

                            is MutableList<*> -> {
                                if (visited.add(v)) {
                                    stack.add(v)
                                }
                            }
                        }
                    }
                }

                is MutableList<*> -> {
                    @Suppress("UNCHECKED_CAST") val list = node as MutableList<Any?>
                    val it = list.listIterator()
                    var hasHoles = false
                    while (it.hasNext()) {
                        var v = it.next()
                        if (hasReplacements) {
                            val resolved = resolveReplacement(v, copyState)
                            if (resolved !== v) {
                                it.set(resolved)
                                v = resolved
                            }
                        }
                        if (v is SingleSlotList || v is SparseList) {
                            v = materializeSlots(v, allowSparseLists, materializedSparse)
                            it.set(v)
                        }
                        when (v) {
                            // removing one at a time would shift the tail for every hole
                            is Undefined -> if (allowSparseLists) it.set(null) else hasHoles = true

                            is MutableMap<*, *> -> {
                                if (visited.add(v)) {
                                    stack.add(v)
                                }
                            }

                            is MutableList<*> -> {
                                if (visited.add(v)) {
                                    stack.add(v)
                                }
                            }
                        }
                    }
                    if (hasHoles) list.removeAll { it is Undefined }
                }
            }
        }
        if (copyState?.mergedSetOwner != null)
            SetMemberGraph(copyState, allowSparseLists, materializedSparse).visit(root)
        return root
    }

    private fun materializeSlots(
        value: Any?,
        allowSparseLists: Boolean,
        materializedSparse: IdentityHashMap<Any, MutableList<Any?>>? = null,
    ): Any? =
        when (value) {
            is SingleSlotList ->
                if (materializedSparse != null) {
                    materializedSparse.getOrPut(value) { value.materialize(allowSparseLists) }
                } else {
                    value.materialize(allowSparseLists)
                }
            is SparseList ->
                if (materializedSparse != null) {
                    materializedSparse.getOrPut(value) { value.materialize(allowSparseLists) }
                } else {
                    value.materialize(allowSparseLists)
                }
            else -> value
        }

    private enum class SetMemberVisit {
        ACTIVE,
        ACYCLIC,
        CYCLIC,
    }

    private class SetMemberFrame(val node: Any, val children: Iterator<Any?>) {
        var reachesCycle = false
        val isMap = node is Map<*, *>
        var countNext = true
    }

    private class SetMemberGraph(
        private val copyState: CopyState? = null,
        private val allowSparseLists: Boolean = false,
        private val materializedSparse: IdentityHashMap<Any, MutableList<Any?>>? = null,
    ) {
        // Materialize only parser-created slots, before hashing the final members. Borrowed
        // sets and their members need no rebuilding, even for very deep or cyclic graphs.
        private fun resolveMember(value: Any?): Any? {
            val resolved = resolveReplacement(value, copyState)
            return if (owner != null) {
                materializeSlots(resolved, allowSparseLists, materializedSparse)
            } else {
                resolved
            }
        }

        private val visits = IdentityHashMap<Any, SetMemberVisit>()
        private val owner = copyState?.mergedSetOwner
        // A node is final once visited, so a container in many sets is hashed once.
        private val hashes by
            lazy(LazyThreadSafetyMode.NONE) { SetContentHashes(copyState?.budget) }

        fun reachesCycle(value: Any?): Boolean = visits[value] == SetMemberVisit.CYCLIC

        private fun children(node: Any): Iterator<Any?>? =
            when (node) {
                // Only detached maps are replacement keys. An edge that needs writeback was
                // copied or created during this decode, even if its parent was made by merging.
                is Map<*, *> -> sequence {
                        for (entry in node.entries) {
                            val original = entry.value
                            val resolved = resolveMember(original)
                            if (resolved !== original) {
                                @Suppress("UNCHECKED_CAST")
                                (entry as MutableMap.MutableEntry<Any?, Any?>).setValue(resolved)
                            }
                            yield(entry.key)
                            yield(resolved)
                        }
                    }
                        .iterator()
                is SingleSlotList ->
                    if (node.element is Undefined) emptySequence<Any?>().iterator()
                    else sequenceOf(resolveMember(node.element)).iterator()
                is SparseList -> sequence {
                        for (index in node.definedIndices()) {
                            yield(resolveMember(node[index]))
                        }
                    }
                        .iterator()
                is List<*> -> sequence {
                        val iterator = node.listIterator()
                        while (iterator.hasNext()) {
                            val original = iterator.next()
                            val resolved = resolveMember(original)
                            if (resolved !== original) {
                                @Suppress("UNCHECKED_CAST")
                                (iterator as MutableListIterator<Any?>).set(resolved)
                            }
                            yield(resolved)
                        }
                    }
                        .iterator()
                is MergedSet -> {
                    if (node.owner === owner) {
                        node.candidates.replaceAll { resolveMember(it) }
                    }
                    node.mergeCandidates().iterator()
                }
                is Set<*> -> node.iterator()
                else -> null
            }

        /** Walks what [root] holds and tells how many entries that read. */
        fun visit(root: Any?): Int {
            val stack = ArrayDeque<SetMemberFrame>()
            var read = 0

            fun enter(value: Any?) {
                val node = resolveMember(value) ?: return
                if (visits[node] == null) {
                    val children = children(node) ?: return
                    visits[node] = SetMemberVisit.ACTIVE
                    stack.addLast(SetMemberFrame(node, children))
                } else if (visits[node] != SetMemberVisit.ACYCLIC) {
                    visits[node] = SetMemberVisit.CYCLIC
                    stack.lastOrNull()?.reachesCycle = true
                }
            }

            enter(root)
            while (stack.isNotEmpty()) {
                val frame = stack.last()
                if (frame.children.hasNext()) {
                    if (!frame.isMap || frame.countNext) read++
                    if (frame.isMap) frame.countNext = !frame.countNext
                    enter(frame.children.next())
                } else {
                    stack.removeLast()
                    val node = frame.node
                    if (frame.reachesCycle) {
                        visits[node] = SetMemberVisit.CYCLIC
                        stack.lastOrNull()?.reachesCycle = true
                    } else {
                        visits[node] = SetMemberVisit.ACYCLIC
                    }
                    if (node is MergedSet && node.owner === owner) {
                        node.finalizeMembers(hashes, ::reachesCycle)
                    }
                }
            }
            return read
        }
    }

    private fun invalidateCompactedGeneratedKey(map: MutableMap<Any?, Any?>, key: Any?) {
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

    /**
     * Native `LinkedHashMap` tracking standard maps that exceeded [DecodeOptions.listLimit].
     * Nonstandard maps (`IdentityHashMap`, `HybridIdentityMap`, `TreeMap`) are returned unwrapped
     * and tracked in [overflowMetaTable] instead.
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
     * Checks if the given object is an overflow map (either standard [OverflowMap] or an unwrapped
     * nonstandard map tracked in [overflowMetaTable]).
     *
     * @param value The object to check.
     * @return True if the object is an overflow map, false otherwise.
     */
    fun isOverflow(value: Any?): Boolean =
        (value is OverflowMap && value.maxIndex >= -1L) ||
            (value is Map<*, *> && overflowMetaTable[value] != null)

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
            for ((key, value) in target) {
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
     * Preflights every surviving target key and planned append key against a [SortedMap]'s
     * comparator before mutating [target], returning `false` when distinct spellings coalesce or
     * when the comparator rejects a key with a type or null error.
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
            for ((i, entry) in entries.withIndex()) {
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
     * Appends the entries of the overflow map [source] to [target] after [offset], keeping each
     * entry's position relative to the others, and records the new highest index.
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
            for ((key, value) in target) widened[key] = value
            copyMapMetadata(target, widened)
            result = widened
        }

        for ((i, slot) in displaced.withIndex()) {
            result.remove(slot.key)
            invalidateCompactedGeneratedKey(result, slot.key)
            val destStr = relocatedKeys[i]!!
            result = putAppendEntry(result, destStr, slot.value, isOverflow = true)
            recordGeneratedOverflowKey(result, relocatedIndices[i], destStr)
        }
        for ((i, entry) in entries.withIndex()) {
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
    fun combine(a: Any?, b: Any?, limit: Int, throwOnLimitExceeded: Boolean = false): Any {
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
            val items: Iterable<Any?> = if (b is Iterable<*>) b else listOf(b)
            for (value in items) {
                val (next, nextStr) = nextFreeIndex(targetMap, curMax, exactKeys)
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
     * [combine] for a list the caller itself built with [combine]: appends `b` to it, so that a run
     * of duplicate keys does not copy the list each time. Returns `false`, leaving the list as it
     * was, when the result would not be that same list (it is not a list, `b` is an overflow map,
     * or the limit would be exceeded).
     */
    fun appendInPlace(a: Any?, b: Any?, limit: Int): Boolean {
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
     * Combines two objects into a list. If either object is an Iterable, its elements are added to
     * the list. If either object is a primitive, it is added as a single element.
     *
     * @param a The first object to combine.
     * @param b The second object to combine.
     * @return A list containing the combined elements.
     */
    fun <T> combine(a: Any?, b: Any?): List<T> {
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

    /**
     * Applies a function to a value or each element in an Iterable. If the value is an Iterable,
     * the function is applied to each element. If the value is a single item, the function is
     * applied directly.
     *
     * @param value The value or Iterable to apply the function to.
     * @param fn The function to apply.
     * @return The result of applying the function, or null if the input is null.
     */
    fun <T> apply(value: Any?, fn: (T) -> T): Any? =
        when (value) {
            is Iterable<*> -> {
                @Suppress("UNCHECKED_CAST") (value as Iterable<T>).map(fn)
            }

            else -> {
                @Suppress("UNCHECKED_CAST") fn(value as T)
            }
        }

    /**
     * Checks if a value is a non-nullish primitive type. A non-nullish primitive is defined as a
     * String, Number, Boolean, Enum, Instant, LocalDateTime, or URI. If `skipNulls` is true, empty
     * Strings and URIs are also considered non-nullish.
     *
     * @param value The value to check.
     * @param skipNulls If true, empty Strings and URIs are not considered non-nullish.
     * @return True if the value is a non-nullish primitive, false otherwise.
     */
    fun isNonNullishPrimitive(value: Any?, skipNulls: Boolean = false): Boolean =
        when (value) {
            is String -> if (skipNulls) value.isNotEmpty() else true
            is Number,
            is Boolean,
            is Enum<*>,
            is Instant,
            is LocalDateTime -> true
            is URI -> if (skipNulls) value.toString().isNotEmpty() else true
            // a Path is one value, although it iterates over its names
            is Iterable<*> -> isPath(value)
            is Map<*, *>,
            is Undefined -> false
            null -> false
            // any other array is written item by item
            else -> value is ByteArray || !value.javaClass.isArray
        }

    /**
     * Checks if a value is empty. A value is considered empty if it is null, Undefined, an empty
     * String, an empty Iterable, or an empty Map.
     *
     * @param value The value to check.
     * @return True if the value is empty, false otherwise.
     */
    fun isEmpty(value: Any?): Boolean =
        when (value) {
            null,
            is Undefined -> true
            is String -> value.isEmpty()
            is Iterable<*> -> !value.iterator().hasNext()
            is Map<*, *> -> value.isEmpty()
            else -> false
        }

    /**
     * Interpret numeric entities in a string, converting them to their Unicode characters.
     *
     * Follows Node `qs` `6.17.2` (Decision A): a number above U+10FFFF, and a surrogate half that
     * is not part of a pair, decode to U+FFFD, as HTML does. Two entities that write a high and a
     * low surrogate (older ISO-8859-1 `stringify` output) combine into one code point. Digit runs
     * are parsed with a bound, so an entity with thousands of digits cannot overflow.
     *
     * @param str The input string potentially containing numeric entities.
     * @return A new string with numeric entities replaced by their corresponding characters.
     */
    fun interpretNumericEntities(str: String): String {
        if (str.length < 4) return str
        val first = str.indexOf("&#")
        if (first == -1) return str

        return interpretEntitiesFrom(str, 0, StringBuilder(str.length))
    }

    private const val MAX_UNICODE_CODE_POINT = 0x10FFFF
    private const val REPLACEMENT_CHARACTER = '\uFFFD'

    /** A decimal numeric entity at [start] (`&#digits;`): its bounded value and the end index. */
    private class NumericEntity(val value: Int, val end: Int)

    /**
     * Reads `&#digits;` at [i]. The value is `-1` when it is above U+10FFFF, however many digits it
     * has. Returns `null` when there is no entity at [i].
     */
    private fun numericEntityAt(str: String, i: Int): NumericEntity? {
        if (i + 2 >= str.length || str[i] != '&' || str[i + 1] != '#') return null
        val start = i + 2
        val end = digitsEnd(str, start)
        // Needs at least one ASCII digit and a terminating ';'.
        if (end == start || end >= str.length || str[end] != ';') return null
        return NumericEntity(digitsValue(str, start, end), end + 1)
    }

    private tailrec fun interpretEntitiesFrom(str: String, i: Int, sb: StringBuilder): String {
        val n = str.length
        if (i >= n) return sb.toString()

        val entity = if (str[i] == '&') numericEntityAt(str, i) else null
        if (entity == null) {
            sb.append(str[i])
            return interpretEntitiesFrom(str, i + 1, sb)
        }

        val code = entity.value
        var next = entity.end
        when {
            code < 0 -> sb.append(REPLACEMENT_CHARACTER)
            code > 0xFFFF -> sb.appendCodePoint(code)
            code in 0xD800..0xDFFF -> {
                // Older ISO-8859-1 `stringify` output wrote an astral character as two
                // surrogate-half entities. A lone surrogate half is not a character.
                val low = if (code <= 0xDBFF) numericEntityAt(str, next) else null
                if (low != null && low.value in 0xDC00..0xDFFF) {
                    sb.append(code.toChar()).append(low.value.toChar())
                    next = low.end
                } else {
                    sb.append(REPLACEMENT_CHARACTER)
                }
            }
            else -> sb.append(code.toChar())
        }
        return interpretEntitiesFrom(str, next, sb)
    }

    private tailrec fun digitsEnd(str: String, j: Int): Int =
        if (j < str.length && str[j] in '0'..'9') digitsEnd(str, j + 1) else j

    // Bounded ASCII decimal accumulation; short-circuits past 0x10FFFF before Int overflow.
    private tailrec fun digitsValue(str: String, from: Int, end: Int, acc: Int = 0): Int {
        if (from >= end) return acc
        val next = acc * 10 + (str[from] - '0')
        return if (next > MAX_UNICODE_CODE_POINT) -1 else digitsValue(str, from + 1, end, next)
    }
}
