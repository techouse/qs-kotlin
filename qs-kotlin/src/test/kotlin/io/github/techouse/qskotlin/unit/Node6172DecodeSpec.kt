package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets

/** Regression tests for the Node `qs` `6.17.2` parse fixes (expected values taken from Node). */
class Node6172DecodeSpec :
    DescribeSpec({
        describe("charsetSentinel") {
            it("recognizes the utf8 sentinel in either hex case") {
                val iso =
                    DecodeOptions(charsetSentinel = true, charset = StandardCharsets.ISO_8859_1)
                decode("utf8=%e2%9c%93&a=%C3%B8", iso) shouldBe mapOf("a" to "ø")
                decode("utf8=%E2%9c%93&a=%C3%B8", iso) shouldBe mapOf("a" to "ø")
                decode("utf8=%E2%9C%93&a=%C3%B8", iso) shouldBe mapOf("a" to "ø")
                decode("utf8=%26%2310003%3b&a=%F8", DecodeOptions(charsetSentinel = true)) shouldBe
                    mapOf("a" to "ø")
                decode("utf8=%26%2310003%3B&a=%F8", DecodeOptions(charsetSentinel = true)) shouldBe
                    mapOf("a" to "ø")
            }

            it("drops an unknown utf8 sentinel value without switching the charset") {
                decode("utf8=nope&a=%C3%B8", DecodeOptions(charsetSentinel = true)) shouldBe
                    mapOf("a" to "ø")
            }
        }

        describe("the key/value split") {
            it("splits on the first = when encoded brackets come after it") {
                decode("q=%5B1%5D=2") shouldBe mapOf("q" to "[1]=2")
                decode("role=guest%5Bx%5Dy%5D=z") shouldBe mapOf("role" to "guest[x]y]=z")
                decode("role=guest%5D=admin") shouldBe mapOf("role" to "guest]=admin")
                decode("q=x%5B%5D=1") shouldBe mapOf("q" to "x[]=1")
                decode("next=/search?filter%5Bname%5D=x") shouldBe
                    mapOf("next" to "/search?filter[name]=x")
                decode("a=%5Bx%5D=1&b=%5By%5D=2") shouldBe mapOf("a" to "[x]=1", "b" to "[y]=2")
            }

            it("ends the key at ]= when a bracket group opens before the first =") {
                decode("a[>=]=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                decode("a%5B>=%5D=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                decode("a%5Bk=v]=w") shouldBe mapOf("a" to mapOf("k=v" to "w"))
                decode("a[b]=c=d") shouldBe mapOf("a" to mapOf("b" to "c=d"))
            }

            it("ends the key at a literal ]= in the raw input, even after an earlier =") {
                decode("a=b[c]=d") shouldBe mapOf("a=b" to mapOf("c" to "d"))
            }
        }

        describe("allowDots") {
            it("keeps a dot that is followed by a bracket in the key") {
                decode("a.[b]=x", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a." to mapOf("b" to "x"))
                decode("a%2E[b]=x", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a." to mapOf("b" to "x"))
                decode("a.b.[c]=x", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("c" to "x")))
                decode("a.b.[c]=x") shouldBe mapOf("a.b." to mapOf("c" to "x"))
            }
        }

        describe("a [] key with no =") {
            it("always combines, regardless of duplicates") {
                for (duplicates in listOf(Duplicates.FIRST, Duplicates.LAST, Duplicates.COMBINE)) {
                    val opts = DecodeOptions(duplicates = duplicates)
                    decode("b[]=1&b[]", opts) shouldBe mapOf("b" to listOf("1", ""))
                    decode("[]=1&[]", opts) shouldBe mapOf("0" to "1", "1" to "")
                    decode("b[]&b[]", opts) shouldBe mapOf("b" to listOf("", ""))
                    decode(
                        "b[]=1&b[]",
                        opts.copy(strictNullHandling = true),
                    ) shouldBe mapOf("b" to listOf("1", null))
                }
            }

            it("does not combine plain duplicate keys when duplicates is first or last") {
                decode("a=1&a=2", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                    mapOf("a" to "1")
                decode("a=1&a=2", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("a" to "2")
            }
        }

        describe("duplicates and decodeDotInKeys") {
            it("treats keys that differ only in the hex case of a decoded escape as the same") {
                val last = DecodeOptions(decodeDotInKeys = true, duplicates = Duplicates.LAST)
                val first = DecodeOptions(decodeDotInKeys = true, duplicates = Duplicates.FIRST)
                decode("a%252eb=x&a%252Eb=y", last) shouldBe mapOf("a.b" to "y")
                decode("a%252eb=x&a%252Eb=y", first) shouldBe mapOf("a.b" to "x")
                decode("a%252eb&a%252Eb=y", last) shouldBe mapOf("a.b" to "y")
                decode("a.b%252ec=x&a.b%252Ec=y", last.copy(allowDots = true)) shouldBe
                    mapOf("a" to mapOf("b.c" to "y"))
                decode("a%252eb=x&a%252Eb=y", DecodeOptions(decodeDotInKeys = true)) shouldBe
                    mapOf("a.b" to listOf("x", "y"))
            }

            it("keeps distinct escapes distinct when decodeDotInKeys is off") {
                decode("a%252eb=x&a%252Eb=y") shouldBe mapOf("a%2eb" to "x", "a%2Eb" to "y")
            }
        }

        describe("a decoder that returns null for a key") {
            it("drops that parameter and never reuses the previous value") {
                val decoder = Decoder { value, _, kind ->
                    if (kind == DecodeKind.KEY && value == "drop") null else value
                }
                val opts = DecodeOptions(decoder = decoder, comma = true, listLimit = -1)
                decode("a=1,2&drop=3&b=4", opts) shouldBe
                    decode("a=1,2&b=4", DecodeOptions(comma = true, listLimit = -1))
                decode("a=1&drop&b=2", DecodeOptions(decoder = decoder)) shouldBe
                    mapOf("a" to "1", "b" to "2")
                decode("drop=1", DecodeOptions(decoder = decoder)) shouldBe emptyMap()
                decode(
                    "a=1&drop&b=2",
                    DecodeOptions(
                        decoder = decoder,
                        interpretNumericEntities = true,
                        charset = StandardCharsets.ISO_8859_1,
                    ),
                ) shouldBe mapOf("a" to "1", "b" to "2")
            }
        }
    })
