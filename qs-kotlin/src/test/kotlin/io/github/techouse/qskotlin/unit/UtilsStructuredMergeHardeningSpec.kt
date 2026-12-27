package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

class UtilsStructuredMergeHardeningSpec :
    FunSpec({
        context("qs v6.17.1 structured merge and hostile comparator hardening") {
            test("structured-input merges preserve shared references and self-cycles") {
                val shared = linkedMapOf<String, Any?>("k" to "1")
                val inputShared =
                    linkedMapOf<String, Any?>("a" to shared, "b" to shared, "a[extra]" to "y")
                val outShared = decode(inputShared)
                (outShared["a"] === outShared["b"]) shouldBe true
                (outShared["b"] as Map<*, *>)["extra"] shouldBe "y"
                shared.containsKey("extra") shouldBe false

                val cyclic = linkedMapOf<String, Any?>("k" to "1")
                cyclic["self"] = cyclic
                val outCyclic = decode(linkedMapOf<String, Any?>("a" to cyclic, "a[extra]" to "y"))
                val aCyclic = outCyclic["a"] as Map<*, *>
                (aCyclic["self"] === aCyclic) shouldBe true
                (aCyclic["self"] as Map<*, *>)["extra"] shouldBe "y"
                cyclic.containsKey("extra") shouldBe false

                val sharedLegacy = linkedMapOf<String, Any?>("k" to "1")
                val outLegacy =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to sharedLegacy,
                            "b" to sharedLegacy,
                            "[a]" to "flag",
                        ),
                        DecodeOptions(strictMerge = false),
                    )
                (outLegacy["a"] === outLegacy["b"]) shouldBe true
                (outLegacy["b"] as Map<*, *>)["flag"] shouldBe true
                sharedLegacy.containsKey("flag") shouldBe false

                // Self-merge on the same copied map must not throw ConcurrentModificationException
                val selfTarget = linkedMapOf<String, Any?>("k" to "1")
                val outSelf =
                    decode(linkedMapOf<String, Any?>("a" to selfTarget, "[a]" to selfTarget))
                outSelf["a"] shouldBe mapOf("k" to listOf("1", "1"))
                selfTarget shouldBe mapOf("k" to "1")

                // Outer non-reused map iterating a shared LinkedHashMap whose descendant mutates
                // that same copied map in place must not throw ConcurrentModificationException.
                val aliased =
                    linkedMapOf<String, Any?>(
                        "p" to linkedMapOf<String, Any?>("extra" to "1"),
                        "q" to "2",
                    )
                val outAliased =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to mapOf("p" to aliased),
                            "[a]" to aliased,
                        ),
                    )
                val outA = outAliased["a"] as Map<*, *>
                outA["q"] shouldBe "2"
                (outA["p"] as Map<*, *>)["extra"] shouldBe "1"
                aliased.containsKey("extra") shouldBe false

                // Shared TreeMap that widens preserves aliases and self-cycles without mutating
                // caller input.
                val bigNumCmp =
                    Comparator<Any?> { a, b ->
                        val sa = a.toString()
                        val sb = b.toString()
                        val na = sa.toBigIntegerOrNull()
                        val nb = sb.toBigIntegerOrNull()
                        if (na != null && nb != null) na.compareTo(nb) else sa.compareTo(sb)
                    }
                val ov = decode("a[9007199254740991]=x&a=y")["a"].shouldBeInstanceOf<Map<*, *>>()
                val sharedTree =
                    TreeMap<Any?, Any?>(bigNumCmp).apply { put("09007199254740992", "explicit") }
                sharedTree["self"] = sharedTree
                val outSharedTree =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to sharedTree,
                            "b" to sharedTree,
                            "[a]" to ov,
                        ),
                    )
                val widenedA = outSharedTree["a"].shouldBeInstanceOf<Utils.OverflowMap>()
                (widenedA === outSharedTree["b"]) shouldBe true
                (widenedA === widenedA["self"]) shouldBe true
                widenedA["09007199254740992"] shouldBe "explicit"
                widenedA["9007199254740991"] shouldBe "x"
                widenedA["9007199254740992"] shouldBe "y"
                sharedTree.size shouldBe 2

                // Standard LinkedHashMap widening to IdentityHashMap preserves aliases & cycles.
                val wideningShared = linkedMapOf<String, Any?>("k" to "1")
                wideningShared["self"] = wideningShared
                val markerKey = Any()
                val idRight = IdentityHashMap<Any?, Any?>().apply { put(markerKey, "z") }
                val outWidenedId =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to wideningShared,
                            "b" to wideningShared,
                            "[a]" to idRight,
                        ),
                    )
                val idA = outWidenedId["a"] as Map<*, *>
                (idA === outWidenedId["b"]) shouldBe true
                (idA === idA["self"]) shouldBe true
                idA["k"] shouldBe "1"
                idA[markerKey] shouldBe "z"
                wideningShared.containsKey(markerKey) shouldBe false

                // Aliased map merge reads live updates to later source entries (matching Node).
                val liveShared =
                    linkedMapOf<String, Any?>(
                        "first" to linkedMapOf<String, Any?>("second" to "mutated"),
                        "second" to "old",
                    )
                val outLive =
                    decode(linkedMapOf<String, Any?>("a[first]" to liveShared, "[a]" to liveShared))
                outLive shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "first" to
                                    mapOf(
                                        "first" to mapOf("second" to "mutated"),
                                        "second" to listOf("old", "mutated"),
                                    ),
                                "second" to listOf("old", "mutated"),
                            ),
                    )
                liveShared["second"] shouldBe "old"

                // Aliased source list growth does not visit newly appended elements.
                val sharedList = mutableListOf<Any?>(mutableListOf<Any?>("v"))
                val outList =
                    decode(linkedMapOf<String, Any?>("a[0]" to sharedList, "[a]" to sharedList))
                outList shouldBe mapOf("a" to listOf(listOf(listOf("v"), "v")))
                sharedList shouldBe listOf(listOf("v"))

                // Self-referential top-level input completes without mutating caller.
                val topSelf = linkedMapOf<String, Any?>()
                topSelf["a"] = topSelf
                topSelf["a[x]"] = "y"
                val outTopSelf = decode(topSelf)
                outTopSelf.keys.toList() shouldBe listOf("a")
                val topA = outTopSelf["a"] as Map<*, *>
                topA["x"] shouldBe "y"
                topA["a[x]"] shouldBe "y"
                (topA["a"] === topA) shouldBe true
                topSelf.containsKey("x") shouldBe false

                // TreeMap collision between two incoming keys (D9 overflow & empty natural-order
                // CCE) widens upfront while keeping aliases consistent.
                val incomingOverflow =
                    Utils.OverflowMap().apply {
                        put("1", "canon")
                        put("01", "leadingZero")
                        maxIndex = 21L
                    }
                val treeForIncoming = TreeMap<Any?, Any?>(bigNumCmp).apply { put("5", "five") }
                val outIncomingCollision =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to treeForIncoming,
                            "b" to treeForIncoming,
                            "[a]" to incomingOverflow,
                        ),
                    )
                val incA = outIncomingCollision["a"].shouldBeInstanceOf<Utils.OverflowMap>()
                (incA === outIncomingCollision["b"]) shouldBe true
                incA shouldBe mapOf("5" to "five", "1" to "canon", "01" to "leadingZero")
                treeForIncoming shouldBe mapOf("5" to "five")

                val emptyNaturalTree = TreeMap<Any?, Any?>()
                val mixedIncoming = linkedMapOf<Any?, Any?>("k" to "s", 42 to "n")
                val outEmptyTree =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to emptyNaturalTree,
                            "b" to emptyNaturalTree,
                            "[a]" to mixedIncoming,
                        ),
                    )
                val emptyA = outEmptyTree["a"] as Map<*, *>
                (emptyA === outEmptyTree["b"]) shouldBe true
                emptyA shouldBe mapOf("k" to "s", 42 to "n")
                emptyNaturalTree.isEmpty() shouldBe true

                // Top-level IdentityHashMap with distinct equal-text String keys retains both
                // entries.
                val k1 = String("a[leaf]".toCharArray())
                val k2 = String("a[leaf]".toCharArray())
                val topId =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(k1, "one")
                        put(k2, "two")
                    }
                val expectedTopIdValues = topId.values.toList()
                decode(topId) shouldBe mapOf("a" to mapOf("leaf" to expectedTopIdValues))

                // Widening inside an active meeting cycle migrates ancestor active pairs too.
                val tCycle = linkedMapOf<String, Any?>("v" to "left")
                tCycle["w"] = tCycle
                tCycle["self"] = tCycle
                val cycleMarker = Any()
                val sCycle =
                    linkedMapOf<String, Any?>(
                        "w" to IdentityHashMap<Any?, Any?>().apply { put(cycleMarker, "z") },
                        "v" to "right",
                    )
                sCycle["self"] = sCycle
                val outCycle = decode(linkedMapOf<String, Any?>("a" to tCycle, "[a]" to sCycle))
                val aCycle = outCycle["a"] as Map<*, *>
                aCycle["v"] shouldBe listOf("left", "right")
                aCycle[cycleMarker] shouldBe "z"
                (aCycle["self"] === aCycle) shouldBe true
                (aCycle["w"] === aCycle) shouldBe true

                // Resumed ancestor merge preserves live overflow maxIndex updated during widening.
                @Suppress("UNCHECKED_CAST")
                val tOv = decode("a[20]=x")["a"] as MutableMap<Any?, Any?>
                tOv["self"] = tOv
                val ovObjKey = Any()
                val ovRhs =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(ovObjKey, "m")
                        put("100", "y")
                    }
                val outOv =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to tOv,
                            "[a]" to linkedMapOf<String, Any?>("self" to ovRhs),
                            "alias" to tOv,
                            "[alias]" to "tail",
                        ),
                    )
                val aOv = outOv["a"] as Map<*, *>
                (aOv === outOv["alias"]) shouldBe true
                val byValue = LinkedHashMap<Any?, Any?>(aOv)
                (byValue["self"] === aOv) shouldBe true
                byValue["20"] shouldBe "x"
                byValue["100"] shouldBe "y"
                byValue[ovObjKey] shouldBe "m"
                byValue["101"] shouldBe "tail"
                byValue.containsKey("21") shouldBe false

                // Map-target / list-source merge reads live list updates (matching Node v6.17.1).
                val listSource =
                    mutableListOf<Any?>(
                        linkedMapOf<String, Any?>(
                            "m" to
                                mutableListOf<Any?>(null, linkedMapOf<String, Any?>("x" to "new")),
                        ),
                        mutableListOf<Any?>("old"),
                    )
                val outMixed =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to
                                linkedMapOf<String, Any?>(
                                    "0" to linkedMapOf<String, Any?>("m" to listSource),
                                ),
                            "[a]" to listSource,
                        ),
                    )
                val mixedA = outMixed["a"] as Map<*, *>
                mixedA["1"] shouldBe mapOf("0" to "old", "x" to "new")
                listSource[1] shouldBe listOf("old")

                // Child merge writeback preserves original stored key ref on IdentityHashMap
                // widening (does not overwrite distinct equal-text key added by child).
                val sk1 = String("self".toCharArray())
                val sk2 = String("self".toCharArray())
                val targetIdWiden = linkedMapOf<Any?, Any?>()
                targetIdWiden[sk1] = targetIdWiden
                val childIdRight = IdentityHashMap<Any?, Any?>().apply { put(sk2, "retained") }
                val sourceIdWiden = linkedMapOf<Any?, Any?>(sk2 to childIdRight)
                val outIdWriteback =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to targetIdWiden,
                            "[a]" to sourceIdWiden,
                        ),
                    )
                val wbId = outIdWriteback["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                wbId.size shouldBe 2
                (wbId[sk1] === wbId) shouldBe true
                wbId[sk2] shouldBe "retained"

                // Child merge writeback on case-insensitive TreeMap widening updates matched
                // original key ("SELF") without creating an extra lowercase "self" key.
                val ciTree = TreeMap<String, Any?>(String.CASE_INSENSITIVE_ORDER)
                ciTree["SELF"] = ciTree
                val outCiWriteback =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to ciTree,
                            "[a]" to
                                linkedMapOf<Any?, Any?>(
                                    "self" to linkedMapOf<Any?, Any?>(42 to "z"),
                                ),
                        ),
                    )
                val wbCi = outCiWriteback["a"] as Map<*, *>
                wbCi.keys shouldBe setOf("SELF", 42)
                (wbCi["SELF"] === wbCi) shouldBe true
                wbCi[42] shouldBe "z"

                // Live source reads also carry generated overflow provenance updated by a child
                // merge (matching pre-merged control on subsequent scalar-first shift).
                val capOv =
                    decode("a[9007199254740991]=cap&a=generated")["a"].shouldBeInstanceOf<
                        Map<*, *>,
                    >()
                val liveProvSrc =
                    Utils.OverflowMap().apply {
                        put("first", capOv)
                        put("9007199254740992", "old")
                        maxIndex = 21L
                        named = true
                    }
                val liveProvTarget =
                    Utils.OverflowMap().apply {
                        put("first", liveProvSrc)
                        maxIndex = 21L
                        named = true
                    }
                val outLiveProv =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to liveProvTarget,
                            "[a]" to liveProvSrc,
                        ),
                    )
                val liveProvA = outLiveProv["a"] as Map<*, *>
                liveProvA["9007199254740992"] shouldBe listOf("old", "generated")
                @Suppress("UNCHECKED_CAST")
                val mutableLiveProvA = liveProvA as MutableMap<Any?, Any?>
                mutableLiveProvA["0"] = "zero"
                val shiftedLiveProv = Utils.merge("s", liveProvA) as Map<*, *>
                shiftedLiveProv["0"] shouldBe "s"
                shiftedLiveProv["9007199254740993"] shouldBe listOf("old", "generated")

                // Source that widens to IdentityHashMap mid-merge preserves distinct equal-text
                // generated key references instead of coalescing through stale pre-existing keys.
                val targetGenRef = String("9007199254740992".toCharArray())
                val srcGenRef = String("9007199254740992".toCharArray())
                val widenTrigger =
                    IdentityHashMap<Any?, Any?>().apply { put(String("tag".toCharArray()), "id") }
                val srcWideningOv =
                    Utils.OverflowMap().apply {
                        put("first", widenTrigger)
                        put(srcGenRef, "fromSource")
                        maxIndex = 9_007_199_254_740_992L
                        addGeneratedIndex(9_007_199_254_740_992L)
                    }
                val targetIdOv =
                    IdentityHashMap<Any?, Any?>().apply {
                        put("first", srcWideningOv)
                        put(targetGenRef, "fromTarget")
                    }
                Utils.setOverflowMeta(
                    targetIdOv,
                    9_007_199_254_740_992L,
                    linkedSetOf(9_007_199_254_740_992L),
                    Collections.newSetFromMap(IdentityHashMap<String, Boolean>()).apply {
                        add(targetGenRef)
                    },
                )
                val outSrcWiden =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to targetIdOv,
                            "[a]" to srcWideningOv,
                        ),
                    )
                val srcWidenA = outSrcWiden["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                srcWidenA[targetGenRef] shouldBe "fromTarget"
                srcWidenA[srcGenRef] shouldBe "fromSource"

                // Deferred overflow promotion on plain target with self-cycle at '20' matches Node.
                val self20 = linkedMapOf<String, Any?>()
                self20["20"] = self20
                val outSelf20 = decode(linkedMapOf<String, Any?>("a" to self20, "a[20]" to "tail"))
                val aSelf20 = outSelf20["a"] as Map<*, *>
                aSelf20.keys.toList() shouldBe listOf("20")
                val slot20 = aSelf20["20"] as List<*>
                slot20.size shouldBe 2
                (slot20[0] === aSelf20) shouldBe true
                slot20[1] shouldBe "tail"
                Utils.isOverflow(aSelf20) shouldBe true

                // Pre-widening key snapshot prevents 3-way split on generated 9007199254740992
                // and Map+List canonical '1' when child widens target to IdentityHashMap.
                @Suppress("UNCHECKED_CAST")
                val genTarget =
                    decode("a[9007199254740991]=cap&a=generated")["a"] as MutableMap<Any?, Any?>
                genTarget["w"] = genTarget
                val expKey = String("9007199254740992".toCharArray())
                val laterKey = String("9007199254740992".toCharArray())
                val rhsPure = IdentityHashMap<Any?, Any?>().apply { put(expKey, "explicit") }
                val outGenSplit =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to genTarget,
                            "[a]" to linkedMapOf<Any?, Any?>("w" to rhsPure, laterKey to "later"),
                        ),
                    )
                val aGenSplit = outGenSplit["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                val genMatches = aGenSplit.entries.filter { it.key == "9007199254740992" }
                genMatches.size shouldBe 2
                genMatches.map { it.value }.toSet() shouldBe
                    setOf(listOf("generated", "later"), "explicit")

                val kOrig1 = String("1".toCharArray())
                val kExp1 = String("1".toCharArray())
                val mapListTarget = linkedMapOf<Any?, Any?>(kOrig1 to "left")
                mapListTarget["0"] = mapListTarget
                val listSrcWiden =
                    mutableListOf<Any?>(
                        IdentityHashMap<Any?, Any?>().apply { put(kExp1, "explicit") },
                        "later",
                    )
                val outMapListWiden =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to mapListTarget,
                            "[a]" to listSrcWiden,
                        ),
                    )
                val aMapListWiden = outMapListWiden["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                val oneMatches = aMapListWiden.entries.filter { it.key == "1" }
                oneMatches.size shouldBe 2
                oneMatches.map { it.value }.toSet() shouldBe
                    setOf(listOf("left", "later"), "explicit")

                // Large overlapping structured map merge runs in linear O(n) equality checks.
                val equalsCounter = intArrayOf(0)
                val bigLeft = LinkedHashMap<Any?, Any?>(2000)
                val bigRight = LinkedHashMap<Any?, Any?>(2000)
                for (i in 0 until 2000) {
                    bigLeft[CountingKey(i, equalsCounter)] = "l$i"
                    bigRight[CountingKey(i, equalsCounter)] = "r$i"
                }
                equalsCounter[0] = 0
                val bigOut =
                    decode(linkedMapOf<String, Any?>("a" to bigLeft, "[a]" to bigRight))["a"]
                        as Map<*, *>
                bigOut.size shouldBe 2000
                bigOut[CountingKey(0, equalsCounter)] shouldBe listOf("l0", "r0")
                bigOut[CountingKey(1999, equalsCounter)] shouldBe listOf("l1999", "r1999")
                (equalsCounter[0] < 30_000) shouldBe true
            }

            test(
                "widening suspended writebacks preserve hybrid, TreeMap, and late-overflow keys cleanly",
            ) {
                // 1. Standard LinkedHashMap widening to HybridIdentityMap remaps suspended equal
                // object key.
                val stdK1 = EqualBox("std", 1)
                val stdK2 = EqualBox("std", 2)
                val stdTarget = linkedMapOf<Any?, Any?>()
                stdTarget[stdK1] = stdTarget
                val hybridMarker = Any()
                val hybridRhs = IdentityHashMap<Any?, Any?>().apply { put(hybridMarker, "h") }
                val outStdToHybrid =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to stdTarget,
                            "[a]" to linkedMapOf<Any?, Any?>(stdK2 to hybridRhs),
                        ),
                    )
                val aStdToHybrid = outStdToHybrid["a"].shouldBeInstanceOf<Utils.HybridIdentityMap>()
                aStdToHybrid.size shouldBe 2
                (aStdToHybrid[stdK1] === aStdToHybrid) shouldBe true
                aStdToHybrid[hybridMarker] shouldBe "h"
                aStdToHybrid.containsKey(stdK2) shouldBe false

                // 2. TreeMap with comparator distinguishing equals-equal keys widening to
                // IdentityHashMap
                // preserves the exact matchedSortedKey without overwriting an earlier equal key.
                val treeK1 = EqualBox("tree", 1)
                val treeK2 = EqualBox("tree", 2)
                val orderCmp =
                    Comparator<Any?> { a, b ->
                        val oa = if (a is EqualBox) a.order else Int.MAX_VALUE
                        val ob = if (b is EqualBox) b.order else Int.MAX_VALUE
                        oa.compareTo(ob)
                    }
                val treeTarget = TreeMap<Any?, Any?>(orderCmp)
                treeTarget[treeK1] = "keep"
                treeTarget[treeK2] = treeTarget
                val sKey = String("s".toCharArray())
                val pureRhs = IdentityHashMap<Any?, Any?>().apply { put(sKey, "id") }
                val outTreeToPure =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to treeTarget,
                            "[a]" to linkedMapOf<Any?, Any?>(treeK2 to pureRhs),
                        ),
                    )
                val aTreeToPure = outTreeToPure["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                aTreeToPure.size shouldBe 3
                aTreeToPure[treeK1] shouldBe "keep"
                (aTreeToPure[treeK2] === aTreeToPure) shouldBe true
                aTreeToPure[sKey] shouldBe "id"

                // 3. HybridIdentityMap widening to IdentityHashMap preserves distinct equals-equal
                // object keys.
                val hybK1 = EqualBox("hyb", 1)
                val hybK2 = EqualBox("hyb", 2)
                val hybTarget = IdentityHashMap<Any?, Any?>()
                hybTarget[hybK1] = "preserved"
                hybTarget[hybK2] = hybTarget
                val outHybToPure =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to hybTarget,
                            "[a]" to linkedMapOf<Any?, Any?>(hybK2 to pureRhs),
                        ),
                    )
                val aHybToPure = outHybToPure["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                aHybToPure.size shouldBe 3
                aHybToPure[hybK1] shouldBe "preserved"
                (aHybToPure[hybK2] === aHybToPure) shouldBe true
                aHybToPure[sKey] shouldBe "id"

                // 4. Late overflow promotion on an already-IdentityHashMap target still coalesces
                // subsequent plain-source canonical numeric keys with pre-existing unique String
                // keys.
                val k20a = String("20".toCharArray())
                val k20b = String("20".toCharArray())
                val pureOvTarget = IdentityHashMap<Any?, Any?>()
                pureOvTarget[k20a] = "left"
                pureOvTarget["w"] = pureOvTarget
                val ov21 = decode("a[21]=x")["a"].shouldBeInstanceOf<Map<*, *>>()
                val outLateOv =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to pureOvTarget,
                            "[a]" to linkedMapOf<Any?, Any?>("w" to ov21, k20b to "right"),
                        ),
                    )
                val aLateOv = outLateOv["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                val entries20 = aLateOv.entries.filter { it.key == "20" }
                entries20.size shouldBe 1
                entries20.single().value shouldBe listOf("left", "right")
                aLateOv.entries.single { it.key == "21" }.value shouldBe "x"
                Utils.isOverflow(aLateOv) shouldBe true

                // 5. Large non-string IdentityHashMap merged into a 1-entry LinkedHashMap produces
                // a HybridIdentityMap in linear time without per-key scans.
                val singleLeft = linkedMapOf<Any?, Any?>("base" to "v")
                val bigIdRight = IdentityHashMap<Any?, Any?>(10_000)
                val sampleKeys = Array(10_000) { Any() }
                for (i in sampleKeys.indices) {
                    bigIdRight[sampleKeys[i]] = i
                }
                val bigHybridOut =
                    decode(linkedMapOf<String, Any?>("a" to singleLeft, "[a]" to bigIdRight))["a"]
                        .shouldBeInstanceOf<Utils.HybridIdentityMap>()
                bigHybridOut.size shouldBe 10_001
                bigHybridOut["base"] shouldBe "v"
                bigHybridOut[sampleKeys[0]] shouldBe 0
                bigHybridOut[sampleKeys[9999]] shouldBe 9999

                // 6. Child merge downgrading an object-only IdentityHashMap target to
                // HybridIdentityMap
                // must not collapse distinct equal-text String keys from an IdentityHashMap source.
                val s1 = String("dup".toCharArray())
                val s2 = String("dup".toCharArray())
                val orderedObj = Any()
                val orderedKeys = listOf(orderedObj, s1, s2)
                val downgradeSrc =
                    object : IdentityHashMap<Any?, Any?>() {
                            override val keys: MutableSet<Any?>
                                get() =
                                    object : AbstractMutableSet<Any?>() {
                                        override val size: Int
                                            get() = orderedKeys.size

                                        override fun contains(element: Any?): Boolean =
                                            orderedKeys.any {
                                                it === element
                                            }

                                        override fun iterator(): MutableIterator<Any?> =
                                            Collections.unmodifiableList(orderedKeys).iterator()

                                        override fun add(element: Any?): Boolean =
                                            throw UnsupportedOperationException()
                                    }
                        }
                        .apply {
                            put(orderedObj, linkedMapOf<Any?, Any?>("plain" to "v"))
                            put(s1, "one")
                            put(s2, "two")
                        }
                val downgradeTarget = IdentityHashMap<Any?, Any?>()
                downgradeTarget[orderedObj] = downgradeTarget

                fun assertPreservedKeys(result: Any?) {
                    val aDowngrade = result.shouldBeInstanceOf<IdentityHashMap<*, *>>()
                    aDowngrade.size shouldBe 4
                    (aDowngrade[orderedObj] === aDowngrade) shouldBe true
                    aDowngrade[s1] shouldBe "one"
                    aDowngrade[s2] shouldBe "two"
                    aDowngrade.entries.single { it.key == "plain" }.value shouldBe "v"
                }

                // Exercise the child merge first. Public decode copies both maps, so
                // its assertions are independent of the copied map's iteration order.
                val copyState = Utils.CopyState()
                val merged =
                    Utils.merge(
                        Utils.copyInputValue(downgradeTarget, copyState),
                        downgradeSrc,
                        copyState = copyState,
                        activePairs = HashSet(),
                    )
                val compacted = Utils.compact(mutableMapOf("a" to merged), copyState = copyState)
                assertPreservedKeys(compacted["a"])
                val outDowngrade =
                    decode(
                        linkedMapOf<String, Any?>(
                            "a" to downgradeTarget,
                            "[a]" to downgradeSrc,
                        ),
                    )
                assertPreservedKeys(outDowngrade["a"])

                // 7. Deeply nested shared IdentityHashMap with per-level numeric and non-numeric
                // writes
                // keeps per-frame snapshots scoped to source keys (O(|input|) heap and time).
                val sharedDepth = 4000
                val sharedKeys = Array(sharedDepth) { i -> i.toString() }
                val sharedPure = IdentityHashMap<Any?, Any?>(sharedDepth * 2)
                var nestedInterleaved: MutableMap<Any?, Any?> = linkedMapOf("end" to "value")
                for (i in sharedDepth - 1 downTo 0) {
                    sharedPure[sharedKeys[i]] = sharedPure
                    val wrap = LinkedHashMap<Any?, Any?>(4)
                    wrap["9000$i"] = "pad"
                    wrap[sharedKeys[i]] = nestedInterleaved
                    nestedInterleaved = wrap
                }
                val aShared =
                    decode(
                            linkedMapOf<String, Any?>(
                                "a" to sharedPure,
                                "[a]" to nestedInterleaved,
                            ),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                aShared.size shouldBe sharedDepth * 2 + 1
                aShared["end"] shouldBe "value"
                (aShared[sharedKeys[0]] === aShared) shouldBe true
                (aShared[sharedKeys[sharedDepth - 1]] === aShared) shouldBe true

                // 8. Per-frame scalar writes (overflow append & strictMerge=false) on a shared
                // IdentityHashMap keep the incremental numeric-key index intact without rebuilding.
                val scalarDepth = 2000
                val scalarKeys = Array(scalarDepth) { i -> i.toString() }
                val ovShared = IdentityHashMap<Any?, Any?>(scalarDepth * 2)
                ovShared["seed"] = ovShared
                var ovNested: MutableMap<Any?, Any?> = linkedMapOf("end" to "ok")
                for (i in scalarDepth - 1 downTo 0) {
                    ovShared[scalarKeys[i]] = ovShared
                    val wrap = LinkedHashMap<Any?, Any?>(4)
                    wrap[scalarKeys[i]] = "append$i"
                    if (i + 1 < scalarDepth) {
                        wrap[scalarKeys[i + 1]] = ovNested
                    } else {
                        wrap["tail"] = ovNested
                    }
                    ovNested = wrap
                }
                val ovSeed = decode("a[9999]=seed")["a"].shouldBeInstanceOf<Map<*, *>>()
                val ovRes =
                    decode(
                            linkedMapOf<String, Any?>(
                                "a" to ovShared,
                                "[a]" to
                                    linkedMapOf<Any?, Any?>(
                                        "seed" to ovSeed,
                                        scalarKeys[0] to ovNested,
                                    ),
                            ),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(ovRes) shouldBe true
                ovRes.entries.single { it.key == "10000" }.value shouldBe "append0"
                ovRes.entries.single { it.key == "11999" }.value shouldBe "append1999"
                (ovRes["tail"] as Map<*, *>)["end"] shouldBe "ok"

                val legacyShared = IdentityHashMap<Any?, Any?>(scalarDepth * 2)
                var legacyNested: MutableMap<Any?, Any?> = linkedMapOf("end" to "ok")
                for (i in scalarDepth - 1 downTo 0) {
                    legacyShared[scalarKeys[i]] = legacyShared
                    val wrap = LinkedHashMap<Any?, Any?>(4)
                    wrap[scalarKeys[i]] = "flag$i"
                    if (i + 1 < scalarDepth) {
                        wrap[scalarKeys[i + 1]] = legacyNested
                    } else {
                        wrap["tail"] = legacyNested
                    }
                    legacyNested = wrap
                }
                val legacyRes =
                    decode(
                            linkedMapOf<String, Any?>(
                                "a" to legacyShared,
                                "[a]" to legacyNested,
                            ),
                            DecodeOptions(strictMerge = false),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                legacyRes.entries.single { it.key == "flag0" }.value shouldBe true
                legacyRes.entries.single { it.key == "flag1999" }.value shouldBe true
                (legacyRes["tail"] as Map<*, *>)["end"] shouldBe "ok"

                // 9. Compatible right-hand TreeMap preserves its comparator even when keys compare
                // equal under Object.equals().
                val rankRight =
                    TreeMap<EqualBox, Any?>(compareBy { it.order }).apply {
                        put(EqualBox("same", 1), "first")
                        put(EqualBox("same", 2), "rhs")
                    }
                val rankLeft = linkedMapOf<Any?, Any?>(EqualBox("same", 2) to "lhs")
                val rankOut =
                    decode(linkedMapOf<String, Any?>("a" to rankLeft, "[a]" to rankRight))["a"]
                        .shouldBeInstanceOf<TreeMap<*, *>>()
                rankOut.size shouldBe 2
                rankOut[EqualBox("same", 1)] shouldBe "first"
                rankOut[EqualBox("same", 2)] shouldBe listOf("lhs", "rhs")

                // 10. In-place insertion of the first String key into an aliased IdentityHashMap
                // source upgrades the parent merge target to IdentityHashMap.
                val aliasKey = Any()
                val aliasRight = IdentityHashMap<Any?, Any?>()
                aliasRight[aliasKey] = listOf("spawned")
                val aliasLeft =
                    linkedMapOf<Any?, Any?>(
                        String("tag".toCharArray()) to "left",
                        aliasKey to aliasRight,
                    )
                val aliasOut =
                    decode(
                            linkedMapOf<String, Any?>(
                                "a" to aliasLeft,
                                "[a]" to aliasRight,
                                "a[tag]" to "later",
                            ),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                aliasOut.entries.count { it.key == "tag" } shouldBe 2

                // 11. Generated overflow appends above MAX_SAFE_ARRAY_INDEX reuse metadata in
                // place.
                val genSeed =
                    decode("a[9007199254740991]=seed")["a"].shouldBeInstanceOf<Map<*, *>>()
                val genShared = IdentityHashMap<Any?, Any?>(scalarDepth * 2)
                genShared["seed"] = genShared
                var genNested: MutableMap<Any?, Any?> = linkedMapOf("end" to "ok")
                for (i in scalarDepth - 1 downTo 0) {
                    genShared[scalarKeys[i]] = genShared
                    val wrap = LinkedHashMap<Any?, Any?>(4)
                    wrap[scalarKeys[i]] = "gen$i"
                    if (i + 1 < scalarDepth) {
                        wrap[scalarKeys[i + 1]] = genNested
                    } else {
                        wrap["tail"] = genNested
                    }
                    genNested = wrap
                }
                val genRes =
                    decode(
                            linkedMapOf<String, Any?>(
                                "a" to genShared,
                                "[a]" to
                                    linkedMapOf<Any?, Any?>(
                                        "seed" to genSeed,
                                        scalarKeys[0] to genNested,
                                    ),
                            ),
                        )["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(genRes) shouldBe true
                genRes.entries.single { it.key == "9007199254740992" }.value shouldBe "gen0"
                genRes.entries
                    .single { it.key == (9_007_199_254_740_991L + scalarDepth).toString() }
                    .value shouldBe "gen${scalarDepth - 1}"
                (genRes["tail"] as Map<*, *>)["end"] shouldBe "ok"

                // 12a. Controlled-iteration-order IdentityHashMap subclass puts the String marker
                // strictly last (deterministic regardless of JVM -XX:hashCode) and proves
                // identityMapHasStringKey caches its scan instead of rescanning at every depth.
                val objKeys = Array(2000) { Any() }
                val controlledMarker = String(charArrayOf('m'))
                var keysIterCount = 0
                val orderedKeyList =
                    ArrayList<Any?>(objKeys.size + 1).apply {
                        addAll(objKeys)
                        add(controlledMarker)
                    }
                val controlledId =
                    object : IdentityHashMap<Any?, Any?>(2001) {
                        override val keys: MutableSet<Any?>
                            get() {
                                val backing = super.keys
                                return object : AbstractMutableSet<Any?>() {
                                    override val size: Int
                                        get() = backing.size

                                    override fun add(element: Any?): Boolean =
                                        throw UnsupportedOperationException()

                                    override fun iterator(): MutableIterator<Any?> {
                                        keysIterCount++
                                        val iter = orderedKeyList.iterator()
                                        return object : MutableIterator<Any?> {
                                            override fun hasNext(): Boolean = iter.hasNext()

                                            override fun next(): Any? = iter.next()

                                            override fun remove() =
                                                throw UnsupportedOperationException()
                                        }
                                    }
                                }
                            }
                    }
                for (k in objKeys) controlledId[k] = controlledId
                controlledId[controlledMarker] = "kept"
                var objChain: Map<Any?, Any?> = linkedMapOf("done" to "yes")
                for (i in objKeys.indices.reversed()) {
                    objChain = linkedMapOf(objKeys[i] to objChain)
                }
                val controlledCopyState =
                    Utils.CopyState().apply { copiedContainers.add(controlledId) }
                val controlledRes =
                    Utils.merge(controlledId, objChain, copyState = controlledCopyState)
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                keysIterCount shouldBe 1
                controlledRes.size shouldBe 2002
                controlledRes[controlledMarker] shouldBe "kept"
                controlledRes.entries.single { it.key == "done" }.value shouldBe "yes"

                // 12b. Real IdentityHashMap through public decode preserves alias & key references.
                val realMarker = String(charArrayOf('m'))
                val aliasedId = IdentityHashMap<Any?, Any?>(2001)
                aliasedId[realMarker] = "kept"
                for (k in objKeys) aliasedId[k] = aliasedId
                val aliasedRes =
                    decode(linkedMapOf<String, Any?>("a" to aliasedId, "[a]" to objChain))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                aliasedRes.size shouldBe 2002
                aliasedRes[realMarker] shouldBe "kept"
                aliasedRes.entries.single { it.key == "done" }.value shouldBe "yes"

                // 13. Generated-key reference provenance on IdentityHashMap: an explicit
                // non-canonical "9007199254740992" String instance stays unshifted while the
                // distinct generated "9007199254740992" key shifts monotonically without collision,
                // and a neutral Undefined target preserves both references and maxIndex unchanged.
                val explicitKey = String("9007199254740992".toCharArray())
                val idSeed = IdentityHashMap<Any?, Any?>()
                idSeed["0"] = "zero"
                idSeed["9007199254740991"] = "base"
                val idSeedOv =
                    Utils.merge(
                            idSeed,
                            decode("a[9007199254740991]=base")["a"]!!,
                        )
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                val idAppended =
                    Utils.merge(idSeedOv, "gen").shouldBeInstanceOf<IdentityHashMap<Any?, Any?>>()
                idAppended[explicitKey] = "explicit"

                // Neutral Undefined target (direct merge & structured decode) must NOT relocate
                // the generated 9007199254740992 key or advance maxIndex; next append lands at
                // 9007199254740993.
                val neutralMerged =
                    Utils.merge(Undefined(), idAppended).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(neutralMerged) shouldBe true
                Utils.getOverflowMaxIndex(neutralMerged) shouldBe 9_007_199_254_740_992L
                neutralMerged[explicitKey] shouldBe "explicit"
                neutralMerged.entries
                    .single { it.key == "9007199254740992" && it.key !== explicitKey }
                    .value shouldBe "gen"
                val neutralNext =
                    Utils.merge(neutralMerged, "next").shouldBeInstanceOf<IdentityHashMap<*, *>>()
                neutralNext.entries.single { it.key == "9007199254740993" }.value shouldBe "next"
                val neutralShifted =
                    Utils.merge("root", neutralMerged).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(neutralShifted) shouldBe true
                neutralShifted[explicitKey] shouldBe "explicit"
                neutralShifted.entries.single { it.key == "0" }.value shouldBe "root"
                neutralShifted.entries.single { it.key == "9007199254740993" }.value shouldBe
                    listOf("base", "base")
                neutralShifted.entries.single { it.key == "9007199254740994" }.value shouldBe "gen"

                val decodedNeutral =
                    decode(linkedMapOf<String, Any?>("a" to Undefined(), "[a]" to idAppended))["a"]
                        .shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(decodedNeutral) shouldBe true
                Utils.getOverflowMaxIndex(decodedNeutral) shouldBe 9_007_199_254_740_992L
                decodedNeutral[explicitKey] shouldBe "explicit"
                decodedNeutral.entries
                    .single { it.key == "9007199254740992" && it.key !== explicitKey }
                    .value shouldBe "gen"
                val decodedNeutralNext =
                    Utils.merge(decodedNeutral, "next").shouldBeInstanceOf<IdentityHashMap<*, *>>()
                decodedNeutralNext.entries.single { it.key == "9007199254740993" }.value shouldBe
                    "next"
                val decodedNeutralShifted =
                    Utils.merge("root", decodedNeutral).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(decodedNeutralShifted) shouldBe true
                decodedNeutralShifted[explicitKey] shouldBe "explicit"
                decodedNeutralShifted.entries.single { it.key == "0" }.value shouldBe "root"
                decodedNeutralShifted.entries.single { it.key == "9007199254740993" }.value shouldBe
                    listOf("base", "base")
                decodedNeutralShifted.entries.single { it.key == "9007199254740994" }.value shouldBe
                    "gen"

                val idShifted =
                    Utils.merge("root", idAppended).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                Utils.isOverflow(idShifted) shouldBe true
                idShifted.entries.single { it.key == "0" }.value shouldBe "root"
                idShifted[explicitKey] shouldBe "explicit"
                idShifted.entries.single { it.key == "9007199254740993" }.value shouldBe
                    listOf("base", "base")
                idShifted.entries.single { it.key == "9007199254740994" }.value shouldBe "gen"
            }

            test(
                "numeric-comparator TreeMap widens on generated overflow key collision in both directions",
            ) {
                val bigNumCmp =
                    Comparator<Any?> { a, b ->
                        val sa = a.toString()
                        val sb = b.toString()
                        val na = sa.toBigIntegerOrNull()
                        val nb = sb.toBigIntegerOrNull()
                        if (na != null && nb != null) na.compareTo(nb) else sa.compareTo(sb)
                    }
                val ov =
                    decode("a[0]=zero&a[9007199254740991]=x&a=y")["a"].shouldBeInstanceOf<
                        Map<*, *>,
                    >()
                val numTreeLeft =
                    TreeMap<Any?, Any?>(bigNumCmp).apply { put("09007199254740992", "explicit") }

                val mergedForward =
                    Utils.merge(numTreeLeft, ov).shouldBeInstanceOf<Utils.OverflowMap>()
                mergedForward shouldBe
                    mapOf(
                        "0" to "zero",
                        "09007199254740992" to "explicit",
                        "9007199254740991" to "x",
                        "9007199254740992" to "y",
                    )
                val shiftedForward =
                    Utils.merge("s", mergedForward).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedForward shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "09007199254740992" to "explicit",
                        "9007199254740992" to "x",
                        "9007199254740993" to "y",
                    )

                // Reverse direction: overflow map left + numeric-comparator TreeMap right
                val numTreeRight =
                    TreeMap<Any?, Any?>(bigNumCmp).apply { put("09007199254740992", "explicit") }
                val mergedReverse =
                    Utils.merge(ov, numTreeRight).shouldBeInstanceOf<Utils.OverflowMap>()
                mergedReverse shouldBe
                    mapOf(
                        "0" to "zero",
                        "9007199254740991" to "x",
                        "9007199254740992" to "y",
                        "09007199254740992" to "explicit",
                    )
                val shiftedReverse =
                    Utils.merge("s", mergedReverse).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedReverse shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "9007199254740992" to "x",
                        "9007199254740993" to "y",
                        "09007199254740992" to "explicit",
                    )
            }
        }
    })

private class CountingKey(val id: Int, val counter: IntArray) {
    override fun equals(other: Any?): Boolean {
        counter[0]++
        return other is CountingKey && other.id == id
    }

    override fun hashCode(): Int = id
}
