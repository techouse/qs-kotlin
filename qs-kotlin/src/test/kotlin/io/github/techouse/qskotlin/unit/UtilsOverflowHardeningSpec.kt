package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.AbstractMap.SimpleEntry
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

class UtilsOverflowHardeningSpec :
    FunSpec({
        context("qs v6.17.1 overflow provenance, map equality, and hostile comparator hardening") {
            test(
                "OverflowMap, ConflictMap, and HybridIdentityMap support symmetric equality and hashCode",
            ) {
                val ov =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["1"] = "b"
                        maxIndex = 1L
                    }
                val plain = linkedMapOf<Any?, Any?>("0" to "a", "1" to "b")
                (ov == plain) shouldBe true
                (plain == ov) shouldBe true
                ov.hashCode() shouldBe plain.hashCode()

                val conf =
                    Utils.ConflictMap().apply {
                        this["0"] = "a"
                        this["1"] = "b"
                        maxIndex = 1L
                    }
                (conf == plain) shouldBe true
                (plain == conf) shouldBe true
                conf.hashCode() shouldBe plain.hashCode()

                val b1 = EqualBox("k", 1)
                val valA = String(charArrayOf('h', 'i'))
                val valB = String(charArrayOf('h', 'i'))
                val hybrid =
                    Utils.HybridIdentityMap().apply {
                        this["21"] = valA
                        this[b1] = "first"
                    }
                val plainSameRef =
                    linkedMapOf<Any?, Any?>(
                        String(charArrayOf('2', '1')) to valB,
                        b1 to "first",
                    )
                (hybrid == plainSameRef) shouldBe true
                (plainSameRef == hybrid) shouldBe true
                hybrid.hashCode() shouldBe plainSameRef.hashCode()

                val hybrid2 =
                    Utils.HybridIdentityMap().apply {
                        this["21"] = valB
                        this[b1] = "first"
                    }
                (hybrid == hybrid2) shouldBe true
                (hybrid2 == hybrid) shouldBe true
                hybrid.hashCode() shouldBe hybrid2.hashCode()
            }

            test(
                "direct combine, explicit-key shift, append-then-shift, and mixed 4301-digit overflow at 2^53 boundary",
            ) {
                // Direct occupied-key combine
                val occupied =
                    Utils.OverflowMap().apply {
                        this["9007199254740991"] = "x"
                        this["9007199254740992"] = "kept"
                        maxIndex = 9_007_199_254_740_991L
                    }
                val combined =
                    Utils.combine(occupied, "y", limit = 20).shouldBeInstanceOf<Utils.OverflowMap>()
                combined shouldBe
                    mapOf(
                        "9007199254740991" to "x",
                        "9007199254740992" to "kept",
                        "9007199254740993" to "y",
                    )
                combined.maxIndex shouldBe 9_007_199_254_740_993L
                (9_007_199_254_740_993L in (combined.generatedIndices ?: emptySet())) shouldBe true

                // Direct explicit-key-before-shift
                val beforeShift =
                    Utils.OverflowMap().apply {
                        this["9007199254740991"] = "x"
                        this["9007199254740992"] = "kept"
                        maxIndex = 9_007_199_254_740_991L
                    }
                beforeShift["0"] = "zero"
                val shiftedExplicit =
                    Utils.merge("s", beforeShift).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedExplicit shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "9007199254740992" to "kept",
                        "9007199254740993" to "x",
                    )
                shiftedExplicit.maxIndex shouldBe 9_007_199_254_740_993L

                // Direct append-then-shift (exact order, zero swaps)
                val baseOv =
                    Utils.OverflowMap().apply {
                        this["9007199254740991"] = "x"
                        maxIndex = 9_007_199_254_740_991L
                    }
                val appended = Utils.merge(baseOv, "y").shouldBeInstanceOf<Utils.OverflowMap>()
                appended shouldBe mapOf("9007199254740991" to "x", "9007199254740992" to "y")
                appended.generatedIndices shouldBe setOf(9_007_199_254_740_992L)

                appended["0"] = "zero"
                val shiftedAppend =
                    Utils.merge("s", appended).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedAppend shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "9007199254740992" to "x",
                        "9007199254740993" to "y",
                    )
                shiftedAppend.maxIndex shouldBe 9_007_199_254_740_993L
                shiftedAppend.generatedIndices shouldBe
                    setOf(9_007_199_254_740_992L, 9_007_199_254_740_993L)

                // Direct explicit-key + append + shift
                val explicitAndAppended =
                    Utils.merge(
                            Utils.OverflowMap().apply {
                                this["9007199254740991"] = "x"
                                this["9007199254740992"] = "kept"
                                maxIndex = 9_007_199_254_740_991L
                            },
                            "y",
                        )
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                explicitAndAppended["0"] = "zero"
                val shiftedCombo =
                    Utils.merge("s", explicitAndAppended).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedCombo shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "9007199254740992" to "kept",
                        "9007199254740993" to "x",
                        "9007199254740994" to "y",
                    )

                // Direct mixed overflow map with 4,301-digit explicit key + append + shift
                val hugeKey = "9".repeat(4301)
                val hugeOv =
                    Utils.OverflowMap().apply {
                        this["9007199254740991"] = "x"
                        this[hugeKey] = "big"
                        maxIndex = 9_007_199_254_740_991L
                    }
                val hugeAppended = Utils.merge(hugeOv, "y").shouldBeInstanceOf<Utils.OverflowMap>()
                hugeAppended["0"] = "zero"
                val hugeShifted =
                    Utils.merge("s", hugeAppended).shouldBeInstanceOf<Utils.OverflowMap>()
                hugeShifted shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "9007199254740992" to "x",
                        "9007199254740993" to "y",
                        hugeKey to "big",
                    )

                // Lazy lastAssignedDest cursor accepts final destination at Long.MAX_VALUE
                val nearLongMax =
                    Utils.OverflowMap().apply {
                        val penult = Long.MAX_VALUE - 1L
                        this[penult.toString()] = "edge"
                        maxIndex = penult
                        addGeneratedIndex(penult)
                    }
                nearLongMax["0"] = "zero"
                val shiftedMax =
                    Utils.merge("s", nearLongMax).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedMax shouldBe
                    mapOf("0" to "s", "1" to "zero", Long.MAX_VALUE.toString() to "edge")
                shiftedMax.maxIndex shouldBe Long.MAX_VALUE
            }

            test("compact invalidates generated provenance before explicit reinsert and shift") {
                val ov =
                    Utils.OverflowMap().apply {
                        this["9007199254740991"] = "x"
                        maxIndex = 9_007_199_254_740_991L
                    }
                Utils.combine(ov, Undefined(), limit = 20)

                // Explicit BEFORE-compact assertions
                ov.containsKey("9007199254740992") shouldBe true
                (9_007_199_254_740_992L in (ov.generatedIndices ?: emptySet())) shouldBe true

                Utils.compact(mutableMapOf("a" to ov))

                // Explicit AFTER-compact assertions
                ov.containsKey("9007199254740992") shouldBe false
                (9_007_199_254_740_992L in (ov.generatedIndices ?: emptySet())) shouldBe false

                val reinserted =
                    Utils.merge(ov, mapOf("9007199254740992" to "explicit"))
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                reinserted["0"] = "zero"
                val shifted = Utils.merge("s", reinserted).shouldBeInstanceOf<Utils.OverflowMap>()
                shifted shouldBe
                    mapOf(
                        "0" to "s",
                        "1" to "zero",
                        "9007199254740992" to "explicit",
                        "9007199254740993" to "x",
                    )
            }

            test("overflow map view removals keep reinserted keys explicit") {
                val key = "9007199254740992"
                for (remove in
                    listOf<(MutableMap<String, Any?>) -> Boolean>(
                        { it.keys.remove(key) },
                        { it.entries.removeIf { entry -> entry.key == key } },
                        { it.values.remove("y") },
                    )) {
                    val overflow =
                        decode("a[0]=zero&a[9007199254740991]=x&a=y")["a"].shouldBeInstanceOf<
                            MutableMap<String, Any?>,
                        >()
                    remove(overflow) shouldBe true
                    overflow[key] = "explicit"

                    val decoded = decode(linkedMapOf("a" to "s", "[a]" to overflow))
                    decoded["a"] shouldBe
                        mapOf(
                            "0" to "s",
                            "1" to "zero",
                            key to "explicit",
                            "9007199254740993" to "x",
                        )
                }
            }

            test(
                "overflow views preserve provenance on failed removal and clear it on matching removal",
            ) {
                val generated = "9007199254740992"
                val overflow =
                    decode("a[9007199254740991]=x&a=y")["a"].shouldBeInstanceOf<Utils.OverflowMap>()
                val entry = SimpleEntry<Any?, Any?>(generated, "y")
                overflow.keys.contains(generated) shouldBe true
                overflow.values.contains("y") shouldBe true
                overflow.entries.contains(entry) shouldBe true
                overflow.entries.remove(SimpleEntry(generated, "wrong")) shouldBe false
                overflow.remove(generated, "wrong") shouldBe false
                Utils.getOverflowGeneratedIndices(overflow) shouldBe setOf(9_007_199_254_740_992L)
                overflow.entries.remove(entry) shouldBe true
                overflow.entries.contains(entry) shouldBe false
                Utils.getOverflowGeneratedIndices(overflow) shouldBe emptySet<Long>()
            }

            test("clearing each backed view drops generated overflow metadata") {
                for (view in
                    listOf<(Utils.OverflowMap) -> MutableCollection<*>>(
                        { it.keys },
                        { it.entries },
                        { it.values },
                    )) {
                    val overflow =
                        decode("a[9007199254740991]=x&a=y")["a"].shouldBeInstanceOf<
                            Utils.OverflowMap,
                        >()
                    val entries = view(overflow)
                    entries.size shouldBe 2
                    entries.clear()
                    entries.isEmpty() shouldBe true
                    overflow.isEmpty() shouldBe true
                    Utils.getOverflowGeneratedIndices(overflow) shouldBe emptySet<Long>()
                }
            }

            test("compaction forgets generated overflow provenance for a removed identity key") {
                val generated = "9007199254740992"
                val overflow =
                    decode("a[9007199254740991]=x&a=y")["a"].shouldBeInstanceOf<Utils.OverflowMap>()
                val explicit = String(generated.toCharArray())
                val other = IdentityHashMap<Any?, Any?>().apply { put(explicit, "explicit") }
                val identity =
                    Utils.merge(overflow, other).shouldBeInstanceOf<IdentityHashMap<Any?, Any?>>()
                val generatedKey = identity.entries.single { it.value == "y" }.key
                identity[generatedKey] = Undefined()

                val compacted =
                    decode(mapOf("a" to identity))["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                compacted[explicit] shouldBe "explicit"
                compacted.containsKey(generatedKey) shouldBe false
                Utils.getOverflowGeneratedIndices(compacted) shouldBe emptySet<Long>()
                Utils.getOverflowGeneratedKeyRefs(compacted) shouldBe emptySet<String>()
                identity[generatedKey].shouldBeInstanceOf<Undefined>()
            }

            test(
                "per-reference generated provenance on pure IdentityHashMap survives two consecutive shifts",
            ) {
                val baseOv =
                    Utils.OverflowMap().apply {
                        this["0"] = "zero"
                        this["9007199254740991"] = "x"
                        maxIndex = 9_007_199_254_740_991L
                    }
                val appended = Utils.merge(baseOv, "y").shouldBeInstanceOf<Utils.OverflowMap>()

                val explicitKeyRef = String("9007199254740992".toCharArray())
                val idExplicit = IdentityHashMap<Any?, Any?>().apply { put(explicitKeyRef, "kept") }

                val mergedId =
                    Utils.merge(appended, idExplicit).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                mergedId.size shouldBe 4
                mergedId[explicitKeyRef] shouldBe "kept"

                // Shift 1 with "s1"
                val shift1 = Utils.merge("s1", mergedId).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                shift1.size shouldBe 5
                shift1[explicitKeyRef] shouldBe "kept"
                shift1.entries.first { it.key == "0" }.value shouldBe "s1"
                shift1.entries.first { it.key == "9007199254740993" }.value shouldBe "x"
                shift1.entries.first { it.key == "9007199254740994" }.value shouldBe "y"

                // Shift 2 with "s2" (proves destKeyByEntryPos ref was reused in
                // resultGeneratedKeyRefs)
                val shift2 = Utils.merge("s2", shift1).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                shift2.size shouldBe 6
                shift2[explicitKeyRef] shouldBe "kept"
                shift2.entries.first { it.key == "0" }.value shouldBe "s2"
                shift2.entries.first { it.key == "1" }.value shouldBe "s1"
                shift2.entries.first { it.key == "2" }.value shouldBe "zero"
                shift2.entries.first { it.key == "9007199254740994" }.value shouldBe "x"
                shift2.entries.first { it.key == "9007199254740995" }.value shouldBe "y"
            }

            test(
                "hostile comparators widen safely on append and shift without infinite loops or overwrites",
            ) {
                // Constant-0 comparator TreeMap terminates in 1 probe and widens to OverflowMap
                val zeroTree = TreeMap<Any?, Any?> { _, _ -> 0 }.apply { put("21", "x") }
                Utils.setOverflowMeta(zeroTree, 21L)
                val appendedZero =
                    Utils.merge(zeroTree, "y").shouldBeInstanceOf<Utils.OverflowMap>()
                appendedZero shouldBe mapOf("21" to "x", "22" to "y")
                appendedZero.maxIndex shouldBe 22L

                // Numeric-equivalence comparator TreeMap ("022" == "22" under comparator)
                val numCmp =
                    Comparator<Any?> { a, b ->
                        val sa = a.toString()
                        val sb = b.toString()
                        val na = sa.toLongOrNull()
                        val nb = sb.toLongOrNull()
                        if (na != null && nb != null) na.compareTo(nb) else sa.compareTo(sb)
                    }
                val numTree = TreeMap<Any?, Any?>(numCmp).apply { put("022", "kept") }
                val ov21 =
                    Utils.OverflowMap().apply {
                        this["21"] = "x"
                        maxIndex = 21L
                    }
                val mergedNumTree = Utils.merge(ov21, numTree).shouldBeInstanceOf<TreeMap<*, *>>()
                Utils.isOverflow(mergedNumTree) shouldBe true
                val appendedNum =
                    Utils.merge(mergedNumTree, "y").shouldBeInstanceOf<Utils.OverflowMap>()
                appendedNum shouldBe mapOf("21" to "x", "022" to "kept", "22" to "y")
                appendedNum.maxIndex shouldBe 22L

                // Shift on numeric-equivalence overflow TreeMap widens cleanly without overwriting
                // "022"
                val numShiftSrc =
                    TreeMap<Any?, Any?>(numCmp).apply {
                        put("0", "zero")
                        put("21", "x")
                        put("022", "kept")
                    }
                Utils.setOverflowMeta(numShiftSrc, 21L)
                val shiftedNum =
                    Utils.merge("s", numShiftSrc).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedNum shouldBe mapOf("0" to "s", "1" to "zero", "22" to "x", "022" to "kept")
                shiftedNum.maxIndex shouldBe 22L

                // Empty TreeMap with strict Box-only comparator throws CCE on first put("0") and
                // widens
                val strictBoxCmp =
                    Comparator<Any?> { a, b ->
                        (a as EqualBox).order.compareTo((b as EqualBox).order)
                    }
                val emptyBoxTree = TreeMap<Any?, Any?>(strictBoxCmp)
                Utils.setOverflowMeta(emptyBoxTree, 20L)
                val shiftedEmptyBox =
                    Utils.merge("s", emptyBoxTree).shouldBeInstanceOf<Utils.OverflowMap>()
                shiftedEmptyBox shouldBe mapOf("0" to "s")
                // no key 0 in the source, so the saved index is not shifted (qs 6.17.2)
                shiftedEmptyBox.maxIndex shouldBe 20L

                // Mixed numeric-comparator + two comparator-distinct equals-equal Box keys shift
                // widening
                val b1 = EqualBox("k", 1)
                val b2 = EqualBox("k", 2)
                val mixedCmp =
                    Comparator<Any?> { a, b ->
                        when {
                            a is String && b is String -> {
                                val na = a.toLongOrNull()
                                val nb = b.toLongOrNull()
                                if (na != null && nb != null) na.compareTo(nb) else a.compareTo(b)
                            }
                            a is EqualBox && b is EqualBox -> a.order.compareTo(b.order)
                            a is String && b is EqualBox -> -1
                            a is EqualBox && b is String -> 1
                            else -> throw ClassCastException()
                        }
                    }
                val mixedTree =
                    TreeMap<Any?, Any?>(mixedCmp).apply {
                        put("0", "zero")
                        put("21", "x")
                        put("022", "kept")
                        put(b1, "first")
                        put(b2, "second")
                    }
                Utils.setOverflowMeta(mixedTree, 21L)
                val shiftedMixed =
                    Utils.merge("s", mixedTree).shouldBeInstanceOf<Utils.HybridIdentityMap>()
                Utils.isOverflow(shiftedMixed) shouldBe true
                shiftedMixed.size shouldBe 6
                shiftedMixed["0"] shouldBe "s"
                shiftedMixed["1"] shouldBe "zero"
                shiftedMixed["22"] shouldBe "x"
                shiftedMixed["022"] shouldBe "kept"
                shiftedMixed[b1] shouldBe "first"
                shiftedMixed[b2] shouldBe "second"
                Utils.getOverflowMaxIndex(shiftedMixed) shouldBe 22L
            }

            test(
                "U21 sparse overflow omits Undefined holes and colliding nested lists merge recursively",
            ) {
                val listScalarOv =
                    Utils.merge(listOf(Undefined(), "x"), "y", DecodeOptions(listLimit = 1))
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                listScalarOv shouldBe mapOf("1" to "x", "2" to "y")
                listScalarOv.maxIndex shouldBe 2L

                val listListOv =
                    Utils.merge(
                            listOf(Undefined(), "x", Undefined(), "y"),
                            listOf("z"),
                            DecodeOptions(listLimit = 2),
                        )
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                listListOv shouldBe mapOf("0" to "z", "1" to "x", "3" to "y")
                listListOv.maxIndex shouldBe 3L

                Utils.merge(listOf(listOf("a")), listOf(listOf("b"))) shouldBe
                    listOf(listOf("a", "b"))
            }

            test("compact removes Undefined entries from IdentityHashMap without throwing") {
                val idPlain =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(String("a".toCharArray()), Undefined())
                        put(String("b".toCharArray()), "kept")
                    }
                val decodedPlain = decode(mapOf("m" to idPlain))
                val outPlain = decodedPlain["m"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                outPlain.size shouldBe 1
                outPlain.values.single() shouldBe "kept"

                // Generated overflow key holding Undefined in IdentityHashMap
                val idOv =
                    IdentityHashMap<Any?, Any?>().apply {
                        put(String("9007199254740991".toCharArray()), "x")
                    }
                Utils.setOverflowMeta(idOv, 9_007_199_254_740_991L)
                @Suppress("UNCHECKED_CAST")
                val appendedUndef =
                    Utils.merge(idOv, Undefined()).shouldBeInstanceOf<IdentityHashMap<*, *>>()
                        as IdentityHashMap<Any?, Any?>
                // Put an explicit generated key with Undefined and compact directly
                val genKey = String("9007199254740992".toCharArray())
                appendedUndef[genKey] = Undefined()
                val genSet = linkedSetOf(9_007_199_254_740_992L)
                val genRefs =
                    java.util.Collections.newSetFromMap(IdentityHashMap<String, Boolean>()).apply {
                        add(genKey)
                    }
                Utils.setOverflowMeta(appendedUndef, 9_007_199_254_740_992L, genSet, genRefs)
                val root = mutableMapOf<String, Any?>("ov" to appendedUndef)
                Utils.compact(root)
                appendedUndef.size shouldBe 1
                Utils.getOverflowGeneratedIndices(appendedUndef).isNullOrEmpty() shouldBe true
            }
        }
    })
