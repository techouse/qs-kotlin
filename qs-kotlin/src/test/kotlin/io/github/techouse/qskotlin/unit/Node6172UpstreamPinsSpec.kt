package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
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
