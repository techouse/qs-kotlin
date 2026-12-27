# qs-kotlin

<p align="center">
    <img src="https://raw.githubusercontent.com/techouse/qs-kotlin/refs/heads/main/logo.png?raw=true" width="256" alt="qs-kotlin" />
</p>

A query string encoding and decoding library for Android and Kotlin/JVM.

Ported from [qs](https://www.npmjs.com/package/qs) for JavaScript (aligned with `qs` v6.17.2).

[![Kotlin 2.5.0](https://img.shields.io/badge/Kotlin-2.5.0-7F52FF?logo=kotlin&logoColor=white)](https://github.com/JetBrains/kotlin/releases/tag/v2.5.0)
[![JVM 17](https://img.shields.io/badge/JVM-17-007396?logo=openjdk&logoColor=white)](https://openjdk.org/projects/jdk/17/)
[![Maven Central Version](https://img.shields.io/maven-central/v/io.github.techouse/qs-kotlin)](https://central.sonatype.com/artifact/io.github.techouse/qs-kotlin)
[![Android AAR](https://img.shields.io/badge/Android-AAR-3DDC84?logo=android&logoColor=white)](https://central.sonatype.com/artifact/io.github.techouse/qs-kotlin-android)
[![Test](https://github.com/techouse/qs-kotlin/actions/workflows/test.yml/badge.svg)](https://github.com/techouse/qs-kotlin/actions/workflows/test.yml)
[![codecov](https://codecov.io/gh/techouse/qs-kotlin/graph/badge.svg?token=ClCDNcsxqQ)](https://codecov.io/gh/techouse/qs-kotlin)
[![Codacy Badge](https://app.codacy.com/project/badge/Grade/4e9ab7e1fe40412bb3f7709a7d3fff23)](https://app.codacy.com/gh/techouse/qs-kotlin/dashboard?utm_source=gh&utm_medium=referral&utm_content=&utm_campaign=Badge_grade)
[![GitHub](https://img.shields.io/github/license/techouse/qs-kotlin)](LICENSE)
[![GitHub Sponsors](https://img.shields.io/github/sponsors/techouse)](https://github.com/sponsors/techouse)
[![GitHub Repo stars](https://img.shields.io/github/stars/techouse/qs-kotlin)](https://github.com/techouse/qs-kotlin/stargazers)

This repo provides:

- **`qs-kotlin`** – the core JVM library (Jar)
- **`qs-kotlin-android`** – a thin Android AAR wrapper that re-exports the same API
- **`qs-kotlin-okhttp`** – optional OkHttp `HttpUrl` extensions for adding qs-style nested query parameters
- **`qs-kotlin-ktor`** – optional Ktor `URLBuilder`, `Url`, and `ApplicationRequest` extensions
- **`qs-kotlin-spring-web`** – optional Spring Web `UriComponentsBuilder` extension

> If you only target the JVM (including Android projects that are fine with a plain Jar), just use `qs-kotlin`. The Android wrapper is provided for teams that prefer an AAR coordinate and AGP metadata. The OkHttp, Ktor, and Spring Web modules are optional and keep HTTP-client/server integrations out of the core artifact.

---

## Highlights

- Nested maps and lists: `foo[bar][baz]=qux` ⇄ `{ foo: { bar: { baz: "qux" } } }`
- Multiple list formats (indices, brackets, repeat, comma)
- Dot-notation support (`a.b=c`) and `"."`-encoding toggles
- UTF-8 and ISO-8859-1 charsets, plus optional charset sentinel (`utf8=✓`)
- Custom encoders/decoders, key sorting, filtering, and strict null handling
- Supports `LocalDateTime`/`Instant` serialization via a pluggable serializer
- Extensive tests (Kotest), performance-minded implementation

---

## Installation

### JVM (Jar)

Kotlin:
```kotlin
dependencies {
    implementation("io.github.techouse:qs-kotlin:<version>")
}
```
Java (Gradle Groovy DSL):
```groovy
dependencies {
    implementation 'io.github.techouse:qs-kotlin:<version>'
}
```

### Android (AAR wrapper)

Kotlin:
```kotlin
dependencies {
    implementation("io.github.techouse:qs-kotlin-android:<version>")
}
```
Java (Gradle Groovy DSL):
```groovy
dependencies {
    implementation 'io.github.techouse:qs-kotlin-android:<version>'
}
```

### OkHttp integration (Jar)

Kotlin:
```kotlin
dependencies {
    implementation("io.github.techouse:qs-kotlin-okhttp:<version>")
}
```
Java (Gradle Groovy DSL):
```groovy
dependencies {
    implementation 'io.github.techouse:qs-kotlin-okhttp:<version>'
}
```

### Ktor integration (Jar)

Kotlin:
```kotlin
dependencies {
    implementation("io.github.techouse:qs-kotlin-ktor:<version>")
}
```
Java (Gradle Groovy DSL):
```groovy
dependencies {
    implementation 'io.github.techouse:qs-kotlin-ktor:<version>'
}
```

### Spring Web integration (Jar)

Kotlin:
```kotlin
dependencies {
    implementation("io.github.techouse:qs-kotlin-spring-web:<version>")
}
```
Java (Gradle Groovy DSL):
```groovy
dependencies {
    implementation 'io.github.techouse:qs-kotlin-spring-web:<version>'
}
```

> The Android AAR depends on Java 17 APIs. If your app’s `minSdk < 26` and you use `java.time` transitively, enable **core library desugaring** in your app:

Kotlin:
```kotlin
android {
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }
}
dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
}
```
Java (Gradle Groovy DSL):
```groovy
android {
  compileOptions {
    sourceCompatibility JavaVersion.VERSION_17
    targetCompatibility JavaVersion.VERSION_17
    coreLibraryDesugaringEnabled = true
  }
}
dependencies {
  coreLibraryDesugaring 'com.android.tools:desugar_jdk_libs:2.1.5'
}
```

---

## Requirements

- Kotlin **2.5.0+**
- Java **17+**
- Android wrapper: AGP **8.7+**, `compileSdk 35`, `minSdk 25`
- OkHttp integration: OkHttp **5.4.0**
- Ktor integration: Ktor **3.5.0**
- Spring Web integration: Spring Web **7.0.8**

---

## Quick start

Kotlin:
```kotlin
import io.github.techouse.qskotlin.QS

// Decode
val obj: Map<String, Any?> = QS.decode("foo[bar]=baz&foo[list][]=a&foo[list][]=b")
// -> mapOf("foo" to mapOf("bar" to "baz", "list" to listOf("a", "b")))

// Encode
val qs: String = QS.encode(mapOf("foo" to mapOf("bar" to "baz")))
// -> "foo%5Bbar%5D=baz"
```
Java:
```java
import io.github.techouse.qskotlin.QS;

// Decode
Map<@NotNull String, @Nullable Object> obj = QS.decode("foo[bar]=baz&foo[list][]=a&foo[list][]=b");
// -> {foo={bar=baz, list=[a, b]}}

// Encode
String qs = QS.encode(Map.of("foo", Map.of("bar", "baz")));
// -> "foo%5Bbar%5D=baz"
```

---

## OkHttp integration

OkHttp's `HttpUrl.Builder.addQueryParameter` encodes names and values itself.
qs-kotlin already returns an encoded query string, including nested bracket
notation such as `filter%5Bwhere%5D%5Bname%5D=John`. The
`qs-kotlin-okhttp` module splits qs-kotlin output into pairs and adds them with
OkHttp's encoded query-parameter API to avoid double-encoding `%5B` into
`%255B`.

### HttpUrl.Builder

```kotlin
import io.github.techouse.qskotlin.okhttp.addQsQueryParameters
import okhttp3.HttpUrl.Companion.toHttpUrl

val url =
    "https://api.example.com/products"
        .toHttpUrl()
        .newBuilder()
        .addQsQueryParameters(
            mapOf(
                "filter" to
                    mapOf(
                        "where" to
                            mapOf(
                                "name" to "John",
                                "age" to mapOf("gte" to 30),
                            )
                    ),
                "tags" to listOf("a", "b"),
            )
        )
        .build()

// https://api.example.com/products?filter%5Bwhere%5D%5Bname%5D=John&filter%5Bwhere%5D%5Bage%5D%5Bgte%5D=30&tags%5B0%5D=a&tags%5B1%5D=b
```

### Immutable HttpUrl

```kotlin
import io.github.techouse.qskotlin.okhttp.addQsQueryParameters
import okhttp3.HttpUrl.Companion.toHttpUrl

val original = "https://api.example.com/products?existing=1".toHttpUrl()
val updated = original.addQsQueryParameters(mapOf("page" to 2))

// original: https://api.example.com/products?existing=1
// updated:  https://api.example.com/products?existing=1&page=2
```

### List formats

The integration uses qs-kotlin defaults unless you pass `EncodeOptions`.

```kotlin
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.okhttp.addQsQueryParameters
import okhttp3.HttpUrl.Companion.toHttpUrl

val repeated =
    "https://api.example.com/search"
        .toHttpUrl()
        .addQsQueryParameters(
            mapOf("tag" to listOf("kotlin", "android")),
            EncodeOptions(listFormat = ListFormat.REPEAT),
        )

// https://api.example.com/search?tag=kotlin&tag=android
```

This module only targets `HttpUrl` and `HttpUrl.Builder`.

---

## Retrofit

There is no dedicated Retrofit integration because Retrofit's `@QueryMap` API
cannot represent all qs-kotlin output, such as duplicate keys and name-only
parameters.

For full qs-kotlin fidelity, build the URL with `qs-kotlin-okhttp` and pass the
resulting `HttpUrl` to Retrofit through `@Url`.

```kotlin
import io.github.techouse.qskotlin.okhttp.addQsQueryParameters
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import retrofit2.http.GET
import retrofit2.http.Url

interface ProductsApi {
    @GET
    suspend fun search(@Url url: HttpUrl): ProductsResponse
}

val url =
    "https://api.example.com/products"
        .toHttpUrl()
        .addQsQueryParameters(
            mapOf(
                "filter" to mapOf("where" to mapOf("name" to "John")),
                "tags" to listOf("a", "b"),
            )
        )

val response = api.search(url)

// https://api.example.com/products?filter%5Bwhere%5D%5Bname%5D=John&tags%5B0%5D=a&tags%5B1%5D=b
```

---

## Ktor integration

Ktor's decoded query parameter APIs encode names and values when building URLs.
qs-kotlin already returns an encoded query string, including nested bracket
notation such as `filter%5Bwhere%5D%5Bname%5D=John`. The `qs-kotlin-ktor`
module splits qs-kotlin output into pairs and appends them with Ktor's encoded
query-parameter API to avoid double-encoding `%5B` into `%255B`.

### URLBuilder

```kotlin
import io.github.techouse.qskotlin.ktor.appendQsQueryParameters
import io.ktor.client.request.get
import io.ktor.client.request.url

val response = client.get("https://api.example.com/products") {
    url {
        appendQsQueryParameters(
            mapOf(
                "filter" to
                    mapOf(
                        "where" to
                            mapOf(
                                "name" to "John",
                                "age" to mapOf("gte" to 30),
                            )
                    ),
                "tags" to listOf("a", "b"),
            )
        )
    }
}

// https://api.example.com/products?filter%5Bwhere%5D%5Bname%5D=John&filter%5Bwhere%5D%5Bage%5D%5Bgte%5D=30&tags%5B0%5D=a&tags%5B1%5D=b
```

### Immutable Url

```kotlin
import io.github.techouse.qskotlin.ktor.appendQsQueryParameters
import io.ktor.http.Url

val original = Url("https://api.example.com/products?existing=1")
val updated = original.appendQsQueryParameters(mapOf("page" to 2))

// original: https://api.example.com/products?existing=1
// updated:  https://api.example.com/products?existing=1&page=2
```

### List formats

The integration uses qs-kotlin defaults unless you pass `EncodeOptions`.

```kotlin
import io.github.techouse.qskotlin.enums.ListFormat
import io.github.techouse.qskotlin.models.EncodeOptions
import io.github.techouse.qskotlin.ktor.appendQsQueryParameters
import io.ktor.http.Url

val repeated =
    Url("https://api.example.com/search")
        .appendQsQueryParameters(
            mapOf("tag" to listOf("kotlin", "ktor")),
            EncodeOptions(listFormat = ListFormat.REPEAT),
        )

// https://api.example.com/search?tag=kotlin&tag=ktor
```

### Server parsing

```kotlin
import io.github.techouse.qskotlin.ktor.parseQsQuery
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing

routing {
    get("/products") {
        val query = call.request.parseQsQuery()
        call.respond(query)
    }
}
```

The server helper reads Ktor's raw `queryString()` and passes it to qs-kotlin.
It does not parse `queryParameters`, because Ktor has already interpreted those
values.

This module does not include client framework adapters beyond Ktor.

---

## Spring Web integration

Spring's URI builders can double-encode already encoded query components when
the wrong final build path is used. qs-kotlin already returns an encoded query
string, including nested bracket notation such as
`filter%5Bwhere%5D%5Bname%5D=John`. The `qs-kotlin-spring-web` module splits
qs-kotlin output into pairs and appends them to `UriComponentsBuilder`.

Call `.build(true).toUri()` after `queryQs(...)`. This is mandatory: using
`.build().toUri()` or `.encode().build()` can double-encode `%5B` into
`%255B`.

```kotlin
import io.github.techouse.qskotlin.spring.web.queryQs
import org.springframework.web.util.UriComponentsBuilder

val uri =
    UriComponentsBuilder
        .fromUriString("https://api.example.com/products")
        .queryQs(
            mapOf(
                "filter" to mapOf("where" to mapOf("name" to "John")),
                "tags" to listOf("a", "b"),
            )
        )
        .build(true)
        .toUri()

// https://api.example.com/products?filter%5Bwhere%5D%5Bname%5D=John&tags%5B0%5D=a&tags%5B1%5D=b
```

This module only targets `UriComponentsBuilder`. It does not include WebClient,
RestClient, `UriBuilder`, Spring Boot, or auto-configuration helpers.

---

## Usage

### Simple

Kotlin:
```kotlin
// Decode
val decoded: Map<String, Any?> = QS.decode("a=c")
// => mapOf("a" to "c")

// Encode
val encoded: String = QS.encode(mapOf("a" to "c"))
// => "a=c"
```
Java:
```java
// Decode
Map<@NotNull String, @Nullable Object> decoded = QS.decode("a=c");
// => {a=c}

// Encode
String encoded = QS.encode(Map.of("a", "c"));
// => "a=c"
```

---

## Decoding

### `java.net.URI`

Use `decodeQsQuery` to decode a URI's raw query component without losing qs
semantics:

Kotlin:
```kotlin
import io.github.techouse.qskotlin.decodeQsQuery
import java.net.URI

val uri = URI("https://example.com/search?filter%5Bname%5D=Jane%20Doe")
val decoded = uri.decodeQsQuery()
// => mapOf("filter" to mapOf("name" to "Jane Doe"))
```

Java:
```java
import io.github.techouse.qskotlin.QS;
import java.net.URI;
import java.util.Map;

URI uri = URI.create("https://example.com/search?filter%5Bname%5D=Jane%20Doe");
Map<String, Object> decoded = QS.decodeQsQuery(uri);
// => {filter={name=Jane Doe}}
```

The helper intentionally reads `URI.rawQuery`, not `URI.query`. The decoded
accessor can turn an encoded value delimiter such as `%26` into `&` before qs
parses the query, changing its structure. URIs with an absent or explicitly
empty query return an empty map. Opaque URIs also return an empty map because
Java does not expose a query component for them.

To construct a new URI when there is no existing query to preserve, encode the
query first and use the single-string URI constructor:

```kotlin
import io.github.techouse.qskotlin.toQueryString
import java.net.URI

val encoded = mapOf("filter" to mapOf("name" to "Jane Doe")).toQueryString()
val uri = URI("https://example.com/search?$encoded")
```

Do not decode and re-encode an existing URI query to replace or append values;
that can lose name-only values, duplicate ordering, delimiters, and list
formatting.

### Nested maps

Kotlin:
```kotlin
QS.decode("foo[bar]=baz")
// => mapOf("foo" to mapOf("bar" to "baz"))

QS.decode("a%5Bb%5D=c")
// => mapOf("a" to mapOf("b" to "c"))

QS.decode("foo[bar][baz]=foobarbaz")
// => mapOf("foo" to mapOf("bar" to mapOf("baz" to "foobarbaz")))
```
Java:
```java
QS.decode("foo[bar]=baz");
// => {foo={bar=baz}}

QS.decode("a%5Bb%5D=c");
// => {a={b=c}}

QS.decode("foo[bar][baz]=foobarbaz");
// => {foo={bar={baz=foobarbaz}}}
```

### Depth (default: 5)

Beyond the configured depth, remaining bracket content is kept as literal text:

Kotlin:
```kotlin
QS.decode("a[b][c][d][e][f][g][h][i]=j")
// => mapOf("a" to mapOf("b" to mapOf("c" to mapOf("d" to mapOf("e" to mapOf("f" to mapOf("[g][h][i]" to "j")))))))
```
Java:
```java
QS.decode("a[b][c][d][e][f][g][h][i]=j");
// => {a={b={c={d={e={f={[g][h][i]=j}}}}}}}
```

Override depth:

Kotlin:
```kotlin
QS.decode(
  "a[b][c][d][e][f][g][h][i]=j",
  DecodeOptions(depth = 1)
)
// => mapOf("a" to mapOf("b" to mapOf("[c][d][e][f][g][h][i]" to "j")))
```
Java:
```java
QS.decode(
  "a[b][c][d][e][f][g][h][i]=j",
  DecodeOptions.builder()
    .depth(1)
    .build()
);
// => {a={b={[c][d][e][f][g][h][i]=j}}}
```

Setting `depth = 0` keeps keys flat, including percent-encoded brackets such as
`a%5Bb%5D=c` → `{"a[b]": "c"}`. When `allowDots = true`, the decoder normalizes
dots first, so `a.b=c` also gives `{"a[b]": "c"}`. The key `[]` keeps its list
meaning, so `[]=x` gives `{"0": "x"}`. For ordinary keys starting with `[` and
ending with `]`, the decoder strips those two characters regardless of bracket
balance. For example, `[a]=b` gives `{"a": "b"}`, `[[toString]]=foo` gives
`{"[toString]": "foo"}`, and `[a[b]=v` gives `{"a[b": "v"}`. The decoder keeps the
resulting key as-is when either endpoint is missing, as in `[abc` or `[a]b`.

### Parameter limit

Kotlin:
```kotlin
QS.decode(
  "a=b&c=d",
  DecodeOptions(parameterLimit = 1)
)
// => mapOf("a" to "b")
```
Java:
```java
QS.decode(
  "a=b&c=d",
  DecodeOptions.builder()
    .parameterLimit(1)
    .build()
);
// => {a=b}
```

### Ignore leading `?`

Kotlin:
```kotlin
QS.decode(
  "?a=b&c=d",
  DecodeOptions(ignoreQueryPrefix = true)
)
// => mapOf("a" to "b", "c" to "d")
```
Java:
```java
QS.decode(
  "?a=b&c=d",
  DecodeOptions.builder()
    .ignoreQueryPrefix(true)
    .build()
);
// => {a=b, c=d}
```

### Custom delimiter (string or regex)

Kotlin:
```kotlin
QS.decode(
  "a=b;c=d",
  DecodeOptions(delimiter = StringDelimiter(";"))
)
// => mapOf("a" to "b", "c" to "d")

QS.decode(
  "a=b;c=d",
  DecodeOptions(delimiter = RegexDelimiter("[;,]"))
)
// => mapOf("a" to "b", "c" to "d")
```
Java:
```java
QS.decode(
  "a=b;c=d",
  DecodeOptions.builder()
    .delimiter(Delimiter.SEMICOLON)
    .build()
);
// => {a=b, c=d}

QS.decode(
  "a=b;c=d",
  DecodeOptions.builder()
    .delimiter(new RegexDelimiter("[;,]"))
    .build()
);
// => {a=b, c=d}
```

### Dot-notation and “decode dots in keys”

Kotlin:
```kotlin
QS.decode(
  "a.b=c",
  DecodeOptions(allowDots = true)
)
// => mapOf("a" to mapOf("b" to "c"))

QS.decode(
  "name%252Eobj.first=John&name%252Eobj.last=Doe",
  DecodeOptions(decodeDotInKeys = true)
)
// => mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe"))
```
Java:
```java
QS.decode(
  "a.b=c",
  DecodeOptions.builder()
    .allowDots(true)
    .build()
);
// => {a={b=c}}

QS.decode(
  "name%252Eobj.first=John&name%252Eobj.last=Doe",
  DecodeOptions.builder()
    .decodeDotInKeys(true)
    .build()
);
// => {name.obj={first=John, last=Doe}}
```

### Empty lists

Kotlin:
```kotlin
QS.decode(
  "foo[]&bar=baz",
  DecodeOptions(allowEmptyLists = true)
)
// => mapOf("foo" to emptyList<String>(), "bar" to "baz")
```
Java:
```java
QS.decode(
  "foo[]&bar=baz",
  DecodeOptions.builder()
    .allowEmptyLists(true)
    .build()
);
// => {foo=[], bar=baz}
```

### Duplicates

Kotlin:
```kotlin
QS.decode("foo=bar&foo=baz")
// => mapOf("foo" to listOf("bar", "baz"))

QS.decode(
  "foo=bar&foo=baz",
  DecodeOptions(duplicates = Duplicates.COMBINE)
)
// => same as above

QS.decode(
  "foo=bar&foo=baz",
  DecodeOptions(duplicates = Duplicates.FIRST)
)
// => mapOf("foo" to "bar")

QS.decode(
  "foo=bar&foo=baz",
  DecodeOptions(duplicates = Duplicates.LAST)
)
// => mapOf("foo" to "baz")

QS.decode(
  "foo=bar&foo=baz&items[]=a&items[]=b",
  DecodeOptions(duplicates = Duplicates.LAST)
)
// => mapOf("foo" to "baz", "items" to listOf("a", "b"))
```
Java:
```java
QS.decode("foo=bar&foo=baz");
// => {foo=[bar, baz]}

QS.decode(
  "foo=bar&foo=baz",
  DecodeOptions.builder()
    .duplicates(Duplicates.COMBINE)
    .build()
);
// => same as above

QS.decode(
  "foo=bar&foo=baz",
  DecodeOptions.builder()
    .duplicates(Duplicates.FIRST)
    .build()
);
// => {foo=bar}

QS.decode(
  "foo=bar&foo=baz",
  DecodeOptions.builder()
    .duplicates(Duplicates.LAST)
    .build()
);
// => {foo=baz}

QS.decode(
  "foo=bar&foo=baz&items[]=a&items[]=b",
  DecodeOptions.builder()
    .duplicates(Duplicates.LAST)
    .build()
);
// => {foo=baz, items=[a, b]}
```

An `items[]` token combines with earlier values regardless of `duplicates`, with or without `=`. For example,
`items[]=1&items[]` gives `{items=["1", ""]}` with every `Duplicates` value.

Plain and `[]` values that share a key keep their input order: `a=1&a[]=2&a=3` gives `{a=[1, 2, 3]}`, as in Node
`qs` `main` since commit `0ca5fa89`. Release `6.17.2` gives `[1, 3, 2]`.

### Strict merge

When a key appears as both an object and a scalar, qs-kotlin wraps the conflict
in a list by default:

Kotlin:
```kotlin
QS.decode("a[b]=c&a=d")
// => mapOf("a" to listOf(mapOf("b" to "c"), "d"))

QS.decode(
  "a[b]=c&a=d",
  DecodeOptions(strictMerge = false)
)
// => mapOf("a" to mapOf("b" to "c", "d" to true))
```
Java:
```java
QS.decode("a[b]=c&a=d");
// => {a=[{b=c}, d]}

QS.decode(
  "a[b]=c&a=d",
  DecodeOptions.builder()
    .strictMerge(false)
    .build()
);
// => {a={b=c, d=true}}
```

### Charset and sentinel

Kotlin:
```kotlin
// latin1
QS.decode(
  "a=%A7",
  DecodeOptions(charset = StandardCharsets.ISO_8859_1)
)
// => mapOf("a" to "§")

// Sentinels
QS.decode(
  "utf8=%E2%9C%93&a=%C3%B8",
  DecodeOptions(
    charset = StandardCharsets.ISO_8859_1,
    charsetSentinel = true
  )
)
// => mapOf("a" to "ø")

QS.decode(
  "utf8=%26%2310003%3B&a=%F8",
  DecodeOptions(
    charset = StandardCharsets.UTF_8,
    charsetSentinel = true
  )
)
// => mapOf("a" to "ø")
```
Java:
```java
QS.decode(
  "a=%A7",
  DecodeOptions.builder()
    .charset(StandardCharsets.ISO_8859_1)
    .build()
);
// => {a=§}

QS.decode(
  "utf8=%E2%9C%93&a=%C3%B8",
  DecodeOptions.builder()
    .charset(StandardCharsets.ISO_8859_1)
    .charsetSentinel(true)
    .build()
);
// => {a=ø}

QS.decode(
  "utf8=%26%2310003%3B&a=%F8",
  DecodeOptions.builder()
    .charset(StandardCharsets.UTF_8)
    .charsetSentinel(true)
    .build()
);
// => {a=ø}
```

### Interpret numeric entities (`&#1234;`)

Kotlin:
```kotlin
QS.decode(
  "a=%26%239786%3B",
  DecodeOptions(
    charset = StandardCharsets.ISO_8859_1,
    interpretNumericEntities = true
  )
)
// => mapOf("a" to "☺")
```
Java:
```java
QS.decode(
  "a=%26%239786%3B",
  DecodeOptions.builder()
    .charset(StandardCharsets.ISO_8859_1)
    .interpretNumericEntities(true)
    .build()
);
// => {a=☺}
```

### Lists

Kotlin:
```kotlin
QS.decode("a[]=b&a[]=c")
// => mapOf("a" to listOf("b", "c"))

QS.decode("a[1]=c&a[0]=b")
// => mapOf("a" to listOf("b", "c"))

QS.decode("a[1]=b&a[15]=c")
// => mapOf("a" to listOf("b", "c"))

QS.decode("a[]=&a[]=b")
// => mapOf("a" to listOf("", "b"))
```
Java:
```java
QS.decode("a[]=b&a[]=c");
// => {a=[b, c]}

QS.decode("a[1]=c&a[0]=b");
// => {a=[b, c]}

QS.decode("a[1]=b&a[15]=c");
// => {a=[b, c]}

QS.decode("a[]=&a[]=b");
// => {a=["", b]}
```

`listLimit` is the maximum list element count. Indices greater than or equal to
the limit convert to a map by default:

Kotlin:
```kotlin
QS.decode("a[100]=b")
// => mapOf("a" to mapOf("100" to "b"))
```
Java:
```java
QS.decode("a[100]=b");
// => {a={100=b}}
```

The parser applies the limit separately as it builds each list, including nested lists and
comma groups. Duplicate keys, mixed list notation, and comma-separated values count
cumulatively when they grow a list.
A result exactly at the limit remains a list. Above the limit, decoding
preserves every value in a numeric-keyed map, or throws `IndexOutOfBoundsException` when
`throwOnLimitExceeded = true`. Scalars and explicitly allowed empty lists (`a[]=` with
`allowEmptyLists = true`) remain valid even when `listLimit <= 0`. List parsing is disabled only
when `parseLists = false`; the number of top-level parameters does not change it.

A custom `decoder` can return such a numeric-keyed map, for example one that an earlier `decode` produced. With
`throwOnLimitExceeded = true`, the map is not counted against `listLimit` when it joins a single earlier value:
`a=x&a=B` keeps every entry when the decoder returns the map for `B`, as in Node `qs`. A later `a=` or `a[]=` value
throws (`a=B&a=x`).

Separately from `listLimit`, decoding limits how many entries merging may visit when the
input holds one container in several places (returned by a custom decoder or held by a `Map` input).
All merging of containers then counts, not only that of the repeated one. Visiting more than 100,000
entries, or ten times the size of the input if that is more, throws `IndexOutOfBoundsException`,
whatever `throwOnLimitExceeded` says. The size of the input is the length of its distinct top-level
keys, plus one for each value (however long it is; with `comma`, for each item), plus the number of
entries of each distinct container. What a custom decoder has yet to decode counts as written: a key
with its length and a value as one, even if a container comes of it later. A lazy container, or one
of a type of your own, counts only with the entries decoding has read from it. What the `hashCode`
and `equals` of your own type read is not counted, nor is looking up a container that is the key of
a map. Input without a repeated container is not affected.

> **Security & bracket grammar note:** Like upstream `qs`, key/value splitting prefers the first `]=`
> delimiter over an earlier bare `=` when a bracket (literal or percent-encoded) opens before the first
> `=`, or when the pair contains a literal `]=`, so bracketed keys containing `=` remain addressable (for
> example, `a[>=]=23` decodes to `{"a": {">=": "23"}}` and `a=b[c]=d` to `{"a=b": {"c": "d"}}`, while
> `role=guest%5D=admin` decodes to `{"role": "guest]=admin"}`).
> When deploying `qs-kotlin` behind a proxy, WAF, or router that uses standard `URLSearchParams`
> splitting on the first `=`, validate authorization-sensitive parameters with the same parser or
> reject unexpected bracket syntax to avoid parser differentials.
>
> **Canonical index cap & structured-input compatibility notes (v6.17.2):**
> - Canonical numeric bracket, overflow, and conflict indices are capped at `9_007_199_254_740_991`
>   (`2^53 - 1`, matching the exact lossless IEEE-754 integer domain across sibling ports). Larger
>   digit strings remain ordinary string map keys instead of reproducing JavaScript precision-loss
>   overwrites at `2^53`, and overflow appends/shifts skip occupied explicit keys using checked
>   64-bit arithmetic.
> - When decoding structured `Map` inputs whose key ends in `[]` with a canonical numeric root
>   (such as `mapOf("0[]" to listOf(listOf("a", "b")))`), with `throwOnLimitExceeded = true` the
>   existing `List` size or UTF-16 `String` length at that index counts toward `listLimit`
>   (independent of `parseLists`); map-owned `"length"` keys and JS `Array.prototype` properties
>   are intentionally not duck-typed as list lengths (Decision D10).

Disable list parsing:

Kotlin:
```kotlin
QS.decode(
  "a[]=b",
  DecodeOptions(parseLists = false)
)
// => mapOf("a" to mapOf("0" to "b"))
```
Java:
```java
QS.decode(
  "a[]=b",
  DecodeOptions.builder()
    .parseLists(false)
    .build()
);
// => {a={0=b}}
```

Mixing notations merges into a map:

Kotlin:
```kotlin
QS.decode("a[0]=b&a[b]=c")
// => mapOf("a" to mapOf("0" to "b", "b" to "c"))
```
Java:
```java
QS.decode("a[0]=b&a[b]=c");
// => {a={0=b, b=c}}
```

Comma-separated values:

Kotlin:
```kotlin
QS.decode(
  "a=b,c",
  DecodeOptions(comma = true)
)
// => mapOf("a" to listOf("b", "c"))
```
Java:
```java
QS.decode(
  "a=b,c",
  DecodeOptions.builder()
    .comma(true)
    .build()
);
// => {a=[b, c]}
```

When `comma = true`, `listLimit` controls the list-versus-map representation,
not the total number of values retained. Flat comma results over the limit become
numeric-keyed maps without dropping values. When duplicates combine, a later
flat group within the limit appends its items to the existing overflow map. An
oversized later flat group is flattened into that map too, so `a=x,y&a=z,w`
with `listLimit = 1` decodes to `{"a": {"0": "x", "1": "y", "2": "z", "3": "w"}}`. A group assigned through `[]=` remains a
nested list and counts as one outer element. For example, `a[]=b,c&a[]=d`
decodes to `{"a": [["b", "c"], "d"]}`, while `a=b,c&a=d` decodes to
`{"a": ["b", "c", "d"]}`. With
`throwOnLimitExceeded = true`, both the inner comma group and the outer list
must fit the limit; oversized groups throw before value decoding. Without
throwing, inner groups may exceed `listLimit`.

### Primitive/scalar values

All values decode as strings by default:

Kotlin:
```kotlin
QS.decode("a=15&b=true&c=null")
// => mapOf("a" to "15", "b" to "true", "c" to "null")
```
Java:
```java
QS.decode("a=15&b=true&c=null");
// => {a=15, b=true, c=null}
```

---

## Encoding

### Basics

Kotlin:
```kotlin
QS.encode(mapOf("a" to "b"))
// => "a=b"

QS.encode(mapOf("a" to mapOf("b" to "c")))
// => "a%5Bb%5D=c"
```
Java:
```java
QS.encode(Map.of("a", "b"));
// => "a=b"

QS.encode(Map.of("a", Map.of("b", "c")));
// => "a%5Bb%5D=c"
```

Disable URI encoding for readability:

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to mapOf("b" to "c")),
  EncodeOptions(encode = false)
)
// => "a[b]=c"
```
Java:
```java
QS.encode(
  Map.of("a", Map.of("b", "c")),
  EncodeOptions.builder()
    .encode(false)
    .build()
);
// => "a[b]=c"
```

Values-only encoding:

Kotlin:
```kotlin
QS.encode(
  mapOf(
    "a" to "b",
    "c" to listOf("d", "e=f"),
    "f" to listOf(listOf("g"), listOf("h")),
  ),
  EncodeOptions(encodeValuesOnly = true)
)
// => "a=b&c[0]=d&c[1]=e%3Df&f[0][0]=g&f[1][0]=h"
```
Java:
```java
Map<String, Object> map = new LinkedHashMap<>();
map.put("a", "b");
map.put("c", List.of("d", "e=f"));
map.put("f", List.of(List.of("g"), List.of("h")));

QS.encode(
  map,
  EncodeOptions.builder()
    .encodeValuesOnly(true)
    .build()
);
// => "a=b&c[0]=d&c[1]=e%3Df&f[0][0]=g&f[1][0]=h"
```

Custom encoder:

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to mapOf("b" to "č")),
  EncodeOptions(
    encoder = { v, _, _ -> if (v == "č") "c" else v.toString() }
  )
)
// => "a[b]=c"   (with encode=false would be unescaped)
```
Java:
```java
JValueEncoder enc = (v, cs, f) -> Objects.equals(v, "č") ? "c" : Objects.toString(v, "");

QS.encode(
  Map.of("a", Map.of("b", "č")),
  EncodeOptions.builder()
    .encoder(enc)
    .build()
);
// => "a%5Bb%5D=c"
```

### List formats

Kotlin:
```kotlin
// default (indices)
QS.encode(
  mapOf("a" to listOf("b", "c")),
  EncodeOptions(encode = false)
)
// => "a[0]=b&a[1]=c"

// brackets
QS.encode(
  mapOf("a" to listOf("b", "c")),
  EncodeOptions(
    encode = false,
    listFormat = ListFormat.BRACKETS
  )
)
// => "a[]=b&a[]=c"

// repeat
QS.encode(
  mapOf("a" to listOf("b", "c")),
  EncodeOptions(
    encode = false,
    listFormat = ListFormat.REPEAT
  )
)
// => "a=b&a=c"

// comma
QS.encode(
  mapOf("a" to listOf("b", "c")),
  EncodeOptions(
    encode = false,
    listFormat = ListFormat.COMMA
  )
)
// => "a=b,c"
```
Java:
```java
QS.encode(
  Map.of("a", List.of("b","c")),
  EncodeOptions.builder()
    .encode(false)
    .listFormat(ListFormat.INDICES)
    .build()
);
// => "a[0]=b&a[1]=c"

QS.encode(
  Map.of("a", List.of("b","c")),
  EncodeOptions.builder()
    .encode(false)
    .listFormat(ListFormat.BRACKETS)
    .build()
);
// => "a[]=b&a[]=c"

QS.encode(
  Map.of("a", List.of("b","c")),
  EncodeOptions.builder()
    .encode(false)
    .listFormat(ListFormat.REPEAT)
    .build()
);
// => "a=b&a=c"

QS.encode(
  Map.of("a", List.of("b","c")),
  EncodeOptions.builder()
    .encode(false)
    .listFormat(ListFormat.COMMA)
    .build()
);
// => "a=b,c"
```

**Note:** When `ListFormat.COMMA` is selected, you can also set `EncodeOptions.commaRoundTrip` to
`true` or `false` to append `[]` on single-element lists so they round-trip through decoding. Set
`EncodeOptions.commaCompactNulls` to `true` alongside the comma format when you'd like to drop
`null` entries instead of preserving empty slots (for example, `listOf("one", null, "two")`
becomes `one,two`).

Each item is encoded on its own and the items are joined with a literal `,`, so
`listOf("c,d", "e")` becomes `a=c%2Cd,e` (as Node `qs` 6.17.2 does). With encoding on (the default) and an item
encoder that escapes commas (the default encoder does; a custom `encoder` must do so itself), a comma
inside an item stays `%2C`, and `DecodeOptions(comma = true)` splits only on the literal comma, so
the list round-trips. With `encode = false` the item's comma stays literal (`a=c,d,e`), so it
decodes back as three items.
Earlier releases encoded the joined value as a whole (`a=c%2Cd%2Ce`), which decoded back to the
single string `c,d,e`.

An array is written like a list of the same items, in every list format: `Array<*>`, `IntArray`, `LongArray`,
`ShortArray`, `FloatArray`, `DoubleArray`, `BooleanArray` and `CharArray`. A custom `encoder` is given the items; an
array that is itself an item of a comma list reaches it as a read-only `List`. A `ByteArray` is one value, decoded as
text. A `java.nio.file.Path` is one value too, written as its `toString()`, although it is an `Iterable`.

### Nested maps

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to mapOf("b" to mapOf("c" to "d", "e" to "f"))),
  EncodeOptions(encode = false)
)
// => "a[b][c]=d&a[b][e]=f"
```
Java:
```java
Map<String, Object> inner = new LinkedHashMap<>();
inner.put("c","d"); inner.put("e","f");
Map<String, Object> mid = new LinkedHashMap<>(); mid.put("b", inner);
Map<String, Object> root = new LinkedHashMap<>(); root.put("a", mid);

QS.encode(
  root,
  EncodeOptions.builder()
    .encode(false)
    .build()
);
// => "a[b][c]=d&a[b][e]=f"
```

Limit encoding depth with `EncodeOptions.depth` (default: `Int.MAX_VALUE`,
effectively unlimited). Each top-level value starts at depth zero; each visited
child adds one. This counts list visits for every list format, including REPEAT
and the joined COMMA value, even when no additional key segment is visible.
Lists, arrays, sets and maps nested inside a comma list are not counted.
Exceeding the bound throws `IndexOutOfBoundsException` before filtering that
value. Null children omitted by `skipNulls` are not visited.

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to mapOf("b" to "c")),
  EncodeOptions(depth = 1)
)
// => "a%5Bb%5D=c"; depth = 0 throws "Input depth exceeded depth option of 0"
```
Java:
```java
QS.encode(
  Map.of("a", Map.of("b", "c")),
  EncodeOptions.builder().depth(1).build()
);
// => "a%5Bb%5D=c"
```

Dot notation:

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to mapOf("b" to mapOf("c" to "d", "e" to "f"))),
  EncodeOptions(
    encode = false,
    allowDots = true
  )
)
// => "a.b.c=d&a.b.e=f"
```
Java:
```java
QS.encode(
  root,
  EncodeOptions.builder()
    .allowDots(true)
    .encode(false)
    .build()
);
// => "a.b.c=d&a.b.e=f"
```

Encode dots in keys:

Kotlin:
```kotlin
QS.encode(
  mapOf("name.obj" to mapOf("first" to "John", "last" to "Doe")),
  EncodeOptions(
    allowDots = true,
    encodeDotInKeys = true
  )
)
// => "name%252Eobj.first=John&name%252Eobj.last=Doe"
```
Java:
```java
QS.encode(
  Map.of("name.obj", Map.of("first","John","last","Doe")),
  EncodeOptions.builder()
    .allowDots(true)
    .encodeDotInKeys(true)
    .build()
);
// => "name%252Eobj.first=John&name%252Eobj.last=Doe"
```

This also applies to primitive top-level values: `{"a.b": "c"}` encodes as
`a%252Eb=c`. With `encodeValuesOnly = true`, the preprocessed key is left as
`a%2Eb`; with `encode = false`, it is also left as `a%2Eb`. Function filters see
the preprocessed top-level prefix (`a%2Eb`) rather than the original key.

Allow empty lists:

Kotlin:
```kotlin
QS.encode(
  mapOf("foo" to emptyList<String>(), "bar" to "baz"),
  EncodeOptions(
    encode = false,
    allowEmptyLists = true
  )
)
// => "foo[]&bar=baz"
```
Java:
```java
Map<String, Object> emptyMap = new LinkedHashMap<>();
emptyMap.put("foo", List.of()); emptyMap.put("bar", "baz");

QS.encode(
  emptyMap,
  EncodeOptions.builder()
    .allowEmptyLists(true)
    .encode(false)
    .build()
);
// => "foo[]&bar=baz"
```

Empty strings & nulls:

Kotlin:
```kotlin
QS.encode(mapOf("a" to ""))
// => "a="
```
Java:
```java
QS.encode(Map.of("a", ""));
// => "a="
```

Return empty string for empty containers:

Kotlin:
```kotlin
QS.encode(mapOf("a" to emptyList<String>()))                   // => ""
QS.encode(mapOf("a" to emptyMap<String, Any>()))               // => ""
QS.encode(mapOf("a" to listOf(emptyMap<String, Any>())))       // => ""
QS.encode(mapOf("a" to mapOf("b" to emptyList<String>())))     // => ""
QS.encode(mapOf("a" to mapOf("b" to emptyMap<String, Any>()))) // => ""
```
Java:
```java
QS.encode(Map.of("a", List.of()));              // => ""
QS.encode(Map.of("a", Map.of()));               // => ""
QS.encode(Map.of("a", List.of(Map.of())));      // => ""
QS.encode(Map.of("a", Map.of("b", List.of()))); // => ""
QS.encode(Map.of("a", Map.of("b", Map.of())));  // => ""
```

Omit `null` values:

Kotlin:
```kotlin
QS.encode(mapOf("a" to null))
// => "a="

QS.encode(mapOf("a" to null, "b" to "c"), EncodeOptions(skipNulls = true))
// => "b=c"
```
Java:
```java
Map<String, Object> omit = new LinkedHashMap<>();
omit.put("a", null); omit.put("b", "c");

QS.encode(omit);
// => "a=&b=c"

QS.encode(omit, EncodeOptions.builder().skipNulls(true).build());
// => "b=c"
```

`skipNulls = true` also leaves out empty scalar strings (where Node `qs` keeps them), while inside a `ListFormat.COMMA` list empty strings retain their slots (for example, `listOf("", "x")` encodes as `a=,x` and `listOf("")` as `a=`), and `null` items in multi-item lists also retain empty slots (`listOf(null, "b")` encodes as `a=,b`) unless `commaCompactNulls = true` is also set.

Add query prefix:

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to "b", "c" to "d"),
  EncodeOptions(addQueryPrefix = true)
)
// => "?a=b&c=d"
```
Java:
```java
QS.encode(
  Map.of("a","b","c","d"),
  EncodeOptions.builder()
    .addQueryPrefix(true)
    .build()
);
// => "?a=b&c=d"
```

Custom delimiter:

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to "b", "c" to "d"),
  EncodeOptions(delimiter = Delimiter.SEMICOLON)
)
// => "a=b;c=d"
```
Java:
```java
QS.encode(
  Map.of("a","b","c","d"),
  EncodeOptions.builder()
    .delimiter(Delimiter.SEMICOLON)
    .build()
);
// => "a=b;c=d"
```

### Numbers

`Double` and `Float` values are written like JavaScript `String(x)`: the shortest digits that round-trip, plain
notation when `1e-6 <= |x| < 1e21`, otherwise a lower-case exponent with a sign, and no trailing `.0`. `NaN`,
`Infinity` and `-0.0` become `NaN`, `Infinity` and `0`, and a `Float` uses its own shortest digits (`0.1f` is `0.1`).
Other numbers, such as `Int`, `Long` and `BigDecimal`, use `toString()`.

Kotlin:
```kotlin
QS.encode(
  mapOf("a" to 1e20, "b" to 1e21, "c" to 1e-7, "d" to 2.0),
  EncodeOptions(encode = false)
)
// => "a=100000000000000000000&b=1e+21&c=1e-7&d=2"
```

### Dates

By default, `LocalDateTime` is serialized using `toString()`.

`dateSerializer` is called for `LocalDateTime` values only, not for `Instant` or other date types. If a Java
serializer returns `null`, `toString()` is used.

Neither `dateSerializer` nor a custom `encoder` should change the value being encoded. In a comma list, a serializer
that adds to or removes from the list or set given as the value of a key can cause
`ConcurrentModificationException`. Other changes may or may not show in the output.

Kotlin:
```kotlin
val date = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(7), java.time.ZoneId.systemDefault())

QS.encode(mapOf("a" to date), EncodeOptions(encode = false))
// => "a=1970-01-01T01:00:00.007" (example output depends on system zone)

QS.encode(
  mapOf("a" to date),
  EncodeOptions(
    encode = false,
    dateSerializer = { d -> d.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli().toString() }
  )
)
// => "a=7"
```
Java:
```java
var date = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(7), java.time.ZoneId.systemDefault());

QS.encode(
  Map.of("a", date),
  EncodeOptions.builder()
    .encode(false)
    .build()
);
// => "a=1970-01-01T01:00:00.007" (example output depends on system zone)

QS.encode(
  Map.of("a", date),
  EncodeOptions.builder()
    .encode(false)
    .dateSerializer(d -> Long.toString(d.atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()))
    .build()
);
// => "a=7"
```

### Sorting & filtering

Kotlin:
```kotlin
// Sort keys
QS.encode(
  mapOf("a" to "c", "z" to "y", "b" to "f"),
  EncodeOptions(
    encode = false,
    sort = { a, b -> a.toString().compareTo(b.toString()) }
  )
)
// => "a=c&b=f&z=y"

// Filter by function (drop/transform values)
QS.encode(
  mapOf("a" to "b", "c" to "d", "e" to mapOf("f" to java.time.Instant.ofEpochMilli(123), "g" to listOf(2))),
  EncodeOptions(
    encode = false,
    filter = FunctionFilter { prefix, value ->
      when (prefix) {
        "c" -> emptyMap<String, Any?>() // an empty map leaves the entry out
        "e[f]" -> (value as java.time.Instant).toEpochMilli()
        "e[g][0]" -> (value as Number).toInt() * 2
        else -> value
      }
    }
  )
)
// => "a=b&e[f]=123&e[g][0]=4"

// Filter by explicit list of keys/indices
QS.encode(
  mapOf("a" to "b", "c" to "d", "e" to "f"),
  EncodeOptions(
    encode = false,
    filter = IterableFilter(listOf("a", "e"))
  )
)
// => "a=b&e=f"

QS.encode(
  mapOf("a" to listOf("b", "c", "d"), "e" to "f"),
  EncodeOptions(
    encode = false,
    filter = IterableFilter(listOf("a", 0, 2))
  )
)
// => "a[0]=b&a[2]=d"
```
Java:
```java
// Sort keys
QS.encode(
  Map.of("a","c","z","y","b","f"),
  EncodeOptions.builder()
    .encode(false)
    .sort(Comparator.comparing(o -> o.toString()))
    .build()
);
// => "a=c&b=f&z=y"

// Function filter
Map<String, Object> input = new LinkedHashMap<>();
input.put("a","b"); input.put("c","d");

Map<String, Object> eMap = new LinkedHashMap<>();
eMap.put("f", java.time.Instant.ofEpochMilli(123));
eMap.put("g", List.of(2));
input.put("e", eMap);

FunctionFilter fn = FunctionFilter.from((k,v) -> switch(k) {
    case "c" -> Map.of(); // an empty map leaves the entry out
    case "e[f]" -> ((java.time.Instant)v).toEpochMilli();
    case "e[g][0]" -> ((Number)v).intValue()*2; 
    default -> v;
});

QS.encode(
  input,
  EncodeOptions.builder()
    .encode(false)
    .filter(fn)
    .build()
);
// => "a=b&e[f]=123&e[g][0]=4"

// Iterable filters
QS.encode(
  Map.of("a","b","c","d","e","f"),
  EncodeOptions.builder()
    .encode(false)
    .filter(new IterableFilter(List.of("a","e")))
    .build()
);
// => "a=b&e=f"

QS.encode(
  Map.of("a", List.of("b","c","d"), "e","f"),
  EncodeOptions.builder()
    .encode(false)
    .filter(new IterableFilter(List.of("a",0,2)))
    .build()
);
// => "a[0]=b&a[2]=d"
```

### RFC 3986 vs RFC 1738 vs WHATWG encoding

`Format.RFC3986` (default) encodes spaces as `%20` and leaves `~` unencoded. `Format.RFC1738`
encodes spaces as `+` and leaves `(` / `)` unencoded. `Format.WHATWG` matches browser
`URLSearchParams` in UTF-8 (spaces as `+`, `A-Za-z0-9-._*` unencoded, `~` as `%7E`, `(` / `)` as
`%28` / `%29`). The `~`, `(` and `)` notes are for UTF-8: with `ISO_8859_1`, every format percent-encodes all
three.

> **Source-compatibility note:** `Format` is a Kotlin enum class, so callers using an exhaustive
> `when (format)` expression without an `else` branch must add a branch for `Format.WHATWG` when
> recompiling against this release.

Kotlin:
```kotlin
QS.encode(mapOf("a" to "b c"))
// => "a=b%20c" (RFC 3986 default)

QS.encode(
  mapOf("a" to "b c"),
  EncodeOptions(format = Format.RFC3986)
)
// => "a=b%20c"

QS.encode(
  mapOf("a" to "b c"),
  EncodeOptions(format = Format.RFC1738)
)
// => "a=b+c"

QS.encode(
  mapOf("a" to "b c*~()"),
  EncodeOptions(format = Format.WHATWG)
)
// => "a=b+c*%7E%28%29"
```
Java:
```java
QS.encode(Map.of("a","b c"));
// => "a=b%20c" (RFC 3986 default)

QS.encode(
  Map.of("a","b c"),
  EncodeOptions.builder()
    .format(Format.RFC3986)
    .build()
);
// => "a=b%20c"

QS.encode(
  Map.of("a","b c"),
  EncodeOptions.builder()
    .format(Format.RFC1738)
    .build()
);
// => "a=b+c"

QS.encode(
  Map.of("a","b c*~()"),
  EncodeOptions.builder()
    .format(Format.WHATWG)
    .build()
);
// => "a=b+c*%7E%28%29"
```

---

## Design notes

- **Performance:** The implementation mirrors `qs` v6.17.2 semantics but is optimized for Kotlin/JVM. Deep parsing, merging, copying, and cycle-safe compaction are implemented iteratively.
- **Perf snapshot:** For local optimization checks, run `./gradlew :comparison:run --args perf` to print encode/decode timing and allocation snapshots.
- **Safety:** Defaults (`depth`, `parameterLimit`, `listLimit`) help mitigate abuse in user-supplied inputs; you can loosen them when you fully trust the source. Passing a `Map` to `decode` copies caller-owned `Map` and `List` containers without mutating the input, and uses an active-pair cycle guard on structured-input merges (derived from upstream commit `6b64e77`, which Node `qs` `6.17.2` includes) so meeting cyclic containers terminate cleanly instead of looping until OOM.
- **Custom decoder container ownership:** `decode` detaches caller-owned `Map` and `List` values returned by custom decoders through one shared `CopyState` before compaction or merging, so caller containers (including read-only and unmodifiable collections) are never mutated and flat `Map`/`List` results are returned as fresh detached copies while untouched standalone `Set`s keep their identity. A `Map` or `List` instance that the decoder returns for several tokens is copied once per decode: every place that holds it holds the same copy, so a later merge into one of them (for example `a=S&b=S&a[x]=T` when `S` is a `Map`) shows in all. Combining it with other values gives that key a new outer container, whose contents are still the shared copies: a key that already holds a value (`a[x]=T&a=S&b=S`), a merge that turns a shared `List` into a map (`a=S&b=S&a[x]=T`), paired plain and `[]` spellings (`a=S&b=S&a[]=T`), and a repeated key (`a=S&b=S&a=t`, where `t` appears only in `res["a"]`). Callers requiring independently mutable results per token should return fresh containers from their decoder callback.
- **Iterable maps:** Implement `io.github.techouse.qskotlin.models.IterableValuesMap` when map iteration is the values view. Structured decoding expands the detached copy's values after in-place updates and tracked map widenings. When a merge converts the iterable to a numbered map, other aliases keep the original detached values. Other iterable maps use their own iterator.
- **Intentional JVM divergences from JS `qs` v6.17.2:**
  - Canonical numeric bracket/overflow/conflict indices are capped at `2^53 - 1` (`9_007_199_254_740_991`); larger numeric-looking keys remain ordinary string keys rather than suffering JS IEEE-754 precision-loss overwrites.
  - **A list's logical size is capped at `Int.MAX_VALUE` (`2_147_483_647`).** A JVM `List` cannot hold or index more elements. JavaScript arrays allow lengths up to `2^32 - 1`.
    - **When it applies:** any merge whose resulting list would need a logical size (highest index + 1, holes included) above `Int.MAX_VALUE`. This covers appending after the highest index (a scalar, or colliding list entries, merged in from a later key that names the same list, such as `[a]`) and shifting entries one place to put a scalar first. Writing index `2_147_483_646` directly with bracket notation requires `listLimit = Int.MAX_VALUE`. Merges, however, check `listLimit` against the number of defined elements, so a sparse list can reach the cap with a smaller limit.
    - **Kotlin:** the list is promoted to an overflow map that keeps the defined entries at their list positions, and the value that no longer fits goes to key `"2147483647"`. With `throwOnLimitExceeded = true`, decoding throws `IndexOutOfBoundsException` with the list-limit message for the configured `listLimit` (for example "List limit exceeded. Only 2147483647 elements allowed in a list."), even though only a few elements are defined.
    - **Node `qs` v6.17.2:** keeps a JavaScript array and compacts it. Its limit checks count defined elements, so the examples below do not throw in strict mode either.
    - **Examples (Node → Kotlin):**
      - `a=x&a[2147483646]=y`, `listLimit = Int.MAX_VALUE`: `["x", "y"]` → `{"0": "x", "2147483647": "y"}`. The scalar is put first, which shifts `y` past the cap.
      - `a[0]=p&a[2147483646]=x&a=L`, with a decoder that maps `L` to `["y"]` and `listLimit = Int.MAX_VALUE`: `["p", "x", "y"]` → `{"0": "p", "2147483646": "x", "2147483647": "y"}`. One index lower (`a[2147483645]`), both return `["p", "x", "y"]`.
      - `a[2147483645]=x&a=y&[a]=z`, `listLimit = 2_147_483_646`: `["x", "y", "z"]` → `{"2147483645": "x", "2147483646": "y", "2147483647": "z"}`.
    - **Rationale:** Kotlin never materialises or indexes a list past what the JVM can address. The overflow map keeps the result lossless and bounded instead of overflowing `Int` index arithmetic.
  - `Undefined` is an internal marker that Kotlin code cannot name, but a custom decoder written in Java can return it (`Undefined.Companion.invoke()`). With a decoder that does so for the text `U`:
    - The entry is left out: `a=U&b=1` gives `{"b": "1"}`, where Node `qs` keeps `a` with the value `undefined`.
    - It still takes its list index while merging: with `listLimit = Int.MAX_VALUE`, `a=t&a[2147483646]=U` gives the overflow map `{"0": "t"}`, where Node `qs` gives `["t"]`.
  - `DecodeOptions(decodeDotInKeys = true, allowDots = false)` is rejected.
  - JavaScript prototype names such as `toString`, `constructor` and `__proto__` are ordinary keys.
  - A map, or a list or array nested in a list, inside a `ListFormat.COMMA` value is written as its Kotlin text (`{b=1}`, `[1, 2]`).
  - The same holds for a nested `Set` or other `Collection` that is not a `List`. A nested `Iterable` that is not a `Collection` is written as its `toString()` (`1..3` for a range, a class name and hash for most lazy ones). Dates inside a nested map, set or such iterable are not passed to `dateSerializer`.
  - A list that contains itself is written in a `ListFormat.COMMA` value with `(this Collection)` where it repeats: a list of `"x"` and itself gives `a=x,[x, (this Collection)]` with `encode = false`, where Node `qs` writes `a=x,x,`. A custom `encoder` is given the list itself, or a copy with its dates serialized if it holds a date (for an array, a read-only `List` of its items or such a copy). The other list formats throw `IndexOutOfBoundsException`, as Node `qs` throws.
  - A `Set` or other `Iterable` given as the value of a key is written like a list, except a `java.nio.file.Path`; Node `qs` writes nothing for a `Set` there. A `Sequence` or a Java `Stream` is not an `Iterable` and is written as its `toString()`.
  - Arbitrary custom `AbstractMap` subclasses without comparator/identity introspection normalize to `LinkedHashMap` during copy/merge (while `IdentityHashMap`, `SortedMap`/`TreeMap`, and colliding-key maps are preserved).
- **Interop:** Exposes knobs similar to `qs` (filters, sorters, custom encoders/decoders) to make migrations straightforward.

---

Special thanks to the authors of [qs](https://www.npmjs.com/package/qs) for JavaScript:
- [Jordan Harband](https://github.com/ljharb)
- [TJ Holowaychuk](https://github.com/visionmedia/node-querystring)

---

## Other ports

| Port                | Repository                                                | Package                                                                                                                                       |
|---------------------|-----------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------|
| Dart                | [techouse/qs](https://github.com/techouse/qs)             | [![pub.dev](https://img.shields.io/pub/v/qs_dart?logo=dart&label=pub.dev)](https://pub.dev/packages/qs_dart)                                  |
| Python              | [techouse/qs_codec](https://github.com/techouse/qs_codec) | [![PyPI](https://img.shields.io/pypi/v/qs-codec?logo=python&label=PyPI)](https://pypi.org/project/qs-codec/)                                  |
| Swift / Objective-C | [techouse/qs-swift](https://github.com/techouse/qs-swift) | [![SPM](https://img.shields.io/github/v/release/techouse/qs-swift?logo=swift&label=SwiftPM)](https://swiftpackageindex.com/techouse/qs-swift) |
| .NET / C#           | [techouse/qs-net](https://github.com/techouse/qs-net)     | [![NuGet](https://img.shields.io/nuget/v/QsNet?logo=dotnet&label=NuGet)](https://www.nuget.org/packages/QsNet)                                |
| Rust                | [techouse/qs_rust](https://github.com/techouse/qs_rust)   | [![crates.io](https://img.shields.io/crates/v/qs_rust?logo=rust&label=crates.io)](https://crates.io/crates/qs_rust)                           |
| Node.js (original)  | [ljharb/qs](https://github.com/ljharb/qs)                 | [![npm](https://img.shields.io/npm/v/qs?logo=javascript&label=npm)](https://www.npmjs.com/package/qs)                                         |

---

## License

BSD 3-Clause © [techouse](https://github.com/techouse)
