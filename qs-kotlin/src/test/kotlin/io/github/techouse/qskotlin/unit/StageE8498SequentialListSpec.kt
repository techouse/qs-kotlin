package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import java.nio.charset.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDateTime
import java.util.AbstractList
import java.util.AbstractSequentialList
import java.util.LinkedList
import java.util.RandomAccess
import java.util.concurrent.CopyOnWriteArrayList

private class CountingSequentialList<E>(private val backing: LinkedList<E>) :
    AbstractSequentialList<E>() {
    var getCalls: Int = 0
        private set

    var listIteratorCalls: Int = 0
        private set

    var nextCalls: Int = 0
        private set

    override val size: Int
        get() = backing.size

    override fun get(index: Int): E {
        getCalls++
        return super.get(index)
    }

    override fun listIterator(index: Int): MutableListIterator<E> {
        listIteratorCalls++
        val inner = backing.listIterator(index)
        return object : MutableListIterator<E> by inner {
            override fun next(): E {
                nextCalls++
                return inner.next()
            }
        }
    }
}

private class CountingRandomAccessList<E>(private val backing: MutableList<E>) :
    AbstractList<E>(), RandomAccess {
    var getCalls: Int = 0
        private set

    var iteratorCalls: Int = 0
        private set

    override val size: Int
        get() = backing.size

    override fun get(index: Int): E {
        getCalls++
        return backing[index]
    }

    override fun iterator(): MutableIterator<E> {
        iteratorCalls++
        return backing.iterator()
    }
}

/** Deterministic regression tests for KT-8498 (linear traversal of non-RandomAccess lists). */
class StageE8498SequentialListSpec :
    DescribeSpec({
        val commaConst =
            EncodeOptions(
                listFormat = ListFormat.COMMA,
                encodeValuesOnly = true,
                encoder = { _, _, _ -> "." },
            )

        describe("KT-8498: COMMA preparation preserves live reads and identity") {
            it("uses live indexed reads and preserves the identity of a custom sequential list") {
                for (n in listOf(1, 200, 1_000)) {
                    val backing = LinkedList<Any?>().apply { repeat(n) { add("x") } }
                    val seq = CountingSequentialList(backing)
                    var received: Any? = null
                    val out =
                        encode(
                            mapOf("a" to listOf(seq)),
                            commaConst.copy(
                                encoder = { v, _, _ ->
                                    received = v
                                    "."
                                },
                            ),
                        )

                    out shouldBe "a=."
                    (received === seq).shouldBeTrue()
                    seq.getCalls shouldBe 2 * n
                    seq.listIteratorCalls shouldBe 2 * n
                    seq.nextCalls shouldBe 2 * n
                }
            }

            it("makes zero iterator or get() calls on an empty sequential list") {
                val seq = CountingSequentialList(LinkedList<Any?>())
                encode(mapOf("a" to listOf(seq)), commaConst) shouldBe "a=."
                seq.getCalls shouldBe 0
                seq.listIteratorCalls shouldBe 0
                seq.nextCalls shouldBe 0
            }

            it("serializes dates at the start, middle, or end of a LinkedList") {
                val dt = LocalDateTime.of(2026, 1, 2, 3, 4, 5)
                val inst = Instant.parse("2026-01-02T03:04:05Z")

                for (pos in listOf(0, 100, 199)) {
                    val backing = LinkedList<Any?>().apply { repeat(200) { add("x") } }
                    backing[pos] = if (pos == 100) inst else dt
                    val callbacks = mutableListOf<Int>()

                    var received: Any? = null
                    val out =
                        encode(
                            mapOf("a" to listOf(backing)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encodeValuesOnly = true,
                                dateSerializer = {
                                    callbacks.add(it.year)
                                    "D${it.year}"
                                },
                                encoder = { v, _, _ ->
                                    received = v
                                    "."
                                },
                            ),
                        )

                    out shouldBe "a=."
                    val resultList = received as List<*>
                    resultList.size shouldBe 200
                    if (pos == 100) {
                        callbacks shouldBe emptyList()
                        resultList[pos] shouldBe "2026-01-02T03:04:05Z"
                    } else {
                        callbacks shouldBe listOf(2026)
                        resultList[pos] shouldBe "D2026"
                    }
                    resultList[if (pos == 0) 1 else 0] shouldBe "x"
                }
            }

            it("preserves callback ordering across nested LinkedList and ArrayList containers") {
                val d1 = LocalDateTime.of(2021, 1, 1, 0, 0)
                val d2 = LocalDateTime.of(2022, 1, 1, 0, 0)
                val d3 = LocalDateTime.of(2023, 1, 1, 0, 0)
                val inner =
                    LinkedList<Any?>().apply {
                        add("k")
                        add(d2)
                    }
                val outer =
                    LinkedList<Any?>().apply {
                        add(d1)
                        add(inner)
                        add(arrayListOf<Any?>(d3))
                    }
                val seenYears = mutableListOf<Int>()
                val out =
                    encode(
                        mapOf("a" to listOf(outer)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                seenYears.add(it.year)
                                "Y${it.year}"
                            },
                        ),
                    )

                seenYears shouldBe listOf(2021, 2022, 2023)
                out shouldBe "a=[Y2021, [k, Y2022], [Y2023]]"
            }

            it("preserves RandomAccess indexed traversal without opening an iterator") {
                val backing = MutableList<Any?>(200) { "x" }
                val ra = CountingRandomAccessList(backing)
                var received: Any? = null
                encode(
                    mapOf("a" to listOf(ra)),
                    commaConst.copy(
                        encoder = { v, _, _ ->
                            received = v
                            "."
                        },
                    ),
                ) shouldBe "a=."

                (received === ra).shouldBeTrue()
                ra.iteratorCalls shouldBe 0
                ra.getCalls shouldBe 400
            }

            it(
                "preserves exact parent H1/M1 post-callback bounds, identity, and live mutation semantics for LinkedList and ArrayList",
            ) {
                val d1 = LocalDateTime.of(2026, 1, 2, 3, 4)
                val d2 = LocalDateTime.of(2027, 1, 2, 3, 4)

                fun factories(): List<Pair<String, (List<Any?>) -> MutableList<Any?>>> =
                    listOf(
                        "LinkedList" to { items -> LinkedList(items) },
                        "ArrayList" to { items -> ArrayList(items) },
                        "CountingSequentialList" to
                            { items ->
                                CountingSequentialList(LinkedList(items))
                            },
                    )

                for ((_, make) in factories()) {
                    // H1: ["x", d] removing first or last throws IndexOutOfBoundsException (never
                    // leaks raw date)
                    val rmFirst = make(listOf("x", d1))
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(
                            mapOf("k" to listOf(rmFirst)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encode = false,
                                dateSerializer = {
                                    rmFirst.removeAt(0)
                                    "D"
                                },
                            ),
                        )
                    }

                    val rmLast = make(listOf("x", d1))
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(
                            mapOf("k" to listOf(rmLast)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encode = false,
                                dateSerializer = {
                                    rmLast.removeAt(1)
                                    "D"
                                },
                            ),
                        )
                    }

                    // H1: [d] clearing on first callback throws IndexOutOfBoundsException
                    val clearSingle = make(listOf(d1))
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(
                            mapOf("k" to listOf(clearSingle)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encode = false,
                                dateSerializer = {
                                    clearSingle.clear()
                                    "D"
                                },
                            ),
                        )
                    }

                    // H1: ["x", [d]] nested callback removing ancestor's first element throws
                    // IndexOutOfBoundsException
                    val ancRm = make(listOf("x", make(listOf(d1))))
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(
                            mapOf("k" to listOf(ancRm)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encode = false,
                                dateSerializer = {
                                    ancRm.removeAt(0)
                                    "D"
                                },
                            ),
                        )
                    }

                    // H1: ["x", d] setting slot 0 to "y" reflects live prefix
                    val setSlot0 = make(listOf("x", d1))
                    encode(
                        mapOf("k" to listOf(setSlot0)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                setSlot0[0] = "y"
                                "D"
                            },
                        ),
                    ) shouldBe "k=[y, D]"

                    // H1: installing and returning the identical String object at slot 1 preserves
                    // original list identity
                    val identicalInstall = make(listOf("x", d1))
                    val sharedToken = String(charArrayOf('D'))
                    var captured: Any? = null
                    encode(
                        mapOf("k" to listOf(identicalInstall)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encodeValuesOnly = true,
                            dateSerializer = {
                                identicalInstall[1] = sharedToken
                                sharedToken
                            },
                            encoder = { v, _, _ ->
                                captured = v
                                "."
                            },
                        ),
                    ) shouldBe "k=."
                    (captured === identicalInstall).shouldBeTrue()

                    // H1: clearing on second callback of [d, d] preserves short-circuit once copy
                    // exists
                    val clearSecond = make(listOf(d1, d2))
                    var calls = 0
                    encode(
                        mapOf("k" to listOf(clearSecond)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                calls++
                                if (calls == 2) clearSecond.clear()
                                "D$calls"
                            },
                        ),
                    ) shouldBe "k=[D1, D2]"

                    // M1: appending tail or a second date continues live traversal without CME
                    val appendTail = make(listOf("x", d1))
                    encode(
                        mapOf("k" to listOf(appendTail)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                appendTail.add("tail")
                                "D"
                            },
                        ),
                    ) shouldBe "k=[x, D, tail]"

                    val appendDate = make(listOf("x", d1))
                    val seenYears = mutableListOf<Int>()
                    encode(
                        mapOf("k" to listOf(appendDate)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = { dt ->
                                seenYears.add(dt.year)
                                if (seenYears.size == 1) appendDate.add(d2)
                                "Y${dt.year}"
                            },
                        ),
                    ) shouldBe "k=[x, Y2026, Y2027]"
                    seenYears shouldBe listOf(2026, 2027)
                }

                // Cyclic LinkedList and thrown callback exception
                val cyclic = LinkedList<Any?>().apply { add("x") }
                cyclic.add(cyclic)
                encode(
                    mapOf("a" to listOf(cyclic, "y")),
                    EncodeOptions(listFormat = ListFormat.COMMA, encode = false),
                ) shouldBe "a=[x, (this Collection)],y"

                val throwing = LinkedList<Any?>().apply { add(d1) }
                shouldThrow<IllegalStateException> {
                    encode(
                        mapOf("a" to listOf(throwing)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = { throw IllegalStateException("boom") },
                        ),
                    )
                }
            }
        }

        describe("KT-8498: non-COMMA encoding avoids quadratic LinkedList indexing") {
            it("keeps indexed reads for custom lists in INDICES, BRACKETS, and REPEAT") {
                for (fmt in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                    val backing =
                        LinkedList<Any?>().apply {
                            add("a")
                            add(null)
                            add("c")
                        }
                    val seq = CountingSequentialList(backing)
                    val out =
                        encode(
                            mapOf("k" to seq),
                            EncodeOptions(listFormat = fmt, encode = false, skipNulls = true),
                        )

                    val expected =
                        when (fmt) {
                            ListFormat.INDICES -> "k[0]=a&k[2]=c"
                            ListFormat.BRACKETS -> "k[]=a&k[]=c"
                            ListFormat.REPEAT -> "k=a&k=c"
                            ListFormat.COMMA -> error("unexpected")
                        }
                    out shouldBe expected
                    seq.getCalls shouldBe 3
                    seq.listIteratorCalls shouldBe 3
                    seq.nextCalls shouldBe 3
                }
            }

            it(
                "preserves M1 live mutation semantics under FunctionFilter in INDICES, BRACKETS, and REPEAT",
            ) {
                for (fmt in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                    for (wrap in listOf(false, true)) {
                        val appendList: MutableList<Any?> =
                            if (wrap) CountingSequentialList(LinkedList(listOf("a", "b", "c")))
                            else LinkedList(listOf("a", "b", "c"))
                        var appended = false
                        val outAppend =
                            encode(
                                mapOf("k" to appendList),
                                EncodeOptions(
                                    listFormat = fmt,
                                    encode = false,
                                    filter =
                                        FunctionFilter { _, v ->
                                            if (!appended && v == "a") {
                                                appended = true
                                                appendList.add("d")
                                            }
                                            v
                                        },
                                ),
                            )
                        val expectedAppend =
                            when (fmt) {
                                ListFormat.INDICES -> "k[0]=a&k[1]=b&k[2]=c"
                                ListFormat.BRACKETS -> "k[]=a&k[]=b&k[]=c"
                                ListFormat.REPEAT -> "k=a&k=b&k=c"
                                ListFormat.COMMA -> error("unexpected")
                            }
                        outAppend shouldBe expectedAppend

                        val removeList: MutableList<Any?> =
                            if (wrap) CountingSequentialList(LinkedList(listOf("a", "b", "c")))
                            else LinkedList(listOf("a", "b", "c"))
                        var removed = false
                        val outRemove =
                            encode(
                                mapOf("k" to removeList),
                                EncodeOptions(
                                    listFormat = fmt,
                                    encode = false,
                                    filter =
                                        FunctionFilter { _, v ->
                                            if (!removed && v == "a") {
                                                removed = true
                                                removeList.removeAt(0)
                                            }
                                            v
                                        },
                                ),
                            )
                        val expectedRemove =
                            when (fmt) {
                                ListFormat.INDICES -> "k[0]=a&k[1]=c"
                                ListFormat.BRACKETS -> "k[]=a&k[]=c"
                                ListFormat.REPEAT -> "k=a&k=c"
                                ListFormat.COMMA -> error("unexpected")
                            }
                        outRemove shouldBe expectedRemove
                    }
                }
            }

            it(
                "preserves M2 live reads and sort-before-read semantics for sorted sequential lists",
            ) {
                val backing =
                    LinkedList<Any?>().apply {
                        add("zero")
                        add("one")
                        add("two")
                    }
                val seqSorted = CountingSequentialList(backing)
                val outSorted =
                    encode(
                        mapOf("k" to seqSorted),
                        EncodeOptions(
                            listFormat = ListFormat.INDICES,
                            encode = false,
                            sort = { a, b -> (b as Int).compareTo(a as Int) },
                        ),
                    )
                outSorted shouldBe "k[2]=two&k[1]=one&k[0]=zero"
                seqSorted.getCalls shouldBe 3
                seqSorted.listIteratorCalls shouldBe 3
                seqSorted.nextCalls shouldBe 3

                // M2: FunctionFilter mutating sorted LinkedList sees live updates and clear()
                for (fmt in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                    val xs = LinkedList<Any?>(listOf("a", "b", "c"))
                    val outUpdated =
                        encode(
                            mapOf("k" to xs),
                            EncodeOptions(
                                listFormat = fmt,
                                encode = false,
                                sort = { a, b -> (b as Int).compareTo(a as Int) },
                                filter =
                                    FunctionFilter { _, v ->
                                        if (v == "c") xs[1] = "UPDATED"
                                        v
                                    },
                            ),
                        )
                    val expectedUpdated =
                        when (fmt) {
                            ListFormat.INDICES -> "k[2]=c&k[1]=UPDATED&k[0]=a"
                            ListFormat.BRACKETS -> "k[]=c&k[]=UPDATED&k[]=a"
                            ListFormat.REPEAT -> "k=c&k=UPDATED&k=a"
                            ListFormat.COMMA -> error("unexpected")
                        }
                    outUpdated shouldBe expectedUpdated

                    val xsClear = LinkedList<Any?>(listOf("a", "b", "c"))
                    val outCleared =
                        encode(
                            mapOf("k" to xsClear),
                            EncodeOptions(
                                listFormat = fmt,
                                encode = false,
                                sort = { a, b -> (b as Int).compareTo(a as Int) },
                                filter =
                                    FunctionFilter { _, v ->
                                        if (v == "c") xsClear.clear()
                                        v
                                    },
                            ),
                        )
                    val expectedCleared =
                        when (fmt) {
                            ListFormat.INDICES -> "k[2]=c"
                            ListFormat.BRACKETS -> "k[]=c"
                            ListFormat.REPEAT -> "k=c"
                            ListFormat.COMMA -> error("unexpected")
                        }
                    outCleared shouldBe expectedCleared
                }

                // M2: comparator mutating element before read is visible
                val compMut = LinkedList<Any?>(listOf("a", "b"))
                encode(
                    mapOf("k" to compMut),
                    EncodeOptions(
                        listFormat = ListFormat.INDICES,
                        encode = false,
                        sort = { a, b ->
                            compMut[1] = "UPDATED"
                            (a as Int).compareTo(b as Int)
                        },
                    ),
                ) shouldBe "k[0]=a&k[1]=UPDATED"

                // M2: throwing comparator reads 0 elements
                val throwBacking = LinkedList<Any?>().apply { repeat(1_024) { add("x") } }
                val throwSeq = CountingSequentialList(throwBacking)
                shouldThrow<IllegalStateException> {
                    encode(
                        mapOf("k" to throwSeq),
                        EncodeOptions(
                            listFormat = ListFormat.INDICES,
                            encode = false,
                            sort = { _, _ -> throw IllegalStateException("sort boom") },
                        ),
                    )
                }
                throwSeq.getCalls shouldBe 0
                throwSeq.listIteratorCalls shouldBe 0
                throwSeq.nextCalls shouldBe 0
            }

            it(
                "reads a LinkedList in any order like an ArrayList, also when a callback changes it",
            ) {
                val random = kotlin.random.Random(8498)
                val lexicographic: (Any?, Any?) -> Int = { a, b ->
                    a.toString().compareTo(b.toString())
                }
                repeat(3_000) { round ->
                    val size = random.nextInt(1, 70)
                    val items = List<Any?>(size) { if (it % 7 == 3) listOf("n$it") else "v$it" }
                    val order = (0 until size + 3).shuffled(random)
                    val changeAt = random.nextInt(size * 2)
                    val changedIndex = random.nextInt(size)
                    val change = random.nextInt(6)
                    fun run(list: MutableList<Any?>): Result<String> {
                        var calls = 0
                        fun change() {
                            if (calls++ != changeAt) return
                            when (change) {
                                0 -> if (changedIndex < list.size) list[changedIndex] = "new"
                                1 -> if (changedIndex < list.size) list.removeAt(changedIndex)
                                2 -> repeat(40) { list.add("more$it") }
                                3 -> list.add(changedIndex.coerceAtMost(list.size), "in")
                                4 -> list.clear()
                            }
                        }
                        val options =
                            EncodeOptions(
                                encode = round % 2 == 0,
                                encodeValuesOnly = true,
                                encoder = { value, _, _ ->
                                    change()
                                    value.toString()
                                },
                                sort = if (round % 3 == 0) null else lexicographic,
                                filter =
                                    when (round % 3) {
                                        0 -> IterableFilter(listOf("k") + order)
                                        1 ->
                                            FunctionFilter { _, value ->
                                                change()
                                                value
                                            }
                                        else -> null
                                    },
                            )
                        return runCatching { encode(mapOf("k" to list), options) }
                    }
                    val expected = run(ArrayList(items))
                    val actual = run(LinkedList(items))
                    actual.getOrNull() shouldBe expected.getOrNull()
                    actual.isFailure shouldBe expected.isFailure
                }
            }

            it("does not walk a LinkedList from an end for each sorted or selected item") {
                val n = 60_000
                val items = List<Any?>(n) { "x" }
                val selected =
                    EncodeOptions(filter = IterableFilter(listOf("k") + (0 until n).shuffled()))
                val sorted =
                    EncodeOptions(
                        encoder = { value, _, _ -> value.toString() },
                        sort = { a, b -> a.toString().compareTo(b.toString()) },
                    )
                for (options in listOf(selected, sorted)) {
                    fun millis(list: List<Any?>): Long {
                        val start = System.nanoTime()
                        encode(mapOf("k" to list), options)
                        return (System.nanoTime() - start) / 1_000_000
                    }
                    val baseline = List(3) { millis(ArrayList(items)) }.max()
                    val linked = List(3) { millis(LinkedList(items)) }.min()
                    // Reading by index takes seconds here.
                    (linked < 5 * baseline + 250).shouldBeTrue()
                }
            }

            it("reads single selected indices of a LinkedList of any size") {
                for (n in listOf(1, 16, 17, 10_000)) {
                    val linked = LinkedList<Any?>().apply { repeat(n) { add("v$it") } }
                    for (indices in listOf(listOf(0), listOf(n - 1), listOf(n - 1, 0, n / 2, n))) {
                        val opts =
                            EncodeOptions(
                                encode = false,
                                filter = IterableFilter(listOf<Any>("k") + indices),
                            )
                        encode(mapOf("k" to linked), opts) shouldBe
                            encode(mapOf("k" to ArrayList<Any?>(linked)), opts)
                    }
                }
            }

            it("preserves sparse IterableFilter index selection order on sequential lists") {
                val backing =
                    LinkedList<Any?>().apply {
                        add("zero")
                        add("one")
                        add("two")
                    }
                val seqFiltered = CountingSequentialList(backing)
                val outFiltered =
                    encode(
                        mapOf("k" to seqFiltered),
                        EncodeOptions(
                            listFormat = ListFormat.INDICES,
                            encode = false,
                            filter = IterableFilter(listOf("k", 2, 0)),
                        ),
                    )
                outFiltered shouldBe "k[2]=two&k[0]=zero"
                seqFiltered.listIteratorCalls shouldBe 2
            }

            it(
                "reads sorted LinkedList live after child comparator or toString mutates it (M2-R)",
            ) {
                for (fmt in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                    for (enc in listOf(false, true)) {
                        // 1. Child map comparator sets slot 1
                        val xsSet =
                            LinkedList<Any?>(
                                listOf("a", "b", linkedMapOf("x" to "1", "y" to "2")),
                            )
                        val outSet =
                            encode(
                                mapOf("k" to xsSet),
                                EncodeOptions(
                                    listFormat = fmt,
                                    encode = enc,
                                    encodeValuesOnly = true,
                                    sort = { a, b ->
                                        if (a is String) {
                                            xsSet[1] = "UPDATED"
                                            a.compareTo(b as String)
                                        } else {
                                            (b as Int).compareTo(a as Int)
                                        }
                                    },
                                ),
                            )
                        val expectedSet =
                            when (fmt) {
                                ListFormat.INDICES -> "k[2][x]=1&k[2][y]=2&k[1]=UPDATED&k[0]=a"
                                ListFormat.BRACKETS -> "k[][x]=1&k[][y]=2&k[]=UPDATED&k[]=a"
                                ListFormat.REPEAT -> "k[x]=1&k[y]=2&k=UPDATED&k=a"
                                ListFormat.COMMA -> error("unexpected")
                            }
                        outSet shouldBe expectedSet

                        // 2. Child map comparator clears xs
                        val xsClear =
                            LinkedList<Any?>(
                                listOf("a", "b", linkedMapOf("x" to "1", "y" to "2")),
                            )
                        val outClear =
                            encode(
                                mapOf("k" to xsClear),
                                EncodeOptions(
                                    listFormat = fmt,
                                    encode = enc,
                                    encodeValuesOnly = true,
                                    sort = { a, b ->
                                        if (a is String) {
                                            xsClear.clear()
                                            a.compareTo(b as String)
                                        } else {
                                            (b as Int).compareTo(a as Int)
                                        }
                                    },
                                ),
                            )
                        val expectedClear =
                            when (fmt) {
                                ListFormat.INDICES -> "k[2][x]=1&k[2][y]=2"
                                ListFormat.BRACKETS -> "k[][x]=1&k[][y]=2"
                                ListFormat.REPEAT -> "k[x]=1&k[y]=2"
                                ListFormat.COMMA -> error("unexpected")
                            }
                        outClear shouldBe expectedClear

                        // 3. Child object toString sets slot 1
                        val xsToStrSet = LinkedList<Any?>(listOf("a", "b", "c"))
                        xsToStrSet[2] =
                            object {
                                override fun toString(): String {
                                    xsToStrSet[1] = "UPDATED"
                                    return "c"
                                }
                            }
                        val outToStrSet =
                            encode(
                                mapOf("k" to xsToStrSet),
                                EncodeOptions(
                                    listFormat = fmt,
                                    encode = enc,
                                    encodeValuesOnly = true,
                                    sort = { a, b -> (b as Int).compareTo(a as Int) },
                                ),
                            )
                        val expectedToStrSet =
                            when (fmt) {
                                ListFormat.INDICES -> "k[2]=c&k[1]=UPDATED&k[0]=a"
                                ListFormat.BRACKETS -> "k[]=c&k[]=UPDATED&k[]=a"
                                ListFormat.REPEAT -> "k=c&k=UPDATED&k=a"
                                ListFormat.COMMA -> error("unexpected")
                            }
                        outToStrSet shouldBe expectedToStrSet

                        // 4. Child object toString clears xs
                        val xsToStrClear = LinkedList<Any?>(listOf("a", "b", "c"))
                        xsToStrClear[2] =
                            object {
                                override fun toString(): String {
                                    xsToStrClear.clear()
                                    return "c"
                                }
                            }
                        val outToStrClear =
                            encode(
                                mapOf("k" to xsToStrClear),
                                EncodeOptions(
                                    listFormat = fmt,
                                    encode = enc,
                                    encodeValuesOnly = true,
                                    sort = { a, b -> (b as Int).compareTo(a as Int) },
                                ),
                            )
                        val expectedToStrClear =
                            when (fmt) {
                                ListFormat.INDICES -> "k[2]=c"
                                ListFormat.BRACKETS -> "k[]=c"
                                ListFormat.REPEAT -> "k=c"
                                ListFormat.COMMA -> error("unexpected")
                            }
                        outToStrClear shouldBe expectedToStrClear
                    }
                }
            }

            it(
                "resumes live reads on snapshot-iterator AbstractSequentialList after callbacks (M1-R)",
            ) {
                class SnapshotSequentialList(initial: List<Any?>) : AbstractSequentialList<Any?>() {
                    private val data = CopyOnWriteArrayList<Any?>(initial)

                    override val size: Int
                        get() = data.size

                    override fun listIterator(index: Int) = data.listIterator(index)

                    override fun removeAt(index: Int) = data.removeAt(index)

                    override fun set(index: Int, element: Any?) = data.set(index, element)

                    override fun clear() = data.clear()

                    override fun add(index: Int, element: Any?) = data.add(index, element)
                }

                for (fmt in listOf(ListFormat.INDICES, ListFormat.BRACKETS, ListFormat.REPEAT)) {
                    // 1. removeAt(0)
                    val xsRemove = SnapshotSequentialList(listOf("a", "b", "c"))
                    val outRemove =
                        encode(
                            mapOf("k" to xsRemove),
                            EncodeOptions(
                                listFormat = fmt,
                                encode = false,
                                filter =
                                    FunctionFilter { _, v ->
                                        if (v == "a") xsRemove.removeAt(0)
                                        v
                                    },
                            ),
                        )
                    outRemove shouldBe
                        when (fmt) {
                            ListFormat.INDICES -> "k[0]=a&k[1]=c"
                            ListFormat.BRACKETS -> "k[]=a&k[]=c"
                            ListFormat.REPEAT -> "k=a&k=c"
                            ListFormat.COMMA -> error("unexpected")
                        }

                    // 2. clear()
                    val xsClear = SnapshotSequentialList(listOf("a", "b", "c"))
                    val outClear =
                        encode(
                            mapOf("k" to xsClear),
                            EncodeOptions(
                                listFormat = fmt,
                                encode = false,
                                filter =
                                    FunctionFilter { _, v ->
                                        if (v == "a") xsClear.clear()
                                        v
                                    },
                            ),
                        )
                    outClear shouldBe
                        when (fmt) {
                            ListFormat.INDICES -> "k[0]=a"
                            ListFormat.BRACKETS -> "k[]=a"
                            ListFormat.REPEAT -> "k=a"
                            ListFormat.COMMA -> error("unexpected")
                        }

                    // 3. set(1, "UPDATED")
                    val xsSet = SnapshotSequentialList(listOf("a", "b", "c"))
                    val outSet =
                        encode(
                            mapOf("k" to xsSet),
                            EncodeOptions(
                                listFormat = fmt,
                                encode = false,
                                filter =
                                    FunctionFilter { _, v ->
                                        if (v == "a") xsSet[1] = "UPDATED"
                                        v
                                    },
                            ),
                        )
                    outSet shouldBe
                        when (fmt) {
                            ListFormat.INDICES -> "k[0]=a&k[1]=UPDATED&k[2]=c"
                            ListFormat.BRACKETS -> "k[]=a&k[]=UPDATED&k[]=c"
                            ListFormat.REPEAT -> "k=a&k=UPDATED&k=c"
                            ListFormat.COMMA -> error("unexpected")
                        }

                    // 4. add("tail") keeps initial keys
                    val xsAdd = SnapshotSequentialList(listOf("a", "b", "c"))
                    val outAdd =
                        encode(
                            mapOf("k" to xsAdd),
                            EncodeOptions(
                                listFormat = fmt,
                                encode = false,
                                filter =
                                    FunctionFilter { _, v ->
                                        if (v == "a") xsAdd.add("tail")
                                        v
                                    },
                            ),
                        )
                    outAdd shouldBe
                        when (fmt) {
                            ListFormat.INDICES -> "k[0]=a&k[1]=b&k[2]=c"
                            ListFormat.BRACKETS -> "k[]=a&k[]=b&k[]=c"
                            ListFormat.REPEAT -> "k=a&k=b&k=c"
                            ListFormat.COMMA -> error("unexpected")
                        }
                }

                // Unsorted SnapshotSequentialList without explicit callbacks also stays live after
                // toString()
                val xsToStr = SnapshotSequentialList(listOf("a", "b", "c"))
                xsToStr[0] =
                    object {
                        override fun toString(): String {
                            xsToStr[1] = "UPDATED"
                            return "a"
                        }
                    }
                encode(
                    mapOf("k" to xsToStr),
                    EncodeOptions(listFormat = ListFormat.INDICES, encode = false),
                ) shouldBe "k[0]=a&k[1]=UPDATED&k[2]=c"
            }

            it("traverses dense custom-serialized LocalDateTime LinkedList in linear time (L2)") {
                val n = 16_000
                val date = LocalDateTime.of(2026, 1, 2, 3, 4)
                val dense = LinkedList<Any?>().apply { repeat(n) { add(date) } }
                var calls = 0
                val out =
                    encode(
                        mapOf("k" to listOf(dense)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encodeValuesOnly = true,
                            dateSerializer = {
                                calls++
                                "D"
                            },
                            encoder = { v, _, _ ->
                                (v as List<*>).size shouldBe n
                                "."
                            },
                        ),
                    )
                out shouldBe "k=."
                calls shouldBe n

                // Structural mutation during dense custom date callback on LinkedList matches
                // ArrayList exactly
                fun runMutDense(makeList: () -> MutableList<Any?>): String {
                    val xs = makeList()
                    var step = 0
                    return encode(
                        mapOf("k" to listOf(xs)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                step++
                                if (step == 2) {
                                    xs.add(0, "PREFIX")
                                }
                                "D$step"
                            },
                        ),
                    )
                }
                val expectedMut = runMutDense { arrayListOf<Any?>(date, date, "tail") }
                val actualMut = runMutDense { LinkedList<Any?>(listOf(date, date, "tail")) }
                actualMut shouldBe expectedMut
                actualMut shouldBe "k=[D1, D2, D3, tail]"
            }

            it(
                "invalidates suspended sequential ancestors across untrusted nested child list access (H1-R)",
            ) {
                class SnapshotSeqList(initial: List<Any?>) : AbstractSequentialList<Any?>() {
                    private val data = CopyOnWriteArrayList<Any?>(initial)

                    override val size: Int
                        get() = data.size

                    override fun listIterator(index: Int) = data.listIterator(index)

                    override fun removeAt(index: Int) = data.removeAt(index)

                    override fun set(index: Int, element: Any?) = data.set(index, element)

                    override fun clear() = data.clear()

                    override fun add(index: Int, element: Any?) = data.add(index, element)
                }

                class SnapshotLinkedList(initial: List<Any?>) : LinkedList<Any?>(initial) {
                    override fun iterator(): MutableIterator<Any?> = ArrayList(this).iterator()
                }

                val d = LocalDateTime.of(2026, 1, 2, 3, 4)

                fun makeChild(action: () -> Unit): List<String> =
                    object : AbstractList<String>(), RandomAccess {
                        private var fired = false
                        override val size: Int = 1

                        override fun get(index: Int): String {
                            if (index != 0) throw IndexOutOfBoundsException()
                            if (!fired) {
                                fired = true
                                action()
                            }
                            return "leaf"
                        }
                    }

                // 1. Current-slot replacement with raw LocalDateTime must NOT leak raw date or keep
                // original identity
                for (makeParent in
                    listOf<() -> MutableList<Any?>>(
                        { LinkedList() },
                        { SnapshotSeqList(emptyList()) },
                        { SnapshotLinkedList(emptyList()) },
                    )) {
                    val xs = makeParent()
                    xs.add(makeChild { xs[0] = d })
                    xs.add("b")
                    encode(
                        mapOf("k" to listOf(xs)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            encodeValuesOnly = true,
                        ),
                    ) shouldBe "k=[[leaf], b]"

                    val xsEnc = makeParent()
                    xsEnc.add(makeChild { xsEnc[0] = d })
                    xsEnc.add("b")
                    var captured: Any? = null
                    encode(
                        mapOf("k" to listOf(xsEnc)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encodeValuesOnly = true,
                            encoder = { v, _, _ ->
                                captured = v
                                "."
                            },
                        ),
                    ) shouldBe "k=."
                    (captured !== xsEnc).shouldBeTrue()
                    ((captured as List<*>)[0] !is LocalDateTime).shouldBeTrue()

                    // 2. Child clears parent -> throws IndexOutOfBoundsException before encoder
                    val xsClear = makeParent()
                    xsClear.add(makeChild { xsClear.clear() })
                    xsClear.add("b")
                    shouldThrow<IndexOutOfBoundsException> {
                        encode(
                            mapOf("k" to listOf(xsClear)),
                            EncodeOptions(
                                listFormat = ListFormat.COMMA,
                                encode = false,
                                encodeValuesOnly = true,
                            ),
                        )
                    }

                    // 3. Child removes slot 0 -> returns copy with only [leaf]
                    val xsRem = makeParent()
                    xsRem.add(makeChild { xsRem.removeAt(0) })
                    xsRem.add("b")
                    encode(
                        mapOf("k" to listOf(xsRem)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            encodeValuesOnly = true,
                        ),
                    ) shouldBe "k=[[leaf]]"

                    // 4. Child replaces future slot 1 with LocalDateTime -> serializer invoked once
                    val xsFuture = makeParent()
                    xsFuture.add(makeChild { xsFuture[1] = d })
                    xsFuture.add("b")
                    var futureCalls = 0
                    encode(
                        mapOf("k" to listOf(xsFuture)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            encodeValuesOnly = true,
                            dateSerializer = {
                                futureCalls++
                                "D"
                            },
                        ),
                    ) shouldBe "k=[[leaf], D]"
                    futureCalls shouldBe 1

                    // 5. Child appends LocalDateTime -> serializer invoked once
                    val xsAppend = makeParent()
                    xsAppend.add(makeChild { xsAppend.add(d) })
                    var appendCalls = 0
                    encode(
                        mapOf("k" to listOf(xsAppend)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            encodeValuesOnly = true,
                            dateSerializer = {
                                appendCalls++
                                "D"
                            },
                        ),
                    ) shouldBe "k=[[leaf], D]"
                    appendCalls shouldBe 1

                    // 6. Empty child whose size check mutates parent current slot
                    val xsEmptyChild = makeParent()
                    var emptyFired = false
                    val emptyChild =
                        object : AbstractList<String>(), RandomAccess {
                            override val size: Int
                                get() {
                                    if (!emptyFired) {
                                        emptyFired = true
                                        xsEmptyChild[0] = d
                                    }
                                    return 0
                                }

                            override fun get(index: Int): String = throw IndexOutOfBoundsException()
                        }
                    xsEmptyChild.add(emptyChild)
                    xsEmptyChild.add("b")
                    encode(
                        mapOf("k" to listOf(xsEmptyChild)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            encodeValuesOnly = true,
                        ),
                    ) shouldBe "k=[[], b]"

                    // 7. Existing copy before untrusted child still sees future-slot replacement
                    val xsCopyFuture = makeParent()
                    xsCopyFuture.add(Instant.EPOCH)
                    xsCopyFuture.add(makeChild { xsCopyFuture[2] = d })
                    xsCopyFuture.add("tail")
                    var copyFutureCalls = 0
                    encode(
                        mapOf("k" to listOf(xsCopyFuture)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            encodeValuesOnly = true,
                            dateSerializer = {
                                copyFutureCalls++
                                "D"
                            },
                        ),
                    ) shouldBe "k=[1970-01-01T00:00:00Z, [leaf], D]"
                    copyFutureCalls shouldBe 1
                }
            }

            it(
                "treats same-name custom Charset instances as non-standard in sorted and snapshot guards",
            ) {
                class SnapshotSeqList(initial: List<Any?>) : AbstractSequentialList<Any?>() {
                    private val data = CopyOnWriteArrayList<Any?>(initial)

                    override val size: Int
                        get() = data.size

                    override fun listIterator(index: Int) = data.listIterator(index)

                    override fun removeAt(index: Int) = data.removeAt(index)

                    override fun set(index: Int, element: Any?) = data.set(index, element)

                    override fun clear() = data.clear()

                    override fun add(index: Int, element: Any?) = data.add(index, element)
                }

                fun customCharset(base: Charset, onDecode: () -> Unit): Charset =
                    object : Charset(base.name(), emptyArray()) {
                        override fun contains(cs: Charset): Boolean = base.contains(cs)

                        override fun newEncoder() = base.newEncoder()

                        override fun newDecoder(): CharsetDecoder {
                            onDecode()
                            return base.newDecoder()
                        }
                    }

                for (base in listOf(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
                    for (enc in listOf(false, true)) {
                        // Sorted LinkedList cleared by custom Charset.newDecoder on ByteArray
                        val xsClear = LinkedList<Any?>(listOf("a", "b", byteArrayOf(90)))
                        val csClear = customCharset(base) { xsClear.clear() }
                        encode(
                            mapOf("k" to xsClear),
                            EncodeOptions(
                                charset = csClear,
                                encode = enc,
                                encodeValuesOnly = true,
                                listFormat = ListFormat.INDICES,
                                sort = { a, b -> (b as Int).compareTo(a as Int) },
                            ),
                        ) shouldBe "k[2]=Z"

                        // Sorted LinkedList updated by custom Charset.newDecoder on ByteArray
                        val xsSet = LinkedList<Any?>(listOf("a", "b", byteArrayOf(90)))
                        val csSet = customCharset(base) { xsSet[1] = "UPDATED" }
                        encode(
                            mapOf("k" to xsSet),
                            EncodeOptions(
                                charset = csSet,
                                encode = enc,
                                encodeValuesOnly = true,
                                listFormat = ListFormat.INDICES,
                                sort = { a, b -> (b as Int).compareTo(a as Int) },
                            ),
                        ) shouldBe "k[2]=Z&k[1]=UPDATED&k[0]=a"

                        // Unsorted snapshot list with ByteArray first, removing slot 0 on decode
                        val snapRem = SnapshotSeqList(listOf(byteArrayOf(90), "b", "c"))
                        var removed = false
                        val csSnap =
                            customCharset(base) {
                                if (!removed) {
                                    removed = true
                                    snapRem.removeAt(0)
                                }
                            }
                        encode(
                            mapOf("k" to snapRem),
                            EncodeOptions(
                                charset = csSnap,
                                encode = enc,
                                encodeValuesOnly = true,
                                listFormat = ListFormat.INDICES,
                            ),
                        ) shouldBe "k[0]=Z&k[1]=c"
                    }
                }
            }

            it("keeps indexed reads for LinkedList subclasses, empty lists and key filters") {
                val options = EncodeOptions(encode = false)
                val subclass = object : LinkedList<String>(listOf("a", "b")) {}

                encode(mapOf("k" to subclass), options) shouldBe "k[0]=a&k[1]=b"
                encode(mapOf("k" to LinkedList<String>()), options) shouldBe ""
                encode(
                    mapOf("k" to LinkedList(listOf("a", "b"))),
                    EncodeOptions(encode = false, filter = IterableFilter(listOf("k", 1, 0))),
                ) shouldBe "k[1]=b&k[0]=a"
            }
        }
    })
