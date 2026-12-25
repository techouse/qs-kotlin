package io.github.techouse.qskotlin.internal

import java.nio.file.Path

// Android before API 26 has no java.nio.file, so the class may not load there.
private val pathClass: Class<*>? =
    try {
        Path::class.java
    } catch (_: LinkageError) {
        null
    }

/**
 * Whether [value] is a [Path]. It iterates over its names, and each name over itself, so it must be
 * written as one value and never be walked.
 */
internal fun isPath(value: Any): Boolean = pathClass?.isInstance(value) == true
