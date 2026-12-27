package io.github.techouse.qskotlin.unit

import com.sun.management.ThreadMXBean
import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.models.DecodeOptions
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory

/**
 * Structural guard against quadratic merging. It compares the bytes a decode allocates at two sizes
 * four times apart, which does not depend on the machine's speed: linear work allocates about 4
 * times as much, copying the accumulated result on every key about 16 times.
 *
 * Timings are measured separately with `./gradlew :comparison:run --args "scaling"`.
 */
class DecodeScalingSpec :
    FunSpec({
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        val options = DecodeOptions(parameterLimit = Int.MAX_VALUE, listLimit = 1_000_000)

        fun allocatedBy(block: () -> Unit): Long {
            @Suppress("DEPRECATION") val thread = Thread.currentThread().id
            val before = bean.getThreadAllocatedBytes(thread)
            block()
            return bean.getThreadAllocatedBytes(thread) - before
        }

        // Fastest of five runs: warm-up and interruptions only add time.
        fun cpuNanos(block: () -> Unit): Long =
            (1..5).minOf {
                val before = bean.currentThreadCpuTime
                block()
                bean.currentThreadCpuTime - before
            }

        fun query(n: Int, part: (Int) -> String): String =
            (0 until n).joinToString("&", transform = part)

        val workloads: Map<String, (Int) -> Any> =
            mapOf(
                "duplicate keys" to { n -> query(n) { "a=$it" } },
                "[] appends" to { n -> query(n) { "a[]=$it" } },
                "sequential indices" to { n -> query(n) { "a[$it]=$it" } },
                "reversed indices" to { n -> query(n) { "a[${n - 1 - it}]=$it" } },
                "sparse indices" to { n -> query(n) { "a[${it * 3}]=$it" } },
                "nested indices" to { n -> query(n) { "a[${it / 2}][${it % 2}]=$it" } },
                "mixed scalar and object keys" to
                    { n ->
                        query(n) { if (it % 2 == 0) "a=$it" else "a[k$it]=$it" }
                    },
                "indices after a named key" to { n -> "a[k]=v&" + query(n) { "a[$it]=$it" } },
                "growing inner indices" to { n -> query(n) { "a[${it / 2}][$it]=$it" } },
                "growing inner indices in Map input" to
                    { n ->
                        (0 until n).associate { "a[${it / 2}][$it]" to "$it" }
                    },
                "indexed Map input" to
                    { n ->
                        (0 until n).associate { "a[$it]" to "$it" }
                    },
                "prefilled structured rows with far sparse writes" to
                    { n ->
                        LinkedHashMap<String, Any?>(n * 2).apply {
                            repeat(n) { i ->
                                this["r$i"] = mutableListOf("old")
                                this["r$i[${4 * n}]"] = "new"
                            }
                        }
                    },
                "many folded plain and bracket pairs" to
                    { n ->
                        val parts = ArrayList<String>(n * 3)
                        repeat(n) { parts.add("k$it=0") }
                        repeat(n) { parts.add("k$it[]=1") }
                        repeat(n) { parts.add("k$it=2") }
                        parts.joinToString("&")
                    },
                "one hot folded plain and bracket pair" to
                    { n ->
                        query(n) { if (it % 2 == 0) "a=$it" else "a[]=$it" }
                    },
            )

        test("appending to a list made sparse by a far index costs what it holds") {
            // `b[]` reads the list `a` holds after the far index, and `b` then appends to it.
            fun input(gap: Int): Map<String, Any?> {
                val shared = listOf("old")
                return linkedMapOf("a" to shared, "a[$gap]" to "new", "b[]" to shared, "b" to "z")
            }
            val small = input(1_000)
            val large = input(500_000)
            repeat(3) { decode(small, options) }

            val smallBytes = allocatedBy { decode(small, options) }
            val largeBytes = allocatedBy { decode(large, options) }

            (largeBytes.toDouble() / smallBytes) shouldBeLessThan 4.0
            decode(large, options) shouldBe
                mapOf("a" to listOf("old", "new"), "b" to listOf("old", "new", "z"))
        }

        for ((name, input) in workloads) {
            test("decoding $name allocates linearly") {
                val small = input(2_000)
                val large = input(8_000)
                repeat(3) { decode(small, options) }

                val smallBytes = allocatedBy { decode(small, options) }
                val largeBytes = allocatedBy { decode(large, options) }

                (largeBytes.toDouble() / smallBytes) shouldBeLessThan 8.0
            }
        }

        test("decoding folded constant-size lazy iterables allocates linearly") {
            val lazyOptions =
                DecodeOptions(
                    parameterLimit = 20_000,
                    listLimit = 20_000,
                    decoder = { token, _, _ ->
                        if (token == "S") Iterable { listOf("x").iterator() } else token
                    },
                )
            for (prefix in listOf("b[]=b", "a[]=b")) {
                val small = prefix + "&a=S".repeat(2_000)
                val large = prefix + "&a=S".repeat(8_000)
                repeat(3) { decode(small, lazyOptions) }

                val smallBytes = allocatedBy { decode(small, lazyOptions) }
                val largeBytes = allocatedBy { decode(large, lazyOptions) }

                (largeBytes.toDouble() / smallBytes) shouldBeLessThan 8.0
            }
        }

        test("indexed keys still decode to their positions") {
            decode("a[2]=c&a[0]=a&a[1]=b", options) shouldBe mapOf("a" to listOf("a", "b", "c"))
            decode("a[2]=c", options) shouldBe mapOf("a" to listOf("c"))
            decode("a[2]=c", options.copy(allowSparseLists = true)) shouldBe
                mapOf("a" to listOf(null, null, "c"))
            decode("a[1][2]=x&a[1][0]=y", options.copy(allowSparseLists = true)) shouldBe
                mapOf("a" to listOf(null, listOf("y", null, "x")))
        }

        test("promoted structured lists preserve aliases, snapshots, cycles and limits") {
            val highLimit = DecodeOptions(listLimit = 5_000)

            // Threshold neighbors (16 dense, 17 promoted, 1500 far) across b[] and [b]
            for (idx in listOf(1, 16, 17, 1_500)) {
                for (key in listOf("b[]", "[b]")) {
                    val lScalar = mutableListOf("old")
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to lScalar,
                            "a[$idx]" to "new",
                            "b" to "base",
                            key to lScalar,
                        ),
                        highLimit,
                    ) shouldBe
                        mapOf("a" to listOf("old", "new"), "b" to listOf("base", "old", "new"))
                    lScalar shouldBe listOf("old")

                    val lList = mutableListOf("old")
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to lList,
                            "a[$idx]" to "new",
                            "b" to mutableListOf("base"),
                            key to lList,
                        ),
                        highLimit,
                    ) shouldBe
                        mapOf("a" to listOf("old", "new"), "b" to listOf("base", "old", "new"))
                    lList shouldBe listOf("old")

                    val lMap = mutableListOf("old")
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to lMap,
                            "a[$idx]" to "new",
                            "b" to linkedMapOf<String, Any?>("p" to "base"),
                            key to lMap,
                        ),
                        highLimit,
                    ) shouldBe
                        mapOf(
                            "a" to listOf("old", "new"),
                            "b" to mapOf("p" to "base", "0" to "old", "$idx" to "new"),
                        )
                    lMap shouldBe listOf("old")

                    val lSet = mutableListOf("old")
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to lSet,
                            "a[$idx]" to "new",
                            "b" to linkedSetOf<Any?>("base"),
                            key to lSet,
                        ),
                        highLimit,
                    ) shouldBe
                        mapOf(
                            "a" to listOf("old", "new"),
                            "b" to setOf("base", "old", "new"),
                        )
                    lSet shouldBe listOf("old")
                }
            }

            // b[] detaches a point-in-time snapshot; [b] without target keeps live alias
            val lSnap = mutableListOf("old")
            val snapRes =
                decode(
                    linkedMapOf<String, Any?>(
                        "a" to lSnap,
                        "a[1500]" to "new",
                        "b[]" to lSnap,
                        "a[1501]" to "later",
                    ),
                    highLimit,
                )
            snapRes shouldBe
                mapOf("a" to listOf("old", "new", "later"), "b" to listOf("old", "new"))
            (snapRes["a"] !== snapRes["b"]) shouldBe true
            lSnap shouldBe listOf("old")

            val lAlias = mutableListOf("old")
            val aliasRes =
                decode(
                    linkedMapOf<String, Any?>(
                        "a" to lAlias,
                        "a[1500]" to "new",
                        "[b]" to lAlias,
                        "a[1501]" to "later",
                    ),
                    highLimit,
                )
            aliasRes shouldBe
                mapOf(
                    "a" to listOf("old", "new", "later"),
                    "b" to listOf("old", "new", "later"),
                )
            (aliasRes["a"] === aliasRes["b"]) shouldBe true
            lAlias shouldBe listOf("old")

            // b[] enforces listLimit on promoted length (soft overflow and strict throw)
            val lSoft = mutableListOf("old")
            decode(
                linkedMapOf<String, Any?>(
                    "a" to lSoft,
                    "b" to mutableListOf<Any?>(),
                    "a[19]" to "x",
                    "a[]" to "z",
                    "b[]" to lSoft,
                ),
            ) shouldBe
                mapOf(
                    "a" to listOf("old", "x", "z"),
                    "b" to mapOf("0" to "old", "19" to "x", "20" to "z"),
                )
            lSoft shouldBe listOf("old")

            val lStrict = mutableListOf("old")
            runCatching {
                decode(
                    linkedMapOf<String, Any?>(
                        "a" to lStrict,
                        "b" to mutableListOf<Any?>(),
                        "a[19]" to "x",
                        "a[]" to "z",
                        "b[]" to lStrict,
                    ),
                    DecodeOptions(throwOnLimitExceeded = true),
                )
            }
                .exceptionOrNull()
                ?.let { it is IndexOutOfBoundsException } shouldBe true
            lStrict shouldBe listOf("old")

            // Self-merge and cyclic promoted aliases terminate cleanly
            for (key in listOf("[a]", "a[]")) {
                val lSelf = mutableListOf("old")
                decode(
                    linkedMapOf<String, Any?>(
                        "a" to lSelf,
                        "a[17]" to "new",
                        key to lSelf,
                    ),
                ) shouldBe mapOf("a" to listOf("old", "new", "old", "new"))
                lSelf shouldBe listOf("old")
            }

            val cyclic = mutableListOf<Any?>("old")
            cyclic.add(cyclic)
            val cycRes =
                decode(
                    linkedMapOf<String, Any?>(
                        "a" to cyclic,
                        "a[17]" to "new",
                        "[a]" to cyclic,
                    ),
                )
            val cycOut = cycRes["a"] as List<*>
            cycOut[0] shouldBe "old"
            (cycOut[1] === cycOut) shouldBe true
            cycOut.subList(2, cycOut.size) shouldBe listOf("new", "old", "new")

            val cycMap = linkedMapOf<String, Any?>()
            val cycHolder = mutableListOf<Any?>(cycMap)
            cycMap["0"] = cycHolder
            val cycMixed =
                decode(
                    linkedMapOf<String, Any?>(
                        "a" to cycHolder,
                        "b" to cycMap,
                        "a[17]" to "new",
                        "[b]" to cycHolder,
                    ),
                )
            (cycMixed["a"] as List<*>)[1] shouldBe "new"
            (cycMixed["b"] as Map<*, *>)["17"] shouldBe "new"

            // Stage C3 Low K3: extreme Int.MAX_VALUE limit does not throw ArithmeticException
            decode(
                "a=x&a[2147483646]=y",
                DecodeOptions(listLimit = Int.MAX_VALUE),
            ) shouldBe mapOf("a" to mapOf("0" to "x", "2147483647" to "y"))
            runCatching {
                decode(
                    "a=x&a[2147483646]=y",
                    DecodeOptions(listLimit = Int.MAX_VALUE, throwOnLimitExceeded = true),
                )
            }
                .exceptionOrNull()
                ?.let { it is IndexOutOfBoundsException } shouldBe true

            // Bracket snapshot c[] drops ConflictList state consistently across dense and promoted
            // indices
            for (idx in listOf(17, 18, 19)) {
                for (hard in listOf(false, true)) {
                    val s = decode("x[k]=q&x=v")["x"] as List<*>
                    val res =
                        decode(
                            linkedMapOf<String, Any?>(
                                "a" to s,
                                "a[$idx]" to "x",
                                "c[]" to s,
                                "c[k]" to "val",
                                "[c]" to "end",
                            ),
                            DecodeOptions(throwOnLimitExceeded = hard),
                        )
                    res["c"] shouldBe
                        listOf(
                            mapOf(
                                "0" to mapOf("k" to "q"),
                                "1" to "v",
                                "$idx" to "x",
                                "k" to "val",
                            ),
                            "end",
                        )
                    s shouldBe listOf(mapOf("k" to "q"), "v")
                }
            }

            // Merged Set members never leak internal helpers after later alias writes
            fun assertNoHelpers(value: Any?, seen: MutableSet<Any>) {
                if (value == null || value is String || value is Number || value is Boolean) return
                val name = value.javaClass.name
                name.contains("SparseList") shouldBe false
                name.contains("SingleSlotList") shouldBe false
                name.contains("Undefined") shouldBe false
                if (!seen.add(value)) return
                when (value) {
                    is Map<*, *> ->
                        value.forEach { (k, v) ->
                            assertNoHelpers(k, seen)
                            assertNoHelpers(v, seen)
                        }
                    is Iterable<*> -> value.forEach { assertNoHelpers(it, seen) }
                }
            }

            val setList = mutableListOf<Any?>("old")
            val setRes =
                decode(
                    linkedMapOf<String, Any?>(
                        "b" to linkedSetOf<Any?>("base"),
                        "b[1]" to setList,
                        "a" to setList,
                        "a[1][17]" to "x",
                        "a[k]" to "v",
                    ),
                    highLimit,
                )
            assertNoHelpers(
                setRes,
                java.util.Collections.newSetFromMap(java.util.IdentityHashMap()),
            )
            setRes["b"] shouldBe setOf("base", listOf("old", listOf("x")))
            setList shouldBe listOf("old")

            // Stage C3-R2 K4: promoted cyclic list in a MergedSet retains membership, removal,
            // and deduplication across both compact and sparse outputs.
            for (sparse in listOf(false, true)) {
                for (idx in listOf(1, 16, 17, 18, 19, 1500)) {
                    val cycSetList = mutableListOf<Any?>()
                    cycSetList.add(cycSetList)
                    val callerSet = linkedSetOf<Any?>("base")
                    val res =
                        decode(
                            linkedMapOf<String, Any?>(
                                "b" to callerSet,
                                "b[1]" to cycSetList,
                                "a" to cycSetList,
                                "a[$idx]" to "x",
                            ),
                            DecodeOptions(listLimit = 2000, allowSparseLists = sparse),
                        )
                    @Suppress("UNCHECKED_CAST") val b = res["b"] as MutableSet<Any?>
                    val m = b.filterIsInstance<List<*>>().single()
                    (m === res["a"]) shouldBe true
                    (m[0] === m) shouldBe true
                    m.last() shouldBe "x"
                    if (sparse) m.size shouldBe idx + 1 else m.size shouldBe 2
                    b.contains(m) shouldBe true
                    b.remove(m) shouldBe true
                    b.contains(m) shouldBe false
                    b.add(m) shouldBe true
                    b.add(m) shouldBe false
                    b.count { it === m } shouldBe 1
                    b.size shouldBe 2
                    cycSetList.size shouldBe 1
                    callerSet shouldBe setOf("base")
                }
            }

            // Stage C3-R2 K5 & K6: unrelated MergedSet traversal and merging promoted SparseList
            // rows into Sets must stay O(occupied) instead of scanning logical holes. A hole scan
            // need not allocate, so this compares the CPU time of a far index with that of a near
            // one. A slow machine slows both.
            run {
                val n = 200
                val farIdx = 1_000_000
                val farOpts = DecodeOptions(listLimit = farIdx + 10, parameterLimit = 4 * n + 10)

                fun k5Input(idx: Int): Map<String, Any?> {
                    val data = linkedMapOf<String, Any?>()
                    repeat(n) {
                        data["r$it"] = mutableListOf<Any?>("old")
                        data["r$it[$idx]"] = "new"
                    }
                    data["b"] = linkedSetOf<Any?>("base")
                    data["b[1]"] = "end"
                    return data
                }

                fun k6Input(idx: Int): Map<String, Any?> {
                    val data = linkedMapOf<String, Any?>()
                    repeat(n) {
                        val row = mutableListOf<Any?>("old", null)
                        data["r$it"] = row
                        data["r$it[$idx]"] = "new"
                        data["b$it"] = linkedSetOf<Any?>("base")
                        data["b$it[]"] = row
                    }
                    return data
                }

                for (input in listOf(::k5Input, ::k6Input)) {
                    val near = input(1_000)
                    val far = input(farIdx)
                    repeat(3) { decode(near, farOpts) }

                    val nearNanos = cpuNanos { decode(near, farOpts) }
                    val farNanos = cpuNanos { decode(far, farOpts) }

                    farNanos shouldBeLessThan 4 * nearNanos + 50_000_000L
                }

                val k5Res = decode(k5Input(farIdx), farOpts)
                k5Res["r0"] shouldBe listOf("old", "new")
                k5Res["b"] shouldBe setOf("base", "end")

                val k6Res = decode(k6Input(farIdx), farOpts)
                k6Res["r0"] shouldBe listOf("old", null, "new")
                (k6Res["b0"] as Set<*>).toList() shouldBe listOf("base", "old", null, "new")

                // Positional Map-in-Set merge also avoids scanning SparseList holes.
                val mapRow = mutableListOf<Any?>(linkedMapOf("x" to "1"))
                val posRes =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to mapRow,
                            "a[$farIdx]" to linkedMapOf("y" to "2"),
                            "b" to linkedSetOf<Any?>(linkedMapOf("k" to "0")),
                            "b[]" to mapRow,
                        ),
                        farOpts,
                    )
                posRes["b"] shouldBe
                    setOf(linkedMapOf("k" to "0", "x" to "1"), linkedMapOf("y" to "2"))
            }
        }
    })
