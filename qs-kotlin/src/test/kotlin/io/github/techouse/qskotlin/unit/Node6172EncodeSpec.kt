package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.models.IterableFilter
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets
import java.time.LocalDateTime

/**
 * Regression tests for the Node `qs` `6.17.2` stringify fixes. Expected values are what `qs@6.17.2`
 * itself gives, except three with no Node counterpart: a `Format.WHATWG` output, a list nested in a
 * comma list (written as its Kotlin text, README "Intentional JVM divergences") and a filter of
 * `Long` indices.
 */
class Node6172EncodeSpec :
    DescribeSpec({
        val comma = EncodeOptions(listFormat = ListFormat.COMMA)

        describe("arrayFormat comma encodes each item and joins with a literal comma") {
            it("keeps the separator literal and encodes the items") {
                encode(mapOf("a" to listOf("b", "c")), comma) shouldBe "a=b,c"
                encode(mapOf("a" to listOf("c,d", "e")), comma) shouldBe "a=c%2Cd,e"
                encode(mapOf("a b" to listOf("c,d", "e")), comma) shouldBe "a%20b=c%2Cd,e"
                encode(mapOf("a" to listOf(",", "", "c,d%")), comma) shouldBe "a=%2C,,c%2Cd%25"
                encode(
                    mapOf("a" to listOf("b", "c")),
                    comma.copy(encodeValuesOnly = true),
                ) shouldBe "a=b,c"
                encode(
                    mapOf("a b" to listOf("c d", "e")),
                    comma.copy(encodeValuesOnly = true),
                ) shouldBe "a b=c%20d,e"
                encode(mapOf("a" to listOf("b", "c")), comma.copy(encode = false)) shouldBe "a=b,c"
                encode(mapOf("a" to mapOf("b" to listOf("c", "d"))), comma) shouldBe "a%5Bb%5D=c,d"
            }

            it("follows the format and the charset") {
                encode(
                    mapOf("a" to listOf("b c", "d,e")),
                    comma.copy(format = Format.RFC1738),
                ) shouldBe "a=b+c,d%2Ce"
                encode(
                    mapOf("a" to listOf("b c", "d,e")),
                    comma.copy(format = Format.RFC3986),
                ) shouldBe "a=b%20c,d%2Ce"
                encode(
                    mapOf("a" to listOf("~ x", "*")),
                    comma.copy(format = Format.WHATWG),
                ) shouldBe "a=%7E+x,*"
                encode(
                    mapOf("a" to listOf("é", "ø,")),
                    comma.copy(charset = StandardCharsets.ISO_8859_1),
                ) shouldBe "a=%E9,%F8%2C"
                encode(mapOf("a" to listOf("é", "😀")), comma) shouldBe "a=%C3%A9,%F0%9F%98%80"
            }

            it("calls a custom encoder once per item and then for the key") {
                val seen = mutableListOf<String>()
                val options =
                    comma.copy(
                        encoder = { value, _, _ ->
                            seen.add(value.toString())
                            value.toString().uppercase()
                        },
                    )
                encode(mapOf("k" to listOf("x", "y")), options) shouldBe "K=X,Y"
                seen shouldBe listOf("x", "y", "k")
            }

            it("does not treat an array of only an empty string as null") {
                encode(mapOf("a" to listOf("")), comma) shouldBe "a="
                encode(mapOf("a" to listOf("")), comma.copy(strictNullHandling = true)) shouldBe
                    "a="
                encode(mapOf("a" to listOf("")), comma.copy(skipNulls = true)) shouldBe "a="
                encode(
                    mapOf("a" to listOf("")),
                    comma.copy(encodeValuesOnly = true, strictNullHandling = true),
                ) shouldBe "a="
                encode(
                    mapOf("a" to listOf("")),
                    comma.copy(encode = false, strictNullHandling = true),
                ) shouldBe "a="
                encode(
                    mapOf("a" to listOf("")),
                    comma.copy(commaRoundTrip = true, strictNullHandling = true),
                ) shouldBe "a%5B%5D="
                encode(mapOf("a" to listOf("", "")), comma.copy(strictNullHandling = true)) shouldBe
                    "a=,"
                encode(mapOf("a" to listOf("", "")), comma.copy(skipNulls = true)) shouldBe "a=,"
            }

            it("keeps a lone null as null and a null among others as empty") {
                encode(mapOf("a" to listOf(null)), comma.copy(strictNullHandling = true)) shouldBe
                    "a"
                encode(mapOf("a" to listOf(null)), comma) shouldBe "a="
                encode(mapOf("a" to listOf(null, "x")), comma) shouldBe "a=,x"
                encode(
                    mapOf("a" to listOf(null, null)),
                    comma.copy(strictNullHandling = true),
                ) shouldBe "a=,"
            }

            it("keeps commaRoundTrip and allowEmptyLists") {
                encode(mapOf("a" to listOf("x")), comma.copy(commaRoundTrip = true)) shouldBe
                    "a%5B%5D=x"
                encode(
                    mapOf("a" to listOf("")),
                    comma.copy(commaRoundTrip = true, encodeValuesOnly = true),
                ) shouldBe "a[]="
                encode(
                    mapOf("a" to emptyList<String>()),
                    comma.copy(allowEmptyLists = true),
                ) shouldBe "a[]"
                encode(
                    mapOf("a" to listOf("b", "c")),
                    comma.copy(addQueryPrefix = true, allowDots = true),
                ) shouldBe "?a=b,c"
            }

            it("round-trips through decode with comma = true, even for items holding commas") {
                val decodeOptions = io.github.techouse.qskotlin.models.DecodeOptions(comma = true)
                for (list in listOf(listOf("b", "c"), listOf("c,d", "e"), listOf(",", "", "x%"))) {
                    val encoded = encode(mapOf("a" to list), comma)
                    io.github.techouse.qskotlin.decode(encoded, decodeOptions) shouldBe
                        mapOf("a" to list)
                }
            }
        }

        describe("a comma list that caller code can change while it is encoded") {
            it("is copied before a custom encoder sees its items") {
                val items = mutableListOf<Any?>("a", "b")
                val options =
                    comma.copy(
                        encoder = { value, _, _ ->
                            items.clear()
                            value.toString()
                        },
                    )

                encode(mapOf("k" to items), options) shouldBe "k=a,b"
            }

            it("is copied before an item turns itself into text") {
                val items = mutableListOf<Any?>()
                val item =
                    object {
                        override fun toString(): String {
                            items.clear()
                            return "a"
                        }
                    }
                items.addAll(listOf(item, "b"))

                encode(mapOf("k" to items), comma) shouldBe "k=a,b"
            }

            it("is read once when its class is the caller's own") {
                var reads = 0
                val items =
                    object : AbstractList<Any?>() {
                        override val size = 2

                        override fun get(index: Int): Any? {
                            reads++
                            return "v$index"
                        }
                    }

                encode(mapOf("k" to items), comma) shouldBe "k=v0,v1"
                reads shouldBe 2
            }
        }

        describe("a string whose only escape depends on the format") {
            it("is escaped by each format that asks for it") {
                for ((format, kept, escaped) in
                    listOf(
                        Triple(Format.RFC3986, "a~", "a*("),
                        Triple(Format.RFC1738, "a~(", "a*"),
                        Triple(Format.WHATWG, "a*", "a~("),
                    )) {
                    val options = EncodeOptions(format = format)
                    encode(mapOf("k" to kept), options) shouldBe "k=$kept"
                    for (char in escaped.drop(1)) {
                        encode(mapOf("k" to "a$char"), options) shouldBe
                            "k=a%%%02X".format(char.code)
                    }
                }
            }
        }

        describe("dates in comma lists") {
            it("serializes a date in a nested list with serializeDate") {
                val date = LocalDateTime.of(2020, 1, 2, 3, 4, 5)
                val options = comma.copy(encode = false, dateSerializer = { "D${it.year}" })
                encode(mapOf("a" to listOf(listOf(date), "y")), options) shouldBe "a=[D2020],y"
                encode(mapOf("a" to listOf(date, "y")), options) shouldBe "a=D2020,y"
            }
        }

        describe("filter lists") {
            val input = mapOf("a" to mapOf("b" to listOf(1, 2, 3, 4), "c" to "d"), "c" to "f")

            it("selects keys and Int list indices together") {
                encode(
                    input,
                    EncodeOptions(filter = IterableFilter(listOf("a", "b", 0, 2))),
                ) shouldBe "a%5Bb%5D%5B0%5D=1&a%5Bb%5D%5B2%5D=3"
                encode(
                    input,
                    EncodeOptions(
                        filter = IterableFilter(listOf("a", "b", 0, 2)),
                        listFormat = ListFormat.BRACKETS,
                    ),
                ) shouldBe "a%5Bb%5D%5B%5D=1&a%5Bb%5D%5B%5D=3"
                encode(
                    input,
                    EncodeOptions(
                        filter = IterableFilter(listOf("a", "b", 0, 2)),
                        listFormat = ListFormat.INDICES,
                    ),
                ) shouldBe "a%5Bb%5D%5B0%5D=1&a%5Bb%5D%5B2%5D=3"
            }

            it("matches list positions by Int only, so a Long index selects nothing") {
                // The qs-compat Java adapter passed Long indices from JSON: that is what produced
                // the empty output in the Phase 1 harness report, not the encoder.
                encode(
                    input,
                    EncodeOptions(filter = IterableFilter(listOf("a", "b", 0L, 2L))),
                ) shouldBe ""
            }

            it("skips null entries of a filter list below the top level") {
                encode(
                    mapOf("a" to mapOf("b" to "x", "c" to "y")),
                    EncodeOptions(filter = IterableFilter(listOf("a", null, "b"))),
                ) shouldBe "a%5Bb%5D=x"
                encode(
                    mapOf("a" to mapOf("b" to "x")),
                    EncodeOptions(filter = IterableFilter(listOf(null, "a"))),
                ) shouldBe ""
            }
        }
    })
