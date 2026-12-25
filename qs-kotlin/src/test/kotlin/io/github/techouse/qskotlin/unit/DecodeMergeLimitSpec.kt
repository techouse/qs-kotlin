package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.IterableValuesMap
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.util.Collections

/**
 * Decoding throws [IndexOutOfBoundsException] when merging repeated references to one container
 * visits too many entries: more than 100,000, or ten times the size of the input.
 */
class DecodeMergeLimitSpec :
    DescribeSpec({
        describe("repeated references to one container") {
            it("count the keys tried when a sorted map is merged into a map") {
                // The number cannot be ordered with the strings, so the map is kept as it is.
                val left = list(10_000).associateWith { it }
                val right = java.util.TreeMap<Any?, Any?>().apply { put(0, "x") }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 500) {
                    input["p$i"] = left
                    input["[p$i]"] = right
                }
                shouldThrow<IndexOutOfBoundsException> { decode(input) }
                    .message
                    .shouldContain("Merge limit exceeded.")
            }

            it("count the members of a merged set once when a map joins it") {
                val first = linkedSetOf<Any>(list(1_000))
                val second = linkedSetOf<Any>(list(1_000).associateWith { it })
                fun input(uses: Int) =
                    (0 until uses)
                        .flatMap { listOf("p$it" to first, "[p$it]" to second, "p$it[k]" to "x") }
                        .toMap()

                decode(input(45)) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(input(55)) }
            }

            it("count what a set of one member reads of it when a map joins it") {
                val empty = linkedSetOf<Any>()
                for (member in
                    listOf<Any>(
                        LinkedHashSet(list(1_000)),
                        list(1_000),
                        list(1_000).associateWith { it },
                    )) {
                    fun input(uses: Int) =
                        (0 until uses)
                            .flatMap {
                                listOf("p$it" to empty, "p$it[0]" to member, "p$it[k]" to "x")
                            }
                            .toMap()

                    decode(input(90)) // no throw
                    shouldThrow<IndexOutOfBoundsException> { decode(input(110)) }
                }
            }

            it("count all that a member of a set reads to hash or compare itself") {
                fun sorted(value: Any?) = java.util.TreeMap<String, Any?>(mapOf("a" to value))
                // What holds the shared map is new each time, so that it is hashed again.
                fun input(uses: Int, members: () -> List<Any?>) =
                    (0 until uses)
                        .flatMap { listOf("p$it" to setOf("x"), "[p$it]" to members()) }
                        .toMap()
                val shared = list(20_000).associateWith { it }
                val equal = list(20_000).associateWith { it }
                val repeated = list(1)

                for ((clue, members) in
                    listOf<Pair<String, () -> List<Any?>>>(
                        "value" to { listOf(sorted(shared)) },
                        "key" to { listOf(sorted(mapOf(shared to repeated))) },
                        "compared" to { listOf(sorted(shared), sorted(equal)) },
                    )) {
                    withClue(clue) {
                        decode(input(1, members)) // no throw
                        shouldThrow<IndexOutOfBoundsException> { decode(input(100, members)) }
                    }
                }

                var nested: Any = sorted("1")
                repeat(22) {
                    val inner = nested
                    nested = java.util.TreeMap<String, Any?>(mapOf("a" to inner, "b" to inner))
                }
                shouldThrow<IndexOutOfBoundsException> { decode(input(1) { listOf(nested) }) }
            }

            it("take a container that is the key of a map as input") {
                fun sorted(key: Any?) =
                    java.util.TreeMap<String, Any?>(mapOf("a" to mapOf(key to "v")))
                // What holds the key is new each time, so that it is hashed again.
                fun input(uses: Int, key: () -> Any?) =
                    mapOf("x" to list(1).let { listOf(it, it) }) +
                        (0 until uses)
                            .flatMap {
                                listOf("p$it" to setOf("x"), "[p$it]" to listOf(sorted(key())))
                            }
                            .toMap()

                decode(input(2) { list(60_000) }).size shouldBe 3

                // One that is the key of several maps is in several places, and is input once.
                val shared = list(5_000)
                fun repeated(uses: Int) = input(uses) { shared } - "x"
                decode(repeated(5)) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(repeated(100)) }
            }

            it("notice a container of map input that repeats only as a key") {
                fun input(first: Any?, second: Any?) =
                    linkedMapOf<Any?, Any?>(
                        "x" to mapOf(first to "v"),
                        "y" to mapOf(second to "v"),
                        "a" to java.util.TreeMap(list(1_000).associateWith { it }),
                    ) + (0 until 200).associate { "a[k$it]" to "x" }
                val key = list(1)

                decode(input(key, list(1))).size shouldBe 3 // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(input(key, key)) }
                // The same inside maps of the caller's own type, also one that yields its keys.
                class Own(key: Any?) : LinkedHashMap<Any?, Any?>(mapOf(key to "v"))
                class Yielding(private val key: Any?) : AbstractMap<Any?, Any?>(), Iterable<Any?> {
                    override val entries
                        get() = mapOf(key to "v").entries

                    override fun iterator(): Iterator<Any?> = listOf(key).iterator()
                }
                for (map in listOf<(Any?) -> Any?>({ Own(it) }, { Yielding(it) })) {
                    decode(input("k", "l") + mapOf("x" to map(key))) // no throw
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(input("k", "l") + mapOf("x" to map(key), "y" to map(key)))
                    }
                }

                val top = input("k", key) + mapOf(key to "v")
                shouldThrow<IndexOutOfBoundsException> { decode(top) }
            }

            it("take a queue in a set as hashed without being read") {
                val queue = java.util.ArrayDeque<Any?>(list(5_000))
                for (member in listOf<Any>(queue, mapOf(queue to "v"), mapOf("k" to queue))) {
                    // What holds the queue is new each time, so that it is hashed again.
                    fun sorted() = java.util.TreeMap<String, Any?>(mapOf("a" to member))
                    val input =
                        (0 until 200)
                            .flatMap { listOf("p$it" to setOf("x"), "[p$it]" to listOf(sorted())) }
                            .toMap()

                    decode(input).size shouldBe 200
                }
            }

            it("count the keys read to append to a sorted overflow map") {
                val sorted = java.util.TreeMap(list(1_000).associateWith { it })
                fun input(uses: Int) =
                    linkedMapOf<String, Any>("q" to sorted, "q[21]" to "x") +
                        (0 until uses).associate { "p$it" to sorted } +
                        (0 until uses).associate { "[p$it]" to "x" }

                decode(input(80)) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(input(120)) }
            }

            it("copy a map that can only be read once") {
                for (entries in
                    listOf(emptyMap(), mapOf("k" to "v"), mapOf("k" to "v", "l" to "w"))) {
                    var reads = 0
                    val once =
                        object : AbstractMap<String, Any?>() {
                            override val entries: Set<Map.Entry<String, Any?>> =
                                object : AbstractSet<Map.Entry<String, Any?>>() {
                                    override val size: Int = entries.size

                                    override fun iterator(): Iterator<Map.Entry<String, Any?>> {
                                        check(++reads == 1) { "read twice" }
                                        return entries.entries.iterator()
                                    }
                                }
                        }
                    withClue(entries) { decode(mapOf("a" to once))["a"] shouldBe entries }
                }
            }

            it("copy a caller's map whose entrySet cannot tell its size") {
                for (entries in
                    listOf(emptyMap(), mapOf("k" to "v"), mapOf("k" to "v", "l" to "w"))) {
                    val unsized =
                        object : AbstractMap<String, Any?>() {
                            override val size: Int
                                get() = throw UnsupportedOperationException("size")

                            override val entries: Set<Map.Entry<String, Any?>> =
                                object : AbstractSet<Map.Entry<String, Any?>>() {
                                    override val size: Int
                                        get() = throw UnsupportedOperationException("entries.size")

                                    override fun iterator(): Iterator<Map.Entry<String, Any?>> =
                                        entries.entries.iterator()
                                }
                        }
                    withClue(entries) {
                        decode(mapOf("a" to unsized))["a"] shouldBe entries
                        decode("a=L", returning(unsized))["a"] shouldBe entries
                    }
                }
            }

            it("take the key as input before its comma list is split") {
                val values = list(1_000)
                val long = "k".repeat(20_000)
                val query = repeat(100, "a=L") + "&bigk=" + List(25) { "x" }.joinToString(",")
                val options =
                    DecodeOptions(
                        comma = true,
                        decoder = { value, _, kind ->
                            when {
                                kind == DecodeKind.KEY && value == "bigk" -> long
                                kind != DecodeKind.KEY && value == "L" -> values
                                else -> value
                            }
                        },
                    )

                decode(query, options).size shouldBe 2
            }

            it("count the values of the part being combined once") {
                // With its 5,000 values counted twice the query would be let through.
                val query = repeat(100, "a=L") + "&a=" + List(5_000) { "x" }.joinToString(",")
                val options = returning(list(1_000)).copy(comma = true, listLimit = 1_000_000)

                shouldThrow<IndexOutOfBoundsException> { decode(query, options) }
                    .message
                    .shouldContain("Merge limit exceeded.")
            }

            it("do not take the charset sentinel as input wherever it stands") {
                val sentinel = "utf8=" + "1,".repeat(20_000) + "1"
                val uses = repeat(150, "a=L")
                val options = returning(list(1_000)).copy(charsetSentinel = true, comma = true)

                for (query in listOf("$sentinel&$uses", "$uses&$sentinel")) {
                    shouldThrow<IndexOutOfBoundsException> { decode(query, options) }
                        .message
                        .shouldContain("Merge limit exceeded.")
                }
            }

            it("take a key that holds `=` whole wherever it stands") {
                val long = "p[=" + "k".repeat(20_000) + "]=1"
                val uses = repeat(150, "a=L")
                val options = returning(list(1_000))

                for (query in listOf("$long&$uses", "$uses&$long")) {
                    decode(query, options).size shouldBe 2
                }
            }

            it("merge a list that can only be iterated once") {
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
                    withClue(query) { decode(query, returning(once))["a"] shouldBe expected }
                }
            }

            it("do not run a comparator through a range view of a TreeSet") {
                var calls = 0
                val set =
                    java.util.TreeSet<String> { a, b ->
                        calls++
                        a.compareTo(b)
                    }
                set.addAll(listOf("a", "b", "c"))
                val views = listOf(set.subSet("a", "c"), set.headSet("c"), set.tailSet("a"))
                calls = 0
                val items = list(1_000)
                for ((n, view) in views.withIndex()) {
                    withClue(n) {
                        decode(mapOf("a" to view)).size shouldBe 1
                        // Past the limit the input is measured, the view included.
                        val options =
                            DecodeOptions(
                                decoder = { value, _, _ ->
                                    if (value == "V") view else if (value == "L") items else value
                                },
                            )
                        shouldThrow<IndexOutOfBoundsException> {
                                decode("v=V&" + repeat(150, "a=L"), options)
                            }
                            .message
                            .shouldContain("Merge limit exceeded.")
                    }
                }
                calls shouldBe 0
            }

            it("do not count a list in full where the search for holes stops early") {
                val empty = mutableListOf<Any?>()
                val sparse = MutableList<Any?>(20_000) { if (it == 0) Undefined() else "v$it" }
                val input = LinkedHashMap<String, Any?>()
                input["x"] = empty
                input["y"] = empty
                input["a"] = sparse
                for (i in 1..12) input["a[$i]"] = "u$i"

                decode(input, DecodeOptions(listLimit = 30_000)).size shouldBe 3
            }

            it("count the gaps of a list that a value turns into a map") {
                val gaps: List<Any?> = List(10_000) { if (it < 20) "v$it" else Undefined() }
                val input = LinkedHashMap<String, Any?>()
                for (i in 0 until 2_000) {
                    input["p$i"] = gaps
                    input["[p$i]"] = "x"
                }

                shouldThrow<IndexOutOfBoundsException> { decode(input) }
                    .message
                    .shouldContain("Merge limit exceeded.")
            }

            it("copy a list once for a run of empty bracket segments") {
                val values = list(200_000)
                val deep = DecodeOptions(depth = 100, listLimit = 10_000_000)
                val map = linkedMapOf<String, Any?>("a" + "[]".repeat(100) to values, "b" to values)
                val withList =
                    deep.copy(
                        decoder = { value, _, _ ->
                            when (value) {
                                "k" -> "a" + "[]".repeat(100)
                                "L" -> values
                                else -> value
                            }
                        },
                    )
                val bean =
                    java.lang.management.ManagementFactory.getThreadMXBean()
                        as com.sun.management.ThreadMXBean
                @Suppress("DEPRECATION") val thread = Thread.currentThread().id

                // A copy for each segment would take more than 80 MB.
                for (decode in listOf({ decode(map, deep) }, { decode("k=L&k=L", withList) })) {
                    val before = bean.getThreadAllocatedBytes(thread)
                    decode()
                    (bean.getThreadAllocatedBytes(thread) - before < 30_000_000) shouldBe true
                }
            }

            it("throw past the limit, whatever throwOnLimitExceeded says") {
                for (strict in listOf(false, true)) {
                    val list = list(1_000)
                    val options = returning(list).copy(throwOnLimitExceeded = strict)
                    // Within the list limit, so only the merge limit can throw.
                    val wide = options.copy(listLimit = 1_000_000)

                    val error =
                        shouldThrow<IndexOutOfBoundsException> { decode(repeat(101, "a=L"), wide) }

                    error.message shouldContain "Only 100000 entries may be visited"
                    list shouldHaveSize 1_000
                    (decode("a=L", wide)["a"] as List<*>) shouldHaveSize 1_000
                }
            }

            it("are allowed below it") {
                decode(repeat(50, "a=L"), returning(list(1_000))) // no throw
                decode((0 until 50).joinToString("&") { "p$it=L&p$it=x" }, returning(list(1_000)))
                // A comma group past the list limit is read once, not once more to append to it.
                decode(
                    (0 until 50).joinToString("&") { "p$it=L&p$it=x" },
                    returning(list(1_000)).copy(comma = true),
                )
                decode(
                    (0 until 50).associate { "p$it[]" to list(1_000) },
                )
                val shared = list(1_000)
                decode((0 until 50).associate { "p$it[]" to shared })
            }

            it("are not seen in the members of a set that decode reads once") {
                val wide = java.util.TreeMap((0 until 900).associate { "k$it" to "v" })
                val input =
                    mapOf<String, Any>("t" to wide) +
                        (0 until 900).associate { "t[j$it]" to "x" } +
                        ("w[]" to linkedSetOf<Any>(listOf("a")))

                (decode(input)["t"] as Map<*, *>).size shouldBe 1_800
            }

            it("leave ordinary keys beside one shared map alone") {
                val shared = mapOf("k" to "v")
                val ordinary = (0 until 2_000).joinToString("&") { "a[k$it]=v" }
                val options = returning(shared).copy(parameterLimit = 3_000)

                val result = decode("$ordinary&x=S&y=S", options)

                (result["a"] as Map<*, *>).size shouldBe 2_000
                result["x"] shouldBe shared
                decode(
                    (0 until 2_000).associate<Int, String, Any> { "a[k$it]" to "v" } +
                        mapOf("x" to shared, "y" to shared),
                )
            }

            it("are not counted while every container is its own") {
                val options =
                    DecodeOptions(
                        comma = true,
                        listLimit = 1_000_000,
                        decoder = { value, _, kind ->
                            if (kind != DecodeKind.KEY && value == "L") list(1_000) else value
                        },
                    )

                (decode(repeat(300, "a=L"), options)["a"] as List<*>) shouldHaveSize 300_000
                decode((0 until 300).associate { "p$it[]" to list(1_000) }).size shouldBe 300
            }

            it("are only looked for once the count passes the limit") {
                var walks = 0
                val set =
                    object : AbstractSet<String>() {
                        override val size: Int = 1

                        override fun iterator(): Iterator<String> {
                            walks++
                            return listOf("v").iterator()
                        }
                    }

                decode("a=S&b=S", returning(set))["a"] shouldBe set

                walks shouldBe 0
            }

            it("are counted when merged with each other") {
                val shared = mapOf("k" to "v")
                fun spellings(times: Int) =
                    mapOf(
                        "a" to List(times) { shared },
                        "a[]" to List(times) { shared },
                        "a[x]" to 1,
                    )

                val merged = (decode(spellings(12))["a"] as Map<*, *>)["0"] as Map<*, *>
                (merged["k"] as Map<*, *>).size shouldBe 4_096
                // Kept small enough to end even if nothing limited them.
                shouldThrow<IndexOutOfBoundsException> { decode(spellings(20)) }
                shouldThrow<IndexOutOfBoundsException> {
                    val query = repeat(20, "a=S") + "&" + repeat(20, "a[]=S") + "&a[x]=1"
                    decode(query, returning(shared))
                }
                shared shouldBe mapOf("k" to "v")
            }

            it("are counted across comma groups") {
                val options = returning(mapOf("k" to "v")).copy(comma = true, listLimit = 1)

                shouldThrow<IndexOutOfBoundsException> {
                    decode("a[2]=S&a=S&a=S,S,S&a[]=S,S,S&a[]=y,z&a[0]=S&a[]=S,S", options)
                }
            }

            it("are noticed among the items of iterables decode reads") {
                // The map is reachable only through the iterables.
                val map = (0 until 1_000).associate { "k$it" to "v" }
                fun yielding() = Iterable { listOf(map).iterator() }
                val merged =
                    (0 until 12).associate { "p$it" to yielding() } +
                        (0 until 12).associate { "[p$it]" to yielding() }

                shouldThrow<IndexOutOfBoundsException> { decode(merged) }
                shouldThrow<IndexOutOfBoundsException> {
                    val brackets = (0 until 101).associate { "p$it[]" to yielding() }
                    decode(brackets + merged)
                }
            }

            it("count copies made before any merge") {
                val large = list(5_000)
                val wide = returning(large).copy(listLimit = 10_000_000)

                // A repeated key, a key spelled both ways, and a comma group past the list limit.
                shouldThrow<IndexOutOfBoundsException> {
                    decode((0 until 30).joinToString("&") { "p$it=L&p$it=x" }, returning(large))
                }
                shouldThrow<IndexOutOfBoundsException> {
                    decode((0 until 30).joinToString("&") { "p$it[]=x&p$it=L" }, wide)
                }
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        (0 until 30).joinToString("&") { "p$it=L" },
                        returning(large).copy(comma = true),
                    )
                }
            }

            it("do not count a list again that decode built for the key itself") {
                val options = returning(list(1_000)).copy(listLimit = Int.MAX_VALUE)

                for (key in listOf("a[]y", "a[][]y", "a[][][]y")) {
                    val result = decode(repeat(95, "$key=L"), options)

                    (result["a"] as List<*>) shouldHaveSize 95_000
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(repeat(102, "$key=L"), options)
                    }
                }
            }

            it("count the entries of a repeated key once, also when folded") {
                for (comma in listOf(true, false)) {
                    val options = returning(list(1_000)).copy(comma = comma)
                    for (after in listOf("", "&a[]=1")) {
                        decode(repeat(95, "a=L") + after, options) // no throw
                        shouldThrow<IndexOutOfBoundsException> {
                            decode(repeat(102, "a=L") + after, options)
                        }
                    }
                    // Both spellings are folded, so both counts are taken back. The decoder names
                    // `K` as `a[]`, which spreads its list as the plain spelling does.
                    val shared = list(1_000)
                    val renaming =
                        options.copy(
                            decoder = { value, _, kind ->
                                when {
                                    kind == DecodeKind.KEY && value == "K" -> "a[]"
                                    value == "L" -> shared
                                    else -> value
                                }
                            },
                        )
                    decode(repeat(50, "a=L") + "&" + repeat(45, "K=L"), renaming)
                }
            }

            it("count a value that is not spread into a list as one entry") {
                val map = (0 until 1_000).associate { "k$it" to "v" }
                for (before in listOf("", "a=1&", "a[]=1&")) {
                    for (part in listOf("a=S", "a[]=S")) {
                        decode(before + repeat(150, part), returning(map)) // no throw
                    }
                }

                val options =
                    DecodeOptions(
                        decoder = { value, _, kind ->
                            when {
                                kind == DecodeKind.KEY -> value
                                value == "S" -> map
                                value == "B" -> ByteArray(10_000)
                                else -> value
                            }
                        },
                    )
                decode("x=S&y=S&" + repeat(12, "file=B"), options) // no throw
                decode((0 until 150).joinToString("&") { "p$it[]=S" }, options) // no throw
            }

            it("take back only what the folded key had counted") {
                // `p` counts some 60,000 before `a` is folded and `q` 45,000 after it.
                val before = (0 until 60).joinToString("&") { "p$it=L&p$it=x" }
                val after = (0 until 45).joinToString("&") { "q$it[]y=L" }

                shouldThrow<IndexOutOfBoundsException> {
                    decode("$before&a=L&a=L&a[]=1&$after", returning(list(1_000)))
                }
            }

            it("do not count a list of exactly the list limit as scanned") {
                // The first item is a map, so each merge goes into it and the list keeps its
                // length.
                val full = listOf<Any>(mapOf("z" to "v")) + list(999)
                val options = returning(full).copy(listLimit = 1_000)
                val members = (0 until 200).joinToString("&") { "a[0][k$it]=v" }

                decode("x=L&y=L&a=L&$members", options) // no throw
            }

            it("count only the value a sparse list past the list limit takes") {
                val empty = emptyMap<String, Any?>()
                val lower = 0 until 990

                // `a[999]` makes the list sparse; the plain value takes it past the limit.
                val input =
                    mapOf<String, Any>("a[999]" to "x", "a" to "y") +
                        lower.associate { "a[$it]" to "v" } +
                        mapOf("s" to empty, "t" to empty)
                decode(input, DecodeOptions(listLimit = 1_000)) // no throw

                val options = returning(empty).copy(listLimit = 1_000, parameterLimit = 2_000)
                for (plain in listOf("a=y", "a[]=y")) {
                    val query = "x=S&y=S&a[999]=x&$plain&" + lower.joinToString("&") { "a[$it]=v" }
                    decode(query, options) // no throw
                }
            }

            it("leave a container that can be read only once to decode") {
                var read = false
                val once =
                    object : AbstractSet<String>() {
                        override val size: Int = 2

                        override fun iterator(): Iterator<String> =
                            (if (read) emptyList() else listOf("1", "2")).iterator().also {
                                read = true
                            }
                    }
                val big = list(30_000)
                val shared = list(1_000)
                val options =
                    DecodeOptions(
                        decoder = { value, _, kind ->
                            when {
                                kind == DecodeKind.KEY -> value
                                value == "B" -> big
                                value == "L" -> shared
                                value == "O" -> once
                                else -> value
                            }
                        },
                    )

                // Enough to pass 100,000, and to stay within ten times the input.
                val result = decode("o=O&b=B&" + repeat(110, "a=L"), options)

                (result["o"] as Set<*>).toList() shouldBe listOf("1", "2")

                // Also behind a view of the JDK.
                read = false
                val view = Collections.unmodifiableSet(once)
                val viewing =
                    options.copy(
                        decoder = { value, charset, kind ->
                            if (kind != DecodeKind.KEY && value == "O") view
                            else
                                options.decodeValue(value, charset).takeIf {
                                    kind != DecodeKind.KEY
                                } ?: value
                        },
                    )
                val viewed = decode("o=O&b=B&" + repeat(110, "a=L"), viewing)

                (viewed["o"] as Set<*>).toList() shouldBe listOf("1", "2")
            }

            it("are noticed among the values of a caller's own map input") {
                val shared = list(1_000)

                shouldThrow<IndexOutOfBoundsException> {
                    decode(OwnMap((0 until 101).associate { "p$it[]" to shared }))
                }
            }

            it("are noticed inside a caller's own lists and maps as decode copies them") {
                val wide = (0 until 1_000).associate { "k$it" to "v" }
                for (own in
                    listOf<() -> Any>(
                        { OwnList(listOf(wide)) },
                        { OwnMap(mapOf("l" to wide)) },
                    )) {
                    val merged =
                        (0 until 101).associate { "p$it" to own() } +
                            (0 until 101).associate { "[p$it]" to own() }

                    shouldThrow<IndexOutOfBoundsException> { decode(merged) }
                }
            }

            it("are noticed among the items a [] key reads from a caller's own set") {
                val list = list(1_000)
                val input =
                    (0 until 150).associate<Int, String, Any> { "p$it[0][k]" to "v" } +
                        (0 until 150).associate { "p$it[]" to OwnSet(listOf(list)) }

                shouldThrow<IndexOutOfBoundsException> { decode(input) }
            }

            it("are noticed inside a caller's own set as decode merges it") {
                val wide = (0 until 1_000).associate { "k$it" to "v" }
                val merged =
                    (0 until 12).associate { "p$it" to OwnSet(listOf(wide)) } +
                        (0 until 12).associate { "[p$it]" to OwnSet(listOf(wide)) }

                shouldThrow<IndexOutOfBoundsException> { decode(merged) }
            }

            it("are noticed inside a caller's own collections that decode spreads into one list") {
                val wide = (0 until 1_000).associate { "k$it" to "v" }
                for (own in
                    listOf<() -> Any>({ OwnList(listOf(wide)) }, { OwnSet(listOf(wide)) })) {
                    val options =
                        DecodeOptions(
                            decoder = { value, _, kind ->
                                if (kind != DecodeKind.KEY && value == "S") own() else value
                            },
                        )

                    shouldThrow<IndexOutOfBoundsException> {
                        decode(repeat(12, "a=S") + "&" + repeat(12, "[a]=S"), options)
                    }
                }
                // A list past the list limit becomes a map before anything is merged into it.
                val shared = mapOf("k" to "v")
                val comma =
                    DecodeOptions(
                        comma = true,
                        decoder = { value, _, kind ->
                            if (kind != DecodeKind.KEY && value == "S") {
                                OwnList(List(21) { shared })
                            } else {
                                value
                            }
                        },
                    )
                shouldThrow<IndexOutOfBoundsException> { decode("a=S&[a]=S", comma) }
            }

            it("are counted when the keys of a caller's identity map are scanned") {
                // An identity map may hold a numeric key twice, so decode looks at every key.
                val shared = java.util.IdentityHashMap<String, Any>()
                repeat(1_000) { shared["k$it"] = "v" }
                fun input(uses: Int) =
                    (0 until uses).associate<Int, String, Any> { "p$it" to shared } +
                        (0 until uses).associate { "p$it[0]" to "x" }

                decode(input(50)) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(input(150)) }
            }

            it("do not need the size of a caller's own collection") {
                val twice = listOf("t")
                val options = returning(UnsizedSet(list(3)))
                val inputs =
                    listOf<(Any) -> Map<String, Any>>(
                        { mapOf("a" to it, "a[k]" to "x") },
                        { mapOf("a" to it, "[a]" to "x") },
                        { mapOf("a" to "x", "[a]" to it) },
                    )

                for (input in inputs) {
                    for (own in listOf(UnsizedSet(list(3)), UnsizedCollection(list(3)))) {
                        decode(mapOf("x" to twice, "y" to twice) + input(own)) // no throw
                    }
                }
                decode("a=x&a=L", options)["a"] shouldBe listOf("x", "v0", "v1", "v2")
                decode("a=L&a=x", options)["a"] shouldBe listOf("v0", "v1", "v2", "x")
            }

            it("do not need the size of a caller's list to copy it") {
                decode(mapOf("a" to UnsizedList(listOf("u", "v")))) shouldBe
                    mapOf("a" to listOf("u", "v"))
            }

            it("do not need the size of a caller's map to look for keys that are equal") {
                val twice = listOf("t")
                val own = UnsizedSortedMap(mapOf("p" to "1"))

                decode(mapOf("x" to twice, "y" to twice, "a" to own, "[a]" to "x")) // no throw
            }

            it("do not fail when a set member they hash or compare cannot tell its size") {
                decode(mapOf("a" to setOf("x"), "a[0]" to UnsizedSet(listOf("u")))) // no throw
                decode(
                    mapOf(
                        "a" to linkedSetOf(UnsizedAlike()),
                        "[a]" to linkedSetOf(UnsizedAlike()),
                    ),
                ) // no throw
            }

            it("do not need the size of a caller's own collection under a [] key") {
                decode(mapOf("a[]" to UnsizedCollection(listOf("u", "v")))) shouldBe
                    mapOf("a" to listOf("u", "v"))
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

            it("count a map that is also iterable when it is merged by position") {
                // Its values are maps, or maps followed by a text where the reading ends.
                val maps =
                    (0 until 1_000).associate<Int, String, Any?> { "k$it" to mapOf("m" to it) }
                for (values in listOf(maps, maps + ("z" to "text"))) {
                    val own = ValuesMap(values)
                    fun input(uses: Int) =
                        (0 until uses).associate<Int, String, Any> { "p$it" to own } +
                            (0 until uses).associate { "[p$it]" to listOf(mapOf("x" to "1")) }

                    decode(input(40)) // no throw
                    shouldThrow<IndexOutOfBoundsException> { decode(input(150)) }
                }
            }

            it("count a source joined to a text like a list, whatever its type") {
                // 200 keys reach the floor of 100,000 with 498 entries of the source each.
                fun input(source: Any) =
                    (0 until 200).flatMap { listOf("p$it" to "x", "[p$it]" to source) }.toMap()
                val kinds =
                    listOf<(List<String>) -> Any>(
                        { it },
                        { OwnSet(it) },
                        { UnsizedCollection(it) },
                        { items -> Iterable { items.iterator() } },
                    )

                for (make in kinds) {
                    decode(input(make(list(498)))) // no throw
                    shouldThrow<IndexOutOfBoundsException> { decode(input(make(list(499)))) }
                }
            }

            it("are counted by what decode reads of a caller's own collection") {
                val shapes =
                    listOf<(Int, Any) -> Map<String, Any>>(
                        { i, own -> mapOf("p$i" to own, "p$i[k]" to "x") },
                        { i, own -> mapOf("p$i" to own, "[p$i]" to "x") },
                        { i, own -> mapOf("p$i" to "x", "[p$i]" to own) },
                    )

                for (shape in shapes) {
                    val own = OwnSet(list(1_000))
                    fun input(uses: Int) =
                        (0 until uses).map { shape(it, own) }.reduce { all, one -> all + one }

                    decode(input(30)) // no throw
                    shouldThrow<IndexOutOfBoundsException> { decode(input(150)) }
                }
            }

            it("count a queue that is joined to a value as one entry") {
                val values = java.util.ArrayDeque<Any>(list(1_000))
                val maps = java.util.ArrayDeque<Any>(list(1_000).map { mapOf("k" to it) })
                val mixed = java.util.ArrayDeque<Any>(maps).apply { add("v") }
                fun input(queue: Any, source: Any) =
                    (0 until 150).associate<Int, String, Any> { "p$it" to queue } +
                        (0 until 150).associate { "[p$it]" to source }

                decode(input(values, "x")) // no throw
                decode(input(values, listOf("x")))
                decode(input(values, listOf(mapOf("k" to "x"))))
                decode(input(maps, listOf("x")))
                // Maps on both sides are merged by position, so here the queue is read.
                for (queue in listOf(maps, mixed)) {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(input(queue, listOf(mapOf("k" to "x"))))
                    }
                }
            }

            it("are counted when a lazy target is read to merge by position") {
                val maps = List(1_000) { mapOf("k" to it) }
                val one = listOf(mapOf("k" to "x"))
                fun input(target: Any, source: Any, uses: Int) =
                    (0 until uses).associate<Int, String, Any> { "p$it" to target } +
                        (0 until uses).associate { "[p$it]" to source }

                for (source in listOf<Any>(one, LinkedHashSet(one))) {
                    val lazy = Iterable { maps.iterator() }
                    decode(input(lazy, source, 30)) // no throw
                    shouldThrow<IndexOutOfBoundsException> { decode(input(lazy, source, 150)) }
                }
                // Read up to the text, although the target is then joined as one entry.
                val mixed = maps + "v"
                val lazy = Iterable { mixed.iterator() }
                decode(input(lazy, one, 50)) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(input(lazy, one, 150)) }
            }

            // Read once, its 200,000 entries are 200,000 of the input, so they may be visited.
            it("take what is read of a lazy target as input") {
                val twice = listOf("t")
                for (tail in listOf(emptyList(), listOf("v"))) {
                    val lazy = Iterable { (List(200_000) { mapOf("k" to it) } + tail).iterator() }
                    decode(
                        mapOf(
                            "x" to twice,
                            "y" to twice,
                            "p" to lazy,
                            "[p]" to listOf(mapOf("k" to "x")),
                        ),
                    ) // no throw
                }
            }

            it("take the entries that are read and dropped as input too") {
                val twice = listOf("t")
                val holes = Iterable { List(200_000) { Undefined() }.iterator() }
                val shapes =
                    listOf<Map<String, Any>>(
                        mapOf("p" to mapOf("k" to "v"), "[p]" to holes),
                        mapOf("p" to "x", "[p]" to holes),
                        mapOf("p" to holes, "p[k]" to "x"),
                    )

                for ((index, shape) in shapes.withIndex()) {
                    withClue(index) {
                        decode(mapOf("x" to twice, "y" to twice) + shape) // no throw
                    }
                }
            }

            it("count the entries that are read and dropped") {
                val holes = List(1_000) { Undefined() }
                val containers =
                    listOf<() -> Any>(
                        { Iterable { holes.iterator() } },
                        { UnsizedSet(holes) },
                        { UnsizedCollection(holes) },
                    )
                val shapes =
                    listOf<(Int, Any) -> Map<String, Any>>(
                        // into a map, into a value, and as the target of a map
                        { i, own -> mapOf("p$i" to mapOf("k" to "v"), "[p$i]" to own) },
                        { i, own -> mapOf("p$i" to "x", "[p$i]" to own) },
                        { i, own -> mapOf("p$i" to own, "p$i[k]" to "x") },
                    )

                for (container in containers) {
                    for ((index, shape) in shapes.withIndex()) {
                        val own = container()
                        fun input(uses: Int) =
                            (0 until uses).map { shape(it, own) }.reduce { all, one -> all + one }

                        withClue("$index ${own.javaClass.simpleName}") {
                            decode(input(30)) // no throw
                            shouldThrow<IndexOutOfBoundsException> { decode(input(150)) }
                        }
                    }
                }
            }

            it("count what a set drops when a value joins it") {
                val own = UnsizedSet(List(1_000) { Undefined() })
                fun input(uses: Int) =
                    (0 until uses).associate<Int, String, Any> { "p$it" to own } +
                        (0 until uses).associate { "[p$it]" to "x" }

                decode(input(30)) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(input(150)) }
            }

            it("count what a map that can be read as a list drops") {
                val map = MapReadAsList((0 until 1_000).associate { "k$it" to Undefined() })
                val shapes =
                    listOf<(Int) -> Map<String, Any>>(
                        { i -> mapOf("p$i" to "x", "[p$i]" to map) },
                        { i -> mapOf("p$i" to map, "p$i[k]" to "x") },
                    )

                for ((index, shape) in shapes.withIndex()) {
                    fun input(uses: Int) =
                        (0 until uses).map(shape).reduce { all, one -> all + one }

                    withClue(index) {
                        shouldThrow<IndexOutOfBoundsException> { decode(input(150)) }
                    }
                }
            }

            it("take a long key of the query as input wherever it stands") {
                val long = "k".repeat(20_000)
                val uses = repeat(150, "a=L")
                val options = returning(list(1_000)).copy(listLimit = 1_000_000)

                for (query in listOf("$long=1&$uses", "$uses&$long=1", "$uses&$long")) {
                    decode(query, options) // no throw
                }
                // Twice the same key counts once, read or not.
                shouldThrow<IndexOutOfBoundsException> {
                    decode("$uses&$uses&$long=1&$long=2", options)
                }
                // Nor does what was already read count again: ten times this key is not enough.
                shouldThrow<IndexOutOfBoundsException> {
                    decode("$long=1&$uses&$uses", options)
                }
            }

            it("take the input further on in the query once") {
                val shared = list(1_000)
                val options = returning(shared).copy(parameterLimit = 1_000_000, comma = true)
                fun uses(from: Int, until: Int) =
                    (from until until).joinToString("&") { "p$it=L&p$it=x" }
                val key = "k".repeat(20_000)
                val encoded = "%6B".repeat(20_000)

                for (part in listOf("$key=1", repeat(20_000, "x=1"), "x=" + "1,".repeat(20_000))) {
                    for (query in
                        listOf(
                            "$part&" + uses(0, 250),
                            uses(0, 120) + "&$part&" + uses(120, 250),
                            uses(0, 250) + "&$part",
                        )) {
                        shouldThrow<IndexOutOfBoundsException> { decode(query, options) }
                    }
                }
                // A key counts once, also where one part with it is read and one is not.
                val around = uses(0, 250)
                shouldThrow<IndexOutOfBoundsException> { decode("$key=1&$around&$key=2", options) }
                // Once the query is read, a key counts as decoded.
                val decoding =
                    options.copy(
                        decoder = { value, charset, kind ->
                            if (kind != DecodeKind.KEY && value == "L") shared
                            else Utils.decode(value, charset)
                        },
                    )
                val merges = (0 until 200).joinToString("&") { "q$it=L&q$it[k]=x" }
                for (query in
                    listOf(
                        "$encoded=1&${uses(0, 120)}&$merges",
                        "${uses(0, 120)}&$encoded=1&$merges",
                        "$encoded=1&${uses(0, 400)}",
                        "${uses(0, 120)}&$encoded=1&${uses(120, 400)}",
                        "${uses(0, 400)}&$encoded=1",
                    )) {
                    shouldThrow<IndexOutOfBoundsException> { decode(query, decoding) }
                }
            }

            it("notice repeated containers yielded by a map that is also iterable") {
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
                shouldThrow<IndexOutOfBoundsException> { decode(fresh) }

                val single = LinkedHashMap<String, Any?>()
                single["d[]"] = DualMap(mapOf("k" to shared), List(100) { shared })
                for (i in 0 until 100) single["d[$i][z]"] = "x"
                shouldThrow<IndexOutOfBoundsException> {
                    decode(single, DecodeOptions(listLimit = 200))
                }

                // Query input with a repeated key spreading a dual map.
                val query = (0 until 500).joinToString("&") { "p$it=D&p$it=x&p$it[0][z]=y" }
                val options =
                    DecodeOptions(
                        parameterLimit = 10_000,
                        decoder = { value, _, kind ->
                            if (kind != DecodeKind.KEY && value == "D") {
                                DualMap(emptyMap(), listOf(shared))
                            } else {
                                value
                            }
                        },
                    )
                shouldThrow<IndexOutOfBoundsException> { decode(query, options) }

                // Iterator items of a dual map under `[]` count as input.
                val small = list(1_000)
                val withInput = LinkedHashMap<String, Any?>()
                withInput["big[]"] = DualMap(emptyMap(), list(20_000))
                for (i in 0 until 150) {
                    withInput["p$i"] = small
                    withInput["p$i[k]"] = "x"
                }
                decode(withInput).size shouldBe 151
            }

            it("notice a repeated container read by positional lookup of a lazy iterable") {
                val repeated = mapOf("k" to "v")
                val items = List<Any?>(20_000) { repeated } + "z"
                val one = { listOf(mapOf("k" to "x")) }
                val levels =
                    linkedMapOf<String, Any>("a" to Iterable { items.iterator() }, "[a]" to one())
                for (level in 1..100) levels["a" + "[0]".repeat(level)] = one()
                shouldThrow<IndexOutOfBoundsException> {
                    decode(levels, DecodeOptions(depth = 200))
                }
            }

            it("count a repeated container behind the member that ends a search") {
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
                    shouldThrow<IndexOutOfBoundsException> { decode(input { shared }) }
                    decode(input { list(5_000) }) // no throw
                }
            }

            it("take members of a walked iterable that a search reads as met once") {
                val members = List(20_000) { mapOf("k" to it) } + "z"
                val values = members.withIndex().associate { "k${it.index}" to it.value }
                for (source in listOf<Any>(java.util.ArrayDeque(members), ValuesMap(values))) {
                    val one = { listOf(mapOf("k" to "x")) }
                    val levels = linkedMapOf<String, Any>("a" to source, "[a]" to one())
                    for (level in 1..100) levels["a" + "[0]".repeat(level)] = one()
                    decode(levels, DecodeOptions(depth = 200)) // no throw
                }
            }

            it("take what a search read before it stopped as input") {
                val members = List<Any?>(150_000) { Undefined() } + "z"
                val small = list(10)
                val input = LinkedHashMap<String, Any?>()
                for (use in listOf("p", "q")) {
                    input[use] = small
                    input["$use[k]"] = "x"
                }
                input["a"] = Iterable { members.iterator() }
                input["a[0][k]"] = "x"
                decode(input) // no throw
            }

            it("does not take what decode reads again for a repeated container") {
                // Only a list with gaps is read at each merge here. No container is in two places.
                val gaps = List<Any?>(20_000) { if (it < 900) "v$it" else Undefined() }
                val values = ValuesMap(mapOf("k" to setOf("v")))
                val input =
                    mapOf<String, Any>("i[]" to values, "a" to gaps) +
                        (0 until 30).associate { "a[$it]" to "x" }
                decode(input, DecodeOptions(listLimit = 1_000)) // no throw

                // A lazy value that stays one entry is read at each of these levels.
                val maps = List(20_000) { mapOf("k" to it) } + "z"
                val one = { listOf(mapOf("k" to "x")) }
                val levels =
                    linkedMapOf<String, Any>("a" to Iterable { maps.iterator() }, "[a]" to one())
                for (level in 1..25) levels["a" + "[0]".repeat(level)] = one()
                decode(levels, DecodeOptions(depth = 100)) // no throw
            }

            it("take the values of the query as input wherever they stand") {
                val uses = repeat(150, "a=L")
                val options =
                    returning(list(1_000)).copy(listLimit = 1_000_000, parameterLimit = 1_000_000)

                for (values in listOf(repeat(20_000, "x=1"), repeat(20_000, "x"))) {
                    decode("$values&$uses", options) // no throw
                    decode("$uses&$values", options)
                }
                val items = "x=" + "1,".repeat(20_000) + "1"
                val comma = options.copy(comma = true)
                decode("$items&$uses", comma) // no throw
                decode("$uses&$items", comma)
                // Without comma the same text is one value.
                shouldThrow<IndexOutOfBoundsException> { decode("$uses&$items", options) }
            }

            it("are counted without comparing the members of a merged set") {
                fun reads(merges: Int): Int {
                    var reads = 0
                    val member =
                        object : AbstractSet<String>() {
                            override val size: Int = 1

                            override fun iterator(): Iterator<String> {
                                reads++
                                return listOf("v").iterator()
                            }
                        }
                    val input =
                        mapOf<String, Any>("a" to linkedSetOf<Any>(member, "w")) +
                            (0 until merges).associate { "a[$it]" to "x$it" }
                    reads = 0
                    decode(input, DecodeOptions(listLimit = 100))
                    return reads
                }

                reads(50) shouldBe reads(2)
            }

            it("are hashed once, however many merged sets hold them") {
                fun hashes(keys: Int): Int {
                    var hashes = 0
                    val leaf =
                        object {
                            override fun hashCode(): Int {
                                hashes++
                                return 1
                            }
                        }
                    val shared = mapOf("k" to leaf)
                    val input =
                        (0 until keys)
                            .flatMap { listOf("p$it" to identitySet(shared), "p$it[1]" to "x") }
                            .toMap()
                    hashes = 0
                    decode(input)
                    return hashes
                }

                hashes(50) shouldBe hashes(2)
            }

            it("are counted when a merged set compares its members") {
                val left = list(1_000)
                val right = list(1_000)
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        (0 until 150)
                            .flatMap {
                                listOf("p$it" to identitySet(left), "[p$it]" to identitySet(right))
                            }
                            .toMap(),
                    )
                }
                val map = (0 until 1_000).associate { "k$it" to "v" }
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        (0 until 150)
                            .flatMap {
                                listOf(
                                    "p$it" to identitySet(map),
                                    "p$it[1]" to "x",
                                    "p$it[k]" to "y",
                                )
                            }
                            .toMap(),
                    )
                }
            }

            it("allow for keys that hold an equals sign inside brackets") {
                val name = "[=" + "k".repeat(200) + "]"
                val query = (0 until 101).joinToString("&") { "p$it$name=L&p$it$name=x" }

                decode(query, returning(list(1_000))).size shouldBe 101
            }
        }

        describe("the input size") {
            it("counts each container once, so repeating one does not raise the limit") {
                val shared = list(1_000)

                shouldThrow<IndexOutOfBoundsException> {
                        decode((0 until 101).associate { "p$it[]" to shared })
                    }
                    .message shouldContain "Only 100000 entries"
            }

            it("raises the limit with the containers of the input") {
                // 20,000 entries allow 200,000 visits, so eight copies pass.
                val shared = list(20_000)

                decode((0 until 8).associate { "p$it[]" to shared })
                decode(
                    (0 until 8).joinToString("&") { "p$it=L&p$it=x" },
                    returning(shared),
                )
            }

            it("raises the limit with the values of a query") {
                val options = returning(emptyList<Any>()).copy(parameterLimit = 200_000)
                val plain = repeat(110_000, "a=1")
                val comma = "a=" + List(110_000) { "1" }.joinToString(",")

                decode("x=L&y=L&$plain", options).size shouldBe 3
                decode("x=L&y=L&$comma", options.copy(comma = true)).size shouldBe 3
                // A parameter without `=` is a value too.
                decode("x=L&y=L&" + repeat(110_000, "a"), options).size shouldBe 3
            }

            it("raises the limit with the length of the top-level keys") {
                val prefix = "k".repeat(1_000)
                val shared = list(1_000)

                decode((0 until 150).associate { "$prefix$it[]" to shared })
                decode(
                    (0 until 150).joinToString("&") { "$prefix$it=L&$prefix$it=x" },
                    returning(shared),
                )
            }

            it("raises the limit with the number of top-level entries") {
                // One-character keys: their lengths alone would allow only some 230,000 visits.
                val ordinary = (0 until 20_000).associate { Char(0x4E00 + it).toString() to "v" }
                val shared = list(1_000)

                decode(ordinary + (0 until 300).associate { "p$it[]" to shared })
            }

            it("raises the limit with the items of iterables decode reads") {
                val shared = mapOf("k" to "v")
                val items = list(20_000)
                fun yielding() = Iterable { items.iterator() }
                val twice = mapOf<String, Any>("x" to shared, "y" to shared)
                val wide = DecodeOptions(listLimit = 100_000)

                // Read while merging, under a `[]` key, and while combining a repeated key.
                decode(
                    twice +
                        (0 until 8).associate { "p$it" to "v" } +
                        (0 until 8).associate { "[p$it]" to yielding() },
                    wide,
                )
                decode(twice + (0 until 8).associate { "p$it[]" to yielding() }, wide)
                decode(
                    "x=S&y=S&" + (0 until 8).joinToString("&") { "p$it=I&p$it=v" },
                    wide.copy(
                        decoder = { value, _, kind ->
                            when {
                                kind == DecodeKind.KEY -> value
                                value == "S" -> shared
                                value == "I" -> yielding()
                                else -> value
                            }
                        },
                    ),
                )
            }

            it("takes what it reads of a caller's set as input, whether it can tell its size") {
                val items = list(20_000)
                val kinds: List<Pair<String, () -> Any>> =
                    listOf(
                        "set" to { LinkedHashSet(items) },
                        "caller's set" to { OwnSet(items) },
                        "set that cannot tell its size" to { UnsizedSet(items) },
                        "collection that cannot tell its size" to { UnsizedCollection(items) },
                        "set made from a map" to
                            {
                                Collections.newSetFromMap(LinkedHashMap<Any?, Boolean>()).apply {
                                    addAll(items)
                                }
                            },
                    )
                // Each use reads the one container again.
                val shapes: List<Pair<String, (Int, Any) -> Map<String, Any>>> =
                    listOf(
                        "after a value" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any> { "p$it" to "v" } +
                                    (0 until uses).associate { "[p$it]" to shared }
                            },
                        "before a value" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any> { "p$it" to shared } +
                                    (0 until uses).associate { "[p$it]" to "v" }
                            },
                        "before a list" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any> { "p$it" to shared } +
                                    (0 until uses).associate { "[p$it]" to listOf("v") }
                            },
                        "into a map" to
                            { uses, shared ->
                                (0 until uses).associate<Int, String, Any> { "p$it[k]" to "v" } +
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
                        // A collection that is no set is joined as it is, without being read.
                        if (shape == "before a value" && shared !is Set<*>) continue
                        // Joining a list to a set asks the set for its size.
                        if (shape == "before a list" && kind.endsWith("tell its size")) continue
                        withClue("$kind $shape") {
                            accepted { build(it, shared) } shouldBe expected
                        }
                    }
                }
            }

            it("takes what it reads of a set that a decoder returns as input") {
                val shared = UnsizedSet(list(20_000))
                fun query(uses: Int): String = (0 until uses).joinToString("&") { "p$it=S&p$it=v" }

                decode(query(8), returning(shared))
                shouldThrow<IndexOutOfBoundsException> { decode(query(12), returning(shared)) }
                    .message shouldContain "may be visited"
            }

            it("takes what it reads of a caller's list or map as input") {
                val items = list(20_000)
                val entries = items.associateWith { "v" }
                val kinds: List<Pair<String, Any>> =
                    listOf(
                        "list that cannot tell its size" to UnsizedList(items),
                        "caller's map" to OwnMap(entries),
                        "map made read-only" to Collections.unmodifiableMap(entries),
                    )
                for ((kind, shared) in kinds) {
                    val input =
                        (0 until 8).associate<Int, String, Any> { "p$it[k]" to "v" } +
                            (0 until 8).associate { "p$it" to shared }
                    withClue(kind) { decode(input) }
                }
            }

            it("takes the entries of a caller's map as input when it is the whole input") {
                // One-character keys: their lengths alone would allow only some 230,000 visits.
                val ordinary = (0 until 20_000).associate { Char(0x4E00 + it).toString() to "v" }
                val shared = list(1_000)

                decode(OwnMap(ordinary + (0 until 300).associate { "p$it[]" to shared }))
            }

            it("takes a member of a set that is hashed as input") {
                val member = OwnSet(list(150_000))
                val small = mapOf("k" to "v")
                val input =
                    mapOf<String, Any>(
                        "x" to small,
                        "y" to small,
                        "s" to linkedSetOf<Any>(member, "w"),
                        "s[]" to "z",
                    )

                (decode(input)["s"] as Set<*>) shouldHaveSize 3
            }

            it("takes one large lazy value as input") {
                val items = list(200_000)
                val small = mapOf("k" to "v")
                val twice = mapOf<String, Any>("x" to small, "y" to small)
                fun yielding() = Iterable { items.iterator() }
                val wide = DecodeOptions(listLimit = 1_000_000)

                decode(twice + ("a[]" to yielding()), wide)
                decode(twice + mapOf<String, Any>("a" to "v", "[a]" to yielding()), wide)
                decode(twice + mapOf<String, Any>("a[k]" to "v", "a" to yielding()), wide)
            }

            it("takes a key of the query as written for what a decoder has not been asked yet") {
                // The decoder makes the first key longer than all of the query that follows it.
                val long = "z".repeat(100_000)
                val shared = list(1_000)
                val options =
                    DecodeOptions(
                        parameterLimit = 100_000,
                        decoder = { value, _, kind ->
                            when {
                                kind == DecodeKind.KEY && value == "k" -> long
                                value == "L" -> shared
                                else -> value
                            }
                        },
                    )
                val uses = (0 until 1_100).joinToString("&") { "p$it=L&p$it=x" }

                decode("k=1&$uses&" + repeat(30_000, "a"), options).size shouldBe 1_102
            }

            it("takes a key as decoded once it is read, however often the limit is met") {
                // The limit is met first with only half of the query's own input read, and again
                // once a key that was decoded to a long one is.
                val long = "z".repeat(30_000)
                val shared = list(1_000)
                val options =
                    DecodeOptions(
                        parameterLimit = 100_000,
                        decoder = { value, _, kind ->
                            when {
                                kind == DecodeKind.KEY && value == "k" -> long
                                value == "L" -> shared
                                else -> value
                            }
                        },
                    )
                fun query(uses: Int) =
                    repeat(120, "a=L") + "&k=1&" + repeat(uses, "a=L") + "&" + repeat(30_000, "x=1")

                decode(query(300), options) // no throw
                shouldThrow<IndexOutOfBoundsException> { decode(query(700), options) }
            }

            it("measures every kind of container that it counts") {
                // Eight distinct containers of 20,000 items and one small repeated map: counted
                // without being measured, they would pass 100,000 with nothing large repeating.
                val small = mapOf("k" to "v")
                val twice = mapOf<String, Any>("x" to small, "y" to small)
                fun items() = list(20_000)
                fun entries() = items().associateWith { "v" }
                val kinds: List<Pair<String, () -> Any>> =
                    listOf(
                        "list" to { items() },
                        "set" to { items().toSet() },
                        "subList" to { list(20_002).subList(1, 20_001) },
                        "array view" to { items().toTypedArray().asList() },
                        "primitive array view" to { IntArray(20_000) { it }.asList() },
                        "map keys" to { entries().keys },
                        "map values" to { entries().values },
                        "unmodifiable list" to { Collections.unmodifiableList(items()) },
                        "unmodifiable set" to
                            {
                                Collections.unmodifiableSet(items().toSet())
                            },
                        "Java list" to { java.util.List.copyOf(items()) },
                        "ArrayDeque" to { ArrayDeque(items()) },
                        "Java ArrayDeque" to { java.util.ArrayDeque(items()) },
                        "sequence" to { items().asSequence().asIterable() },
                        "iterable" to
                            items().let { values ->
                                { Iterable { values.toMutableList().iterator() } }
                            },
                        "caller's list" to { OwnList(items()) },
                        "caller's set" to { OwnSet(items()) },
                    )
                val shapes: List<Pair<String, (() -> Any) -> Map<String, Any>>> =
                    listOf(
                        "under a [] key" to
                            { make ->
                                (0 until 8).associate { "p$it[]" to make() }
                            },
                        "merged into a map" to
                            { make ->
                                (0 until 8).associate<Int, String, Any> { "p$it[k]" to "v" } +
                                    (0 until 8).associate { "p$it" to make() }
                            },
                        "merged into a list" to
                            { make ->
                                (0 until 8).associate<Int, String, Any> { "p$it[0]" to "v" } +
                                    (0 until 8).associate { "p$it" to make() }
                            },
                        "after a value" to
                            { make ->
                                (0 until 8).associate<Int, String, Any> { "p$it" to "v" } +
                                    (0 until 8).associate { "[p$it]" to make() }
                            },
                    )
                val refused = mutableListOf<String>()

                for ((shape, build) in shapes) {
                    for ((kind, make) in kinds) {
                        try {
                            decode(twice + build(make), DecodeOptions(listLimit = 100_000))
                        } catch (_: IndexOutOfBoundsException) {
                            refused.add("$kind $shape")
                        }
                    }
                }

                refused shouldBe emptyList()
            }

            it("does not ask a caller's container for its size through a view of it") {
                var calls = 0
                val tree =
                    object : java.util.TreeMap<String, Any?>() {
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
                val merges = (0 until 500).joinToString("&") { "p$it=L&p$it=x" }
                for ((n, view) in views.withIndex()) {
                    val options =
                        DecodeOptions(
                            decoder = { value, _, kind ->
                                when {
                                    kind == DecodeKind.KEY -> value
                                    value == "V" -> view
                                    value == "L" -> list(5_000)
                                    else -> value
                                }
                            },
                        )
                    withClue(n) {
                        decode("a=V", options).size shouldBe 1
                        decode(linkedMapOf("a" to view)).size shouldBe 1
                    }
                }
                // Also where the limit is passed, and the input is measured for it.
                val shared = list(5_000)
                for (view in views) {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "v=V&$merges",
                            DecodeOptions(
                                decoder = { value, _, kind ->
                                    when {
                                        kind == DecodeKind.KEY -> value
                                        value == "V" -> view
                                        value == "L" -> shared
                                        else -> value
                                    }
                                },
                            ),
                        )
                    }
                }
                calls shouldBe 0
            }

            it("measures late without failing on a value that was dropped") {
                val broken =
                    object : AbstractSet<String>() {
                        override val size: Int
                            get() = error("closed")

                        override fun iterator(): Iterator<String> = error("closed")
                    }
                val big = list(30_000)
                val shared = list(1_000)
                for ((duplicates, query) in
                    listOf(Duplicates.FIRST to "o=x&o=O", Duplicates.LAST to "o=O&o=x")) {
                    val options =
                        DecodeOptions(
                            duplicates = duplicates,
                            decoder = { value, _, kind ->
                                when {
                                    kind == DecodeKind.KEY -> value
                                    value == "B" -> big
                                    value == "L" -> shared
                                    value == "O" -> broken
                                    else -> value
                                }
                            },
                        )

                    // Distinct keys, each merging the list into a map: the count passes 100,000.
                    val merges = (0 until 110).joinToString("&") { "p$it[k]=v&p$it=L" }

                    val result = decode("$query&b=B&$merges", options)

                    result["o"] shouldBe "x"
                }
            }

            it("counts the comma-split items of map input") {
                // Neither the lists nor the keys reach the floor; the split items do.
                val shared = list(1_000)
                val input =
                    (0 until 110).associate<Int, String, Any> { "p$it[]" to shared } +
                        ("q" to "v,".repeat(12_000))

                decode(input, DecodeOptions(comma = true, listLimit = 100_000))
                // Without `comma` the text is one value, whatever it holds.
                shouldThrow<IndexOutOfBoundsException> {
                    decode(input, DecodeOptions(listLimit = 100_000))
                }
            }
        }
    })

/** A caller's own containers, which decode may not read just to measure them. */
private class OwnList(private val items: List<Any?>) : AbstractList<Any?>() {
    override val size: Int
        get() = items.size

    override fun get(index: Int): Any? = items[index]
}

private class OwnMap(private val inner: Map<String, Any?>) : AbstractMap<String, Any?>() {
    override val entries: Set<Map.Entry<String, Any?>>
        get() = inner.entries
}

private class OwnSet(private val items: List<Any?>) : AbstractSet<Any?>() {
    override val size: Int
        get() = items.size

    override fun iterator(): Iterator<Any?> = items.iterator()
}

/** Collections that can be read, but do not tell their size. */
private class UnsizedSet(private val items: List<Any?>) : AbstractSet<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun iterator(): Iterator<Any?> = items.iterator()
}

private class UnsizedCollection(private val items: List<Any?>) : AbstractCollection<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun iterator(): Iterator<Any?> = items.iterator()
}

private class UnsizedList(private val items: List<Any?>) : AbstractList<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun get(index: Int): Any? = items[index]

    override fun iterator(): Iterator<Any?> = items.iterator()
}

private class UnsizedSortedMap(entries: Map<String, Any?>) : java.util.TreeMap<String, Any?>() {
    init {
        for ((key, value) in entries) put(key, value)
    }

    override val size: Int
        get() = throw UnsupportedOperationException("size")
}

// Equal to nothing but itself, although it hashes like every other one of its kind.
private class UnsizedAlike : AbstractSet<Any?>() {
    override val size: Int
        get() = throw UnsupportedOperationException("size")

    override fun iterator(): Iterator<Any?> = emptyList<Any?>().iterator()

    override fun hashCode(): Int = 1

    override fun equals(other: Any?): Boolean = this === other
}

private class ValuesMap(inner: Map<String, Any?>) :
    Map<String, Any?> by inner, IterableValuesMap<String, Any?>

// A map that decode can also read as a list of its values.
private class MapReadAsList(private val inner: Map<String, Any?>) :
    Map<String, Any?> by inner, Iterable<Any?> {
    override fun iterator(): Iterator<Any?> = inner.values.iterator()
}

private fun list(size: Int): List<String> = List(size) { "v$it" }

private fun repeat(times: Int, part: String): String = List(times) { part }.joinToString("&")

private fun returning(shared: Any): DecodeOptions =
    DecodeOptions(
        decoder = { value, _, kind ->
            if (kind != DecodeKind.KEY && (value == "L" || value == "S")) shared else value
        },
    )

private fun identitySet(vararg items: Any): Set<Any> =
    Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>()).apply { addAll(items) }
