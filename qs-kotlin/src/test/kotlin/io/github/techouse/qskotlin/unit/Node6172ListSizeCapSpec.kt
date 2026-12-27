package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

/**
 * The `Int.MAX_VALUE` logical list size (README "Intentional JVM divergences"). Node keeps a
 * JavaScript array, which may be longer, and compacts it. Kotlin promotes the list to an overflow
 * map that keeps each defined entry at its list position, or throws with `throwOnLimitExceeded`.
 * Every index here is sparse, so no test allocates a large list.
 */
class Node6172ListSizeCapSpec :
    DescribeSpec({
        val max = Int.MAX_VALUE
        val last = "2147483646"
        val past = "2147483647"

        fun mapping(vararg values: Pair<String, Any?>, strict: Boolean = false): DecodeOptions {
            val byToken = mapOf(*values)
            return DecodeOptions(
                listLimit = max,
                throwOnLimitExceeded = strict,
                decoder =
                    Decoder { token, _, _ -> if (token in byToken) byToken[token] else token },
            )
        }

        fun limitMessage(limit: Int) =
            "List limit exceeded. Only $limit elements allowed in a list."

        describe("a list merged into a list that already holds the last index") {
            it("puts the colliding value past the cap and keeps the other values in place") {
                // README example: Node gives ["p", "x", "y"].
                decode("a[0]=p&a[$last]=x&a=L", mapping("L" to listOf("y"))) shouldBe
                    mapOf("a" to mapOf("0" to "p", last to "x", past to "y"))
                // Node 6.17.2 (decoder L -> ["y", "z", "w"], arrayLimit 2147483647):
                // ["p", "z", "w", "x", "y"]. Here "z" and "w" keep their free positions 1 and 2.
                decode("a[0]=p&a[$last]=x&a=L", mapping("L" to listOf("y", "z", "w"))) shouldBe
                    mapOf(
                        "a" to mapOf("0" to "p", last to "x", past to "y", "1" to "z", "2" to "w"),
                    )
            }

            it("skips a hole in the merged list after the promotion") {
                // Node 6.17.2 with L -> ["y", , "z"] (a hole at 1): ["p", "z", "x", "y"].
                decode(
                    "a[0]=p&a[$last]=x&a=L",
                    mapping("L" to listOf("y", Undefined(), "z")),
                ) shouldBe mapOf("a" to mapOf("0" to "p", last to "x", past to "y", "2" to "z"))
            }

            it("throws in strict mode") {
                // Node 6.17.2 does not throw: its limit check counts the 3 defined elements.
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode("a[0]=p&a[$last]=x&a=L", mapping("L" to listOf("y"), strict = true))
                    }
                error.message shouldBe limitMessage(max)
            }

            it("walks only the defined slots of a widened list alias") {
                // Node 6.17.2 widens its own copy of the input (copyInput), not the caller's list
                // (length stays 1): `b` = ["q", "y"] and `a` = ["p", "y", "x", "q"]. Kotlin also
                // leaves the caller's list alone, and "y" keeps its free position 40.
                val list = mutableListOf<Any?>("q")
                val input =
                    linkedMapOf(
                        "b" to list,
                        "b[40]" to "y",
                        "a[0]" to "p",
                        "a[$last]" to "x",
                        "[a]" to list,
                    )

                decode(input, DecodeOptions(listLimit = max)) shouldBe
                    mapOf(
                        "b" to listOf("q", "y"),
                        "a" to mapOf("0" to "p", last to "x", past to "q", "40" to "y"),
                    )
                list shouldBe listOf("q")
            }
        }

        describe("a value appended after the last index") {
            it("promotes the list") {
                // Node 6.17.2 (arrayLimit 2147483647): ["x", "y"], also in strict mode.
                decode("a[$last]=x&a=y", DecodeOptions(listLimit = max)) shouldBe
                    mapOf("a" to mapOf(last to "x", past to "y"))
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[$last]=x&a=y",
                            DecodeOptions(listLimit = max, throwOnLimitExceeded = true),
                        )
                    }
                error.message shouldBe limitMessage(max)
            }

            it("promotes a list that a smaller limit let reach the cap") {
                // README example: Node gives ["x", "y", "z"] with arrayLimit 2147483646.
                val limit = 2_147_483_646
                decode("a[2147483645]=x&a=y&[a]=z", DecodeOptions(listLimit = limit)) shouldBe
                    mapOf("a" to mapOf("2147483645" to "x", last to "y", past to "z"))
                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[2147483645]=x&a=y&[a]=z",
                            DecodeOptions(listLimit = limit, throwOnLimitExceeded = true),
                        )
                    }
                error.message shouldBe limitMessage(limit)
            }
        }

        describe("a value put before a widened list alias") {
            fun input(list: MutableList<Any?>, index: String) =
                linkedMapOf("b" to list, "b[$index]" to "x", "a" to "t", "[a]" to list)

            it("shifts the alias by one place below the cap") {
                // Node 6.17.2 (arrayLimit 100): {"b":["p","x"],"a":["t","p","x"]}.
                val list = mutableListOf<Any?>("p")
                decode(input(list, "40"), DecodeOptions(listLimit = 100)) shouldBe
                    mapOf("b" to listOf("p", "x"), "a" to listOf("t", "p", "x"))
                list shouldBe listOf("p")
            }

            it("promotes the shifted list when its last slot moves past the cap") {
                // Node 6.17.2: {"b":["p","x"],"a":["t","p","x"]}. Shifting "x" from index
                // 2147483646 needs a logical size of 2^31.
                val list = mutableListOf<Any?>("p")
                decode(input(list, last), DecodeOptions(listLimit = max)) shouldBe
                    mapOf(
                        "b" to listOf("p", "x"),
                        "a" to mapOf("0" to "t", "1" to "p", past to "x"),
                    )
                list shouldBe listOf("p")

                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            input(mutableListOf("p"), last),
                            DecodeOptions(listLimit = max, throwOnLimitExceeded = true),
                        )
                    }
                error.message shouldBe limitMessage(max)
            }
        }
    })
