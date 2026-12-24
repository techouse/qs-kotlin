package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.models.DecodeOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs

/** A container the decoder returns for several tokens is copied once per decode. */
class DecodeSharedContainerSpec :
    DescribeSpec({
        describe("a comma group that a repeated key appends to") {
            val containers: Map<String, () -> Any> =
                mapOf(
                    "map" to { mutableMapOf("k" to "v") },
                    "list" to { mutableListOf("v") },
                    "overflow map" to { overflowMap("x=p&x=q") },
                )
            val queries =
                listOf(
                    "a=S,S&b=S&a=t",
                    "a=S,S&b=S&a[]=t",
                    "b=S&a=S,S&a=t",
                    "a=S,S&a=t&b=S",
                    "a=S,S&a=t&a=u&b=S",
                )

            for ((kind, make) in containers) {
                for (query in queries) {
                    it("holds the one copy of a $kind for $query") {
                        val shared = make()

                        val result = decode(query, sharing(shared))

                        val a = result["a"] as Map<*, *>
                        a["2"] shouldBe "t"
                        a["0"] shouldBeSameInstanceAs result["b"]
                        a["1"] shouldBeSameInstanceAs result["b"]
                        result["b"] shouldNotBeSameInstanceAs shared
                        result["b"] shouldBe shared
                        shared shouldBe make()
                    }
                }
            }

            it("shares one copy between two groups") {
                val shared = mutableMapOf("k" to "v")

                val result = decode("a=S,S&c=S,S&a=t&c=u&b=S", sharing(shared))

                val a = result["a"] as Map<*, *>
                val c = result["c"] as Map<*, *>
                listOf(a["0"], a["1"], c["0"], c["1"]).forEach {
                    it shouldBeSameInstanceAs result["b"]
                }
            }

            it("shows a later merge into one place in all of them") {
                val shared = mutableMapOf("k" to "v")

                val result = decode("a=S,S&a=t&b=S&b[new]=z", sharing(shared))

                val a = result["a"] as Map<*, *>
                a["0"] shouldBe mapOf("k" to "v", "new" to "z")
                a["1"] shouldBeSameInstanceAs a["0"]
                shared shouldBe mapOf("k" to "v")
            }

            it("keeps a cycle and a nested alias inside the one copy") {
                val inner = mutableListOf("v")
                val shared = mutableMapOf<String, Any?>("inner" to inner)
                shared["self"] = shared

                val result =
                    decode(
                        "a=S,S&a=t&b=S&c=I",
                        DecodeOptions(
                            comma = true,
                            listLimit = 1,
                            decoder = { value, _, _ ->
                                when (value) {
                                    "S" -> shared
                                    "I" -> inner
                                    else -> value
                                }
                            },
                        ),
                    )

                val a = result["a"] as Map<*, *>
                val b = result["b"] as Map<*, *>
                a["0"] shouldBeSameInstanceAs b
                b["self"] shouldBeSameInstanceAs b
                b["inner"] shouldBeSameInstanceAs result["c"]
                b["inner"] shouldNotBeSameInstanceAs inner
                shared.keys shouldHaveSize 2
                shared["self"] shouldBeSameInstanceAs shared
                shared["inner"] shouldBeSameInstanceAs inner
            }

            it("starts from a fresh copy in every decode") {
                val shared = mutableMapOf("k" to "v")
                val options = sharing(shared)

                val first = decode("a=S,S&a=t&b=S", options)
                @Suppress("UNCHECKED_CAST")
                (first["b"] as MutableMap<String, Any?>)["written"] = "later"
                val second = decode("a=S,S&a=t&b=S", options)

                second["b"] shouldBe mapOf("k" to "v")
                shared shouldBe mapOf("k" to "v")
            }
        }

        // The merge makes a map, and a later token merges into it through another place.
        describe("a map that a merge made") {
            val pool = mapOf("S" to mapOf("k" to "v"), "T" to listOf("v"))

            fun options(listLimit: Int) =
                DecodeOptions(
                    comma = true,
                    listLimit = listLimit,
                    decoder = { value, _, kind ->
                        pool[value].takeIf { kind != DecodeKind.KEY } ?: value
                    },
                )

            it("stays one map in every place that holds it") {
                val result = decode("a[]=S&a[0]=S&a=S&a[k]=T", options(0))

                val a = result["a"] as Map<*, *>
                val first = a["0"] as Map<*, *>
                a["k"] shouldBeSameInstanceAs first["k"]
                (first["k"] as Map<*, *>).values.toList() shouldBe listOf("v", "v", "v")
            }

            it("keeps all of its entries, so the merge limit is what ends a growing one") {
                val query = "a=S,S&a[0][]=S,S,S&a[0][k]=y,S&a[1]=S,z,S&a[0]=S,y"

                shouldThrow<IndexOutOfBoundsException> { decode(query, options(3)) }
            }
        }

        describe("an overflow map from an earlier decode that a repeated key appends to") {
            it("copies the containers inside it once") {
                for (query in listOf("a=S&b=S&a=t", "a=S&b=S&a[]=t", "b=S&a=S&a=t")) {
                    val saved = overflowMap("x[21][k]=v")

                    val result = decode(query, sharing(saved))

                    val a = result["a"] as Map<*, *>
                    val b = result["b"] as Map<*, *>
                    a["21"] shouldBeSameInstanceAs b["21"]
                    // The appended value belongs to `a` alone, and the caller's map is unchanged.
                    a["22"] shouldBe "t"
                    b.keys shouldBe setOf("21")
                    saved shouldBe mapOf("21" to mapOf("k" to "v"))
                }
            }
        }
    })

private fun overflowMap(query: String): Any = decode(query, DecodeOptions(listLimit = 1))["x"]!!

private fun sharing(shared: Any): DecodeOptions =
    DecodeOptions(
        comma = true,
        listLimit = 1,
        decoder = { value: String?, _, kind: DecodeKind? ->
            if (kind != DecodeKind.KEY && value == "S") shared else value
        },
    )
