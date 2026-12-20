package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.models.DecodeOptions
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe

/** Regression tests for the findings of the independent reviews of the 6.17.2 work. */
class Node6172SparseGapSpec :
    DescribeSpec({
        describe("indices with large gaps") {
            val wide = DecodeOptions(listLimit = 1_000_000, parameterLimit = Int.MAX_VALUE)

            it("decodes them into the same compact and sparse lists") {
                decode("a[900000]=c&a[5]=a&a[70000]=b", wide) shouldBe
                    mapOf("a" to listOf("a", "b", "c"))
                val sparse =
                    decode("a[40]=b&a[2]=a&a[41]=c", wide.copy(allowSparseLists = true))["a"]
                        as List<*>
                sparse.size shouldBe 42
                sparse.filterNotNull() shouldBe listOf("a", "b", "c")
                sparse[40] shouldBe "b"
            }

            it("merges, appends and counts past them") {
                decode("a[50]=b&a=z&a[50]=c&a[]=d", wide) shouldBe
                    mapOf("a" to listOf("d", listOf("b", "c"), "z"))
                decode("a[50][x]=1&a[50][y]=2&a[90][x]=3", wide) shouldBe
                    mapOf("a" to listOf(mapOf("x" to "1", "y" to "2"), mapOf("x" to "3")))
                decode("a[50]=b&a[k]=v", wide) shouldBe mapOf("a" to mapOf("50" to "b", "k" to "v"))
                decode("a[k]=v&a[50]=b", wide) shouldBe mapOf("a" to mapOf("k" to "v", "50" to "b"))
                decode("a=x&a[50]=b", wide) shouldBe mapOf("a" to listOf("x", "b"))
                decode("a[][50]=b&a[][60]=c", wide) shouldBe mapOf("a" to listOf("b", "c"))
                internalTypes(decode("a[99999]=b&a[5][70000]=c", wide)) shouldBe emptyList<String>()
            }

            it("keeps explicit nulls and emits growable lists") {
                val result =
                    decode(
                        "a[900000]&a[3]=first&a[6000]=middle",
                        wide.copy(strictNullHandling = true),
                    )
                @Suppress("UNCHECKED_CAST") val list = result["a"] as MutableList<Any?>
                list.add("last")
                list.removeAt(0)
                list shouldBe listOf("middle", null, "last")
                decode("a[50]=b&a[70]=c&a[k]=v", wide) shouldBe
                    mapOf("a" to mapOf("50" to "b", "70" to "c", "k" to "v"))
            }

            it("writes past a gap into a list built from an object and a plain value") {
                val options = DecodeOptions(listLimit = 100)
                decode("x[k]=q&x=v&x[40]=w", options) shouldBe
                    mapOf("x" to listOf(mapOf("k" to "q"), "v", "w"))
                decode("x[k]=q&x=v&x[40]=w", options.copy(allowSparseLists = true)) shouldBe
                    mapOf("x" to listOf(mapOf("k" to "q"), "v") + List(38) { null } + "w")
            }

            it("counts occupied positions and preserves indices on overflow") {
                val options = wide.copy(listLimit = 100)
                decode("a[1]=b&a[0]=c&a=d", wide.copy(listLimit = 2)) shouldBe
                    mapOf("a" to mapOf("0" to "c", "1" to "b", "2" to "d"))

                decode("a[50]=b&a[90]=c&a=d", options) shouldBe mapOf("a" to listOf("b", "c", "d"))
                decode("a[99]=b&a[98]=c&a=d", options.copy(listLimit = 100)) shouldBe
                    mapOf("a" to listOf("c", "b", "d"))
            }
        }
    })
