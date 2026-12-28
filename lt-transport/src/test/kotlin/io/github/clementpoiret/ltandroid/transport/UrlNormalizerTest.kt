package io.github.clementpoiret.ltandroid.transport

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

class UrlNormalizerTest {
    @ParameterizedTest
    @CsvSource(
        "https://lt.example, https://lt.example",
        "https://lt.example/, https://lt.example",
        "https://lt.example/v2, https://lt.example",
        "https://lt.example/v2/, https://lt.example",
        "https://lt.example/v2/check, https://lt.example",
        "https://lt.example/v2/check/, https://lt.example",
        "https://lt.example/v2/v2/check, https://lt.example",
        "https://lt.example/v2/check/v2/check, https://lt.example",
        "https://lt.example/lt, https://lt.example/lt",
        "https://lt.example/lt//, https://lt.example/lt",
        "https://lt.example/tools/lt/v2/check, https://lt.example/tools/lt",
        "https://lt.example/ltv2, https://lt.example/ltv2",
        "https://v2/, https://v2",
        "HTTP://LT.Example:8081/v2, http://lt.example:8081",
        "http://192.168.1.10:8081, http://192.168.1.10:8081",
        "http://[fd00::1]:8081/lt/, http://[fd00::1]:8081/lt",
        "'  https://lt.example/v2  ', https://lt.example",
    )
    fun `reduces an entered URL to its server root and keeps reverse proxy subpaths`(
        raw: String,
        expected: String,
    ) {
        assertEquals(expected, UrlNormalizer.normalizeBaseUrl(raw))
        assertEquals(expected, UrlNormalizer.normalizeBaseUrl(expected))
        assertEquals("$expected/v2/check", UrlNormalizer.checkUrl(raw))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            "   ",
            "lt.example",
            "192.168.1.10:8081",
            "ftp://lt.example",
            "file:///v2/check",
            "https:lt.example",
            "https://",
            "https:///lt",
            "https://:8081",
            "https://lt.example:99999",
            "https://lt example",
            "https://lt.example/?key=value",
            "https://lt.example/lt#fragment",
        ],
    )
    fun `rejects URLs that do not identify an HTTP server root`(raw: String) {
        assertThrows<IllegalArgumentException> { UrlNormalizer.normalizeBaseUrl(raw) }
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "https://alice:hunter2@lt.example",
            "https://hunter2@lt.example/lt",
            "https://:hunter2@lt.example",
            "https://alice:hunter2@lt example",
            "alice:hunter2@lt.example",
        ],
    )
    fun `rejects URLs carrying credentials without repeating them`(raw: String) {
        val error = assertThrows<IllegalArgumentException> { UrlNormalizer.normalizeBaseUrl(raw) }

        assertFalse(error.message!!.contains("hunter2"))
    }
}
