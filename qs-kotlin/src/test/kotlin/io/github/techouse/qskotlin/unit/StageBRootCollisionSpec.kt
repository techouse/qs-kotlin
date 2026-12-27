package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith

class StageBRootCollisionSpec :
    DescribeSpec({
        fun valueDecoder(replacements: Map<String, () -> Any?>) = Decoder { value, _, kind ->
            if (kind == DecodeKind.VALUE && value != null && value in replacements) {
                replacements.getValue(value)()
            } else {
                value
            }
        }

        describe("a top-level [] chain colliding with a flat numeric root (9048)") {
            it("merges a bracketed index with the flat key in either order") {
                decode("[][1]=x&1=y") shouldBe mapOf("1" to listOf("y", "x"))
                decode("1=y&[][1]=x") shouldBe mapOf("1" to listOf("y", "x"))
                decode("[][1]=x&[][1][]=z&1=y") shouldBe mapOf("1" to listOf("y", "x", "z"))
            }

            it("keeps every colliding slot of mixed [] and [n] chains") {
                decode("[]=a&[][1]=b&[][2]=c&1=y&2=z") shouldBe
                    mapOf("0" to "a", "1" to listOf("y", "b"), "2" to listOf("z", "c"))
            }

            it("collides on indices beyond the list limit") {
                val expected = mapOf("0" to "z", "25" to listOf("y", "x"))
                decode("[][25]=x&25=y&0=z") shouldBe expected
                decode("[][25]=x&25=y&0=z", DecodeOptions(listLimit = 20)) shouldBe expected
            }

            it("uses the first non-empty segment after leading [] segments") {
                decode("[][][1]=x&1=y&0=z") shouldBe mapOf("0" to "z", "1" to listOf("y", "x"))
            }

            it("treats encoded brackets and dot notation the same") {
                decode("%5B%5D[1]=x&1=y") shouldBe mapOf("1" to listOf("y", "x"))
                decode("[].1=x&1=y", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("1" to listOf("y", "x"))
                decode("[][].1=x&1=y", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("1" to listOf("y", "x"))
            }
        }

        describe("repeated all-empty [] chains") {
            it("collide with every flat index they fill") {
                val expected = mapOf("0" to "x", "1" to listOf("y", "b"))
                decode("[][]=x&[][]=b&1=y") shouldBe expected
                decode("[][][]=x&[][][]=b&1=y") shouldBe expected
                decode("%5B%5D%5B%5D=x&%5B%5D%5B%5D=b&1=y") shouldBe expected
            }

            it("still collide when the first value is empty") {
                decode("[][]=&[][]=b&1=y", DecodeOptions(allowEmptyLists = true)) shouldBe
                    mapOf("0" to "", "1" to listOf("y", "b"))
                decode("[][]&[][]=b&1=y", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("0" to null, "1" to listOf("y", "b"))
            }

            it("contribute no root for a single empty list") {
                val result = decode("z=z&[]=&0=y", DecodeOptions(allowEmptyLists = true))
                result shouldBe mapOf("z" to "z", "0" to "y")
                result.keys.toList() shouldBe listOf("z", "0")
            }
        }

        describe("interaction with plain and [] values sharing a key (0ca5fa89)") {
            it("keeps input order across the flat, [] and root-chain values") {
                decode("[][1]=x&1=y&1[]=z") shouldBe mapOf("1" to listOf("y", "z", "x"))
                decode("[]=a&[]=b&1=c&1[]=d") shouldBe
                    mapOf("0" to "a", "1" to listOf("c", "d", "b"))
                decode("[][]=x&[][]=b&1=y&1[]=z") shouldBe
                    mapOf("0" to "x", "1" to listOf("y", "z", "b"))
                decode("[]=a&[]=b&[]=c&2=y&2[]=z", DecodeOptions(listLimit = 1)) shouldBe
                    mapOf("0" to "a", "1" to "b", "2" to mapOf("0" to "y", "1" to "z", "2" to "c"))
                decode("[][1][a]=1&1=y&1[]=z") shouldBe
                    mapOf("1" to mapOf("0" to "y", "1" to "z", "a" to "1"))
            }
        }

        describe("root key ordering") {
            it("visits colliding array indices in ascending numeric order") {
                val result = decode("[][2]=a&[][1]=b&2=y&1=x")
                result.keys.toList() shouldBe listOf("1", "2")
                result shouldBe mapOf("1" to listOf("x", "b"), "2" to listOf("y", "a"))

                val prefixed = decode("z=1&[][2]=a&[][1]=b&2=y&1=x")
                prefixed.keys.toList() shouldBe listOf("1", "2", "z")
                prefixed shouldBe
                    mapOf("1" to listOf("x", "b"), "2" to listOf("y", "a"), "z" to "1")
            }

            it("does not move flat keys that only parseLists=false roots could reach") {
                val result = decode("z=z&[]=a&[]=b&1=x", DecodeOptions(parseLists = false))
                result.keys.toList() shouldBe listOf("z", "0", "1")
                result shouldBe mapOf("z" to "z", "0" to listOf("a", "b"), "1" to "x")
            }

            it("keeps insertion order for unrelated numeric keys") {
                val result = decode("z=1&2=a&1=b&a[b]=c")
                result.keys.toList() shouldBe listOf("z", "2", "1", "a")
                result shouldBe mapOf("z" to "1", "2" to "a", "1" to "b", "a" to mapOf("b" to "c"))
            }
        }

        describe("custom decoder values on [] chains") {
            it("treats a plain Map value as a single slot (GrFPV)") {
                val options =
                    DecodeOptions(decoder = valueDecoder(mapOf("B" to { mapOf("1" to "b") })))
                val result = decode("z=z&[]=B&1=x", options)
                result.keys.toList() shouldBe listOf("z", "0", "1")
                result shouldBe mapOf("z" to "z", "0" to mapOf("1" to "b"), "1" to "x")
            }

            it("keeps a decoded list nested and collides with the repeated chain slots") {
                val options =
                    DecodeOptions(
                        decoder = valueDecoder(mapOf("L" to { listOf("p", "q") }, "M" to { "r" })),
                    )
                decode("[][]=L&1=y&2=w", options) shouldBe
                    mapOf("0" to listOf("p", "q"), "1" to "y", "2" to "w")
                decode("[][]=L&[][]=M&1=y&2=w", options) shouldBe
                    mapOf("0" to listOf("p", "q"), "1" to listOf("y", "r"), "2" to "w")
            }

            it("collides with every index held by an overflow map") {
                val options =
                    DecodeOptions(
                        decoder =
                            valueDecoder(
                                mapOf(
                                    "O" to
                                        {
                                            Utils.OverflowMap().apply {
                                                put("0", "p")
                                                put("2", "q")
                                                maxIndex = 2
                                            }
                                        },
                                ),
                            ),
                    )
                decode("[][]=O&1=y&2=w", options) shouldBe
                    mapOf("0" to "p", "1" to "y", "2" to listOf("w", "q"))
            }

            it("does not iterate a one-shot Iterable while scanning roots") {
                var iterations = 0
                val oneShot = Iterable {
                    iterations++
                    check(iterations == 1) { "one-shot iterable reused" }
                    listOf("p", "q").iterator()
                }
                val options = DecodeOptions(decoder = valueDecoder(mapOf("I" to { oneShot })))
                decode("[]=I&1=y&0=w", options) shouldBe
                    mapOf("0" to listOf("w", "p", "q"), "1" to "y")
                iterations shouldBe 1
            }
        }

        describe("JavaScript array-index boundaries") {
            it("orders only indices below 2^32 - 1 first") {
                decode("[][4294967294]=x&4294967294=y") shouldBe
                    mapOf("4294967294" to listOf("y", "x"))
                decode("[][4294967295]=x&4294967295=y") shouldBe
                    mapOf("4294967295" to listOf("x", "y"))
                decode("[][9007199254740991]=x&9007199254740991=y") shouldBe
                    mapOf("9007199254740991" to listOf("x", "y"))
            }

            it("keeps the safe-index cap for bracketed roots") {
                decode("[][9007199254740992]=x") shouldBe
                    mapOf("0" to mapOf("9007199254740992" to "x"))
            }
        }

        describe("container shapes and limits") {
            it("merges collisions into overflow maps under small list limits") {
                decode("[][1]=x&1=y", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("1" to mapOf("0" to "y", "1" to "x"))
                decode("[][]=x&[][]=b&1=y", DecodeOptions(listLimit = 1)) shouldBe
                    mapOf("0" to "x", "1" to mapOf("0" to "y", "1" to "b"))
                decode("[][]=x&[][]=b&1=y", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("0" to "x", "1" to mapOf("0" to "y", "1" to "b"))
            }

            it("throws instead of dropping values under strict list limits") {
                shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "[][1]=x&1=y",
                            DecodeOptions(listLimit = 0, throwOnLimitExceeded = true),
                        )
                    }
                    .message shouldStartWith "List limit exceeded"
                shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "[][]=x&[][]=b&1=y",
                            DecodeOptions(listLimit = 1, throwOnLimitExceeded = true),
                        )
                    }
                    .message shouldStartWith "List limit exceeded"
                shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "[][]=x&[][]=b&1=y",
                            DecodeOptions(listLimit = 0, throwOnLimitExceeded = true),
                        )
                    }
                    .message shouldStartWith "List limit exceeded"
            }

            it("does not collide when lists are not parsed") {
                decode("[][1]=x&1=y", DecodeOptions(parseLists = false)) shouldBe
                    mapOf("0" to mapOf("1" to "x"), "1" to "y")
            }

            it("respects depth limits") {
                decode("[][1]=x&1=y&0=z", DecodeOptions(depth = 0)) shouldBe
                    mapOf("][1" to "x", "1" to "y", "0" to "z")
                decode("[][1]=x&1=y", DecodeOptions(depth = 1)) shouldBe
                    mapOf("0" to mapOf("[1]" to "x"), "1" to "y")
                decode("[][][1]=x&1=y", DecodeOptions(depth = 1)) shouldBe
                    mapOf("0" to mapOf("[][1]" to "x"), "1" to "y")
                shouldThrow<IndexOutOfBoundsException> {
                        decode("[][][1]=x&1=y", DecodeOptions(depth = 1, strictDepth = true))
                    }
                    .message shouldStartWith "Input depth exceeded"
            }

            it("keeps a strictNullHandling null in the collision") {
                decode("[][1]&1=y", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("1" to listOf("y", null))
            }

            it("merges nested and flat values under both strictMerge modes") {
                decode("[][1][a]=1&[][1]=x") shouldBe mapOf("1" to listOf(mapOf("a" to "1"), "x"))
                decode("[][1][a]=1&[][1]=x", DecodeOptions(strictMerge = false)) shouldBe
                    mapOf("1" to mapOf("a" to "1", "x" to true))
            }

            it("reports list limit errors in input order before depth errors") {
                shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[5]=1&[][1][2]=x",
                            DecodeOptions(
                                listLimit = 1,
                                throwOnLimitExceeded = true,
                                depth = 1,
                                strictDepth = true,
                            ),
                        )
                    }
                    .message shouldStartWith "List limit exceeded"
            }
        }

        describe("scaling") {
            it("handles many repeated chains and flat indices in linear time") {
                val n = 400
                val query =
                    (0 until n).joinToString("&") { "[][]=c$it" } +
                        "&" +
                        (0 until n).joinToString("&") { "$it=f$it" }
                val options = DecodeOptions(parameterLimit = 1000)

                decode(query, options)
                val start = System.nanoTime()
                val result = decode(query, options)
                val elapsedMs = (System.nanoTime() - start) / 1_000_000L

                result.size shouldBe n
                result["0"] shouldBe listOf("f0", "c0")
                result["25"] shouldBe listOf("f25", "c25")
                result["399"] shouldBe listOf("f399", "c399")
                elapsedMs shouldBeLessThan 2_000L
            }
        }
    })
