package io.github.techouse.qskotlin.unit

import io.github.techouse.qskotlin.decode
import io.github.techouse.qskotlin.enums.Format
import io.github.techouse.qskotlin.fixtures.DummyEnum
import io.github.techouse.qskotlin.internal.Utils
import io.github.techouse.qskotlin.models.Undefined
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets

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
    })
