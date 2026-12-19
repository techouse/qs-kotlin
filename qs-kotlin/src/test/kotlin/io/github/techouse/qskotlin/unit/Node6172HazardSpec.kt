package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.FunctionFilter
import io.github.techouse.qskotlin.models.IterableFilter
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime

/** Regression tests for mistakes that reviews of other qs ports found in the same upstream work. */
class Node6172HazardSpec :
    DescribeSpec({
        val comma = EncodeOptions(listFormat = ListFormat.COMMA)

        fun containsInternals(value: Any?): Boolean =
            when (value) {
                is Map<*, *> -> value.values.any { containsInternals(it) }
                is Iterable<*> ->
                    value.javaClass.simpleName == "SingleSlotList" ||
                        value.any { containsInternals(it) }
                else -> value?.javaClass?.name?.endsWith("Undefined\$Instance") == true
            }

        describe("comma stringify with a function filter") {
            it("encodes a value the filter put in place of the joined text") {
                val options =
                    comma.copy(
                        filter =
                            FunctionFilter { _, value ->
                                if (value is String) "new value&b=evil" else value
                            },
                    )
                encode(mapOf("a" to listOf("x", "y")), options) shouldBe "a=new%20value%26b%3Devil"
            }

            it("does not encode the joined text twice when the filter returns equal text") {
                val options =
                    comma.copy(
                        filter =
                            FunctionFilter { _, value ->
                                if (value is String) String(value.toCharArray()) else value
                            },
                    )
                encode(mapOf("a" to listOf("x y", "z")), options) shouldBe "a=x%20y,z"
            }
        }

        describe("nested comma lists") {
            // Node joins the inner list into the same value (a=x%2Cy,z). Kotlin has always written
            // the inner list's text, which is kept as a documented language-specific behaviour.
            it("writes a nested list as its Kotlin text") {
                encode(mapOf("a" to listOf(listOf("x", "y"), "z")), comma) shouldBe
                    "a=%5Bx%2C%20y%5D,z"
            }

            it("terminates on a list that holds itself and a date") {
                val date = LocalDateTime.of(2020, 1, 2, 3, 4)
                val inner = mutableListOf<Any?>(date)
                inner.add(inner)
                val options = comma.copy(encode = false, dateSerializer = { "D" })
                encode(mapOf("a" to listOf(inner, "z")), options) shouldBe
                    "a=[D, [$date, (this Collection)]],z"
                inner.first() shouldBeSameInstanceAs date
            }
        }

        describe("appending [] values to an overflow object") {
            it("keeps them in order around an index that is already taken") {
                val expected = mapOf("a" to mapOf("0" to "A", "1" to "x", "2" to "B", "3" to "C"))
                for (strictMerge in listOf(true, false)) {
                    decode(
                        "a[1]=x&a[]=A&a[]=B&a[]=C",
                        DecodeOptions(listLimit = 2, strictMerge = strictMerge),
                    ) shouldBe expected
                }
            }
        }

        describe("internal helper values") {
            val options =
                DecodeOptions(
                    decoder = { value, _, _ -> if (value == "S") linkedSetOf("s") else value },
                )

            it("never reach the result, even inside a custom decoder's set") {
                for (query in
                    listOf(
                        "a=S&a[3][2]=x",
                        "a=S&a[]=y&a[3][2]=x",
                        "b=S&b[0][3][k][2]=x",
                        "a=S&a[3]=x",
                        "a[5][5]=x",
                    )) {
                    containsInternals(decode(query, options)) shouldBe false
                }
                decode("a=S&a[3][2]=x", options) shouldBe mapOf("a" to setOf("s", listOf("x")))
            }

            it("returns ordinary mutable lists") {
                @Suppress("UNCHECKED_CAST") val list = decode("a[3]=x")["a"] as MutableList<Any?>
                list.add("y")
                list shouldBe listOf("x", "y")
            }

            it("keeps holes as null in sparse lists") {
                decode("a[1][2]=x", DecodeOptions(allowSparseLists = true)) shouldBe
                    mapOf("a" to listOf(null, listOf(null, null, "x")))
            }
        }

        describe("caller-owned input") {
            it("is never written to by merging or compaction") {
                val list = mutableListOf<Any?>("one")
                val map = linkedMapOf<String, Any?>("k" to "v")
                val set = linkedSetOf<Any?>("s")
                val input =
                    linkedMapOf<String, Any?>(
                        "a" to list,
                        "a[3]" to "x",
                        "b" to map,
                        "b[y]" to "z",
                        "b[y][2]" to "w",
                        "c" to set,
                        "c[3]" to "t",
                    )
                decode(input)
                list shouldBe mutableListOf<Any?>("one")
                map shouldBe linkedMapOf<String, Any?>("k" to "v")
                set shouldBe linkedSetOf<Any?>("s")
            }

            it("is not written to when a custom decoder returns the same list for every key") {
                val shared = mutableListOf<Any?>("s")
                val options =
                    DecodeOptions(decoder = { value, _, _ -> if (value == "S") shared else value })
                decode("a=S&a=t&a[]=u&b=S&b[5]=v", options)
                shared shouldBe mutableListOf<Any?>("s")
            }
        }

        describe("custom encoders") {
            it("see comma elements with their own types") {
                val seen = mutableListOf<Any?>()
                val options =
                    comma.copy(
                        encoder = { value, _, _ ->
                            seen.add(value)
                            value.toString()
                        },
                    )
                encode(mapOf("a" to listOf(1, true, 2.5)), options)
                seen shouldBe listOf(1, true, 2.5, "a")
            }
        }

        describe("an empty result") {
            it("has no query prefix and no charset sentinel") {
                val inputs: List<Pair<Map<String, Any?>, EncodeOptions>> =
                    listOf(
                        emptyMap<String, Any?>() to EncodeOptions(),
                        mapOf("a" to null) to EncodeOptions(skipNulls = true),
                        mapOf("a" to listOf(null)) to EncodeOptions(skipNulls = true),
                        mapOf("a" to emptyList<Any?>()) to EncodeOptions(),
                        mapOf("a" to emptyMap<String, Any?>()) to EncodeOptions(),
                        mapOf("a" to "b") to
                            EncodeOptions(filter = IterableFilter(emptyList<Any?>())),
                        mapOf("a" to "b") to EncodeOptions(filter = IterableFilter(listOf("z"))),
                        mapOf("a" to emptyList<Any?>()) to
                            EncodeOptions(listFormat = ListFormat.COMMA),
                    )
                for ((input, base) in inputs) {
                    for (charset in listOf(StandardCharsets.UTF_8, StandardCharsets.ISO_8859_1)) {
                        for (prefix in listOf(false, true)) {
                            for (sentinel in listOf(false, true)) {
                                val options =
                                    base.copy(
                                        charset = charset,
                                        addQueryPrefix = prefix,
                                        charsetSentinel = sentinel,
                                    )
                                encode(input, options) shouldBe ""
                            }
                        }
                    }
                }
            }
        }
    })
