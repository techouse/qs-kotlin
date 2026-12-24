package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.fixtures.DummyEnum
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.DecodeOptions
import io.github.techouse.qskotlin.models.IterableValuesMap
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.maps.shouldContainKey
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.kotest.matchers.types.shouldNotBeSameInstanceAs
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.AbstractMap.SimpleEntry
import java.util.Collections
import java.util.IdentityHashMap
import java.util.TreeMap

class UtilsSpec :
    FunSpec({
        context("Utils.encode") {
            test("encodes various values correctly") {
                // Basic encoding
                Utils.encode("foo+bar") shouldBe "foo%2Bbar"

                // Exceptions (characters that should not be encoded)
                Utils.encode("foo-bar") shouldBe "foo-bar"
                Utils.encode("foo_bar") shouldBe "foo_bar"
                Utils.encode("foo~bar") shouldBe "foo~bar"
                Utils.encode("foo.bar") shouldBe "foo.bar"

                // Space encoding
                Utils.encode("foo bar") shouldBe "foo%20bar"

                // Parentheses
                Utils.encode("foo(bar)") shouldBe "foo%28bar%29"
                Utils.encode("foo(bar)", format = Format.RFC1738) shouldBe "foo(bar)"

                // Enum encoding
                Utils.encode(DummyEnum.LOREM) shouldBe "LOREM"

                // Values that should not be encoded (return empty string)
                // Iterable
                Utils.encode(listOf(1, 2)) shouldBe ""
                // Map
                Utils.encode(mapOf("a" to "b")) shouldBe ""
                // Undefined
                Utils.encode(Undefined()) shouldBe ""
            }

            test("encode huge string") {
                val hugeString = "a".repeat(1_000_000)
                Utils.encode(hugeString) shouldBe hugeString
            }

            test("encodes utf8") {
                Utils.encode("foo+bar", StandardCharsets.UTF_8) shouldBe "foo%2Bbar"
                // exceptions
                Utils.encode("foo-bar", StandardCharsets.UTF_8) shouldBe "foo-bar"
                Utils.encode("foo_bar", StandardCharsets.UTF_8) shouldBe "foo_bar"
                Utils.encode("foo~bar", StandardCharsets.UTF_8) shouldBe "foo~bar"
                Utils.encode("foo.bar", StandardCharsets.UTF_8) shouldBe "foo.bar"
                // space
                Utils.encode("foo bar", StandardCharsets.UTF_8) shouldBe "foo%20bar"
                // parentheses
                Utils.encode("foo(bar)", StandardCharsets.UTF_8) shouldBe "foo%28bar%29"
                Utils.encode("foo(bar)", StandardCharsets.UTF_8, Format.RFC1738) shouldBe "foo(bar)"
            }

            test("encodes latin1") {
                Utils.encode("foo+bar", StandardCharsets.ISO_8859_1) shouldBe "foo%2Bbar"
                // exceptions
                Utils.encode("foo-bar", StandardCharsets.ISO_8859_1) shouldBe "foo-bar"
                Utils.encode("foo_bar", StandardCharsets.ISO_8859_1) shouldBe "foo_bar"
                Utils.encode("foo~bar", StandardCharsets.ISO_8859_1) shouldBe "foo%7Ebar"
                Utils.encode("foo.bar", StandardCharsets.ISO_8859_1) shouldBe "foo.bar"
                // space
                Utils.encode("foo bar", StandardCharsets.ISO_8859_1) shouldBe "foo%20bar"
                // parentheses
                Utils.encode("foo(bar)", StandardCharsets.ISO_8859_1) shouldBe "foo%28bar%29"
                // Node qs encodes parentheses in iso-8859-1 mode in every format (`escape` does)
                Utils.encode("foo(bar)", StandardCharsets.ISO_8859_1, Format.RFC1738) shouldBe
                    "foo%28bar%29"
                Utils.encode("foo(bar)", StandardCharsets.ISO_8859_1, Format.WHATWG) shouldBe
                    "foo%28bar%29"
            }

            test("encodes empty string") { Utils.encode("") shouldBe "" }

            test("encodes parentheses with default format") {
                Utils.encode("(abc)") shouldBe "%28abc%29"
            }

            test("encodes unicode with ISO-8859-1 charset") {
                Utils.encode("abc 123 💩", StandardCharsets.ISO_8859_1) shouldBe
                    "abc%20123%20%26%23128169%3B"
            }

            test("encodes unicode with UTF-8 charset") {
                Utils.encode("abc 123 💩") shouldBe "abc%20123%20%F0%9F%92%A9"
            }

            test("encodes long strings efficiently") {
                val longString = " ".repeat(1500)
                val expectedString = "%20".repeat(1500)
                Utils.encode(longString) shouldBe expectedString
            }

            test("encodes parentheses") {
                Utils.encode("()") shouldBe "%28%29"
                Utils.encode("()", format = Format.RFC1738) shouldBe "()"
            }

            test("encodes multi-byte unicode characters") {
                Utils.encode("Āက豈") shouldBe "%C4%80%E1%80%80%EF%A4%80"
            }

            test("encodes surrogate pairs") {
                Utils.encode("\uD83D\uDCA9") shouldBe "%F0%9F%92%A9"
                Utils.encode("💩") shouldBe "%F0%9F%92%A9"
            }

            test("encodes emoji with ISO-8859-1 charset as one numeric entity per code point") {
                Utils.encode("💩", StandardCharsets.ISO_8859_1) shouldBe "%26%23128169%3B"
                Utils.encode("😀", StandardCharsets.ISO_8859_1) shouldBe "%26%23128512%3B"
                Utils.encode("a😀b", StandardCharsets.ISO_8859_1) shouldBe "a%26%23128512%3Bb"
            }

            test("encodes BMP characters outside Latin-1 as one entity in ISO-8859-1") {
                Utils.encode("☺✓", StandardCharsets.ISO_8859_1) shouldBe
                    "%26%239786%3B%26%2310003%3B"
            }

            test("encodes parentheses in ISO-8859-1 mode in every format") {
                for (format in Format.entries) {
                    Utils.encode("(x) y", StandardCharsets.ISO_8859_1, format) shouldBe
                        "%28x%29%20y"
                }
            }

            test("encodes null values") { Utils.encode(null) shouldBe "" }

            test("encodes byte arrays") { Utils.encode("test".toByteArray()) shouldBe "test" }

            test("returns empty string for unsupported types") {
                Utils.encode(listOf(1, 2, 3)) shouldBe ""
                Utils.encode(mapOf("a" to "b")) shouldBe ""
                Utils.encode(Undefined()) shouldBe ""
            }

            test("falls back to defaults when charset or format null") {
                Utils.encode("plain", null, null) shouldBe "plain"
            }

            test("handles special characters") {
                Utils.encode("~._-") shouldBe "~._-"
                Utils.encode("!@#\$%^&*()") shouldBe "%21%40%23%24%25%5E%26%2A%28%29"
            }

            test("latin1 encodes characters as numeric entities when not representable") {
                val out = Utils.encode("☺", StandardCharsets.ISO_8859_1, Format.RFC3986)
                out shouldBe "a=%26%239786%3B".removePrefix("a=") // value-only expectation
            }

            test("RFC1738 leaves parentheses unescaped") {
                val out = Utils.encode("()", StandardCharsets.UTF_8, Format.RFC1738)
                out shouldBe "()"
            }

            test("encodes surrogate pairs (emoji) correctly") {
                Utils.encode("😀") shouldBe "%F0%9F%98%80"
            }

            test("encodes lone surrogates as U+FFFD replacement bytes in UTF-8") {
                Utils.encode("\uD83D") shouldBe "%EF%BF%BD"
                Utils.encode("\uDC00") shouldBe "%EF%BF%BD"
                Utils.encode("\uD83DX") shouldBe "%EF%BF%BDX"
                Utils.encode("\uDC00X") shouldBe "%EF%BF%BDX"
                Utils.encode("\uD83D\uD83D\uDE00") shouldBe "%EF%BF%BD%F0%9F%98%80"
                // A lone surrogate is not a character; ISO-8859-1 mode writes U+FFFD as an entity
                Utils.encode("\uD83D", StandardCharsets.ISO_8859_1) shouldBe "%26%2365533%3B"
                Utils.encode("\uDC00", StandardCharsets.ISO_8859_1) shouldBe "%26%2365533%3B"
                Utils.encode("\uD83D\uD83D\uDE00", StandardCharsets.ISO_8859_1) shouldBe
                    "%26%2365533%3B%26%23128512%3B"
            }

            test("does not split surrogate pairs across segment boundaries") {
                val input = "a".repeat(1023) + "😀"
                val expected = "a".repeat(1023) + "%F0%9F%98%80"
                Utils.encode(input) shouldBe expected
            }

            test("does not split surrogate pairs across later segment boundaries") {
                val input = "a".repeat(2047) + "😀"
                val expected = "a".repeat(2047) + "%F0%9F%98%80"
                Utils.encode(input) shouldBe expected
            }

            test("encodes multiple boundary-split surrogate pairs") {
                val input = "a".repeat(1023) + "😀" + "b".repeat(1022) + "😀"
                Regex("%F0%9F%98%80").findAll(Utils.encode(input)).count() shouldBe 2
            }

            test("round-trips a boundary-split surrogate pair") {
                val input = "a".repeat(1023) + "😀"
                Utils.decode(Utils.encode(input)) shouldBe input
            }

            test("keeps lone high-surrogate behavior stable at a chunk boundary") {
                val input = "a".repeat(1023) + "\uD83DX"
                val encoded = Utils.encode(input)

                encoded.substring(1023) shouldBe "%EF%BF%BDX"
                encoded shouldBe "a".repeat(1023) + "%EF%BF%BDX"
            }

            test("encodes WHATWG format in UTF-8 and ISO-8859-1") {
                val sample = "*~()@/_ +é😀"
                Format.WHATWG.format(
                    Utils.encode(sample, StandardCharsets.UTF_8, Format.WHATWG),
                ) shouldBe "*%7E%28%29%40%2F_+%2B%C3%A9%F0%9F%98%80"
                Format.WHATWG.format(
                    Utils.encode(sample, StandardCharsets.ISO_8859_1, Format.WHATWG),
                ) shouldBe "*%7E%28%29@/_+%2B%E9%26%23128512%3B"

                // Verify every ASCII byte 0x00..0x7F matches WHATWG
                // application/x-www-form-urlencoded
                val unencoded =
                    (('A'..'Z') + ('a'..'z') + ('0'..'9') + listOf('-', '.', '_', '*')).toSet()
                for (code in 0x00..0x7F) {
                    val ch = code.toChar()
                    val actual =
                        Format.WHATWG.format(
                            Utils.encode(ch.toString(), StandardCharsets.UTF_8, Format.WHATWG),
                        )
                    val expected =
                        when {
                            ch == ' ' -> "+"
                            ch in unencoded -> ch.toString()
                            else -> "%%%02X".format(code)
                        }
                    actual shouldBe expected
                }
            }

            test("encodes ByteArray and ByteBuffer") {
                Utils.encode("ä".toByteArray(StandardCharsets.UTF_8)) shouldBe "%C3%A4"
                Utils.encode(ByteBuffer.wrap("hi".toByteArray())) shouldBe "hi"
            }

            test("encodes latin1 bytes through non-UTF decoder path") {
                Utils.encode(
                    byteArrayOf(0xE4.toByte()),
                    charset = StandardCharsets.ISO_8859_1,
                    format = Format.RFC3986,
                ) shouldBe "%E4"
            }

            test("encodes direct and read-only ByteBuffers") {
                val direct = ByteBuffer.allocateDirect(2)
                direct.put("hi".toByteArray())
                direct.flip()
                Utils.encode(direct) shouldBe "hi"

                val readOnly = ByteBuffer.wrap("hi".toByteArray()).asReadOnlyBuffer()
                Utils.encode(readOnly) shouldBe "hi"
            }
        }

        context("Utils.decode") {
            test("decodes URL encoded strings") { Utils.decode("foo%2Bbar") shouldBe "foo+bar" }

            test("handles exceptions (characters that don't need decoding)") {
                Utils.decode("foo-bar") shouldBe "foo-bar"
                Utils.decode("foo_bar") shouldBe "foo_bar"
                Utils.decode("foo~bar") shouldBe "foo~bar"
                Utils.decode("foo.bar") shouldBe "foo.bar"
            }

            test("decodes spaces") { Utils.decode("foo%20bar") shouldBe "foo bar" }

            test("decodes parentheses") { Utils.decode("foo%28bar%29") shouldBe "foo(bar)" }

            test("decodes utf8") {
                Utils.decode("foo%2Bbar", StandardCharsets.UTF_8) shouldBe "foo+bar"
                // exceptions
                Utils.decode("foo-bar", StandardCharsets.UTF_8) shouldBe "foo-bar"
                Utils.decode("foo_bar", StandardCharsets.UTF_8) shouldBe "foo_bar"
                Utils.decode("foo~bar", StandardCharsets.UTF_8) shouldBe "foo~bar"
                Utils.decode("foo.bar", StandardCharsets.UTF_8) shouldBe "foo.bar"
                // space
                Utils.decode("foo%20bar", StandardCharsets.UTF_8) shouldBe "foo bar"
                // parentheses
                Utils.decode("foo%28bar%29", StandardCharsets.UTF_8) shouldBe "foo(bar)"
            }

            test("decode latin1") {
                Utils.decode("foo+bar", StandardCharsets.ISO_8859_1) shouldBe "foo bar"
                // exceptions
                Utils.decode("foo-bar", StandardCharsets.ISO_8859_1) shouldBe "foo-bar"
                Utils.decode("foo_bar", StandardCharsets.ISO_8859_1) shouldBe "foo_bar"
                Utils.decode("foo%7Ebar", StandardCharsets.ISO_8859_1) shouldBe "foo~bar"
                Utils.decode("foo.bar", StandardCharsets.ISO_8859_1) shouldBe "foo.bar"
                // space
                Utils.decode("foo%20bar", StandardCharsets.ISO_8859_1) shouldBe "foo bar"
                // parentheses
                Utils.decode("foo%28bar%29", StandardCharsets.ISO_8859_1) shouldBe "foo(bar)"
            }

            test("invalid percent sequence falls back to literal") {
                Utils.decode("%E0") shouldBe "\uFFFD"
            }

            test("decodes URL-encoded strings") {
                Utils.decode("a+b") shouldBe "a b"
                Utils.decode("name%2Eobj") shouldBe "name.obj"
                Utils.decode("name%2Eobj%2Efoo", StandardCharsets.ISO_8859_1) shouldBe
                    "name.obj.foo"
            }

            test("returns input unchanged when URLDecoder cannot parse UTF-8 sequence") {
                Utils.decode("%E0%") shouldBe "%E0%"
            }

            test("handles null input safely") { Utils.decode(null) shouldBe null }

            test("fast-paths percent-free strings with and without plus signs in both charsets") {
                val plain = "plain_ascii-text.123"
                Utils.decode(plain, StandardCharsets.UTF_8) shouldBeSameInstanceAs plain
                Utils.decode(plain, StandardCharsets.ISO_8859_1) shouldBeSameInstanceAs plain
                Utils.decode("hello+world+again", StandardCharsets.UTF_8) shouldBe
                    "hello world again"
                Utils.decode("hello+world+again", StandardCharsets.ISO_8859_1) shouldBe
                    "hello world again"
                Utils.decode("", StandardCharsets.UTF_8) shouldBe ""
                Utils.decode("", StandardCharsets.ISO_8859_1) shouldBe ""
            }
        }

        context("Utils.compact") {
            test("removes undefined entries and compacts nested lists") {
                val inner = mutableListOf<Any?>(Undefined(), "value")
                val root = mutableMapOf<String, Any?>("a" to Undefined(), "b" to inner)

                val compacted = Utils.compact(root, allowSparseLists = false)
                compacted shouldBe mutableMapOf<String, Any?>("b" to mutableListOf<Any?>("value"))
            }

            test("respects allowSparseLists and avoids cycles") {
                val list = mutableListOf<Any?>(Undefined(), "v")
                val root = mutableMapOf<String, Any?>("self" to list)
                list += root // introduce cycle

                val compacted = Utils.compact(root, allowSparseLists = true)
                compacted["self"].shouldBeInstanceOf<MutableList<*>>()
            }

            test("default allowSparseLists removes undefined entries") {
                val list = mutableListOf<Any?>(Undefined(), "ok")
                val root: MutableMap<String, Any?> = mutableMapOf("items" to list)

                Utils.compact(root)["items"] shouldBe mutableListOf("ok")
            }

            test("handles multi-step cycles without revisiting nodes") {
                val a = mutableMapOf<String, Any?>()
                val b = mutableMapOf<String, Any?>()
                val c = mutableMapOf<String, Any?>()
                a["b"] = b
                b["c"] = c
                c["a"] = a
                c["drop"] = Undefined()

                Utils.compact(a)

                c.containsKey("drop") shouldBe false
                c["a"] shouldBeSameInstanceAs a
            }
        }

        @Suppress("DEPRECATION")
        context("Utils.escape") {
            test("handles basic alphanumerics (remain unchanged)") {
                Utils.escape(
                    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@*_+-./",
                ) shouldBe "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@*_+-./"

                Utils.escape("abc123") shouldBe "abc123"
            }

            test("handles accented characters (Latin-1 range uses %XX)") {
                Utils.escape("äöü") shouldBe "%E4%F6%FC"
            }

            test("handles non-ASCII that falls outside Latin-1 uses %uXXXX") {
                Utils.escape("ć") shouldBe "%u0107"
            }

            test("handles characters that are defined as safe") {
                Utils.escape("@*_+-./") shouldBe "@*_+-./"
            }

            test("handles parentheses (in RFC3986 they are encoded)") {
                Utils.escape("(") shouldBe "%28"
                Utils.escape(")") shouldBe "%29"
            }

            test("handles space character") { Utils.escape(" ") shouldBe "%20" }

            test("handles tilde as safe") { Utils.escape("~") shouldBe "%7E" }

            test("handles unsafe punctuation") {
                Utils.escape("!") shouldBe "%21"
                Utils.escape(",") shouldBe "%2C"
            }

            test("handles mixed safe and unsafe characters") {
                Utils.escape("hello world!") shouldBe "hello%20world%21"
            }

            test("handles multiple spaces") { Utils.escape("a b c") shouldBe "a%20b%20c" }

            test("handles string with various punctuation") {
                Utils.escape("Hello, World!") shouldBe "Hello%2C%20World%21"
            }

            test("handles null character") { Utils.escape("\u0000") shouldBe "%00" }

            test("handles emoji") { Utils.escape("😀") shouldBe "%uD83D%uDE00" }

            test("handles RFC1738 format where parentheses are safe") {
                Utils.escape("(", Format.RFC1738) shouldBe "("
                Utils.escape(")", Format.RFC1738) shouldBe ")"
            }

            test("handles mixed test with RFC1738") {
                Utils.escape("(hello)!", Format.RFC1738) shouldBe "(hello)%21"
            }

            test("escape huge string") {
                val hugeString = "äöü".repeat(1000000)
                Utils.escape(hugeString) shouldBe "%E4%F6%FC".repeat(1000000)
            }
        }

        @Suppress("DEPRECATION")
        context("Utils.unescape") {
            test("No escapes.") { Utils.unescape("abc123") shouldBe "abc123" }

            test("Hex escapes with uppercase hex digits.") {
                Utils.unescape("%E4%F6%FC") shouldBe "äöü"
            }

            test("Hex escapes with lowercase hex digits.") {
                Utils.unescape("%e4%f6%fc") shouldBe "äöü"
            }

            test("Unicode escape.") { Utils.unescape("%u0107") shouldBe "ć" }

            test("Unicode escape with lowercase digits.") { Utils.unescape("%u0061") shouldBe "a" }

            test("Characters that do not need escaping.") {
                Utils.unescape("@*_+-./") shouldBe "@*_+-./"
            }

            test("Hex escapes for punctuation.") {
                Utils.unescape("%28") shouldBe "("
                Utils.unescape("%29") shouldBe ")"
                Utils.unescape("%20") shouldBe " "
                Utils.unescape("%7E") shouldBe "~"
            }

            test("A long string with only safe characters.") {
                Utils.unescape(
                    "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@*_+-./",
                ) shouldBe "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789@*_+-./"
            }

            test("A mix of Unicode and hex escapes.") {
                Utils.unescape("%u0041%20%42") shouldBe "A B"
            }

            test("A mix of literal text and hex escapes.") {
                Utils.unescape("hello%20world") shouldBe "hello world"
            }

            test(
                "A literal percent sign that is not followed by a valid escape remains unchanged.",
            ) {
                Utils.unescape("100% sure") shouldBe "100% sure"
            }

            test("Mixed Unicode and hex escapes.") { Utils.unescape("%u0041%65") shouldBe "Ae" }

            test("Escaped percent signs that do not form a valid escape remain unchanged.") {
                Utils.unescape("50%% off") shouldBe "50%% off"
            }

            test("Consecutive escapes producing multiple spaces.") {
                Utils.unescape("%20%u0020") shouldBe "  "
            }

            test("An invalid escape sequence should remain unchanged.") {
                Utils.unescape("abc%g") shouldBe "abc%g"
            }

            test("An invalid Unicode escape sequence should remain unchanged.") {
                // The input "%uZZZZ" is 6 characters long so it passes the length check.
                // However, "ZZZZ" is not valid hex so toInt will throw a NumberFormatException.
                // In that case, the catch block writes the literal '%' and increments i by 1.
                // The remainder of the string is then processed normally.
                // For input "%uZZZZ", the processing is:
                // - At i = 0, encounter '%', then since i+1 is 'u' and there are 6 characters, try
                // block is entered.
                // - "ZZZZ".toInt(16) fails, so the catch writes '%' and i becomes 1.
                // - Then the rest of the string ("uZZZZ") is appended as literal.
                // The expected result is "%uZZZZ".
                Utils.unescape("%uZZZZ") shouldBe "%uZZZZ"

                // Input "%u12" has only 4 characters.
                // For a valid %u escape we need 6 characters.
                // Thus, the branch "Not enough characters for a valid %u escape" is triggered,
                // which writes the literal '%' and increments i.
                // The remainder of the string ("u12") is then appended as literal.
                // Expected output is "%u12".
                Utils.unescape("%u12") shouldBe "%u12"

                // When "%" is the last character of the string (with no following characters),
                // the code writes it as literal.
                // For example, "abc%" should remain "abc%".
                Utils.unescape("abc%") shouldBe "abc%"
            }

            test("huge string") {
                val hugeString = "%E4%F6%FC".repeat(1000000)
                Utils.unescape(hugeString) shouldBe "äöü".repeat(1000000)
            }

            test("leaves trailing '%' literal when incomplete escape") {
                Utils.unescape("%") shouldBe "%"
            }
            test("leaves incomplete %uXXXX literal") { Utils.unescape("%u12") shouldBe "%u12" }
            test("handles bad hex after %") { Utils.unescape("%GZ") shouldBe "%GZ" }
        }

        context("Utils.merge") {
            context("with list limit enforcement") {
                val strictOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val softOne = DecodeOptions(listLimit = 1)

                test("converts every list growth path to an overflow map") {
                    val listScalar =
                        Utils.merge(listOf("a"), "b", softOne)
                            .shouldBeInstanceOf<Utils.OverflowMap>()
                    listScalar shouldBe mapOf("0" to "a", "1" to "b")
                    listScalar.maxIndex shouldBe 1L

                    val scalarList =
                        Utils.merge("a", listOf("b", "c"), softOne)
                            .shouldBeInstanceOf<Utils.OverflowMap>()
                    scalarList shouldBe mapOf("0" to "a", "1" to "b", "2" to "c")
                    scalarList.maxIndex shouldBe 2L

                    val listList =
                        Utils.merge(listOf("a"), listOf("b"), softOne)
                            .shouldBeInstanceOf<Utils.OverflowMap>()
                    listList shouldBe mapOf("0" to "a", "1" to "b")
                    listList.maxIndex shouldBe 1L
                }

                test("throws for every list growth path") {
                    shouldThrow<IndexOutOfBoundsException> {
                        Utils.merge(listOf("a"), "b", strictOne)
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        Utils.merge("a", listOf("b", "c"), strictOne)
                    }
                    shouldThrow<IndexOutOfBoundsException> {
                        Utils.merge(listOf("a"), listOf("b"), strictOne)
                    }
                }

                test("keeps results at the limit and preserves sets") {
                    Utils.merge(emptyList<String>(), "a", strictOne) shouldBe listOf("a")
                    Utils.merge(setOf("a"), "b", softOne) shouldBe setOf("a", "b")
                }

                test("merges mixed list elements by index before enforcing the limit") {
                    val target = listOf(mapOf("x" to "1"), "q")
                    val source = listOf(mapOf("y" to "2"))
                    val expected = listOf(mapOf("x" to "1", "y" to "2"), "q")

                    Utils.merge(target, source, DecodeOptions(listLimit = 2)) shouldBe expected
                    Utils.merge(
                        target,
                        source,
                        DecodeOptions(listLimit = 2, throwOnLimitExceeded = true),
                    ) shouldBe expected
                }
            }

            test("merges custom iterable target with iterable source producing list with wrapper") {
                val target = BoxIterable(listOf("foo"))
                val result = Utils.merge(target, listOf("bar"))

                result.shouldBeInstanceOf<List<*>>()
                result.size shouldBe 2
                result[0] shouldBe target
                result[1] shouldBe "bar"
            }

            test("merges custom iterable target with scalar source into list") {
                val target = BoxIterable(listOf("foo"))
                val result = Utils.merge(target, "bar")

                result.shouldBeInstanceOf<List<*>>()
                result.size shouldBe 2
                result[0] shouldBe target
                result[1] shouldBe "bar"
            }

            test("merges iterables of maps by index and merges entries") {
                val target = listOf(mapOf("a" to 1))
                val source = listOf(mapOf("b" to 2))

                val result = Utils.merge(target, source)
                result shouldBe listOf(mapOf("a" to 1, "b" to 2))
            }

            test("merges custom iterable of maps preserving merge semantics") {
                val target = BoxIterable(listOf(mapOf("a" to 1)))
                val source = listOf(mapOf("b" to 2))

                val result = Utils.merge(target, source)
                result shouldBe listOf(mapOf("a" to 1, "b" to 2))
            }

            test("merges Map with List") {
                Utils.merge(mapOf(0 to "a"), listOf(Undefined(), "b")) shouldBe
                    mapOf(0 to "a", "1" to "b")
            }

            test("merges two objects with the same key and different values") {
                Utils.merge(
                    mapOf("foo" to listOf(mapOf("a" to "a", "b" to "b"), mapOf("a" to "aa"))),
                    mapOf("foo" to listOf(Undefined(), mapOf("b" to "bb"))),
                ) shouldBe
                    mapOf(
                        "foo" to
                            listOf(mapOf("a" to "a", "b" to "b"), mapOf("a" to "aa", "b" to "bb")),
                    )
            }

            test("merges two objects with the same key and different list values") {
                Utils.merge(
                    mapOf("foo" to listOf(mapOf("baz" to listOf("15")))),
                    mapOf("foo" to listOf(mapOf("baz" to listOf(Undefined(), "16")))),
                ) shouldBe mapOf("foo" to listOf(mapOf("baz" to listOf("15", "16"))))
            }

            test("replaces undefined holes when merging list-of-maps") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), mapOf("a" to "b")),
                        listOf(mapOf("x" to "y"), Undefined()),
                    )
                result shouldBe listOf(mapOf("x" to "y"), mapOf("a" to "b"))
            }

            test("merges occupied entries when sparse lists contain holes") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), mapOf("x" to "1")),
                        listOf(Undefined(), mapOf("z" to "3")),
                        DecodeOptions(listLimit = 2),
                    )

                result shouldBe listOf(Undefined(), mapOf("x" to "1", "z" to "3"))
            }

            test("replaces undefined list entry when source provides concrete value") {
                val result = Utils.merge(listOf(Undefined()), listOf("x"))
                result shouldBe listOf("x")
            }

            test("normalizes list merge with undefined holes when parseLists disabled") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), mapOf("a" to "b")),
                        listOf(Undefined(), Undefined()),
                        DecodeOptions(parseLists = false),
                    )
                result shouldBe mapOf("1" to mapOf("a" to "b"))
            }

            test("merge appends scalar to overflow map") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, "d")
                result.shouldBeInstanceOf<Utils.OverflowMap>()
                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any?>
                map["3"] shouldBe "d"
            }

            test("merge iterable into overflow map by index") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, listOf("d", Undefined(), "e"))
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                // occupied slots hold scalars, so qs 6.17.2 appends at the next free indices
                map shouldBe mapOf("0" to "a", "1" to "b", "2" to "c", "3" to "d", "4" to "e")
                map.maxIndex shouldBe 4L
            }

            test("merge preserves overflow metadata across iterable and map targets") {
                val overflow =
                    Utils.OverflowMap().apply {
                        this["1"] = "y"
                        maxIndex = 1L
                    }

                val merged =
                    Utils.merge(listOf("x"), overflow).shouldBeInstanceOf<Utils.OverflowMap>()
                merged shouldBe mapOf("0" to "x", "1" to "y")
                merged.maxIndex shouldBe 1L

                val next = Utils.merge(merged, listOf("z")).shouldBeInstanceOf<Utils.OverflowMap>()
                next shouldBe mapOf("0" to "x", "1" to "y", "2" to "z")
                next.maxIndex shouldBe 2L
            }

            test("merge appending only Undefined iterable to overflow map keeps maxIndex") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, listOf(Undefined(), Undefined()))
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "a"
                map["1"] shouldBe "b"
                map["2"] shouldBe "c"
                map.maxIndex shouldBe 2L
            }

            test("merge scalar with overflow map shifts indices") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge("root", overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "root"
                map["1"] shouldBe "a"
                map["2"] shouldBe "b"
                map["3"] shouldBe "c"
                map.maxIndex shouldBe 3L
            }

            test("merge null with overflow map shifts indices and preserves null at 0") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(null, overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map.containsKey("0") shouldBe true
                map["0"] shouldBe null
                map["1"] shouldBe "a"
                map["2"] shouldBe "b"
                map["3"] shouldBe "c"
                map.maxIndex shouldBe 3L
            }

            test(
                "merge null with mixed-key overflow map shifts numeric keys and preserves null at 0",
            ) {
                val overflow =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["meta"] = "m"
                        maxIndex = 0L
                    }

                val result = Utils.merge(null, overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map.containsKey("0") shouldBe true
                map["0"] shouldBe null
                map["1"] shouldBe "a"
                map["meta"] shouldBe "m"
                map.maxIndex shouldBe 1L
            }

            test("merge Undefined target with overflow map preserves indices without shifting") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(Undefined(), overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "a"
                map["1"] shouldBe "b"
                map["2"] shouldBe "c"
                map.maxIndex shouldBe 2L

                val mixedOverflow =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["meta"] = "m"
                        maxIndex = 0L
                    }
                val mixedResult = Utils.merge(Undefined(), mixedOverflow)
                val mixedMap = mixedResult.shouldBeInstanceOf<Utils.OverflowMap>()
                mixedMap["0"] shouldBe "a"
                mixedMap["meta"] shouldBe "m"
                mixedMap.maxIndex shouldBe 0L
            }

            test("merge Undefined target does not charge sentinel prefix against listLimit") {
                val strictLimitOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val softLimitZero = DecodeOptions(listLimit = 0, throwOnLimitExceeded = false)

                Utils.merge(Undefined(), mapOf("b" to "x"), strictLimitOne) shouldBe
                    listOf(mapOf("b" to "x"))
                Utils.merge(Undefined(), listOf("a"), strictLimitOne) shouldBe listOf("a")
                Utils.merge(Undefined(), setOf("a"), strictLimitOne) shouldBe listOf("a")
                Utils.merge(Undefined(), "x", strictLimitOne) shouldBe listOf("x")

                val softScalar =
                    Utils.merge(Undefined(), "x", softLimitZero)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                softScalar shouldBe mapOf("0" to "x")
                softScalar.maxIndex shouldBe 0L
            }

            test("merge null target with plain map enforces listLimit and retains null") {
                val strictLimitOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = true)
                val softLimitOne = DecodeOptions(listLimit = 1, throwOnLimitExceeded = false)
                val limitTwo = DecodeOptions(listLimit = 2, throwOnLimitExceeded = true)

                shouldThrow<IndexOutOfBoundsException> {
                    Utils.merge(null, mapOf("b" to "x"), strictLimitOne)
                }

                val soft =
                    Utils.merge(null, mapOf("b" to "x"), softLimitOne)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                soft.containsKey("0") shouldBe true
                soft["0"] shouldBe null
                soft["1"] shouldBe mapOf("b" to "x")
                soft.maxIndex shouldBe 1L

                Utils.merge(null, mapOf("b" to "x"), limitTwo) shouldBe
                    listOf(null, mapOf("b" to "x"))

                // null as merge source is a value: no-op without strictMerge, a pair with it
                val target = mapOf("k" to "v")
                Utils.merge(target, null, DecodeOptions(strictMerge = false)) shouldBe target
                Utils.merge(target, null) shouldBe listOf(target, null)
                // null as occupied list element vs absent map key insertion
                Utils.merge(listOf(null), "y", limitTwo) shouldBe listOf(null, "y")
                Utils.merge(mapOf("a" to "1"), mapOf("b" to null)) shouldBe
                    mapOf("a" to "1", "b" to null)
            }

            test("merge map into overflow map preserves maxIndex") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                val result = Utils.merge(overflow, mapOf("extra" to "x"))
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["extra"] shouldBe "x"
                map.maxIndex shouldBe 2L
            }

            test("merge scalar with mixed-key overflow map shifts numeric keys only") {
                val overflow =
                    Utils.OverflowMap().apply {
                        this["0"] = "a"
                        this["meta"] = "m"
                        maxIndex = 0L
                    }

                val result = Utils.merge("root", overflow)
                val map = result.shouldBeInstanceOf<Utils.OverflowMap>()
                map["0"] shouldBe "root"
                map["1"] shouldBe "a"
                map["meta"] shouldBe "m"
                map.maxIndex shouldBe 1L
            }

            test("merge overflow map updates maxIndex for canonical String numeric keys only") {
                val overflow = Utils.combine(listOf("a", "b"), "c", limit = 2)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()
                val marker = Any()

                val merged =
                    Utils.merge(
                        overflow,
                        linkedMapOf<Any?, Any?>(
                            -1 to "neg",
                            5 to "int",
                            7L to "long",
                            100 to "non-string-int",
                            "050" to "leading-zero",
                            "9007199254740992" to "above-safe",
                            Long.MAX_VALUE to "too-big",
                            "9" to "string-int",
                            "meta" to "meta",
                            marker to "marker",
                        ),
                    )

                val map = merged.shouldBeInstanceOf<Utils.OverflowMap>()
                map["9"] shouldBe "string-int"
                map["meta"] shouldBe "meta"
                map.maxIndex shouldBe 9L
            }

            test("merge list-of-maps normalizes undefined tail when parseLists is false") {
                val result =
                    Utils.merge(
                        listOf(mapOf("a" to "1")),
                        listOf(mapOf("b" to "2"), Undefined()),
                        DecodeOptions(parseLists = false),
                    )

                result shouldBe mapOf("0" to mapOf("a" to "1", "b" to "2"))
            }

            test("merges two objects with the same key and different values into a list") {
                Utils.merge(
                    mapOf("foo" to listOf(mapOf("a" to "b"))),
                    mapOf("foo" to listOf(mapOf("c" to "d"))),
                ) shouldBe mapOf("foo" to listOf(mapOf("a" to "b", "c" to "d")))
            }

            test("merges true into null") { Utils.merge(null, true) shouldBe listOf(null, true) }

            test("returns target unchanged when source is null and strictMerge is off") {
                val target = mapOf("a" to 1)
                Utils.merge(target, null, DecodeOptions(strictMerge = false)) shouldBe target
            }

            test("pairs a null source with a map target under strictMerge") {
                Utils.merge(mapOf("a" to 1), null) shouldBe listOf(mapOf("a" to 1), null)
            }

            test("merges null into a list") {
                val result = Utils.merge(null, listOf(42))
                result shouldBe listOf(null, 42)
                result.shouldBeInstanceOf<List<Int?>>()
            }

            test("merges null into a set") {
                val result = Utils.merge(null, setOf("foo"))
                result shouldBe listOf(null, "foo")
                result.shouldBeInstanceOf<List<String?>>()
            }

            test("merges String into set") {
                val result = Utils.merge(setOf("foo"), "bar")
                result shouldBe setOf("foo", "bar")
                result.shouldBeInstanceOf<Set<String>>()
            }

            test("ignores Undefined source when target is map") {
                Utils.merge(mapOf("a" to "b"), Undefined()) shouldBe mapOf("a" to "b")
            }

            test("does not add empty-string key when merging scalar into map") {
                Utils.merge(mapOf("a" to "b"), "", DecodeOptions(strictMerge = false)) shouldBe
                    mapOf("a" to "b")
            }

            test("keeps an empty-string source as a pair with a map target under strictMerge") {
                Utils.merge(mapOf("a" to "b"), "") shouldBe listOf(mapOf("a" to "b"), "")
            }

            test("strictMerge wraps map and scalar in a list by default") {
                Utils.merge(mapOf("foo" to "bar"), "baz") shouldBe
                    listOf(mapOf("foo" to "bar"), "baz")
            }

            test("strictMerge=false adds a scalar string as a map key") {
                Utils.merge(
                    mapOf("foo" to "bar"),
                    "baz",
                    DecodeOptions(strictMerge = false),
                ) shouldBe mapOf("foo" to "bar", "baz" to true)
            }

            test("merges two objects with the same key") {
                val result = Utils.merge(mapOf("a" to "b"), mapOf("a" to "c"))
                result shouldBe mapOf("a" to listOf("b", "c"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("a")
                map["a"].shouldBeInstanceOf<List<String>>()
            }

            test("merges a standalone and an object into a list") {
                Utils.merge(mapOf("foo" to "bar"), mapOf("foo" to mapOf("first" to "123"))) shouldBe
                    mapOf("foo" to listOf("bar", mapOf("first" to "123")))
            }

            test("merges a standalone and two objects into a list") {
                Utils.merge(
                    mapOf("foo" to listOf("bar", mapOf("first" to "123"))),
                    mapOf("foo" to mapOf("second" to "456")),
                ) shouldBe
                    mapOf(
                        "foo" to
                            mapOf("0" to "bar", "1" to mapOf("first" to "123"), "second" to "456"),
                    )
            }

            test("merges an object sandwiched by two standalones into a list") {
                Utils.merge(
                    mapOf("foo" to listOf("bar", mapOf("first" to "123", "second" to "456"))),
                    mapOf("foo" to "baz"),
                ) shouldBe
                    mapOf("foo" to listOf("bar", mapOf("first" to "123", "second" to "456"), "baz"))
            }

            test("merges two lists into a list") {
                val result1 = Utils.merge(listOf("foo"), listOf("bar", "xyzzy"))
                result1 shouldBe listOf("foo", "bar", "xyzzy")
                result1.shouldBeInstanceOf<List<String>>()

                val result2 =
                    Utils.merge(
                        mapOf("foo" to listOf("baz")),
                        mapOf("foo" to listOf("bar", "xyzzy")),
                    )
                result2 shouldBe mapOf("foo" to listOf("baz", "bar", "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result2 as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<List<String>>()
            }

            test("merges two sets into a list") {
                val result1 = Utils.merge(setOf("foo"), setOf("bar", "xyzzy"))
                result1 shouldBe setOf("foo", "bar", "xyzzy")
                result1.shouldBeInstanceOf<Set<String>>()

                val result2 =
                    Utils.merge(mapOf("foo" to setOf("baz")), mapOf("foo" to setOf("bar", "xyzzy")))
                result2 shouldBe mapOf("foo" to setOf("baz", "bar", "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result2 as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Set<String>>()
            }

            test("merges a set into a list") {
                val result =
                    Utils.merge(mapOf("foo" to listOf("baz")), mapOf("foo" to setOf("bar")))
                result shouldBe mapOf("foo" to listOf("baz", "bar"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<List<String>>()
            }

            test("merges a list into a set") {
                val result =
                    Utils.merge(mapOf("foo" to setOf("baz")), mapOf("foo" to listOf("bar")))
                result shouldBe mapOf("foo" to setOf("baz", "bar"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Set<String>>()
            }

            test("merges a set into a list with multiple elements") {
                val result =
                    Utils.merge(
                        mapOf("foo" to listOf("baz")),
                        mapOf("foo" to setOf("bar", "xyzzy")),
                    )
                result shouldBe mapOf("foo" to listOf("baz", "bar", "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<List<String>>()
            }

            test("merges an object into a list") {
                val result =
                    Utils.merge(
                        mapOf("foo" to listOf("bar")),
                        mapOf("foo" to mapOf("baz" to "xyzzy")),
                    )
                result shouldBe mapOf("foo" to mapOf("0" to "bar", "baz" to "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Map<String, String>>()
            }

            test("merges a list into an object") {
                val result =
                    Utils.merge(
                        mapOf("foo" to mapOf("bar" to "baz")),
                        mapOf("foo" to listOf("xyzzy")),
                    )
                result shouldBe mapOf("foo" to mapOf("bar" to "baz", "0" to "xyzzy"))

                @Suppress("UNCHECKED_CAST") val map = result as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Map<String, String>>()
            }

            test("merge set with undefined with another set") {
                val undefined = Undefined()

                val result1 =
                    Utils.merge(
                        mapOf("foo" to setOf("bar")),
                        mapOf("foo" to setOf(undefined, "baz")),
                    )
                result1 shouldBe mapOf("foo" to setOf("bar", "baz"))

                @Suppress("UNCHECKED_CAST") val map1 = result1 as Map<String, Any>
                map1.shouldContainKey("foo")
                map1["foo"].shouldBeInstanceOf<Set<String>>()

                val result2 =
                    Utils.merge(
                        mapOf("foo" to setOf(undefined, "bar")),
                        mapOf("foo" to setOf("baz")),
                    )
                result2 shouldBe mapOf("foo" to setOf("bar", "baz"))

                @Suppress("UNCHECKED_CAST") val map2 = result2 as Map<String, Any>
                map2.shouldContainKey("foo")
                map2["foo"].shouldBeInstanceOf<Set<String>>()
            }

            test("merge set of Maps with another set of Maps") {
                val result1 =
                    Utils.merge(setOf(mapOf("bar" to "baz")), setOf(mapOf("baz" to "xyzzy")))
                result1 shouldBe setOf(mapOf("bar" to "baz", "baz" to "xyzzy"))
                result1.shouldBeInstanceOf<Set<Map<String, String>>>()

                val result2 =
                    Utils.merge(
                        mapOf("foo" to setOf(mapOf("bar" to "baz"))),
                        mapOf("foo" to setOf(mapOf("baz" to "xyzzy"))),
                    )
                result2 shouldBe mapOf("foo" to setOf(mapOf("bar" to "baz", "baz" to "xyzzy")))

                @Suppress("UNCHECKED_CAST") val map = result2 as Map<String, Any>
                map.shouldContainKey("foo")
                map["foo"].shouldBeInstanceOf<Set<Map<String, String>>>()
            }

            test("merge trims undefined placeholders when parseLists disabled") {
                val result =
                    Utils.merge(
                        listOf(Undefined(), "keep"),
                        emptyList<String>(),
                        DecodeOptions(parseLists = false),
                    )
                result shouldBe mapOf<String, Any?>("1" to "keep")
            }

            test(
                "merge scalar with list preserves sparse Undefined holes and strips them for non-list iterables",
            ) {
                val listResult = Utils.merge("left", listOf("right", Undefined()))
                listResult shouldBe listOf("left", "right", Undefined())

                val setResult = Utils.merge("left", linkedSetOf("right", Undefined()))
                setResult shouldBe listOf("left", "right")
            }

            test("merge iterable target with map source indexes existing elements") {
                val result = Utils.merge(listOf("a", Undefined()), mapOf("b" to "c"))
                result shouldBe mapOf<String, Any?>("0" to "a", "b" to "c")
            }

            test("merge handles map sources that are also iterable") {
                val hybrid = IterableMap(mutableMapOf("x" to "1", "y" to Undefined()))

                val folded = Utils.merge("anchor", hybrid)

                folded.shouldBeInstanceOf<MutableList<*>>()
                folded shouldBe mutableListOf("anchor", "1")

                decode(linkedMapOf("a" to "anchor", "[a]" to hybrid))["a"] shouldBe folded
                decode(mapOf("a[]" to hybrid))["a"] shouldBe listOf("1")
                hybrid["y"].shouldBeInstanceOf<Undefined>()
            }

            test("folds the current copied values of an iterable map after an alias merge") {
                val backing = linkedMapOf<String, Any?>("old" to "v")
                val wrapper = IterableMap(backing)
                val added = IterableMap(linkedMapOf("new" to "w"))
                val result = decode(linkedMapOf("a" to wrapper, "[a]" to added, "b[]" to wrapper))

                result shouldBe
                    mapOf("a" to mapOf("old" to "v", "new" to "w"), "b" to listOf("v", "w"))
                backing shouldBe mapOf("old" to "v")
            }

            test("an iterable-to-map conversion leaves other aliases on the detached original") {
                val source = linkedMapOf<String, Any?>("old" to "v")
                val iterable = IterableMap(source)
                val decoded =
                    decode(
                        linkedMapOf(
                            "a" to iterable,
                            "[a]" to mapOf("extra" to "w"),
                            "b[]" to iterable,
                        ),
                    )

                decoded shouldBe mapOf("a" to mapOf("0" to "v", "extra" to "w"), "b" to listOf("v"))
                source shouldBe mapOf("old" to "v")
            }

            test("retains an explicit values projection when an alias widens to an identity map") {
                val original = linkedMapOf<String, Any?>("old" to "v")
                val wrapper = IterableMap(original)
                val additional =
                    object : IdentityHashMap<String, Any?>(), IterableValuesMap<String, Any?> {}
                val key = String(charArrayOf('n', 'e', 'w'))
                additional[key] = "w"

                val decoded =
                    decode(linkedMapOf("a" to wrapper, "[a]" to additional, "b[]" to wrapper))
                val widened = decoded["a"].shouldBeInstanceOf<IdentityHashMap<*, *>>()
                widened[key] shouldBe "w"
                widened.size shouldBe 2
                val values = decoded["b"].shouldBeInstanceOf<List<*>>()
                values.size shouldBe 2
                values.toSet() shouldBe setOf("v", "w")
                original shouldBe mapOf("old" to "v")
            }

            test(
                "keeps a custom key projection when the initial key and value are the same object",
            ) {
                val old = String(charArrayOf('o', 'l', 'd'))
                val backing = linkedMapOf<String, Any?>(old to old)
                val wrapper =
                    object : MutableMap<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator() = backing.keys.iterator()
                    }
                val added = IterableMap(linkedMapOf("new" to "w"))
                val result = decode(linkedMapOf("a" to wrapper, "[a]" to added, "b[]" to wrapper))

                result shouldBe
                    mapOf("a" to mapOf("old" to "old", "new" to "w"), "b" to listOf("old"))
                backing shouldBe mapOf("old" to "old")
            }

            test("expands a custom map iterator once even if it returns a single-use cursor") {
                val backing = linkedMapOf<String, Any?>("key" to "value")
                val cursor = backing.keys.iterator()
                var requests = 0
                val wrapper =
                    object : Map<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator(): Iterator<Any?> {
                            requests++
                            return cursor
                        }
                    }

                decode(mapOf("a[]" to wrapper)) shouldBe mapOf("a" to listOf("key"))
                requests shouldBe 1
            }

            test("consumes a single-use custom map iterator once for a positional merge") {
                val child = linkedMapOf("old" to "v")
                val backing = linkedMapOf<String, Any?>("element" to child)
                val cursor = backing.values.iterator()
                var requests = 0
                val wrapper =
                    object : Map<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator(): Iterator<Any?> {
                            requests++
                            return cursor
                        }
                    }

                decode(linkedMapOf("a" to wrapper, "[a]" to listOf(mapOf("new" to "w")))) shouldBe
                    mapOf("a" to listOf(mapOf("old" to "v", "new" to "w")))
                requests shouldBe 1
                child shouldBe mapOf("old" to "v")
            }

            test("preserves a custom map with a scalar projection alongside a list of maps") {
                val backing = linkedMapOf<String, Any?>("key" to "value")
                val wrapper =
                    object : Map<String, Any?> by backing, Iterable<Any?> {
                        override fun iterator() = backing.keys.iterator()
                    }

                val decoded =
                    decode(linkedMapOf("a" to wrapper, "[a]" to listOf(mapOf("new" to "w"))))
                val output = decoded["a"].shouldBeInstanceOf<List<*>>()
                output.size shouldBe 2
                output[0] shouldBe backing
                output[0] shouldNotBeSameInstanceAs wrapper
                output[1] shouldBe mapOf("new" to "w")
            }

            test("folding iterable map values preserves the identity of copied children") {
                val child = linkedMapOf<String, Any?>("old" to "v")
                val wrapper = IterableMap(linkedMapOf("child" to child))
                val added = IterableMap(linkedMapOf("new" to "w"))
                val result =
                    decode(
                        linkedMapOf("a" to wrapper, "[a]" to added, "b[]" to wrapper, "c" to child),
                    )

                val map = result["a"].shouldBeInstanceOf<Map<*, *>>()
                val list = result["b"].shouldBeInstanceOf<List<*>>()
                list.size shouldBe 2
                list[0] shouldBeSameInstanceAs map["child"]
                list[0] shouldBeSameInstanceAs result["c"]
                list[0] shouldNotBeSameInstanceAs child
                list[1] shouldBe "w"
            }

            test("finalizes a widened alias in a map newly created inside a Set merge") {
                val child = sortedMapOf(1 to "one")
                val wrapper = IterableMap(linkedMapOf("child" to child))
                val result =
                    decode(
                        linkedMapOf(
                            "a" to setOf(wrapper),
                            "[a]" to listOf(mapOf("extra" to "value")),
                            "b" to child,
                            "b[new]" to "two",
                        ),
                    )
                val set = result["a"].shouldBeInstanceOf<Set<*>>()
                val mergedMap = set.single().shouldBeInstanceOf<Map<*, *>>()
                mergedMap["0"] shouldBeSameInstanceAs result["b"]
                mergedMap["extra"] shouldBe "value"
                set.contains(mergedMap) shouldBe true
                child shouldBe sortedMapOf(1 to "one")
            }

            test(
                "merges a non-list iterable into a map without renumbering holes or sharing inputs",
            ) {
                val shared = linkedMapOf("value" to "before")
                val iterable = BoxIterable(listOf(Undefined(), shared))
                val result =
                    decode(
                        linkedMapOf(
                            "a" to mapOf("field" to "value"),
                            "[a]" to iterable,
                            "b" to shared,
                            "b[added]" to "after",
                        ),
                    )
                val merged = result["a"].shouldBeInstanceOf<Map<*, *>>()
                merged shouldBe
                    mapOf("field" to "value", "1" to mapOf("value" to "before", "added" to "after"))
                merged["1"] shouldBeSameInstanceAs result["b"]
                shared shouldBe mapOf("value" to "before")
            }

            test("merge flattens iterable maps into iterable targets") {
                val target = IterableMap(mutableMapOf("name" to "keep", "drop" to Undefined()))
                val merged = Utils.merge(target, mapOf("extra" to "value"))

                merged.shouldBeInstanceOf<MutableMap<*, *>>()
                merged shouldBe mutableMapOf("0" to "keep", "extra" to "value")

                decode(linkedMapOf("a" to target, "[a]" to mapOf("extra" to "value")))["a"] shouldBe
                    merged
            }

            test("hybrid map entry views use the same key rules as the map") {
                val key = EqualBox("same", 1)
                val other = EqualBox("same", 2)
                val text = String("text".toCharArray())
                val map =
                    Utils.HybridIdentityMap().apply {
                        put(key, null)
                        put(text, "value")
                    }
                val entries = map.entries

                entries.contains(SimpleEntry(other, null)) shouldBe false
                entries.remove(SimpleEntry(other, null)) shouldBe false
                entries.contains(SimpleEntry(key, null)) shouldBe true
                entries.remove(SimpleEntry(key, "wrong value")) shouldBe false
                entries.remove(SimpleEntry(key, null)) shouldBe true
                entries.remove(SimpleEntry(String(text.toCharArray()), "value")) shouldBe true
                map.isEmpty() shouldBe true
            }
        }

        context("Utils.combine") {
            test("throws when concatenation exceeds the limit") {
                shouldThrow<IndexOutOfBoundsException> {
                    Utils.combine(
                        listOf("a", "b", "c"),
                        "d",
                        limit = 3,
                        throwOnLimitExceeded = true,
                    )
                }
                shouldThrow<IndexOutOfBoundsException> {
                    Utils.combine(emptyList<String>(), "a", limit = 0, throwOnLimitExceeded = true)
                }
            }

            test("throws before mutating an existing overflow map") {
                val overflow = Utils.combine(listOf("a"), "b", limit = 1)
                overflow.shouldBeInstanceOf<Utils.OverflowMap>()

                shouldThrow<IndexOutOfBoundsException> {
                    Utils.combine(
                        overflow,
                        listOf("c", "d"),
                        limit = 1,
                        throwOnLimitExceeded = true,
                    )
                }
                overflow shouldBe mapOf("0" to "a", "1" to "b")
                overflow.maxIndex shouldBe 1L
            }

            test("keeps concatenation within the limit") {
                Utils.combine(listOf("a"), "b", limit = 5, throwOnLimitExceeded = true) shouldBe
                    listOf("a", "b")
            }

            test("overflow appends preserve positions across empty and Undefined collections") {
                val overflow =
                    Utils.combine(listOf("a", "b"), "c", limit = 2)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                Utils.combine(overflow, emptyList<Any?>(), limit = 2)
                overflow shouldBe mapOf("0" to "a", "1" to "b", "2" to "c")
                overflow.maxIndex shouldBe 2L

                val undefined = Undefined()
                Utils.combine(overflow, listOf("d", undefined, "e"), limit = 2)
                Utils.combine(overflow, "f", limit = 2)
                overflow shouldBe
                    mapOf(
                        "0" to "a",
                        "1" to "b",
                        "2" to "c",
                        "3" to "d",
                        "4" to undefined,
                        "5" to "e",
                        "6" to "f",
                    )
                overflow.maxIndex shouldBe 6L
            }

            test("combine overflows when listLimit is negative") {
                val result = Utils.combine("a", "b", limit = -1)
                result.shouldBeInstanceOf<Utils.OverflowMap>()
                result shouldBe mapOf("0" to "a", "1" to "b")
            }

            test("first overflow keeps the slot of an undefined list member unoccupied") {
                val result =
                    Utils.combine(listOf("head", Undefined()), "tail", limit = 2)
                        .shouldBeInstanceOf<Utils.OverflowMap>()
                result shouldBe mapOf("0" to "head", "2" to "tail")
                Utils.combine(result, "next", limit = 2) shouldBeSameInstanceAs result
                result shouldBe mapOf("0" to "head", "2" to "tail", "3" to "next")
            }

            test("both lists") {
                val a = listOf(1)
                val b = listOf(2)
                val combined = Utils.combine<Int>(a, b)

                a shouldBe listOf(1)
                b shouldBe listOf(2)
                a shouldNotBeSameInstanceAs combined
                b shouldNotBeSameInstanceAs combined
                combined shouldBe listOf(1, 2)
            }

            test("one list, one non-list") {
                val aN = 1
                val a = listOf(aN)
                val bN = 2
                val b = listOf(bN)

                val combinedAnB = Utils.combine<Int>(aN, b)
                b shouldBe listOf(bN)
                combinedAnB shouldBe listOf(1, 2)

                val combinedABn = Utils.combine<Int>(a, bN)
                a shouldBe listOf(aN)
                combinedABn shouldBe listOf(1, 2)
            }

            test("neither is a list") {
                val a = 1
                val b = 2
                val combined = Utils.combine<Int>(a, b)

                combined shouldBe listOf(1, 2)
            }

            test("combine list and scalar preserves order") {
                Utils.combine<String>(listOf("a"), "b") shouldBe listOf("a", "b")
                Utils.combine<Int>(1, listOf(2, 3)) shouldBe listOf(1, 2, 3)
            }
        }

        context("Utils.interpretNumericEntities") {
            test("returns input unchanged when there are no entities") {
                Utils.interpretNumericEntities("hello world") shouldBe "hello world"
                Utils.interpretNumericEntities("100% sure") shouldBe "100% sure"
            }

            test("decodes a single decimal entity") {
                Utils.interpretNumericEntities("A = &#65;") shouldBe "A = A"
                Utils.interpretNumericEntities("&#48;&#49;&#50;") shouldBe "012"
            }

            test("decodes multiple entities in a sentence") {
                val input = "Hello &#87;&#111;&#114;&#108;&#100;!"
                val expected = "Hello World!"
                Utils.interpretNumericEntities(input) shouldBe expected
            }

            test("decodes surrogate pair represented as two decimal entities (emoji)") {
                // U+1F4A9 (💩) as surrogate halves: 55357 (0xD83D), 56489 (0xDCA9)
                Utils.interpretNumericEntities("&#55357;&#56489;") shouldBe "💩"
            }

            test("decodes single entity above BMP as surrogate pair") {
                Utils.interpretNumericEntities("&#128169;") shouldBe "💩"
            }

            test("entities can appear at string boundaries") {
                Utils.interpretNumericEntities("&#65;BC") shouldBe "ABC"
                Utils.interpretNumericEntities("ABC&#33;") shouldBe "ABC!"
                Utils.interpretNumericEntities("&#65;") shouldBe "A"
            }

            test("mixes literals and entities") {
                // '=' is 61
                Utils.interpretNumericEntities("x&#61;y") shouldBe "x=y"
                Utils.interpretNumericEntities("x=&#61;y") shouldBe "x==y"
            }

            test("malformed or unsupported patterns remain unchanged") {
                // No digits
                Utils.interpretNumericEntities("&#;") shouldBe "&#;"
                // Missing terminating semicolon
                Utils.interpretNumericEntities("&#12") shouldBe "&#12"
                // Hex form not supported by this decoder
                Utils.interpretNumericEntities("&#x41;") shouldBe "&#x41;"
                // Space inside
                Utils.interpretNumericEntities("&# 12;") shouldBe "&# 12;"
                // Negative / non-digit after '#'
                Utils.interpretNumericEntities("&#-12;") shouldBe "&#-12;"
                // Mixed garbage
                Utils.interpretNumericEntities("&#+;") shouldBe "&#+;"
            }

            test("code points above U+10FFFF decode to U+FFFD (Decision A, Node qs 6.17.2)") {
                // Max valid is 0x10FFFF (1114111). One above is not a code point.
                Utils.interpretNumericEntities("&#1114112;") shouldBe "\uFFFD"
                Utils.interpretNumericEntities("&#1114172;") shouldBe "\uFFFD" // not '<'
                // Max valid boundary 0x10FFFF decodes to surrogate pair
                Utils.interpretNumericEntities("&#1114111;") shouldBe
                    String(Character.toChars(0x10FFFF))
                // Leading zeros still decode properly
                Utils.interpretNumericEntities("&#0;") shouldBe "\u0000"
                Utils.interpretNumericEntities("&#0000000000000065;") shouldBe "A"
                // Values that would wrap 32-bit Int must not wrap
                Utils.interpretNumericEntities("&#4294967361;") shouldBe "\uFFFD"
                Utils.interpretNumericEntities("&#99999999999999999999;") shouldBe "\uFFFD"
                Utils.interpretNumericEntities("a&#1114112;b&#65;") shouldBe "a\uFFFDbA"
                val hugeEntity = "&#${"9".repeat(5000)};"
                Utils.interpretNumericEntities(hugeEntity) shouldBe "\uFFFD"
                Utils.interpretNumericEntities("&#${"0".repeat(5000)}65;") shouldBe "A"
                // Non-ASCII Unicode digits (Arabic-Indic / fullwidth) must stay literal
                Utils.interpretNumericEntities("&#\u0666\u0665;") shouldBe "&#\u0666\u0665;"
                Utils.interpretNumericEntities("&#\uFF16\uFF15;") shouldBe "&#\uFF16\uFF15;"
            }

            test("a lone surrogate-half entity decodes to U+FFFD") {
                for (code in listOf(0xD800, 0xDBFF, 0xDC00, 0xDFFF)) {
                    Utils.interpretNumericEntities("&#$code;") shouldBe "\uFFFD"
                    Utils.interpretNumericEntities("a&#$code;z") shouldBe "a\uFFFDz"
                }
                // a low half first, or a high half not followed by a low half, never pairs
                Utils.interpretNumericEntities("&#56832;&#55357;") shouldBe "\uFFFD\uFFFD"
                Utils.interpretNumericEntities("&#56320;&#56320;") shouldBe "\uFFFD\uFFFD"
                Utils.interpretNumericEntities("&#55357;&#65;") shouldBe "\uFFFDA"
                Utils.interpretNumericEntities("&#55357;&#1114112;") shouldBe "\uFFFD\uFFFD"
            }

            test("surrogate-pair entities decode wherever they appear") {
                val pair = "&#55357;&#56832;" // U+1F600
                Utils.interpretNumericEntities(pair) shouldBe "\uD83D\uDE00"
                Utils.interpretNumericEntities("a${pair}b") shouldBe "a\uD83D\uDE00b"
                Utils.interpretNumericEntities(pair + pair) shouldBe "\uD83D\uDE00\uD83D\uDE00"
                // an unpaired high half before a pair is U+FFFD, then the pair decodes
                Utils.interpretNumericEntities("&#55357;$pair") shouldBe "\uFFFD\uD83D\uDE00"
                Utils.interpretNumericEntities("$pair&#56832;") shouldBe "\uD83D\uDE00\uFFFD"
            }
        }

        context("Utils.apply") {
            test("apply on scalar and list") {
                Utils.apply<Int>(3) { it * 2 } shouldBe 6
                Utils.apply<Int>(listOf(1, 2)) { it + 1 } shouldBe listOf(2, 3)
            }
        }

        context("Utils.isNonNullishPrimitive and isEmpty") {
            test("treats URI as primitive, honors skipNulls for empty string") {
                Utils.isNonNullishPrimitive(URI("https://example.com")) shouldBe true
                Utils.isNonNullishPrimitive("", skipNulls = true) shouldBe false
                Utils.isNonNullishPrimitive(URI(""), skipNulls = true) shouldBe false
                Utils.isNonNullishPrimitive(URI("/a"), skipNulls = true) shouldBe true
            }
        }

        context("Utils.isEmpty") {
            test("distinguishes null, undefined, and empty strings from non-empty strings") {
                Utils.isEmpty(null) shouldBe true
                Utils.isEmpty(Undefined()) shouldBe true
                Utils.isEmpty("") shouldBe true
                Utils.isEmpty("value") shouldBe false
            }

            test("empty collections and maps") {
                Utils.isEmpty(emptyMap<String, Any?>()) shouldBe true
                Utils.isEmpty(emptyList<String>()) shouldBe true
            }

            test("non-empty collections and non-matching types") {
                Utils.isEmpty(listOf(1)) shouldBe false
                Utils.isEmpty(mapOf("a" to 1)) shouldBe false
                Utils.isEmpty(42) shouldBe false
            }
        }

        context("Utils.isNonNullishPrimitive extras") {
            test("returns true for Boolean, Number, Enum, Instant, LocalDateTime") {
                Utils.isNonNullishPrimitive(true) shouldBe true
                Utils.isNonNullishPrimitive(42) shouldBe true
                Utils.isNonNullishPrimitive(3.14) shouldBe true
                Utils.isNonNullishPrimitive(DummyEnum.LOREM) shouldBe true
                Utils.isNonNullishPrimitive(java.time.Instant.now()) shouldBe true
                Utils.isNonNullishPrimitive(java.time.LocalDateTime.now()) shouldBe true
            }

            test("returns false for null, Undefined, Map, Iterable") {
                Utils.isNonNullishPrimitive(null) shouldBe false
                Utils.isNonNullishPrimitive(Undefined()) shouldBe false
                Utils.isNonNullishPrimitive(mapOf("a" to 1)) shouldBe false
                Utils.isNonNullishPrimitive(listOf(1)) shouldBe false
            }

            test("returns true for unknown object types") {
                Utils.isNonNullishPrimitive(Any()) shouldBe true
            }
        }

        context("Utils.decode extras") {
            test("returns null for null input") { Utils.decode(null) shouldBe null }

            test("ISO-8859-1 decode with valid percent-encoded input") {
                Utils.decode("%41%42", StandardCharsets.ISO_8859_1) shouldBe "AB"
            }

            test("decode with null charset falls back to UTF-8") {
                Utils.decode("caf%C3%A9", null) shouldBe "café"
            }

            test("UTF-8 decode replaces plus with space") {
                Utils.decode("a+b", StandardCharsets.UTF_8) shouldBe "a b"
            }
        }

        context("Utils.merge extras") {
            test("merge where both target and source list entries are Undefined") {
                val result = Utils.merge(listOf(Undefined()), listOf(Undefined()))
                result shouldBe listOf(Undefined())
            }

            test("merge source map into target map") {
                val target = mutableMapOf<String, Any?>("a" to "1")
                val source = mapOf<Any?, Any?>("b" to "2")
                val result = Utils.merge(target, source)
                result.shouldBeInstanceOf<Map<*, *>>()
                result["a"] shouldBe "1"
                result["b"] shouldBe "2"
            }

            test("merge with source null keeps it as a value (qs 6.17.2)") {
                Utils.merge("hello", null) shouldBe listOf("hello", null)
            }
        }

        context("Utils.compact extras") {
            test("compact removes Undefined from nested mutable lists") {
                val inner = mutableListOf<Any?>(Undefined(), "a")
                val root = mutableMapOf<String, Any?>("list" to inner)
                Utils.compact(root)
                inner shouldBe mutableListOf("a")
            }

            test("compact with allowSparseLists replaces Undefined with null") {
                val inner = mutableListOf<Any?>(Undefined(), "a")
                val root = mutableMapOf<String, Any?>("list" to inner)
                Utils.compact(root, allowSparseLists = true)
                inner shouldBe mutableListOf(null, "a")
            }

            test("compact handles nested mutable maps inside lists") {
                val nested = mutableMapOf<String, Any?>("x" to Undefined(), "y" to "v")
                val inner = mutableListOf<Any?>(nested)
                val root = mutableMapOf<String, Any?>("list" to inner)
                Utils.compact(root)
                nested.containsKey("x") shouldBe false
                nested["y"] shouldBe "v"
            }

            test("compact handles nested mutable lists inside lists") {
                val nested = mutableListOf<Any?>(Undefined(), "v")
                val inner = mutableListOf<Any?>(nested)
                val root = mutableMapOf<String, Any?>("list" to inner)
                Utils.compact(root)
                nested shouldBe mutableListOf("v")
            }
        }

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

private class EqualBox(val label: String, val order: Int) {
    override fun equals(other: Any?): Boolean = other is EqualBox && other.label == label

    override fun hashCode(): Int = label.hashCode()
}

private class BoxIterable<T>(private val items: List<T>) : Iterable<T> {
    override fun iterator(): Iterator<T> = items.iterator()
}

private class IterableMap(delegate: MutableMap<String, Any?>) :
    MutableMap<String, Any?> by delegate, IterableValuesMap<String, Any?>
