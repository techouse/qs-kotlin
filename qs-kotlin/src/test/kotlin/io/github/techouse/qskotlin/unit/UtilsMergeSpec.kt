package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.IterableValuesMap
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.util.AbstractMap.SimpleEntry
import java.util.IdentityHashMap

class UtilsMergeSpec :
    FunSpec({
        context("Utils.merge") {
            context("with list limit enforcement") {
                val strictOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val softOne = DecodeOptions(listLimit = 1)

                test("converts every list growth path to an overflow map") {
                    val listScalar =
                        Utils.merge(listOf("a"), "b", softOne)
                            .shouldBeInstanceOf<Utils.OverflowMap>()
                    listScalar shouldBe mapOf("0" to "a", "1" to "b")
                    listScalar.maxIndex shouldBe 1L

                    val scalarList =
                        Utils.merge("a", listOf("b", "c"), softOne)
                            .shouldBeInstanceOf<Utils.OverflowMap>()
                    scalarList shouldBe mapOf("0" to "a", "1" to "b", "2" to "c")
                    scalarList.maxIndex shouldBe 2L

                    val listList =
                        Utils.merge(listOf("a"), listOf("b"), softOne)
                            .shouldBeInstanceOf<Utils.OverflowMap>()
                    listList shouldBe mapOf("0" to "a", "1" to "b")
                    listList.maxIndex shouldBe 1L
                }

                test("throws for every list growth path") {
                    shouldThrow<IndexOutOfBoundsException> {
                        Utils.merge(listOf("a"), "b", strictOne)
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        Utils.merge("a", listOf("b", "c"), strictOne)
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        Utils.merge(listOf("a"), listOf("b"), strictOne)
                    }
                }

                test("keeps results at the limit and preserves sets") {
                    Utils.merge(emptyList<String>(), "a", strictOne) shouldBe listOf("a")
                    Utils.merge(setOf("a"), "b", softOne) shouldBe setOf("a", "b")
                }

                test("merges mixed list elements by index before enforcing the limit") {
                    val target = listOf(mapOf("x" to "1"), "q")
                    val source = listOf(mapOf("y" to "2"))
                    val expected = listOf(mapOf("x" to "1", "y" to "2"), "q")

                    Utils.merge(target, source, DecodeOptions(listLimit = 2)) shouldBe expected
                    Utils.merge(
                        target,
                        source,
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    ) shouldBe expected
                }
            }

            test("merges custom iterable target with iterable source producing list with wrapper") {
                val target = BoxIterable(listOf("foo"))
                val result = Utils.merge(target, listOf("bar"))

                result.shouldBeInstanceOf<List<*>>()
                result.size shouldBe 2
                result[0] shouldBe target
                result[1] shouldBe "bar"
            }

            test("merges custom iterable target with scalar source into list") {
                val target = BoxIterable(listOf("foo"))
                val result = Utils.merge(target, "bar")

                result.shouldBeInstanceOf<List<*>>()
                result.size shouldBe 2
                result[0] shouldBe target
                result[1] shouldBe "bar"
            }

            test("merges iterables of maps by index and merges entries") {
                val target = listOf(mapOf("a" to 1))
                val source = listOf(mapOf("b" to 2))

                val result = Utils.merge(target, source)
                result shouldBe listOf(mapOf("a" to 1, "b" to 2))
            }

            test("merges custom iterable of maps preserving merge semantics") {
                val target = BoxIterable(listOf(mapOf("a" to 1)))
                val source = listOf(mapOf("b" to 2))

                val result = Utils.merge(target, source)
                result shouldBe listOf(mapOf("a" to 1, "b" to 2))
            }

            test("merges Map with List") {
                Utils.merge(mapOf(0 to "a"), listOf(Undefined(), "b")) shouldBe
                    mapOf(0 to "a", "1" to "b")
            }

            test("merges two objects with the same key and different values") {
                Utils.merge(
                    mapOf("foo" to listOf(mapOf("a" to "a", "b" to "b"), mapOf("a" to "aa"))),
                    mapOf("foo" to listOf(Undefined(), mapOf("b" to "bb"))),
                ) shouldBe
                    mapOf(
                        "foo" to
                            listOf(mapOf("a" to "a", "b" to "b"), mapOf("a" to "aa", "b" to "bb")),
                    )
            }

            test("merges two objects with the same key and different list values") {
                Utils.merge(
                    mapOf("foo" to listOf(mapOf("baz" to listOf("15")))),
                    mapOf("foo" to listOf(mapOf("baz" to listOf(Undefined(), "16")))),
                ) shouldBe mapOf("foo" to listOf(mapOf("baz" to listOf("15", "16"))))
            }

            test("replaces undefined holes when merging list-of-maps") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), mapOf("a" to "b")),
                        listOf(mapOf("x" to "y"), Undefined()),
                    )
                result shouldBe listOf(mapOf("x" to "y"), mapOf("a" to "b"))
            }

            test("merges occupied entries when sparse lists contain holes") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), mapOf("x" to "1")),
                        listOf(Undefined(), mapOf("z" to "3")),
                        DecodeOptions(listLimit = 2),
                    )

                result shouldBe listOf(Undefined(), mapOf("x" to "1", "z" to "3"))
            }

            test("replaces undefined list entry when source provides concrete value") {
                val result = Utils.merge(listOf(Undefined()), listOf("x"))
                result shouldBe listOf("x")
            }

            test("normalizes list merge with undefined holes when parseLists disabled") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), mapOf("a" to "b")),
                        listOf(Undefined(), Undefined()),
                        DecodeOptions(parseLists = false),
                    )
                result shouldBe mapOf("1" to mapOf("a" to "b"))
            }

            test("merge appends scalar to overflow map") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, "d")
                result.shouldBeInstanceOf<Utils.OverflowMap>()
                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any?>
                map["3"] shouldBe "d"
            }

            test("merge iterable into overflow map by index") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, listOf("d", Undefined(), "e"))
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                // occupied slots hold scalars, so qs 6.17.2 appends at the next free indices
                map shouldBe mapOf("0" to "a", "1" to "b", "2" to "c", "3" to "d", "4" to "e")
                map.maxIndex shouldBe 4L
            }

            test("merge preserves overflow metadata across iterable and map targets") {
                val overflow =
                    Utils.OverflowMap().apply {
                        this["1"] = "y"
                        maxIndex = 1L
                    }

                val merged =
                    Utils.merge(listOf("x"), overflow).shouldBeInstanceOf<Utils.OverflowMap>()
                merged shouldBe mapOf("0" to "x", "1" to "y")
                merged.maxIndex shouldBe 1L

                val next = Utils.merge(merged, listOf("z")).shouldBeInstanceOf<Utils.OverflowMap>()
                next shouldBe mapOf("0" to "x", "1" to "y", "2" to "z")
                next.maxIndex shouldBe 2L
            }

            test("merge appending only Undefined iterable to overflow map keeps maxIndex") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, listOf(Undefined(), Undefined()))
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "a"
                map["1"] shouldBe "b"
                map["2"] shouldBe "c"
                map.maxIndex shouldBe 2L
            }

            test("merge scalar with overflow map shifts indices") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge("root", overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "root"
                map["1"] shouldBe "a"
                map["2"] shouldBe "b"
                map["3"] shouldBe "c"
                map.maxIndex shouldBe 3L
            }

            test("merge null with overflow map shifts indices and preserves null at 0") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(null, overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map.containsKey("0") shouldBe true
                map["0"] shouldBe null
                map["1"] shouldBe "a"
                map["2"] shouldBe "b"
                map["3"] shouldBe "c"
                map.maxIndex shouldBe 3L
            }

            test(
                "merge null with mixed-key overflow map shifts numeric keys and preserves null at 0",
            ) {
                val overflow =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["meta"] = "m"
                        maxIndex = 0L
                    }

                val result = Utils.merge(null, overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map.containsKey("0") shouldBe true
                map["0"] shouldBe null
                map["1"] shouldBe "a"
                map["meta"] shouldBe "m"
                map.maxIndex shouldBe 1L
            }

            test("merge Undefined target with overflow map preserves indices without shifting") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(Undefined(), overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "a"
                map["1"] shouldBe "b"
                map["2"] shouldBe "c"
                map.maxIndex shouldBe 2L

                val mixedOverflow =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["meta"] = "m"
                        maxIndex = 0L
                    }
                val mixedResult = Utils.merge(Undefined(), mixedOverflow)
                val mixedMap = mixedResult.shouldBeInstanceOf<Utils.OverflowMap>()
                mixedMap["0"] shouldBe "a"
                mixedMap["meta"] shouldBe "m"
                mixedMap.maxIndex shouldBe 0L
            }

            test("merge Undefined target does not charge sentinel prefix against listLimit") {
                val strictLimitOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val softLimitZero = DecodeOptions(listLimit = 0, throwOnLimitExceeded = false)

                Utils.merge(Undefined(), mapOf("b" to "x"), strictLimitOne) shouldBe
                    listOf(mapOf("b" to "x"))
                Utils.merge(Undefined(), listOf("a"), strictLimitOne) shouldBe listOf("a")
                Utils.merge(Undefined(), setOf("a"), strictLimitOne) shouldBe listOf("a")
                Utils.merge(Undefined(), "x", strictLimitOne) shouldBe listOf("x")

                val softScalar =
                    Utils.merge(Undefined(), "x", softLimitZero)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                softScalar shouldBe mapOf("0" to "x")
                softScalar.maxIndex shouldBe 0L
            }

            test("merge null target with plain map enforces listLimit and retains null") {
                val strictLimitOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val softLimitOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = false)
                val limitTwo = DecodeOptions(listLimit = 2, throwOnLimitExceeded = true)

                shouldThrow<IndexOutOfBoundsException> {
                    Utils.merge(null, mapOf("b" to "x"), strictLimitOne)
                }

                val soft =
                    Utils.merge(null, mapOf("b" to "x"), softLimitOne)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                soft.containsKey("0") shouldBe true
                soft["0"] shouldBe null
                soft["1"] shouldBe mapOf("b" to "x")
                soft.maxIndex shouldBe 1L

                Utils.merge(null, mapOf("b" to "x"), limitTwo) shouldBe
                    listOf(null, mapOf("b" to "x"))

                // null as merge source is a value: no-op without strictMerge, a pair with it
                val target = mapOf("k" to "v")
                Utils.merge(target, null, DecodeOptions(strictMerge = false)) shouldBe target
                Utils.merge(target, null) shouldBe listOf(target, null)
                // null as occupied list element vs absent map key insertion
                Utils.merge(listOf(null), "y", limitTwo) shouldBe listOf(null, "y")
                Utils.merge(mapOf("a" to "1"), mapOf("b" to null)) shouldBe
                    mapOf("a" to "1", "b" to null)
            }

            test("merge map into overflow map preserves maxIndex") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, mapOf("extra" to "x"))
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["extra"] shouldBe "x"
                map.maxIndex shouldBe 2L
            }

            test("merge scalar with mixed-key overflow map shifts numeric keys only") {
                val overflow =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["meta"] = "m"
                        maxIndex = 0L
                    }

                val result = Utils.merge("root", overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "root"
                map["1"] shouldBe "a"
                map["meta"] shouldBe "m"
                map.maxIndex shouldBe 1L
            }

            test("merge overflow map updates maxIndex for canonical String numeric keys only") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()
                val marker = Any()

                val merged =
                    Utils.merge(
                        overflow,
                        linkedMapOf<Any?, Any?>(
                            -1 to "neg",
                            5 to "int",
                            7L to "long",
                            100 to "non-string-int",
                            "050" to "leading-zero",
                            "9007199254740992" to "above-safe",
                            Long.MAX_VALUE to "too-big",
                            "9" to "string-int",
                            "meta" to "meta",
                            marker to "marker",
                        ),
                    )

                val map = merged.shouldBeInstanceOf<Utils.OverflowMap>()
                map["9"] shouldBe "string-int"
                map["meta"] shouldBe "meta"
                map.maxIndex shouldBe 9L
            }

            test("merge list-of-maps normalizes undefined tail when parseLists is false") {
                val result =
                    Utils.merge(
                        listOf(mapOf("a" to "1")),
                        listOf(mapOf("b" to "2"), Undefined()),
                        DecodeOptions(parseLists = false),
                    )

                result shouldBe mapOf("0" to mapOf("a" to "1", "b" to "2"))
            }

            test("merges two objects with the same key and different values into a list") {
                Utils.merge(
                    mapOf("foo" to listOf(mapOf("a" to "b"))),
                    mapOf("foo" to listOf(mapOf("c" to "d"))),
                ) shouldBe mapOf("foo" to listOf(mapOf("a" to "b", "c" to "d")))
            }

            test("merges true into null") { Utils.merge(null, true) shouldBe listOf(null, true) }

            test("returns target unchanged when source is null and strictMerge is off") {
                val target = mapOf("a" to 1)
                Utils.merge(target, null, DecodeOptions(strictMerge = false)) shouldBe target
            }

            test("pairs a null source with a map target under strictMerge") {
                Utils.merge(mapOf("a" to 1), null) shouldBe listOf(mapOf("a" to 1), null)
            }

            test("merges null into a list") {
                val result = Utils.merge(null, listOf(42))
                result shouldBe listOf(null, 42)
                result.shouldBeInstanceOf<List<Int?>>()
            }

            test("merges null into a set") {
                val result = Utils.merge(null, setOf("foo"))
                result shouldBe listOf(null, "foo")
                result.shouldBeInstanceOf<List<String?>>()
            }

            test("merges String into set") {
                val result = Utils.merge(setOf("foo"), "bar")
                result shouldBe setOf("foo", "bar")
                result.shouldBeInstanceOf<Set<String>>()
            }

            test("ignores Undefined source when target is map") {
                Utils.merge(mapOf("a" to "b"), Undefined()) shouldBe mapOf("a" to "b")
            }

            test("does not add empty-string key when merging scalar into map") {
                Utils.merge(mapOf("a" to "b"), "", DecodeOptions(strictMerge = false)) shouldBe
                    mapOf("a" to "b")
            }

            test("keeps an empty-string source as a pair with a map target under strictMerge") {
                Utils.merge(mapOf("a" to "b"), "") shouldBe listOf(mapOf("a" to "b"), "")
            }

            test("strictMerge wraps map and scalar in a list by default") {
                Utils.merge(mapOf("foo" to "bar"), "baz") shouldBe
                    listOf(mapOf("foo" to "bar"), "baz")
            }

            test("strictMerge=false adds a scalar string as a map key") {
                Utils.merge(
                    mapOf("foo" to "bar"),
                    "baz",
                    DecodeOptions(strictMerge = false),
                ) shouldBe mapOf("foo" to "bar", "baz" to true)
            }

            test("merges two objects with the same key") {
                val result = Utils.merge(mapOf("a" to "b"), mapOf("a" to "c"))
                result shouldBe mapOf("a" to listOf("b", "c"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("a")
                map["a"].shouldBeInstanceOf<List<String>>()
            }

            test("merges a standalone and an object into a list") {
                Utils.merge(mapOf("foo" to "bar"), mapOf("foo" to mapOf("first" to "123"))) shouldBe
                    mapOf("foo" to listOf("bar", mapOf("first" to "123")))
            }

            test("merges a standalone and two objects into a list") {
                Utils.merge(
                    mapOf("foo" to listOf("bar", mapOf("first" to "123"))),
                    mapOf("foo" to mapOf("second" to "456")),
                ) shouldBe
                    mapOf(
                        "foo" to
                            mapOf("0" to "bar", "1" to mapOf("first" to "123"), "second" to "456"),
                    )
            }

            test("merges an object sandwiched by two standalones into a list") {
                Utils.merge(
                    mapOf("foo" to listOf("bar", mapOf("first" to "123", "second" to "456"))),
                    mapOf("foo" to "baz"),
                ) shouldBe
                    mapOf("foo" to listOf("bar", mapOf("first" to "123", "second" to "456"), "baz"))
            }

            test("merges two lists into a list") {
                val result1 = Utils.merge(listOf("foo"), listOf("bar", "xyzzy"))
                result1 shouldBe listOf("foo", "bar", "xyzzy")
                result1.shouldBeInstanceOf<List<String>>()

                val result2 =
                    Utils.merge(
                        mapOf("foo" to listOf("baz")),
                        mapOf("foo" to listOf("bar", "xyzzy")),
                    )
                result2 shouldBe mapOf("foo" to listOf("baz", "bar", "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result2 as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<List<String>>()
            }

            test("merges two sets into a list") {
                val result1 = Utils.merge(setOf("foo"), setOf("bar", "xyzzy"))
                result1 shouldBe setOf("foo", "bar", "xyzzy")
                result1.shouldBeInstanceOf<Set<String>>()

                val result2 =
                    Utils.merge(mapOf("foo" to setOf("baz")), mapOf("foo" to setOf("bar", "xyzzy")))
                result2 shouldBe mapOf("foo" to setOf("baz", "bar", "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result2 as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Set<String>>()
            }

            test("merges a set into a list") {
                val result =
                    Utils.merge(mapOf("foo" to listOf("baz")), mapOf("foo" to setOf("bar")))
                result shouldBe mapOf("foo" to listOf("baz", "bar"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<List<String>>()
            }

            test("merges a list into a set") {
                val result =
                    Utils.merge(mapOf("foo" to setOf("baz")), mapOf("foo" to listOf("bar")))
                result shouldBe mapOf("foo" to setOf("baz", "bar"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Set<String>>()
            }

            test("merges a set into a list with multiple elements") {
                val result =
                    Utils.merge(
                        mapOf("foo" to listOf("baz")),
                        mapOf("foo" to setOf("bar", "xyzzy")),
                    )
                result shouldBe mapOf("foo" to listOf("baz", "bar", "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<List<String>>()
            }

            test("merges an object into a list") {
                val result =
                    Utils.merge(
                        mapOf("foo" to listOf("bar")),
                        mapOf("foo" to mapOf("baz" to "xyzzy")),
                    )
                result shouldBe mapOf("foo" to mapOf("0" to "bar", "baz" to "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Map<String, String>>()
            }

            test("merges a list into an object") {
                val result =
                    Utils.merge(
                        mapOf("foo" to mapOf("bar" to "baz")),
                        mapOf("foo" to listOf("xyzzy")),
                    )
                result shouldBe mapOf("foo" to mapOf("bar" to "baz", "0" to "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Map<String, String>>()
            }

            test("merge set with undefined with another set") {
                val undefined = Undefined()

                val result1 =
                    Utils.merge(
                        mapOf("foo" to setOf("bar")),
                        mapOf("foo" to setOf(undefined, "baz")),
                    )
                result1 shouldBe mapOf("foo" to setOf("bar", "baz"))

                @Suppress("UNCHECKED_CAST") val map1 = result1 as Map<String, Any>
                map1.shouldContainKey("foo")
                map1["foo"].shouldBeInstanceOf<Set<String>>()

                val result2 =
                    Utils.merge(
                        mapOf("foo" to setOf(undefined, "bar")),
                        mapOf("foo" to setOf("baz")),
                    )
                result2 shouldBe mapOf("foo" to setOf("bar", "baz"))

                @Suppress("UNCHECKED_CAST") val map2 = result2 as Map<String, Any>
                map2.shouldContainKey("foo")
                map2["foo"].shouldBeInstanceOf<Set<String>>()
            }

            test("merge set of Maps with another set of Maps") {
                val result1 =
                    Utils.merge(setOf(mapOf("bar" to "baz")), setOf(mapOf("baz" to "xyzzy")))
                result1 shouldBe setOf(mapOf("bar" to "baz", "baz" to "xyzzy"))
                result1.shouldBeInstanceOf<Set<Map<String, String>>>()

                val result2 =
                    Utils.merge(
                        mapOf("foo" to setOf(mapOf("bar" to "baz"))),
                        mapOf("foo" to setOf(mapOf("baz" to "xyzzy"))),
                    )
                result2 shouldBe mapOf("foo" to setOf(mapOf("bar" to "baz", "baz" to "xyzzy")))

                @Suppress("UNCHECKED_CAST") val map = result2 as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Set<Map<String, String>>>()
            }

            test("merge trims undefined placeholders when parseLists disabled") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), "keep"),
                        emptyList<String>(),
                        DecodeOptions(parseLists = false),
                    )
                result shouldBe mapOf<String, Any?>("1" to "keep")
            }

            test(
                "merge scalar with list preserves sparse Undefined holes and strips them for non-list iterables",
            ) {
                val listResult = Utils.merge("left", listOf("right", Undefined()))
                listResult shouldBe listOf("left", "right", Undefined())

                val setResult = Utils.merge("left", linkedSetOf("right", Undefined()))
                setResult shouldBe listOf("left", "right")
            }

            test("merge iterable target with map source indexes existing elements") {
                val result = Utils.merge(listOf("a", Undefined()), mapOf("b" to "c"))
                result shouldBe mapOf<String, Any?>("0" to "a", "b" to "c")
            }

            test("merge handles map sources that are also iterable") {
                val hybrid = IterableMap(mutableMapOf("x" to "1", "y" to Undefined()))

                val folded = Utils.merge("anchor", hybrid)

                folded.shouldBeInstanceOf<MutableList<*>>()
                folded shouldBe mutableListOf("anchor", "1")

                decode(linkedMapOf("a" to "anchor", "[a]" to hybrid))["a"] shouldBe folded
                decode(mapOf("a[]" to hybrid))["a"] shouldBe listOf("1")
                hybrid["y"].shouldBeInstanceOf<Undefined>()
            }

            test("folds the current copied values of an iterable map after an alias merge") {
                val backing = linkedMapOf<String, Any?>("old" to "v")
                val wrapper = IterableMap(backing)
                val added = IterableMap(linkedMapOf("new" to "w"))
                val result = decode(linkedMapOf("a" to wrapper, "[a]" to added, "b[]" to wrapper))

                result shouldBe
                    mapOf("a" to mapOf("old" to "v", "new" to "w"), "b" to listOf("v", "w"))
                backing shouldBe mapOf("old" to "v")
            }

            test("an iterable-to-map conversion leaves other aliases on the detached original") {
                val source = linkedMapOf<String, Any?>("old" to "v")
                val iterable = IterableMap(source)
                val decoded =
                    decode(
                        linkedMapOf(
                            "a" to iterable,
                            "[a]" to mapOf("extra" to "w"),
                            "b[]" to iterable,
                        ),
                    )

                decoded shouldBe mapOf("a" to mapOf("0" to "v", "extra" to "w"), "b" to listOf("v"))
                source shouldBe mapOf("old" to "v")
            }

            test("retains an explicit values projection when an alias widens to an identity map") {
                val original = linkedMapOf<String, Any?>("old" to "v")
                val wrapper = IterableMap(original)
                val additional =
                    object : IdentityHashMap<String, Any?>(), IterableValuesMap<String, Any?> {}
                val key = String(charArrayOf('n', 'e', 'w'))
                additional[key] = "w"

                val decoded =
                    decode(linkedMapOf("a" to wrapper, "[a]" to additional, "b[]" to wrapper))
                val widened = decoded["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                widened[key] shouldBe "w"
                widened.size shouldBe 2
                val values = decoded["b"].shouldBeInstanceOf<List<*>>()
                values.size shouldBe 2
                values.toSet() shouldBe setOf("v", "w")
                original shouldBe mapOf("old" to "v")
            }

            test(
                "keeps a custom key projection when the initial key and value are the same object",
            ) {
                val old = String(charArrayOf('o', 'l', 'd'))
                val backing = linkedMapOf<String, Any?>(old to old)
                val wrapper =
                    object : MutableMap<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator() = backing.keys.iterator()
                    }
                val added = IterableMap(linkedMapOf("new" to "w"))
                val result = decode(linkedMapOf("a" to wrapper, "[a]" to added, "b[]" to wrapper))

                result shouldBe
                    mapOf("a" to mapOf("old" to "old", "new" to "w"), "b" to listOf("old"))
                backing shouldBe mapOf("old" to "old")
            }

            test("expands a custom map iterator once even if it returns a single-use cursor") {
                val backing = linkedMapOf<String, Any?>("key" to "value")
                val cursor = backing.keys.iterator()
                var requests = 0
                val wrapper =
                    object : Map<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator(): Iterator<Any?> {
                            requests++
                            return cursor
                        }
                    }

                decode(mapOf("a[]" to wrapper)) shouldBe mapOf("a" to listOf("key"))
                requests shouldBe 1
            }

            test("consumes a single-use custom map iterator once for a positional merge") {
                val child = linkedMapOf("old" to "v")
                val backing = linkedMapOf<String, Any?>("element" to child)
                val cursor = backing.values.iterator()
                var requests = 0
                val wrapper =
                    object : Map<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator(): Iterator<Any?> {
                            requests++
                            return cursor
                        }
                    }

                decode(linkedMapOf("a" to wrapper, "[a]" to listOf(mapOf("new" to "w")))) shouldBe
                    mapOf("a" to listOf(mapOf("old" to "v", "new" to "w")))
                requests shouldBe 1
                child shouldBe mapOf("old" to "v")
            }

            test("preserves a custom map with a scalar projection alongside a list of maps") {
                val backing = linkedMapOf<String, Any?>("key" to "value")
                val wrapper =
                    object : Map<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator() = backing.keys.iterator()
                    }

                val decoded =
                    decode(linkedMapOf("a" to wrapper, "[a]" to listOf(mapOf("new" to "w"))))
                val output = decoded["a"].shouldBeInstanceOf<List<*>>()
                output.size shouldBe 2
                output[0] shouldBe backing
                output[0] shouldNotBeSameInstanceAs wrapper
                output[1] shouldBe mapOf("new" to "w")
            }

            test("folding iterable map values preserves the identity of copied children") {
                val child = linkedMapOf<String, Any?>("old" to "v")
                val wrapper = IterableMap(linkedMapOf("child" to child))
                val added = IterableMap(linkedMapOf("new" to "w"))
                val result =
                    decode(
                        linkedMapOf("a" to wrapper, "[a]" to added, "b[]" to wrapper, "c" to child),
                    )

                val map = result["a"].shouldBeInstanceOf<Map<*, *>>()
                val list = result["b"].shouldBeInstanceOf<List<*>>()
                list.size shouldBe 2
                list[0] shouldBeSameInstanceAs map["child"]
                list[0] shouldBeSameInstanceAs result["c"]
                list[0] shouldNotBeSameInstanceAs child
                list[1] shouldBe "w"
            }

            test("finalizes a widened alias in a map newly created inside a Set merge") {
                val child = sortedMapOf(1 to "one")
                val wrapper = IterableMap(linkedMapOf("child" to child))
                val result =
                    decode(
                        linkedMapOf(
                            "a" to setOf(wrapper),
                            "[a]" to listOf(mapOf("extra" to "value")),
                            "b" to child,
                            "b[new]" to "two",
                        ),
                    )
                val set = result["a"].shouldBeInstanceOf<Set<*>>()
                val mergedMap = set.single().shouldBeInstanceOf<Map<*, *>>()
                mergedMap["0"] shouldBeSameInstanceAs result["b"]
                mergedMap["extra"] shouldBe "value"
                set.contains(mergedMap) shouldBe true
                child shouldBe sortedMapOf(1 to "one")
            }

            test(
                "merges a non-list iterable into a map without renumbering holes or sharing inputs",
            ) {
                val shared = linkedMapOf("value" to "before")
                val iterable = BoxIterable(listOf(Undefined(), shared))
                val result =
                    decode(
                        linkedMapOf(
                            "a" to mapOf("field" to "value"),
                            "[a]" to iterable,
                            "b" to shared,
                            "b[added]" to "after",
                        ),
                    )
                val merged = result["a"].shouldBeInstanceOf<Map<*, *>>()
                merged shouldBe
                    mapOf("field" to "value", "1" to mapOf("value" to "before", "added" to "after"))
                merged["1"] shouldBeSameInstanceAs result["b"]
                shared shouldBe mapOf("value" to "before")
            }

            test("merge flattens iterable maps into iterable targets") {
                val target = IterableMap(mutableMapOf("name" to "keep", "drop" to Undefined()))
                val merged = Utils.merge(target, mapOf("extra" to "value"))

                merged.shouldBeInstanceOf<MutableMap<*, *>>()
                merged shouldBe mutableMapOf("0" to "keep", "extra" to "value")

                decode(linkedMapOf("a" to target, "[a]" to mapOf("extra" to "value")))["a"] shouldBe
                    merged
            }

            test("hybrid map entry views use the same key rules as the map") {
                val key = EqualBox("same", 1)
                val other = EqualBox("same", 2)
                val text = String("text".toCharArray())
                val map =
                    Utils.HybridIdentityMap().apply {
                        put(key, null)
                        put(text, "value")
                    }
                val entries = map.entries

                entries.contains(SimpleEntry(other, null)) shouldBe false
                entries.remove(SimpleEntry(other, null)) shouldBe false
                entries.contains(SimpleEntry(key, null)) shouldBe true
                entries.remove(SimpleEntry(key, "wrong value")) shouldBe false
                entries.remove(SimpleEntry(key, null)) shouldBe true
                entries.remove(SimpleEntry(String(text.toCharArray()), "value")) shouldBe true
                map.isEmpty() shouldBe true
            }
        }

        context("Utils.combine") {
            test("throws when concatenation exceeds the limit") {
                shouldThrow<IndexOutOfBoundsException> {
                    Utils.combine(
                        listOf("a", "b", "c"),
                        "d",
                        limit = 3,
                        throwOnLimitExceeded = true,
                    )
                }
                shouldThrow<IndexOutOfBoundsException> {
                    Utils.combine(emptyList<String>(), "a", limit = 0, throwOnLimitExceeded = true)
                }
            }

            test("throws before mutating an existing overflow map") {
                val overflow = Utils.combine(listOf("a"), "b", limit = 1)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                shouldThrow<IndexOutOfBoundsException> {
                    Utils.combine(
                        overflow,
                        listOf("c", "d"),
                        limit = 1,
                        throwOnLimitExceeded = true,
                    )
                }
                overflow shouldBe mapOf("0" to "a", "1" to "b")
                overflow.maxIndex shouldBe 1L
            }

            test("keeps concatenation within the limit") {
                Utils.combine(listOf("a"), "b", limit = 5, throwOnLimitExceeded = true) shouldBe
                    listOf("a", "b")
            }

            test("overflow appends preserve positions across empty and Undefined collections") {
                val overflow =
                    Utils.combine(listOf("a", "b"), "c", limit = 2)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                Utils.combine(overflow, emptyList<Any?>(), limit = 2)
                overflow shouldBe mapOf("0" to "a", "1" to "b", "2" to "c")
                overflow.maxIndex shouldBe 2L

                val undefined = Undefined()
                Utils.combine(overflow, listOf("d", undefined, "e"), limit = 2)
                Utils.combine(overflow, "f", limit = 2)
                overflow shouldBe
                    mapOf(
                        "0" to "a",
                        "1" to "b",
                        "2" to "c",
                        "3" to "d",
                        "4" to undefined,
                        "5" to "e",
                        "6" to "f",
                    )
                overflow.maxIndex shouldBe 6L
            }

            test("combine overflows when listLimit is negative") {
                val result = Utils.combine("a", "b", limit = -1)
                result.shouldBeInstanceOf<Utils.OverflowMap>()
                result shouldBe mapOf("0" to "a", "1" to "b")
            }

            test("first overflow keeps the slot of an undefined list member unoccupied") {
                val result =
                    Utils.combine(listOf("head", Undefined()), "tail", limit = 2)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                result shouldBe mapOf("0" to "head", "2" to "tail")
                Utils.combine(result, "next", limit = 2) shouldBeSameInstanceAs result
                result shouldBe mapOf("0" to "head", "2" to "tail", "3" to "next")
            }

            test("both lists") {
                val a = listOf(1)
                val b = listOf(2)
                val combined = Utils.combine<Int>(a, b)

                a shouldBe listOf(1)
                b shouldBe listOf(2)
                a shouldNotBeSameInstanceAs combined
                b shouldNotBeSameInstanceAs combined
                combined shouldBe listOf(1, 2)
            }

            test("one list, one non-list") {
                val aN = 1
                val a = listOf(aN)
                val bN = 2
                val b = listOf(bN)

                val combinedAnB = Utils.combine<Int>(aN, b)
                b shouldBe listOf(bN)
                combinedAnB shouldBe listOf(1, 2)

                val combinedABn = Utils.combine<Int>(a, bN)
                a shouldBe listOf(aN)
                combinedABn shouldBe listOf(1, 2)
            }

            test("neither is a list") {
                val a = 1
                val b = 2
                val combined = Utils.combine<Int>(a, b)

                combined shouldBe listOf(1, 2)
            }

            test("combine list and scalar preserves order") {
                Utils.combine<String>(listOf("a"), "b") shouldBe listOf("a", "b")
                Utils.combine<Int>(1, listOf(2, 3)) shouldBe listOf(1, 2, 3)
            }
        }

        context("Utils.merge extras") {
            test("merge where both target and source list entries are Undefined") {
                val result = Utils.merge(listOf(Undefined()), listOf(Undefined()))
                result shouldBe listOf(Undefined())
            }

            test("merge source map into target map") {
                val target = mutableMapOf<String, Any?>("a" to "1")
                val source = mapOf<Any?, Any?>("b" to "2")
                val result = Utils.merge(target, source)
                result.shouldBeInstanceOf<Map<*, *>>()
                result["a"] shouldBe "1"
                result["b"] shouldBe "2"
            }

            test("merge with source null keeps it as a value (qs 6.17.2)") {
                Utils.merge("hello", null) shouldBe listOf("hello", null)
            }
        }
    })

internal class EqualBox(val label: String, val order: Int) {
    override fun equals(other: Any?): Boolean = other is EqualBox && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class BoxIterable<T>(private val items: List<T>) : Iterable<T> {
    override fun iterator(): Iterator<T> = items.iterator()
}

private class IterableMap(delegate: MutableMap<String, Any?>) :
    MutableMap<String, Any?> by delegate, IterableValuesMap<String, Any?>
