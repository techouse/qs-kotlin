package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.internal.MergeBudget
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.github.techouse.qskotlin.models.IterableValuesMap
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldNotThrowAny
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.lang.management.ManagementFactory
import java.util.IdentityHashMap
import java.util.TreeMap

private fun list(size: Int): MutableList<Any?> = MutableList(size) { "v$it" }

private fun map(size: Int): MutableMap<String, Any?> =
    LinkedHashMap<String, Any?>().apply { for (i in 0 until size) put("m$i", "v$i") }

private fun times(count: Int, part: (Int) -> String): String =
    (0 until count).joinToString("&", transform = part)

private fun nest(depth: Int, leaf: Any?, wrap: (Any?) -> Any?): Any? {
    var value = leaf
    repeat(depth) { value = wrap(value) }
    return value
}

private val options = DecodeOptions(parameterLimit = 1_000_000)

/** A decoder that hands out the same container every time it meets the name of one. */
private fun cached(
    vararg values: Pair<String, Any?>,
    base: DecodeOptions = options,
): DecodeOptions {
    val byName = values.toMap()
    return base.copy(decoder = Decoder { value, _, _ -> byName[value] ?: value })
}

/** A decoder that makes a new container every time. */
private fun fresh(
    vararg values: Pair<String, () -> Any?>,
    base: DecodeOptions = options,
): DecodeOptions {
    val byName = values.toMap()
    return base.copy(decoder = Decoder { value, _, _ -> byName[value]?.invoke() ?: value })
}

private class OwnList(private val items: List<Any?>) : AbstractList<Any?>() {
    override val size: Int
        get() = items.size

    override fun get(index: Int): Any? = items[index]
}

private class OwnSet(private val items: List<Any?>) : AbstractSet<Any?>() {
    override val size: Int
        get() = items.size

    override fun iterator(): Iterator<Any?> = items.iterator()

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun equals(other: Any?): Boolean = this === other
}

// Reading it works, asking how large it is does not.
private class UnsizedSet(private val items: List<Any?>) : AbstractSet<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun iterator(): Iterator<Any?> = items.iterator()

    override fun hashCode(): Int = System.identityHashCode(this)

    override fun equals(other: Any?): Boolean = this === other
}

// Reading it works, asking how large it is does not.
private class UnsizedList(private val items: List<Any?>) : AbstractList<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun get(index: Int): Any? = items[index]

    override fun iterator(): Iterator<Any?> = items.iterator()

    override fun isEmpty(): Boolean = items.isEmpty()
}

// The same, and equal to nothing although it hashes like every other one of its kind.
private class UnsizedAlike : AbstractSet<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun iterator(): Iterator<Any?> = emptyList<Any?>().iterator()

    override fun hashCode(): Int = 1

    override fun equals(other: Any?): Boolean = this === other
}

/**
 * A map past the list limit that sorts its keys as [entries] does. Only decode can build one, so it
 * reaches a later decode only when a decoder hands a result back.
 */
@Suppress("UNCHECKED_CAST")
private fun sortedOverflow(entries: TreeMap<String, Any?>): MutableMap<String, Any?> =
    decode(
        "p=1&p=2&p=3&p=4&[p]=T",
        cached("T" to entries, base = options.copy(listLimit = 3)),
    )["p"]
        as MutableMap<String, Any?>

private class SizeCounting(private val items: List<Any?>) : AbstractCollection<Any?>() {
    var asked = 0

    override val size: Int
        get() {
            asked++
            return items.size
        }

    override fun iterator(): Iterator<Any?> = items.iterator()
}

private class Lazy(private val items: List<Any?>) : Iterable<Any?> {
    override fun iterator(): Iterator<Any?> = items.iterator()
}

// A map that decode can also read as a list of its values.
private class MapReadAsList(private val inner: Map<String, Any?>) :
    Map<String, Any?> by inner, Iterable<Any?> {
    override fun iterator(): Iterator<Any?> = inner.values.iterator()
}

private class ValuesMap(inner: Map<String, Any?>) :
    Map<String, Any?> by inner, IterableValuesMap<String, Any?>

private class OwnMap(private val inner: Map<String, Any?>) : AbstractMap<String, Any?>() {
    override val entries: Set<Map.Entry<String, Any?>>
        get() = inner.entries
}

private class Counted {
    var calls = 0

    override fun hashCode(): Int {
        calls++
        return 1
    }

    override fun equals(other: Any?): Boolean {
        calls++
        return this === other
    }
}

/** The bytes this thread allocates while running [block]. */
private fun allocatedBy(block: () -> Unit): Long {
    val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    @Suppress("DEPRECATION") val thread = Thread.currentThread().id
    val before = bean.getThreadAllocatedBytes(thread)
    block()
    return bean.getThreadAllocatedBytes(thread) - before
}

private fun refused(block: () -> Unit) {
    shouldThrow<IndexOutOfBoundsException> { block() }.message shouldStartWith
        "Merge limit exceeded."
}

class MergeLimitSpec :
    DescribeSpec({
        describe("merge limit, with a container used in several places") {
            it("names the limit in the exception") {
                val values = list(5000)
                shouldThrow<IndexOutOfBoundsException> {
                        decode(times(500) { "p$it=L&p$it=x" }, cached("L" to values))
                    }
                    .message shouldBe
                    "Merge limit exceeded. Only 100000 entries may be visited when a container is used in several places."
            }

            it("counts the gaps of a list that a value turns into a map") {
                val gaps: List<Any?> = List(10_000) { if (it < 20) "v$it" else Undefined() }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 2_000) {
                    input["p$i"] = gaps
                    input["[p$i]"] = "x"
                }
                refused { decode(input) }
            }

            it("takes the key as input before its comma list is split") {
                val values = list(1000)
                val long = "k".repeat(20_000)
                val query = times(100) { "a=L" } + "&bigk=" + List(25) { "x" }.joinToString(",")
                val decoder = Decoder { value, _, kind ->
                    when {
                        kind?.name == "KEY" && value == "bigk" -> long
                        kind?.name == "VALUE" && value == "L" -> values
                        else -> value
                    }
                }
                val comma = options.copy(comma = true, listLimit = 20, decoder = decoder)
                shouldNotThrowAny { decode(query, comma) }
            }

            it("counts the values of the part being combined once") {
                // With its 5,000 values counted twice the query would be let through.
                val query = times(100) { "a=L" } + "&a=" + List(5_000) { "x" }.joinToString(",")
                val comma = options.copy(comma = true, listLimit = 1_000_000)
                refused { decode(query, cached("L" to list(1000), base = comma)) }
            }

            it("does not take the charset sentinel as input wherever it stands") {
                val sentinel = "utf8=" + "1,".repeat(20_000) + "1"
                val uses = times(150) { "a=L" }
                val with =
                    cached(
                        "L" to list(1000),
                        base = options.copy(charsetSentinel = true, comma = true),
                    )
                refused { decode("$sentinel&$uses", with) }
                refused { decode("$uses&$sentinel", with) }
            }

            it("returns at 100,000 entries and throws at one more") {
                val query = times(99) { "a=L" } + "&a=M"
                shouldNotThrowAny { decode(query, cached("L" to list(1000), "M" to list(1000))) }
                refused { decode(query, cached("L" to list(1000), "M" to list(1001))) }
            }

            it("counts repeated values of one key") {
                val values = list(1000)
                for (query in
                    listOf(
                        times(102) { "a=L" },
                        times(51) { "a=L" } + "&" + times(51) { "a[]=L" },
                    )) {
                    refused { decode(query, cached("L" to values)) }
                }
                refused {
                    decode(
                        times(102) { "a=L" },
                        cached("L" to values, base = options.copy(comma = true)),
                    )
                }
                refused {
                    decode(
                        times(1000) { "a=L" },
                        cached("L" to values, base = options.copy(listLimit = 10_000_000)),
                    )
                }
            }

            it("counts a cached map that is merged many times after a large list") {
                val query =
                    times(900) { "z=L" } +
                        "&" +
                        times(30) { "a=S" } +
                        "&" +
                        times(30) { "a[]=S" } +
                        "&a[x]=1"
                refused { decode(query, cached("L" to list(1000), "S" to linkedMapOf("k" to "v"))) }
            }

            it("counts what is spread out of the caller's own collections") {
                val inner = map(100_000)
                val query = times(30) { "a=W" } + "&" + times(30) { "[a]=W" }
                val wrappers =
                    listOf<() -> Any>(
                        { OwnList(listOf(inner)) },
                        { OwnSet(listOf(inner)) },
                        { Lazy(listOf(inner)) },
                        { java.util.Collections.unmodifiableList(listOf(inner)) },
                    )
                for (wrapper in wrappers) {
                    refused { decode(query, fresh("W" to wrapper)) }
                }
                refused {
                    decode(
                        "a=W&[a]=W",
                        fresh(
                            "W" to { OwnList(List(30) { inner }) },
                            base = options.copy(comma = true),
                        ),
                    )
                }
                refused {
                    decode(
                        times(333) { "p$it=W&p$it=W&p$it[0][k]=x" },
                        fresh("W" to { OwnList(listOf(inner)) }),
                    )
                }
            }

            // So are the members of a lazy value under a `[]` key, when decode makes a list of it.
            it("records what it reads from a lazy value under a [] key") {
                val set = LinkedHashSet<Any?>(list(1000))
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 58) {
                    input["p$i[]"] = Lazy(listOf(set))
                    input["p$i[0][k]"] = "x"
                }
                refused { decode(input, options.copy(listLimit = 10_000_000)) }
            }

            // A map of the caller's own type is read entry by entry as it is merged.
            it("records what it reads from the caller's own map") {
                val inner = map(100_000)
                refused {
                    decode(
                        times(15) { "p$it[k]=x&p$it=W&p$it[b][z]=y" },
                        fresh("W" to { OwnMap(mapOf("b" to inner)) }),
                    )
                }
            }

            it("counts what hashing the members of merged sets reads") {
                val member = map(100_000)
                val set = linkedSetOf<Any?>(member)
                for (query in
                    listOf(
                        times(500) { "p$it=W&p$it[0]=x" },
                        times(500) { "p$it=W&p$it[]=x" },
                    )) {
                    refused { decode(query, cached("W" to set)) }
                }

                val first = list(10_000)
                val second = list(10_000)
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 100) {
                    input["p$i"] = linkedSetOf<Any?>(first)
                    input["p$i[]"] = second
                }
                refused { decode(input) }
            }

            // Hashing reads a member all the way down, a container in it as often as it holds it.
            it("counts what hashing reads inside the members of merged sets") {
                val inner = map(100_000)
                for (member in
                    listOf(listOf(inner), listOf(inner, inner), listOf(Lazy(listOf("y")), inner))) {
                    val set = linkedSetOf<Any?>(member)
                    withClue(member.size) {
                        refused { decode(times(500) { "p$it=W&p$it[0]=x" }, cached("W" to set)) }
                    }
                }
            }

            it("counts the holes that appending in place reads past") {
                val gaps: List<Any?> = MutableList(20_000) { Undefined() }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 19) {
                    input["p$i"] = gaps
                    input["[p$i]"] = "y"
                }
                refused { decode(input) }
            }

            it("counts Map input that puts one list under many keys") {
                val values = list(2000)
                for (limit in listOf(20, 10_000_000)) {
                    val large = options.copy(listLimit = limit)
                    withClue(limit) {
                        refused { decode((0 until 2000).associate { "p$it[]" to values }, large) }
                        refused {
                            decode(
                                (0 until 2000)
                                    .flatMap { listOf("p$it" to values, "p$it[]" to "x") }
                                    .toMap(),
                                large,
                            )
                        }
                        refused {
                            decode(
                                (0 until 2000)
                                    .flatMap { listOf("p$it" to values, "p$it[k]" to "x") }
                                    .toMap(),
                                large,
                            )
                        }
                    }
                }
            }

            // An entry that is read and dropped counts like one that is kept.
            it("counts the entries that decode reads and drops") {
                val gaps: List<Any?> = List(1000) { if (it == 0) "v" else Undefined() }
                val facet = MapReadAsList((0 until 1000).associate { "m$it" to gaps[it] })
                val far = options.copy(listLimit = 10_000_000)
                for ((name, keys, pairs) in
                    listOf(
                        Triple("set and list", 115, listOf("p" to linkedSetOf("s"), "[p]" to gaps)),
                        Triple(
                            "map and lazy",
                            115,
                            listOf("p" to mapOf("a" to "x"), "[p]" to Lazy(gaps)),
                        ),
                        Triple("value and lazy", 115, listOf("p" to "x", "[p]" to Lazy(gaps))),
                        Triple("list to map", 115, listOf("p" to gaps, "p[a]" to "x")),
                        Triple(
                            "value and map read as a list",
                            115,
                            listOf("p" to "x", "[p]" to facet),
                        ),
                        Triple(
                            "map read as a list and map",
                            115,
                            listOf("p" to facet, "p[a]" to "x"),
                        ),
                    )) {
                    val input = LinkedHashMap<String, Any?>()
                    for (i in 0 until keys) {
                        for ((key, value) in pairs) input[key.replaceFirst("p", "p$i")] = value
                    }
                    withClue(name) { refused { decode(input, far) } }
                }

                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 115) {
                    input["p$i"] = gaps
                    input["[p$i]"] = listOf("y")
                }
                refused { decode(input, far.copy(parseLists = false)) }
            }

            // One case for each way decode reads a container. Each has about a seventh more keys
            // than
            // the limit lets through, so it returns again if decode stops counting one of its
            // reads.
            it("counts each way Map input makes decode read a container again") {
                val values: List<Any?> = list(1000)
                val holes: List<Any?> = List(1000) { if (it == 0) Undefined() else "v$it" }
                val object1: Map<String, Any?> = map(1000)
                val sorted = TreeMap<String, Any?>(object1)
                val set = LinkedHashSet<Any?>(values)
                val maps =
                    LinkedHashSet<Any?>().apply {
                        for (i in 0 until 1000) add(linkedMapOf("k$i" to "v"))
                    }
                // Sets inside sets: indexing and comparing them hashes what they hold.
                fun nested(member: Any) = linkedSetOf<Any?>(linkedSetOf<Any?>(member))
                val inSets = nested(map(1000))
                val alsoInSets = listOf(linkedSetOf<Any?>(map(1000)))
                val ownInSets = nested(OwnList(values))
                val alsoOwnInSets = listOf(linkedSetOf<Any?>(OwnList(list(1000))))
                val lazyMapsThenValue = Lazy(List(999) { linkedMapOf("k$it" to "v") } + "z")
                val overflow =
                    decode(
                        times(1000) { "a=v$it" },
                        DecodeOptions(parameterLimit = 1001),
                    )["a"]

                val loose = options.copy(strictMerge = false)
                val far = options.copy(listLimit = 10_000_000)

                class Case(
                    val name: String,
                    val keys: Int,
                    val options: DecodeOptions,
                    vararg val entries: Pair<String, Any?>,
                )

                val cases =
                    listOf(
                        Case("list and list", 56, options, "p" to values, "p[0]" to "x"),
                        Case("list and value", 115, options, "p" to values, "[p]" to "x"),
                        Case("list to map", 58, far, "p" to values, "p[a]" to "x"),
                        Case("[] key", 116, far, "p[]" to values),
                        Case("map and list", 116, far, "p[a]" to "x", "p" to values),
                        Case("map and map", 116, options, "p[a]" to "x", "p" to object1),
                        Case("value and list", 115, far, "p" to "x", "[p]" to values),
                        Case("map and set", 58, options, "p[a]" to "x", "p" to set),
                        Case("set and value", 116, options, "p" to set, "[p]" to "x"),
                        Case("set and list", 116, options, "p" to set, "p[]" to "x"),
                        Case("set and maps", 114, far, "p" to maps, "p[0][a]" to "x"),
                        Case("set of maps to map", 58, options, "p" to maps, "p[a]" to "x"),
                        Case(
                            "merged map and value",
                            58,
                            loose,
                            "p[a]" to "x",
                            "p" to object1,
                            "[p]" to "y",
                        ),
                        Case(
                            "merged map and map",
                            58,
                            options,
                            "p[a]" to "x",
                            "p" to object1,
                            "[p]" to mapOf("b" to "y"),
                        ),
                        Case(
                            "merged map and list",
                            58,
                            options,
                            "p[a]" to "x",
                            "p" to object1,
                            "[p]" to listOf("y"),
                        ),
                        Case("sorted map and map", 116, options, "p" to sorted, "p[m0]" to "x"),
                        Case(
                            "sorted map and list",
                            115,
                            options,
                            "p" to sorted,
                            "[p]" to listOf("x"),
                        ),
                        Case(
                            "holes with list parsing off",
                            110,
                            far.copy(parseLists = false),
                            "p" to holes,
                            "[p]" to listOf("y"),
                        ),
                        Case("value and overflow map", 115, options, "p" to "x", "[p]" to overflow),
                        Case("equal sets of maps", 38, options, "p" to inSets, "p[]" to alsoInSets),
                        Case(
                            "lazy with a value at its end",
                            115,
                            far,
                            "p" to lazyMapsThenValue,
                            "p[0][a]" to "x",
                        ),
                        Case(
                            "small set and list",
                            115,
                            far,
                            "p" to linkedSetOf("s"),
                            "[p]" to values,
                        ),
                        Case(
                            "lazy of maps and a set",
                            115,
                            far,
                            "p" to Lazy(List(1000) { linkedMapOf("k$it" to "v") }),
                            "[p]" to linkedSetOf(linkedMapOf("z" to "v")),
                        ),
                        Case(
                            "small set and lazy",
                            115,
                            far,
                            "p" to linkedSetOf("s"),
                            "[p]" to Lazy(values),
                        ),
                        Case(
                            "equal sets of own lists",
                            38,
                            options,
                            "p" to ownInSets,
                            "p[]" to alsoOwnInSets,
                        ),
                    )

                for (case in cases) {
                    val input = LinkedHashMap<String, Any?>()
                    for (i in 0 until case.keys) {
                        for ((key, value) in case.entries) {
                            input[key.replaceFirst("p", "p$i")] = value
                        }
                    }
                    withClue(case.name) { refused { decode(input, case.options) } }
                }
            }

            it("counts each way a custom decoder makes decode read a container again") {
                val values = list(1000)
                val set = LinkedHashSet<Any?>(values)
                val maps =
                    LinkedHashSet<Any?>().apply {
                        for (i in 0 until 1000) add(linkedMapOf("k$i" to "v"))
                    }

                // Into the overflow map that the first values make of one key.
                refused { decode("a=z&".repeat(25) + times(116) { "a=L" }, cached("L" to values)) }
                refused { decode(times(58) { "p$it=W&p$it[a]=x" }, cached("W" to set)) }
                refused { decode(times(58) { "p$it=W&p$it[0]=x" }, cached("W" to maps)) }
                // The overflow map that the values of one key made takes more of them, then is
                // copied.
                refused {
                    decode(
                        "a=z&".repeat(25) + times(58) { "a=L" } + "&a[x]=y",
                        cached("L" to values),
                    )
                }
                // A sorted map with number keys cannot take the key "y", so it is copied again.
                val numbered = TreeMap<Int, String>().apply { for (i in 0 until 1000) put(i, "v") }
                val loose = options.copy(strictMerge = false)
                refused {
                    decode(times(58) { "p$it=T&[p$it]=y" }, cached("T" to numbered, base = loose))
                }
            }

            it("counts an iterable of the caller's that joins an overflow map, reading it once") {
                var reads = 0
                val values = list(1000)
                val lazy = Iterable {
                    reads++
                    values.iterator()
                }
                val first = "a=z&".repeat(25)
                decode(first + "a=L", cached("L" to lazy))
                reads shouldBe 1
                for (value in listOf(lazy, Lazy(values), OwnList(values))) {
                    refused { decode(first + times(116) { "a=L" }, cached("L" to value)) }
                }
            }

            it("counts the holes of a list that is merged under many keys") {
                val holes: List<Any?> = MutableList(100_000) { null }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 5000) {
                    input["p$i"] = holes
                    input["p$i[0]"] = "x"
                }
                refused { decode(input) }
            }

            it("counts a container that holds itself, merged with a deeply nested one") {
                val selfList = list(5000).also { it.add(0, it) }
                val selfMap = map(5000).also { it["s"] = it }
                val lists = nest(20_000, "x") { listOf(it) }
                val maps = nest(20_000, "x") { linkedMapOf("s" to it) }
                refused { decode("a=T&[a]=S", cached("T" to selfList, "S" to lists)) }
                refused { decode("a=T&[a]=S", cached("T" to selfMap, "S" to maps)) }
                refused { decode("a=T&[a]=S", cached("T" to lists, "S" to selfList)) }
                refused { decode("a=T&[a]=S", cached("T" to maps, "S" to selfMap)) }
                refused { decode(linkedMapOf("a" to selfList, "[a]" to lists)) }
            }

            it("counts whether or not limits are set to throw") {
                val values = list(1000)
                val strict = options.copy(listLimit = 10_000_000, throwOnLimitExceeded = true)
                refused {
                    decode(times(500) { "p$it=L&p$it=x" }, cached("L" to values, base = strict))
                }
            }

            it("counts the key scan of the caller's IdentityHashMap") {
                val keyed = java.util.IdentityHashMap<String, Any?>()
                for (i in 0 until 1000) keyed["k$i"] = "v"
                fun input(uses: Int): Map<String, Any?> {
                    val input = LinkedHashMap<String, Any?>()
                    for (i in 0 until uses) input["p$i"] = keyed
                    for (i in 0 until uses) input["p$i[0]"] = "x"
                    return input
                }
                shouldNotThrowAny { decode(input(50)) }
                refused { decode(input(150)) }
            }

            it("reads a caller's list that joins a set without asking its size") {
                val own = UnsizedList(list(1000))
                val values = cached("S" to linkedSetOf<Any?>("s"), "L" to own)
                fun query(uses: Int) = times(uses) { "p$it=S&[p$it]=L" }
                decode(query(30), values) // no throw
                refused { decode(query(150), values) }
            }

            it("does not fail when a set member it hashes or compares cannot tell its size") {
                shouldNotThrowAny {
                    decode(mapOf("a" to linkedSetOf("x"), "a[0]" to UnsizedSet(listOf("u"))))
                    decode(
                        mapOf(
                            "a" to linkedSetOf(UnsizedAlike()),
                            "[a]" to linkedSetOf(UnsizedAlike()),
                        ),
                    )
                }
            }

            it("counts the keys of a sorted overflow map read to append to it") {
                val base = options.copy(allowDots = true, listLimit = 3)
                val values = cached("T" to TreeMap<String, Any?>(map(1000)), base = base)
                fun query(uses: Int) =
                    times(uses) {
                        "p$it[q]=1&p$it[q]=2&p$it[q]=3&p$it[q]=4&[p$it][q]=T&p$it.q=x"
                    }
                decode(query(40), values) // no throw
                refused { decode(query(70), values) }
            }

            it("counts the keys of a sorted conflict map read to append to it") {
                val base = options.copy(allowDots = true)
                val values = cached("T" to TreeMap<String, Any?>(map(1000)), base = base)
                fun query(uses: Int) = times(uses) { "p$it[q][k]=v&p$it[q]=x&[p$it][q]=T&p$it.q=y" }
                decode(query(40), values) // no throw
                refused { decode(query(70), values) }
            }

            it("counts the second copy of a list that a map turns into a conflict map") {
                val values = cached("L" to list(1000), base = options.copy(listLimit = 1_000_000))
                fun query(uses: Int) =
                    times(uses) { "p$it[q][k]=v&p$it[q]=x&[p$it][q]=L&p$it[q][m]=1" }
                decode(query(20), values) // no throw
                refused { decode(query(30), values) }
            }

            it("counts the copy of a target that compares keys by identity from part way on") {
                // Merging the child writes the first string key into the source, an identity map.
                val alias = Any()
                val right = IdentityHashMap<Any?, Any?>().apply { put(alias, listOf("new")) }
                val left = LinkedHashMap<Any?, Any?>(map(1000)).apply { put(alias, right) }
                // 98,500 of the 100,000 entries that may be visited are used up.
                val budget = MergeBudget()
                val twice = arrayListOf<Any?>("t")
                budget.note(twice)
                budget.note(twice)
                budget.spend(Any(), 98_500)
                val state = Utils.CopyState(budget = budget)
                val entries =
                    Utils.copyTopLevelInputEntries(
                        linkedMapOf<String, Any?>("a" to left, "[a]" to right),
                        state,
                    )
                refused {
                    Utils.merge(
                        entries[0].second,
                        entries[1].second,
                        copyState = state,
                        activePairs = HashSet(),
                        budget = budget,
                    )
                }
            }

            it("counts the copy of a sorted target that rejects a key part way on") {
                var reject = false
                val order =
                    Comparator<String> { a, b ->
                        if (reject && (a == "later" || b == "later")) {
                            reject = false
                            throw ClassCastException()
                        }
                        a.compareTo(b)
                    }
                val sorted =
                    TreeMap<String, Any?>(order).apply {
                        putAll(map(1000))
                        put("early", listOf("start"))
                    }
                // Read while the merge is under way, after the order took both keys.
                val streamed = Iterable {
                    reject = true
                    listOf("next").iterator()
                }
                val values =
                    cached("T" to sorted, "M" to linkedMapOf("early" to streamed, "later" to "z"))
                fun query(uses: Int) = times(uses) { "p$it=T&[p$it]=M" }
                decode(query(30), values) // no throw
                refused { decode(query(70), values) }
            }

            it("counts the keys that join a target after it was replaced part way on") {
                var reject = false
                val order =
                    Comparator<String> { a, b ->
                        if (reject && (a == "later" || b == "later")) {
                            reject = false
                            throw ClassCastException()
                        }
                        a.compareTo(b)
                    }
                val sorted = TreeMap<String, Any?>(order).apply { put("early", listOf("start")) }
                val streamed = Iterable {
                    reject = true
                    listOf("next").iterator()
                }
                val large = linkedMapOf<String, Any?>("early" to streamed, "later" to "z")
                large.putAll(map(10_000))
                // Each of the last keys copies the replaced target.
                fun query(keys: Int) = "a=T&[a]=M&b=M&" + times(keys) { "a[x$it]=1" }
                decode(query(2), cached("T" to sorted, "M" to large)) // no throw
                reject = false
                refused { decode(query(100), cached("T" to sorted, "M" to large)) }

                // The same where a source with equal keys replaces the target at its first key.
                val first = String(charArrayOf('k'))
                val second = String(charArrayOf('k'))
                val equalKeys = IdentityHashMap<Any?, Any?>()
                equalKeys[first] = "1"
                equalKeys[second] = "2"
                equalKeys.putAll(map(10_000))
                val plain = linkedMapOf<String, Any?>("y" to "1")
                val values = cached("T" to plain, "M" to equalKeys)
                decode(query(2), values) // no throw
                refused { decode(query(100), values) }
            }

            it("counts all that a member of a set reads to hash or compare itself") {
                fun large() = map(20_000)
                val shared = large()
                fun input(uses: Int, member: () -> Any?) =
                    (0 until uses).associate<Int, String, Any?> { "p$it" to setOf("x") } +
                        (0 until uses).associate { "[p$it]" to member() }
                fun sorted(value: Any?) = TreeMap<String, Any?>(mapOf("a" to value))

                decode(input(2) { listOf(sorted(shared)) }) // no throw
                refused { decode(input(100) { listOf(sorted(shared)) }) }
                val equal = large()
                refused { decode(input(100) { listOf(sorted(shared), sorted(equal)) }) }

                var nested: Any = sorted("1")
                repeat(22) {
                    val inner = nested
                    nested = TreeMap<String, Any?>(mapOf("a" to inner, "b" to inner))
                }
                refused { decode(input(1) { listOf(nested) }) }

                // A container can be a key as well.
                val set = setOf(mapOf(shared to "v"))
                refused { decode(times(100) { "p$it=S&p$it[]=x" }, cached("S" to set)) }
            }

            it("counts the walk of a set member that is never hashed") {
                // The one member of a set is told apart from nothing, so only the walk reads it.
                val set = linkedSetOf<Any?>(list(1000))
                fun input(uses: Int): Map<String, Any?> =
                    (0 until uses).associate<Int, String, Any?> { "p$it" to set } +
                        (0 until uses).associate { "[p$it]" to emptySet<Any?>() } +
                        (0 until uses).associate { "p$it[k]" to "x" }
                decode(input(90)) // no throw
                refused { decode(input(150)) }
            }

            it("counts the keys of a sorted overflow map that a decoder hands back") {
                fun values() =
                    cached(
                        "O" to sortedOverflow(TreeMap<String, Any?>(map(1000))),
                        base = options.copy(listLimit = 3),
                    )
                fun query(uses: Int) = times(uses) { "p$it=O&p$it=x" }
                decode(query(70), values()) // no throw
                refused { decode(query(150), values()) }
            }

            it("counts the copy of a sorted overflow map that cannot take the next key") {
                val order =
                    Comparator<String> { a, b ->
                        a.removePrefix("+").compareTo(b.removePrefix("+"))
                    }
                val overflow =
                    sortedOverflow(TreeMap<String, Any?>(order).apply { putAll(map(1000)) })
                // The next free index is 4, and the order takes "+4" for it.
                overflow["+4"] = "taken"
                val values = cached("O" to overflow, base = options.copy(listLimit = 3))
                fun query(uses: Int) = times(uses) { "p$it=O&p$it=x" }
                decode(query(40), values) // no throw
                refused { decode(query(70), values) }
            }

            it("scans a map it copied for a String key once, not for every merge") {
                var scans = 0
                val target =
                    object : IdentityHashMap<Any?, Any?>() {
                        override val keys: MutableSet<Any?>
                            get() = super.keys.also { scans++ }
                    }
                val key = "k"
                target[Any()] = "v"
                target[key] = "v"
                val state = Utils.CopyState()
                state.copiedContainers.add(target)
                fun merge() {
                    val source = IdentityHashMap<Any?, Any?>().apply { put(key, "x") }
                    Utils.merge(target, source, DecodeOptions(), state) shouldBeSameInstanceAs
                        target
                }

                merge()
                scans = 0
                merge()

                scans shouldBe 0
            }

            it("counts every element of an identity set whose elements are all equal") {
                val shared =
                    java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
                repeat(1_000) { shared.add(String(charArrayOf('v'))) }
                shared.size shouldBe 1_000
                // As the source joined to a text, a list and a set, and as the target of each.
                val shapes =
                    listOf<(Int) -> List<Pair<String, Any>>>(
                        { listOf("p$it" to "a", "[p$it]" to shared) },
                        { listOf("p$it" to listOf("a"), "[p$it]" to shared) },
                        { listOf("p$it" to setOf("a"), "[p$it]" to shared) },
                        { listOf("p$it" to shared, "[p$it]" to "a") },
                        { listOf("p$it" to shared, "[p$it]" to listOf("a")) },
                        { listOf("p$it" to shared, "[p$it]" to setOf("a")) },
                    )

                for (shape in shapes) {
                    fun input(uses: Int) = (0 until uses).flatMap(shape).toMap()
                    decode(input(80), DecodeOptions(listLimit = 1_000_000)) // no throw
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(input(120), DecodeOptions(listLimit = 1_000_000))
                    }
                }
            }

            // Only counting would ask for it here: the collections are never read or merged.
            it("does not ask a caller's collection for its size only to count it") {
                val own = SizeCounting(listOf("u", "v"))
                var asked = 0
                // A view of the JDK over a map of the caller's own type.
                val view =
                    java.util.Collections.newSetFromMap(
                        object : java.util.HashMap<Any?, Boolean>() {
                            @Suppress("PROPERTY_HIDES_JAVA_FIELD")
                            override val size: Int
                                get() {
                                    asked++
                                    return super.size
                                }
                        },
                    )
                view.add("u")
                val shared = list(1000)
                val input = LinkedHashMap<String, Any?>()
                input["big"] = list(20_000)
                input["own"] = own
                input["view"] = view
                for (i in 0 until 101) {
                    input["p$i"] = shared
                    input["p$i[k]"] = "x"
                }
                asked = 0
                decode(input)
                own.asked shouldBe 0
                asked shouldBe 0
            }

            it("walks below a set member without asking for a size") {
                val member = OwnSet(listOf(UnsizedSet(listOf("v"))))
                val input =
                    linkedMapOf<String, Any?>(
                        "a" to linkedSetOf<Any?>(member),
                        "[a]" to "x",
                        "a[k]" to "y",
                    )
                shouldNotThrowAny { decode(input) }
            }

            it("counts what the walk below a set member reads") {
                val member = OwnSet(listOf(OwnSet(list(1000))))
                fun input(uses: Int): Map<String, Any?> {
                    val input = LinkedHashMap<String, Any?>()
                    for (i in 0 until uses) {
                        input["p$i"] = linkedSetOf<Any?>(member)
                        input["[p$i]"] = "x"
                        input["p$i[k]"] = "y"
                    }
                    return input
                }
                shouldNotThrowAny { decode(input(50)) }
                refused { decode(input(150)) }
            }

            // 150 uses of a shared list of 1,000 are over the floor and need the larger input.
            it("counts what it read of the caller's own collection as input") {
                val shared = list(1000)
                fun input(first: Any?): Map<String, Any?> {
                    val input = LinkedHashMap<String, Any?>()
                    input["big"] = first
                    for (i in 0 until 150) {
                        input["p$i"] = shared
                        input["p$i[k]"] = "x"
                    }
                    return input
                }
                shouldNotThrowAny { decode(input(OwnList(list(40_000)))) }
                shouldNotThrowAny { decode(input(OwnMap(map(40_000)))) }
                refused { decode(input("x")) }
            }

            // The limit is ten times the input, so the message tells how large the input was taken.
            // Read once, its 200,000 entries are 200,000 of the input, so they may be visited.
            it("takes what it reads of a lazy value as input") {
                val texts = List(200_000) { "v$it" }
                val lazy = Iterable { texts.iterator() }
                val twice = listOf("t")
                for (shape in
                    listOf(
                        mapOf("p" to "a", "[p]" to lazy),
                        mapOf("p" to listOf("a"), "[p]" to lazy),
                        mapOf("p" to lazy, "p[k]" to "a"),
                    )) {
                    decode(mapOf("x" to twice, "y" to twice) + shape) // no throw
                }
                decode("x=T&y=T&p=V&p=a", cached("T" to twice, "V" to lazy)) // no throw
            }

            it("takes the caller's own containers to be as large as plain ones") {
                val shared = list(1000)
                val items = list(20_000)
                fun input(key: String, first: Any?): Map<String, Any?> {
                    val input = LinkedHashMap<String, Any?>()
                    input[key] = first
                    for (i in 0 until 400) {
                        input["p$i"] = shared
                        input["p$i[k]"] = "x"
                    }
                    return input
                }
                fun message(input: Map<String, Any?>): String? =
                    shouldThrow<IndexOutOfBoundsException> { decode(input) }.message

                message(OwnMap(input("a", items))) shouldBe message(input("a", items))
                message(input("a[]", OwnSet(items))) shouldBe
                    message(input("a[]", LinkedHashSet(items)))
            }

            it("does not count a queue that is joined to a value as one entry") {
                val queue = java.util.ArrayDeque<Any?>(list(20_000))
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 150) {
                    input["p$i"] = queue
                    input["[p$i]"] = "x"
                }
                shouldNotThrowAny { decode(input) }
            }

            it("notices a set that is met again inside new containers") {
                val numbers = LinkedHashSet<Any?>().apply { for (i in 0 until 20_000) add(i) }
                val query = times(333) { "p$it=W&p$it=W&p$it[0][k]=x" }
                refused { decode(query, fresh("W" to { mutableListOf<Any?>(numbers) })) }
                refused { decode(query, fresh("W" to { Lazy(listOf(numbers)) })) }
            }
        }

        describe("merge limit, for ordinary input") {
            val thousand = list(1000)
            val shapes =
                listOf(
                    "a=L" to options,
                    "a[]=L" to options,
                    "p{i}=L&p{i}=x" to options,
                    "p{i}[]=L" to options,
                    "p{i}[0]=L" to options,
                    "a[]y=L" to options.copy(listLimit = 10_000_000),
                    "a[][]y=L" to options.copy(listLimit = 10_000_000),
                )

            it("returns a cached list of 1,000 that is used 50 times") {
                for ((shape, base) in shapes) {
                    val query = times(50) { shape.replace("{i}", "$it") }
                    withClue(shape) {
                        shouldNotThrowAny { decode(query, cached("L" to thousand, base = base)) }
                    }
                }
                shouldNotThrowAny {
                    decode(
                        times(95) { "a=L" },
                        cached("L" to thousand, base = options.copy(comma = true)),
                    )
                }
                shouldNotThrowAny { decode((0 until 50).associate { "p$it[]" to thousand }) }
                shouldNotThrowAny {
                    decode(
                        (0 until 45)
                            .flatMap { listOf("p$it" to thousand, "p$it[]" to "x") }
                            .toMap(),
                    )
                }
            }

            it("returns the same shapes with a new container for every value") {
                for ((shape, base) in shapes) {
                    val query = times(500) { shape.replace("{i}", "$it") }
                    withClue(shape) {
                        shouldNotThrowAny {
                            decode(query, fresh("L" to { list(1000) }, base = base))
                        }
                    }
                }
            }

            it("returns many keys next to one small container that repeats") {
                val small = linkedMapOf("k" to "v")
                decode(times(2000) { "p$it[x]=1" } + "&a=S&b=S", cached("S" to small)).size shouldBe
                    2002

                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 2000) input["p$i[x]"] = "1"
                input["a"] = small
                input["b"] = small
                decode(input).size shouldBe 2002
            }

            it("returns a large query next to an empty container that repeats") {
                val empty =
                    cached("E" to mutableListOf<Any?>(), base = options.copy(listLimit = 1_000_000))
                decode("x=E&y=E&" + times(110_000) { "a=1" }, empty).size shouldBe 3
                decode("x=E&y=E&a=" + "1,".repeat(110_000) + "1", empty.copy(comma = true))
                    .size shouldBe 3
            }

            it("returns sparse lists next to a container that repeats") {
                val far =
                    cached("E" to mutableListOf<Any?>(), base = options.copy(listLimit = 200_000))
                shouldNotThrowAny { decode("x=E&y=E&a[150000]=x&a[]=y", far) }

                val limit = options.copy(listLimit = 1000)
                shouldNotThrowAny {
                    decode(
                        "x=E&y=E&a[999]=x&a=y&" + times(990) { "a[${998 - it}]=v" },
                        cached("E" to mutableListOf<Any?>(), base = limit),
                    )
                }

                val repeated = emptyMap<String, Any?>()
                val input = linkedMapOf<String, Any?>("x" to repeated, "y" to repeated)
                input["a[999]"] = "x"
                input["a"] = "y"
                for (i in 998 downTo 9) input["a[$i]"] = "v"
                shouldNotThrowAny { decode(input, limit) }
            }

            it("takes a long key of the query as input wherever it stands") {
                val long = "k".repeat(20_000)
                val uses = times(150) { "a=L" }
                for (query in
                    listOf("$long=1&$uses", "$uses&$long=1", "$uses&$long", "$uses&[=$long]=1")) {
                    shouldNotThrowAny { decode(query, cached("L" to list(1000))) }
                }
                // Twice the same key counts once, read or not.
                refused { decode("$uses&$uses&$long=1&$long=2", cached("L" to list(1000))) }
            }

            it("takes the values of the query as input wherever they stand") {
                val uses = times(150) { "a=L" }
                for (values in
                    listOf(
                        times(20_000) { "x=1" },
                        times(20_000) { "x" },
                        times(20_000) { "x$it=1" },
                    )) {
                    shouldNotThrowAny { decode("$values&$uses", cached("L" to list(1000))) }
                    shouldNotThrowAny { decode("$uses&$values", cached("L" to list(1000))) }
                }
                val items = "x=" + "1,".repeat(20_000) + "1"
                val comma = cached("L" to list(1000), base = options.copy(comma = true))
                shouldNotThrowAny { decode("$items&$uses", comma) }
                shouldNotThrowAny { decode("$uses&$items", comma) }
            }

            it("reads a lazy iterable once, also when it is joined with a set") {
                var reads = 0
                val lazy = Iterable {
                    reads++
                    list(10).iterator()
                }
                val small = linkedMapOf("k" to "v")
                decode(
                    linkedMapOf("x" to small, "y" to small, "p" to linkedSetOf("s"), "[p]" to lazy),
                )
                reads shouldBe 1
            }

            it("takes long keys of Map input as input") {
                val values: List<Any?> = list(1000)
                val pad = "k".repeat(1100)
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 120) {
                    input["$pad$i"] = values
                    input["$pad$i[0]"] = "x"
                }
                shouldNotThrowAny { decode(input) }
            }

            it("takes the comma items of Map input as input") {
                val values: List<Any?> = list(1000)
                val input = LinkedHashMap<String, Any?>()
                input["x"] = "1,".repeat(20_000) + "1"
                for (i in 0 until 150) input["p$i[]"] = values
                shouldNotThrowAny { decode(input, options.copy(comma = true)) }
                refused { decode(input) }
            }

            it("is not failed by a dropped container that cannot be read") {
                val broken =
                    object : AbstractCollection<Any?>() {
                        override val size: Int
                            get() = error("no size")

                        override fun iterator(): Iterator<Any?> = error("no items")
                    }
                val first =
                    cached(
                        "B" to broken,
                        "L" to list(1000),
                        base = options.copy(duplicates = Duplicates.FIRST),
                    )
                shouldNotThrowAny { decode("a=1&a=B", first) }
                refused { decode("a=1&a=B&" + times(500) { "p$it=L&p$it[0]=x" }, first) }
            }

            it("does not take the copy decode makes for a second use of what it holds") {
                val input = LinkedHashMap<String, Any?>()
                input["b[k]"] = "z"
                input["b"] = Lazy(listOf(OwnList(listOf(linkedSetOf<Any?>("y")))))
                input["c[k]"] = "z"
                input["c"] = Lazy(listOf(OwnMap(mapOf("s" to linkedSetOf<Any?>("y")))))
                // Each merge into a sorted map reads all its keys, which soon passes the limit.
                input["a"] = TreeMap<String, Any?>(map(1000))
                for (i in 0 until 200) input["a[k$i]"] = "x"
                shouldNotThrowAny { decode(input) }
            }

            it("does not count what the query adds to a set") {
                val shared = linkedMapOf("k" to "v")
                val query = "b=M&c=M&a=S&" + times(1000) { "a[$it]=x$it" }
                val far = options.copy(listLimit = 10_000_000)
                shouldNotThrowAny {
                    decode(query, cached("S" to linkedSetOf("s"), "M" to shared, base = far))
                }
            }

            it("returns when the caller's own collection is met once") {
                val once = OwnList(list(60_000))
                shouldNotThrowAny {
                    decode(
                        "x=E&y=E&a=W&a[0]=x",
                        cached("W" to once, "E" to mutableListOf<Any?>()),
                    )
                }
            }

            it("asks a caller's list for its size no more often than without counting") {
                fun calls(budget: MergeBudget?): List<String> {
                    val calls = mutableListOf<String>()
                    val source =
                        object : AbstractList<Any?>() {
                            override val size: Int
                                get() = 2.also { calls.add("size") }

                            override fun get(index: Int): Any = "x".also { calls.add("get $index") }
                        }
                    Utils.merge(
                        mutableListOf<Any?>("a"),
                        source,
                        DecodeOptions(),
                        Utils.CopyState(),
                        budget = budget,
                    )
                    return calls
                }

                calls(MergeBudget()) shouldBe calls(null)
            }

            it("asks a caller's list no more often where a value turns it into a map") {
                fun calls(budget: MergeBudget?): Int {
                    var calls = 0
                    val target =
                        object : ArrayList<Any?>(listOf("a", "b")) {
                            override val size: Int
                                get() {
                                    calls++
                                    return super.size
                                }
                        }
                    Utils.merge(
                        target,
                        "x",
                        DecodeOptions(listLimit = 1),
                        Utils.CopyState(),
                        budget = budget,
                    )
                    return calls
                }

                calls(MergeBudget()) shouldBe calls(null)
            }

            it("still sees a container met twice inside a caller's list that a merge reads") {
                // Merging into a sorted map reads all its keys, which soon passes the limit.
                val query = "c[0]=z&c=W&a=T&" + times(200) { "a[k$it]=x" }
                fun returning(first: Any, second: Any): DecodeOptions =
                    fresh(
                        "W" to { OwnList(listOf(first, second)) },
                        "T" to { TreeMap<String, Any?>(map(1000)) },
                    )
                val once = linkedMapOf("k" to "v")

                shouldNotThrowAny { decode(query, returning(once, linkedMapOf("k" to "v"))) }
                refused { decode(query, returning(once, once)) }
            }

            it("takes what it reads of a caller's set as input, whether it can tell its size") {
                val items = list(20_000)
                val kinds: List<Pair<String, () -> Any>> =
                    listOf(
                        "set" to { LinkedHashSet(items) },
                        "caller's set" to { OwnSet(items) },
                        "set that cannot tell its size" to { UnsizedSet(items) },
                    )
                // Each use reads the one container again.
                val shapes: List<Pair<String, (Int, Any) -> Map<String, Any?>>> =
                    listOf(
                        "after a value" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any?> { "p$it" to "v" } +
                                    (0 until uses).associate { "[p$it]" to shared }
                            },
                        "before a value" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any?> { "p$it" to shared } +
                                    (0 until uses).associate { "[p$it]" to "v" }
                            },
                        "into a map" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any?> { "p$it[k]" to "v" } +
                                    (0 until uses).associate { "p$it" to shared }
                            },
                    )
                // The most uses of one container that decode accepts.
                fun accepted(build: (Int) -> Map<String, Any?>): Int =
                    (1..30)
                        .takeWhile { uses ->
                            try {
                                decode(build(uses))
                                true
                            } catch (_: IndexOutOfBoundsException) {
                                false
                            }
                        }
                        .size
                for ((shape, build) in shapes) {
                    val ordinary = LinkedHashSet(items)
                    val expected = accepted { build(it, ordinary) }
                    withClue(shape) { (expected in 1..29) shouldBe true }
                    for ((kind, make) in kinds) {
                        val shared = make()
                        withClue("$kind $shape") {
                            accepted { build(it, shared) } shouldBe expected
                        }
                    }
                }
            }

            it("takes a key of the query as written for what a decoder has not been asked yet") {
                // The decoder makes the first key longer than all of the query that follows it.
                val long = "z".repeat(100_000)
                val shared = list(1_000)
                val decoder = Decoder { value, _, _ ->
                    when (value) {
                        "k" -> long
                        "L" -> shared
                        else -> value
                    }
                }
                val query = "k=1&" + times(1_100) { "p$it=L&p$it=x" } + "&" + times(30_000) { "a" }

                decode(query, options.copy(decoder = decoder)).size shouldBe 1_102
            }

            it("takes a container that is the key of a map as input") {
                fun keyed(key: Any?) = linkedSetOf<Any?>(mapOf(key to "v"))
                val query = "x=E&y=E&p=S&p[]=x&q=T&q[]=x"
                fun values(first: Any?, second: Any?) =
                    cached("E" to list(0), "S" to keyed(first), "T" to keyed(second))

                decode(query, values(list(60_000), list(60_000))).size shouldBe 4

                // One that is the key of several maps is in several places, and is input once.
                val shared = list(5_000)
                fun sets(count: Int): DecodeOptions {
                    val decoder = Decoder { value, _, _ ->
                        if (value == "S") keyed(shared) else value
                    }
                    return options.copy(decoder = decoder).also {
                        decode(times(count) { "p$it=S&p$it[]=x" }, it)
                    }
                }
                sets(15) // no throw
                refused { sets(40) }
            }

            it("notices a container of map input that repeats only as a key") {
                fun input(first: Any?, second: Any?) =
                    linkedMapOf<Any?, Any?>(
                        "x" to mapOf(first to "v"),
                        "y" to mapOf(second to "v"),
                        "a" to TreeMap<String, Any?>(map(1_000)),
                    ) + (0 until 200).associate { "a[k$it]" to "x" }
                val key = list(1)

                decode(input(key, list(1))).size shouldBe 3 // no throw
                refused { decode(input(key, key)) }

                // The same inside maps of the caller's own type, also one that yields its keys.
                class Own(key: Any?) : LinkedHashMap<Any?, Any?>(mapOf(key to "v"))
                class Yielding(private val key: Any?) : AbstractMap<Any?, Any?>(), Iterable<Any?> {
                    override val entries
                        get() = mapOf(key to "v").entries

                    override fun iterator(): Iterator<Any?> = listOf(key).iterator()
                }
                for (map in listOf<(Any?) -> Any?>({ Own(it) }, { Yielding(it) })) {
                    decode(input("k", "l") + mapOf("x" to map(key))) // no throw
                    refused { decode(input("k", "l") + mapOf("x" to map(key), "y" to map(key))) }
                }

                // The same for a key of the input itself.
                val top = input("k", key) + mapOf(key to "v")
                refused { decode(top) }
            }

            it("takes a key as decoded once it is read, however often the limit is met") {
                // The limit is met first with only half of the query's own input read, and again
                // once a key that was decoded to a long one is.
                val long = "z".repeat(30_000)
                val shared = list(1_000)
                val decoder = Decoder { value, _, _ ->
                    when (value) {
                        "k" -> long
                        "L" -> shared
                        else -> value
                    }
                }
                fun query(uses: Int) =
                    times(120) { "a=L" } +
                        "&k=1&" +
                        times(uses) { "a=L" } +
                        "&" +
                        times(30_000) { "x=1" }

                decode(query(300), options.copy(decoder = decoder)) // no throw
                refused { decode(query(700), options.copy(decoder = decoder)) }
            }

            it("takes a queue in a set as hashed without being read") {
                val queue = java.util.ArrayDeque<Any?>(list(5_000))
                for (member in listOf<Any>(queue, mapOf(queue to "v"), mapOf("k" to queue))) {
                    val set = java.util.Collections.singleton(member)
                    decode(times(200) { "p$it=S&p$it[]=x" }, cached("S" to set)).size shouldBe 200
                }
            }

            it("does not ask a caller's list under empty bracket segments for its size") {
                val list =
                    object : ArrayList<Any?>() {
                        override val size: Int
                            get() = throw UnsupportedOperationException("size")
                    }
                list.add("x")

                // The key is decoded, so the value is not wrapped in a list of its own first.
                val decoder = cached("L" to list, "k" to "a[]")
                (decode("k=L", decoder)["a"] as List<*>).size shouldBe 1
            }

            it("does not ask a caller's container for its size through a view of it") {
                var calls = 0
                val tree =
                    object : TreeMap<String, Any?>() {
                        override val size: Int
                            get() {
                                calls++
                                throw UnsupportedOperationException("size")
                            }
                    }
                tree["k"] = "v"
                val views =
                    listOf(
                        tree.values,
                        tree.keys,
                        tree.entries,
                        tree.navigableKeySet(),
                        tree.descendingMap().values,
                    )
                for ((n, view) in views.withIndex()) {
                    withClue(n) {
                        decode("a=V", cached("V" to view)).size shouldBe 1
                        decode(linkedMapOf("a" to view)).size shouldBe 1
                        // Also where the limit is passed, and the input is measured for it.
                        refused {
                            decode(
                                "v=V&" + times(500) { "p$it=L&p$it=x" },
                                cached("V" to view, "L" to list(5000)),
                            )
                        }
                    }
                }
                calls shouldBe 0
            }

            it("does not run a comparator through a range view of a TreeSet") {
                var armed = false
                var calls = 0
                val set =
                    java.util.TreeSet<String> { a, b ->
                        if (armed) {
                            calls++
                            throw UnsupportedOperationException("compare")
                        }
                        a.compareTo(b)
                    }
                set.add("a")
                set.add("b")
                set.add("c")
                val views =
                    listOf(
                        set.subSet("a", true, "c", true),
                        set.headSet("c", true),
                        set.tailSet("a", true),
                    )
                armed = true
                for ((n, view) in views.withIndex()) {
                    withClue(n) {
                        decode("a=V", cached("V" to view)).size shouldBe 1
                        decode(linkedMapOf("a" to view)).size shouldBe 1
                        refused {
                            decode(
                                "v=V&" + times(500) { "p$it=L&p$it=x" },
                                cached("V" to view, "L" to list(5000)),
                            )
                        }
                    }
                }
                calls shouldBe 0
            }

            it("does not count a list-limit scan when a positional merge produces a set") {
                val maps =
                    LinkedHashSet<Any?>().apply {
                        for (i in 0 until 1000) add(linkedMapOf("k$i" to "v"))
                    }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 50) {
                    input["p$i"] = maps
                    input["p$i[0][z]"] = "x"
                }
                shouldNotThrowAny { decode(input) }
            }

            it("takes the input further on in the query once") {
                val key = "k".repeat(20_000)
                val options =
                    cached("L" to list(1_000)).copy(comma = true, parameterLimit = 100_000)
                fun uses(from: Int, until: Int) =
                    (from until until).joinToString("&") { "p$it=L&p$it=x" }

                for (part in
                    listOf("$key=1", times(20_000) { "x=1" }, "x=" + "1,".repeat(20_000))) {
                    for (query in
                        listOf(
                            "$part&${uses(0, 350)}",
                            "${uses(0, 120)}&$part&${uses(120, 350)}",
                            "${uses(0, 350)}&$part",
                        )) {
                        refused { decode(query, options) }
                    }
                }
                // A key counts once, also where one part with it is read and one is not.
                refused { decode("$key=1&${uses(0, 350)}&$key=2", options) }

                // Once the query is read, an encoded key counts as decoded, also on flat queries.
                val encoded = "%6B".repeat(20_000)
                val decoding =
                    options.copy(
                        decoder =
                            Decoder { value, charset, kind ->
                                if (kind != DecodeKind.KEY && value == "L") list(1_000)
                                else Utils.decode(value, charset)
                            },
                    )
                val shared = list(1_000)
                val decodingShared =
                    options.copy(
                        decoder =
                            Decoder { value, charset, kind ->
                                if (kind != DecodeKind.KEY && value == "L") shared
                                else Utils.decode(value, charset)
                            },
                    )
                for (query in
                    listOf(
                        "$encoded=1&${uses(0, 400)}",
                        "${uses(0, 120)}&$encoded=1&${uses(120, 400)}",
                        "${uses(0, 400)}&$encoded=1",
                    )) {
                    refused { decode(query, decodingShared) }
                }
                shouldNotThrowAny { decode("${uses(0, 200)}&$encoded=1", decoding) }
            }

            it("notices repeated containers yielded by a map that is also iterable") {
                val shared = list(5_000)
                class DualMap(
                    private val mapPart: Map<String, Any?>,
                    private val listPart: List<Any?>,
                ) : AbstractMap<String, Any?>(), Iterable<Any?> {
                    override val entries: Set<Map.Entry<String, Any?>>
                        get() = mapPart.entries

                    override fun iterator(): Iterator<Any?> = listPart.iterator()
                }
                val fresh = LinkedHashMap<String, Any?>()
                for (i in 0 until 500) {
                    fresh["p$i[]"] = DualMap(emptyMap(), listOf(shared))
                    fresh["p$i[0][k]"] = "x"
                }
                refused { decode(fresh) }

                val single = LinkedHashMap<String, Any?>()
                single["d[]"] = DualMap(mapOf("k" to shared), List(100) { shared })
                for (i in 0 until 100) single["d[$i][z]"] = "x"
                refused { decode(single, DecodeOptions(listLimit = 200)) }
            }

            it("notices a repeated container read by positional lookup of a lazy iterable") {
                val repeated = mapOf("k" to "v")
                val items = List<Any?>(20_000) { repeated } + "z"
                val one = { listOf(mapOf("k" to "x")) }
                val levels =
                    linkedMapOf<String, Any>("a" to Iterable { items.iterator() }, "[a]" to one())
                for (level in 1..100) levels["a" + "[0]".repeat(level)] = one()
                refused { decode(levels, DecodeOptions(depth = 200)) }
            }

            it("notices a repeated container behind the member that ends a search") {
                // The search for maps stops at the first member, which must not hide the second.
                val shared = list(5_000)
                val sources =
                    listOf<(List<Any?>) -> Any>(
                        { Iterable { it.iterator() } },
                        { java.util.concurrent.ConcurrentLinkedQueue(it) },
                    )
                for (source in sources) {
                    fun input(value: () -> Any?) =
                        LinkedHashMap<String, Any?>().apply {
                            for (i in 0 until 500) {
                                put("p$i", source(listOf("z", value())))
                                put("[p$i]", listOf(mapOf("k" to "x")))
                                put("p$i[0][y]", "x")
                                put("p$i[0][1][k]", "x")
                            }
                        }
                    refused { decode(input { shared }) }
                    shouldNotThrowAny { decode(input { list(5_000) }) }
                }
            }

            it("takes what a search read before it stopped as input") {
                val members = List<Any?>(150_000) { Undefined() } + "z"
                val small = list(10)
                val input = LinkedHashMap<String, Any?>()
                for (use in listOf("p", "q")) {
                    input[use] = small
                    input["$use[k]"] = "x"
                }
                input["a"] = Iterable { members.iterator() }
                input["a[0][k]"] = "x"
                shouldNotThrowAny { decode(input) }
            }

            it("counts what a map holds, not how often the same keys joined it") {
                val shared = linkedMapOf<String, Any?>("k" to "")
                val query = times(5_000) { "[a]$it=M" }
                val structured = (0 until 5_000).associate { "[a]$it" to shared }

                val once = decode("[a]0=M&[a]1=M", cached("M" to shared))
                decode(query, cached("M" to shared)) shouldBe once
                decode(structured) shouldBe once

                // Other keys do grow it, and each merge of a query copies it.
                val growing = times(500) { "[a]$it=K$it&[b]$it=M" }
                val maps = Array(500) { "K$it" to linkedMapOf<String, Any?>("k$it" to "v") }
                refused { decode(growing, cached("M" to shared, *maps)) }
            }

            it("counts what a shared container of map input grew to") {
                fun under(keys: Int, vararg shared: Any) =
                    (0 until keys).associate { "[a]$it" to shared[it % shared.size] }
                fun map(value: Any?) = linkedMapOf<String, Any?>("k" to value)

                for (options in listOf(DecodeOptions(), DecodeOptions(listLimit = 10_000_000))) {
                    refused { decode(under(22, map("v")), options) }
                    refused { decode(under(22, map(map("v"))), options) }
                    refused { decode(under(22, listOf(map("v"))), options) }
                    refused { decode(under(22, setOf(map("v"))), options) }
                    refused { decode(under(22, map(listOf("v"))), options) }
                    // Two maps that take turns grow each other.
                    val x = map("v")
                    val y = map("w")
                    val turns =
                        (0 until 40).associate {
                            "[${"ab"[it % 2]}]$it" to if (it % 4 < 2) x else y
                        }
                    refused { decode(turns, options) }
                }
                shouldNotThrowAny { decode(under(5, map("v"))) }
                // A set that meets itself does not grow.
                decode(under(1_000, map(setOf("v")))) shouldBe
                    mapOf("a" to mapOf("k" to setOf("v")))

                // Plain values that meet under one key are input once, next to a repeat too.
                val empty = emptyList<Any?>()
                val plain = (0 until 1_000).associate { "[a]$it" to map("v$it") }
                shouldNotThrowAny {
                    decode(
                        plain + mapOf("x" to empty, "y" to empty),
                        DecodeOptions(listLimit = 1_000_000),
                    )
                }
            }

            it("keeps the list options next to a repeated container") {
                val shared = linkedMapOf<String, Any?>("k" to "v")
                val strict =
                    cached("M" to shared, base = options.copy(listLimit = 2))
                        .copy(
                            throwOnLimitExceeded = true,
                        )
                decode("a=M&a=M", strict) shouldBe mapOf("a" to listOf(shared, shared))
                shouldThrow<IndexOutOfBoundsException> { decode("a=M&a=M&a=M", strict) }
                    .message shouldContain "List limit exceeded"

                val empty = cached("M" to shared).copy(allowEmptyLists = true)
                decode("x=M&y=M&a[]=", empty) shouldBe
                    mapOf("x" to shared, "y" to shared, "a" to emptyList<Any?>())
            }

            it("counts the search of a list for its first gap") {
                val empty = emptyList<Any?>()
                fun input(merges: Int) =
                    linkedMapOf<String, Any?>(
                            "x" to empty,
                            "y" to empty,
                            "a" to List(20_000) { "v" },
                            "a[20001]" to "tail",
                        )
                        .apply { repeat(merges) { put("a[0]$it", "x") } }

                val wide = DecodeOptions(listLimit = 1_000_000)
                refused { decode(input(30), wide) }
                shouldNotThrowAny { decode(input(5), wide) }
                // Without a repeat nothing is counted.
                shouldNotThrowAny { decode(input(30) - "y", wide) }
            }

            it("does not take what decode reads again for a repeated container") {
                // Only a list with gaps is read at each merge here. No container is in two places.
                val gaps = List<Any?>(20_000) { if (it < 900) "v$it" else Undefined() }
                val entries = mapOf("k" to setOf("v"))
                for (values in listOf(ValuesMap(entries), MapReadAsList(entries))) {
                    val input =
                        mapOf<String, Any>("i[]" to values, "a" to gaps) +
                            (0 until 30).associate { "a[$it]" to "x" }
                    shouldNotThrowAny { decode(input, DecodeOptions(listLimit = 1_000)) }
                }
            }

            it("merges a list that can only be iterated once") {
                val items = listOf<Any?>("v1", "v2")
                for ((query, expected) in
                    listOf(
                        "a[0]=x&a=L" to listOf("x", "v1", "v2"),
                        "a=x&a=L" to listOf("x", "v1", "v2"),
                        "a[1]=x&a=L" to listOf("v1", "x", "v2"),
                        "a=L&a[0]=x" to listOf("v1", "v2", "x"),
                    )) {
                    var iterations = 0
                    val once =
                        object : AbstractList<Any?>() {
                            override val size: Int
                                get() = items.size

                            override fun get(index: Int): Any? = items[index]

                            override fun iterator(): Iterator<Any?> {
                                check(++iterations == 1) { "iterated twice" }
                                return items.iterator()
                            }
                        }
                    withClue(query) { decode(query, cached("L" to once))["a"] shouldBe expected }
                }
            }

            it("does not count a list in full where the search for holes stops early") {
                val empty = mutableListOf<Any?>()
                val sparse = MutableList<Any?>(20_000) { if (it == 0) Undefined() else "v$it" }
                val input = LinkedHashMap<String, Any?>()
                input["x"] = empty
                input["y"] = empty
                input["a"] = sparse
                for (i in 1..12) input["a[$i]"] = "u$i"

                shouldNotThrowAny { decode(input, options.copy(listLimit = 30_000)) }
                // Without a hole the search reads all of the list, each time.
                sparse[0] = "v0"
                refused { decode(input, options.copy(listLimit = 30_000)) }
            }

            it("counts the keys of a map tried in the order of a sorted map merged into it") {
                // The number cannot be ordered with the strings, so the map is kept as it is.
                val left = map(10_000)
                val right = TreeMap<Any?, Any?>().apply { put(0, "x") }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 500) {
                    input["p$i"] = left
                    input["[p$i]"] = right
                }
                refused { decode(input) }
            }

            it("copies a list once for a run of empty bracket segments") {
                val values = list(200_000)
                val deep = options.copy(depth = 100, listLimit = 10_000_000)
                // A copy for each segment would take more than 80 MB.
                val map = linkedMapOf<String, Any?>("a" + "[]".repeat(100) to values, "b" to values)
                (allocatedBy { decode(map, deep) } < 30_000_000) shouldBe true
                // The list a repeated key is combined into is not copied either.
                val withList = cached("L" to values, "k" to "a" + "[]".repeat(100), base = deep)
                val query = "k=L&k=L"
                (allocatedBy { decode(query, withList) } < 30_000_000) shouldBe true
                (decode(query, withList)["a"] as List<*>).size shouldBe 400_000
            }

            it("wraps an empty list again for empty bracket segments under a negative list limit") {
                // Each step from a list past the limit makes a map, which the next one wraps.
                val negative = DecodeOptions(allowEmptyLists = true, listLimit = -1)
                decode("a[][][]", negative) shouldBe
                    mapOf("a" to mapOf("0" to emptyMap<String, Any?>()))
            }

            it("does not compare or hash the members of a set to count") {
                val member = Counted()
                val set = linkedSetOf<Any?>(member)
                member.calls = 0
                refused {
                    decode(
                        "s=W&" + times(500) { "p$it=L&p$it=x" },
                        cached("W" to set, "L" to list(5000)),
                    )
                }
                member.calls shouldBe 0
            }

            it("leaves a returned set free of the limit") {
                val values = list(10)
                val member = linkedMapOf("k" to "v")
                val result =
                    decode(
                        linkedMapOf(
                            "a" to linkedSetOf<Any?>(member),
                            "a[]" to values,
                            "b" to values,
                        ),
                    )
                @Suppress("UNCHECKED_CAST") val merged = result["a"] as MutableSet<Any?>
                repeat(100_000) { merged.contains(member) shouldBe true }
                merged.add("z") shouldBe true
                merged.remove("z") shouldBe true
            }
        }
    })
