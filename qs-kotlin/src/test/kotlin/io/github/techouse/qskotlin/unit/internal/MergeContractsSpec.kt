package io.github.techouse.qskotlin.unit.internal

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.math.BigDecimal
import java.util.AbstractMap.SimpleEntry
import java.util.Collections
import java.util.IdentityHashMap
import java.util.SortedMap
import java.util.TreeMap

class MergeContractsSpec :
    FunSpec({
        test("structured numeric operands follow the merge truthiness of their own type") {
            // qs 6.17.2: falsy values are real merge values; only Undefined is skipped
            val ignored = listOf(Undefined())
            val retained =
                listOf(
                    null,
                    "",
                    false,
                    0.toByte(),
                    0.toShort(),
                    0,
                    0L,
                    0f,
                    -0f,
                    Float.NaN,
                    0.0,
                    -0.0,
                    Double.NaN,
                    "0",
                    true,
                    1.toByte(),
                    (-1).toShort(),
                    2,
                    -2L,
                    0.5f,
                    0.5,
                    Float.POSITIVE_INFINITY,
                    Double.NEGATIVE_INFINITY,
                    BigDecimal.ZERO,
                )
            for (value in ignored) {
                decode(linkedMapOf("a" to "start", "[a]" to value)) shouldBe mapOf("a" to "start")
            }
            for (value in retained) {
                decode(linkedMapOf("a" to "start", "[a]" to value)) shouldBe
                    mapOf("a" to listOf("start", value))
            }
        }

        test("a comparator rejection during a child merge widens the live parent and its aliases") {
            for (failure in
                listOf<() -> RuntimeException>(
                    { ClassCastException() },
                    { NullPointerException() },
                )) {
                var rejectLater = false
                val comparator =
                    Comparator<Any?> { left, right ->
                        if (rejectLater && (left == "later" || right == "later")) throw failure()
                        (left as String).compareTo(right as String)
                    }
                val original =
                    TreeMap<Any?, Any?>(comparator).apply { put("early", listOf("start")) }
                val streamed = Iterable {
                    // The child is unpacked after the parent has accepted both source keys.
                    rejectLater = true
                    listOf("next").iterator()
                }
                val input =
                    linkedMapOf(
                        "a" to original,
                        "[a]" to linkedMapOf("early" to streamed, "later" to "end"),
                        "alias" to original,
                    )

                val decoded = decode(input)
                val result = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                (result is SortedMap<*, *>) shouldBe false
                result shouldBe mapOf("early" to listOf("start", "next"), "later" to "end")
                decoded["alias"] shouldBeSameInstanceAs result
                original shouldBe mapOf("early" to listOf("start"))
            }
        }

        test("legacy map and scalar merging preserves a sorted map when the key is compatible") {
            val comparator = String.CASE_INSENSITIVE_ORDER
            val original = TreeMap<String, Any?>(comparator).apply { put("Name", "old") }
            val decoded =
                decode(
                    linkedMapOf("a" to original, "[a]" to "name", "b" to original),
                    DecodeOptions(strictMerge = false),
                )
            val result = decoded["a"].shouldBeInstanceOf<SortedMap<*, *>>()
            result.comparator() shouldBeSameInstanceAs comparator
            result.keys.toList() shouldBe listOf("Name")
            result["NAME"] shouldBe true
            decoded["b"] shouldBeSameInstanceAs result
            original["Name"] shouldBe "old"
        }

        test(
            "legacy map and scalar merging widens incompatible sorted keys without changing the input",
        ) {
            val natural = sortedMapOf(2 to "second", 1 to "first")
            val nullRejecting =
                TreeMap<Any?, Any?>(
                        Comparator { left, right ->
                            if (left == "flag" || right == "flag") throw NullPointerException()
                            (left as String).compareTo(right as String)
                        },
                    )
                    .apply { put("name", "value") }

            for (original in listOf(natural, nullRejecting)) {
                val originalEntries = original.entries.map { it.key to it.value }
                val decoded =
                    decode(
                        linkedMapOf("a" to original, "[a]" to "flag", "b" to original),
                        DecodeOptions(strictMerge = false),
                    )
                val result = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                result.entries.map { it.key to it.value } shouldBe
                    originalEntries + ("flag" to true)
                decoded["b"] shouldBeSameInstanceAs result
                original.entries.map { it.key to it.value } shouldBe originalEntries
            }
        }

        test("legacy widening preserves distinct non-string references that compare equal") {
            val first = EqualLabel("name", 1)
            val second = EqualLabel("name", 2)
            val original =
                TreeMap<EqualLabel, Any?>(compareBy { it.order }).apply {
                    put(first, "first")
                    put(second, "second")
                }
            val decoded =
                decode(
                    linkedMapOf("a" to original, "[a]" to "flag"),
                    DecodeOptions(strictMerge = false),
                )
            val result = decoded["a"].shouldBeInstanceOf<Utils.HybridIdentityMap>()
            result[first] shouldBe "first"
            result[second] shouldBe "second"
            result[EqualLabel("name", 3)] shouldBe null
            result["flag"] shouldBe true
            result.size shouldBe 3
            original.size shouldBe 2
        }

        test("sorted overflow appends skip occupied numeric keys and retain their comparator") {
            val comparator = compareByDescending<Any?> { it.toString() }
            val overflow =
                TreeMap<Any?, Any?>(comparator).apply {
                    put("3", "original")
                    put("4", "explicit")
                }
            Utils.setOverflowMeta(overflow, 3)
            val combined = Utils.combine(overflow, listOf("first", "second"), limit = 1)
            val result = combined.shouldBeInstanceOf<SortedMap<*, *>>()

            result shouldBeSameInstanceAs overflow
            result.comparator() shouldBeSameInstanceAs comparator
            result.keys.toList() shouldBe listOf("6", "5", "4", "3")
            result["4"] shouldBe "explicit"
            result["5"] shouldBe "first"
            result["6"] shouldBe "second"
            Utils.getOverflowMaxIndex(result) shouldBe 6L
        }

        test("sorted append widens when its comparator rejects a generated key") {
            for (failure in
                listOf<() -> RuntimeException>(
                    { ClassCastException() },
                    { NullPointerException() },
                )) {
                val overflow =
                    TreeMap<Any?, Any?>(
                            Comparator { left, right ->
                                if (left == "3" || right == "3") throw failure()
                                (left as String).compareTo(right as String)
                            },
                        )
                        .apply { put("2", "original") }
                Utils.setOverflowMeta(overflow, 2)
                val decoded = decode(linkedMapOf("a" to overflow, "[a]" to "next", "b" to overflow))
                val result = decoded["a"].shouldBeInstanceOf<Utils.OverflowMap>()

                result shouldBe mapOf("2" to "original", "3" to "next")
                result.maxIndex shouldBe 3L
                decoded["b"] shouldBeSameInstanceAs result
                overflow.entries.map { it.key to it.value } shouldBe listOf("2" to "original")
            }
        }

        test("sorted conflict widening keeps the append cursor and enforces its strict limit") {
            val byNumber =
                Comparator<Any?> { left, right ->
                    left.toString().toLong().compareTo(right.toString().toLong())
                }
            val previous =
                TreeMap<Any?, Any?>(byNumber).apply {
                    put("0", mapOf("field" to "value"))
                    put("1", "prior")
                    put("02", "explicit")
                }
            Utils.setConflictMaxIndex(previous, 1L)
            val input = linkedMapOf("a" to previous, "[a]" to "next", "b" to previous)

            val decoded = decode(input)
            val result = decoded["a"].shouldBeInstanceOf<Utils.ConflictMap>()
            decoded["b"] shouldBeSameInstanceAs result
            result.entries.map { it.key to it.value } shouldBe
                listOf(
                    "0" to mapOf("field" to "value"),
                    "1" to "prior",
                    "02" to "explicit",
                    "2" to "next",
                )
            result.maxIndex shouldBe 2L
            Utils.merge(result, "last").shouldBeInstanceOf<Utils.ConflictMap>()["3"] shouldBe "last"
            shouldThrow<IndexOutOfBoundsException> {
                decode(input, DecodeOptions(listLimit = 2, throwOnLimitExceeded = true))
            }
            previous["02"] shouldBe "explicit"
            previous.size shouldBe 3
        }

        test(
            "identity conflict appends skip existing numeric keys by text and preserve references",
        ) {
            val explicit = String(charArrayOf('2'))
            val previous =
                IdentityHashMap<Any?, Any?>().apply {
                    put("0", "start")
                    put(explicit, "explicit")
                }
            Utils.setConflictMaxIndex(previous, 1)
            val decoded = decode(linkedMapOf("a" to previous, "[a]" to "next"))
            val result = decoded["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()

            result[explicit] shouldBe "explicit"
            result[String(charArrayOf('2'))] shouldBe null
            result.entries.single { it.key == "3" }.value shouldBe "next"
            Utils.getConflictMaxIndex(result) shouldBe 3L
            previous.size shouldBe 2
        }

        test("hybrid map views preserve identity policy during entry equality and removal") {
            val first = EqualLabel("same", 1)
            val second = EqualLabel("same", 2)
            val map =
                Utils.HybridIdentityMap().apply {
                    put(first, null)
                    put(second, "value")
                    put(null, "null key")
                }
            val it = map.entries.iterator()
            val entry = it.next()
            entry.equals(SimpleEntry(first, null)) shouldBe true
            entry.equals(SimpleEntry(first, "different")) shouldBe false
            entry.equals(SimpleEntry("different key", null)) shouldBe false
            entry.equals("not an entry") shouldBe false
            entry.hashCode() shouldBe first.hashCode()
            map.entries.contains(SimpleEntry(second, "value")) shouldBe true
            map.entries.contains(SimpleEntry(EqualLabel("same", 3), null)) shouldBe false
            map.entries.single { it.key == null }.hashCode() shouldBe "null key".hashCode()
            it.remove()
            map.containsKey(first) shouldBe false
            map.size shouldBe 2
            map[second] shouldBe "value"
            map.remove(second) shouldBe "value"
            shouldThrow<UnsupportedOperationException> { map.entries.add(SimpleEntry(first, null)) }
            map.clear()
            map.entries.size shouldBe 0
        }

        test("overflow views reject additions and direct removal clears generated provenance") {
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            val key = (base + 1).toString()
            val result =
                decode("a[0]=zero&a[$base]=old&a=next")["a"].shouldBeInstanceOf<Utils.OverflowMap>()
            shouldThrow<UnsupportedOperationException> {
                result.entries.add(SimpleEntry("name", "v"))
            }
            shouldThrow<UnsupportedOperationException> { result.keys.add("name") }
            shouldThrow<UnsupportedOperationException> { result.values.add("v") }
            result.keys.remove("absent") shouldBe false
            result.remove(key, "different") shouldBe false
            Utils.getOverflowGeneratedIndices(result) shouldBe setOf(base + 1)
            result.remove(key, "next") shouldBe true
            Utils.getOverflowGeneratedIndices(result) shouldBe emptySet<Long>()
            result[key] = "next"
            result.remove(key) shouldBe "next"
            Utils.getOverflowGeneratedIndices(result) shouldBe emptySet<Long>()
            result[key] = "explicit"
            Utils.merge("prefix", result) shouldBe
                mapOf(
                    "0" to "prefix",
                    "1" to "zero",
                    key to "explicit",
                    (base + 2).toString() to "old",
                )
        }

        test("compacting an undefined overflow slot retires its generated provenance") {
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            val key = (base + 1).toString()
            val result =
                decode("a[0]=zero&a[$base]=old&a=next")["a"].shouldBeInstanceOf<Utils.OverflowMap>()
            result[key] = Undefined()

            Utils.compact(linkedMapOf("a" to result))
            result.containsKey(key) shouldBe false
            result.maxIndex shouldBe base + 1
            result[key] = "explicit"
            Utils.merge("prefix", result) shouldBe
                mapOf(
                    "0" to "prefix",
                    "1" to "zero",
                    key to "explicit",
                    (base + 2).toString() to "old",
                )
        }

        test("compacting sorted overflow slots preserves the comparator and remaining provenance") {
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            val removed = (base + 1).toString()
            val retained = (base + 2).toString()
            val sorted =
                TreeMap<Any?, Any?>(compareBy { it.toString() }).apply {
                    put("named", Undefined())
                    put("0", "zero")
                    put(removed, Undefined())
                    put(retained, "generated")
                    put(1, Undefined())
                }
            Utils.setOverflowMeta(sorted, base + 2, mutableSetOf(base + 1, base + 2))

            Utils.compact(linkedMapOf("a" to sorted))
            sorted.keys.toList() shouldBe listOf("0", retained)
            Utils.getOverflowGeneratedIndices(sorted) shouldBe setOf(base + 2)
            sorted[removed] = "explicit"

            val shifted = Utils.merge("prefix", sorted).shouldBeInstanceOf<SortedMap<*, *>>()
            shifted.comparator() shouldBeSameInstanceAs sorted.comparator()
            shifted shouldBe
                mapOf(
                    "0" to "prefix",
                    "1" to "zero",
                    removed to "explicit",
                    (base + 3).toString() to "generated",
                )
        }

        test("metadata for generated keys survives copying an identity-backed overflow map") {
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            val generated = (base + 1).toString()
            val original =
                decode("a[0]=zero&a[$base]=base&a=generated")["a"].shouldBeInstanceOf<
                    Utils.OverflowMap,
                >()
            val explicit = String(generated.toCharArray())
            val extras = IdentityHashMap<Any?, Any?>().apply { put(explicit, "explicit") }
            val identity = Utils.merge(original, extras).shouldBeInstanceOf<IdentityHashMap<*, *>>()

            val copied =
                Utils.merge(identity, mapOf("extra" to "right"))
                    .shouldBeInstanceOf<IdentityHashMap<*, *>>()
            val generatedRef = identity.entries.single { it.value == "generated" }.key
            copied[generatedRef] shouldBe "generated"
            copied[explicit] shouldBe "explicit"
            Utils.getOverflowGeneratedKeyRefs(copied)?.contains(generatedRef) shouldBe true
            Utils.getOverflowGeneratedKeyRefs(copied)?.contains(explicit) shouldBe false
            val shifted = Utils.merge("prefix", copied).shouldBeInstanceOf<IdentityHashMap<*, *>>()
            shifted[explicit] shouldBe "explicit"
            shifted.entries.single { it.key == (base + 2).toString() }.value shouldBe "base"
            shifted.entries.single { it.key == (base + 3).toString() }.value shouldBe "generated"
            identity.entries.none { it.key == "extra" } shouldBe true
        }

        test("compatible sorted overflow merging accepts existing and new generated keys") {
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            val source =
                decode("a[$base]=base&a=generated")["a"].shouldBeInstanceOf<Utils.OverflowMap>()
            for (preexisting in listOf(false, true)) {
                val generated = (base + 1).toString()
                val sorted =
                    TreeMap<Any?, Any?>(compareBy { it.toString() }).apply {
                        put("alias", "kept")
                        if (preexisting) put(generated, "left")
                    }
                Utils.setOverflowMeta(sorted, base)
                val merged = Utils.merge(sorted, source).shouldBeInstanceOf<SortedMap<*, *>>()

                merged[generated] shouldBe
                    if (preexisting) listOf("left", "generated") else "generated"
                merged["alias"] shouldBe "kept"
                merged[base.toString()] shouldBe "base"
                Utils.getOverflowMaxIndex(merged) shouldBe base + 1
                Utils.getOverflowGeneratedIndices(merged) shouldBe setOf(base + 1)
                val appended = Utils.merge(merged, "after").shouldBeInstanceOf<SortedMap<*, *>>()
                appended[(base + 2).toString()] shouldBe "after"
                Utils.getOverflowGeneratedIndices(appended) shouldBe setOf(base + 1, base + 2)
                sorted.size shouldBe if (preexisting) 2 else 1
            }
        }

        test("exact occupied keys are skipped when appending a sorted conflict") {
            val original =
                TreeMap<Any?, Any?>(compareBy { it.toString() }).apply {
                    put("0", mapOf("name" to "value"))
                    put("1", "previous")
                    put("2", "explicit")
                }
            Utils.setConflictMaxIndex(original, 1)
            val decoded = decode(linkedMapOf("a" to original, "[a]" to "next"))
            val result = decoded["a"].shouldBeInstanceOf<SortedMap<*, *>>()

            result["2"] shouldBe "explicit"
            result["3"] shouldBe "next"
            Utils.getConflictMaxIndex(result) shouldBe 3L
            original.containsKey("3") shouldBe false
        }

        test("compatible conflicts promote a previous result without changing its recorded kind") {
            val originalMap = mapOf("field" to "value")
            val original =
                Utils.merge(originalMap, "first").shouldBeInstanceOf<Utils.ConflictList>()
            val appended = Utils.merge(original, "second").shouldBeInstanceOf<Utils.ConflictList>()
            val positional =
                Utils.merge(original, listOf(Undefined(), "second"))
                    .shouldBeInstanceOf<Utils.ConflictList>()
            appended shouldBe listOf(originalMap, "first", "second")
            positional shouldBe appended
            original shouldBe listOf(originalMap, "first")

            val mapped =
                Utils.merge(original, sortedMapOf("extra" to "kept"))
                    .shouldBeInstanceOf<SortedMap<*, *>>()
            Utils.getConflictMaxIndex(mapped) shouldBe 1L
            val extended = Utils.merge(mapped, "then").shouldBeInstanceOf<SortedMap<*, *>>()
            extended["0"] shouldBe originalMap
            extended["1"] shouldBe "first"
            extended["2"] shouldBe "then"
            extended["extra"] shouldBe "kept"
        }

        test(
            "overflow append preserves duplicate-key identity when widening an existing sorted map",
        ) {
            val first = String(charArrayOf('k'))
            val second = String(charArrayOf('k'))
            val order =
                IdentityHashMap<Any?, Int>().apply {
                    put(first, 0)
                    put(second, 1)
                }
            // The comparator accepts the source key objects only.
            val bounded =
                TreeMap<Any?, Any?>(
                        Comparator { left, right ->
                            val a = order[left] ?: throw ClassCastException()
                            val b = order[right] ?: throw ClassCastException()
                            a.compareTo(b)
                        },
                    )
                    .apply {
                        put(first, "first")
                        put(second, "second")
                    }
            Utils.setOverflowMeta(bounded, 1)
            val merged =
                Utils.combine(bounded, "tail", limit = 1)
                    .shouldBeInstanceOf<IdentityHashMap<*, *>>()
            merged[first] shouldBe "first"
            merged[second] shouldBe "second"
            merged.entries.single { it.key == "2" }.value shouldBe "tail"
            Utils.getOverflowMaxIndex(merged) shouldBe 2L
            bounded.size shouldBe 2
        }

        test("late comparator equivalence preserves both overflow keys that denote numeric slots") {
            data class Keys(val stored: String, val incoming: String, val generated: String? = null)
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            val next = (base + 1).toString()
            val cases =
                listOf(
                    Keys("02", "2"),
                    Keys("2", "02"),
                    Keys("0$next", next, next),
                    Keys(next, "0$next", next),
                )

            for ((stored, incoming, generated) in cases) {
                var fold = false
                val comparator =
                    Comparator<Any?> { a, b ->
                        if (fold && setOf(a, b) == setOf(stored, incoming)) 0
                        else a.toString().compareTo(b.toString())
                    }
                val original =
                    TreeMap<Any?, Any?>(comparator).apply {
                        put("0", listOf("start"))
                        put(stored, "left")
                    }
                val streamed = Iterable {
                    fold = true
                    listOf("next").iterator()
                }
                val right =
                    Utils.OverflowMap().apply {
                        put("0", streamed)
                        put(incoming, "right")
                        maxIndex = if (generated == incoming) base + 1 else 2
                        if (generated == incoming) addGeneratedIndex(base + 1)
                    }
                if (generated == stored)
                    Utils.setOverflowMeta(original, base + 1, mutableSetOf(base + 1))

                val decoded =
                    decode(linkedMapOf("a" to original, "[a]" to right, "shared" to original))
                val result = decoded["a"].shouldBeInstanceOf<Utils.OverflowMap>()
                result shouldBe
                    mapOf("0" to listOf("start", "next"), stored to "left", incoming to "right")
                decoded["shared"] shouldBeSameInstanceAs result
                if (generated != null) {
                    Utils.getOverflowGeneratedIndices(result) shouldBe setOf(base + 1)
                    Utils.getOverflowMaxIndex(result) shouldBe base + 1
                }
            }
        }

        test("widening after a sorted range lookup or write rejects a key keeps the child update") {
            for (failure in
                listOf<() -> RuntimeException>(
                    { ClassCastException() },
                    { NullPointerException() },
                )) {
                for (failRangeLookup in listOf(false, true)) {
                    var changed = false
                    var remainingSearches = 1
                    val comparator =
                        Comparator<Any?> { left, right ->
                            if (changed && left == "later") {
                                if (failRangeLookup) {
                                    if (left === right) throw failure()
                                    if (right == "stored") 0
                                    else left.toString().compareTo(right.toString())
                                } else {
                                    if (remainingSearches-- <= 0) throw failure()
                                    left.toString().compareTo(right.toString())
                                }
                            } else {
                                left.toString().compareTo(right.toString())
                            }
                        }
                    val original =
                        TreeMap<Any?, Any?>(comparator).apply {
                            put("first", listOf("one"))
                            if (failRangeLookup) put("stored", "kept")
                        }
                    val source =
                        linkedMapOf(
                            "first" to
                                Iterable {
                                    changed = true
                                    listOf("two").iterator()
                                },
                            "later" to "three",
                        )

                    val decoded = decode(linkedMapOf("a" to original, "[a]" to source))
                    val actual = decoded["a"].shouldBeInstanceOf<Map<*, *>>()
                    val expected =
                        linkedMapOf<String, Any?>(
                            "first" to listOf("one", "two"),
                            "later" to "three",
                        )
                    if (failRangeLookup) expected["stored"] = "kept"
                    actual shouldBe expected
                    (actual is SortedMap<*, *>) shouldBe false
                    original["first"] shouldBe listOf("one")
                }
            }
        }

        test("combining with an emptied overflow map inherits its saved index") {
            val cleared =
                decode("a[8]=v", DecodeOptions(listLimit = 1))["a"].shouldBeInstanceOf<
                    Utils.OverflowMap,
                >()
            cleared.clear()

            val map =
                Utils.merge(mapOf("2" to "occupied"), cleared)
                    .shouldBeInstanceOf<Utils.OverflowMap>()
            map shouldBe mapOf("2" to "occupied")
            map.maxIndex shouldBe 8L
            Utils.merge(map, "next").shouldBeInstanceOf<Utils.OverflowMap>()["9"] shouldBe "next"

            val reused =
                decode("a[4]=left", DecodeOptions(listLimit = 1))["a"].shouldBeInstanceOf<
                    Utils.OverflowMap,
                >()
            val decoded = decode(linkedMapOf("a" to reused, "[a]" to cleared, "alias" to reused))
            val actual = decoded["a"].shouldBeInstanceOf<Utils.OverflowMap>()
            actual shouldBe mapOf("4" to "left")
            // an overflow target merging an empty overflow keeps its own index (qs 6.17.2)
            actual.maxIndex shouldBe 4L
            decoded["alias"] shouldBeSameInstanceAs actual
            reused.maxIndex shouldBe 4L
        }

        test("appending to a copied list preserves aliases and writes back a widened item") {
            val child = sortedMapOf(1 to "one")
            val original = mutableListOf<Any?>(child)
            val input =
                linkedMapOf(
                    "a" to original,
                    "[a]" to "tail",
                    "alias" to original,
                    "child" to child,
                    "child[new]" to "two",
                )
            val decoded = decode(input)
            val a = decoded["a"].shouldBeInstanceOf<List<*>>()
            a shouldBe listOf(mapOf(1 to "one", "new" to "two"), "tail")
            a[0] shouldBeSameInstanceAs decoded["child"]
            a shouldBeSameInstanceAs decoded["alias"]
            original shouldBe listOf(sortedMapOf(1 to "one"))
        }

        test("cyclic lists and acyclic values keep distinct membership semantics in the same set") {
            val result =
                decode(linkedMapOf("a" to setOf("head"), "[a]" to "tail"))["a"].shouldBeInstanceOf<
                    MutableSet<Any?>,
                >()
            val cyclicList = mutableListOf<Any?>()
            cyclicList.add(cyclicList)

            result.contains(cyclicList) shouldBe false
            result.add(cyclicList) shouldBe true
            result.add(cyclicList) shouldBe false
            result.contains(cyclicList) shouldBe true
            result.remove(cyclicList) shouldBe true
            result.contains(cyclicList) shouldBe false
            result.add(listOf(3, 4)) shouldBe true
            result.contains(listOf(3, 4)) shouldBe true
            result.add(null) shouldBe true
            result.hashCode() shouldBe setOf("head", "tail", listOf(3, 4), null).hashCode()
        }

        test("active merge pairs distinguish equal targets and sources by their references") {
            val left = mutableListOf("value")
            val right = mutableListOf("value")
            val equalLeft = mutableListOf("value")
            val equalRight = mutableListOf("value")
            val pair = Utils.MergePairKey(left, right)

            pair shouldBe Utils.MergePairKey(left, right)
            pair.equals(Utils.MergePairKey(equalLeft, right)) shouldBe false
            pair.equals(Utils.MergePairKey(left, equalRight)) shouldBe false
            pair.equals(left) shouldBe false
        }

        test("custom map wrappers preserve equal-text string references on either side") {
            val first = String(charArrayOf('k'))
            val second = String(charArrayOf('k'))
            val entries =
                IdentityHashMap<Any?, Any?>().apply {
                    put(first, "first")
                    put(second, "second")
                }
            val wrapper = object : Map<Any?, Any?> by entries {}
            val extra = mapOf("extra" to "ordinary")

            for ((left, right) in listOf(wrapper to extra, extra to wrapper)) {
                val merged = Utils.merge(left, right).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                merged[first] shouldBe "first"
                merged[second] shouldBe "second"
                merged[String(charArrayOf('k'))] shouldBe null
                merged.entries.single { it.key == "extra" }.value shouldBe "ordinary"
            }
            val copied =
                decode(mapOf("a" to wrapper))["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
            copied[first] shouldBe "first"
            copied[second] shouldBe "second"
        }

        test(
            "custom maps with equal object keys retain their references when merged with sorted maps",
        ) {
            val first = EqualLabel("same", 1)
            val second = EqualLabel("same", 2)
            val entries =
                IdentityHashMap<Any?, Any?>().apply {
                    put(first, "first")
                    put(second, "second")
                }
            val wrapper = object : Map<Any?, Any?> by entries {}
            val hybrid = Utils.HybridIdentityMap().apply { putAll(entries) }
            val sorted = sortedMapOf("extra" to "sorted")

            for (map in listOf(entries, wrapper, hybrid)) {
                for ((left, right) in listOf(map to sorted, sorted to map)) {
                    val merged =
                        Utils.merge(left, right).shouldBeInstanceOf<Utils.HybridIdentityMap>()
                    merged[first] shouldBe "first"
                    merged[second] shouldBe "second"
                    merged[EqualLabel("same", 3)] shouldBe null
                    merged["extra"] shouldBe "sorted"
                }
            }
        }

        test("widening rejected comparator domains preserves equal keys from both operands") {
            val first = EqualLabel("same", 1)
            val second = EqualLabel("same", 2)
            val comparator =
                Comparator<EqualLabel> { a, b ->
                    if (a.order != 1 || b.order != 1) throw ClassCastException()
                    a.order.compareTo(b.order)
                }
            val sorted = TreeMap<EqualLabel, Any?>(comparator).apply { put(first, "first") }
            val plain = mapOf(second to "second")

            for ((left, right) in listOf(sorted to plain, plain to sorted)) {
                val decoded = decode(linkedMapOf("a" to left, "[a]" to right, "b" to left))
                val result = decoded["a"].shouldBeInstanceOf<Utils.HybridIdentityMap>()
                result[first] shouldBe "first"
                result[second] shouldBe "second"
                result[EqualLabel("same", 3)] shouldBe null
                decoded["b"] shouldBeSameInstanceAs result
            }
            sorted[first] shouldBe "first"
            plain[second] shouldBe "second"
        }

        test(
            "scalar-first shifts retain overflow keys when a sorted comparator rejects the prefix slot",
        ) {
            val sorted =
                TreeMap<Any?, Any?>(
                        Comparator { a, b ->
                            if (a == "0" || b == "0") throw NullPointerException()
                            a.toString().compareTo(b.toString())
                        },
                    )
                    .apply { put("2", "original") }
            Utils.setOverflowMeta(sorted, 2)
            val result = Utils.merge("prefix", sorted).shouldBeInstanceOf<Utils.OverflowMap>()

            // a source without key 0 keeps its indices (qs 6.17.2)
            result shouldBe mapOf("0" to "prefix", "2" to "original")
            result.maxIndex shouldBe 2L
            sorted.entries.map { it.key to it.value } shouldBe listOf("2" to "original")
        }

        test("numeric index validation accepts ASCII digits at the safe and generated boundaries") {
            val base = Utils.MAX_SAFE_ARRAY_INDEX
            Utils.parseCanonicalIndex("0") shouldBe 0L
            Utils.parseCanonicalIndex(base.toString()) shouldBe base
            for (key in listOf<Any?>(null, 1, "", "01", "1/", "1e1", "1９", (base + 1).toString())) {
                Utils.parseCanonicalIndex(key) shouldBe null
            }
            Utils.parseGeneratedIndex((base + 1).toString(), 16) shouldBe base + 1
            Utils.parseGeneratedIndex(Long.MAX_VALUE.toString(), 19) shouldBe Long.MAX_VALUE
            for (key in
                listOf<Any?>(
                    null,
                    base,
                    "",
                    "01",
                    "+1",
                    "1/",
                    "1９",
                    "9223372036854775808",
                    "10000000000000000000",
                )) {
                Utils.parseGeneratedIndex(key, 19) shouldBe null
            }
        }

        test("discards repeated immutable Set members while keeping pending maps") {
            val state = Utils.CopyState()
            val first = linkedMapOf("item" to "old")
            val second = linkedMapOf("item" to "old")
            val immutableMembers =
                listOf(
                    null,
                    Undefined(),
                    "x",
                    true,
                    'x',
                    Duplicates.FIRST,
                    1.toByte(),
                    1.toShort(),
                    1,
                    1L,
                    1f,
                    1.0,
                )
            var merged: Set<*> =
                state.mergeSet(listOf(first, second) + immutableMembers + Undefined())
            Utils.setMergeCandidates(merged).size shouldBe immutableMembers.size + 2
            val definedMembers = immutableMembers.filterNot { it is Undefined }
            repeat(128) {
                merged =
                    Utils.merge(merged, immutableMembers, copyState = state)
                        .shouldBeInstanceOf<Set<*>>()
                Utils.setMergeCandidates(merged).size shouldBe definedMembers.size + 2
            }
            val output = Utils.compact(linkedMapOf("a" to merged), copyState = state)
            output["a"] shouldBe definedMembers.toSet() + first
        }

        test(
            "merged sets distinguish colliding collection shapes and accept equivalent JVM collections",
        ) {
            val first = mapOf("nested" to mapOf("a" to "a"))
            val second = mapOf("nested" to listOf(-31))
            val members =
                listOf(first, second, emptyMap<String, String>(), emptyList<Int>(), emptySet<Int>())
            first.hashCode() shouldBe second.hashCode()
            val input = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
            input.addAll(members)

            val result =
                decode(linkedMapOf("a" to input, "[a]" to "tail"))["a"].shouldBeInstanceOf<
                    Set<Any?>,
                >()
            result.size shouldBe members.size + 1
            result.contains(hashMapOf("nested" to mapOf("a" to "a"))) shouldBe true
            result.contains(listOf(-31)) shouldBe false
            for (member in members) result.contains(member) shouldBe true
            result.hashCode() shouldBe (members + "tail").toSet().hashCode()
        }

        test("a finalized singleton set promotes its index when a caller adds a distinct value") {
            val state = Utils.CopyState()
            val original = mapOf("item" to "old")
            val set = state.mergeSet(listOf(original)).shouldBeInstanceOf<MutableSet<Any?>>()
            set.contains(mapOf("item" to "old")) shouldBe true
            Utils.compact(linkedMapOf("a" to set), copyState = state)

            Utils.setMergeCandidates(set).toList() shouldBe listOf(original)
            set.hashCode() shouldBe setOf(original).hashCode()
            set.add(mapOf("item" to "old")) shouldBe false
            set.add(emptyList<String>()) shouldBe true
            set.hashCode() shouldBe setOf(original, emptyList<String>()).hashCode()
            set.remove(mapOf("item" to "old")) shouldBe true
            set.toList() shouldBe listOf(emptyList<String>())
        }

        test("merged set hashing terminates after a caller makes a member cyclic") {
            val list = mutableListOf<Any?>()
            val result =
                decode(linkedMapOf("a" to setOf(list), "[a]" to "tail"))["a"].shouldBeInstanceOf<
                    Set<*>,
                >()
            val member = result.filterIsInstance<MutableList<Any?>>().single()
            member.add(member)

            result.hashCode() shouldBe 31 + System.identityHashCode(member) + "tail".hashCode()
        }

        test("merged set hashing terminates when a member points to its enclosing set") {
            val result =
                decode(linkedMapOf("a" to setOf(mutableListOf<Any?>()), "[a]" to "tail"))["a"]
                    .shouldBeInstanceOf<Set<*>>()
            val member = result.filterIsInstance<MutableList<Any?>>().single()
            member.add(result)

            result.hashCode() shouldBe 31 + System.identityHashCode(result) + "tail".hashCode()
        }

        test("nested merged set hashing preserves identity and structural member hashes") {
            val state = Utils.CopyState()
            val cyclic = mutableListOf<Any?>()
            cyclic.add(cyclic)
            val inner = state.mergeSet(listOf(cyclic, listOf("acyclic"), "inner"))
            val container = mutableListOf<Any?>()
            val outer = state.mergeSet(listOf(container, "outer"))
            Utils.compact(linkedMapOf("inner" to inner, "outer" to outer), copyState = state)
            container.add(inner)

            val innerHash =
                System.identityHashCode(cyclic) + listOf("acyclic").hashCode() + "inner".hashCode()
            inner.hashCode() shouldBe innerHash
            outer.hashCode() shouldBe 31 + innerHash + "outer".hashCode()
        }

        test("nested scalar sets with colliding hashes deduplicate in either encounter order") {
            val size = 1_024
            val values = 0 until size
            for (rightOrder in listOf(values, values.reversed())) {
                var comparisons = 0
                fun nested(order: IntProgression): Map<String, Set<CollidingScalar>> =
                    mapOf(
                        "values" to
                            order.mapTo(LinkedHashSet()) { CollidingScalar(it) { comparisons++ } },
                    )
                val input = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                input.add(nested(values))
                input.add(nested(rightOrder))
                comparisons = 0

                val result =
                    decode(linkedMapOf("a" to input, "[a]" to "tail"))["a"].shouldBeInstanceOf<
                        Set<*>,
                    >()
                val decodeComparisons = comparisons
                result.size shouldBe 2
                result
                    .filterIsInstance<Map<*, *>>()
                    .single()["values"]
                    .shouldBeInstanceOf<Set<*>>()
                    .size shouldBe size
                (decodeComparisons < 32 * size) shouldBe true
            }
        }

        test("nested sets distinguish different members with the same total hash") {
            val nested = setOf(mapOf("a" to "a"), listOf(-31))
            val equal = setOf(listOf(-31), mapOf("a" to "a"))
            val differentMember = setOf(mapOf("b" to "b"), listOf(-31))
            val differentBuckets = setOf(listOf(-30), listOf(-32))
            val scalars = setOf(-1, 1)
            val differentScalars = setOf(-2, 2)
            val values =
                listOf(nested, equal, differentMember, differentBuckets, scalars, differentScalars)
            values.map { it.hashCode() }.distinct() shouldBe listOf(0)

            val state = Utils.CopyState()
            val merged = state.mergeSet(values.map { mapOf("values" to it) })
            Utils.compact(linkedMapOf("a" to merged), copyState = state)

            merged.size shouldBe 5
            for (value in values) merged.contains(mapOf("values" to value)) shouldBe true
        }

        test("keeps equal right-hand Set candidates until alias updates finish") {
            val state = Utils.CopyState()
            val first = linkedMapOf("item" to "old")
            val second = linkedMapOf("item" to "old")
            val input = java.util.Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
            input.add(first)
            input.add(second)
            val left = Utils.merge(setOf("left"), "initial", copyState = state)
            val right = Utils.merge(input, "right", copyState = state)
            val merged = Utils.merge(left, right, copyState = state)
            @Suppress("UNCHECKED_CAST")
            val detached = Utils.copyInputValue(second, state) as MutableMap<Any?, Any?>
            detached["item"] = "updated"
            val output = Utils.compact(linkedMapOf("a" to merged, "b" to right), copyState = state)

            val both = setOf(mapOf("item" to "old"), mapOf("item" to "updated"))
            output["a"] shouldBe both + setOf("left", "initial", "right")
            output["b"] shouldBe both + setOf("right")
            output["a"].shouldBeInstanceOf<Set<*>>().single {
                it == detached
            } shouldBeSameInstanceAs detached
            second shouldBe first
        }

        test("a comparator-compatible sorted merge probes its key policy only once") {
            val flat = (1..128).associate { "field$it" to "value$it" }
            val firstKey = flat.keys.first()
            var leftPrimings = 0
            val comparator =
                Comparator<Any?> { a, b ->
                    if (a == firstKey && b == firstKey) leftPrimings++
                    a.toString().compareTo(b.toString())
                }
            val sorted = TreeMap<Any?, Any?>(comparator).apply { put("tail", "last") }

            val result = decode(linkedMapOf("a" to flat, "[a]" to sorted, "alias" to flat))
            val map = result["a"].shouldBeInstanceOf<SortedMap<*, *>>()
            // TreeMap compares the first left key with itself when priming the probe and result.
            leftPrimings shouldBe 2
            map shouldBe flat + sorted
            map.comparator() shouldBeSameInstanceAs comparator
            result["alias"] shouldBeSameInstanceAs map
        }

        test("auxiliary map metadata associates and removes equal containers by reference") {
            val table = Utils.WeakIdentityTable<String>()
            val left = linkedMapOf("a" to "v")
            val right = linkedMapOf("a" to "v")

            table[left] = "left"
            table[right] = "right"
            table[left] = "updated"
            table.remove(left) shouldBe "updated"
            table[left] shouldBe null
            table.remove(left) shouldBe null
            table[right] shouldBe "right"
            table.remove(right) shouldBe "right"
        }
    })

private class EqualLabel(val label: String, val order: Int) {
    override fun equals(other: Any?): Boolean = other is EqualLabel && label == other.label

    override fun hashCode(): Int = label.hashCode()
}

private class CollidingScalar(private val value: Int, private val onCompare: () -> Unit) :
    Comparable<CollidingScalar> {
    override fun compareTo(other: CollidingScalar): Int {
        onCompare()
        return value.compareTo(other.value)
    }

    override fun equals(other: Any?): Boolean {
        onCompare()
        return other is CollidingScalar && value == other.value
    }

    override fun hashCode(): Int = 0
}
