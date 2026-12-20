package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

class StageBM15OverflowCollisionSpec :
    DescribeSpec({
        val base = 9_007_199_254_740_991L
        fun k(offset: Long): String = (base + offset).toString()

        fun valueDecoder(replacements: Map<String, () -> Any?>) = Decoder { value, _, kind ->
            if (kind == DecodeKind.VALUE && value != null && value in replacements) {
                replacements.getValue(value)()
            } else {
                value
            }
        }

        fun overflow(maxIndex: Long, vararg pairs: Pair<Any?, Any?>): Utils.OverflowMap {
            val map = Utils.OverflowMap()
            for ((key, value) in pairs) map[key] = value
            map.maxIndex = maxIndex
            return map
        }

        @Suppress("UNCHECKED_CAST")
        fun decodedList(query: String): MutableMap<Any?, Any?> {
            val value = decode(query, DecodeOptions(listLimit = 1))["a"]
            Utils.isOverflow(value) shouldBe true
            return value as MutableMap<Any?, Any?>
        }

        // `a[MAX_SAFE]=x&a=y`: `y` lands on the generated slot `MAX_SAFE + 1`.
        fun left(): MutableMap<Any?, Any?> = decodedList("a[$base]=x&a=y")

        fun decodeSpread(query: String, replacements: Map<String, () -> Any?>): Map<*, *> =
            decode(query, DecodeOptions(listLimit = 1, decoder = valueDecoder(replacements)))["a"]
                as Map<*, *>

        fun generated(map: Map<*, *>): Set<Long> =
            Utils.getOverflowGeneratedIndices(map)?.toSet() ?: emptySet()

        describe("public a=L&a=R1 (explicit key meets a live generated slot)") {
            fun r1(): MutableMap<Any?, Any?> = decodedList("a[$base]=z&a[${k(1)}]=kept")

            it("keeps the explicit key and relocates the displaced generated value") {
                val result = decodeSpread("a=L&a=R1", mapOf("L" to ::left, "R1" to ::r1))
                result shouldBe
                    mapOf(
                        k(0) to "x",
                        k(1) to "kept",
                        k(2) to "y",
                        "18014398509481984" to "z",
                    )
                result.size shouldBe 4
                generated(result) shouldBe setOf(base + 2, 18_014_398_509_481_984L)
                Utils.getOverflowMaxIndex(result) shouldBe 18_014_398_509_481_984L
            }

            it("no longer treats the explicit key as generated on a later spread") {
                @Suppress("UNCHECKED_CAST")
                val merged = Utils.combine(left(), r1(), 1) as MutableMap<Any?, Any?>
                val next =
                    Utils.combine(merged, overflow(-1L, k(1) to "over", k(2) to "e"), 1)
                        as Map<*, *>
                next shouldBe
                    mapOf(
                        k(0) to "x",
                        k(1) to "over",
                        k(2) to "e",
                        "18014398509481984" to "z",
                        "18014398509481985" to "y",
                    )
                generated(next) shouldBe setOf(18_014_398_509_481_984L, 18_014_398_509_481_985L)
            }

            it("appends a later value above every slot") {
                val result = decodeSpread("a=L&a=R1&a=after", mapOf("L" to ::left, "R1" to ::r1))
                result.size shouldBe 5
                result["18014398509481985"] shouldBe "after"
            }
        }

        describe("public a=L&a=R2&a=after") {
            it("preserves all five values") {
                val r2 = { decodedList("a[21]=rx&a[${k(1)}]=rz") }
                val result = decodeSpread("a=L&a=R2&a=after", mapOf("L" to ::left, "R2" to r2))
                result shouldBe
                    mapOf(
                        k(0) to "x",
                        k(1) to "rz",
                        k(2) to "y",
                        k(23) to "rx",
                        k(24) to "after",
                    )
                result.keys.toList().takeLast(1) shouldBe listOf(k(24))
                generated(result) shouldBe setOf(base + 2, base + 23, base + 24)
            }
        }

        describe("an incoming explicit key at the proposed relocation slot") {
            listOf(
                    "forward" to listOf(k(1) to "e1", k(2) to "e2", "21" to "rx"),
                    "reversed" to listOf("21" to "rx", k(2) to "e2", k(1) to "e1"),
                )
                .forEach { (order, pairs) ->
                    it("skips the reserved slot ($order source order)") {
                        val r = { overflow(21L, *pairs.toTypedArray()) }
                        val result = decodeSpread("a=L&a=R&a=tail", mapOf("L" to ::left, "R" to r))
                        result shouldBe
                            mapOf(
                                k(0) to "x",
                                k(1) to "e1",
                                k(2) to "e2",
                                k(3) to "y",
                                k(23) to "rx",
                                k(24) to "tail",
                            )
                        generated(result) shouldBe setOf(base + 3, base + 23, base + 24)
                    }
                }
        }

        describe("several displaced generated slots") {
            it("relocates them in ascending order whatever the source order") {
                val l = Utils.combine(left(), "y2", 1) as Map<*, *>
                l shouldBe mapOf(k(0) to "x", k(1) to "y", k(2) to "y2")
                generated(l) shouldBe setOf(base + 1, base + 2)
                val r =
                    overflow(
                        2L,
                        k(3) to "block",
                        k(2) to "exp2",
                        k(1) to "exp1",
                        "0" to "r0",
                        "2" to "r2",
                    )
                val result = Utils.combine(l, r, 1) as Map<*, *>
                result shouldBe
                    mapOf(
                        k(0) to "x",
                        k(1) to "exp1",
                        k(2) to "exp2",
                        k(3) to "block",
                        k(4) to "y",
                        k(5) to "y2",
                        k(6) to "r0",
                        k(7) to "r2",
                    )
                generated(result) shouldBe setOf(base + 4, base + 5, base + 6, base + 7)
                Utils.getOverflowMaxIndex(result) shouldBe base + 7
            }
        }

        describe("a deleted and reinserted key") {
            it("is explicit, so an incoming explicit key overwrites it") {
                val l = left()
                l.remove(k(1))
                l[k(1)] = "reinserted"
                generated(l) shouldBe emptySet()
                val result = Utils.combine(l, overflow(-1L, k(1) to "exp"), 1) as Map<*, *>
                result shouldBe mapOf(k(0) to "x", k(1) to "exp")
            }
        }

        describe("explicit-vs-explicit collision") {
            it("overwrites without relocating") {
                val l = decodedList("a[$base]=x&a[${k(1)}]=l")
                val result = Utils.combine(l, overflow(-1L, k(1) to "r"), 1) as Map<*, *>
                result shouldBe mapOf(k(0) to "x", k(1) to "r")
                generated(result) shouldBe emptySet()
            }
        }

        describe("special target map types") {
            fun identityTarget(
                generatedKey: String,
            ): Pair<IdentityHashMap<Any?, Any?>, MutableSet<String>> {
                val target = IdentityHashMap<Any?, Any?>()
                target[k(0)] = "x"
                target[generatedKey] = "y"
                val refs = Collections.newSetFromMap(IdentityHashMap<String, Boolean>())
                refs.add(generatedKey)
                Utils.setOverflowMeta(target, base + 1, linkedSetOf(base + 1), refs)
                return target to refs
            }

            it("relocates in an IdentityHashMap with distinct equal-text key instances") {
                val generatedKey = String(k(1).toCharArray())
                val explicitKey = String(k(1).toCharArray())
                val (target, _) = identityTarget(generatedKey)
                val objectKey = Any()
                target[objectKey] = "o"
                val source = overflow(0L, explicitKey to "e", "0" to "r0", null to "n")
                val result = Utils.combine(target, source, 1) as Map<*, *>
                result shouldBeSameInstanceAs target
                result.size shouldBe 6
                result[objectKey] shouldBe "o"
                result[null] shouldBe "n"
                result.keys.any { it === generatedKey } shouldBe false
                result.keys.any { it === explicitKey } shouldBe true
                result[explicitKey] shouldBe "e"
                result.entries.single { it.key == k(2) }.value shouldBe "y"
                result.entries.single { it.key == k(3) }.value shouldBe "r0"
                generated(result) shouldBe setOf(base + 2, base + 3)
                val refs = Utils.getOverflowGeneratedKeyRefs(result)!!
                refs.size shouldBe 2
                refs.any { it === generatedKey || it === explicitKey } shouldBe false
                refs.forEach { ref -> result.keys.any { it === ref } shouldBe true }
            }

            it("clears provenance when the explicit key is the same instance") {
                val shared = String(k(1).toCharArray())
                val (target, _) = identityTarget(shared)
                val result = Utils.combine(target, overflow(-1L, shared to "e"), 1) as Map<*, *>
                result.size shouldBe 3
                result[shared] shouldBe "e"
                result.entries.single { it.key == k(2) }.value shouldBe "y"
                generated(result) shouldBe setOf(base + 2)
                Utils.getOverflowGeneratedKeyRefs(result)!!.any { it === shared } shouldBe false
            }

            it("overwrites an explicit IdentityHashMap key without relocating") {
                val explicitKey = String(k(1).toCharArray())
                val target = IdentityHashMap<Any?, Any?>()
                target[k(0)] = "x"
                target[explicitKey] = "l"
                Utils.setOverflowMeta(target, base + 1)
                val result =
                    Utils.combine(target, overflow(-1L, explicitKey to "r"), 1) as Map<*, *>
                result.size shouldBe 2
                result[explicitKey] shouldBe "r"
                generated(result) shouldBe emptySet()
            }

            it("relocates in a TreeMap") {
                val target = TreeMap<Any?, Any?>()
                target[k(0)] = "x"
                target[k(1)] = "y"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(
                    target as MutableMap<Any?, Any?>,
                    base + 1,
                    linkedSetOf(base + 1),
                )
                val source = overflow(0L, k(1) to "e", "0" to "r0")
                val result = Utils.combine(target, source, 1) as Map<*, *>
                result shouldBeSameInstanceAs target
                result shouldBe mapOf(k(0) to "x", k(1) to "e", k(2) to "y", k(3) to "r0")
                generated(result) shouldBe setOf(base + 2, base + 3)
                Utils.getOverflowMaxIndex(result) shouldBe base + 3
            }

            it("keeps relocated provenance when a TreeMap widens on a later explicit key") {
                val target = TreeMap<Any?, Any?>()
                target[k(0)] = "x"
                target[k(1)] = "y"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(
                    target as MutableMap<Any?, Any?>,
                    base + 1,
                    linkedSetOf(base + 1),
                )
                val source = overflow(0L, k(1) to "e", "0" to "r0", null to "n")
                val result = Utils.combine(target, source, 1) as Map<*, *>
                (result is TreeMap<*, *>) shouldBe false
                result shouldBe
                    mapOf(k(0) to "x", k(1) to "e", k(2) to "y", k(3) to "r0", null to "n")
                generated(result) shouldBe setOf(base + 2, base + 3)
                Utils.getOverflowMaxIndex(result) shouldBe base + 3
                // Widening happens before mutation, so the original TreeMap stays untouched.
                target shouldBe mapOf(k(0) to "x", k(1) to "y")
                generated(target) shouldBe setOf(base + 1)
            }

            it(
                "widens before mutating when a TreeMap comparator coalesces explicit and relocated keys",
            ) {
                listOf(
                        "forward" to listOf(k(1) to "e", "0" to "z"),
                        "reversed" to listOf("0" to "z", k(1) to "e"),
                    )
                    .forEach { (_, pairs) ->
                        val target =
                            TreeMap<Any?, Any?>(
                                compareBy { if (it == k(2)) k(1) else it.toString() },
                            )
                        target[k(0)] = "x"
                        target[k(1)] = "y"
                        @Suppress("UNCHECKED_CAST")
                        Utils.setOverflowMeta(
                            target as MutableMap<Any?, Any?>,
                            base + 1,
                            linkedSetOf(base + 1),
                        )

                        val result =
                            Utils.combine(target, overflow(0L, *pairs.toTypedArray()), 1)
                                as Map<*, *>
                        (result is TreeMap<*, *>) shouldBe false
                        result shouldBe mapOf(k(0) to "x", k(1) to "e", k(2) to "y", k(3) to "z")
                        generated(result) shouldBe setOf(base + 2, base + 3)
                        Utils.getOverflowMaxIndex(result) shouldBe base + 3
                        target shouldBe mapOf(k(0) to "x", k(1) to "y")
                        generated(target) shouldBe setOf(base + 1)

                        val follow =
                            Utils.combine(
                                result,
                                overflow(-1L, k(1) to "over", k(2) to "e2"),
                                1,
                            ) as Map<*, *>
                        follow shouldBe
                            mapOf(
                                k(0) to "x",
                                k(1) to "over",
                                k(2) to "e2",
                                k(3) to "z",
                                k(4) to "y",
                            )
                        generated(follow) shouldBe setOf(base + 3, base + 4)
                    }
            }

            it("widens when a TreeMap comparator coalesces surviving, relocated, or shifted keys") {
                // Incoming explicit key coalesces with a non-displaced surviving generated key.
                val survivingTarget =
                    TreeMap<Any?, Any?>(compareBy { if (it == k(2)) k(1) else it.toString() })
                survivingTarget[k(0)] = "x"
                survivingTarget[k(2)] = "y"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(
                    survivingTarget as MutableMap<Any?, Any?>,
                    base + 2,
                    linkedSetOf(base + 2),
                )
                val survivingRes =
                    Utils.combine(survivingTarget, overflow(-1L, k(1) to "e"), 1) as Map<*, *>
                (survivingRes is TreeMap<*, *>) shouldBe false
                survivingRes shouldBe mapOf(k(0) to "x", k(1) to "e", k(2) to "y")
                generated(survivingRes) shouldBe setOf(base + 2)

                // Relocated slot coalesces with a surviving key (k(2) compares equal to k(0)).
                val relocTarget =
                    TreeMap<Any?, Any?>(compareBy { if (it == k(2)) k(0) else it.toString() })
                relocTarget[k(0)] = "x"
                relocTarget[k(1)] = "y"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(
                    relocTarget as MutableMap<Any?, Any?>,
                    base + 1,
                    linkedSetOf(base + 1),
                )
                val relocRes =
                    Utils.combine(relocTarget, overflow(-1L, k(1) to "e"), 1) as Map<*, *>
                (relocRes is TreeMap<*, *>) shouldBe false
                relocRes shouldBe mapOf(k(0) to "x", k(1) to "e", k(2) to "y")
                generated(relocRes) shouldBe setOf(base + 2)

                // Shifted destination coalesces with a surviving key (k(2) compares equal to k(0)).
                val shiftTarget =
                    TreeMap<Any?, Any?>(compareBy { if (it == k(2)) k(0) else it.toString() })
                shiftTarget[k(0)] = "x"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(shiftTarget as MutableMap<Any?, Any?>, base + 1)
                val shiftRes = Utils.combine(shiftTarget, overflow(0L, "0" to "z"), 1) as Map<*, *>
                (shiftRes is TreeMap<*, *>) shouldBe false
                shiftRes shouldBe mapOf(k(0) to "x", k(2) to "z")
                generated(shiftRes) shouldBe setOf(base + 2)

                // Incompatible key type triggers ClassCastException preflight widening.
                val castTarget = TreeMap<Any?, Any?>()
                castTarget[k(0)] = "x"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(castTarget as MutableMap<Any?, Any?>, base)
                val castRes = Utils.combine(castTarget, overflow(-1L, 42 to "num"), 1) as Map<*, *>
                (castRes is TreeMap<*, *>) shouldBe false
                castRes shouldBe mapOf(k(0) to "x", 42 to "num")

                // Same explicit key overwrite in a compatible TreeMap stays in place.
                val sameTarget = TreeMap<Any?, Any?>()
                sameTarget[k(0)] = "x"
                sameTarget[k(1)] = "old"
                @Suppress("UNCHECKED_CAST")
                Utils.setOverflowMeta(sameTarget as MutableMap<Any?, Any?>, base + 1)
                val sameRes =
                    Utils.combine(sameTarget, overflow(-1L, k(1) to "new"), 1) as Map<*, *>
                sameRes shouldBeSameInstanceAs sameTarget
                sameRes shouldBe mapOf(k(0) to "x", k(1) to "new")
            }
        }

        describe("checked arithmetic at Long.MAX_VALUE") {
            val maxMinusOne = (Long.MAX_VALUE - 1L).toString()
            val max = Long.MAX_VALUE.toString()

            fun boundaryTarget(): Utils.OverflowMap {
                val target = overflow(Long.MAX_VALUE - 1L, maxMinusOne to "y")
                target.addGeneratedIndex(Long.MAX_VALUE - 1L)
                return target
            }

            fun assertUntouched(target: Utils.OverflowMap) {
                target shouldBe mapOf(maxMinusOne to "y")
                target.maxIndex shouldBe Long.MAX_VALUE - 1L
                generated(target) shouldBe setOf(Long.MAX_VALUE - 1L)
            }

            it("throws before mutating when the relocation overflows") {
                val target = boundaryTarget()
                shouldThrow<ArithmeticException> {
                    Utils.combine(target, overflow(-1L, maxMinusOne to "e1", max to "e2"), 1)
                }
                assertUntouched(target)
            }

            it("throws before mutating when the shift overflows past a relocation") {
                val target = boundaryTarget()
                shouldThrow<ArithmeticException> {
                    Utils.combine(target, overflow(0L, maxMinusOne to "e1", "0" to "r0"), 1)
                }
                assertUntouched(target)
            }
        }
    })
