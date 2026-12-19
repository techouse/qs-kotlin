package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets

/** Behavior that Node qs 6.17.2 pins with tests only; Kotlin already matches it. */
class Node6172UpstreamPinsSpec :
    DescribeSpec({
        // Upstream 33059e1 (after 6.17.2); expected values are Node qs 6.17.2's. Cases that need
        // options added after 6.17.2, Symbol keys or JavaScript prototype keys are not ported.
        describe("a key sent both plain and with [] (upstream 33059e1)") {
            it("combines the spellings in order") {
                decode("a[]=x&a[]=z&a=y") shouldBe mapOf("a" to listOf("x", "z", "y"))
                decode("a[]=x&a=y", DecodeOptions(depth = 0)) shouldBe
                    mapOf("a[]" to "x", "a" to "y")
                decode("a[]&a=x", DecodeOptions(allowEmptyLists = true)) shouldBe
                    mapOf("a" to listOf("x"))
                decode("a[0]=x&a[0][]=y") shouldBe mapOf("a" to listOf("x", listOf("y")))
                decode("a[]=x&a[][]=y") shouldBe mapOf("a" to listOf("x", "y"))
                decode("a[][b]=x&a[][b][]=y") shouldBe
                    mapOf("a" to listOf(mapOf("b" to listOf("x", "y"))))
                decode("a[]x=v0&a[1]=v1&a[]x[]=v2") shouldBe
                    mapOf("a" to listOf("v0", "v1", "v2"))
            }

            it("turns the list into a map for a named sibling") {
                val expected = mapOf("a" to mapOf("0" to "x", "1" to "y", "b" to "z"))
                decode("a[]=x&a=y&a[b]=z") shouldBe expected
                decode("a[]=x&a=y&a.b=z", DecodeOptions(allowDots = true)) shouldBe expected
            }

            it("writes each value once after a comma group past the limit") {
                decode("a=x,y&a=z&a[]=w", DecodeOptions(comma = true, listLimit = 1)) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z", "3" to "w"))
            }

            it("joins a key the decoder renames with the other spellings") {
                val renaming =
                    DecodeOptions(
                        decoder = { token, charset, kind ->
                            val decoded = Utils.decode(token, charset)
                            if (kind == DecodeKind.KEY && decoded == "a[]") "b" else decoded
                        }
                    )
                decode("a[]=1&b=2&b[]=3", renaming) shouldBe mapOf("b" to listOf("1", "2", "3"))
            }

            it("still throws for another key under strictDepth") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode("a[]=x&a=y&b[c][d]=1", DecodeOptions(depth = 1, strictDepth = true))
                }
            }

            it("does not mutate a list the decoder returns twice") {
                val shared = mutableListOf("s")
                val options =
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") shared else token
                        }
                    )
                decode("a=S&a[]=x&a=S", options) shouldBe mapOf("a" to listOf("s", "s", "x"))
                shared shouldBe listOf("s")
            }
        }

        describe("a %20 in text that is not encoded") {
            it("is written as + by RFC1738 and WHATWG") {
                for (format in listOf(Format.RFC1738, Format.WHATWG)) {
                    val raw = EncodeOptions(encode = false, format = format)
                    encode(mapOf("a%20b" to "c"), raw) shouldBe "a+b=c"
                    encode(mapOf("a" to mapOf("b%20c" to "d%20e")), raw) shouldBe "a[b+c]=d+e"
                    encode(mapOf("a%20b" to "b c"), raw) shouldBe "a+b=b c"
                    encode(
                        mapOf("a" to listOf("x%20y", "z")),
                        raw.copy(listFormat = ListFormat.COMMA),
                    ) shouldBe "a=x+y,z"
                }
            }

            it("is left as it is by RFC3986") {
                encode(mapOf("a%20b" to "c%20d"), EncodeOptions(encode = false)) shouldBe
                    "a%20b=c%20d"
            }

            it("is written as + in a raw key with encodeValuesOnly") {
                encode(
                    mapOf("a%20b" to "c%20d"),
                    EncodeOptions(encodeValuesOnly = true, format = Format.RFC1738),
                ) shouldBe "a+b=c%2520d"
            }
        }

        describe("a + in the query string") {
            it("decodes to a space in keys and values") {
                decode("a+b=c+d") shouldBe mapOf("a b" to "c d")
                decode("a+b%21=c+d%2Be") shouldBe mapOf("a b!" to "c d+e")
                decode("a+b=c+%E9", DecodeOptions(charset = StandardCharsets.ISO_8859_1)) shouldBe
                    mapOf("a b" to "c é")
                decode("a+b", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("a b" to null)
            }
        }

        describe("boundary and default cases") {
            it("checks the list limit on a comma part that duplicates would discard") {
                for ((query, duplicates) in
                    listOf("a=1,2,3&a=y" to Duplicates.LAST, "a=x&a=1,2,3" to Duplicates.FIRST)) {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            query,
                            DecodeOptions(
                                comma = true,
                                listLimit = 2,
                                throwOnLimitExceeded = true,
                                duplicates = duplicates,
                            ),
                        )
                    }
                }
            }

            it("treats only a canonical non-negative integer as a list index") {
                for (index in listOf("01", "+1", "1e1", "1.0")) {
                    decode("a[${index.replace("+", "%2B")}]=x") shouldBe
                        mapOf("a" to mapOf(index to "x"))
                }
                decode("a[1]=x") shouldBe mapOf("a" to listOf("x"))
            }

            it("treats a repeated explicit index as a duplicate key") {
                decode("a[0]=b&a[0]=c") shouldBe mapOf("a" to listOf(listOf("b", "c")))
                decode("a[0]=b&a[0]=c", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("a" to listOf("c"))
            }

            it("accepts exactly parameterLimit parameters") {
                decode(
                    "a=1&b=2",
                    DecodeOptions(parameterLimit = 2, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to "1", "b" to "2")
            }

            it("leaves a value with a malformed escape wholly undecoded") {
                decode("a=%20%") shouldBe mapOf("a" to "%20%")
                decode("a=%20%zz") shouldBe mapOf("a" to "%20%zz")
            }

            it("encodes parentheses in ISO-8859-1 mode in every format") {
                val latin1 = EncodeOptions(charset = StandardCharsets.ISO_8859_1)
                encode(mapOf("a" to "(x) y"), latin1) shouldBe "a=%28x%29%20y"
                encode(mapOf("a" to "(x) y"), latin1.copy(format = Format.RFC1738)) shouldBe
                    "a=%28x%29+y"
                encode(mapOf("a" to "(x) y"), latin1.copy(format = Format.WHATWG)) shouldBe
                    "a=%28x%29+y"
            }
        }
    })
