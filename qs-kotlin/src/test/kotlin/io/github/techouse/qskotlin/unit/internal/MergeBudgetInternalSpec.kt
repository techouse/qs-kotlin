package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.internal.Decoder
import io.github.techouse.qskotlin.internal.SparseList
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder as ValueDecoder
import io.github.techouse.qskotlin.models.IterableValuesMap
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

/**
 * Each step that reads, copies or scans a container adds its entries to the count. The counts are
 * pinned step by step, with `shared` preset.
 */
class MergeBudgetInternalSpec :
    DescribeSpec({
        describe("merging two containers counts") {
            it("the source of a list appended to a list, and a target that is copied") {
                merged(listOf("a"), listOf("x", "y", "z")) shouldBe 3
                merged(listOf("a"), listOf("x", "y", "z"), tracked = false) shouldBe 4
            }

            it("an iterable that is read once") {
                merged(listOf("a"), once("x", "y", "z")) shouldBe 3
            }

            it("the scan of a list for holes when lists are off") {
                val options = DecodeOptions(parseLists = false)
                merged(listOf("a", "b"), listOf("x"), options) shouldBe 3
            }

            it("the scan of a list for its limit, once") {
                merged(listOf("a", "b"), listOf("c"), DecodeOptions(listLimit = 2)) shouldBe 4
            }

            it("a value appended in place as one entry") {
                merged(listOf("a", "b"), "x") shouldBe 1
            }

            it("a list a value is added to, when it is scanned or copied") {
                merged(listOf("a", "b"), "x", DecodeOptions(listLimit = 2)) shouldBe 2
                merged(listOf("a", "b"), "x", tracked = false) shouldBe 2
            }

            it("only the value a sparse list takes, until it is copied into a map") {
                // Room for the value, then none: the three values and the new one are counted.
                for ((limit, counted) in listOf(4 to 1L, 3 to 4L)) {
                    val options = DecodeOptions(listLimit = limit)
                    val budget = counting()
                    val state = Utils.CopyState(budget = budget)
                    // The wide gap leaves a sparse list of three values that this decode owns.
                    val sparse =
                        Utils.merge(
                            Utils.copyInputValue(listOf("a", "b"), state),
                            SparseList().apply { write(100, "x") },
                            options,
                            state,
                        )
                    val before = budget.visited

                    Utils.merge(sparse, "y", options, state)

                    budget.visited - before shouldBe counted
                }
            }

            it("both sides of a set merge") {
                merged(setOf("a", "b"), listOf("x", "y", "z")) shouldBe 5
                merged(setOf("a", "b"), "x") shouldBe 3
            }

            it("the members of a set merged by position, once") {
                val target = setOf(mapOf("k" to "1"))
                // Two containers of one member each, then the one entry of the merged member.
                merged(target, listOf(mapOf("j" to "2"))) shouldBe 3
            }

            it("a list merged into a map, and a map that is copied or searched") {
                merged(mapOf("k" to "v"), listOf("x", "y")) shouldBe 2
                merged(mapOf("k" to "v"), listOf("x", "y"), tracked = false) shouldBe 3
                merged(TreeMap(mapOf("k" to "v")), listOf("x", "y")) shouldBe 3
            }

            it("a value merged into a map, and a map that is copied first") {
                val target = mapOf("k" to "v", "j" to "w")
                val lenient = DecodeOptions(strictMerge = false)
                merged(target, "x") shouldBe 1
                merged(target, "x", tracked = false) shouldBe 1
                merged(target, "x", lenient) shouldBe 1
                merged(target, "x", lenient, tracked = false) shouldBe 2
                merged(overflow("a", "b"), "x") shouldBe 1
                merged(overflow("a", "b"), "x", tracked = false) shouldBe 2
            }

            it("a list and an overflow map merged as lists") {
                merged(overflow("a"), listOf("x", "y", "z")) shouldBe 3
                merged(overflow("a"), listOf("x", "y", "z"), tracked = false) shouldBe 4
                merged(listOf("a", "b"), overflow("v", "w", "x", "y", "z")) shouldBe 7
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

            it("a list a value becomes the head of") {
                merged("a", listOf("x", "y", "z")) shouldBe 3
                merged("a", once("x", "y", "z")) shouldBe 3
                merged("a", "b") shouldBe 1
                merged("a", overflow("x", "y", "z")) shouldBe 3
                merged("a", values("x", "y", "z")) shouldBe 3
                merged("a", mapOf("x" to "1", "y" to "2")) shouldBe 1
            }

            it("a list turned into a map, once") {
                // The two list entries, then the one source key.
                merged(listOf("a", "b"), mapOf("k" to "v")) shouldBe 3
                merged(once("a", "b"), mapOf("k" to "v")) shouldBe 3
            }

            it("the source of two maps, and a target that is copied or searched") {
                merged(mapOf("a" to "1", "b" to "2"), mapOf("c" to "3")) shouldBe 1
                merged(mapOf("a" to "1", "b" to "2"), mapOf("c" to "3"), tracked = false) shouldBe 3
                merged(TreeMap(mapOf("a" to "1", "b" to "2")), mapOf("c" to "3")) shouldBe 3
                // The values view of the map, then the one source key.
                merged(values("a", "b"), mapOf("c" to "3")) shouldBe 3
            }

            it("the map that a wide gap turns into a sparse list") {
                // A source with one far index, then the target copied into a sparse list.
                val source = SparseList().apply { write(100, "x") }
                merged(listOf("a", "b"), source) shouldBe 3
            }

            it("a target copied again once the source holds a String key") {
                val key = Any()
                val source = IdentityHashMap<Any?, Any?>().apply { put(key, listOf("x")) }
                // The target holds the source itself: merging that member writes "0" into it.
                val target = linkedMapOf<Any?, Any?>("tag" to "v", key to source)
                val budget = counting()
                val state = Utils.CopyState(budget = budget)
                val copy = Utils.copyInputValue(target, state)

                Utils.merge(copy, Utils.copyInputValue(source, state), DecodeOptions(), state)

                // The outer source key and target copy, the inner list, target scan and search,
                // then
                // the outer target copied again.
                budget.visited shouldBe 8
            }

            it("a target copied again for a source key it cannot hold") {
                val target = mapOf("a" to "1", "b" to "2")
                // The source compares its keys by identity: one source key, two copied entries.
                val identity = IdentityHashMap<Any?, Any?>().apply { put(Any(), "3") }
                merged(target, identity) shouldBe 3

                // A sorted map that starts rejecting a key while it is being merged into.
                var rejecting = false
                val comparator =
                    Comparator<String> { a, b ->
                        if (rejecting && (a == "x" || b == "x")) throw ClassCastException()
                        a.compareTo(b)
                    }
                val sorted =
                    TreeMap<String, Any>(comparator).apply {
                        put("a", listOf("1"))
                        put("b", "2")
                    }
                val source =
                    linkedMapOf(
                        "a" to
                            Iterable {
                                rejecting = true
                                listOf("3").iterator()
                            },
                        "x" to "4",
                    )
                // Two searched, two read, one appended, then the two copied.
                merged(sorted, source) shouldBe 7
            }
        }

        describe("the limit applies") {
            val list = List(1_000) { "v" }

            it("past 100,000 entries, or ten times the input if that is more") {
                for ((input, limit) in listOf(0 to 100_000, 20_000 to 200_000)) {
                    val budget = counting()
                    budget.addInput(input)

                    budget.spend(List(limit) { "v" }) // no throw
                    shouldThrow<IndexOutOfBoundsException> { budget.spend("v") }
                }
            }

            it("to the input a sparse list holds, not to its holes") {
                val budget = counting()
                budget.note(SparseList().apply { write(1_000_000, "v") })

                budget.spend(List(100_000) { "v" }) // no throw
                shouldThrow<IndexOutOfBoundsException> { budget.spend("v") }
            }

            it("to the values a sparse list holds, not to its holes") {
                val budget = counting()

                budget.spend(SparseList().apply { write(90_000, "v") })

                budget.visited shouldBe 1
            }

            it("only once something was met twice, also after the count passed it") {
                val budget = Utils.MergeBudget()
                budget.note(list)

                repeat(200) { budget.spend(list) } // no throw
                budget.visited shouldBe 200_000

                budget.note(list)
                shouldThrow<IndexOutOfBoundsException> { budget.spend(list) }
            }
        }

        describe("a container met twice is noticed") {
            val item = mapOf("y" to "1")

            it("not while nothing repeats") {
                copied(mapOf("s" to sets(item), "t" to sets(mapOf("y" to "1")))) shouldBe false
                copied(mapOf("s" to listOf(item), "t" to once("v"))) shouldBe false
            }

            it("in map input, between lists, maps and sets") {
                val set = sets("v")
                val iterable = Iterable { listOf("v").iterator() }

                for (input in
                    listOf(
                        mapOf("s" to item, "t" to item),
                        mapOf("s" to listOf(item), "t" to listOf(item)),
                        mapOf("s" to linkedSetOf<Any>(item), "t" to linkedSetOf<Any>(item)),
                        mapOf("s" to linkedSetOf<Any>(item), "t" to listOf(item)),
                        mapOf("s" to listOf(item), "t" to linkedSetOf<Any>(item)),
                        mapOf("s" to linkedSetOf<Any>(linkedSetOf<Any>(item)), "t" to item),
                        mapOf("s" to listOf(linkedSetOf<Any>(item)), "t" to item),
                        mapOf("s" to set, "t" to set),
                        mapOf("s" to iterable, "t" to iterable),
                    )) {
                    copied(input) shouldBe true
                }
            }

            it("among the values of a decoder, also inside containers that are not copied") {
                val pool =
                    mapOf(
                        "A" to listOf(item),
                        "B" to linkedSetOf<Any>(item),
                        "C" to listOf(item),
                        "D" to sets(),
                    )

                decodedValues("a=A&b=D", pool) shouldBe false
                decodedValues("a=A&b=C", pool) shouldBe true
                decodedValues("a=A&b=B", pool) shouldBe true
                decodedValues("a=D&b=D", pool) shouldBe true
                // An item of an iterable that a repeated key reads.
                decodedValues("a=I&a=x&b=M", mapOf("I" to once(item), "M" to item)) shouldBe true
                // A map that is also iterable holds its members once.
                decodedValues("a=V&a=x", mapOf("V" to holding(item))) shouldBe false
            }

            it("among the items of iterables that decode reads") {
                merging(once(item), once(item)) shouldBe true
                merging(listOf(item), once(item)) shouldBe true
                merging(once(item), once(mapOf("y" to "1"))) shouldBe false

                val budget = Utils.MergeBudget()
                val state = Utils.CopyState(budget = budget)
                Decoder.parseKeys("a[]", once(item, item), DecodeOptions(), true, state)
                budget.measure()
                budget.shared shouldBe true
            }

            it("not among the members of a set, which the input walk has already met") {
                merging(sets(mapOf("y" to "1")), sets(mapOf("z" to "2"))) shouldBe false
            }

            it("when an iterable is in two places, not when it is read a second time") {
                val iterable = Iterable { listOf("v").iterator() }
                copied(mapOf("a" to iterable, "b" to iterable)) shouldBe true

                val budget = Utils.MergeBudget()
                budget.consume(iterable, 1)
                budget.consume(iterable, 1)
                budget.shared shouldBe false
            }
        }

        describe("a container of the caller's") {
            it("is left alone when the input is measured") {
                var calls = 0
                val own =
                    object : AbstractSet<Any?>() {
                        override val size: Int
                            get() = 1.also { calls++ }

                        override fun iterator(): Iterator<Any?> =
                            listOf<Any?>("v").iterator().also { calls++ }
                    }
                val budget = Utils.MergeBudget()

                for (value in listOf(own, Collections.unmodifiableSet(own))) budget.note(value)
                budget.measure()

                calls shouldBe 0
            }

            it("leaves the map behind a set made from it alone when the input is measured") {
                var calls = 0
                val backing =
                    object : AbstractMutableMap<Any?, Boolean>() {
                        private val data = LinkedHashMap<Any?, Boolean>()

                        override val size: Int
                            get() = data.size.also { calls++ }

                        override val entries: MutableSet<MutableMap.MutableEntry<Any?, Boolean>>
                            get() = data.entries.also { calls++ }

                        override fun put(key: Any?, value: Boolean): Boolean? = data.put(key, value)
                    }
                val view = Collections.newSetFromMap(backing).apply { add("v") }
                val budget = Utils.MergeBudget()
                calls = 0

                budget.note(view)
                budget.measure()

                calls shouldBe 0
            }

            it("is asked for its size no more often than without counting") {
                var sizes = 0
                fun set(): Set<Any?> =
                    object : AbstractSet<Any?>() {
                        override val size: Int
                            get() = 2.also { sizes++ }

                        override fun iterator(): Iterator<Any?> = listOf<Any?>("x", "y").iterator()
                    }
                fun list(): List<Any?> =
                    object : AbstractList<Any?>() {
                        override val size: Int
                            get() = 2.also { sizes++ }

                        override fun get(index: Int): Any = "x"
                    }
                fun asked(budget: Utils.MergeBudget?, target: Any, source: Any): Int {
                    sizes = 0
                    Utils.merge(target, source, DecodeOptions(), Utils.CopyState(budget = budget))
                    return sizes
                }
                val pairs: List<Pair<() -> Any, () -> Any>> =
                    listOf(
                        { mutableListOf("a") } to { set() },
                        { set() } to { mutableListOf("a") },
                        { set() } to { "a" },
                        { "a" } to { set() },
                        { linkedMapOf("k" to "v") } to { set() },
                        { set() } to { set() },
                    )

                for ((target, source) in pairs) {
                    asked(counting(), target(), source()) shouldBe asked(null, target(), source())
                }

                // A comma group past the list limit that the decoder returns.
                fun grouped(budget: Utils.MergeBudget?): Int {
                    val decoder = ValueDecoder { value, _, _ ->
                        if (value == "L") list() else value
                    }
                    sizes = 0
                    Decoder.parseQueryStringValues(
                        "a=L",
                        DecodeOptions(comma = true, listLimit = 1, decoder = decoder),
                        budget,
                    )
                    return sizes
                }
                // Counting copies the group by reading it, which asks for less than combining does.
                grouped(counting()) shouldBeLessThan grouped(null)
            }
        }

        describe("combining repeated keys counts") {
            it("the values added and a list that is copied") {
                parsed("a=L") shouldBe 0
                parsed("a=L&a=L") shouldBe 6
                parsed("a=L&a=L&a=L") shouldBe 9
                // Past the limit the list this decode built is copied into a map.
                parsed("a=L&a=L&a=L", DecodeOptions(listLimit = 6)) shouldBe 15
                // An overflow map this decode built is appended to in place.
                parsed("a=L&a=L&a=L", DecodeOptions(listLimit = 2)) shouldBe 9
            }

            it("a map that is no list as one value") {
                parsed("a=M&a=M") shouldBe 2
            }

            it("a comma group turned into an overflow map") {
                parsed("a=L", DecodeOptions(comma = true, listLimit = 2)) shouldBe 3
            }

            it("the values folded under paired plain and bracket spellings") {
                parsed("a=L&a[]=x") shouldBe 4
            }
        }

        describe("building the object of a key counts") {
            it("the list a [] key copies") {
                built("a[]", listOf("x", "y", "z")) shouldBe 3
                built("a[]", "x") shouldBe 1
                built("a[]", once("x", "y", "z")) shouldBe 3
            }

            it("a sparse list that is copied") {
                val sparse = {
                    SparseList().apply {
                        write(0, "x")
                        write(5, "y")
                    }
                }
                built("a[]", sparse()) shouldBe 0
                built("a[]", sparse(), DecodeOptions(listLimit = 2)) shouldBe 2
                val conflict =
                    SparseList(isConflict = true).apply {
                        write(0, "x")
                        write(5, "y")
                    }
                built("a[]", conflict) shouldBe 2
            }

            it("a comma group of map input turned into an overflow map") {
                val options = DecodeOptions(comma = true, listLimit = 2)
                built("a", "x,y,z", options, valuesParsed = false) shouldBe 3
            }
        }
    })

private fun counting(): Utils.MergeBudget = Utils.MergeBudget().apply { shared = true }

/** The count of one merge. A tracked target is one that this decode already owns. */
private fun merged(
    target: Any?,
    source: Any?,
    options: DecodeOptions = DecodeOptions(),
    tracked: Boolean = true,
): Long {
    val budget = counting()
    val state = Utils.CopyState(budget = budget)
    val prepared =
        when {
            !tracked -> target
            target is Set<*> || target !is Iterable<*> -> Utils.copyInputValue(target, state)
            target is List<*> -> Utils.copyInputValue(target, state)
            else -> target
        }
    Utils.merge(prepared, source, options, state)
    return budget.visited
}

private fun parsed(query: String, options: DecodeOptions = DecodeOptions()): Long {
    val budget = counting()
    val list = listOf("x", "y", "z")
    val map = mapOf("x" to "1", "y" to "2")
    val decoder = ValueDecoder { value, _, _ ->
        when (value) {
            "L" -> list
            "M" -> map
            else -> value
        }
    }
    Decoder.parseQueryStringValues(query, options.copy(decoder = decoder), budget)
    return budget.visited
}

private fun built(
    key: String,
    value: Any?,
    options: DecodeOptions = DecodeOptions(),
    valuesParsed: Boolean = true,
): Long {
    val budget = counting()
    Decoder.parseKeys(key, value, options, valuesParsed, Utils.CopyState(budget = budget))
    return budget.visited
}

/** Whether walking map input met a container twice. */
private fun copied(input: Map<String, Any?>): Boolean {
    val budget = Utils.MergeBudget()
    Utils.copyTopLevelInputEntries(input, Utils.CopyState(budget = budget))
    budget.measure()
    return budget.shared
}

/** Whether walking two values of map input and merging them met a container twice. */
private fun merging(target: Any, source: Any): Boolean {
    val budget = Utils.MergeBudget()
    val state = Utils.CopyState(budget = budget)
    val (left, right) =
        Utils.copyTopLevelInputEntries(mapOf("a" to target, "b" to source), state).map { it.second }
    Utils.merge(left, right, DecodeOptions(), state)
    budget.measure()
    return budget.shared
}

/** Whether the values a decoder returned for [query] met a container twice. */
private fun decodedValues(query: String, pool: Map<String, Any>): Boolean {
    val budget = Utils.MergeBudget()
    val decoder = ValueDecoder { value, _, _ -> pool[value] ?: value }
    Decoder.parseQueryStringValues(query, DecodeOptions(decoder = decoder), budget)
    budget.measure()
    return budget.shared
}

private fun sets(vararg items: Any): Set<Any> =
    Collections.newSetFromMap(IdentityHashMap<Any, Boolean>()).apply { addAll(items) }

private fun once(vararg items: Any?): Iterable<Any?> =
    sequenceOf(*items).constrainOnce().asIterable()

private fun overflow(vararg items: Any?): Utils.OverflowMap =
    Utils.listToOverflowMap(items.toList())

private fun values(vararg items: String): Any = holding(*items)

private fun holding(vararg items: Any): Any =
    object :
        LinkedHashMap<String, Any?>(items.associateBy { "key-$it" }),
        IterableValuesMap<String, Any?> {
        override fun iterator(): Iterator<Any?> = this.values.iterator()
    }
