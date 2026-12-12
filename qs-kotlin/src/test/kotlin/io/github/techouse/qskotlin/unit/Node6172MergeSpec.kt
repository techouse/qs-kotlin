package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.models.DecodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

/**
 * Regression tests for the Node `qs` `6.17.2` merge fixes. Expected values were produced by running
 * `qs@6.17.2` itself.
 */
class Node6172MergeSpec :
    DescribeSpec({
        fun overflow(vararg values: Any?): Map<String, Any?> =
            values.withIndex().associate { (i, v) -> i.toString() to v }

        describe("lists that overflowed listLimit") {
            it("appends later [] values to the overflow object (#670)") {
                val limit2 = DecodeOptions(listLimit = 2)
                decode("a[]=1&a[]=2&a[]=3&a[]=4", limit2) shouldBe
                    mapOf("a" to overflow("1", "2", "3", "4"))
                decode("a[]=1&a[]=2&a[]=3&a[]=4&a[]=5", limit2) shouldBe
                    mapOf("a" to overflow("1", "2", "3", "4", "5"))
                decode("a[0]=x&a[1]=y&a[]=z", DecodeOptions(listLimit = 1)) shouldBe
                    mapOf("a" to overflow("x", "y", "z"))
            }

            it("keeps an index past the limit when a plain value comes first or later") {
                val limit1 = DecodeOptions(listLimit = 1)
                decode("a[2]=x&a=y", limit1) shouldBe mapOf("a" to mapOf("2" to "x", "3" to "y"))
                decode("a[20]=b&a=") shouldBe mapOf("a" to mapOf("20" to "b", "21" to ""))
                decode("a=y&a[2147483647]=x") shouldBe
                    mapOf("a" to mapOf("0" to "y", "2147483647" to "x"))
                decode("a[2]=x&a=y", DecodeOptions(listLimit = 5)) shouldBe
                    mapOf("a" to listOf("x", "y"))
            }

            it("flattens an oversized comma group appended to an existing value") {
                val comma = DecodeOptions(comma = true, listLimit = 1)
                decode("a=x,y&a=z,w", comma) shouldBe mapOf("a" to overflow("x", "y", "z", "w"))
                decode("a=x&a=y,z", comma) shouldBe mapOf("a" to overflow("x", "y", "z"))
                decode("a[]=x,y&a[]=z,w", comma) shouldBe
                    mapOf("a" to overflow(listOf("x", "y"), listOf("z", "w")))
            }

            it("turns an oversized comma-split value of object input into an overflow object") {
                decode(mapOf("a" to "x,y,z"), DecodeOptions(comma = true, listLimit = 1)) shouldBe
                    mapOf("a" to overflow("x", "y", "z"))
                decode(
                    linkedMapOf("a" to listOf("p"), "[a]" to "x,y,z"),
                    DecodeOptions(comma = true, listLimit = 2),
                ) shouldBe mapOf("a" to overflow("p", "x", "y", "z"))
            }

            it("counts occupied elements, not the length, of a sparse list") {
                decode(
                    "a=s&a[1]=x",
                    DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to listOf("s", "x"))
                decode("a[1]=x&a=y&a[]=z", DecodeOptions(listLimit = 3)) shouldBe
                    mapOf("a" to listOf("z", "x", "y"))
            }
        }

        describe("strictMerge conflicts") {
            it("appends later conflicts to one that starts with the primitive") {
                val expected =
                    mapOf(
                        "a" to mapOf("0" to "p", "1" to mapOf("z" to "o"), "2" to "r", "y" to "q"),
                    )
                decode("a=p&a[z]=o&a[y]=q&[a]=r", DecodeOptions(listLimit = 2)) shouldBe expected
                decode("a=p&a[z]=o&a[y]=q&[a]=r") shouldBe expected
            }

            it("keeps the object-first order") {
                decode("a[z]=o&a=p&a[y]=q&[a]=r") shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "0" to mapOf("z" to "o"),
                                "1" to "p",
                                "2" to "r",
                                "y" to "q",
                            ),
                    )
            }
        }

        describe("falsy values are real values") {
            it("keeps a falsy value that collides with an object (#651)") {
                decode(linkedMapOf("a" to mapOf("b" to "c"), "[a]" to 0)) shouldBe
                    mapOf("a" to listOf(mapOf("b" to "c"), 0))
                decode(linkedMapOf("a" to mapOf("b" to "c"), "[a]" to false)) shouldBe
                    mapOf("a" to listOf(mapOf("b" to "c"), false))
                decode(linkedMapOf("a" to mapOf("b" to "c"), "[a]" to "")) shouldBe
                    mapOf("a" to listOf(mapOf("b" to "c"), ""))
                decode("a=0&a[b]=c") shouldBe mapOf("a" to listOf("0", mapOf("b" to "c")))
                decode("a[b]=c&a=") shouldBe mapOf("a" to listOf(mapOf("b" to "c"), ""))
            }

            it("keeps a null that merges into an existing value") {
                decode(linkedMapOf("a" to "keep", "[a]" to null)) shouldBe
                    mapOf("a" to listOf("keep", null))
            }
        }

        describe("bare brackets") {
            it("always combines a [] key with no =") {
                decode("a[]") shouldBe mapOf("a" to listOf(""))
                decode("a[]&a[]=1") shouldBe mapOf("a" to listOf("", "1"))
            }
        }

        describe("object input") {
            val instant = java.time.Instant.EPOCH

            it("keeps an opaque built-in object as a value next to a bracket key (item 19)") {
                decode(linkedMapOf("a" to instant, "a[b]" to "c")) shouldBe
                    mapOf("a" to listOf(instant, mapOf("b" to "c")))
                decode(linkedMapOf("a[b]" to "c", "a" to instant)) shouldBe
                    mapOf("a" to listOf(mapOf("b" to "c"), instant))
                decode(linkedMapOf("a" to "x", "[a]" to instant)) shouldBe
                    mapOf("a" to listOf("x", instant))
                decode(linkedMapOf("a" to mapOf("b" to 1), "[a]" to instant)) shouldBe
                    mapOf("a" to listOf(mapOf("b" to 1), instant))
                decode(
                    linkedMapOf("a" to instant, "a[b]" to "c"),
                    DecodeOptions(strictMerge = false),
                ) shouldBe mapOf("a" to listOf(instant, mapOf("b" to "c")))
            }

            it("merges cyclic values without recursing forever (item 20)") {
                val cyclic = linkedMapOf<String, Any?>("x" to "1")
                cyclic["self"] = cyclic
                val result = decode(linkedMapOf("a" to cyclic, "a[y]" to "2"))
                val a = result["a"] as Map<*, *>
                a["x"] shouldBe "1"
                a["y"] shouldBe "2"
                (a["self"] === a) shouldBe true
                (cyclic.containsKey("y")) shouldBe false
            }

            it("ignores an empty key of Map input") {
                decode(linkedMapOf("" to "y")) shouldBe emptyMap()
                decode(linkedMapOf("a" to "b", "" to "y")) shouldBe mapOf("a" to "b")
                decode(linkedMapOf("" to null, "a" to "b")) shouldBe mapOf("a" to "b")
            }

            it("appends at index 0 after an empty list past a negative limit") {
                val options = DecodeOptions(listLimit = -1, strictMerge = false)
                decode(linkedMapOf("a[]" to emptyList<Any>(), "a" to "x"), options) shouldBe
                    mapOf("a" to mapOf("0" to "x"))
                decode(linkedMapOf("a[][]" to emptyList<Any>()), options) shouldBe
                    mapOf("a" to emptyMap<String, Any>())
            }
        }
    })
