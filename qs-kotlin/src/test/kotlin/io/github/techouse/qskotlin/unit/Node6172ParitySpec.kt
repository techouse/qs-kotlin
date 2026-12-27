package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.time.Instant

/** Regression tests for the findings of the independent reviews of the 6.17.2 work. */
class Node6172ParitySpec :
    DescribeSpec({
        describe("an opaque value at an occupied list index") {
            val date = Instant.EPOCH

            it("pairs with a map at that index, in either order") {
                decode(linkedMapOf("a" to listOf(date), "a[0][x]" to "y")) shouldBe
                    mapOf("a" to listOf(listOf(date, mapOf("x" to "y"))))
                decode(linkedMapOf("a[0][x]" to "y", "a" to listOf(date))) shouldBe
                    mapOf("a" to listOf(listOf(mapOf("x" to "y"), date)))
                decode(linkedMapOf("a" to listOf(date), "a[0]" to date)) shouldBe
                    mapOf("a" to listOf(listOf(date, date)))
            }

            it("puts the overflow map inside that index under a limit of 1") {
                decode(
                    linkedMapOf("a" to listOf(date), "a[0][x]" to "y"),
                    DecodeOptions(listLimit = 1),
                ) shouldBe mapOf("a" to listOf(mapOf("0" to date, "1" to mapOf("x" to "y"))))
            }
        }

        describe("a numeric root that is also written with brackets") {
            it("takes the plain integer key first, as JavaScript walks it") {
                val limit = DecodeOptions(listLimit = 2)

                decode("[0][2]=x&0=y", limit) shouldBe mapOf("0" to mapOf("0" to "y", "2" to "x"))
                decode("[0]=x&0=y") shouldBe mapOf("0" to listOf("y", "x"))
                decode("b=1&[0]=x&0=y") shouldBe mapOf("0" to listOf("y", "x"), "b" to "1")
                decode("[]=x&0=y") shouldBe mapOf("0" to listOf("y", "x"))
                decode("[1]=a&[0]=b&1=c&0=d") shouldBe
                    mapOf("0" to listOf("d", "b"), "1" to listOf("c", "a"))
                decode("x[0]=p&[10]=q&10=r&2=s&[2]=t") shouldBe
                    mapOf("2" to listOf("s", "t"), "10" to listOf("r", "q"), "x" to listOf("p"))
                decode("0[a]=x&0=y&00=z&[00]=w") shouldBe
                    mapOf("0" to listOf("y", mapOf("a" to "x")), "00" to listOf("z", "w"))
            }

            it("uses the JavaScript property boundary only for string input") {
                decode("[4294967294]=x&4294967294=y")["4294967294"] shouldBe listOf("y", "x")
                decode("[4294967295]=x&4294967295=y")["4294967295"] shouldBe listOf("x", "y")
                decode("[00]=x&00=y")["00"] shouldBe listOf("x", "y")
                decode("[]=a&[]=b&1=c") shouldBe mapOf("0" to "a", "1" to listOf("c", "b"))
                decode(linkedMapOf("[0]" to "x", "0" to "y"))["0"] shouldBe listOf("x", "y")
            }

            it("keeps the root an object when the first index exceeds the limit") {
                decode("[0]=x&[0][]=y&[1]=z", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("0" to mapOf("0" to "x", "1" to "y"), "1" to "z")
                decode("[2]=x&[0]=y&[0][k]=z", DecodeOptions(listLimit = 1)) shouldBe
                    mapOf("2" to "x", "0" to mapOf("0" to "y", "1" to mapOf("k" to "z")))
            }

            it("keeps the key order of input without such a collision") {
                decode("b=1&0=x&a[k]=v").keys.toList() shouldBe listOf("b", "0", "a")
            }
        }

        describe("the comma filter example from the hazard list") {
            it("encodes the replacement value") {
                val options =
                    EncodeOptions(
                        listFormat = ListFormat.COMMA,
                        filter =
                            io.github.techouse.qskotlin.models.FunctionFilter { _, value ->
                                if (value is String) "p q&r=s" else value
                            },
                    )

                encode(mapOf("a" to listOf("x", "y")), options) shouldBe "a=p%20q%26r%3Ds"
            }
        }
    })
