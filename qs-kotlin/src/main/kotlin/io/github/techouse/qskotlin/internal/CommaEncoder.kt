package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.models.DateSerializer
import java.nio.charset.Charset
import java.time.Instant
import java.time.LocalDateTime
import java.util.Collections
import java.util.ConcurrentModificationException
import java.util.IdentityHashMap
import java.util.LinkedList
import kotlin.math.sqrt

// How much one comma-list preparation walks, counted as lists plus their elements, before it
// starts remembering lists. Up to here it only counts, so small input pays next to nothing.
// 2^10: small input stays unremembered, and a lower value no longer makes shared lists cheaper.
internal const val COMMA_REMEMBER_AFTER = 1 shl 10

// A list is remembered once it holds this much work outside the lists already remembered.
private const val REMEMBERED_WORK = 64

internal const val MIN_LINKED_LIST_BLOCK = 16

/**
 * A comma list whose elements were already encoded one by one and joined with a literal `,`. The
 * joined text is written as-is; only the key is still encoded.
 */
internal class CommaJoined(val text: String)

/** An array is unchanged when it comes back as itself or as its own view. */
private fun isUnchanged(serialized: Any?, item: Any?): Boolean =
    serialized === item || (serialized is ArrayView && serialized.array === item)

private open class JoinFrame(val source: List<*>) {
    var index = 0
    var copy: MutableList<Any?>? = null

    fun hasNext(): Boolean = index < source.size

    open fun next(callbackEpoch: Int): Any? = source[index]

    open fun accept(serialized: Any?, callbackEpoch: Int) {
        if (copy == null && !isUnchanged(serialized, source[index])) {
            copy = ArrayList<Any?>(source.size).apply { addAll(source.subList(0, index)) }
        }
        copy?.add(serialized)
        index++
    }
}

private class LinkedListJoinFrame(source: LinkedList<*>, initialEpoch: Int) : JoinFrame(source) {
    private var iterator: ListIterator<*> = source.listIterator()
    private var current: Any? = null
    private var epoch = initialEpoch

    private fun seekAndRead(): Any? {
        iterator = source.listIterator(index)
        return iterator.next()
    }

    override fun next(callbackEpoch: Int): Any? {
        val item =
            try {
                iterator.next()
            } catch (_: ConcurrentModificationException) {
                seekAndRead()
            }
        current = item
        epoch = callbackEpoch
        return item
    }

    override fun accept(serialized: Any?, callbackEpoch: Int) {
        if (copy == null) {
            val expected =
                if (epoch == callbackEpoch) current
                else {
                    if (index >= source.size) {
                        throw IndexOutOfBoundsException("Index: $index, Size: ${source.size}")
                    }
                    // A callback or custom child read may have replaced the current slot.
                    // Revisit its node locally and re-seek only after a structural edit.
                    try {
                        val _ = iterator.previous()
                        iterator.next()
                    } catch (_: ConcurrentModificationException) {
                        seekAndRead()
                    }
                }
            if (!isUnchanged(serialized, expected)) {
                copy = ArrayList<Any?>(source.size).apply { addAll(source.subList(0, index)) }
            }
        }
        copy?.add(serialized)
        current = null
        index++
    }
}

private val trustedJvmListClasses: Set<Class<*>> =
    LinkedHashSet<Class<*>>().apply {
        add(ArrayList::class.java)
        add(LinkedList::class.java)
        add(java.util.Arrays.asList<Any?>(null).javaClass)
        add(Collections.singletonList<Any?>(null).javaClass)
        add(Collections.emptyList<Any?>().javaClass)
        add(emptyList<Any?>().javaClass)
        add(ArrayView::class.java)
        try {
            listOf(
                    java.util.List.of<Any>(),
                    java.util.List.of<Any>(1),
                    java.util.List.of<Any>(1, 2),
                    java.util.List.of<Any>(1, 2, 3),
                )
                .map { it.javaClass }
                .filterTo(this, ::isJdkImmutableList)
        } catch (_: LinkageError) {
            // Android runtimes without JDK 9 List.of
        }
    }

/**
 * Android's D8 backports List.of for old releases as Collections.unmodifiableList, a wrapper that
 * can hide any user list, so its result is trusted only when it is the JDK's own class.
 */
internal fun isJdkImmutableList(type: Class<*>): Boolean =
    type.name.startsWith("java.util.ImmutableCollections$")

private fun isTrustedJvmList(list: List<*>): Boolean =
    list.javaClass == ArrayList::class.java ||
        list.javaClass == LinkedList::class.java ||
        list.javaClass in trustedJvmListClasses

/**
 * One comma-list preparation: serializes the dates inside the nested lists of one list value the
 * way the comma format joins them, copying a list only when one of its elements changed. It walks
 * with an explicit stack, so deep nesting does not overflow, and leaves a list that is already
 * being joined as it is.
 *
 * Walking every path to a shared list is exponential for lists like x = [x, x]. So once a
 * preparation has walked more than [COMMA_REMEMBER_AFTER], it remembers lists it has walked in full
 * and found nothing to change in, and does not walk them again. That is only sound while no user
 * code can run: before a date serializer is called, or a list that is not exactly one of
 * [trustedJvmListClasses] is read, everything is forgotten for the rest of the preparation.
 */
internal class CommaDateWalk(private val serializeDate: DateSerializer?, values: Iterable<*>) {
    private var callbackEpoch = 0

    private var remembering = values is List<*> && isTrustedJvmList(values)

    // By identity: a list being joined maps to true, a remembered one to false. There are
    // remembered ones only while remembering.
    private var lists: IdentityHashMap<Any, Boolean>? = null

    // The lists finished so far plus their elements, the part of that inside remembered lists,
    // and the back references met.
    private var work = 0L
    private var rememberedWork = 0L
    private var cycles = 0L

    // For each marked list, in stack order: the work not inside remembered lists and the number
    // of back references met, both as they were when it was entered. What work - rememberedWork
    // has grown by since then is the cost of reading the list again with those lists skipped.
    private var marks = LongArray(0)
    private var markTop = 0

    // One view per array, so that the walk knows an array by identity like a list.
    private var views: IdentityHashMap<Any, ArrayView>? = null

    fun serialize(value: Any?): Any? {
        val item = viewed(value)
        if (item !is List<*>) return leaf(item)
        if (!isTrustedJvmList(item)) forget()
        else if (lists?.get(item) == false || takenPlain(item)) return item
        return walk(item)
    }

    /** [value] itself, or its view if it is an array that is written like a list. */
    private fun viewed(value: Any?): Any? {
        if (!isItemArray(value)) return value
        val cache = views ?: IdentityHashMap<Any, ArrayView>().also { views = it }
        return cache.getOrPut(value!!) { ArrayView.of(value)!! }
    }

    /**
     * Takes [list], of a trusted class, as finished if nothing in it is a list, an array or a date.
     * Such a list needs no frame: reading it runs no user code, and nothing in it can change.
     */
    private fun takenPlain(list: List<*>): Boolean {
        val own = list.size + 1
        val long = own >= REMEMBERED_WORK
        // A long list that is being joined, or was remembered, is not read again here.
        if (long && lists?.containsKey(list) == true) return false
        for (item in list) {
            if (item is List<*> || item is LocalDateTime || item is Instant || isItemArray(item)) {
                return false
            }
        }
        if (long && remembering && work > COMMA_REMEMBER_AFTER) {
            val remembered = lists ?: IdentityHashMap<Any, Boolean>().also { lists = it }
            remembered[list] = false
            rememberedWork += own
        }
        work += own
        return true
    }

    private fun walk(value: List<*>): Any {
        val joining = lists ?: IdentityHashMap<Any, Boolean>().also { lists = it }
        // The frames above the one being read.
        val parents = ArrayDeque<JoinFrame>()
        var frame = createFrame(value)
        joining[value] = true
        markIfRemembering()
        while (true) {
            // Read elements until one is a list to walk.
            var child: List<*>? = null
            while (child == null && frame.hasNext()) {
                val item = viewed(frame.next(callbackEpoch))
                when {
                    item !is List<*> -> frame.accept(leaf(item), callbackEpoch)
                    isTrustedJvmList(item) && takenPlain(item) -> frame.accept(item, callbackEpoch)
                    enter(joining, item) -> child = item
                    else -> frame.accept(item, callbackEpoch)
                }
            }
            if (child != null) {
                if (!isTrustedJvmList(child)) {
                    callbackEpoch++
                    forget()
                }
                val next = createFrame(child)
                parents.add(frame)
                frame = next
                markIfRemembering()
                continue
            }
            work += frame.index + 1
            // Lists entered before remembering began have no mark; they lie below the others.
            var clean = false
            if (markTop > 0) {
                markTop -= 2
                clean = isClean(frame, marks[markTop], marks[markTop + 1])
            }
            if (clean) joining[frame.source] = false else joining.remove(frame.source)
            val result: Any = frame.copy ?: frame.source
            frame = parents.removeLastOrNull() ?: return result
            frame.accept(result, callbackEpoch)
        }
    }

    /**
     * Enters [list] in [joining], unless it is to be taken as it is: it is already being joined, or
     * it is remembered.
     */
    private fun enter(joining: IdentityHashMap<Any, Boolean>, list: List<*>): Boolean {
        val active = joining.put(list, true) ?: return true
        if (active) {
            // What a list holding a cycle contains depends on the lists around it.
            cycles++
        } else {
            // Remembered. forget() drops these entries, so this one still holds.
            joining[list] = false
        }
        return false
    }

    private fun leaf(item: Any?): Any? =
        when (item) {
            is Instant -> item.toString()
            is LocalDateTime -> {
                if (serializeDate != null) forget()
                // A Java serializer can return null despite the declared type.
                val serialized = serializeDate?.invoke(item)
                if (serializeDate != null) callbackEpoch++
                serialized ?: item.toString()
            }
            else -> item
        }

    private fun createFrame(list: List<*>): JoinFrame =
        // Unknown lists can mutate during a read or throw from their own iterator.
        // Keep their live indexed reads and the post-child identity check.
        if (list is LinkedList<*> && list.javaClass == LinkedList::class.java) {
            LinkedListJoinFrame(list, callbackEpoch)
        } else {
            JoinFrame(list)
        }

    /** Marks the list just entered, if it may be remembered when it is finished. */
    private fun markIfRemembering() {
        if (work <= COMMA_REMEMBER_AFTER || !remembering) return
        if (markTop == marks.size) marks = marks.copyOf(maxOf(16, markTop * 2))
        marks[markTop++] = work - rememberedWork
        marks[markTop++] = cycles
    }

    /** Whether the list just finished is one to remember. */
    private fun isClean(frame: JoinFrame, workAtEntry: Long, cyclesAtEntry: Long): Boolean {
        if (
            !remembering ||
                frame.copy != null ||
                cycles != cyclesAtEntry ||
                work - rememberedWork - workAtEntry < REMEMBERED_WORK
        ) {
            return false
        }
        rememberedWork = work - workAtEntry
        return true
    }

    /** Stops remembering for good, and releases the lists remembered so far at once. */
    private fun forget() {
        if (!remembering) return
        remembering = false
        // The lists being joined stay: a back reference to one of them must still be met.
        lists?.values?.removeAll { !it }
    }
}

/**
 * Whether [values] is a list holding only strings and nulls: there is nothing to serialize in it,
 * and with the library's own encoder reading it again runs no user code.
 */
internal fun isPlainText(values: Iterable<*>): Boolean {
    if (values !is List<*> || !isTrustedJvmList(values)) return false
    for (value in values) {
        if (value != null && value !is String) return false
    }
    return true
}

/** The remembered lists live only as long as this call, also when it throws. */
internal fun serializeJoinedList(
    values: Iterable<*>,
    serializeDate: DateSerializer?,
): List<Any?> {
    val walk = CommaDateWalk(serializeDate, values)
    return values.map { walk.serialize(it) }
}

private class TextFrame(val container: Any, val items: Iterator<*>) {
    var first = true
    var entry: Map.Entry<*, *>? = null
}

// Kotlin collection text for the default comma encoder. Keep the active path by identity
// so shared children render at every occurrence and only back edges get a cycle marker.
internal fun commaText(value: Any?, charset: Charset): String {
    if (value !is Collection<*> && value !is Map<*, *> && !isItemArray(value)) {
        return value.toString()
    }
    val text = StringBuilder()
    val active = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
    val stack = ArrayDeque<TextFrame>()
    fun appendItem(next: Any?) {
        val item = ArrayView.of(next) ?: next
        if (item !is Collection<*> && item !is Map<*, *>) {
            // A ByteArray is one value, written as its text here too.
            text.append(if (item is ByteArray) Utils.bytesToString(item, charset) else item)
            return
        }
        // An array is the same one whether it is met through a view or not.
        val identity: Any = if (item is ArrayView) item.array else item
        when {
            !active.add(identity) ->
                text.append(if (item is Map<*, *>) "(this Map)" else "(this Collection)")
            item is Map<*, *> -> {
                text.append('{')
                stack.add(TextFrame(identity, item.entries.iterator()))
            }
            else -> {
                text.append('[')
                stack.add(TextFrame(identity, (item as Collection<*>).iterator()))
            }
        }
    }
    appendItem(value)
    while (stack.isNotEmpty()) {
        val frame = stack.last()
        val entry = frame.entry
        if (entry != null) {
            frame.entry = null
            text.append('=')
            appendItem(entry.value)
        } else if (frame.items.hasNext()) {
            if (!frame.first) text.append(", ")
            frame.first = false
            val next = frame.items.next()
            if (frame.container is Map<*, *>) {
                frame.entry = next as Map.Entry<*, *>
                appendItem(next.key)
            } else appendItem(next)
        } else {
            text.append(if (frame.container is Map<*, *>) '}' else ']')
            active.remove(frame.container)
            stack.removeLast()
        }
    }
    return text.toString()
}

/**
 * Reads an exact [LinkedList] in index order through one iterator, so that encode() can index it
 * like any other list. It is only good for one ascending pass over the indices.
 *
 * Keep this out of encode(): an iterator branch there, though never taken for other lists, made C2
 * compile them measurably slower.
 */
internal class LinkedListCursor(private val source: LinkedList<*>) : AbstractList<Any?>() {
    private var iterator: ListIterator<*> = source.listIterator()

    override val size: Int
        get() = source.size

    override fun get(index: Int): Any? =
        try {
            iterator.next()
        } catch (_: ConcurrentModificationException) {
            iterator = source.listIterator(index)
            iterator.next()
        }
}

/**
 * Reads a [LinkedList] live in any order, as `source[index]` does, without walking there from an
 * end each time: one iterator per block of about √n items moves only within its block. After a
 * structural change the list is read by index again.
 */
internal class LinkedListReader(private val source: LinkedList<*>) : AbstractList<Any?>() {
    private val block = maxOf(MIN_LINKED_LIST_BLOCK, sqrt(source.size.toDouble()).toInt())
    private val slotCount = source.size / block + 1
    private var firstSlot = -1
    private var firstIterator: ListIterator<*>? = null
    private var iterators: Array<ListIterator<*>?>? = null
    private var changed = false

    override val size: Int
        get() = source.size

    override fun get(index: Int): Any? {
        if (!changed) {
            try {
                return read(index)
            } catch (_: ConcurrentModificationException) {
                changed = true
            }
        }
        return source[index]
    }

    private fun read(index: Int): Any? {
        val slot = index / block
        // Past the size at the start: the list has grown.
        if (slot >= slotCount) return source[index]
        val iterator = iteratorFor(slot, index)
        while (iterator.nextIndex() > index) {
            val _ = iterator.previous()
        }
        while (iterator.nextIndex() < index) {
            val _ = iterator.next()
        }
        return iterator.next()
    }

    private fun iteratorFor(slot: Int, index: Int): ListIterator<*> {
        val table = iterators
        if (table != null) {
            return table[slot] ?: source.listIterator(index).also { table[slot] = it }
        }
        val first = firstIterator
        if (first == null) {
            return source.listIterator(index).also {
                firstSlot = slot
                firstIterator = it
            }
        }
        if (slot == firstSlot) return first
        val created = arrayOfNulls<ListIterator<*>>(slotCount)
        created[firstSlot] = first
        iterators = created
        firstIterator = null
        return source.listIterator(index).also { created[slot] = it }
    }
}
