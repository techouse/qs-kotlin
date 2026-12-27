## 3.0.0

Aligns `qs-kotlin` (and integration modules `qs-kotlin-android`, `qs-kotlin-okhttp`, `qs-kotlin-ktor`, and `qs-kotlin-spring-web`) with Node `qs` `6.17.2`, plus two post-`6.17.2` changes: custom-decoder non-mutation hardening, and input order for plain and `[]` values that share a key. This is a major release because `ListFormat.COMMA` wire output and per-item custom `encoder` callbacks, numeric-entity `U+FFFD` replacement (Decision A), ISO-8859-1 `Format.RFC1738` parenthesis escaping, `allowDots` `a.[b]` parsing, falsy/overflow/root-ordering merge shapes, custom-decoder container detachment/aliasing semantics, and the output for arrays change observably.

* [BREAKING] `ListFormat.COMMA` encodes each item separately and joins them with a literal `,`, as Node `qs` `6.17.2` does (Decision B): `a=b,c` instead of `a=b%2Cc`, and `["c,d", "e"]` is `a=c%2Cd,e` (a comma inside an item stays `%2C`). It applies to every `Format`, charset, custom `encoder` (called once per non-`null`, non-`Undefined` item, and for the key unless `encodeValuesOnly` is `true`) and `encodeValuesOnly`. There is no switch to keep the old output
* [BREAKING] `ListFormat.COMMA` with the default `encoder` writes a list, set or map that is an item of the list from its contents (`[1, 2]`, `{b=1}`), also when its class has its own `toString()`; `2.0.2` wrote what that `toString()` returned
* [BREAKING] encode arrays like lists: `Array<*>`, `IntArray`, `LongArray`, `ShortArray`, `FloatArray`, `DoubleArray`, `BooleanArray` and `CharArray` are written item by item in every `ListFormat`, also nested and at the root (`{"a" => intArrayOf(1, 2)}` is `a[0]=1&a[1]=2`, where `2.0.2` wrote the class name and hash, `a=[I@1b6d3586`, and nothing for an array at the root). A custom `encoder` is given the items, not the array, and a `FunctionFilter` is still given the array. As for lists, `depth` counts them and an array that holds itself throws `IndexOutOfBoundsException` outside `ListFormat.COMMA`. A `ByteArray` is still one value, decoded as text
* [BREAKING] align `interpretNumericEntities` (which applies only when the effective charset is ISO-8859-1) with Node `qs` `6.17.2` (Decision A, supersedes the earlier D4 handling): a numeric entity above U+10FFFF (`&#1114112;`, or any run of digits too large for a code point) and a lone surrogate-half entity (`&#55357;` not followed by a low-half entity) decode to U+FFFD instead of staying literal or becoming `?`; two surrogate-half entities still combine into one code point; digit runs are parsed with a bound, so a 5,000-digit entity gives U+FFFD in linear time
* [BREAKING] align `ISO-8859-1` encoding with Node `qs` `6.17.2`: write one numeric entity per code point (`😀` as `%26%23128512%3B`, not two surrogate-half entities), write a lone surrogate as the U+FFFD entity (`%26%2365533%3B`), and encode `(` and `)` in every `Format`, as JavaScript `escape` does (`Format.RFC1738` no longer leaves them bare in `ISO-8859-1` mode)
* [BREAKING] align `allowDots` and merge semantics with Node `qs` `6.17.2`: `allowDots` keeps a dot immediately before `[` in the key (`a.[b]=x` is `{"a." => {"b" => "x"}}`); falsy values (`null`, `""`, `0`, `false`) are real merge values and only the internal `Undefined` is skipped (`{a=keep, [a]=null}` is `{a=[keep, null]}`); later `[]` values and oversized comma groups append flatly to overflow objects (`a[]=1&a[]=2&a[]=3&a[]=4` with `listLimit = 2` is `{0=1, 1=2, 2=3, 3=4}`); an index past `listLimit` keeps its number when a plain value comes first (`a[20]=b&a=` is `{20=b, 21=}` and `a=y&a[21]=x` is `{0=y, 21=x}`) and a scalar-first shift happens only when the source holds key `0`; overflow objects that began as objects or hold a non-index key are not list-like; the list limit counts occupied elements instead of the sparse span; a `strictMerge` conflict starting with a primitive appends later conflicts too; and an oversized comma-split value of `Map` input becomes an overflow object
* [BREAKING] detach caller-owned `Map` and `List` values returned by custom decoders through a single shared `CopyState` before compaction or merging (supplementary post-`6.17.2` non-mutation hardening): caller containers (including fixed-size and unmodifiable collections) are never mutated, clean flat `Map`/`List` results are returned as detached copies while untouched standalone `Set`s preserve identity, and a shared `Map`/`List` reference returned across multiple tokens is copied once per decode, so every place that holds it shares that copy and sees merges into it
* [FIX] encode a `ByteArray` inside a list or map that is an item of a comma list as its text, as everywhere else. `2.0.2` wrote the class name and hash (`a=[[B@1b6d3586]`)
* [FIX] encode a `java.nio.file.Path` as its `toString()`, one value in every `ListFormat`, also as a list item or comma-list item at any depth. `2.0.2` runs out of memory on it, because each name of a path iterates over itself, and writes the names for a comma-list value (`/var/data` as `var,data`). A `Path` at the root writes nothing, like other single values
* [FIX] keep input order when plain and `[]` values share a key under `Duplicates.COMBINE` and `parseLists = true` (upstream Node `qs` `0ca5fa89`, post-`6.17.2`: release `6.17.2` gives `{a=[1, 3, 2]}` for `a=1&a[]=2&a=3`): for example `a[]=x&a=y&a[]=z` and `a=x&a[]=y&a=z` now decode to `{a=[x, y, z]}` (and past `listLimit = 1`, `{a={0=x, 1=y, 2=z}}`), without mutating caller-owned lists or overflow maps returned by a custom decoder
* [FIX] align query-string tokenization with Node `qs` `6.17.2`: split on the first `=` when percent-encoded brackets come after it (`q=%5B1%5D=2` is `{q=[1]=2}`; a bracket group that opens before the first `=`, or a literal `]=`, still ends the key at its `]=`); a bare `a[]` (no `=`) is an empty-bracket key and always combines regardless of `duplicates`; keys that differ only in the hex case of an escape that `decodeDotInKeys` decodes (`%2e`/`%2E`) are the same key for `duplicates`; `charsetSentinel` recognizes the `utf8` sentinel in lowercase hex
* [FIX] `ListFormat.COMMA`: a list holding only `""` is an empty value, not `null` (`a=`, not a bare `a` with `strictNullHandling` or no output with `skipNulls`); only a lone `null` is `null`; a date inside a nested list is written with `dateSerializer`
* [FIX] `charsetSentinel` writes nothing (not even the sentinel or the `?` of `addQueryPrefix`) when no pair is serialized, e.g. with `skipNulls`, an empty `IterableFilter` or an all-null input, as in Node `qs`
* [FIX] no internal placeholder or virtual sparse list is left inside a merged `Set` returned by a custom `decoder` or structured `Map` input, `SparseList` `[]` snapshots drop conflict markers, cyclic promoted `Set` members materialize cleanly, and cyclic nested collections in `ListFormat.COMMA` render iteratively without exhausting the stack
* [FIX] align colliding numeric root keys (`[0]=x&0=y`, `[0][2]=x&0=y`) and opaque indexed values with Node `qs` `6.17.2`, and keep the root an object when a leading `[index]` exceeds `listLimit`
* [PERF] decode repeated, `[]`, sequential, reversed, sparse, nested and mixed scalar/object keys, and indexed/prefilled `Map` input (including wide-gap promoted lists and merged `Set`s), in linear time (16,000 indexed keys with a high `listLimit` took seconds before)
* [PERF] encode a `java.util.LinkedList` without walking there from an end for every item, also when a `sort` or an `IterableFilter` picks the indices
* [CHORE] pin the Node `qs` comparison fixture to `6.17.2` and add native regressions for Node `qs` `6.17.2` parity, shared `Map`/`List` custom-decoder aliases, and non-mutation guarantees

### Migration Guide (`2.x` → `3.0.0`)

- **Comma lists on the wire:** `a=b%2Cc` becomes `a=b,c`. Code that splits the encoded comma by hand must split the literal `,`; `DecodeOptions(comma = true)` already splits only the literal comma, so a list whose items contain commas (`a=c%2Cd,e`) now round-trips (the old `a=c%2Cd%2Ce` decoded to the single string `c,d,e`). A custom `encoder` now receives each non-`null`, non-`Undefined` item individually (and the key when `encodeValuesOnly` is `false`).
- **Arrays:** what an array holds is now part of the output, where it used to be a class name and hash. Check that no array you pass to `encode` holds data that must not be sent, for example a password in a `CharArray`. A `FunctionFilter` can replace or leave out such a value.
- **`FunctionFilter` with `ListFormat.COMMA`:** as in Node `qs` `6.17.2`, the filter is called with the list and then with its items joined (and, when encoding is on, already encoded), so it now sees `a%20b,c` where it used to see `a b,c` for `["a b", "c"]`. A filter that matches the plain joined text should inspect or replace the list value instead.
- **Custom decoder `Map`/`List` detachment and shared aliases:** Previously, flat `Map` and `List` values returned by a custom `decoder` could remain caller-owned references (and be mutated in place or throw on read-only collections during compaction), while repeated references across tokens copied per token on merge. In `3.0.0`, `decode` detaches custom-decoder `Map` and `List` containers together through one shared `CopyState` before compaction or merging:
  - Caller-owned `Map` and `List` containers are never mutated, and read-only/unmodifiable collections are supported safely.
  - Clean flat `Map` and `List` results are returned as fresh detached copies (`res["a"] !== orig`), whereas untouched standalone `Set`s retain caller identity (and are not walked for `Undefined` compaction unless merged).
  - If your custom decoder returns the **same** `Map` or `List` instance for multiple tokens (for example `a=S&b=S&a[x]=T` or `a=S&b=S&a[1]=T`), both keys share one detached copy (`res["a"] === res["b"]`) and in-place merges into `a` are visible through `b` (while a key that already holds a value when the shared container arrives, as in `a[x]=T&a=S&b=S`, merges its entries into that value instead of sharing it, a list-to-map conversion such as `a=S&b=S&a[x]=T` on a shared `List` replaces `a` with a map while `b` keeps the detached list, and combining plain and `[]` spellings or repeated values of one key, as in `a=S&b=S&a[]=T` or `a=S&b=S&a=t`, gives `a` a new outer container whose contents are still the shared copies). Callers that need independently mutable containers per token should return fresh `Map`/`List` instances from their decoder callback.
- **Numeric entities (`interpretNumericEntities`, ISO-8859-1 only):** Code points above `U+10FFFF` and lone surrogate halves now decode to `U+FFFD` instead of staying literal or becoming `?`.
- **ISO-8859-1 encoding & `a.[b]` under `allowDots`:** Characters above `U+FFFF` encode as one numeric entity per code point, `(` / `)` are percent-encoded (`%28`/`%29`) under `Format.RFC1738` in `ISO-8859-1` mode, and `a.[b]=x` with `allowDots = true` keeps the dot on the parent key (`{"a." to {"b" to "x"}}`).
- **Plain and `[]` values under one key:** `a=1&a[]=2&a=3` now gives `{a=[1, 2, 3]}`, as Node `qs` `main` does; `2.0.2` and Node `qs` `6.17.2` give `[1, 3, 2]`.
- **Merge semantics:** inputs such as `a[]=b&a=`, `a[20]=b&a=`, `a=y&a[21]=x`, and `a=s&a[1]=x` (with a small `listLimit`) now keep the empty/falsy values and indices that `6.17.1` dropped or shifted. Post-process the result if you relied on the old output.

## 2.0.2

* [FIX] decoding throws `IndexOutOfBoundsException` when a `Map` input or a custom decoder supplies one container in several places and merging visits too many entries in all (more than 100,000, or ten times the size of the input if that is more; see the README), whatever `throwOnLimitExceeded` says; input without a repeated container is not affected

## 2.0.1

* [FIX] write `Double` and `Float` values like JavaScript `String(x)`, as Node `qs` does: `1e20` as `100000000000000000000`, `1e-6` as `0.000001`, `1e21` as `1e+21`, `1e-7` as `1e-7`, `2.0` as `2`, `-0.0` as `0`, and `NaN`/`Infinity` as in JavaScript; this applies to values, comma lists and keys, and no longer depends on the JDK's `Double.toString` (which is not always the shortest before JDK 19 or on Android)

### Upgrade Notes (`2.0.0` → `2.0.1`)

- **Floating-point output:** whole-number doubles lose their `.0` (`2.0` encodes as `2`), and exponents follow JavaScript (`1.0E7` becomes `10000000`, `1.0E-6` becomes `0.000001`, `1.0E21` becomes `1e+21`). Encode a `String` yourself if you need the JVM form.

## 2.0.0

* [BREAKING] add `Format.WHATWG` enum constant for WHATWG `application/x-www-form-urlencoded` (`URLSearchParams`) encoding; Kotlin exhaustive `when (format)` and Java exhaustive `switch` expressions without an `else`/`default` branch must handle `Format.WHATWG`
* [BREAKING] preserve explicit `null` targets at index `"0"` when merging into maps and overflow maps (matching Node `qs` `6.17.1`, e.g., `a&a[b]=x` under `strictNullHandling = true` now produces `[null, {b=x}]` / `{0=null, 1={b=x}}` and `a&a[2]=x&[a]=y` under `listLimit = 1` produces `{0=null, 3=x, 4=y}` instead of dropping `null`); internal `Undefined` remains a neutral non-shifting target
* [FEAT] add `Format.WHATWG` formatting across core and integration modules (spaces as `+`, `A-Za-z0-9-._*` unencoded, and `~`, `(`, `)` percent-encoded)
* [FIX] align decode behavior with Node `qs` `6.17.1`, including `strictMerge` conflict tracking across repeated object/scalar collisions, 2-element colliding-pair `listLimit` enforcement, sparse `Undefined` hole preservation in scalar-first list merges, falsy primitive merge-source skipping, `depth = 0` single-wrapping-bracket stripping, `allowDots` depth-0 normalization and stray `]` clamping, case-insensitive `%2e`/`%2E` handling, and astral/bounded HTML numeric entity decoding (Decision D4)
* [FIX] align encode behavior with Node `qs` `6.17.1`: replace lone UTF-16 surrogates with `%EF%BF%BD`, encode Latin-1 `+` as `%2B`, preserve separator dots when `encodeDotInKeys = true`, and format `allowEmptyLists = true` keys accurately across formats
* [FIX] cap canonical numeric bracket, overflow, and conflict indices at `9_007_199_254_740_991` (`2^53 - 1`) with checked 64-bit arithmetic, lazy generated-index & `IdentityHashMap` reference provenance, occupied-key skipping, and neutral `Undefined`-target preservation (Decision D9)
* [FIX] harden structured `Map` input decoding with copy-on-entry isolation, active-pair cyclic merge termination (Decision D6, derived from upstream `6b64e77`), live aliased `IdentityHashMap`/`HybridIdentityMap`/`SortedMap` widening and O(1) `hasStringKey` caching, and canonical numeric-root `[]` list-length checks measuring `List` sizes and UTF-16 `String` lengths independent of `parseLists` (Decision D10)
* [CHORE] pin Node `qs` comparison fixture to `6.17.1` and expand Kotest, Java interop, WPT, D9 boundary, and deterministic scaling coverage
* [DOCS] document `qs` `6.17.1` parity, `Format.WHATWG`, canonical D9 index rules, D10 numeric-root list-length behavior, and bracket-grammar parser-differential security guidance

### Migration Guide (`1.x` → `2.0.0`)

- **Exhaustive `Format` branches (Kotlin `when` / Java `switch`):** Add a branch for `Format.WHATWG` (or an `else` / `default` branch) wherever `Format` values are matched exhaustively.
- **`strictNullHandling = true` bare-key merges into maps or overflow maps:** Previously, `decode("a&a[b]=x", DecodeOptions(strictNullHandling = true))` (or Java `QS.decode("a&a[b]=x", DecodeOptions.builder().strictNullHandling(true).build())`) dropped the explicit `null` from `a`. In `2.0.0`, `null` is retained at index `0` (`listOf(null, mapOf("b" to "x"))`, or `mapOf("0" to null, "1" to mapOf("b" to "x"))` when `listLimit = 1`, or `IndexOutOfBoundsException` when `listLimit = 1` and `throwOnLimitExceeded = true`), matching Node `qs` `6.17.1`.

## 1.7.1

* [CHORE] refactor decoder scans, key-path materialization, and utility percent-unescape/numeric-entity parsing to use Kotlin tail-recursive helpers
* [CHORE] clarify top-level dot normalization documentation: a leading dot before a regular segment becomes bracket notation (for example, `.a` becomes `[a]`)
* [CHORE] update the Gradle wrapper to 9.8.1, Develocity to 4.6.0, and Spotless to 8.10.3

## 1.7.0

* [FEAT] add `EncodeOptions.depth` with Java builder support and an effectively unlimited default; previously compiled constructor/copy callers must recompile
* [FIX] match Node `qs` 6.16.0 strict comma-group limits and one-level overflow appends
* [FIX] encode dots in primitive top-level keys and expose preprocessed prefixes to filters when `encodeDotInKeys` is enabled
* [CHORE] update the comparison baseline to Node `qs` 6.16.0 and add parity coverage and documentation

## 1.6.5

* [FEAT] add `EncodeOptions.depth` and Java builder support with effectively unlimited default, matching Node `qs` 6.16.0 traversal bounds in both iterative and linear-chain encoding
* [FIX] enforce strict list limits on bracketed comma groups before value decoding, matching Node `qs` 6.16.0
* [FIX] spread appended comma collections one level into existing overflow maps while preserving bracketed group nesting
* [FIX] encode dots in primitive top-level keys and expose preprocessed prefixes to filters when `encodeDotInKeys` is enabled
* [CHORE] document strict comma limits and encode depth; adding `depth` changes generated `EncodeOptions` full constructor/copy JVM signatures, so consumers using those signatures must be recompiled
* [CHORE] update Kotlin version reference
* [CHORE] update Android Gradle Plugin to 9.4.1
* [CHORE] update Spotless to 8.10.2
* [CHORE] update NMCP Settings to 1.6.2
* [CHORE] update Kotlin to 2.4.20
* [CHORE] update Kotest
* [CHORE] update Develocity to 4.5.1
* [CHORE] update Ktor to 3.6.0

## 1.6.4

* [CHORE] migrate Maven Central publishing from Sonatype staging to automatic Central Portal publishing
* [CHORE] update Android Gradle Plugin to 9.3.2
* [CHORE] update Kotest to 6.2.4 and JUnit to 6.1.3
* [CHORE] update Gradle to 9.7.1
* [CHORE] update Ktor to 3.5.2, OkHttp to 5.5.0, and Spring Web to 7.0.9
* [CHORE] update ktfmt to 0.27.0 and Spotless to 8.10.0, and format Kotlin test sources
* [CHORE] update `actions/setup-java` to v6
* [CHORE] align the IntelliJ Kotlin plugin setting to 2.4.10 and add Markdown preview settings

## 1.6.3

* [CHORE] update Kotlin to 2.4.10
* [CHORE] update Android Gradle Plugin to 9.3.0
* [CHORE] update Kotest to 6.2.2 and JUnit to 6.1.2
* [CHORE] update `actions/setup-node` to v7

## 1.6.2

* [FIX] match Node `qs` 6.15.3 cumulative list-limit enforcement across duplicate, comma, and mixed list merges
* [FIX] keep list parsing independent of top-level parameter count and reject oversized flat comma values before decoding
* [CHORE] add Node `qs` 6.15.3 regression coverage for unbalanced brackets, cyclic compaction, and chunk-boundary surrogate pairs

## 1.6.1

* [FEAT] add core `java.net.URI.decodeQsQuery` extension for parsing raw URI query components without lossy pre-decoding
* [CHORE] add URI decoding documentation, Kotlin and Java regression coverage, and qs-kotlin skill guidance

## 1.6.0

* [FEAT] add optional `qs-kotlin-spring-web` JVM module with Spring Web `UriComponentsBuilder.queryQs` for appending qs-kotlin encoded query parameters
* [CHORE] add Spring Web integration README usage docs, publication metadata, CI coverage, and Kotest double-encoding regression tests
* [FEAT] add optional `qs-kotlin-ktor` JVM module with Ktor `URLBuilder`, `Url`, and `ApplicationRequest` helpers for qs-style query encoding and parsing
* [CHORE] add Ktor integration specification, README usage docs, publication metadata, CI coverage, and Kotest regression tests
* [FEAT] add optional `qs-kotlin-okhttp` JVM module with OkHttp `HttpUrl` and `HttpUrl.Builder` extensions for appending qs-kotlin encoded query parameters without double encoding
* [CHORE] add OkHttp integration specification, README usage docs, publication metadata, CI coverage, and Kotest regression tests

## 1.5.9

* [CHORE] update Kotlin to 2.4.0

## 1.5.8

* [FEAT] add `DecodeOptions.strictMerge` and default object/scalar conflicts to list wrapping to match `qs` 6.15.x
* [FIX] match `qs` 6.15.x duplicate bracket-list handling, list-limit overflow semantics, depth-zero dot normalization, and comma overflow preservation
* [FIX] apply RFC formatters to strict-null encoded keys
* [CHORE] update Android Gradle Plugin to 9.2.1

## 1.5.7

* [CHORE] add WPT-derived form URL encoding fixture coverage for encode/decode parity, including resource-backed fixture loading and provenance checks
* [CHORE] add `kotlinx-serialization-json` test fixture support and align comparison serialization dependency to 1.11.0
* [CHORE] update Kotlin to 2.3.21
* [CHORE] update Android Gradle Plugin to 9.2.0
* [CHORE] update Dokka to 2.2.0, Kotest to 6.1.11, and Gradle Develocity to 4.4.1
* [CHORE] update CI/tooling dependencies (`gradle/actions` to v6, `codecov/codecov-action` to v6, `android-actions/setup-android` to v4, `softprops/action-gh-release` to v3, Node.js compatibility job to 24)

## 1.5.6

* [CHORE] update Kotlin to 2.3.20

## 1.5.5

* [CHORE] update Android Gradle Plugin to 9.1.0

## 1.5.4

* [FIX] optimize deep encode traversal with a linear single-key map-chain fast path (with cycle detection and safe fallback to generic traversal)
* [FIX] reduce encode allocation churn by streaming top-level payload assembly and lazily materializing frame-local fragment buffers
* [FIX] remove dead internal `Encoder.encode(...)` `sideChannel` plumbing (no public API change)
* [FIX] optimize decode hot paths by replacing eager split/sequence pipelines with bounded manual token scanning for comma values and string delimiters (regex delimiter semantics preserved)
* [FIX] add an early flat-query decode fast path for string inputs without structured key syntax
* [FIX] prevent emitting a trailing delimiter after charset sentinel when encoded fragments are text-empty (sentinel-only output regression fix)
* [CHORE] expand encode/decode regression coverage for fast-path parity, delimiter/sentinel behavior, and limit/edge-case handling

## 1.5.3

* [CHORE] optimize decode by skipping dot-in-keys normalization when "%2E" is not present in key segments

## 1.5.2

* [FIX] optimize encoder deep-nesting performance by introducing lazy key-path materialization (`KeyPathNode`) and lightweight child-path assembly for known list generators
* [FIX] speed up decode for flat query keys while preserving merge semantics when mixed with structured keys (including leading bracket and leading dot roots)
* [CHORE] add a Kotlin performance snapshot runner (`:comparison:run --args perf`) for repeatable encode/decode timing and allocation checks
* [CHORE] add regression tests for leading bracket/dot key merge behavior (`[a]=1&a=2`, `a=2&[a]=1`, `[0]=x&0=y`, `[]=x&0=y`, `.a=x&a=y`, `.a[b]=x&a=y`)

## 1.5.1

* [CHORE] update Android Gradle Plugin to 9.0.1

## 1.5.0

* [FIX] ignore empty query segments before applying `parameterLimit` so delimiters do not consume the limit budget
* [FIX] skip empty keys during decode to match `qs`
* [FIX] enforce comma list limits with truncation or throwing, including duplicate key accumulation
* [FIX] correct UTF-16 surrogate encoding and prevent segment-boundary splits in `Utils.encode`
* [FIX] decode `ByteArray`/`ByteBuffer` values via charset even when `encode=false`
* [FIX] ensure `FunctionFilter` results still pass through date serialization and COMMA temporal normalization
* [FIX] replace undefined holes during list merges and normalize when `parseLists=false`
* [FIX] detect cycles introduced by filters during encoding
* [FIX] append scalars to overflow maps during merge to preserve list-limit semantics
* [FIX] preserve overflow indices/maxIndex when merging `OverflowMap` into `null` targets
* [FIX] skip `Undefined` values when appending iterables into `OverflowMap` via `combine`
* [FIX] preserve overflow semantics in merge/combine (overflow sources, negative `listLimit`)
* [FIX] COMMA list encoding honors ByteArray/ByteBuffer decoding when `encode=false`
* [CHORE] refactor encode/merge internals to stack-based traversal for deep-nesting safety
* [CHORE] expand tests for empty segments, comma limits, surrogates, byte buffers, filter date normalization, and overflow edge cases

## 1.4.4

* [CHORE] update Kotlin to 2.3.10

## 1.4.3

* [CHORE] update Android Gradle Plugin to 9.0.0

## 1.4.2

* [FIX] implement `DecodeOptions.ListLimit` handling in `Utils.combine` function to prevent DoS via memory exhaustion

## 1.4.1

* [CHORE] update Kotlin to 2.3.0

## 1.4.0

* [FEAT] add `EncodeOptions.commaCompactNulls` to drop `null` values when using comma list format

## 1.3.4

* [CHORE] update Kotlin to 2.2.21

## 1.3.3

* [CHORE] update Android Gradle Plugin to 8.13.0

## 1.3.2

* [CHORE] update Kotlin to 2.2.20
* [CHORE] update Android Gradle Plugin to 8.12.3
* [CHORE] migrate to Gradle version catalog for dependency management

## 1.3.1

* [CHORE] update Android compileSdk to 36

## 1.3.0

* [BREAKING] `EncodeOptions.delimiter` now expects a `StringDelimiter` instead of a `String` for improved type safety
* [FEAT] add Java-friendly functional interfaces and factories for encoding, decoding, and filtering

## 1.2.3

* [CHORE] improve build reproducibility and enhance publication metadata

## 1.2.2

* [FIX] handle unterminated group when stashing remainder in key segmentation
* [CHORE] add tests for `splitKeyIntoSegments` remainder wrapping and `strictDepth` behavior

## 1.2.1

* [FIX] fix key decoding to treat dots consistently with values and update `DecodeOptions.decodeKey`/`DecodeOptions.decodeValue` visibility
* [FIX] handle encoded dots and nested brackets in key parsing for dot notation
* [FIX] remove unused `protectEncodedDotsForKeys` utility from `DecodeOptions`
* [CHORE] clarify `decodeDotInKeys` documentation and improve `DecodeOptions.decodeKey`/`DecodeOptions.decodeValue` convenience methods with default charset
* [CHORE] refactor `defaultDecode` signature to remove unused `DecodeKind` parameter in key decoding
* [CHORE]️ refactor dot-to-bracket conversion and key splitting to improve handling of top-level dots and bracket segments
* [CHORE] suppress deprecation warnings in `DecodeOptionsSpec`
* [CHORE] clarify documentation for encoded dot handling in key decoding and parser logic
* [CHORE] expand tests for key decoding with encoded dots and custom decoder behavior
* [CHORE] add comprehensive tests for encoded dot behavior in keys to ensure C# qs port (`QsNet`) parity and edge case coverage
* [CHORE] update `DecodeOptionsSpec` to use public decode method instead of `callDefaultDecode` reflection helper
* [CHORE] expand `DecodeSpec` coverage for encoded dot behavior in keys and C# qs port (`QsNet`) parity scenarios

## 1.2.0

* [FEAT] add `DecodeKind` enum to distinguish decoding context for keys and values
* [FEAT] add `LegacyDecoder` typealias and deprecate legacy decoder support in `DecodeOptions` for backward compatibility
* [FIX] protect encoded dots in key decoding to prevent premature conversion to '.' and ensure correct parsing
* [FIX] handle lowercase '%2e' in key decoding and improve bracketed key parsing for accurate dot conversion
* [FIX] fix key segment handling for depth 0 to preserve original key with encoded dots
* [FIX] optimize `protectEncodedDotsForKeys` to skip processing when no encoded dots are present; update deprecation message for `getDecoder` to clarify removal timeline
* [FIX] replace regex-based dot-to-bracket conversion with top-level parser to correctly handle encoded dots in key segments
* [FIX] fix `allowDots` logic to ensure `decodeDotInKeys` requires `allowDots` not explicitly false
* [CHORE] update deprecation annotation for indices option in `EncodeOptions` with message, replacement, and level
* [CHORE] add tests for key coercion and `depth=0` behavior with `allowDots` in `decode`
* [CHORE] update decoder tests to handle `DecodeKind` for selective key/value decoding
* [CHORE] remove explicit `Decoder` type annotations in custom decoder test cases for improved readability
* [CHORE] add tests for `defaultDecode` to verify encoded dot handling in keys with `allowDots` and `decodeDotInKeys` options
* [CHORE] clarify deprecation message for legacy decoder adapter and document bracket handling in `protectEncodedDotsForKeys`
* [CHORE] reformat deprecation and documentation comments for improved readability in `DecodeOptions`
* [CHORE] add comprehensive tests for encoded dot handling in keys with `allowDots` and `decodeDotInKeys` options
* [CHORE]️ deprecate `getDecoder` in favor of context-aware decode methods for value decoding
* [CHORE] update `Decoder` interface documentation to use code formatting for parameter names
* [CHORE] rename local variable for custom decoder in encoding test for clarity
* [CHORE] add tests for dot-to-bracket conversion guardrails in decode with `allowDots` option

## 1.1.3

* [FIX] ensure consistent string key usage for maps and correct numeric key handling in `Decoder`

## 1.1.2

* [FIX] change `HashMap` to `LinkedHashMap` in `Decoder.parseObject` for consistent iteration order
* [CHORE] update Android Gradle Plugin to v8.11.1
* [CHORE] add comparison tests with Node.js `qs` library to ensure compatibility with the original library

## 1.1.1

* [FEAT] add support for sparse Lists in `DecodeOptions` - if set to `true`, the lists will contain `null` values for missing values
* [FIX] fix parsing of negative integer indices in query strings by replacing `decodedRoot.all(Char::isDigit)` with `decodedRoot.toIntOrNull() != null` to properly handle negative numbers
* [FIX] fix merge semantics for `Map` targets: ignore `null`/`Undefined` sources and treat scalar sources as flag keys (`map[k] = true`) instead of merging—prevents accidental `"Undefined"` keys and duplicate `[true, true]` entries
* [CHORE] add comprehensive unit tests for query string encoding and decoding ported from https://github.com/atek-software/qsparser

## 1.1.0

* [CHORE] replace `QS` with top-level `encode` and `decode` functions for improved clarity
* [CHORE] refactor to use internal `Utils`, `Encoder` and `Decoder` for improved structure

## 1.0.4

* [FEAT] add `@JvmOverloads` annotation to decoder and encoder functions for improved Java interoperability

## 1.0.3

* [FEAT] add `@JvmStatic` to `QS.encode` and `QS.decode` methods to enable Java-friendly static calls

## 1.0.2

* [FIX] replace `URLDecoder.decode(String, Charset)` (API 33+) with `URLDecoder.decode(String, String)` to restore Android compatibility (minSdk 25)
* [CHORE] improve code readability by simplifying conditional expressions and comments

## 1.0.1

* [CHORE] Update Kotlin version to 2.0.21.

## 1.0.0

* [CHORE] Initial release of the project.
