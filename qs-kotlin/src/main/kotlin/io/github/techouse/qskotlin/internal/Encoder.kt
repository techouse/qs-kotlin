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

/** A helper object for encoding data into a query string format. */
internal object Encoder {
    private val indicesGenerator: ListFormatGenerator = ListFormat.INDICES.generator
    private val bracketsGenerator: ListFormatGenerator = ListFormat.BRACKETS.generator
    private val repeatGenerator: ListFormatGenerator = ListFormat.REPEAT.generator
    private val commaGenerator: ListFormatGenerator = ListFormat.COMMA.generator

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

    private open class JoinFrame(val source: List<*>) {
        var index = 0
        var copy: MutableList<Any?>? = null

        open fun hasNext(callbackEpoch: Int): Boolean = index < source.size

        open fun next(callbackEpoch: Int): Any? = source[index]

        open fun accept(serialized: Any?, callbackEpoch: Int) {
            if (copy == null && serialized !== source[index]) {
                copy = ArrayList<Any?>(source.size).apply { addAll(source.subList(0, index)) }
            }
            copy?.add(serialized)
            index++
        }
    }

    private class SequentialJoinFrame(source: List<*>, initialEpoch: Int) : JoinFrame(source) {
        private var iterator: Iterator<*>? = if (source.isEmpty()) null else source.iterator()
        private var current: Any? = null
        private var epoch: Int = initialEpoch

        override fun hasNext(callbackEpoch: Int): Boolean {
            if (epoch != callbackEpoch) {
                if (index >= source.size) {
                    iterator = null
                    return false
                }
                if (copy == null || source.javaClass != java.util.LinkedList::class.java) {
                    iterator = source.listIterator(index)
                    epoch = callbackEpoch
                }
                return true
            }
            val iter = iterator
            return iter != null && iter.hasNext()
        }

        override fun next(callbackEpoch: Int): Any? {
            val item =
                try {
                    iterator!!.next()
                } catch (_: ConcurrentModificationException) {
                    val fresh = source.listIterator(index)
                    iterator = fresh
                    epoch = callbackEpoch
                    fresh.next()
                }
            current = item
            epoch = callbackEpoch
            return item
        }

        override fun accept(serialized: Any?, callbackEpoch: Int) {
            if (copy == null) {
                val expected: Any?
                if (epoch != callbackEpoch) {
                    if (index >= source.size) {
                        throw IndexOutOfBoundsException("Index: $index, Size: ${source.size}")
                    }
                    val postIter = source.listIterator(index)
                    expected = postIter.next()
                    iterator = postIter
                    epoch = callbackEpoch
                } else {
                    expected = current
                }
                if (serialized !== expected) {
                    val prefix = ArrayList<Any?>(source.size)
                    if (index > 0) {
                        val prefixIter = source.iterator()
                        var copied = 0
                        while (copied < index) {
                            prefix.add(prefixIter.next())
                            copied++
                        }
                    }
                    copy = prefix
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
            add(java.util.LinkedList::class.java)
            add(java.util.Arrays.asList<Any?>(null).javaClass)
            add(Collections.singletonList<Any?>(null).javaClass)
            add(Collections.emptyList<Any?>().javaClass)
            add(emptyList<Any?>().javaClass)
            try {
                add(java.util.List.of<Any>().javaClass)
                add(java.util.List.of<Any>(1).javaClass)
                add(java.util.List.of<Any>(1, 2).javaClass)
                add(java.util.List.of<Any>(1, 2, 3).javaClass)
            } catch (_: LinkageError) {
                // Android runtimes without JDK 9 List.of
            }
        }

    private fun isTrustedJvmList(list: List<*>): Boolean =
        list.javaClass == ArrayList::class.java ||
            list.javaClass == java.util.LinkedList::class.java ||
            list.javaClass in trustedJvmListClasses

    /**
     * Serializes the dates inside a nested list the way the comma format joins it, copying a list
     * only when one of its elements changed. It walks with an explicit stack, so deep nesting does
     * not overflow, and leaves a list that is already being joined as it is.
     */
    private fun serializeJoinedDates(value: Any?, serializeDate: DateSerializer?): Any? {
        var callbackEpoch = 0

        fun leaf(item: Any?): Any? =
            when (item) {
                is Instant -> item.toString()
                is LocalDateTime ->
                    if (serializeDate != null) {
                        val serialized = serializeDate.invoke(item)
                        callbackEpoch++
                        serialized
                    } else {
                        item.toString()
                    }
                else -> item
            }

        fun createFrame(list: List<*>): JoinFrame =
            if (list is RandomAccess) JoinFrame(list) else SequentialJoinFrame(list, callbackEpoch)

        if (value !is List<*>) return leaf(value)

        val joining = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val stack = ArrayDeque<JoinFrame>()
        stack.add(createFrame(value))
        joining.add(value)
        while (true) {
            val frame = stack.last()
            if (frame.hasNext(callbackEpoch)) {
                val item = frame.next(callbackEpoch)
                if (item is List<*> && joining.add(item)) {
                    if (!isTrustedJvmList(item)) {
                        callbackEpoch++
                    }
                    stack.add(createFrame(item))
                } else {
                    frame.accept(leaf(item), callbackEpoch)
                }
                continue
            }
            stack.removeLast()
            joining.remove(frame.source)
            val result: Any = frame.copy ?: frame.source
            stack.lastOrNull()?.accept(result, callbackEpoch) ?: return result
        }
    }

    private class TextFrame(val container: Any, val items: Iterator<*>) {
        var first = true
        var entry: Map.Entry<*, *>? = null
    }

    // Kotlin collection text for the default comma encoder. Keep the active path by identity
    // so shared children render at every occurrence and only back edges get a cycle marker.
    internal fun commaText(value: Any?): String {
        if (value !is Collection<*> && value !is Map<*, *>) return value.toString()
        val text = StringBuilder()
        val active = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val stack = ArrayDeque<TextFrame>()
        fun appendItem(item: Any?) {
            when {
                item !is Collection<*> && item !is Map<*, *> -> text.append(item)
                !active.add(item) ->
                    text.append(if (item is Map<*, *>) "(this Map)" else "(this Collection)")
                item is Map<*, *> -> {
                    text.append('{')
                    stack.add(TextFrame(item, item.entries.iterator()))
                }
                else -> {
                    text.append('[')
                    stack.add(TextFrame(item, (item as Collection<*>).iterator()))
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
        var sequentialListIterator: Iterator<*>? = null,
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

                    if (obj is LocalDateTime) {
                        obj = context.serializeDate?.invoke(obj) ?: obj.toString()
                    } else if (context.isCommaGenerator && obj is Iterable<*>) {
                        obj = obj.map { value ->
                            serializeJoinedDates(value, context.serializeDate)
                        }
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

                    val trackObject = obj is Map<*, *> || obj is Array<*> || obj is Iterable<*>

                    if (trackObject) {
                        val objRef = obj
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

                                val joinSource = filtered.map { el ->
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

                                        el is Collection<*> || el is Map<*, *> -> commaText(el)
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

                                        else -> CommaJoined(joinSource.joinToString(","))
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
                    if (
                        obj is List<*> &&
                            obj !is RandomAccess &&
                            obj.isNotEmpty() &&
                            !context.isCommaGenerator &&
                            context.filter !is IterableFilter
                    ) {
                        if (context.sort == null) {
                            frame.sequentialListIterator = obj.iterator()
                        } else if (
                            context.filter == null &&
                                context.serializeDate == null &&
                                !context.hasCustomEncoder &&
                                isStandardCharset(context.charset)
                        ) {
                            // Snapshot sorted non-RandomAccess lists only after sorting completes
                            // and only when no explicit user callbacks are configured; dropped
                            // before descending into any non-inert child that could run user code.
                            frame.iterableList = obj.toList()
                        }
                    }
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

                    val (value: Any?, valueUndefined: Boolean) =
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
                                        val seqIter = frame.sequentialListIterator
                                        if (seqIter != null) {
                                            try {
                                                if (seqIter.hasNext()) {
                                                    Pair(seqIter.next(), false)
                                                } else {
                                                    Pair(null, true)
                                                }
                                            } catch (_: ConcurrentModificationException) {
                                                frame.sequentialListIterator = null
                                                val index = key as? Int
                                                val list = obj as List<*>
                                                if (
                                                    index != null && index >= 0 && index < list.size
                                                ) {
                                                    Pair(list[index], false)
                                                } else {
                                                    Pair(null, true)
                                                }
                                            }
                                        } else {
                                            val index = key as? Int
                                            val list = frame.iterableList ?: (obj as List<*>)
                                            if (index != null && index >= 0 && index < list.size) {
                                                Pair(list[index], false)
                                            } else {
                                                Pair(null, true)
                                            }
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

                    if (
                        obj is List<*> &&
                            obj !is RandomAccess &&
                            (frame.iterableList != null ||
                                (frame.sequentialListIterator != null &&
                                    obj.javaClass != java.util.LinkedList::class.java))
                    ) {
                        val mayRunUserCode =
                            context.filter != null ||
                                context.serializeDate != null ||
                                context.hasCustomEncoder ||
                                !isStandardCharset(context.charset) ||
                                !isInertEncodeValue(value)
                        if (mayRunUserCode) {
                            frame.iterableList = null
                            frame.sequentialListIterator = null
                        }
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
