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
