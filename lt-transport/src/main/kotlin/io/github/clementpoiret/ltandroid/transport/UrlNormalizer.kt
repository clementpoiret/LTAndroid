package io.github.clementpoiret.ltandroid.transport

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object UrlNormalizer {
    // OkHttp also parses "https:lt.example" and "https:///lt", turning a typo or a path segment into the host.
    private val httpSchemeAndHost = Regex("^https?://[^/\\\\]", RegexOption.IGNORE_CASE)
    private val endpointSuffix = Regex("(?:/v2/check|/v2|/)+$")

    /**
     * Returns the server root without trailing `/`, `/v2/check` or `/v2`, or throws [IllegalArgumentException].
     * Normalizing an already normalized URL returns it unchanged. Messages are safe to display: they never repeat [raw].
     */
    fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim()
        require(httpSchemeAndHost.containsMatchIn(trimmed)) { "URL must start with http:// or https:// and a host" }
        val url = requireNotNull(trimmed.toHttpUrlOrNull()) { "URL is not valid" }
        // The base URL is stored and logged in clear text, and OkHttp would not send these credentials anyway.
        require(url.username.isEmpty() && url.password.isEmpty()) { "URL must not contain a username or password" }
        // The endpoint path is appended to this value and would end up inside the query or fragment.
        require(url.query == null && url.fragment == null) { "URL must not contain a query or fragment" }
        return url.toString().removeSuffix(url.encodedPath) + url.encodedPath.replace(endpointSuffix, "")
    }

    fun checkUrl(baseUrl: String): String = normalizeBaseUrl(baseUrl) + "/v2/check"
}
