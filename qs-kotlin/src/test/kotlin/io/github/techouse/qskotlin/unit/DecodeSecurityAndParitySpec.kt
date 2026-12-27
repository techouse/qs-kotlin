package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.DecodeKind
import io.github.techouse.qskotlin.enums.Duplicates
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.Decoder
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.DescribeSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.IdentityHashMap

class DecodeSecurityAndParitySpec :
    DescribeSpec({
        describe("Vulnerability / DOS Protection") {
            it("DOS test - should limit array length and convert to object") {
                val arr = ArrayList<String>()
                for (i in 0 until 105) {
                    arr.add("x")
                }
                val attack = "a[]=" + arr.joinToString("&a[]=")
                val options = DecodeOptions(listLimit = 100)
                val result = decode(attack, options)
                val a = result["a"]

                // In vulnerable version, a will be a List
                // In fixed version, a should be a Map (object) because limit is 100 and we have 105
                // items
                (a is List<*>) shouldBe false
                (a is Map<*, *>) shouldBe true
                (a as Map<*, *>).size shouldBe 105
            }

            it("arrayLimit boundary conditions - exactly at limit") {
                val result = decode("a[]=1&a[]=2&a[]=3", DecodeOptions(listLimit = 3))
                val a = result["a"]
                (a is List<*>) shouldBe true
                a shouldBe listOf("1", "2", "3")
            }

            it("arrayLimit boundary conditions - one over limit") {
                val result = decode("a[]=1&a[]=2&a[]=3&a[]=4", DecodeOptions(listLimit = 3))
                val a = result["a"]
                (a is List<*>) shouldBe false
                (a is Map<*, *>) shouldBe true
                val expected = mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "4")
                a shouldBe expected
            }

            describe("GHSA-w7fw-mjwx-w883 regression (comma + listLimit)") {
                it("comma-separated values within listLimit stay as a list") {
                    decode("a=1,2,3", DecodeOptions(comma = true, listLimit = 5)) shouldBe
                        mapOf("a" to listOf("1", "2", "3"))
                }

                it("comma-separated values over listLimit throw when throwOnLimitExceeded=true") {
                    shouldThrow<IndexOutOfBoundsException> {
                            decode(
                                "a=1,2,3,4",
                                DecodeOptions(
                                    comma = true,
                                    listLimit = 3,
                                    throwOnLimitExceeded = true,
                                ),
                            )
                        }
                        .message shouldBe "List limit exceeded. Only 3 elements allowed in a list."
                }

                it(
                    "comma-separated values over listLimit convert to a map when throwOnLimitExceeded=false",
                ) {
                    decode(
                        "a=1,2,3,4",
                        DecodeOptions(comma = true, listLimit = 3, throwOnLimitExceeded = false),
                    ) shouldBe mapOf("a" to mapOf("0" to "1", "1" to "2", "2" to "3", "3" to "4"))
                }

                it("advisory-shaped payload throws when comma split exceeds listLimit") {
                    shouldThrow<IndexOutOfBoundsException> {
                            decode(
                                "a=" + ",".repeat(25),
                                DecodeOptions(
                                    comma = true,
                                    listLimit = 5,
                                    throwOnLimitExceeded = true,
                                ),
                            )
                        }
                        .message shouldBe "List limit exceeded. Only 5 elements allowed in a list."
                }
            }

            describe("qs v6.17.1 decoder tokenization, limits, entities, and depth-0 parity") {
                it("anchors empty-bracket key check at the key/value split point (U3 / D8)") {
                    decode(
                        "a[b]=1&a[b]=2[]=3",
                        DecodeOptions(duplicates = Duplicates.FIRST),
                    ) shouldBe mapOf("a" to mapOf("b" to "1"))
                    decode(
                        "a[b]=1&a[b]=2[]=3",
                        DecodeOptions(duplicates = Duplicates.LAST),
                    ) shouldBe mapOf("a" to mapOf("b" to "2[]=3"))
                    decode("a[b]=1,2[]=3", DecodeOptions(comma = true)) shouldBe
                        mapOf("a" to mapOf("b" to listOf("1", "2[]=3")))
                    // A bare a[] (no '=') is an empty-bracket key too, so it always combines
                    // regardless of `duplicates` (Node qs 6.17.2)
                    decode("a[]=1&a[]", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                        mapOf("a" to listOf("1", ""))
                    decode("a[]&a[]", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                        mapOf("a" to listOf("", ""))
                    decode("a[]=1&a[]", DecodeOptions(duplicates = Duplicates.LAST)) shouldBe
                        mapOf("a" to listOf("1", ""))
                    decode("a[]&a[]=1", DecodeOptions(duplicates = Duplicates.FIRST)) shouldBe
                        mapOf("a" to listOf("", "1"))
                    // Mixed percent-encoded brackets work even when parseLists=false
                    decode(
                        "a%5B]=1&a[%5d=2",
                        DecodeOptions(parseLists = false, duplicates = Duplicates.FIRST),
                    ) shouldBe mapOf("a" to mapOf("0" to listOf("1", "2")))
                    decode(
                        "a%5b%5d=1&a%5B%5D=2",
                        DecodeOptions(duplicates = Duplicates.FIRST),
                    ) shouldBe mapOf("a" to listOf("1", "2"))
                }

                it("only rewrites top-level dots with allowDots and clamps stray ']' (U6)") {
                    decode(
                        "outer[a.b]=1&a].b=c&a]].b[c.d]=e",
                        DecodeOptions(allowDots = true),
                    ) shouldBe
                        mapOf(
                            "outer" to mapOf("a.b" to "1"),
                            "a]" to mapOf("b" to "c"),
                            "a]]" to mapOf("b" to mapOf("c.d" to "e")),
                        )
                }

                it("pins ']=' split behavior for parser-differential security guidance (U12)") {
                    decode("a=b[c]=d") shouldBe mapOf("a=b" to mapOf("c" to "d"))
                    // Node qs 6.17.2: an encoded bracket after the first `=` never moves the split
                    decode("q=%5B1%5D=2") shouldBe mapOf("q" to "[1]=2")
                    decode("role=guest%5Bx%5Dy%5D=z") shouldBe mapOf("role" to "guest[x]y]=z")
                    decode("role=guest%5D=admin") shouldBe mapOf("role" to "guest]=admin")
                    decode("q=x%5B%5D=1") shouldBe mapOf("q" to "x[]=1")
                    decode("next=/search?filter%5Bname%5D=x") shouldBe
                        mapOf("next" to "/search?filter[name]=x")
                    decode("a=%5Bx%5D=1&b=%5By%5D=2") shouldBe mapOf("a" to "[x]=1", "b" to "[y]=2")
                    // a group that opens before the first `=` still ends the key at its `]=`
                    decode("a[>=]=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                    decode("a%5B>=%5D=23") shouldBe mapOf("a" to mapOf(">=" to "23"))
                    decode("a%5Bk=v]=w") shouldBe mapOf("a" to mapOf("k=v" to "w"))
                }

                it(
                    "allows scalars and empty lists at listLimit <= 0 while rejecting non-empty lists (U16)",
                ) {
                    for (limit in listOf(0, -1)) {
                        val strict = DecodeOptions(listLimit = limit, throwOnLimitExceeded = true)
                        decode("a=b", strict) shouldBe mapOf("a" to "b")
                        decode(
                            "a[]=",
                            strict.copy(allowEmptyLists = true),
                        ) shouldBe mapOf("a" to emptyList<Any?>())
                        decode(
                            "a[]",
                            strict.copy(allowEmptyLists = true, strictNullHandling = true),
                        ) shouldBe mapOf("a" to emptyList<Any?>())
                        shouldThrow<IndexOutOfBoundsException> { decode("a[]=b", strict) }
                        shouldThrow<IndexOutOfBoundsException> {
                            decode("a[]=", strict.copy(allowEmptyLists = false))
                        }
                        shouldThrow<IndexOutOfBoundsException> { decode("a[0]=b", strict) }
                        shouldThrow<IndexOutOfBoundsException> {
                            decode("a=b,c", strict.copy(comma = true))
                        }
                    }
                }

                it(
                    "gates existing list length on COMBINE/[] while still enforcing incoming comma limits (U16)",
                ) {
                    decode(
                        "a=x,y&a=z",
                        DecodeOptions(
                            comma = true,
                            listLimit = 2,
                            duplicates = Duplicates.FIRST,
                            throwOnLimitExceeded = true,
                        ),
                    ) shouldBe mapOf("a" to listOf("x", "y"))

                    decode(
                        "a=x,y&a=z",
                        DecodeOptions(
                            comma = true,
                            listLimit = 2,
                            duplicates = Duplicates.LAST,
                            throwOnLimitExceeded = true,
                        ),
                    ) shouldBe mapOf("a" to "z")

                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a=1&a=2,3,4",
                            DecodeOptions(
                                comma = true,
                                listLimit = 2,
                                duplicates = Duplicates.FIRST,
                                throwOnLimitExceeded = true,
                            ),
                        )
                    }
                }

                it(
                    "preserves comma lists, falsy custom values, and overflow maps under interpretNumericEntities (U17)",
                ) {
                    val isoEntities =
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                        )
                    decode("a=%26%239786%3B,%26%239786%3B", isoEntities) shouldBe
                        mapOf("a" to listOf("☺", "☺"))
                    decode("a=,%26%239786%3B", isoEntities) shouldBe mapOf("a" to listOf("", "☺"))
                    decode("a=%26%2344%3B,b", isoEntities) shouldBe mapOf("a" to listOf(",", "b"))
                    decode(
                        "utf8=%26%2310003%3B&a=%26%239786%3B,b",
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.UTF_8,
                            charsetSentinel = true,
                            interpretNumericEntities = true,
                        ),
                    ) shouldBe mapOf("a" to listOf("☺", "b"))
                    decode(
                        "a=b,c%20d,e%2Bf",
                        isoEntities.copy(listLimit = 2),
                    ) shouldBe mapOf("a" to mapOf("0" to "b", "1" to "c d", "2" to "e+f"))

                    val typedDecoder =
                        DecodeOptions(
                            comma = true,
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                            decoder =
                                Decoder { value, _, kind ->
                                    if (kind == DecodeKind.KEY) value
                                    else
                                        when (value) {
                                            "null" -> null
                                            "zero" -> 0
                                            "false" -> false
                                            "empty" -> ""
                                            else -> Utils.decode(value, StandardCharsets.ISO_8859_1)
                                        }
                                },
                        )
                    decode("a=null,zero,false,empty,%26%2365%3B", typedDecoder) shouldBe
                        mapOf("a" to listOf(null, 0, false, "", "A"))
                    decode("a=zero&b=false", typedDecoder) shouldBe mapOf("a" to 0, "b" to false)
                }

                it("decodes mixed-case %2E/%2e dots in parent and child keys (U18)") {
                    val opt = DecodeOptions(allowDots = true, decodeDotInKeys = true)
                    decode("a%252eb.c%252Ed=1", opt) shouldBe mapOf("a.b" to mapOf("c.d" to "1"))
                    decode("a%252Eb.c%252ed=1", opt) shouldBe mapOf("a.b" to mapOf("c.d" to "1"))
                }

                it(
                    "strips wrapping brackets at depth=0 only when both '[' and ']' wrap the key (U20)",
                ) {
                    decode("[a]=b", DecodeOptions(depth = 0)) shouldBe mapOf("a" to "b")
                    decode("[]=x", DecodeOptions(depth = 0)) shouldBe mapOf("0" to "x")
                    decode("[]=x", DecodeOptions(depth = 0, parseLists = false)) shouldBe
                        mapOf("0" to "x")
                    decode("[[toString]]=foo", DecodeOptions(depth = 0)) shouldBe
                        mapOf("[toString]" to "foo")
                    decode("x[toString]=foo", DecodeOptions(depth = 0)) shouldBe
                        mapOf("x[toString]" to "foo")
                    decode("[abc=v", DecodeOptions(depth = 0)) shouldBe mapOf("[abc" to "v")
                    decode("[a[b]=v", DecodeOptions(depth = 0)) shouldBe mapOf("a[b" to "v")
                    decode("[a]b=foo", DecodeOptions(depth = 0)) shouldBe mapOf("[a]b" to "foo")
                    decode("[a]b=1&[a]b=2", DecodeOptions(depth = 0)) shouldBe
                        mapOf("[a]b" to listOf("1", "2"))
                }

                it("retains outer '0' wrapper for [] overflow when parseLists=false (U23)") {
                    decode(
                        "a[]=b",
                        DecodeOptions(parseLists = false),
                    ) shouldBe mapOf("a" to mapOf("0" to "b"))
                    decode(
                        "a[]=1&a[]=2&a[]=3",
                        DecodeOptions(parseLists = false, listLimit = 2),
                    ) shouldBe mapOf("a" to mapOf("0" to mapOf("0" to "1", "1" to "2", "2" to "3")))
                }

                it("decodes astral numeric entities and maps >0x10FFFF to U+FFFD (Decision A)") {
                    val opt =
                        DecodeOptions(
                            charset = StandardCharsets.ISO_8859_1,
                            interpretNumericEntities = true,
                        )
                    decode("a=%26%23128512%3B", opt) shouldBe mapOf("a" to "😀")
                    decode("a=%26%231114111%3B", opt) shouldBe
                        mapOf("a" to String(Character.toChars(0x10FFFF)))
                    decode("a=%26%231114112%3B", opt) shouldBe mapOf("a" to "\uFFFD")
                    decode("a=%26%234294967361%3B", opt) shouldBe mapOf("a" to "\uFFFD")
                    decode("a=%26%2355357%3B", opt) shouldBe mapOf("a" to "\uFFFD")
                    decode("a=%26%2355357%3B%26%2356832%3B", opt) shouldBe mapOf("a" to "😀")
                    decode("a=x%26%2356832%3B%26%2355357%3B%26%2356832%3By", opt) shouldBe
                        mapOf("a" to "x\uFFFD😀y")
                }
            }

            describe(
                "qs v6.17.1 conflict tracking, limited pairs, sparse merge, boundaries, and copyInput",
            ) {
                it(
                    "bounds alternating strictMerge conflicts and preserves overflow precedence (U1)",
                ) {
                    decode("a[z]=o&a=p&a[y]=q&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf("0" to mapOf("z" to "o"), "1" to "p", "y" to "q", "2" to "r"),
                        )
                    decode("a[z]=o&a=p&a[y]=q&a[5]=v&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to mapOf("z" to "o"),
                                    "1" to "p",
                                    "y" to "q",
                                    "5" to "v",
                                    "6" to "r",
                                ),
                        )
                    // Leading-zero numeric keys do not update conflictMax
                    decode("a[z]=o&a=p&a[y]=q&a[05]=v&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to mapOf("z" to "o"),
                                    "1" to "p",
                                    "y" to "q",
                                    "05" to "v",
                                    "2" to "r",
                                ),
                        )
                    // Strict conflict limit throws when nextConflict >= listLimit
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[z]=o&a=p&a[y]=q&[a]=r",
                            DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                        )
                    }
                    decode(
                        "a[z]=o&a=p&a[y]=q&[a]=r",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = false),
                    ) shouldBe
                        mapOf(
                            "a" to
                                mapOf("0" to mapOf("z" to "o"), "1" to "p", "y" to "q", "2" to "r"),
                        )
                    // Overflow runs before conflict
                    decode("a[z]=o&a=p&a[21]=v&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to mapOf("z" to "o"),
                                    "1" to "p",
                                    "21" to "v",
                                    "22" to "r",
                                ),
                        )
                    // Overflow seeding from target max numeric key (0d415f3)
                    decode("a[5]=v&a[21]=x&a=y") shouldBe
                        mapOf("a" to mapOf("5" to "v", "21" to "x", "22" to "y"))
                    decode("a[100]=v&a[21]=x&a=y") shouldBe
                        mapOf("a" to mapOf("100" to "v", "21" to "x", "101" to "y"))
                    // Primitive-first strictMerge conflicts also append later conflicts (qs 6.17.2)
                    decode("a=p&a[z]=o&a[y]=q&[a]=r") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to "p",
                                    "1" to mapOf("z" to "o"),
                                    "2" to "r",
                                    "y" to "q",
                                ),
                        )
                }

                it("enforces listLimit on 2-element colliding pairs (U2)") {
                    for (limit in listOf(0, 1)) {
                        val soft = DecodeOptions(listLimit = limit)
                        val strict = DecodeOptions(listLimit = limit, throwOnLimitExceeded = true)

                        decode("[a]=x&a=y", soft) shouldBe
                            mapOf("a" to mapOf("0" to "x", "1" to "y"))
                        shouldThrow<IndexOutOfBoundsException> { decode("[a]=x&a=y", strict) }

                        decode("a[b]=x&a=y", soft) shouldBe
                            mapOf("a" to mapOf("0" to mapOf("b" to "x"), "1" to "y"))
                        shouldThrow<IndexOutOfBoundsException> { decode("a[b]=x&a=y", strict) }

                        // Overflowed object-first pair continues appending as overflow
                        decode("a[b]=x&a=y&[a]=z", soft) shouldBe
                            mapOf("a" to mapOf("0" to mapOf("b" to "x"), "1" to "y", "2" to "z"))
                    }
                }

                it("merges sparse and dense lists by occupied element count and placement (U21)") {
                    decode("a[]=x&a[2]=z&a[1]=y") shouldBe mapOf("a" to listOf("x", "y", "z"))
                    decode("a[]=new&a[19]=19&a[0]=0") shouldBe
                        mapOf("a" to listOf("new", "19", "0"))
                    decode("a[19]=x&a=y") shouldBe mapOf("a" to listOf("x", "y"))

                    decode("a[1]=x&a[]=y&a[]=z", DecodeOptions(listLimit = 2)) shouldBe
                        mapOf("a" to mapOf("0" to "y", "1" to "x", "2" to "z"))
                    shouldThrow<IndexOutOfBoundsException> {
                        decode(
                            "a[1]=x&a[]=y&a[]=z",
                            DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                        )
                    }

                    // qs 6.17.2 counts occupied elements, so these sparse merges stay lists
                    // and never trip the limit.
                    decode(
                        "a=s&a[1]=x",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    ) shouldBe mapOf("a" to listOf("s", "x"))
                    decode("a=s&a[1]=x", DecodeOptions(listLimit = 2)) shouldBe
                        mapOf("a" to listOf("s", "x"))

                    decode(
                        "a[q][1]=v&a[0]=x&a[0][1]=z&a[][1]=",
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    ) shouldBe
                        mapOf(
                            "a" to mapOf("0" to listOf("x", "z"), "1" to "", "q" to listOf("v")),
                        )
                    decode(
                        "a[q][1]=v&a[0]=x&a[0][1]=z&a[][1]=",
                        DecodeOptions(listLimit = 2),
                    ) shouldBe
                        mapOf(
                            "a" to mapOf("0" to listOf("x", "z"), "1" to "", "q" to listOf("v")),
                        )
                    decode("a[][1]=w&a[2]=x&a[1]=z") shouldBe mapOf("a" to listOf("w", "x", "z"))
                    decode(
                        "a=&a[1][1]=q,x,y&[a]=q,x,y",
                        DecodeOptions(comma = true, listLimit = 2),
                    ) shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to "",
                                    "1" to "x",
                                    "2" to listOf(mapOf("0" to "q", "1" to "x", "2" to "y")),
                                    "3" to "q",
                                    "4" to "y",
                                ),
                        )
                }

                it(
                    "enforces complete canonical index boundary matrix across all 8 boundaries (D9 / F01)",
                ) {
                    val hugeDigits = "9".repeat(4301)
                    data class BoundaryCase(
                        val n: String,
                        val isOverflow: Boolean,
                        val next1: String? = null,
                        val next2: String? = null,
                    )

                    val cases =
                        listOf(
                            BoundaryCase("2147483647", true, "2147483648", "2147483649"),
                            BoundaryCase("2147483648", true, "2147483649", "2147483650"),
                            BoundaryCase("4294967295", true, "4294967296", "4294967297"),
                            BoundaryCase(
                                "9007199254740991",
                                true,
                                "9007199254740992",
                                "9007199254740993",
                            ),
                            BoundaryCase("9007199254740992", false),
                            BoundaryCase("9007199254740993", false),
                            BoundaryCase("18446744073709551615", false),
                            BoundaryCase(hugeDigits, false),
                        )

                    for (c in cases) {
                        // Duplicate-combine produces exact v6.17.1 parity at EVERY boundary
                        decode("a[${c.n}]=x&a=y&a=z") shouldBe
                            mapOf("a" to mapOf("0" to "y", "1" to "z", c.n to "x"))

                        if (c.isOverflow) {
                            decode("a[${c.n}]=x&a=y") shouldBe
                                mapOf("a" to mapOf(c.n to "x", c.next1!! to "y"))
                            decode("a=y&a[${c.n}]=x") shouldBe
                                mapOf("a" to mapOf("0" to "y", c.n to "x"))
                            decode("a=y&a[${c.n}]=x&[a]=z") shouldBe
                                mapOf("a" to mapOf("0" to "y", c.n to "x", c.next1 to "z"))
                            decode("a[${c.n}]=x&a=y&[a]=z") shouldBe
                                mapOf("a" to mapOf(c.n to "x", c.next1 to "y", c.next2!! to "z"))
                        } else {
                            decode("a[${c.n}]=x&a=y") shouldBe
                                mapOf("a" to listOf(mapOf(c.n to "x"), "y"))
                            decode("a=y&a[${c.n}]=x") shouldBe
                                mapOf("a" to listOf("y", mapOf(c.n to "x")))
                            decode("a[${c.n}]=x&a=y&[a]=z") shouldBe
                                mapOf("a" to listOf(mapOf(c.n to "x"), "y", "z"))
                        }
                    }

                    // Occupied explicit key before/after append and shift at 2^53 boundary
                    decode("a[9007199254740991]=x&a[9007199254740992]=kept&a=y") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "9007199254740991" to "x",
                                    "9007199254740992" to "kept",
                                    "9007199254740993" to "y",
                                ),
                        )
                    decode("a[9007199254740991]=x&a=y&a[9007199254740992]=kept") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "9007199254740991" to "x",
                                    "9007199254740992" to listOf("y", "kept"),
                                ),
                        )
                    // Scalar-first merges shift only when the source holds key 0 (qs 6.17.2), so
                    // the explicit keys stay where they are.
                    decode("a=y&a[9007199254740991]=x&a[9007199254740992]=kept") shouldBe
                        mapOf(
                            "a" to
                                mapOf(
                                    "0" to "y",
                                    "9007199254740991" to "x",
                                    "9007199254740992" to "kept",
                                ),
                        )
                }

                it(
                    "does not mutate caller-owned structured inputs and preserves special collections (U11 / F03)",
                ) {
                    // Plain Map & List non-mutation on merge and Undefined compaction
                    val innerMap = mutableMapOf<String, Any?>("keep" to "1", "drop" to Undefined())
                    val innerList = mutableListOf<Any?>(Undefined(), "item")
                    val input =
                        linkedMapOf<String, Any?>(
                            "a" to innerMap,
                            "a[added]" to "2",
                            "b" to innerList,
                        )
                    val decoded = decode(input)
                    decoded shouldBe
                        mapOf(
                            "a" to mapOf("keep" to "1", "added" to "2"),
                            "b" to listOf("item"),
                        )
                    innerMap.containsKey("added") shouldBe false
                    innerMap.containsKey("drop") shouldBe true
                    innerList.size shouldBe 2
                    innerList[0].shouldBeInstanceOf<Undefined>()
                    decoded["a"] shouldNotBeSameInstanceAs innerMap
                    decoded["b"] shouldNotBeSameInstanceAs innerList

                    // F03 Fixture 1: Generic non-List/non-Set Iterable retained as element 0
                    val customIter =
                        object : Iterable<String> {
                            override fun iterator(): Iterator<String> = listOf("x").iterator()
                        }
                    val iterMerged = decode(linkedMapOf("a" to customIter, "[a]" to "y"))
                    val iterList = iterMerged["a"].shouldBeInstanceOf<List<*>>()
                    iterList.size shouldBe 2
                    iterList[0] shouldBeSameInstanceAs customIter
                    iterList[1] shouldBe "y"

                    // F03 Fixture 2: Identity-backed Set preserves equal-but-distinct instances
                    val idSet = Collections.newSetFromMap(IdentityHashMap<String, Boolean>())
                    idSet.add(String(charArrayOf('k')))
                    idSet.add(String(charArrayOf('k')))
                    val setRes = decode(mapOf("a" to idSet))
                    val keptSet = setRes["a"].shouldBeInstanceOf<Set<*>>()
                    keptSet shouldBeSameInstanceAs idSet
                    keptSet.size shouldBe 2

                    // F03 Fixture 3: Single-entry bracket folding copies unpacked Set / Iterable
                    // elements
                    val dSet = mutableMapOf<String, Any?>("keep" to "v", "drop" to Undefined())
                    val foldedSet = decode(mapOf("a[]" to setOf(dSet)))
                    foldedSet shouldBe mapOf("a" to listOf(mapOf("keep" to "v")))
                    dSet.containsKey("drop") shouldBe true

                    val dIter = mutableMapOf<String, Any?>("keep" to "v", "drop" to Undefined())
                    val customIterOfD =
                        object : Iterable<Any?> {
                            override fun iterator(): Iterator<Any?> = listOf(dIter).iterator()
                        }
                    val foldedIter = decode(mapOf("a[]" to customIterOfD))
                    foldedIter shouldBe mapOf("a" to listOf(mapOf("keep" to "v")))
                    dIter.containsKey("drop") shouldBe true

                    // F03 Fixture 4: Multi-entry merge unpacking leaves original map inside
                    // Set/Iterable untouched
                    val fixtures =
                        listOf<Pair<Boolean, (Any?) -> Iterable<Any?>>>(
                            true to { el -> setOf(el) },
                            false to
                                { el ->
                                    object : Iterable<Any?> {
                                        override fun iterator(): Iterator<Any?> =
                                            listOf(el).iterator()
                                    }
                                },
                        )
                    for ((expectSet, wrap) in fixtures) {
                        val d1 = mutableMapOf<String, Any?>("old" to "v", "drop" to Undefined())
                        val resMap =
                            decode(linkedMapOf("a" to wrap(d1), "[a]" to mapOf("1" to "y")))
                        resMap shouldBe mapOf("a" to mapOf("0" to mapOf("old" to "v"), "1" to "y"))
                        d1.containsKey("drop") shouldBe true

                        val d2 = mutableMapOf<String, Any?>("old" to "v", "drop" to Undefined())
                        val resList =
                            decode(
                                linkedMapOf("a" to wrap(d2), "[a]" to listOf(mapOf("new" to "x"))),
                            )
                        val aVal = resList["a"]
                        if (expectSet) {
                            // Compaction keeps Undefined entries reachable only through Sets.
                            val set = aVal.shouldBeInstanceOf<Set<*>>()
                            set.size shouldBe 1
                            val elem = set.first().shouldBeInstanceOf<Map<*, *>>()
                            elem shouldNotBeSameInstanceAs d2
                            elem["old"] shouldBe "v"
                            elem["new"] shouldBe "x"
                        } else {
                            aVal.shouldBeInstanceOf<List<*>>() shouldBe
                                listOf(mapOf("old" to "v", "new" to "x"))
                        }
                        d2.containsKey("new") shouldBe false
                        d2.containsKey("drop") shouldBe true
                    }
                }

                it("uses the last value for top-level key coercion collisions") {
                    for (value in listOf(false, 0, "", null)) {
                        val decoded =
                            decode(linkedMapOf<Any, Any?>("1" to "x", "middle" to "v", 1 to value))
                        decoded.keys.toList() shouldBe listOf("1", "middle")
                        decoded["1"] shouldBe value
                    }

                    val first = String("dup".toCharArray())
                    val second = String("dup".toCharArray())
                    val identity =
                        IdentityHashMap<Any, Any?>().apply {
                            put(first, "one")
                            put(second, "two")
                            put(2, "two as a key")
                        }
                    val decoded = decode(identity)
                    decoded["dup"].shouldBeInstanceOf<List<*>>().toSet() shouldBe
                        setOf("one", "two")
                    decoded["2"] shouldBe "two as a key"
                }
            }
        }
    })
