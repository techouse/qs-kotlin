package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.encode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.EncodeOptions
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import java.nio.charset.StandardCharsets

/**
 * Behavior pinned against Node qs 6.17.2 plus explicitly approved post-6.17.2 upstream corrections
 * (such as 0ca5fa89 arrival-order folding) and documented Kotlin-native exceptions (`__proto__`
 * ordinary-key folding, single-pass lazy `Iterable` handling and `Format.WHATWG`). One decoder case
 * also differs from Node at 0ca5fa89: Node appends to the overflow map the decoder returned and
 * gives the last value twice.
 */
class Node6172UpstreamPinsSpec :
    DescribeSpec({
        // Upstream 33059e1 + 0ca5fa89 (after 6.17.2). Expected values follow Node qs 6.17.2 except
        // where noted for approved post-6.17.2 behavior or documented Kotlin-native exceptions.
        // Cases requiring post-6.17.2 options, Symbol keys, or JS prototype guards are omitted.
        describe("a key sent both plain and with [] (upstream 33059e1)") {
            it("combines the spellings in order") {
                decode("a[]=x&a[]=z&a=y") shouldBe mapOf("a" to listOf("x", "z", "y"))
                decode("a[]=x&a=y", DecodeOptions(depth = 0)) shouldBe
                    mapOf("a[]" to "x", "a" to "y")
                decode("a[]&a=x", DecodeOptions(allowEmptyLists = true)) shouldBe
                    mapOf("a" to listOf("x"))
                decode("a[0]=x&a[0][]=y") shouldBe mapOf("a" to listOf("x", listOf("y")))
                decode("a[]=x&a[][]=y") shouldBe mapOf("a" to listOf("x", "y"))
                decode("a[][b]=x&a[][b][]=y") shouldBe
                    mapOf("a" to listOf(mapOf("b" to listOf("x", "y"))))
                decode("a[]x=v0&a[1]=v1&a[]x[]=v2") shouldBe mapOf("a" to listOf("v0", "v1", "v2"))
            }

            it("turns the list into a map for a named sibling") {
                val expected = mapOf("a" to mapOf("0" to "x", "1" to "y", "b" to "z"))
                decode("a[]=x&a=y&a[b]=z") shouldBe expected
                decode("a[]=x&a=y&a.b=z", DecodeOptions(allowDots = true)) shouldBe expected
            }

            it("writes each value once after a comma group past the limit") {
                decode("a=x,y&a=z&a[]=w", DecodeOptions(comma = true, listLimit = 1)) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z", "3" to "w"))
            }

            it("joins a key the decoder renames with the other spellings") {
                val renaming =
                    DecodeOptions(
                        decoder = { token, charset, kind ->
                            val decoded = Utils.decode(token, charset)
                            if (kind == DecodeKind.KEY && decoded == "a[]") "b" else decoded
                        },
                    )
                decode("a[]=1&b=2&b[]=3", renaming) shouldBe mapOf("b" to listOf("1", "2", "3"))
            }

            it("keeps the order when only percent-encoded text holds the []") {
                decode("a=x&a%5B%5D=y&a=z") shouldBe mapOf("a" to listOf("x", "y", "z"))
                decode("a=x&a%5b%5d=y&a=z") shouldBe mapOf("a" to listOf("x", "y", "z"))
            }

            it("keeps the order when only the decoder writes the []") {
                val renaming =
                    DecodeOptions(
                        decoder = { token, charset, kind ->
                            val decoded = Utils.decode(token, charset)
                            if (kind == DecodeKind.KEY && decoded == "b") "a[]" else decoded
                        },
                    )
                decode("a=1&b=2&a=3", renaming) shouldBe mapOf("a" to listOf("1", "2", "3"))
            }

            it("still throws for another key under strictDepth") {
                shouldThrow<IndexOutOfBoundsException> {
                    decode("a[]=x&a=y&b[c][d]=1", DecodeOptions(depth = 1, strictDepth = true))
                }
            }

            it("does not mutate a list the decoder returns twice") {
                val shared = mutableListOf("s")
                val options =
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") shared else token
                        },
                    )
                // Updated from Node qs 6.17.2 (["s", "s", "x"]) to upstream 0ca5fa89 (["s", "x",
                // "s"]).
                decode("a=S&a[]=x&a=S", options) shouldBe mapOf("a" to listOf("s", "x", "s"))
                shared shouldBe listOf("s")
            }
        }

        // Upstream 0ca5fa89 (post-6.17.2): keep input order when plain and [] values share a key.
        describe("plain and [] values for the same key keep input order (upstream 0ca5fa89)") {
            it("keeps arrival order for interleaved plain and [] spellings") {
                decode("a[]=x&a=y&a[]=z") shouldBe mapOf("a" to listOf("x", "y", "z"))
                decode("a=x&a[]=y&a=z") shouldBe mapOf("a" to listOf("x", "y", "z"))
                decode("a[]=x&a=y&a[]=z&a[]=w") shouldBe mapOf("a" to listOf("x", "y", "z", "w"))
                decode("a[]=x&a=y&a[]=z", DecodeOptions(listLimit = 1)) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z"))
                decode("a=x&a[]=y&a=z&a=w", DecodeOptions(listLimit = 1)) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z", "3" to "w"))
                decode("a[b]=x&a[b][]=y&a[b]=z") shouldBe
                    mapOf("a" to mapOf("b" to listOf("x", "y", "z")))
                decode("a[x]&a[x][]&a[x]=", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("a" to mapOf("x" to listOf(null, null, "")))
                decode("a=v0&a[]=v1,v2&a=v3", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("v0", listOf("v1", "v2"), "v3"))
                decode("a=1,2&a[]=x&a=3", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf("1", "2", "x", "3"))
                decode("a[]=1,2&a=x&a[]=3,4", DecodeOptions(comma = true)) shouldBe
                    mapOf("a" to listOf(listOf("1", "2"), "x", listOf("3", "4")))
                decode("a=1,2,3&a[]=x&a=y", DecodeOptions(comma = true, listLimit = 2)) shouldBe
                    mapOf(
                        "a" to mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "x", "4" to "y"),
                    )
                decode("b=x&b[]=y&b=z&=w") shouldBe mapOf("b" to listOf("x", "y", "z"))
                decode("a.b=x&a.b[]=y&a.b=z", DecodeOptions(allowDots = true)) shouldBe
                    mapOf("a" to mapOf("b" to listOf("x", "y", "z")))
                decode(
                    "a[b%252ec]=x&a[b%252Ec][]=y&a[b%252ec]=z",
                    DecodeOptions(decodeDotInKeys = true),
                ) shouldBe mapOf("a" to mapOf("b.c" to listOf("x", "y", "z")))
                decode("a[]&a=x&a[]=y", DecodeOptions(allowEmptyLists = true)) shouldBe
                    mapOf("a" to listOf("", "x", "y"))
                decode(
                    "a[]&a=x&a[]",
                    DecodeOptions(allowEmptyLists = true, strictNullHandling = true),
                ) shouldBe mapOf("a" to listOf(null, "x", null))
                decode("a=x&a[]=y&a=z", DecodeOptions(listLimit = 0)) shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "y", "2" to "z"))
                decode("5[]=x&b=1&5=y") shouldBe mapOf("5" to listOf("x", "y"), "b" to "1")
                decode("a[\u0661]=x&a[\u0661][]=y&a[\u0661]=z") shouldBe
                    mapOf("a" to mapOf("\u0661" to listOf("x", "y", "z")))
                // Kotlin treats prototype-named keys and substrings uniformly as ordinary keys.
                decode("__proto__[]=x&__proto__=y&__proto__[]=z") shouldBe
                    mapOf("__proto__" to listOf("x", "y", "z"))
                decode("x__proto__y=1&x__proto__y[]=2&x__proto__y=3") shouldBe
                    mapOf("x__proto__y" to listOf("1", "2", "3"))
            }

            it("preserves non-folding controls and survivor key insertion order") {
                decode("a[]=x&a=y&a[]=z", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                    mapOf("a" to listOf("x", "z", "y"))
                decode("a=x&a[]=y&a=z", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("a" to listOf("z", "y"))
                decode("a=x&a[]=y&a=z", DecodeOptions(parseLists = false)) shouldBe
                    mapOf("a" to mapOf("0" to listOf("x", "y"), "1" to "z"))
                decode(
                    "a[]&a=x",
                    DecodeOptions(allowEmptyLists = true, strictNullHandling = true),
                ) shouldBe mapOf("a" to listOf("x"))
                decode("a[0]=x&a[0][]=y&a[0]=z") shouldBe
                    mapOf("a" to listOf(listOf("x", "z", "y")))
                decode("a[01]=x&a[01][]=y&a[01]=z") shouldBe
                    mapOf("a" to mapOf("01" to listOf("x", "z", "y")))
                decode("a=w&a[b]=x&a[b][]=y&a[b]=z") shouldBe
                    mapOf(
                        "a" to
                            mapOf(
                                "0" to "w",
                                "1" to mapOf("b" to listOf("x", "z")),
                                "b" to listOf("y"),
                            ),
                    )
                decode("a[b]=x&a[b][]=y&a[b]=z", DecodeOptions(depth = 1)) shouldBe
                    mapOf("a" to mapOf("b" to mapOf("0" to "x", "1" to "z", "[]" to "y")))
                decode("a[]=x&a=y&a[]=z&a[b]=w") shouldBe
                    mapOf("a" to mapOf("0" to "x", "1" to "z", "2" to "y", "b" to "w"))
                decode("a[][b]=x&a[][b][]=y&a[][b]=z") shouldBe
                    mapOf("a" to listOf(mapOf("b" to listOf("x", "z", "y"))))

                val r1 = decode("a[]=x&b=1&a=y&a[]=z&c=2")
                r1.keys.toList() shouldBe listOf("a", "b", "c")
                r1 shouldBe mapOf("a" to listOf("x", "y", "z"), "b" to "1", "c" to "2")

                val r2 = decode("b=1&a=x&c=2&a[]=y&a=z")
                r2.keys.toList() shouldBe listOf("b", "a", "c")
                r2 shouldBe mapOf("b" to "1", "a" to listOf("x", "y", "z"), "c" to "2")

                val multi = decode("p[]=1&q=a&p=2&r=ok&q[]=b&p[]=3&q=c")
                multi.keys.toList() shouldBe listOf("p", "q", "r")
                multi shouldBe
                    mapOf(
                        "p" to listOf("1", "2", "3"),
                        "q" to listOf("a", "b", "c"),
                        "r" to "ok",
                    )
            }

            it("handles renaming and numeric decoders, strict errors, and borrowed containers") {
                val renaming =
                    DecodeOptions(
                        decoder = { token, charset, kind ->
                            val decoded = Utils.decode(token, charset)
                            if (kind == DecodeKind.KEY && decoded == "x") "a[]" else decoded
                        },
                    )
                decode("a[]=1&a=2&x=3", renaming) shouldBe mapOf("a" to listOf("1", "2", "3"))

                val numeric =
                    DecodeOptions(
                        decoder = { token, charset, kind ->
                            val decoded = Utils.decode(token, charset)
                            if (kind == DecodeKind.KEY && decoded == "n") 5 else decoded
                        },
                    )
                decode("5[]=x&n=y&5[]=z", numeric) shouldBe mapOf("5" to listOf("x", "y", "z"))

                shouldThrow<IndexOutOfBoundsException> {
                    decode(
                        "a=x&a[]=y&a=z",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    )
                }
                val limitErr =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[]=x&a=y&b[c][d]=1",
                            DecodeOptions(
                                depth = 1,
                                strictDepth = true,
                                listLimit = 1,
                                throwOnLimitExceeded = true,
                            ),
                        )
                    }
                limitErr.message!!.contains("List limit exceeded") shouldBe true

                val depthErr =
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "b[c][d]=1&a[]=x&a=y",
                            DecodeOptions(
                                depth = 1,
                                strictDepth = true,
                                listLimit = 1,
                                throwOnLimitExceeded = true,
                            ),
                        )
                    }
                depthErr.message!!.contains("Input depth exceeded") shouldBe true

                val unmodifiable = java.util.Collections.unmodifiableList(listOf("E"))
                decode(
                    "a=S&a[]=x&a=S",
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") unmodifiable else token
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("E", "x", "E"))

                val borrowedOverflow =
                    decode("a=1,2", DecodeOptions(comma = true, listLimit = 1))["a"]
                decode(
                    "a=B&a[]=x&a=y",
                    DecodeOptions(
                        listLimit = 1,
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "B") borrowedOverflow
                            else token
                        },
                    ),
                ) shouldBe mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to "x", "3" to "y"))
                borrowedOverflow shouldBe mapOf("0" to "1", "1" to "2")
            }

            it(
                "snapshots one-shot and lazy non-Collection iterables once without losing elements",
            ) {
                // First-token one-shot iterable (reproduces Astra Batch 1 High finding).
                decode(
                    "a=S&a[]=b&a=t",
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("x", "b", "t"))

                // Later-token one-shot iterable.
                decode(
                    "a=t&a[]=b&a=S",
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("t", "b", "x"))

                // Fold-only (no ordinary duplicate on `a`) one-shot iterable.
                decode(
                    "a=S&a[]=b",
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("x", "b"))

                // Non-folding control with one-shot iterable (including parseLists = false where
                // folding log is disabled).
                decode(
                    "a=S&b[]=b&a=t",
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("x", "t"), "b" to listOf("b"))
                decode(
                    "a=S&a=t",
                    DecodeOptions(
                        parseLists = false,
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("x", "t"))
                decode(
                    "a=t&a=S",
                    DecodeOptions(
                        parseLists = false,
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to listOf("t", "x"))
                decode(
                    "a=S&a=t",
                    DecodeOptions(
                        duplicates = Duplicates.LAST,
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") {
                                sequenceOf("x").constrainOnce().asIterable()
                            } else {
                                token
                            }
                        },
                    ),
                ) shouldBe mapOf("a" to "t")

                // Repeatable lazy iterable is iterated at most once per combined token and 0 times
                // when kept uncombined/opaque.
                var iterations = 0
                val counted = Iterable {
                    iterations++
                    listOf("x").iterator()
                }
                val countedOpts =
                    DecodeOptions(
                        decoder = { token, _, kind ->
                            if (kind == DecodeKind.VALUE && token == "S") counted else token
                        },
                    )
                decode("a=S&a[]=b&a=t", countedOpts) shouldBe mapOf("a" to listOf("x", "b", "t"))
                iterations shouldBe 1

                iterations = 0
                decode("a=t&a[]=b&a=S", countedOpts) shouldBe mapOf("a" to listOf("t", "b", "x"))
                iterations shouldBe 1

                iterations = 0
                decode("a=S&a[]=b&a=S", countedOpts) shouldBe mapOf("a" to listOf("x", "b", "x"))
                iterations shouldBe 2

                // Uncombined single-occurrence lazy iterable on another key is not consumed.
                iterations = 0
                val uncombined = decode("b=S&a=1&a[]=2&a=3", countedOpts)
                uncombined["a"] shouldBe listOf("1", "2", "3")
                (uncombined["b"] === counted) shouldBe true
                iterations shouldBe 0

                // Raw `[]=` wrapper around a lazy iterable preserves the inner iterable without
                // consuming it.
                iterations = 0
                val wrapped = decode("a[]=S&a=t", countedOpts)
                val wrappedList = wrapped["a"] as List<*>
                wrappedList.size shouldBe 2
                (wrappedList[0] === counted) shouldBe true
                wrappedList[1] shouldBe "t"
                iterations shouldBe 0

                // Inner references yielded by a lazy iterable stay intact.
                val inner = mutableMapOf<String, Any?>("k" to "v")
                val withInner =
                    decode(
                        "a=S&a[]=b&a=t",
                        DecodeOptions(
                            decoder = { token, _, kind ->
                                if (kind == DecodeKind.VALUE && token == "S") {
                                    sequenceOf<Any?>(inner).constrainOnce().asIterable()
                                } else {
                                    token
                                }
                            },
                        ),
                    )
                val withInnerList = withInner["a"] as List<*>
                withInnerList shouldBe listOf(mapOf("k" to "v"), "b", "t")
                (withInnerList[0] !== inner) shouldBe true
                inner shouldBe mapOf("k" to "v")
            }
        }

        describe("a %20 in text that is not encoded") {
            it("is written as + by RFC1738 and WHATWG") {
                for (format in listOf(Format.RFC1738, Format.WHATWG)) {
                    val raw = EncodeOptions(encode = false, format = format)
                    encode(mapOf("a%20b" to "c"), raw) shouldBe "a+b=c"
                    encode(mapOf("a" to mapOf("b%20c" to "d%20e")), raw) shouldBe "a[b+c]=d+e"
                    encode(mapOf("a%20b" to "b c"), raw) shouldBe "a+b=b c"
                    encode(
                        mapOf("a" to listOf("x%20y", "z")),
                        raw.copy(listFormat = ListFormat.COMMA),
                    ) shouldBe "a=x+y,z"
                }
            }

            it("is left as it is by RFC3986") {
                encode(mapOf("a%20b" to "c%20d"), EncodeOptions(encode = false)) shouldBe
                    "a%20b=c%20d"
            }

            it("is written as + in a raw key with encodeValuesOnly") {
                encode(
                    mapOf("a%20b" to "c%20d"),
                    EncodeOptions(encodeValuesOnly = true, format = Format.RFC1738),
                ) shouldBe "a+b=c%2520d"
            }
        }

        describe("a + in the query string") {
            it("decodes to a space in keys and values") {
                decode("a+b=c+d") shouldBe mapOf("a b" to "c d")
                decode("a+b%21=c+d%2Be") shouldBe mapOf("a b!" to "c d+e")
                decode("a+b=c+%E9", DecodeOptions(charset = StandardCharsets.ISO_8859_1)) shouldBe
                    mapOf("a b" to "c é")
                decode("a+b", DecodeOptions(strictNullHandling = true)) shouldBe
                    mapOf("a b" to null)
            }
        }

        describe("boundary and default cases") {
            it("checks the list limit on a comma part that duplicates would discard") {
                for ((query, duplicates) in
                    listOf("a=1,2,3&a=y" to Duplicates.LAST, "a=x&a=1,2,3" to Duplicates.FIRST)) {
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            query,
                            DecodeOptions(
                                comma = true,
                                listLimit = 2,
                                throwOnLimitExceeded = true,
                                duplicates = duplicates,
                            ),
                        )
                    }
                }
            }

            it("treats only a canonical non-negative integer as a list index") {
                for (index in listOf("01", "+1", "1e1", "1.0")) {
                    decode("a[${index.replace("+", "%2B")}]=x") shouldBe
                        mapOf("a" to mapOf(index to "x"))
                }
                decode("a[1]=x") shouldBe mapOf("a" to listOf("x"))
            }

            it("treats a repeated explicit index as a duplicate key") {
                decode("a[0]=b&a[0]=c") shouldBe mapOf("a" to listOf(listOf("b", "c")))
                decode("a[0]=b&a[0]=c", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                    mapOf("a" to listOf("c"))
            }

            it("accepts exactly parameterLimit parameters") {
                decode(
                    "a=1&b=2",
                    DecodeOptions(parameterLimit = 2, throwOnLimitExceeded = true),
                ) shouldBe mapOf("a" to "1", "b" to "2")
            }

            it("leaves a value with a malformed escape wholly undecoded") {
                decode("a=%20%") shouldBe mapOf("a" to "%20%")
                decode("a=%20%zz") shouldBe mapOf("a" to "%20%zz")
            }

            it("encodes parentheses in ISO-8859-1 mode in every format") {
                val latin1 = EncodeOptions(charset = StandardCharsets.ISO_8859_1)
                encode(mapOf("a" to "(x) y"), latin1) shouldBe "a=%28x%29%20y"
                encode(mapOf("a" to "(x) y"), latin1.copy(format = Format.RFC1738)) shouldBe
                    "a=%28x%29+y"
                encode(mapOf("a" to "(x) y"), latin1.copy(format = Format.WHATWG)) shouldBe
                    "a=%28x%29+y"
            }
        }
    })
