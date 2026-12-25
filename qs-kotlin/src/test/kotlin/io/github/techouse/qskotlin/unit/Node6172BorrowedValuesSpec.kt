package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

/** Regression tests for the findings of the independent reviews of the 6.17.2 work. */
class Node6172BorrowedValuesSpec :
    DescribeSpec({
        describe("a decoder that returns a list for a comma value") {
            val value = listOf("x", "y", "z")
            val options = DecodeOptions(comma = true, listLimit = 2)

            it("applies the soft limit to the result") {
                decode("a=S", returning(value, options)) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z"))
                decode("a=1&a=S", returning(value, options)) shouldBe
                    mapOf("a" to mapOf("0" to "1", "1" to "x", "2" to "y", "3" to "z"))
            }

            it("applies the strict limit to the result") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode("a=S", returning(value, options.copy(throwOnLimitExceeded = true)))
                }
            }

            it("counts a []= group as one element") {
                for (strict in listOf(false, true)) {
                    decode(
                        "a[]=S",
                        returning(value, options.copy(throwOnLimitExceeded = strict)),
                    ) shouldBe mapOf("a" to listOf(value))
                }
            }
        }

        describe("a decoder that returns a one-shot iterable") {
            val expected = mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "4"))

            it("is read once when a duplicate takes a list past the limit") {
                val cursor = listOf("3", "4").iterator()
                val options = returning(Iterable { cursor }, DecodeOptions(listLimit = 2))

                decode("a=1&a=2&a=S", options) shouldBe expected
            }

            it("accepts a constrainOnce sequence") {
                val once = sequenceOf("3", "4").constrainOnce().asIterable()

                decode("a=1&a=2&a=S", returning(once, DecodeOptions(listLimit = 2))) shouldBe
                    expected
            }

            it("is read once when the list stays within the limit") {
                val once = sequenceOf("3", "4").constrainOnce().asIterable()

                decode("a=1&a=2&a=S", returning(once)) shouldBe
                    mapOf("a" to listOf("1", "2", "3", "4"))
            }
        }

        describe("a container the decoder got from an earlier decode") {
            val saved =
                listOf(
                    "a[21]=x",
                    "a[]=1&a[]=2&a[]=3&a[]=4&a[]=5&a[]=6&a[]=7&a[]=8&a[]=9&a[]=10&a[]=11" +
                        "&a[]=12&a[]=13&a[]=14&a[]=15&a[]=16&a[]=17&a[]=18&a[]=19&a[]=20&a[]=21",
                    "a[b]=c&a=d",
                    "a[b]=c&a=d&a[e]=f",
                    "a=d&a[b]=c",
                    "a[b]=c",
                    "a[]=b",
                )
            val followUps =
                listOf(
                    "a=S&a[0]=y",
                    "a=S&a[]=y",
                    "a=S&a=y",
                    "a=S&a[k]=y",
                    "a=S&a[30]=y",
                    "a=S&a=y&a=z",
                    "a[0]=y&a=S",
                    "a=S&a[0][0]=y",
                )

            it("is never written to") {
                val written = mutableListOf<String>()
                for (source in saved) {
                    for (followUp in followUps) {
                        val value = decode(source)["a"]
                        val before = snapshot(value)
                        decode(followUp, returning(value))
                        if (snapshot(value) != before) written.add("$source then $followUp")
                        // nor when it is nested inside what the decoder returns
                        for (wrapper in listOf(listOf(value), mapOf("k" to value))) {
                            val path = if (wrapper is List<*>) "0" else "k"
                            decode("a=S&a[$path][0]=y&a[$path][q]=y", returning(wrapper))
                            if (snapshot(value) != before) written.add("$source inside $path")
                        }
                    }
                }
                written shouldBe emptyList<String>()
            }

            it("still merges into a separate copy") {
                val value = decode("a[21]=x")["a"]
                val merged = decode("a=S&a[0]=y", returning(value))["a"]

                merged shouldNotBeSameInstanceAs value
                merged shouldBe mapOf("21" to "x", "0" to "y")
                value shouldBe mapOf("21" to "x")
            }
        }

        describe("a set the decoder returns") {
            it("is passed through when it holds a cyclic list") {
                val cyclic = mutableListOf<Any?>()
                cyclic.add(cyclic)
                val set = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                set.add(cyclic)

                decode("a=S", returning(set))["a"] shouldBeSameInstanceAs set
            }

            it("merges a cyclic member without structural hashing") {
                val cyclic = mutableListOf<Any?>()
                cyclic.add(cyclic)
                val set = Collections.newSetFromMap(IdentityHashMap<Any?, Boolean>())
                set.add(cyclic)
                val merged = decode("a=S&a[2][3]=x", returning(set))["a"] as Set<*>
                val member = merged.first() as List<*>
                member.first() shouldBeSameInstanceAs member
                merged.last() shouldBe listOf("x")
                set.single() shouldBeSameInstanceAs cyclic
            }

            it("holds no placeholder however deep the merge is") {
                val query = "a=S&a[3]" + "[k]".repeat(1_001) + "[2]=x"
                val result =
                    decode(query, returning(linkedSetOf("s"), DecodeOptions(depth = 1_006)))

                internalTypes(result) shouldBe emptyList<String>()
                var node: Any? = (result["a"] as Set<*>).last()
                repeat(1_001) { node = (node as Map<*, *>)["k"] }
                node shouldBe mutableListOf("x")
            }

            it("keeps positional Set merges free of padding on consecutive writes") {
                val member = mapOf("b" to listOf("s"))
                val set = setOf(member)
                val input =
                    linkedMapOf<String, Any?>(
                        "a" to set,
                        "a[0][b][4]" to "x",
                        "a[3][k][2]" to "y",
                        "a[4][k][2]" to "z",
                    )
                for (sparse in listOf(false, true)) {
                    val options = DecodeOptions(allowSparseLists = sparse)
                    val result = decode(input, options)
                    internalTypes(result) shouldBe emptyList<String>()
                    val members = result["a"] as Set<*>
                    members.size shouldBe 3
                    (members.first() as Map<*, *>)["b"] shouldBe
                        if (sparse) listOf("s", null, null, null, "x") else listOf("s", "x")
                    decode(
                        "a=S&a[0][b][4]=x&a[3][k][2]=y&a[4][k][2]=z",
                        returning(set, options),
                    ) shouldBe result
                    member["b"] shouldBe listOf("s")
                }
            }

            it("holds no placeholder when it comes from Map input") {
                val input = linkedMapOf<String, Any?>("a" to setOf("s"), "a[3][2]" to "x")

                val dense = decode(input)
                internalTypes(dense) shouldBe emptyList<String>()
                (dense["a"] as Set<*>).toList() shouldBe listOf("s", listOf("x"))

                val sparse = decode(input, DecodeOptions(allowSparseLists = true))
                internalTypes(sparse) shouldBe emptyList<String>()
                (sparse["a"] as Set<*>).toList() shouldBe listOf("s", listOf(null, null, "x"))
                (input["a"] as Set<*>).toList() shouldBe listOf("s")
            }
        }

        describe("borrowed containers compacted from a custom decoder (post-6.17.2)") {
            val queries = listOf("a=S", "a[b]=S", "a[b]=S&a[c]=2", "a=S&b[c]=2")

            it("compacts mutable, fixed-size, and unmodifiable lists without mutating them") {
                for (allowSparse in listOf(false, true)) {
                    val expected = if (allowSparse) listOf(null, "d", null) else listOf("d", null)
                    val base = DecodeOptions(allowSparseLists = allowSparse)

                    for (query in queries) {
                        val mutable = mutableListOf<Any?>(Undefined(), "d", null)
                        val fixed = listOf<Any?>(Undefined(), "d", null)
                        val unmodifiable =
                            Collections.unmodifiableList(listOf<Any?>(Undefined(), "d", null))

                        for (candidate in listOf(mutable, fixed, unmodifiable)) {
                            val res = decode(query, returning(candidate, base))
                            val actual =
                                if (query.startsWith("a[b]")) (res["a"] as Map<*, *>)["b"]
                                else res["a"]
                            actual shouldBe expected
                            actual shouldNotBeSameInstanceAs candidate
                            candidate.size shouldBe 3
                            candidate[0] shouldBeSameInstanceAs Undefined()
                            candidate[1] shouldBe "d"
                            candidate[2] shouldBe null
                        }
                    }
                }
            }

            it("compacts mutable and unmodifiable maps without mutating them") {
                for (query in queries) {
                    val mutable =
                        linkedMapOf<String, Any?>(
                            "drop" to Undefined(),
                            "keep" to "k",
                            "nil" to null,
                        )
                    val unmodifiable =
                        Collections.unmodifiableMap(
                            linkedMapOf<String, Any?>(
                                "drop" to Undefined(),
                                "keep" to "k",
                                "nil" to null,
                            ),
                        )

                    for (candidate in listOf(mutable, unmodifiable)) {
                        val res = decode(query, returning(candidate))
                        val actual =
                            if (query.startsWith("a[b]")) (res["a"] as Map<*, *>)["b"] else res["a"]
                        actual shouldBe mapOf("keep" to "k", "nil" to null)
                        actual shouldNotBeSameInstanceAs candidate
                        candidate.size shouldBe 3
                        candidate["drop"] shouldBeSameInstanceAs Undefined()
                    }
                }
            }

            it("drops a flat key whose decoded value is Undefined") {
                val options =
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "u") Undefined() else token
                        },
                    )

                decode("a=u&b=k", options) shouldBe mapOf("b" to "k")
            }

            it("preserves sibling maps when one decoder result is unmodifiable") {
                val kept = mutableListOf<Any?>(Undefined(), "keep")
                val holder = linkedMapOf<String, Any?>("list" to kept)
                val frozen =
                    Collections.unmodifiableMap(
                        mapOf(
                            "list" to Collections.unmodifiableList(listOf<Any?>(Undefined(), "y")),
                            "drop" to Undefined(),
                        ),
                    )
                val opts =
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            when {
                                kind != DecodeKind.VALUE -> token
                                token == "1" -> holder
                                else -> frozen
                            }
                        },
                    )

                val res = decode("a=1&b=2", opts)
                res shouldBe
                    mapOf(
                        "a" to mapOf("list" to listOf("keep")),
                        "b" to mapOf("list" to listOf("y")),
                    )
                kept.size shouldBe 2
                kept[0] shouldBeSameInstanceAs Undefined()
                holder["list"] shouldBeSameInstanceAs kept
            }

            it("preserves aliases, cycles, identity-map keys, and TreeMap comparators") {
                val cyclic = mutableListOf<Any?>(Undefined())
                cyclic.add(cyclic)
                val aliasRes = decode("a=S&b=S", returning(cyclic))
                val outA = aliasRes["a"] as List<*>
                outA shouldBeSameInstanceAs aliasRes["b"]
                outA shouldNotBeSameInstanceAs cyclic
                outA.size shouldBe 1
                outA[0] shouldBeSameInstanceAs outA
                cyclic.size shouldBe 2
                cyclic[0] shouldBeSameInstanceAs Undefined()

                val k1 = String("dup".toCharArray())
                val k2 = String("dup".toCharArray())
                val idMap = IdentityHashMap<Any?, Any?>()
                idMap[k1] = Undefined()
                idMap[k2] = "kept"
                val idRes = decode("a=S", returning(idMap))["a"] as Map<*, *>
                idRes shouldNotBeSameInstanceAs idMap
                idRes.size shouldBe 1
                idRes.values.single() shouldBe "kept"
                idMap.size shouldBe 2

                val cmp = Comparator<Any?> { x, y -> y.toString().compareTo(x.toString()) }
                val sorted = TreeMap<Any?, Any?>(cmp)
                sorted["a"] = "1"
                sorted["b"] = Undefined()
                sorted["c"] = "3"
                val sortedRes = decode("a=S", returning(sorted))["a"] as TreeMap<*, *>
                sortedRes.comparator() shouldBeSameInstanceAs cmp
                sortedRes.keys.toList() shouldBe listOf("c", "a")
                sorted.containsKey("b") shouldBe true
            }

            it("keeps non-plain holder objects untouched in both Map input and custom decoders") {
                class Holder(val list: MutableList<Any?>)

                val sparse = mutableListOf<Any?>("x", Undefined(), "y")
                val holder = Holder(sparse)

                val fromMap = decode(mapOf("a" to holder))
                fromMap["a"] shouldBeSameInstanceAs holder
                holder.list shouldBeSameInstanceAs sparse
                sparse.size shouldBe 3
                sparse[1] shouldBeSameInstanceAs Undefined()

                val fromDecoder = decode("a=S", returning(holder))
                fromDecoder["a"] shouldBeSameInstanceAs holder
                holder.list shouldBeSameInstanceAs sparse
                sparse.size shouldBe 3
                sparse[1] shouldBeSameInstanceAs Undefined()
            }
        }

        describe("shared Map and List aliases from custom decoders (Stage H2 contract)") {
            it("detaches clean flat Map and List results while preserving untouched Set identity") {
                val cleanMap = linkedMapOf<String, Any?>("k" to "v")
                val cleanList = mutableListOf<Any?>("one", "two")
                val cleanSet = linkedSetOf<Any?>("alpha", "beta")

                val mapRes = decode("a=S", returning(cleanMap))
                mapRes["a"] shouldBe mapOf("k" to "v")
                mapRes["a"] shouldNotBeSameInstanceAs cleanMap

                val listRes = decode("a=S", returning(cleanList))
                listRes["a"] shouldBe listOf("one", "two")
                listRes["a"] shouldNotBeSameInstanceAs cleanList

                val setRes = decode("a=S", returning(cleanSet))
                setRes["a"] shouldBeSameInstanceAs cleanSet
            }

            it(
                "preserves shared Map alias identity across tokens without mutating the caller map",
            ) {
                val sharedMap = linkedMapOf<String, Any?>("x" to "first")
                val res =
                    decode(
                        "a=S&b=S&a[x]=T",
                        DecodeOptions(
                            decoder = { token, _, kind ->
                                when {
                                    kind != DecodeKind.VALUE -> token
                                    token == "S" -> sharedMap
                                    else -> token
                                }
                            },
                        ),
                    )

                res["a"] shouldBe mapOf("x" to listOf("first", "T"))
                res["b"] shouldBe mapOf("x" to listOf("first", "T"))
                res["a"] shouldBeSameInstanceAs res["b"]
                res["a"] shouldNotBeSameInstanceAs sharedMap
                sharedMap shouldBe mapOf("x" to "first")

                val reversed =
                    decode(
                        "a[x]=T&a=S&b=S",
                        DecodeOptions(
                            decoder = { token, _, kind ->
                                when {
                                    kind != DecodeKind.VALUE -> token
                                    token == "S" -> sharedMap
                                    else -> token
                                }
                            },
                        ),
                    )
                reversed["a"] shouldBe mapOf("x" to listOf("T", "first"))
                reversed["b"] shouldBe mapOf("x" to "first")
                reversed["a"] shouldNotBeSameInstanceAs reversed["b"]
                reversed["b"] shouldNotBeSameInstanceAs sharedMap
                sharedMap shouldBe mapOf("x" to "first")
            }

            it(
                "preserves shared List alias identity across tokens without mutating the caller list",
            ) {
                val sharedList = mutableListOf<Any?>("first")
                val indexedRes =
                    decode(
                        "a=S&b=S&a[0]=T",
                        DecodeOptions(
                            decoder = { token, _, kind ->
                                when {
                                    kind != DecodeKind.VALUE -> token
                                    token == "S" -> sharedList
                                    else -> token
                                }
                            },
                        ),
                    )

                indexedRes["a"] shouldBe listOf("first", "T")
                indexedRes["b"] shouldBe listOf("first", "T")
                indexedRes["a"] shouldBeSameInstanceAs indexedRes["b"]
                indexedRes["a"] shouldNotBeSameInstanceAs sharedList
                sharedList shouldBe listOf("first")

                // Upstream 0ca5fa89 folds plain `a` and `a[]` into a new outer list before
                // CopyState runs, so `a` and `b` hold distinct outer lists while inner shared
                // references remain aliased and detached from the caller.
                val innerMap = mutableMapOf<String, Any?>("k" to "v")
                val sharedWithInner = mutableListOf<Any?>(innerMap)
                val appendRes =
                    decode(
                        "a=S&b=S&a[]=T",
                        DecodeOptions(
                            decoder = { token, _, kind ->
                                when {
                                    kind != DecodeKind.VALUE -> token
                                    token == "S" -> sharedWithInner
                                    else -> token
                                }
                            },
                        ),
                    )

                appendRes["a"] shouldBe listOf(mapOf("k" to "v"), "T")
                appendRes["b"] shouldBe listOf(mapOf("k" to "v"))
                appendRes["a"] shouldNotBeSameInstanceAs appendRes["b"]
                appendRes["a"] shouldNotBeSameInstanceAs sharedWithInner
                appendRes["b"] shouldNotBeSameInstanceAs sharedWithInner
                val aInner = (appendRes["a"] as List<*>)[0]
                val bInner = (appendRes["b"] as List<*>)[0]
                aInner shouldBeSameInstanceAs bInner
                aInner shouldNotBeSameInstanceAs innerMap
                sharedWithInner shouldBe listOf(mapOf("k" to "v"))
                innerMap shouldBe mapOf("k" to "v")

                val convertedToMap =
                    decode(
                        "a=S&b=S&a[x]=T",
                        DecodeOptions(
                            decoder = { token, _, kind ->
                                when {
                                    kind != DecodeKind.VALUE -> token
                                    token == "S" -> sharedList
                                    else -> token
                                }
                            },
                        ),
                    )
                convertedToMap["a"] shouldBe mapOf("0" to "first", "x" to "T")
                convertedToMap["b"] shouldBe listOf("first")
                convertedToMap["b"] shouldNotBeSameInstanceAs sharedList
                sharedList shouldBe listOf("first")
            }

            it("keeps a shared List alias when a wide gap moves it to sparse storage") {
                // Intentional divergence (README "Custom decoder container ownership"): Node writes
                // into the caller's list and compacts each key separately, so with
                // `decoder: v => v === 'S' ? s : v` and `arrayLimit: 100`, `a=S&b=S&a[40]=x` gives
                // `a` = ["first", "x"] (compacted) and `b` = the caller's list itself, now sparse
                // with length 41. Kotlin never mutates the caller's list; the detached copy keeps
                // the alias, so both keys hold the same compacted list.
                val holes = List(39) { null }
                for (query in listOf("a=S&b=S&a[40]=x", "a=S&a[40]=x&b=S")) {
                    for (allowSparse in listOf(false, true)) {
                        val sharedList = mutableListOf<Any?>("first")
                        val options = DecodeOptions(listLimit = 100, allowSparseLists = allowSparse)
                        val res = decode(query, returning(sharedList, options))

                        val expected =
                            if (allowSparse) listOf("first") + holes + "x" else listOf("first", "x")
                        res shouldBe mapOf("a" to expected, "b" to expected)
                        res["a"] shouldBeSameInstanceAs res["b"]
                        sharedList shouldBe listOf("first")
                    }
                }

                // Upstream 0ca5fa89 folds `b` and `b[]` into a fresh outer list before CopyState
                // runs, so `a` (indexed sparse promotion) and `b` (folded) stay distinct and clean.
                val sharedList = mutableListOf<Any?>("first")
                val res =
                    decode(
                        "a=S&b=S&a[40]=x&b[]=y",
                        returning(sharedList, DecodeOptions(listLimit = 100)),
                    )
                res shouldBe mapOf("a" to listOf("first", "x"), "b" to listOf("first", "y"))
                res["a"] shouldNotBeSameInstanceAs res["b"]
                res["a"] shouldNotBeSameInstanceAs sharedList
                res["b"] shouldNotBeSameInstanceAs sharedList
                sharedList shouldBe listOf("first")
            }
        }

        describe("one list under several keys of Map input") {
            it("merges the copy into itself after a wide gap moves it to sparse storage") {
                val holes = List(39) { null }
                for (allowSparse in listOf(false, true)) {
                    val list = mutableListOf<Any?>("p")
                    val options = DecodeOptions(listLimit = 100, allowSparseLists = allowSparse)

                    decode(
                        linkedMapOf("a" to list, "a[40]" to "x", "[a]" to list),
                        options,
                    ) shouldBe
                        mapOf(
                            "a" to
                                if (allowSparse) listOf("p") + holes + listOf("x", "p", "x")
                                else listOf("p", "x", "p", "x"),
                        )
                    list shouldBe listOf("p")
                }
            }

            it("gives a later [] key the widened copy") {
                val list = mutableListOf<Any?>("p")
                decode(
                    linkedMapOf("b" to list, "b[40]" to "x", "a[]" to list),
                    DecodeOptions(listLimit = 100),
                ) shouldBe mapOf("b" to listOf("p", "x"), "a" to listOf("p", "x"))
                list shouldBe listOf("p")
            }

            it("applies listLimit to the length of the widened copy under a [] key") {
                fun input(list: MutableList<Any?>) =
                    linkedMapOf("b" to list, "b[29]" to "x", "[b]" to list, "a[]" to list)

                val list = mutableListOf<Any?>("p")
                decode(input(list), DecodeOptions(listLimit = 30)) shouldBe
                    mapOf(
                        "b" to listOf("p", "x", "p", "x"),
                        "a" to mapOf("0" to "p", "29" to "x", "30" to "p", "31" to "x"),
                    )
                list shouldBe listOf("p")

                val error =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            input(mutableListOf("p")),
                            DecodeOptions(listLimit = 30, throwOnLimitExceeded = true),
                        )
                    }
                error.message shouldBe "List limit exceeded. Only 30 elements allowed in a list."
            }
        }
    })
