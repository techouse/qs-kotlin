package io.github.techouse.qskotlin.internal

import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.Formatter
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.enums.ListFormatGenerator
import io.github.techouse.qskotlin.models.DateSerializer
import io.github.techouse.qskotlin.models.Filter
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.github.techouse.qskotlin.models.Sorter
import io.github.techouse.qskotlin.models.Undefined
import io.github.techouse.qskotlin.models.ValueEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.util.Collections
import java.util.ConcurrentModificationException
import java.util.IdentityHashMap
import java.util.LinkedList
import kotlin.math.sqrt

/** A helper object for encoding data into a query string format. */
internal object Encoder {
    private val indicesGenerator: ListFormatGenerator = ListFormat.INDICES.generator
    private val bracketsGenerator: ListFormatGenerator = ListFormat.BRACKETS.generator
    private val repeatGenerator: ListFormatGenerator = ListFormat.REPEAT.generator
    private val commaGenerator: ListFormatGenerator = ListFormat.COMMA.generator

    // How much one comma-list preparation walks, counted as lists plus their elements, before it
    // starts remembering lists. Up to here it only counts, so small input pays next to nothing.
    // 2^10: small input stays unremembered, and a lower value no longer makes shared lists cheaper.
    internal const val REMEMBER_AFTER = 1 shl 10

    // A list is remembered once it holds this much work outside the lists already remembered.
    private const val REMEMBERED_WORK = 64

    private const val MIN_LINKED_LIST_BLOCK = 16

    // Traversal phases for the encoder's explicit stack.
    private enum class Phase {
        START,
        ITERATE,
        WAIT_CHILD,
    }

    private data class TraversalContext(
        val generateArrayPrefix: ListFormatGenerator,
        val commaRoundTrip: Boolean,
        val commaCompactNulls: Boolean,
        val allowEmptyLists: Boolean,
        val strictNullHandling: Boolean,
        val skipNulls: Boolean,
        val encodeDotInKeys: Boolean,
        val encoder: ValueEncoder?,
        val hasCustomEncoder: Boolean,
        val serializeDate: DateSerializer?,
        val sort: Sorter?,
        val filter: Filter?,
        val allowDots: Boolean,
        val format: Format,
        val formatter: Formatter,
        val encodeValuesOnly: Boolean,
        val charset: Charset,
        val depth: Int,
    ) {
        val isCommaGenerator: Boolean = generateArrayPrefix === commaGenerator

        fun withEncoder(value: ValueEncoder?): TraversalContext =
            if (value === encoder) this else copy(encoder = value)
    }

    /**
     * A comma list whose elements were already encoded one by one and joined with a literal `,`.
     * The joined text is written as-is; only the key is still encoded.
     */
    private class CommaJoined(val text: String)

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

    private class LinkedListJoinFrame(source: LinkedList<*>, initialEpoch: Int) :
        JoinFrame(source) {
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
     * Android's D8 backports List.of for old releases as Collections.unmodifiableList, a wrapper
     * that can hide any user list, so its result is trusted only when it is the JDK's own class.
     */
    internal fun isJdkImmutableList(type: Class<*>): Boolean =
        type.name.startsWith("java.util.ImmutableCollections$")

    private fun isTrustedJvmList(list: List<*>): Boolean =
        list.javaClass == ArrayList::class.java ||
            list.javaClass == LinkedList::class.java ||
            list.javaClass in trustedJvmListClasses

    /**
     * One comma-list preparation: serializes the dates inside the nested lists of one list value
     * the way the comma format joins them, copying a list only when one of its elements changed. It
     * walks with an explicit stack, so deep nesting does not overflow, and leaves a list that is
     * already being joined as it is.
     *
     * Walking every path to a shared list is exponential for lists like x = [x, x]. So once a
     * preparation has walked more than [REMEMBER_AFTER], it remembers lists it has walked in full
     * and found nothing to change in, and does not walk them again. That is only sound while no
     * user code can run: before a date serializer is called, or a list that is not exactly one of
     * [trustedJvmListClasses] is read, everything is forgotten for the rest of the preparation.
     */
    private class CommaDateWalk(private val serializeDate: DateSerializer?, values: Iterable<*>) {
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
         * Takes [list], of a trusted class, as finished if nothing in it is a list, an array or a
         * date. Such a list needs no frame: reading it runs no user code, and nothing in it can
         * change.
         */
        private fun takenPlain(list: List<*>): Boolean {
            val own = list.size + 1
            val long = own >= REMEMBERED_WORK
            // A long list that is being joined, or was remembered, is not read again here.
            if (long && lists?.containsKey(list) == true) return false
            for (item in list) {
                if (
                    item is List<*> || item is LocalDateTime || item is Instant || isItemArray(item)
                ) {
                    return false
                }
            }
            if (long && remembering && work > REMEMBER_AFTER) {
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
                        isTrustedJvmList(item) && takenPlain(item) ->
                            frame.accept(item, callbackEpoch)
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
         * Enters [list] in [joining], unless it is to be taken as it is: it is already being
         * joined, or it is remembered.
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
            if (work <= REMEMBER_AFTER || !remembering) return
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
     * Whether [values] is a list holding only strings and nulls: there is nothing to serialize in
     * it, and with the library's own encoder reading it again runs no user code.
     */
    private fun isPlainText(values: Iterable<*>): Boolean {
        if (values !is List<*> || !isTrustedJvmList(values)) return false
        for (value in values) {
            if (value != null && value !is String) return false
        }
        return true
    }

    /** The remembered lists live only as long as this call, also when it throws. */
    private fun serializeJoinedList(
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
     * Reads an exact [LinkedList] in index order through one iterator, so that encode() can index
     * it like any other list. It is only good for one ascending pass over the indices.
     *
     * Keep this out of encode(): an iterator branch there, though never taken for other lists, made
     * C2 compile them measurably slower.
     */
    private class LinkedListCursor(private val source: LinkedList<*>) : AbstractList<Any?>() {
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
     * Reads a [LinkedList] live in any order, as `source[index]` does, without walking there from
     * an end each time: one iterator per block of about √n items moves only within its block. After
     * a structural change the list is read by index again.
     */
    private class LinkedListReader(private val source: LinkedList<*>) : AbstractList<Any?>() {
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

    // Mutable traversal frame; kept local to avoid leaking internal state.
    private class Frame(
        var obj: Any?,
        val undefined: Boolean,
        val path: KeyPathNode,
        val context: TraversalContext,
        val currentDepth: Int = 0,
        var phase: Phase = Phase.START,
        var values: MutableList<Any?>? = null,
        var objKeys: List<Any?> = emptyList(),
        var index: Int = 0,
        var adjustedPath: KeyPathNode = path,
        var effectiveCommaLength: Int? = null,
        var iterableList: List<Any?>? = null,
        var trackedObject: Any? = null,
    )

    /**
     * Encodes the given data into a query string format.
     *
     * @param data The data to encode; can be any type.
     * @param undefined If true, will not encode undefined values.
     * @param prefix An optional prefix for the encoded string.
     * @param generateArrayPrefix A generator for array prefixes.
     * @param commaRoundTrip If true, uses comma for array encoding.
     * @param commaCompactNulls If true, compacts nulls in comma-separated lists.
     * @param allowEmptyLists If true, allows empty lists in the output.
     * @param strictNullHandling If true, handles nulls strictly.
     * @param skipNulls If true, skips null values in the output.
     * @param encodeDotInKeys If true, encodes dots in keys.
     * @param encoder An optional custom encoder function.
     * @param serializeDate An optional date serializer function.
     * @param sort An optional sorter for keys.
     * @param filter An optional filter to apply to the data.
     * @param allowDots If true, allows dots in keys.
     * @param format The format to use for encoding (default is RFC3986).
     * @param formatter A custom formatter function.
     * @param encodeValuesOnly If true, only encodes values without keys.
     * @param charset The character set to use (default is UTF-8).
     * @param addQueryPrefix If true, adds a '?' prefix to the output.
     * @param depth Maximum traversal depth per top-level value, starting at zero.
     */
    fun encode(
        data: Any?,
        undefined: Boolean,
        prefix: String? = null,
        generateArrayPrefix: ListFormatGenerator? = null,
        commaRoundTrip: Boolean? = null,
        commaCompactNulls: Boolean = false,
        allowEmptyLists: Boolean = false,
        strictNullHandling: Boolean = false,
        skipNulls: Boolean = false,
        encodeDotInKeys: Boolean = false,
        encoder: ValueEncoder? = null,
        serializeDate: DateSerializer? = null,
        sort: Sorter? = null,
        filter: Filter? = null,
        allowDots: Boolean = false,
        format: Format = Format.RFC3986,
        formatter: Formatter = format.formatter,
        encodeValuesOnly: Boolean = false,
        charset: Charset = StandardCharsets.UTF_8,
        addQueryPrefix: Boolean = false,
        depth: Int = Int.MAX_VALUE,
        hasCustomEncoder: Boolean = encoder != null,
    ): Any {
        val prefixValue: String = prefix ?: if (addQueryPrefix) "?" else ""
        val generator: ListFormatGenerator = generateArrayPrefix ?: indicesGenerator
        val effectiveCommaRoundTrip: Boolean = commaRoundTrip ?: (generator === commaGenerator)
        val rootContext =
            TraversalContext(
                generateArrayPrefix = generator,
                commaRoundTrip = effectiveCommaRoundTrip,
                commaCompactNulls = commaCompactNulls,
                allowEmptyLists = allowEmptyLists,
                strictNullHandling = strictNullHandling,
                skipNulls = skipNulls,
                encodeDotInKeys = encodeDotInKeys,
                encoder = encoder,
                hasCustomEncoder = hasCustomEncoder,
                serializeDate = serializeDate,
                sort = sort,
                filter = filter,
                allowDots = allowDots,
                format = format,
                formatter = formatter,
                encodeValuesOnly = encodeValuesOnly,
                charset = charset,
                depth = depth,
            )

        tryEncodeLinearChain(data, undefined, prefixValue, rootContext)?.let {
            return it
        }

        // Use identity-based tracking for the current traversal path to detect cycles.
        val seen = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())

        val stack = ArrayDeque<Frame>()
        stack.add(
            Frame(
                obj = data,
                undefined = undefined,
                path = KeyPathNode.fromMaterialized(prefixValue),
                context = rootContext,
            ),
        )

        var lastResult: Any = emptyList<Any?>()

        fun finishFrame(result: Any) {
            val completed = stack.removeLast()
            completed.trackedObject?.let { seen.remove(it) }
            lastResult = result
        }

        fun appendFrameValues(frame: Frame, encoded: Any?) {
            if (encoded is Iterable<*>) {
                var values: MutableList<Any?>? = frame.values
                for (item in encoded) {
                    if (values == null) {
                        values = mutableListOf()
                        frame.values = values
                    }
                    values.add(item)
                }
            } else {
                val values = frame.values ?: mutableListOf<Any?>().also { frame.values = it }
                values.add(encoded)
            }
        }

        while (stack.isNotEmpty()) {
            val frame = stack.last()

            when (frame.phase) {
                Phase.START -> {
                    checkDepth(frame.currentDepth, frame.context.depth)
                    var obj: Any? = frame.obj
                    val context = frame.context
                    val joined = obj as? CommaJoined
                    if (joined != null) obj = joined.text
                    var pathText: String? = null
                    fun materializedPath(): String {
                        return pathText ?: frame.path.materialize().also { pathText = it }
                    }

                    when (val f = context.filter) {
                        is FunctionFilter -> {
                            obj = f.function(materializedPath(), obj)
                        }

                        else -> Unit
                    }

                    // From here on an array is a list; the filter above still saw the array.
                    val array = ArrayView.of(obj)
                    if (array != null) obj = array

                    if (obj is LocalDateTime) {
                        obj = context.serializeDate?.invoke(obj) ?: obj.toString()
                    } else if (
                        context.isCommaGenerator &&
                            obj is Iterable<*> &&
                            !isPath(obj) &&
                            (context.hasCustomEncoder || !isPlainText(obj))
                    ) {
                        obj = serializeJoinedList(obj, context.serializeDate)
                    }

                    // A filter that left the joined text alone keeps it as it is; a replacement is
                    // encoded like any other value. Equal text counts as unchanged, as in Node.
                    if (joined != null && obj == joined.text) {
                        val keyValue =
                            if (context.encoder != null && !context.encodeValuesOnly) {
                                context.encoder.invoke(
                                    materializedPath(),
                                    context.charset,
                                    context.format,
                                )
                            } else {
                                materializedPath()
                            }
                        finishFrame(
                            "${context.formatter(keyValue)}=${context.formatter(joined.text)}",
                        )
                        continue
                    }

                    if (!frame.undefined && obj == null) {
                        if (context.strictNullHandling) {
                            val keyOnly =
                                if (context.encoder != null && !context.encodeValuesOnly) {
                                    context.encoder.invoke(
                                        materializedPath(),
                                        context.charset,
                                        context.format,
                                    )
                                } else {
                                    materializedPath()
                                }
                            finishFrame(context.formatter(keyOnly))
                            continue
                        }
                        obj = ""
                    }

                    val trackObject = obj is Map<*, *> || obj is Iterable<*>

                    if (trackObject) {
                        val objRef = if (obj is ArrayView) obj.array else obj
                        if (seen.contains(objRef)) {
                            throw IndexOutOfBoundsException("Cyclic object value")
                        }
                        seen.add(objRef)
                        frame.trackedObject = objRef
                    }

                    if (Utils.isNonNullishPrimitive(obj, context.skipNulls)) {
                        val fragment =
                            if (context.encoder != null) {
                                val keyValue =
                                    if (context.encodeValuesOnly) materializedPath()
                                    else
                                        context.encoder.invoke(
                                            materializedPath(),
                                            context.charset,
                                            context.format,
                                        )
                                val encodedValue =
                                    context.encoder.invoke(obj, context.charset, context.format)
                                "${context.formatter(keyValue)}=${context.formatter(encodedValue)}"
                            } else {
                                val rawValue =
                                    Utils.bytesToString(obj, context.charset)
                                        ?: JsNumber.toJsString(obj)
                                "${context.formatter(materializedPath())}=${
                                    context.formatter(
                                        rawValue,
                                    )
                                }"
                            }

                        finishFrame(fragment)
                        continue
                    }

                    frame.obj = obj
                    if (frame.undefined) {
                        finishFrame(mutableListOf<Any?>())
                        continue
                    }

                    if (obj is Iterable<*> && obj !is List<*>) {
                        frame.iterableList = obj.toList()
                    }

                    val objKeys: List<Any?> =
                        when {
                            context.isCommaGenerator && obj is List<*> -> {
                                val filtered =
                                    if (context.commaCompactNulls) obj.filterNotNull() else obj

                                frame.effectiveCommaLength = filtered.size

                                val joined =
                                    filtered.joinToString(",") { el ->
                                        when {
                                            el == null || el is Undefined -> ""
                                            context.encoder != null ->
                                                context.encoder.invoke(
                                                    el,
                                                    context.charset,
                                                    context.format,
                                                )

                                            el is ByteArray || el is ByteBuffer ->
                                                Utils.bytesToString(el, context.charset) ?: ""

                                            el is Collection<*> || el is Map<*, *> ->
                                                commaText(el, context.charset)
                                            else -> JsNumber.toJsString(el)
                                        }
                                    }

                                val first = filtered.firstOrNull()
                                val commaValue: Any? =
                                    when {
                                        filtered.isEmpty() -> Undefined.Companion()
                                        // a lone null is a null value, but a lone "" is not
                                        filtered.size == 1 &&
                                            (first == null || first is Undefined) -> null

                                        else -> CommaJoined(joined)
                                    }
                                listOf(mapOf("value" to commaValue))
                            }

                            context.filter is IterableFilter -> {
                                context.filter.iterable.toList()
                            }

                            else -> {
                                val keys: Iterable<Any?> =
                                    when (obj) {
                                        is Map<*, *> -> obj.keys
                                        is List<*> -> obj.indices
                                        is Iterable<*> -> frame.iterableList!!.indices

                                        else -> emptyList()
                                    }

                                if (context.sort != null) {
                                    keys.toMutableList().apply { sortWith(context.sort) }
                                } else {
                                    keys.toList()
                                }
                            }
                        }

                    val pathForChildren: KeyPathNode = frame.path

                    val adjustedPath: KeyPathNode =
                        if (
                            context.commaRoundTrip &&
                                obj is Iterable<*> &&
                                (frame.effectiveCommaLength
                                    ?: if (obj is Collection<*>) obj.size
                                    else frame.iterableList!!.size) == 1
                        )
                            pathForChildren.append("[]")
                        else pathForChildren

                    val iterableEmpty =
                        if (obj is Iterable<*>) {
                            when (obj) {
                                is Collection<*> -> obj.isEmpty()
                                else -> frame.iterableList!!.isEmpty()
                            }
                        } else {
                            false
                        }

                    if (context.allowEmptyLists && obj is Iterable<*> && iterableEmpty) {
                        val adjustedPrefix = adjustedPath.materialize()
                        val keyPrefix =
                            if (context.encoder != null && !context.encodeValuesOnly) {
                                context.encoder.invoke(
                                    adjustedPrefix,
                                    context.charset,
                                    context.format,
                                )
                            } else {
                                adjustedPrefix
                            }
                        finishFrame("${context.formatter(keyPrefix)}[]")
                        continue
                    }

                    frame.objKeys = objKeys
                    frame.adjustedPath = adjustedPath
                    if (obj is LinkedList<*>) startLinkedList(frame, obj, context)
                    frame.phase = Phase.ITERATE
                    continue
                }

                Phase.ITERATE -> {
                    val context = frame.context
                    if (frame.index >= frame.objKeys.size) {
                        finishFrame(frame.values ?: emptyList<Any?>())
                        continue
                    }

                    val key = frame.objKeys[frame.index++]
                    val obj = frame.obj

                    val [value: Any?, valueUndefined: Boolean] =
                        when {
                            key is Map<*, *> &&
                                key.containsKey("value") &&
                                key["value"] !is Undefined -> {
                                Pair(key["value"], false)
                            }

                            else ->
                                when (obj) {
                                    is Map<*, *> -> Pair(obj[key], !obj.containsKey(key))
                                    is Iterable<*> -> {
                                        val index = key as? Int
                                        val list = frame.iterableList ?: (obj as List<*>)
                                        if (index != null && index >= 0 && index < list.size) {
                                            Pair(list[index], false)
                                        } else {
                                            Pair(null, true)
                                        }
                                    }

                                    else -> Pair(null, true)
                                }
                        }

                    if (context.skipNulls && value == null) {
                        continue
                    }

                    val encodedKey: String =
                        if (context.allowDots && context.encodeDotInKeys)
                            JsNumber.toJsString(key).replace(".", "%2E")
                        else JsNumber.toJsString(key)

                    val adjustedPath = frame.adjustedPath
                    val keyPath: KeyPathNode =
                        if (obj is Iterable<*>) {
                            buildSequenceChildPath(
                                adjustedPath = adjustedPath,
                                encodedKey = encodedKey,
                                generator = context.generateArrayPrefix,
                            )
                        } else if (context.allowDots) {
                            adjustedPath.append(".$encodedKey")
                        } else {
                            adjustedPath.append("[$encodedKey]")
                        }

                    val childEncoder =
                        if (
                            context.isCommaGenerator &&
                                context.encodeValuesOnly &&
                                obj is Iterable<*>
                        )
                            null
                        else context.encoder
                    val childContext = context.withEncoder(childEncoder)

                    if (frame.iterableList != null && obj is LinkedList<*>) {
                        dropSnapshotBeforeUserCode(frame, context, value)
                    }

                    frame.phase = Phase.WAIT_CHILD
                    stack.add(
                        Frame(
                            obj = value,
                            undefined = valueUndefined,
                            path = keyPath,
                            context = childContext,
                            currentDepth = frame.currentDepth + 1,
                        ),
                    )
                    continue
                }

                Phase.WAIT_CHILD -> {
                    appendFrameValues(frame, lastResult)
                    frame.phase = Phase.ITERATE
                    continue
                }
            }
        }

        return lastResult
    }

    private fun checkDepth(currentDepth: Int, depth: Int) {
        if (currentDepth > depth) {
            throw IndexOutOfBoundsException("Input depth exceeded depth option of $depth")
        }
    }

    private fun startLinkedList(frame: Frame, list: LinkedList<*>, context: TraversalContext) {
        if (
            list.javaClass != LinkedList::class.java || list.isEmpty() || context.isCommaGenerator
        ) {
            return
        }
        if (context.filter is IterableFilter) {
            if (list.size > MIN_LINKED_LIST_BLOCK) frame.iterableList = LinkedListReader(list)
        } else if (context.sort == null) {
            frame.iterableList = LinkedListCursor(list)
        } else if (
            context.filter == null &&
                context.serializeDate == null &&
                !context.hasCustomEncoder &&
                isStandardCharset(context.charset)
        ) {
            // Snapshot the exact LinkedList only after sorting completes and only when no explicit
            // user callbacks are configured; dropped before descending into any non-inert child
            // that could run user code.
            frame.iterableList = list.toList()
        } else if (list.size > MIN_LINKED_LIST_BLOCK) {
            frame.iterableList = LinkedListReader(list)
        }
    }

    /** A sorted snapshot goes stale once user code can run. The other two read the live list. */
    private fun dropSnapshotBeforeUserCode(frame: Frame, context: TraversalContext, value: Any?) {
        val list = frame.iterableList
        if (
            list !is LinkedListCursor &&
                list !is LinkedListReader &&
                (context.filter != null ||
                    context.serializeDate != null ||
                    context.hasCustomEncoder ||
                    !isStandardCharset(context.charset) ||
                    !isInertEncodeValue(value))
        ) {
            val source = frame.obj as LinkedList<*>
            frame.iterableList =
                if (source.size > MIN_LINKED_LIST_BLOCK) LinkedListReader(source) else null
        }
    }

    private fun isStandardCharset(charset: Charset): Boolean =
        charset === StandardCharsets.UTF_8 || charset === StandardCharsets.ISO_8859_1

    private fun isInertEncodeValue(value: Any?): Boolean =
        value == null ||
            value is String ||
            value is Boolean ||
            value is Byte ||
            value is Short ||
            value is Int ||
            value is Long ||
            value is Float ||
            value is Double ||
            value is Char ||
            value is ByteArray ||
            value is Instant ||
            value is LocalDateTime ||
            value is Undefined

    private fun buildSequenceChildPath(
        adjustedPath: KeyPathNode,
        encodedKey: String,
        generator: ListFormatGenerator,
    ): KeyPathNode =
        when {
            generator === indicesGenerator -> adjustedPath.append("[$encodedKey]")
            generator === bracketsGenerator -> adjustedPath.append("[]")
            generator === repeatGenerator || generator === commaGenerator -> adjustedPath
            else -> KeyPathNode.fromMaterialized(generator(adjustedPath.materialize(), encodedKey))
        }

    private fun tryEncodeLinearChain(
        data: Any?,
        undefined: Boolean,
        prefix: String,
        context: TraversalContext,
    ): Any? {
        if (
            undefined ||
                context.filter != null ||
                context.sort != null ||
                context.allowEmptyLists ||
                context.commaRoundTrip ||
                context.commaCompactNulls ||
                context.isCommaGenerator ||
                data !is Map<*, *>
        )
            return null

        val seen = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
        var current: Any? = data
        var path = KeyPathNode.fromMaterialized(prefix)
        var currentDepth = 0

        while (current is Map<*, *>) {
            checkDepth(currentDepth, context.depth)
            if (!seen.add(current)) {
                throw IndexOutOfBoundsException("Cyclic object value")
            }
            if (current.size != 1) {
                return null
            }

            val entry = current.entries.first()
            val value = entry.value
            if (value == null && context.skipNulls) return emptyList<Any?>()
            val key = JsNumber.toJsString(entry.key)
            val encodedKey =
                if (context.allowDots && context.encodeDotInKeys) key.replace(".", "%2E") else key
            val pathForChildren = path

            path =
                if (context.allowDots) {
                    pathForChildren.append(".$encodedKey")
                } else {
                    pathForChildren.append("[$encodedKey]")
                }

            current = value
            currentDepth += 1
        }

        checkDepth(currentDepth, context.depth)
        var leaf = current
        if (leaf is LocalDateTime) {
            leaf = context.serializeDate?.invoke(leaf) ?: leaf.toString()
        }

        if (leaf == null) {
            if (context.strictNullHandling) {
                val keyOnly =
                    if (context.encoder != null && !context.encodeValuesOnly) {
                        context.encoder.invoke(path.materialize(), context.charset, context.format)
                    } else {
                        path.materialize()
                    }
                return listOf(context.formatter(keyOnly))
            }
            leaf = ""
        }

        if (leaf is Undefined) {
            return emptyList<Any?>()
        }

        if (Utils.isNonNullishPrimitive(leaf, context.skipNulls)) {
            val fragment =
                if (context.encoder != null) {
                    val keyValue =
                        if (context.encodeValuesOnly) path.materialize()
                        else
                            context.encoder.invoke(
                                path.materialize(),
                                context.charset,
                                context.format,
                            )
                    val encodedValue = context.encoder.invoke(leaf, context.charset, context.format)
                    "${context.formatter(keyValue)}=${context.formatter(encodedValue)}"
                } else {
                    val rawValue =
                        Utils.bytesToString(leaf, context.charset) ?: JsNumber.toJsString(leaf)
                    "${context.formatter(path.materialize())}=${context.formatter(rawValue)}"
                }
            return listOf(fragment)
        }

        return null
    }
}
