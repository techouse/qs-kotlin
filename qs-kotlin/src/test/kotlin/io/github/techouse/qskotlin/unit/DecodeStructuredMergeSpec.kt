package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.util.Collections
import java.util.IdentityHashMap
import java.util.LinkedList
import java.util.SortedMap
import java.util.TreeMap
import kotlin.time.Duration.Companion.seconds

class DecodeStructuredMergeSpec :
    DescribeSpec({
        describe(
            "qs v6.17.1 structured merge, Set deduplication, sparse lists, and boundaries",
        ) {
            it("keeps membership valid when a merged Set contains a shared map") {
                for (updateFirst in listOf(false, true)) {
                    val original = linkedMapOf("x" to "v")
                    val setEntries = listOf("a" to setOf(original), "[a]" to "tail")
                    val mapEntries = listOf("b" to original, "b[y]" to "z")
                    val entries =
                        if (updateFirst) mapEntries + setEntries else setEntries + mapEntries
                    val decoded = decode(linkedMapOf(*entries.toTypedArray()))
                    val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                    val shared = decoded["b"].shouldBeInstanceOf<Map<*, *>>()

                    set.first() shouldBeSameInstanceAs shared
                    set.contains(shared) shouldBe true
                    set.contains(mapOf("x" to "v", "y" to "z")) shouldBe true
                    original shouldBe mapOf("x" to "v")
                }
            }

            it("deduplicates Set members after updates to equal but distinct maps") {
                for (updateFirst in listOf(false, true)) {
                    val first = linkedMapOf("x" to "v")
                    val second = linkedMapOf("x" to "v")
                    val source = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    source.add(first)
                    source.add(second)
                    val setEntries = listOf("a" to source, "[a]" to "tail")
                    val mapEntries = listOf("b" to second, "b[y]" to "z")
                    val entries =
                        if (updateFirst) mapEntries + setEntries else setEntries + mapEntries
                    val decoded = decode(linkedMapOf(*entries.toTypedArray()))
                    val result = decoded["a"].shouldBeInstanceOf<Set<*>>()
                    result shouldBe setOf(mapOf("x" to "v"), mapOf("x" to "v", "y" to "z"), "tail")
                    result.single { it == decoded["b"] } shouldBeSameInstanceAs decoded["b"]
                    second shouldBe first
                }
            }

            it(
                "writes widened aliases through nested Set members, including singleton merges",
            ) {
                for (singleton in listOf(false, true)) {
                    val child = sortedMapOf(1 to "one")
                    val parent =
                        linkedMapOf<String, Any?>(
                            "map" to child,
                            "list" to mutableListOf(child, Undefined()),
                            "keepUndefined" to Undefined(),
                        )
                    val operand = if (singleton) listOf(mapOf("added" to "value")) else "tail"
                    val decoded =
                        decode(
                            linkedMapOf(
                                "a" to setOf(parent),
                                "[a]" to operand,
                                "b" to child,
                                "b[new]" to "two",
                            ),
                        )
                    val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                    val member = set.first().shouldBeInstanceOf<Map<*, *>>()
                    val widened = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                    widened["new"] shouldBe "two"
                    member["map"] shouldBeSameInstanceAs widened
                    val nested = member["list"].shouldBeInstanceOf<List<*>>()
                    nested[0] shouldBeSameInstanceAs widened
                    nested[1].shouldBeInstanceOf<Undefined>()
                    member["keepUndefined"].shouldBeInstanceOf<Undefined>()
                    set.contains(member) shouldBe true
                    child shouldBe sortedMapOf(1 to "one")
                }
            }

            it("keeps a Set member that becomes cyclic through an alias") {
                for (cycleFirst in listOf(false, true)) {
                    val original = linkedMapOf<String, Any?>("x" to "v")
                    val setEntries = listOf("a" to setOf(original), "[a]" to "tail")
                    val mapEntries = listOf("b" to original, "b[self]" to original)
                    val entries =
                        if (cycleFirst) mapEntries + setEntries else setEntries + mapEntries
                    val decoded = decode(linkedMapOf(*entries.toTypedArray()))
                    val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                    val shared = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                    set.size shouldBe 2
                    set.first() shouldBeSameInstanceAs shared
                    shared["self"] shouldBeSameInstanceAs shared
                    set.contains(shared) shouldBe true
                    set.contains("tail") shouldBe true
                    original shouldBe mapOf("x" to "v")
                }
            }

            it("numbers distinct Set members in encounter order when a merge produces a map") {
                val repeated = decode(linkedMapOf("a" to setOf("x"), "[a]" to "x", "a[tag]" to "z"))
                repeated["a"] shouldBe mapOf("0" to "x", "tag" to "z")
                val distinct = decode(linkedMapOf("a" to setOf("x"), "[a]" to "y", "a[tag]" to "z"))
                distinct["a"] shouldBe mapOf("0" to "x", "1" to "y", "tag" to "z")
                val equalMaps =
                    decode(
                        linkedMapOf(
                            "a" to setOf(mapOf("value" to "x")),
                            "[a]" to listOf("separator", mapOf("value" to "x")),
                            "a[tag]" to "z",
                        ),
                    )
                equalMaps["a"] shouldBe
                    mapOf("0" to mapOf("value" to "x"), "1" to "separator", "tag" to "z")
            }

            it("retains pending equal candidates across consecutive Set merges") {
                val first = linkedMapOf("x" to "v")
                val second = linkedMapOf("x" to "v")
                val both = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                both.add(first)
                both.add(second)
                val decoded =
                    decode(
                        linkedMapOf(
                            "a.items" to both,
                            "a[items]" to "first tail",
                            "[a][items]" to "second tail",
                            "b" to second,
                            "b[y]" to "z",
                        ),
                        DecodeOptions(allowDots = true),
                    )
                val nested = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                nested["items"] shouldBe
                    setOf(first, mapOf("x" to "v", "y" to "z"), "first tail", "second tail")
            }

            it("uses distinct Set positions before a sparse merge with lists disabled") {
                val member = mapOf("x" to "v")
                val both = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                both.add(member)
                both.add(linkedMapOf("x" to "v"))
                val decoded =
                    decode(
                        linkedMapOf(
                            "a.items" to both,
                            "a[items]" to emptyList<Any?>(),
                            "[a][items]" to listOf(Undefined(), mapOf("new" to "value")),
                        ),
                        DecodeOptions(allowDots = true, parseLists = false),
                    )
                val nested = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                nested["items"] shouldBe mapOf("0" to member, "1" to mapOf("new" to "value"))
            }

            it("looks up absent and reinserted cyclic Set members without hashing them") {
                val original = linkedMapOf<String, Any?>("x" to "v")
                val decoded =
                    decode(
                        linkedMapOf(
                            "a" to setOf(original),
                            "[a]" to listOf("tail", mapOf("stable" to "v")),
                            "b" to original,
                            "b[self]" to original,
                        ),
                    )
                val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()
                val shared = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                val anotherCycle = linkedMapOf<String, Any?>()
                anotherCycle["self"] = anotherCycle

                set.remove(shared) shouldBe true
                set.contains(shared) shouldBe false
                set.remove(shared) shouldBe false
                set.add(shared) shouldBe true
                set.contains(shared) shouldBe true
                set.contains(anotherCycle) shouldBe false
                set.add(anotherCycle) shouldBe true
                set.contains(anotherCycle) shouldBe true
                set.contains(mapOf("stable" to "v")) shouldBe true
            }

            it("walks caller-owned sequential lists without indexed reads") {
                var indexedReads = 0
                val list =
                    object : LinkedList<Any?>() {
                        override fun get(index: Int): Any? {
                            indexedReads++
                            return super.get(index)
                        }
                    }
                repeat(256) { list.add(it) }
                val original = setOf(list)
                val result =
                    decode(
                        linkedMapOf("a" to setOf("first"), "[a]" to "second", "b" to original),
                    )

                result["a"] shouldBe setOf("first", "second")
                result["b"] shouldBeSameInstanceAs original
                original.single() shouldBeSameInstanceAs list
                indexedReads shouldBe 0
            }

            it("finalizes a singleton Set without hashing its shared acyclic graph") {
                var hashes = 0
                val leafKey =
                    object {
                        override fun hashCode(): Int {
                            hashes++
                            return 11
                        }
                    }
                var original: Map<*, *> = linkedMapOf(leafKey to "value")
                repeat(12) { original = linkedMapOf("left" to original, "right" to original) }
                hashes = 0

                val decoded =
                    decode(
                        linkedMapOf(
                            "a" to setOf(original),
                            "[a]" to listOf(mapOf("added" to "value")),
                        ),
                    )
                val result = decoded["a"].shouldBeInstanceOf<Set<*>>()
                val member = result.single().shouldBeInstanceOf<Map<*, *>>()
                member["left"] shouldBeSameInstanceAs member["right"]
                member["added"] shouldBe "value"
                result.contains(member) shouldBe true
                (hashes <= 2) shouldBe true
            }

            it("indexes shared acyclic graphs without rehashing repeated edges") {
                for (turnIntoMap in listOf(true, false)) {
                    var hashes = 0
                    val leafKey =
                        object {
                            override fun hashCode(): Int {
                                hashes++
                                return 11
                            }
                        }
                    fun sharedGraph(): Map<*, *> {
                        var node: Map<*, *> = linkedMapOf(leafKey to "value")
                        repeat(12) { node = linkedMapOf("left" to node, "right" to node) }
                        return node
                    }
                    val first = sharedGraph()
                    val equal = sharedGraph()
                    val candidates = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    candidates.add(first)
                    candidates.add(equal)
                    hashes = 0
                    val input = linkedMapOf("a" to candidates, "[a]" to "tail")
                    if (turnIntoMap) input["a[tag]"] = "value"

                    val result = decode(input)["a"]
                    val member =
                        if (turnIntoMap) {
                                val map = result.shouldBeInstanceOf<Map<*, *>>()
                                map.keys.toList() shouldBe listOf("0", "1", "tag")
                                map["1"] shouldBe "tail"
                                map["tag"] shouldBe "value"
                                map["0"]
                            } else {
                                val set = result.shouldBeInstanceOf<Set<*>>()
                                set.size shouldBe 2
                                set.contains(equal) shouldBe true
                                set.contains("tail") shouldBe true
                                set.first()
                            }
                            .shouldBeInstanceOf<Map<*, *>>()
                    member["left"] shouldBeSameInstanceAs member["right"]
                    (hashes <= 32) shouldBe true
                }
            }

            it("indexes deep acyclic maps and lists without using the JVM call stack") {
                fun nested(): Pair<Any, Int> {
                    var value: Any = "leaf"
                    var hash = value.hashCode()
                    repeat(2500) {
                        value = listOf(linkedMapOf("next" to value))
                        hash = 31 + ("next".hashCode() xor hash)
                    }
                    return value to hash
                }
                val (original, hash) = nested()
                val (equal, _) = nested()
                val set =
                    decode(linkedMapOf("a" to setOf(original), "[a]" to "tail"))["a"]
                        .shouldBeInstanceOf<Set<*>>()

                set.size shouldBe 2
                set.contains(equal) shouldBe true
                set.hashCode() shouldBe hash + "tail".hashCode()
            }

            it("deduplicates unordered nested Sets by value even with colliding hashes") {
                val first = mapOf("values" to linkedSetOf("AaAa", "BBBB"), "missing" to null)
                val equal = mapOf("values" to linkedSetOf("BBBB", "AaAa"), "missing" to null)
                val other = mapOf("values" to linkedSetOf("AaBB", "BBAa"), "missing" to null)
                first.hashCode() shouldBe other.hashCode()
                val input = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                input.add(first)
                input.add(equal)
                input.add(other)
                val decoded = decode(linkedMapOf("a" to input, "[a]" to "tail"))
                val set = decoded["a"].shouldBeInstanceOf<Set<*>>()
                set.size shouldBe 3
                set.contains(first) shouldBe true
                set.contains(equal) shouldBe true
                set.contains(other) shouldBe true
                set.hashCode() shouldBe setOf(first, other, "tail").hashCode()
            }

            it("keeps unequal container members with the same structural hash") {
                val pairs =
                    listOf(
                        mapOf("a" to "") to mapOf("a" to "", "extra" to "extra"),
                        mapOf("Aa" to null) to mapOf("BB" to null),
                        emptyList<Int>() to listOf(-30),
                        listOf(0, 31) to listOf(1, 0),
                        emptySet<Int>() to setOf(0),
                        setOf(1, 4) to setOf(2, 3),
                    )
                for ((first, second) in pairs) {
                    first.hashCode() shouldBe second.hashCode()
                    val candidates = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                    candidates.add(first)
                    candidates.add(second)
                    val merged =
                        decode(linkedMapOf("a" to candidates, "[a]" to "tail"))["a"]
                            .shouldBeInstanceOf<Set<*>>()

                    merged.size shouldBe 3
                    merged.contains(first) shouldBe true
                    merged.contains(second) shouldBe true
                    merged.hashCode() shouldBe
                        first.hashCode() + second.hashCode() + "tail".hashCode()
                }
            }

            it("keeps the Set ordered and mutable after final deduplication") {
                val first = linkedMapOf("x" to "v")
                val second = linkedMapOf("x" to "v")
                val input = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                input.add(first)
                input.add(second)
                val decoded = decode(linkedMapOf("a" to input, "[a]" to listOf("tail", "tail")))
                val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()

                set.toList() shouldBe listOf(first, "tail")
                set.hashCode() shouldBe setOf(first, "tail").hashCode()
                set.add(second) shouldBe false
                set.remove(second) shouldBe true
                set.remove(second) shouldBe false
                set.add(null) shouldBe true
                set.add(null) shouldBe false
                set.toList() shouldBe listOf("tail", null)
                input.size shouldBe 2
            }

            it("supports adding a second member to a singleton merged Set") {
                val original = setOf(mapOf("old" to "value"))
                val decoded =
                    decode(
                        linkedMapOf("a" to original, "[a]" to listOf(mapOf("new" to "value"))),
                    )
                val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()
                val expected = mapOf("old" to "value", "new" to "value")

                set.add(expected) shouldBe false
                set.add("tail") shouldBe true
                set.toList() shouldBe listOf(expected, "tail")
                set.hashCode() shouldBe setOf(expected, "tail").hashCode()
                set.remove(expected) shouldBe true
                set.contains(expected) shouldBe false
            }

            it("uses occupied entries when applying list limits to structured list merges") {
                val left = listOf("first", "second")
                val right = listOf("third", "fourth")
                val input = linkedMapOf("a" to left, "[a]" to right)

                decode(input, DecodeOptions(listLimit = 4))["a"] shouldBe left + right
                decode(input, DecodeOptions(listLimit = 3))["a"] shouldBe
                    mapOf("0" to "first", "1" to "second", "2" to "third", "3" to "fourth")
                shouldThrow<IndexOutOfBoundsException> {
                    decode(input, DecodeOptions(listLimit = 3, throwOnLimitExceeded = true))
                }
                val sparse =
                    linkedMapOf(
                        "a" to listOf(Undefined(), "x"),
                        "[a]" to listOf(Undefined(), "y"),
                    )
                decode(sparse, DecodeOptions(parseLists = false))["a"] shouldBe
                    mapOf("1" to "x", "2" to "y")
                decode(linkedMapOf("a" to emptySet<Any?>(), "[a]" to emptyList<Any?>()))[
                    "a"] shouldBe emptySet<Any?>()
            }

            it("writes sparse list entries into sorted maps according to their key policy") {
                val comparable = sortedMapOf("1" to "old")
                val incompatible = sortedMapOf(1 to "integer")
                val sparse = listOf(Undefined(), "item")
                val decoded =
                    decode(
                        linkedMapOf(
                            "a" to comparable,
                            "[a]" to sparse,
                            "b" to incompatible,
                            "[b]" to sparse,
                        ),
                    )
                val a = decoded["a"].shouldBeInstanceOf<SortedMap<*, *>>()
                val b = decoded["b"].shouldBeInstanceOf<Map<*, *>>()
                a shouldBe mapOf("1" to listOf("old", "item"))
                b shouldBe mapOf(1 to "integer", "1" to "item")
                comparable shouldBe sortedMapOf("1" to "old")
                incompatible shouldBe sortedMapOf(1 to "integer")
            }

            it("preserves a cyclic map in a singleton merged Set") {
                val original = linkedMapOf<String, Any?>()
                original["self"] = original
                val decoded =
                    decode(
                        linkedMapOf("a" to setOf(original), "[a]" to listOf(mapOf("y" to "z"))),
                    )
                val set = decoded["a"].shouldBeInstanceOf<MutableSet<Any?>>()
                val merged = set.single().shouldBeInstanceOf<Map<*, *>>()

                merged["self"] shouldBeSameInstanceAs merged
                merged["y"] shouldBe "z"
                set.contains(merged) shouldBe true
                set.remove(merged) shouldBe true
                set.isEmpty() shouldBe true
                set.add(merged) shouldBe true
                set.add("tail") shouldBe true
                set.first() shouldBeSameInstanceAs merged
                set.contains(merged) shouldBe true
                original.containsKey("y") shouldBe false
            }

            it(
                "preserves singleton and two-entry IdentityHashMap semantics across copy, merge, overflow, and conflict (F03)",
            ) {
                // F03 Fixture 5: Singleton IdentityHashMap
                val k1 = String(charArrayOf('k'))
                val k2 = String(charArrayOf('k'))
                val singletonId = IdentityHashMap<Any?, Any?>().apply { put(k1, 1) }

                val copiedOnly =
                    decode(mapOf("a" to singletonId))["a"].shouldBeInstanceOf<
                        IdentityHashMap<*, *>,
                    >()
                copiedOnly shouldNotBeSameInstanceAs singletonId
                copiedOnly[k1] shouldBe 1
                copiedOnly[k2] shouldBe null

                val mergedSingleton =
                    decode(linkedMapOf("a" to singletonId, "[a]" to mapOf("extra" to "z")))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                mergedSingleton shouldNotBeSameInstanceAs singletonId
                mergedSingleton[k1] shouldBe 1
                mergedSingleton[k2] shouldBe null
                mergedSingleton["extra"] shouldBe "z"
                singletonId.containsKey("extra") shouldBe false

                // F03 Fixture 6: Two-entry IdentityHashMap
                val twoId =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(k1, "first")
                        put(k2, "second")
                    }

                val twoCopied =
                    decode(mapOf("a" to twoId))["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                twoCopied shouldNotBeSameInstanceAs twoId
                twoCopied.size shouldBe 2
                twoCopied[k1] shouldBe "first"
                twoCopied[k2] shouldBe "second"

                val leftMerged =
                    decode(linkedMapOf("a" to twoId, "[a]" to mapOf("extra" to "z")))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                leftMerged.size shouldBe 3
                leftMerged[k1] shouldBe "first"
                leftMerged[k2] shouldBe "second"

                val rightMerged =
                    decode(linkedMapOf("a" to mapOf("extra" to "z"), "[a]" to twoId))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                rightMerged.size shouldBe 3
                rightMerged[k1] shouldBe "first"
                rightMerged[k2] shouldBe "second"

                // Overflow-left + append
                val ovLeftRaw = decode(linkedMapOf("a[21]" to "x", "[a]" to twoId, "a" to "y"))["a"]
                (ovLeftRaw is Utils.OverflowMap) shouldBe false
                val ovLeft = ovLeftRaw.shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(ovLeft) shouldBe true
                ovLeft.size shouldBe 4
                ovLeft[k1] shouldBe "first"
                ovLeft[k2] shouldBe "second"
                ovLeft.entries.first { it.key == "21" }.value shouldBe "x"
                ovLeft.entries.first { it.key == "22" }.value shouldBe "y"

                // Overflow-left with two distinct "555" identity keys + shift
                val s555a = String(charArrayOf('5', '5', '5'))
                val s555b = String(charArrayOf('5', '5', '5'))
                val two555 =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(s555a, "first555")
                        put(s555b, "second555")
                    }
                val ov555 =
                    decode(linkedMapOf("a[21]" to "x", "[a]" to two555))["a"].shouldBeInstanceOf<
                        IdentityHashMap<*, *>,
                    >()
                ov555.size shouldBe 3
                ov555[s555a] shouldBe "first555"
                ov555[s555b] shouldBe "second555"

                val shifted555 = Utils.merge("s", ov555).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                shifted555.size shouldBe 4
                val shifted555ByKey = shifted555.entries.associate { it.key.toString() to it.value }
                shifted555ByKey.keys.size shouldBe 4
                shifted555ByKey["0"] shouldBe "s"
                shifted555ByKey["21"] shouldBe "x"
                setOf(shifted555ByKey["555"], shifted555ByKey["556"]) shouldBe
                    setOf("first555", "second555")

                // Overflow-right + append
                val ovRight =
                    decode(linkedMapOf("a" to twoId, "a[21]" to "x", "[a]" to "y"))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(ovRight) shouldBe true
                ovRight.size shouldBe 4
                ovRight[k1] shouldBe "first"
                ovRight[k2] shouldBe "second"

                // Conflict-list conversion with IdentityHashMap
                val confId =
                    decode(linkedMapOf("a[b]" to "x", "a" to "y", "[a]" to twoId))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                confId.size shouldBe 4
                confId[k1] shouldBe "first"
                confId[k2] shouldBe "second"

                // Occupied numeric-slot skip on pure identity map
                val id9007 =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(String("9007199254740992".toCharArray()), "kept")
                    }
                val skipped =
                    decode(
                            linkedMapOf(
                                "a[9007199254740991]" to "x",
                                "[a]" to id9007,
                                "a" to "y",
                            ),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                skipped.size shouldBe 3
                skipped.entries.count { it.key == "9007199254740992" } shouldBe 1
                skipped.entries.first { it.key == "9007199254740992" }.value shouldBe "kept"
                skipped.entries.first { it.key == "9007199254740993" }.value shouldBe "y"

                // Later explicit synthesized numeric key merges into ONE entry
                val mergedSynth =
                    decode(
                            linkedMapOf(
                                "a[9007199254740991]" to "x",
                                "[a]" to twoId,
                                "a" to "y",
                                "a[9007199254740992]" to "kept",
                            ),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                mergedSynth.entries.count { it.key == "9007199254740992" } shouldBe 1
                mergedSynth.entries.first { it.key == "9007199254740992" }.value shouldBe
                    listOf("y", "kept")

                // Merging exact reference k1 updates ONLY k1, leaving k2 untouched
                val updatedK1 =
                    decode(linkedMapOf("a" to twoId, "[a]" to mapOf(k1 to "updated")))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                updatedK1.size shouldBe 2
                updatedK1[k1] shouldBe listOf("first", "updated")
                updatedK1[k2] shouldBe "second"
            }

            it(
                "preserves TreeMap comparators, collision-checked right priming, and HybridIdentityMap widening (F03)",
            ) {
                // Case-insensitive TreeMap
                val ciTree =
                    TreeMap<String, Any?>(String.CASE_INSENSITIVE_ORDER).apply { put("A", "1") }

                val ciCopied = decode(mapOf("a" to ciTree))["a"].shouldBeInstanceOf<TreeMap<*, *>>()
                ciCopied shouldNotBeSameInstanceAs ciTree
                ciCopied["a"] shouldBe "1"

                val ciExtra =
                    decode(linkedMapOf("a" to ciTree, "[a]" to mapOf("extra" to "z")))["a"]
                        .shouldBeInstanceOf<TreeMap<*, *>>()
                ciExtra["a"] shouldBe "1"
                ciExtra["EXTRA"] shouldBe "z"
                ciTree.containsKey("extra") shouldBe false

                val ciMerged =
                    decode(linkedMapOf("a" to ciTree, "[a]" to mapOf("a" to "2")))["a"]
                        .shouldBeInstanceOf<TreeMap<*, *>>()
                ciMerged["A"] shouldBe listOf("1", "2")
                ciMerged["a"] shouldBe listOf("1", "2")

                // Null key triggers NPE widening to LinkedHashMap
                val ciNullWidened =
                    decode(linkedMapOf("a" to ciTree, "[a]" to mapOf<Any?, Any?>(null to "z")))["a"]
                        .shouldBeInstanceOf<LinkedHashMap<*, *>>()
                ciNullWidened["A"] shouldBe "1"
                ciNullWidened[null] shouldBe "z"

                // Right-hand compatible TreeMap under overflow stays unwrapped TreeMap
                val ciRightOvRaw = decode(linkedMapOf("a[21]" to "x", "[a]" to ciTree))["a"]
                (ciRightOvRaw is Utils.OverflowMap) shouldBe false
                val ciRightOv = ciRightOvRaw.shouldBeInstanceOf<TreeMap<*, *>>()
                Utils.isOverflow(ciRightOv) shouldBe true
                ciRightOv["a"] shouldBe "1"
                ciRightOv["21"] shouldBe "x"

                // Right-hand TreeMap priming collision abort preserves BOTH "A" and "a"
                val ciB =
                    TreeMap<String, Any?>(String.CASE_INSENSITIVE_ORDER).apply { put("B", "3") }
                val ciAborted =
                    decode(
                            linkedMapOf(
                                "a" to linkedMapOf("A" to "1", "a" to "2"),
                                "[a]" to ciB,
                            ),
                        )["a"]
                        .shouldBeInstanceOf<LinkedHashMap<*, *>>()
                ciAborted shouldBe mapOf("A" to "1", "a" to "2", "B" to "3")

                // Comparator-distinct equals-equal Box keys in TreeMap
                class Box(val label: String, val order: Int) {
                    override fun equals(other: Any?): Boolean = other is Box && other.label == label

                    override fun hashCode(): Int = label.hashCode()
                }
                val b1 = Box("k", 1)
                val b2 = Box("k", 2)
                val boxTree =
                    TreeMap<Box, Any?>(compareBy { it.order }).apply {
                        put(b1, "first")
                        put(b2, "second")
                    }

                // Left-operand CCE widening -> unwrapped HybridIdentityMap
                val boxLeftExtra =
                    decode(linkedMapOf("a" to boxTree, "[a]" to mapOf("extra" to "z")))["a"]
                        .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                boxLeftExtra.size shouldBe 3
                boxLeftExtra[b1] shouldBe "first"
                boxLeftExtra[b2] shouldBe "second"
                boxLeftExtra[Box("k", 99)] shouldBe null
                boxLeftExtra["extra"] shouldBe "z"
                boxTree.size shouldBe 2

                // Left-operand NPE widening -> unwrapped HybridIdentityMap
                val boxLeftNull =
                    decode(
                            linkedMapOf(
                                "a" to boxTree,
                                "[a]" to mapOf<Any?, Any?>(null to "z"),
                            ),
                        )["a"]
                        .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                boxLeftNull.size shouldBe 3
                boxLeftNull[b1] shouldBe "first"
                boxLeftNull[b2] shouldBe "second"
                boxLeftNull[null] shouldBe "z"

                // Right-operand plain merge -> unwrapped HybridIdentityMap
                val boxRightPlain =
                    decode(linkedMapOf("a" to mapOf("extra" to "z"), "[a]" to boxTree))["a"]
                        .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                boxRightPlain.size shouldBe 3
                boxRightPlain[b1] shouldBe "first"
                boxRightPlain[b2] shouldBe "second"
                boxRightPlain["extra"] shouldBe "z"

                // Overflow-left + append -> unwrapped HybridIdentityMap tracked in
                // WeakIdentityTable
                val boxOvLeftRaw =
                    decode(linkedMapOf("a[21]" to "x", "[a]" to boxTree, "a" to "y"))["a"]
                (boxOvLeftRaw is Utils.OverflowMap) shouldBe false
                val boxOvLeft = boxOvLeftRaw.shouldBeInstanceOf<Utils.HybridIdentityMap>()
                Utils.isOverflow(boxOvLeft) shouldBe true
                boxOvLeft.size shouldBe 4
                boxOvLeft["21"] shouldBe "x"
                boxOvLeft["22"] shouldBe "y"
                boxOvLeft[b1] shouldBe "first"
                boxOvLeft[b2] shouldBe "second"
                boxTree.size shouldBe 2
            }

            it(
                    "terminates cleanly when cyclic structured inputs meet during merge (D6 / 6b64e77 safety guard)",
                )
                .config(timeout = 5.seconds) {
                    // Two cyclic maps meeting on the same path
                    val c1 = mutableMapOf<String, Any?>("x" to "1")
                    c1["self"] = c1
                    val c2 = mutableMapOf<String, Any?>("y" to "2")
                    c2["self"] = c2

                    val mergedMaps = decode(linkedMapOf("a" to c1, "[a]" to c2))
                    val aMap = mergedMaps["a"].shouldBeInstanceOf<Map<*, *>>()
                    aMap shouldNotBeSameInstanceAs c1
                    aMap shouldNotBeSameInstanceAs c2
                    aMap["x"] shouldBe "1"
                    aMap["y"] shouldBe "2"
                    aMap.containsKey("self") shouldBe true
                    c1.containsKey("y") shouldBe false
                    c2.containsKey("x") shouldBe false

                    // Two cyclic lists meeting on the same path
                    val l1 = mutableListOf<Any?>()
                    l1.add(l1)
                    val l2 = mutableListOf<Any?>()
                    l2.add(l2)
                    val mergedLists = decode(linkedMapOf("a" to l1, "[a]" to l2))
                    val aList = mergedLists["a"].shouldBeInstanceOf<List<*>>()
                    aList shouldNotBeSameInstanceAs l1
                    aList shouldNotBeSameInstanceAs l2
                    l1.size shouldBe 1
                    l2.size shouldBe 1

                    // Cross-type cyclic list + cyclic map meeting on the same path
                    val lc = mutableListOf<Any?>()
                    lc.add(lc)
                    val mc = mutableMapOf<String, Any?>("extra" to "z")
                    mc["0"] = mc
                    val mergedCross = decode(linkedMapOf("a" to lc, "[a]" to mc))
                    val aCross = mergedCross["a"].shouldBeInstanceOf<Map<*, *>>()
                    aCross["extra"] shouldBe "z"
                    aCross.containsKey("0") shouldBe true

                    // Mutual 2-cycles meeting
                    val a1 = mutableMapOf<String, Any?>("k1" to "v1")
                    val a2 = mutableMapOf<String, Any?>("k2" to "v2")
                    a1["next"] = a2
                    a2["next"] = a1
                    val b1 = mutableMapOf<String, Any?>("m1" to "w1")
                    val b2 = mutableMapOf<String, Any?>("m2" to "w2")
                    b1["next"] = b2
                    b2["next"] = b1
                    val mergedMutual = decode(linkedMapOf("a" to a1, "[a]" to b1))
                    val aMut = mergedMutual["a"].shouldBeInstanceOf<Map<*, *>>()
                    aMut["k1"] shouldBe "v1"
                    aMut["m1"] shouldBe "w1"
                    val nextMut = aMut["next"].shouldBeInstanceOf<Map<*, *>>()
                    nextMut["k2"] shouldBe "v2"
                    nextMut["m2"] shouldBe "w2"

                    // Shared non-cyclic diamond references preserve alias identity and merge
                    // both branches into the shared copied map, matching Node qs v6.17.1
                    val shared = mutableMapOf<String, Any?>("x" to "1")
                    val diamond =
                        decode(
                            linkedMapOf(
                                "a" to mapOf("p" to shared, "q" to shared),
                                "[a]" to
                                    mapOf(
                                        "p" to mapOf("y" to "2"),
                                        "q" to mapOf("y" to "3"),
                                    ),
                            ),
                        )
                    val diamondA = diamond["a"].shouldBeInstanceOf<Map<*, *>>()
                    (diamondA["p"] === diamondA["q"]) shouldBe true
                    diamond shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "p" to mapOf("x" to "1", "y" to listOf("2", "3")),
                                    "q" to mapOf("x" to "1", "y" to listOf("2", "3")),
                                ),
                        )
                    shared shouldBe mapOf("x" to "1")
                }

            it("preserves explicit null targets when merging into maps and overflow maps") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a&a[b]=x",
                        DecodeOptions(
                            strictNullHandling = true,
                            listLimit = 1,
                            throwOnLimitExceeded = true,
                        ),
                    )
                }
                decode(
                    "a&a[b]=x",
                    DecodeOptions(strictNullHandling = true, listLimit = 1),
                ) shouldBe mapOf("a" to mapOf("0" to null, "1" to mapOf("b" to "x")))
                decode(
                    "a&a[b]=x",
                    DecodeOptions(strictNullHandling = true, listLimit = 2),
                ) shouldBe mapOf("a" to listOf(null, mapOf("b" to "x")))

                decode(
                    "a&a[2]=x&[a]=y",
                    DecodeOptions(strictNullHandling = true, listLimit = 1),
                ) shouldBe mapOf("a" to mapOf("0" to null, "2" to "x", "3" to "y"))

                // null as occupied list element vs absent key insertion vs null source no-op
                decode(
                    "a&a=y",
                    DecodeOptions(strictNullHandling = true, listLimit = 2),
                ) shouldBe mapOf("a" to listOf(null, "y"))
                decode("a=1&b", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("a" to "1", "b" to null)
                decode(linkedMapOf("a" to "keep", "[a]" to null)) shouldBe
                    mapOf("a" to listOf("keep", null))
            }

            it(
                "enforces canonical numeric-root currentListLength for lists and UTF-16 strings independent of parseLists (D10)",
            ) {
                val strict = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val strictNoLists =
                    DecodeOptions(
                        listLimit = 1,
                        throwOnLimitExceeded = true,
                        parseLists = false,
                    )

                for (opts in listOf(strict, strictNoLists)) {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(mapOf("0[]" to listOf(listOf("a", "b"))), opts)
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(mapOf("0[]" to listOf("ab")), opts)
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(mapOf("0[]" to listOf("😀")), opts)
                    }
                }

                // Non-canonical, bracketed, non-numeric, or out-of-range parent keys do not
                // trigger
                decode(mapOf("[0][]" to listOf(listOf("a", "b"))), strict) shouldBe
                    mapOf("0" to listOf(listOf("a", "b")))
                decode(mapOf("a[0][]" to listOf(listOf("a", "b"))), strict) shouldBe
                    mapOf("a" to listOf(listOf(listOf("a", "b"))))
                decode(mapOf("00[]" to listOf(listOf("a", "b"))), strict) shouldBe
                    mapOf("00" to listOf(listOf("a", "b")))
                decode(mapOf("1[]" to listOf(listOf("a", "b"))), strict) shouldBe
                    mapOf("1" to listOf(listOf("a", "b")))
                decode(mapOf("0[]" to "abc"), strict) shouldBe mapOf("0" to listOf("abc"))
                decode(mapOf("+0[]" to listOf(listOf("a", "b"))), strict) shouldBe
                    mapOf("+0" to listOf(listOf("a", "b")))
                decode(
                    mapOf("9007199254740992[]" to listOf(listOf("a", "b"))),
                    strict,
                ) shouldBe mapOf("9007199254740992" to listOf(listOf("a", "b")))

                // Non-list/non-string entries and Decision D10 (map "length" / "map[]") do not
                // throw
                decode(mapOf("0[]" to listOf(1)), strict) shouldBe mapOf("0" to listOf(1))
                decode(mapOf("0[]" to listOf(null)), strict) shouldBe mapOf("0" to listOf(null))
                decode(mapOf("0[]" to listOf(true)), strict) shouldBe mapOf("0" to listOf(true))
                decode(mapOf("0[]" to listOf(mapOf("a" to 1, "b" to 2))), strict) shouldBe
                    mapOf("0" to listOf(mapOf("a" to 1, "b" to 2)))
                decode(mapOf("0[]" to listOf(mapOf("length" to 1))), strict) shouldBe
                    mapOf("0" to listOf(mapOf("length" to 1)))
                decode(mapOf("map[]" to listOf("x")), strict) shouldBe mapOf("map" to listOf("x"))
            }
        }
    })
