package com.aurocopilot.vehicleintegration.analytics

import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * Reads [path] as UTF-8 and REFUSES malformed bytes (a `CharacterCodingException`, an IOException),
 * as `Files.readString` did — but on API 26+.
 *
 * ADR-101 D2: `Files.readString` exists on Android only from API 36.1, so the JSON stores could not
 * call it on the API-35 AAOS image or an Android 12+ head unit. Kotlin's `Path.readText` would run
 * there, but it substitutes U+FFFD for invalid bytes, so a corrupt store would load with replacement
 * characters instead of being reported as a load problem. This keeps the fail-closed read.
 */
internal fun readUtf8Strict(path: Path): String =
    StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(Files.readAllBytes(path))).toString()
