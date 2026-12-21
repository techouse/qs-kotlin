package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.IterableFilter
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import java.time.Instant
import java.time.LocalDateTime
import java.util.AbstractList
import java.util.AbstractSequentialList
import java.util.ConcurrentModificationException
import java.util.LinkedList
import java.util.RandomAccess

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

        describe("KT-8498: COMMA preparation traverses non-RandomAccess lists via iterator") {
            it("makes zero indexed get() calls and one iterator pass on a clean sequential list") {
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
                    seq.getCalls shouldBe 0
                    seq.listIteratorCalls shouldBe 1
                    seq.nextCalls shouldBe n
                }
            }

            it("makes zero iterator or get() calls on an empty sequential list") {
                val seq = CountingSequentialList(LinkedList<Any?>())
                encode(mapOf("a" to listOf(seq)), commaConst) shouldBe "a=."
                seq.getCalls shouldBe 0
                seq.listIteratorCalls shouldBe 0
                seq.nextCalls shouldBe 0
            }

            it("keeps traversal linear without get() when dates change at start, middle, or end") {
                val dt = LocalDateTime.of(2026, 1, 2, 3, 4, 5)
                val inst = Instant.parse("2026-01-02T03:04:05Z")

                for (pos in listOf(0, 100, 199)) {
                    val backing = LinkedList<Any?>().apply { repeat(200) { add("x") } }
                    backing[pos] = if (pos == 100) inst else dt
                    val seq = CountingSequentialList(backing)
                    val callbacks = mutableListOf<Int>()

                    var received: Any? = null
                    val out =
                        encode(
                            mapOf("a" to listOf(seq)),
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
                    seq.getCalls shouldBe 0
                    seq.listIteratorCalls shouldBe (if (pos == 0) 1 else 2)
                    seq.nextCalls shouldBeLessThanOrEqual (200 + pos)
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
                        add(listOf(d3))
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
                ra.getCalls shouldBe 200
            }

            it("preserves cyclic LinkedList rendering and fail-fast/exception semantics") {
                val cyclic = LinkedList<Any?>().apply { add("x") }
                cyclic.add(cyclic)
                encode(
                    mapOf("a" to listOf(cyclic, "y")),
                    EncodeOptions(listFormat = ListFormat.COMMA, encode = false),
                ) shouldBe "a=[x, (this Collection)],y"

                val d = LocalDateTime.of(2026, 1, 1, 0, 0)
                val mutated =
                    LinkedList<Any?>().apply {
                        add("a")
                        add(d)
                        add("b")
                    }
                shouldThrow<ConcurrentModificationException> {
                    encode(
                        mapOf("a" to listOf(mutated)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                mutated.add("extra")
                                "D"
                            },
                        ),
                    )
                }

                val shrunk =
                    LinkedList<Any?>().apply {
                        add("a")
                        add(d)
                    }
                shouldThrow<IndexOutOfBoundsException> {
                    encode(
                        mapOf("a" to listOf(shrunk)),
                        EncodeOptions(
                            listFormat = ListFormat.COMMA,
                            encode = false,
                            dateSerializer = {
                                shrunk.clear()
                                "D"
                            },
                        ),
                    )
                }

                val throwing = LinkedList<Any?>().apply { add(d) }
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
            it("traverses LinkedList sequentially in INDICES, BRACKETS, and REPEAT without get()") {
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
                            else -> error("unexpected")
                        }
                    out shouldBe expected
                    seq.getCalls shouldBe 0
                    seq.listIteratorCalls shouldBe 1
                    seq.nextCalls shouldBe 3
                }
            }

            it(
                "handles sorted non-RandomAccess lists and IterableFilter without quadratic blowup",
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
                seqSorted.getCalls shouldBe 0
                seqSorted.listIteratorCalls shouldBe 1
                seqSorted.nextCalls shouldBe 3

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
        }
    })
