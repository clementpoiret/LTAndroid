package io.github.clementpoiret.ltandroid.transport

import io.github.clementpoiret.ltandroid.session.AnnotationSegment
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendConfigPort
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckRequest
import io.github.clementpoiret.ltandroid.session.ConnectionProbeResult
import io.github.clementpoiret.ltandroid.session.GatewayError
import io.github.clementpoiret.ltandroid.session.GatewayResult
import io.github.clementpoiret.ltandroid.session.LanguageToolGateway
import io.github.clementpoiret.ltandroid.session.ProbeFailureKind
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerializationException
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.Credentials
import okhttp3.FormBody
import okhttp3.Headers
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.BufferedSink
import java.io.IOException
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import kotlin.coroutines.resume
import kotlin.time.measureTimedValue

private const val PREMIUM_BASE_URL = "https://api.languagetoolplus.com"
private const val AUTO_LANGUAGE = "auto"
private const val MAX_RETRY_AFTER_SECONDS = 300L

/** Far above any genuine answer, yet small enough to be decoded within the heap of an Android app. */
internal const val MAX_RESPONSE_BYTES = 8L * 1024 * 1024

private val GATEWAY_FAILURE_STATUSES = setOf(502, 503, 504)

private val CONNECTION_TEST_REQUEST =
    CheckRequest(
        rawText = "This is a tset.",
        segments = null,
        language = "en-US",
        preferredVariants = emptyList(),
        motherTongue = null,
        disabledCategories = emptyList(),
        disabledRules = emptyList(),
    )

class LanguageToolClient internal constructor(
    private val config: BackendConfigPort,
    private val circuitBreaker: TransportCircuitBreaker,
    premiumBaseUrl: String,
) : LanguageToolGateway {
    constructor(config: BackendConfigPort, circuitBreaker: TransportCircuitBreaker) :
        this(config, circuitBreaker, PREMIUM_BASE_URL)

    internal val premiumCheckUrl = UrlNormalizer.checkUrl(premiumBaseUrl)

    internal val baseHttp =
        OkHttpClient
            .Builder()
            .cache(null)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

    private val selfHostedHttp = baseHttp.withTimeouts(connectSeconds = 2, readSeconds = 8, callSeconds = 10)
    private val premiumHttp = baseHttp.withTimeouts(connectSeconds = 5, readSeconds = 10, callSeconds = 15)

    override suspend fun check(request: CheckRequest): GatewayResult {
        val (profile, credentials) = activeBackend()
        val call =
            when (val prepared = prepareCall(profile, credentials, request)) {
                is PreparedCall.Rejected -> return GatewayResult.Failure(prepared.error)
                is PreparedCall.Ready -> prepared.http.newCall(prepared.request)
            }
        val permit = circuitBreaker.tryAcquire(profile) ?: return GatewayResult.Failure(GatewayError.CircuitOpen)
        val exchange =
            try {
                call.exchange()
            } catch (e: Throwable) {
                circuitBreaker.recordAbandoned(permit)
                throw e
            }
        if (exchange.httpStatus == null || exchange.httpStatus in GATEWAY_FAILURE_STATUSES) {
            circuitBreaker.recordUnreachable(permit)
        } else {
            circuitBreaker.recordReachable(permit)
        }
        return exchange.result
    }

    override suspend fun testConnection(
        profile: BackendProfile,
        credentials: BackendCredentials,
    ): ConnectionProbeResult =
        when (val prepared = prepareCall(profile, credentials, CONNECTION_TEST_REQUEST)) {
            is PreparedCall.Rejected -> probeFailure(prepared.error, httpStatus = null, rttMs = 0)
            is PreparedCall.Ready -> {
                val call = prepared.http.newUnrepeatedCall(prepared.request)
                val (exchange, duration) = measureTimedValue { call.exchange() }
                val rttMs = duration.inWholeMilliseconds
                when (val result = exchange.result) {
                    is GatewayResult.Failure -> probeFailure(result.error, exchange.httpStatus, rttMs)
                    is GatewayResult.Success ->
                        ConnectionProbeResult(
                            ok = true,
                            failureKind = null,
                            httpStatus = exchange.httpStatus,
                            serverVersion = result.response.serverVersion,
                            rttMs = rttMs,
                        )
                }
            }
        }

    /** Reads again when the backend is replaced in between, as its credentials must never reach the previous server. */
    private suspend fun activeBackend(): Pair<BackendProfile, BackendCredentials> {
        while (true) {
            val profile = config.activeProfile()
            val credentials = config.activeCredentials()
            if (config.activeProfile() == profile) return profile to credentials
        }
    }

    /** Rejects a backend that cannot be called as configured, before any text leaves the device. */
    private fun prepareCall(
        profile: BackendProfile,
        credentials: BackendCredentials,
        request: CheckRequest,
    ): PreparedCall =
        when (profile) {
            BackendProfile.Unconfigured -> PreparedCall.Rejected(GatewayError.AuthFailed)
            BackendProfile.PremiumCloud -> preparePremiumCall(credentials, request)
            is BackendProfile.SelfHosted -> prepareSelfHostedCall(profile, credentials, request)
        }

    private fun preparePremiumCall(
        credentials: BackendCredentials,
        request: CheckRequest,
    ): PreparedCall {
        if (credentials !is BackendCredentials.PremiumKey) return PreparedCall.Rejected(GatewayError.AuthFailed)
        val form =
            request
                .toForm()
                .add("username", credentials.username)
                .add("apiKey", credentials.apiKey)
                .build()
        return PreparedCall.Ready(premiumHttp, postRequest(premiumCheckUrl, headersOf(), form))
    }

    private fun prepareSelfHostedCall(
        profile: BackendProfile.SelfHosted,
        credentials: BackendCredentials,
        request: CheckRequest,
    ): PreparedCall {
        val url =
            try {
                UrlNormalizer.checkUrl(profile.baseUrl)
            } catch (_: IllegalArgumentException) {
                // An address that cannot be parsed is as unresolvable as an unknown host, and has the same remedy.
                return PreparedCall.Rejected(GatewayError.DnsFailure)
            }
        val headers =
            authHeaders(profile.authType, credentials) ?: return PreparedCall.Rejected(GatewayError.AuthFailed)
        return PreparedCall.Ready(selfHostedHttp, postRequest(url, headers, request.toForm().build()))
    }
}

private sealed interface PreparedCall {
    class Ready(
        val http: OkHttpClient,
        val request: Request,
    ) : PreparedCall

    class Rejected(
        val error: GatewayError,
    ) : PreparedCall
}

/** [httpStatus] is null when no complete HTTP response was received. */
private class Exchange(
    val result: GatewayResult,
    val httpStatus: Int?,
)

/**
 * OkHttp silently repeats a request after a 408, a 503 or a dropped connection. That helps checks recover, but would hide
 * from a connection test what the server really does. Falling back to another address of the host is not affected.
 *
 * The call gets a connection of its own, because the server may already have closed a pooled one.
 */
private fun OkHttpClient.newUnrepeatedCall(request: Request): Call {
    val original = request.body!!
    val singleUseBody =
        object : RequestBody() {
            override fun contentType() = original.contentType()

            override fun contentLength() = original.contentLength()

            override fun writeTo(sink: BufferedSink) = original.writeTo(sink)

            override fun isOneShot() = true
        }
    return newBuilder()
        .connectionPool(ConnectionPool(maxIdleConnections = 0, keepAliveDuration = 1, TimeUnit.SECONDS))
        .build()
        .newCall(request.newBuilder().post(singleUseBody).build())
}

private fun OkHttpClient.withTimeouts(
    connectSeconds: Long,
    readSeconds: Long,
    callSeconds: Long,
): OkHttpClient =
    newBuilder()
        .connectTimeout(Duration.ofSeconds(connectSeconds))
        .readTimeout(Duration.ofSeconds(readSeconds))
        .callTimeout(Duration.ofSeconds(callSeconds))
        .build()

private fun postRequest(
    url: String,
    headers: Headers,
    form: FormBody,
): Request =
    Request
        .Builder()
        .url(url)
        .headers(headers)
        .post(form)
        .build()

/** LanguageTool rejects requests combining `text` with `data`, or `preferredVariants` with a fixed language. */
private fun CheckRequest.toForm(): FormBody.Builder {
    val form = FormBody.Builder(Charsets.UTF_8)
    val annotated = segments?.takeIf { segments -> segments.any { it is AnnotationSegment.Markup } }
    if (annotated != null) form.add("data", annotated.toAnnotationJson()) else form.add("text", rawText)
    form.add("language", language)
    if (language == AUTO_LANGUAGE) form.addList("preferredVariants", preferredVariants)
    motherTongue?.let { form.add("motherTongue", it) }
    form.addList("disabledRules", disabledRules)
    form.addList("disabledCategories", disabledCategories)
    return form
}

private fun FormBody.Builder.addList(
    name: String,
    values: List<String>,
) {
    if (values.isNotEmpty()) add(name, values.joinToString(","))
}

/** Returns null when [credentials] do not fit [authType] or cannot be represented as an HTTP header. */
private fun authHeaders(
    authType: AuthType,
    credentials: BackendCredentials,
): Headers? =
    try {
        when {
            authType == AuthType.NONE && credentials is BackendCredentials.None -> headersOf()
            authType == AuthType.BASIC && credentials is BackendCredentials.BasicAuth ->
                headersOf(
                    "Authorization",
                    Credentials.basic(credentials.username, credentials.password, Charsets.UTF_8),
                )
            authType == AuthType.BEARER && credentials is BackendCredentials.BearerToken ->
                headersOf("Authorization", "Bearer ${credentials.token}")
            authType == AuthType.CUSTOM_HEADER && credentials is BackendCredentials.CustomHeader ->
                headersOf(credentials.headerName, credentials.headerValue)
            else -> null
        }
    } catch (_: IllegalArgumentException) {
        // OkHttp repeats the offending header value in its message, so the exception must not travel any further.
        null
    }

private suspend fun Call.exchange(): Exchange =
    try {
        awaitExchange()
    } catch (e: IOException) {
        Exchange(GatewayResult.Failure(e.toGatewayError()), httpStatus = null)
    }

private suspend fun Call.awaitExchange(): Exchange =
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(
            object : Callback {
                // Coroutines may rethrow a copy of an exception, without the failures attached to it.
                override fun onFailure(
                    call: Call,
                    e: IOException,
                ) = continuation.resume(Exchange(GatewayResult.Failure(e.toGatewayError()), httpStatus = null))

                // Anything thrown from here would never reach the coroutine and leave it suspended forever.
                override fun onResponse(
                    call: Call,
                    response: Response,
                ) = continuation.resumeWith(runCatching { response.use { Exchange(it.toGatewayResult(), it.code) } })
            },
        )
    }

/** Leaves error bodies unread: they are often proxy pages, and servers may cut the connection while sending them. */
private fun Response.toGatewayResult(): GatewayResult =
    when (code) {
        in 200..299 -> body.toCheckResult()
        in 300..399 -> GatewayResult.Failure(GatewayError.RedirectBlocked)
        401, 403 -> GatewayResult.Failure(GatewayError.AuthFailed)
        413 -> GatewayResult.Failure(GatewayError.PayloadTooLarge)
        429 -> {
            val retryAfter = retryAfterSeconds(headers, System.currentTimeMillis())
            GatewayResult.Failure(GatewayError.RateLimited(retryAfter))
        }
        else -> GatewayResult.Failure(GatewayError.ServerError(code))
    }

internal fun retryAfterSeconds(
    headers: Headers,
    nowMs: Long,
): Long? {
    val seconds =
        headers["Retry-After"]?.toLongOrNull()
            // Rounded up so that the retry never comes before the announced date.
            ?: headers.getDate("Retry-After")?.let { (it.time - nowMs + 999) / 1000 }
    return seconds?.coerceIn(1, MAX_RETRY_AFTER_SECONDS)
}

private fun ResponseBody.toCheckResult(): GatewayResult {
    // Measured while reading, since a small compressed body can inflate to any size.
    if (source().request(MAX_RESPONSE_BYTES + 1)) return GatewayResult.Failure(GatewayError.MalformedBody)
    return try {
        GatewayResult.Success(languageToolJson.decodeFromString<LtCheckResponseDto>(string()).toCheckResponse())
    } catch (_: SerializationException) {
        // The exception message quotes the body, which contains the checked text.
        GatewayResult.Failure(GatewayError.MalformedBody)
    }
}

internal fun IOException.toGatewayError(): GatewayError =
    when {
        this is UnknownHostException -> GatewayError.DnsFailure
        // When every address of a server fails, OkHttp throws the first failure and attaches the others to it.
        isTlsFailure() || suppressedExceptions.any { it.isTlsFailure() } -> GatewayError.TlsError
        else -> GatewayError.ConnectTimeout
    }

/** A plain SSLException is not one: Android throws it when an established connection drops. */
private fun Throwable.isTlsFailure() =
    this is SSLHandshakeException || this is SSLPeerUnverifiedException || this is SSLProtocolException

private fun probeFailure(
    error: GatewayError,
    httpStatus: Int?,
    rttMs: Long,
) = ConnectionProbeResult(
    ok = false,
    failureKind = error.toProbeFailureKind(),
    httpStatus = httpStatus,
    serverVersion = null,
    rttMs = rttMs,
)

private fun GatewayError.toProbeFailureKind(): ProbeFailureKind =
    when (this) {
        GatewayError.DnsFailure -> ProbeFailureKind.DNS
        GatewayError.ConnectTimeout, GatewayError.CircuitOpen -> ProbeFailureKind.TIMEOUT_OR_VPN
        GatewayError.TlsError -> ProbeFailureKind.TLS_OR_CA
        GatewayError.RedirectBlocked -> ProbeFailureKind.REDIRECT_BLOCKED
        GatewayError.AuthFailed -> ProbeFailureKind.AUTH_FAILED
        GatewayError.PayloadTooLarge, is GatewayError.RateLimited, is GatewayError.ServerError ->
            ProbeFailureKind.HTTP_ERROR
        GatewayError.MalformedBody -> ProbeFailureKind.MALFORMED_BODY
    }
