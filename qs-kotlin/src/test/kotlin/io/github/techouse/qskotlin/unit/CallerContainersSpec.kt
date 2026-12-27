package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.util.TreeMap
import java.util.TreeSet

/**
 * Containers a caller passes in Map input: Sets (a Kotlin extension; Node merges a `Set` as an
 * opaque value, so those cases have no Node counterpart), lists with holes, and `Undefined` values,
 * which stand for JavaScript `undefined`. Other expected values are Node qs 6.17.2 results.
 */
class CallerContainersSpec :
    DescribeSpec({
        describe("merging two Sets") {
            it("keeps one copy of members with equal content, whatever their collection class") {
                decode(
                    linkedMapOf(
                        "a" to setOf(mapOf("x" to 1)),
                        "[a]" to setOf(mapOf("x" to 1), "q"),
                    ),
                ) shouldBe mapOf("a" to setOf(mapOf("x" to 1), "q"))
                decode(
                    linkedMapOf(
                        "a" to setOf(TreeMap(mapOf("x" to 1)), "p"),
                        "[a]" to setOf(TreeMap(mapOf("x" to 1)), "q"),
                    ),
                ) shouldBe mapOf("a" to setOf(mapOf("x" to 1), "p", "q"))
                decode(
                    linkedMapOf(
                        "a" to setOf(TreeSet(listOf(1)), "p"),
                        "[a]" to setOf(TreeSet(listOf(1)), "q"),
                    ),
                ) shouldBe mapOf("a" to setOf(setOf(1), "p", "q"))
            }

            it("adds nothing for an indexed Undefined value") {
                decode(linkedMapOf("a" to setOf("p"), "a[3]" to Undefined())) shouldBe
                    mapOf("a" to setOf("p"))
            }

            it("passes on a merged Set from an earlier decode without rebuilding it") {
                val earlier = decode(linkedMapOf("a" to setOf("p"), "[a]" to setOf("q")))["a"]
                val later =
                    decode(linkedMapOf("s" to setOf("u"), "[s]" to setOf("v"), "t" to earlier))

                later shouldBe mapOf("s" to setOf("u", "v"), "t" to setOf("p", "q"))
                later["t"] shouldBeSameInstanceAs earlier
                earlier shouldBe setOf("p", "q")
            }
        }

        describe("a caller's list written past its end") {
            it("keeps a strided write past 16 elements at its index") {
                // {a: [v0..v15], 'a[17]': 'x'}: Node writes index 17 and compacts.
                val list = MutableList<Any?>(16) { "v$it" }
                decode(linkedMapOf("a" to list, "a[17]" to "x")) shouldBe mapOf("a" to list + "x")
                decode(
                    linkedMapOf("a" to list, "a[17]" to "x"),
                    DecodeOptions(allowSparseLists = true),
                ) shouldBe mapOf("a" to list + null + "x")
                list.size shouldBe 16
            }

            it("keeps the caller's holes as holes after a wide gap") {
                // {b: ['p', , 'q', ,], 'b[40]': 'x'}: Node gives ["p","q","x"]; with allowSparse
                // it keeps length 41 with indices 0, 2 and 40. Kotlin writes each hole as null.
                val list = mutableListOf<Any?>("p", Undefined(), "q", Undefined())
                val input = linkedMapOf("b" to list, "b[40]" to "x")

                decode(input, DecodeOptions(listLimit = 100)) shouldBe
                    mapOf("b" to listOf("p", "q", "x"))
                decode(input, DecodeOptions(listLimit = 100, allowSparseLists = true)) shouldBe
                    mapOf("b" to listOf("p", null, "q") + List(37) { null } + "x")
                list.size shouldBe 4
            }
        }

        describe("an Undefined value at a list index") {
            it("reserves its index but adds no element") {
                // {'a[5]': undefined, 'a[1]': 'x'}: Node gives ["x"], and with allowSparse an
                // array of length 6 that holds "x" at index 1.
                val input = linkedMapOf("a[5]" to Undefined(), "a[1]" to "x")
                decode(input) shouldBe mapOf("a" to listOf("x"))
                decode(input, DecodeOptions(allowSparseLists = true)) shouldBe
                    mapOf("a" to listOf(null, "x", null, null, null, null))
            }

            it("does not count towards the list limit") {
                // {'a[5]': undefined, '[a]': 'x'} with arrayLimit 6: ["x"], also in strict mode.
                val input = linkedMapOf("a[5]" to Undefined(), "[a]" to "x")
                decode(input, DecodeOptions(listLimit = 6)) shouldBe mapOf("a" to listOf("x"))
                decode(input, DecodeOptions(listLimit = 6, throwOnLimitExceeded = true)) shouldBe
                    mapOf("a" to listOf("x"))
            }
        }

        describe("a map a decoder returns that can be read only once") {
            it("keeps what that reading gives, wherever the query puts it") {
                val entries = mapOf("x" to "1", "y" to "2")
                fun decoded(query: String): Map<String, Any?> {
                    val once = ReadOnceMap(entries)
                    return decode(
                        query,
                        DecodeOptions(
                            decoder = { value, _, kind ->
                                if (kind != DecodeKind.KEY && value == "O") once else value
                            },
                        ),
                    )
                }

                decoded("o=O") shouldBe mapOf("o" to entries)
                decoded("o[k]=O") shouldBe mapOf("o" to mapOf("k" to entries))
                decoded("o=O&o=z") shouldBe mapOf("o" to listOf(entries, "z"))
                decoded("o=O&p=O") shouldBe mapOf("o" to entries, "p" to entries)
            }
        }

        describe("an empty key inside nested maps") {
            it("combines like any other key") {
                // {a: {'': 1}, '[a]': {'': 2}}: Node gives {"a":{"":[1,2]}}.
                decode(linkedMapOf("a" to mapOf("" to 1), "[a]" to mapOf("" to 2))) shouldBe
                    mapOf("a" to mapOf("" to listOf(1, 2)))
            }
        }
    })

private class ReadOnceMap(private val data: Map<String, Any?>) : AbstractMap<String, Any?>() {
    private var read = false

    override val entries: Set<Map.Entry<String, Any?>> =
        object : AbstractSet<Map.Entry<String, Any?>>() {
            override val size: Int = data.size

            override fun iterator(): Iterator<Map.Entry<String, Any?>> =
                if (read) emptyList<Map.Entry<String, Any?>>().iterator()
                else data.entries.iterator().also { read = true }
        }
}
