package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

/** Regression tests for the findings of the independent reviews of the 6.17.2 work. */
class Node6172CommaCycleSpec :
    DescribeSpec({
        describe("comma stringify of cyclic or very deep nested values") {
            val comma = EncodeOptions(listFormat = ListFormat.COMMA, encode = false)

            it("renders a two-list cycle instead of overflowing the stack") {
                val a = mutableListOf<Any?>("a")
                val b = mutableListOf<Any?>("b")
                a.add(b)
                b.add(a)

                encode(mapOf("a" to listOf(a, "z")), comma) shouldBe
                    "a=[a, [b, (this Collection)]],z"
                encode(mapOf("a" to listOf(a, "z")), comma.copy(depth = 1)) shouldBe
                    "a=[a, [b, (this Collection)]],z"
                encode(mapOf("a" to listOf(a, "z")), EncodeOptions(listFormat = ListFormat.COMMA))
                    .startsWith("a=%5Ba%2C%20%5Bb%2C%20") shouldBe true
            }

            it("renders a cycle through a map") {
                val map = linkedMapOf<String, Any?>()
                val list = mutableListOf<Any?>(map)
                map["k"] = list

                encode(mapOf("a" to listOf(list, "z")), comma) shouldBe
                    "a=[{k=(this Collection)}],z"
            }

            it("renders a very deep list") {
                var deep: Any = "x"
                repeat(50_000) { deep = listOf(deep) }

                encode(mapOf("a" to listOf(deep)), comma) shouldBe
                    "a=" + "[".repeat(50_000) + "x" + "]".repeat(50_000)
            }

            it("keeps the Kotlin text of an ordinary nested value") {
                encode(
                    mapOf("a" to listOf(listOf("x", listOf(mapOf("b" to 1))), 1..3)),
                    comma,
                ) shouldBe "a=[x, [{b=1}]],1..3"
            }
        }
    })
