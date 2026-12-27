package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.fixtures.DummyEnum
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.nio.charset.StandardCharsets
import java.time.LocalDate

/**
 * Values that custom decoders and Map input hand to the merge: numbers and booleans, opaque objects
 * (the counterpart of a JavaScript `Date`), and values appended to a duplicate key. Expected values
 * are Node qs 6.17.2 results unless a comment says otherwise.
 */
class Node6172MergeValuesSpec :
    DescribeSpec({
        fun decoding(values: Map<String, Any?>, base: DecodeOptions = DecodeOptions()) =
            base.copy(
                decoder = Decoder { token, _, _ -> if (token in values) values[token] else token },
            )

        describe("numeric entities in values a custom decoder returns") {
            // parse.js: `value ? interpretNumericEntities(String(value)) : value`. JavaScript
            // has one number type, so each Kotlin numeric type is checked against Node's number.
            val values: Map<String, Any?> =
                linkedMapOf(
                    "b0" to 0.toByte(),
                    "b7" to 7.toByte(),
                    "s0" to 0.toShort(),
                    "s8" to 8.toShort(),
                    "l0" to 0L,
                    "l9" to 9L,
                    "f0" to 0f,
                    "fn" to Float.NaN,
                    "f1" to 1.5f,
                    "d0" to 0.0,
                    "dn" to Double.NaN,
                    "d2" to 2.5,
                    "no" to false,
                    "yes" to true,
                    "e" to "&#65;",
                )
            // Falsy values (0, NaN, false) stay as they are; any other value becomes its text.
            val expected: Map<String, Any?> =
                linkedMapOf(
                    "b0" to 0.toByte(),
                    "b7" to "7",
                    "s0" to 0.toShort(),
                    "s8" to "8",
                    "l0" to 0L,
                    "l9" to "9",
                    "f0" to 0f,
                    "fn" to Float.NaN,
                    "f1" to "1.5",
                    "d0" to 0.0,
                    "dn" to Double.NaN,
                    "d2" to "2.5",
                    "no" to false,
                    "yes" to "true",
                    "e" to "A",
                )
            val latin1 =
                DecodeOptions(
                    charset = StandardCharsets.ISO_8859_1,
                    interpretNumericEntities = true,
                )

            // Compares the type too (a Byte stays a Byte), and NaN by isNaN.
            fun shouldMatch(actual: Any?, wanted: Any?) {
                actual?.javaClass shouldBe wanted?.javaClass
                when {
                    wanted is Float && wanted.isNaN() -> (actual as Float).isNaN() shouldBe true
                    wanted is Double && wanted.isNaN() -> (actual as Double).isNaN() shouldBe true
                    else -> actual shouldBe wanted
                }
            }

            it("keep falsy values and turn other values into their text") {
                for ((token, value) in expected) {
                    val result = decode("a=$token", decoding(values, latin1))
                    result.keys shouldBe setOf("a")
                    shouldMatch(result["a"], value)
                }
            }

            it("apply to each value of a comma list") {
                // qs.parse('a=b0,b7,...', { comma: true, charset: 'iso-8859-1', ... })
                val result =
                    decode(
                        "a=${values.keys.joinToString(",")}",
                        decoding(values, latin1.copy(comma = true)),
                    )["a"]
                        as List<*>
                result.size shouldBe expected.size
                result.zip(expected.values).forEach { (actual, wanted) ->
                    shouldMatch(actual, wanted)
                }
            }
        }

        describe("primitive values at a taken list index") {
            it("append the incoming values instead of merging into them") {
                // {a: [5, true, 'c', 'LOREM'], '[a]': ['p', 'q', 'r', 's']}: Node appends all four.
                decode(
                    linkedMapOf(
                        "a" to listOf(5, true, 'c', DummyEnum.LOREM),
                        "[a]" to listOf("p", "q", "r", "s"),
                    ),
                ) shouldBe mapOf("a" to listOf(5, true, 'c', DummyEnum.LOREM, "p", "q", "r", "s"))
            }
        }

        describe("an opaque object merged into a map without strictMerge") {
            // `LocalDate` stands in for a JavaScript `Date`: Node's `isOpaqueObject` keeps it as a
            // value next to the map instead of reading its keys.
            val date = LocalDate.of(2020, 1, 2)
            val input = linkedMapOf("a[b]" to "c", "[a]" to date)

            it("pairs the map with the value") {
                val result = decode(input, DecodeOptions(strictMerge = false))
                result shouldBe mapOf("a" to listOf(mapOf("b" to "c"), date))
                (result["a"] as List<*>)[1] shouldBeSameInstanceAs date

                decode(
                    "a[b]=c&[a]=D",
                    decoding(mapOf("D" to date), DecodeOptions(strictMerge = false)),
                ) shouldBe mapOf("a" to listOf(mapOf("b" to "c"), date))
            }

            it("keeps the pair within the list limit") {
                decode(input, DecodeOptions(strictMerge = false, listLimit = 1)) shouldBe
                    mapOf("a" to mapOf("0" to mapOf("b" to "c"), "1" to date))
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            input,
                            DecodeOptions(
                                strictMerge = false,
                                listLimit = 1,
                                throwOnLimitExceeded = true,
                            ),
                        )
                    }
                error.message shouldBe "List limit exceeded. Only 1 element allowed in a list."
            }
        }

        describe("values appended to a duplicate key") {
            it("appends a third comma list to the list the first two built") {
                decode("a=1,2&a=3,4&a=5,6", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("1", "2", "3", "4", "5", "6"))
            }

            it("moves the comma lists to an overflow map past the limit") {
                decode("a=1,2&a=3,4&a=5,6", DecodeOptions(comma = true, listLimit = 5)) shouldBe
                    mapOf("a" to (0..5).associate { "$it" to "${it + 1}" })
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a=1,2&a=3,4&a=5,6",
                            DecodeOptions(comma = true, listLimit = 5, throwOnLimitExceeded = true),
                        )
                    }
                error.message shouldBe "List limit exceeded. Only 5 elements allowed in a list."
            }

            it("appends a map a decoder returns as one value") {
                val map = mapOf("k" to "v")
                decode("a=1&a=2&a=M", decoding(mapOf("M" to map))) shouldBe
                    mapOf("a" to listOf("1", "2", map))
                // Past the limit the map takes the next index of the overflow map.
                decode(
                    "a=1&a=2&a=M",
                    decoding(mapOf("M" to map), DecodeOptions(listLimit = 1)),
                ) shouldBe mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to map))
            }

            it("appends an overflow map a decoder returns by its indices") {
                // qs.parse('a[30]=x') is the overflow map {"30": "x"}; appended after the values
                // already combined, its index moves by their count.
                val overflow = decode("a[30]=x")["a"]
                decode("a=1&a=2&a=S", returning(overflow)) shouldBe
                    mapOf("a" to mapOf("0" to "1", "1" to "2", "32" to "x"))
                decode("a=1&a=S", returning(overflow)) shouldBe
                    mapOf("a" to mapOf("0" to "1", "31" to "x"))
                overflow shouldBe mapOf("30" to "x")
            }

            it("appends to a strictMerge conflict until the next index reaches the limit") {
                // Node orders the integer keys first: {"0":{"b":"c"},"1":"x","2":"y","d":"e"}.
                val query = "a[b]=c&a=x&a[d]=e&[a]=y"
                decode(query, DecodeOptions(throwOnLimitExceeded = true)) shouldBe
                    mapOf(
                        "a" to mapOf("0" to mapOf("b" to "c"), "1" to "x", "d" to "e", "2" to "y"),
                    )
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(query, DecodeOptions(throwOnLimitExceeded = true, listLimit = 2))
                    }
                error.message shouldBe "List limit exceeded. Only 2 elements allowed in a list."
            }
        }
    })
