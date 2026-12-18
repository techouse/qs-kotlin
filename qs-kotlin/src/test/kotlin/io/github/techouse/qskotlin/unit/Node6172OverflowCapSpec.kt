package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.models.DecodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

/** Regression tests for the findings of the independent reviews of the 6.17.2 work. */
class Node6172OverflowCapSpec :
    DescribeSpec({
        val cap = "9007199254740991"
        val past = "9007199254740992"

        describe("a list merged into an overflow map at the index cap") {
            it("appends a value at a taken index past the highest index") {
                decode("a[$cap]=x&a[0]=p&a[]=q") shouldBe
                    mapOf("a" to mapOf("0" to "p", cap to "x", past to "q"))
                decode("a[9007199254740990]=x&a[0]=p&a[]=q&a[]=r") shouldBe
                    mapOf(
                        "a" to mapOf("0" to "p", "1" to "r", "9007199254740990" to "x", cap to "q"),
                    )
            }

            it("keeps an appended key past the cap as an index for a later append") {
                // Node loses "q" here: 2^53 + 1 rounds to 2^53 in a JavaScript number, so "t"
                // overwrites it (the README's declared index-cap divergence).
                decode("a[$cap]=x&a[0]=p&a[]=q&a=t") shouldBe
                    mapOf(
                        "a" to
                            mapOf("0" to "p", cap to "x", past to "q", "9007199254740993" to "t"),
                    )
            }
        }

        describe("appending an overflow map with keys past the index cap") {
            it("keeps a generated key that moves onto another one") {
                val rhs = decode("a[$cap]=x&a=y")["a"]

                decode("a=s&a=S", returning(rhs)) shouldBe
                    mapOf("a" to mapOf("0" to "s", past to "x", "9007199254740993" to "y"))
                decode("a=s&a=S&a=t", returning(rhs)) shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "0" to "s",
                                past to "x",
                                "9007199254740993" to "y",
                                "9007199254740994" to "t",
                            ),
                    )
            }

            it("moves an index past an explicit key it would land on") {
                val rhs = decode("a[$cap]=x&a[$past]=kept")["a"]

                decode("a=s&a=S", returning(rhs)) shouldBe
                    mapOf("a" to mapOf("0" to "s", past to "kept", "9007199254740993" to "x"))
            }

            it("reserves explicit keys on both sides and advances the next append") {
                val rhs = decode("a[$cap]=x&a=y")["a"]
                val left = decode("a[0]=s&a[$past]=kept", DecodeOptions(listLimit = 0))["a"]
                val options =
                    DecodeOptions(
                        decoder = { token, _, _ ->
                            when (token) {
                                "L" -> left
                                "R" -> rhs
                                else -> token
                            }
                        },
                    )
                decode("a=L&a=R&a=t", options)["a"] shouldBe
                    mapOf(
                        "0" to "s",
                        past to "kept",
                        "9007199254740993" to "x",
                        "9007199254740994" to "y",
                        "9007199254740995" to "t",
                    )
            }

            it("keeps generated keys as indices when merged into another overflow object") {
                val rhs = decode("a[$cap]=x&a=y")["a"]
                val options = returning(rhs, DecodeOptions(listLimit = 2))

                decode("a[5]=q&a=S", options) shouldBe
                    mapOf("a" to mapOf("5" to "q", cap to "x", past to "y"))
                decode("a[0][]=q&a[1]=r&a=S", options) shouldBe
                    mapOf("a" to mapOf("0" to listOf("q"), "1" to "r", cap to "x", past to "y"))
            }

            it("merges generated keys as indices, so the result stays list-like") {
                val rhs = decode("a[$cap]=x&a=y")["a"]
                val options = returning(rhs, DecodeOptions(listLimit = 1))

                val merged = decode("a=1&a=2&a[]=S", options)["a"] as Map<*, *>
                merged[cap] shouldBe "x"
                merged[past] shouldBe "y"
                // a later `[]` value still goes after the highest index
                decode("a=1&a=2&a[]=S&a[]=z", options)["a"] shouldBe
                    merged + ("9007199254740993" to "z")
            }
        }
    })
