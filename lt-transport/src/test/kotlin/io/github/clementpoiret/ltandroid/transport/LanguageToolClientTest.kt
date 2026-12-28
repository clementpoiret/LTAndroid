package io.github.clementpoiret.ltandroid.transport

import io.github.clementpoiret.ltandroid.session.AnnotationSegment
import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendConfigPort
import io.github.clementpoiret.ltandroid.session.BackendCredentials
import io.github.clementpoiret.ltandroid.session.BackendProfile
import io.github.clementpoiret.ltandroid.session.CheckRequest
import io.github.clementpoiret.ltandroid.session.CheckResponse
import io.github.clementpoiret.ltandroid.session.ConnectionProbeResult
import io.github.clementpoiret.ltandroid.session.CredentialState
import io.github.clementpoiret.ltandroid.session.GatewayError
import io.github.clementpoiret.ltandroid.session.GatewayResult
import io.github.clementpoiret.ltandroid.session.ProbeFailureKind
import io.github.clementpoiret.ltandroid.session.RawCheckMatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Headers.Companion.headersOf
import okhttp3.internal.OkHttpInternalApi
import okhttp3.internal.connection.RealCall
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.MethodSource
import org.junit.jupiter.params.provider.ValueSource
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import kotlin.concurrent.thread

private const val EMPTY_RESPONSE = """{"matches":[]}"""
private const val HTML_PAGE = "<html><body><h1>Bad Gateway</h1></body></html>"

/** TLS 1.2 record of type alert (21) with the level fatal (2) and the description handshake_failure (40). */
private val FATAL_HANDSHAKE_FAILURE_ALERT = byteArrayOf(21, 3, 3, 0, 2, 2, 40)

private val PREMIUM_KEY = BackendCredentials.PremiumKey("alice@example.org", "premium-key")

private val CREDENTIALS_BY_AUTH_TYPE =
    mapOf(
        AuthType.NONE to BackendCredentials.None,
        AuthType.BASIC to BackendCredentials.BasicAuth("alice", "secret"),
        AuthType.BEARER to BackendCredentials.BearerToken("token"),
        AuthType.CUSTOM_HEADER to BackendCredentials.CustomHeader("X-Api-Key", "secret"),
    )

class LanguageToolClientTest {
    private val server = MockWebServer()
    private val serverUrl = server.url("/").toString()
    private var nowMs = 0L
    private val circuitBreaker = TransportCircuitBreaker { nowMs }
    private val config = FakeBackendConfig(selfHosted(AuthType.NONE), BackendCredentials.None)
    private val client = LanguageToolClient(config, circuitBreaker, premiumBaseUrl = serverUrl)

    @AfterEach
    fun stopServer() = server.shutdown()

    @Test
    fun `posts plain text as a form and round-trips reserved and non-ASCII characters`() =
        runBlocking<Unit> {
            val text = "Crème & co = 100% + \"tset\"?\n\uD83D\uDE00"
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest(rawText = text))

            val request = takeRequest()
            assertEquals("POST", request.method)
            assertEquals("/v2/check", request.path)
            assertEquals("application/x-www-form-urlencoded", request.getHeader("Content-Type"))
            assertEquals(mapOf("text" to text, "language" to "fr"), request.form())
        }

    @Test
    fun `sends annotations instead of text when a segment is masked`() =
        runBlocking<Unit> {
            val segments =
                listOf(
                    AnnotationSegment.Text("Hi "),
                    AnnotationSegment.Markup("@bob", interpretAs = "Alice"),
                    AnnotationSegment.Text(" \"ok\""),
                )
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest(rawText = "Hi @bob \"ok\"", segments = segments))

            val expectedData =
                """{"annotation":[{"text":"Hi "},{"markup":"@bob","interpretAs":"Alice"},{"text":" \"ok\""}]}"""
            assertEquals(mapOf("data" to expectedData, "language" to "fr"), takeRequest().form())
        }

    @Test
    fun `sends plain text when no segment is masked`() =
        runBlocking<Unit> {
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest(rawText = "Hello", segments = listOf(AnnotationSegment.Text("Hello"))))

            assertEquals(mapOf("text" to "Hello", "language" to "fr"), takeRequest().form())
        }

    @Test
    fun `forwards language and rule options as comma-separated lists`() =
        runBlocking<Unit> {
            respond(200, EMPTY_RESPONSE)

            client.check(
                CheckRequest(
                    rawText = "Hello",
                    segments = null,
                    language = "auto",
                    preferredVariants = listOf("en-GB", "de-AT"),
                    motherTongue = "fr",
                    disabledCategories = listOf("CASING", "STYLE"),
                    disabledRules = listOf("RULE_A", "RULE_B"),
                ),
            )

            val expected =
                mapOf(
                    "text" to "Hello",
                    "language" to "auto",
                    "preferredVariants" to "en-GB,de-AT",
                    "motherTongue" to "fr",
                    "disabledRules" to "RULE_A,RULE_B",
                    "disabledCategories" to "CASING,STYLE",
                )
            assertEquals(expected, takeRequest().form())
        }

    @Test
    fun `omits preferred variants for a fixed language`() =
        runBlocking<Unit> {
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest(language = "en-US", preferredVariants = listOf("en-GB")))

            assertEquals(mapOf("text" to "Hello", "language" to "en-US"), takeRequest().form())
        }

    @Test
    fun `authenticates Premium Cloud calls with form parameters only`() =
        runBlocking<Unit> {
            config.profile = BackendProfile.PremiumCloud
            config.credentials = PREMIUM_KEY
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest())

            val request = takeRequest()
            val expected =
                mapOf(
                    "text" to "Hello",
                    "language" to "fr",
                    "username" to "alice@example.org",
                    "apiKey" to "premium-key",
                )
            assertEquals(expected, request.form())
            assertNull(request.getHeader("Authorization"))
        }

    @Test
    fun `reaches Premium Cloud at its fixed HTTPS address`() {
        val productionClient = LanguageToolClient(config, circuitBreaker)

        assertEquals("https://api.languagetoolplus.com/v2/check", productionClient.premiumCheckUrl)
    }

    @ParameterizedTest
    @MethodSource("selfHostedAuthentication")
    fun `authenticates self-hosted calls with the configured header`(
        authType: AuthType,
        credentials: BackendCredentials,
        headerName: String,
        expectedValue: String?,
    ) = runBlocking<Unit> {
        config.profile = selfHosted(authType, path = "tools/lt/")
        config.credentials = credentials
        respond(200, EMPTY_RESPONSE)

        client.check(checkRequest())

        val request = takeRequest()
        assertEquals("/tools/lt/v2/check", request.path)
        assertEquals(expectedValue, request.getHeader(headerName))
        assertEquals(mapOf("text" to "Hello", "language" to "fr"), request.form())
    }

    @ParameterizedTest
    @MethodSource("unusableCredentials")
    fun `reports an authentication failure without sending text when credentials cannot be used`(
        authType: AuthType?,
        credentials: BackendCredentials,
    ) = runBlocking<Unit> {
        val profile = if (authType == null) BackendProfile.PremiumCloud else selfHosted(authType)
        config.profile = profile
        config.credentials = credentials

        assertEquals(GatewayResult.Failure(GatewayError.AuthFailed), client.check(checkRequest()))
        assertEquals(unsentProbe(ProbeFailureKind.AUTH_FAILED), client.testConnection(profile, credentials))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `sends nothing while no backend is configured`() =
        runBlocking<Unit> {
            config.profile = BackendProfile.Unconfigured

            val result = client.check(checkRequest())
            val probe = client.testConnection(BackendProfile.Unconfigured, BackendCredentials.None)

            assertEquals(GatewayResult.Failure(GatewayError.AuthFailed), result)
            assertEquals(unsentProbe(ProbeFailureKind.AUTH_FAILED), probe)
            assertEquals(0, server.requestCount)
        }

    @Test
    fun `never sends credentials to the backend they just replaced`() =
        runBlocking<Unit> {
            config.profile = selfHosted(AuthType.BEARER, path = "old")
            config.credentials = BackendCredentials.BearerToken("old-token")
            config.beforeCredentialsRead = {
                config.profile = selfHosted(AuthType.BEARER, path = "new")
                config.credentials = BackendCredentials.BearerToken("new-token")
            }
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest())

            val request = takeRequest()
            assertEquals("/new/v2/check", request.path)
            assertEquals("Bearer new-token", request.getHeader("Authorization"))
        }

    @Test
    fun `reports an unparseable server address like an unknown host`() =
        runBlocking<Unit> {
            val profile = BackendProfile.SelfHosted("not a url", AuthType.NONE)
            config.profile = profile

            assertEquals(GatewayResult.Failure(GatewayError.DnsFailure), client.check(checkRequest()))
            assertEquals(
                unsentProbe(ProbeFailureKind.DNS),
                client.testConnection(profile, BackendCredentials.None),
            )
        }

    @Test
    fun `maps a complete response and ignores unknown keys`() =
        runBlocking<Unit> {
            respond(
                200,
                """
                {
                  "software": {"name": "LanguageTool", "version": "6.5", "apiVersion": 1, "premium": false},
                  "warnings": {"incompleteResults": false},
                  "language": {
                    "name": "English (US)", "code": "en-US",
                    "detectedLanguage": {"name": "English (GB)", "code": "en-GB", "confidence": 0.99, "source": "ngram"}
                  },
                  "matches": [
                    {
                      "message": "Possible spelling mistake found.", "shortMessage": "Spelling mistake",
                      "replacements": [{"value": "test"}, {"value": "tsét", "shortDescription": "x"}],
                      "offset": 10, "length": 4,
                      "context": {"text": "This is a tset.", "offset": 10, "length": 4},
                      "sentence": "This is a tset.", "type": {"typeName": "Other"},
                      "rule": {
                        "id": "MORFOLOGIK_RULE_EN_US", "subId": "1", "description": "Possible spelling mistake",
                        "issueType": "misspelling", "category": {"id": "TYPOS", "name": "Possible Typo"}
                      },
                      "ignoreForIncompleteSentence": false, "contextForSureMatch": 0
                    }
                  ],
                  "sentenceRanges": [[0, 15]]
                }
                """,
            )

            val expected =
                CheckResponse(
                    detectedLanguage = "en-GB",
                    matches =
                        listOf(
                            RawCheckMatch(
                                offset = 10,
                                length = 4,
                                message = "Possible spelling mistake found.",
                                shortMessage = "Spelling mistake",
                                ruleId = "MORFOLOGIK_RULE_EN_US",
                                issueType = "misspelling",
                                categoryId = "TYPOS",
                                replacements = listOf("test", "tsét"),
                            ),
                        ),
                    serverVersion = "6.5",
                )
            assertEquals(GatewayResult.Success(expected), client.check(checkRequest()))
        }

    @ParameterizedTest
    @MethodSource("responsesWithoutOptionalMetadata")
    fun `accepts responses without optional metadata`(
        body: String,
        expected: CheckResponse,
    ) = runBlocking<Unit> {
        respond(200, body)

        assertEquals(GatewayResult.Success(expected), client.check(checkRequest()))
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "",
            HTML_PAGE,
            "[]",
            "{}",
            """{"status":"ok"}""",
            """{"matches":[""",
            """{"matches":[{"message":"no position","replacements":[],"rule":{"id":"R"}}]}""",
            """{"matches":[{"offset":"x","length":1,"message":"m","replacements":[],"rule":{"id":"R"}}]}""",
            """{"matches":[{"offset":0,"length":1,"message":"m","replacements":[{}],"rule":{"id":"R"}}]}""",
            """{"matches":[{"offset":0,"length":1,"message":"m","replacements":[],"rule":{}}]}""",
        ],
    )
    fun `reports a malformed body when a successful status carries no check result`(body: String) =
        runBlocking<Unit> {
            respond(200, body)
            respond(200, body)

            val result = client.check(checkRequest())
            val probe = client.testConnection(config.profile, config.credentials)

            assertEquals(GatewayResult.Failure(GatewayError.MalformedBody), result)
            assertEquals(ProbeFailureKind.MALFORMED_BODY to 200, probe.failureKind to probe.httpStatus)
        }

    @ParameterizedTest
    @MethodSource("inflatedResponses")
    fun `accepts compressed responses only up to the size limit`(
        inflatedBytes: Long,
        expected: GatewayResult,
    ) = runBlocking<Unit> {
        val compressed = Buffer()
        GzipSink(compressed).buffer().use { it.writeUtf8(EMPTY_RESPONSE.padEnd(inflatedBytes.toInt())) }
        server.enqueue(MockResponse().setHeader("Content-Encoding", "gzip").setBody(compressed))

        assertEquals(expected, client.check(checkRequest()))
    }

    @ParameterizedTest
    @MethodSource("httpFailures")
    fun `maps HTTP failures of proxies and servers`(
        status: Int,
        body: String,
        expectedError: GatewayError,
        expectedKind: ProbeFailureKind,
    ) = runBlocking<Unit> {
        respond(status, body)
        respond(status, body)

        val result = client.check(checkRequest())
        val probe = client.testConnection(config.profile, config.credentials)

        assertEquals(GatewayResult.Failure(expectedError), result)
        assertFalse(probe.ok)
        assertEquals(expectedKind to status, probe.failureKind to probe.httpStatus)
        assertNull(probe.serverVersion)
    }

    @ParameterizedTest
    @ValueSource(ints = [301, 302, 303, 307, 308])
    fun `never follows redirects`(status: Int) =
        runBlocking<Unit> {
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Location", server.url("/elsewhere")))

            assertEquals(GatewayResult.Failure(GatewayError.RedirectBlocked), client.check(checkRequest()))
            assertEquals(1, server.requestCount)
        }

    @ParameterizedTest
    @CsvSource(
        nullValues = ["null"],
        value = [
            "soon, null",
            "'', null",
            "0, 1",
            "42, 42",
            "3600, 300",
            "'Wed, 21 Oct 2015 07:28:00 GMT', 1",
            "'Fri, 31 Dec 9999 23:59:59 GMT', 300",
        ],
    )
    fun `bounds the announced retry delay of rate-limited checks`(
        retryAfter: String,
        expectedSeconds: Long?,
    ) = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(429).setHeader("Retry-After", retryAfter).setBody(HTML_PAGE))

        assertEquals(
            GatewayResult.Failure(GatewayError.RateLimited(expectedSeconds)),
            client.check(checkRequest()),
        )
    }

    @ParameterizedTest
    @CsvSource("2015-10-21T07:26:00Z, 120", "2015-10-21T07:26:00.001Z, 120", "2015-10-21T07:26:01Z, 119")
    fun `counts the seconds left until an announced retry date`(
        now: Instant,
        expectedSeconds: Long,
    ) {
        val headers = headersOf("Retry-After", "Wed, 21 Oct 2015 07:28:00 GMT")

        assertEquals(expectedSeconds, retryAfterSeconds(headers, now.toEpochMilli()))
    }

    @ParameterizedTest
    @MethodSource("transportExceptions")
    fun `classifies transport exceptions`(
        exception: IOException,
        expected: GatewayError,
    ) {
        assertEquals(expected, exception.toGatewayError())
    }

    @Test
    fun `reports a refused connection as unreachable and then stops calling the server`() =
        runBlocking<Unit> {
            // Bound but not listening: connections are refused, and no other process can take the port meanwhile.
            Socket().use { reserved ->
                reserved.bind(InetSocketAddress("127.0.0.1", 0))
                val profile = BackendProfile.SelfHosted("http://127.0.0.1:${reserved.localPort}", AuthType.NONE)
                config.profile = profile

                repeat(3) {
                    assertEquals(GatewayResult.Failure(GatewayError.ConnectTimeout), client.check(checkRequest()))
                }

                assertEquals(GatewayResult.Failure(GatewayError.CircuitOpen), client.check(checkRequest()))
                val probe = client.testConnection(profile, BackendCredentials.None)
                assertEquals(ProbeFailureKind.TIMEOUT_OR_VPN to null, probe.failureKind to probe.httpStatus)
            }
        }

    /** Most computers also give localhost an IPv6 address, which refuses the connection here. */
    @ParameterizedTest
    @ValueSource(strings = ["127.0.0.1", "localhost"])
    fun `reports a failed TLS handshake`(host: String) =
        runBlocking<Unit> {
            ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { tlsServer ->
                thread(isDaemon = true) { rejectTlsHandshakes(tlsServer, connections = 2) }
                val profile =
                    BackendProfile.SelfHosted("https://$host:${tlsServer.localPort}", AuthType.NONE)
                config.profile = profile

                val result = client.check(checkRequest())
                val probe = client.testConnection(profile, BackendCredentials.None)

                assertEquals(GatewayResult.Failure(GatewayError.TlsError), result)
                assertEquals(ProbeFailureKind.TLS_OR_CA to null, probe.failureKind to probe.httpStatus)
            }
        }

    @ParameterizedTest
    @ValueSource(ints = [408, 503])
    fun `sends a connection test exactly once`(status: Int) =
        runBlocking<Unit> {
            server.enqueue(MockResponse().setResponseCode(status).setHeader("Retry-After", "0"))
            respond(200, EMPTY_RESPONSE)

            val probe = client.testConnection(config.profile, config.credentials)

            assertEquals(status, probe.httpStatus)
            assertEquals(1, server.requestCount)
        }

    @Test
    fun `tests a server that closed the connections of earlier calls`() =
        runBlocking<Unit> {
            repeat(2) {
                server.enqueue(
                    MockResponse().setBody(EMPTY_RESPONSE).setSocketPolicy(SocketPolicy.DISCONNECT_AT_END),
                )
            }
            respond(200, EMPTY_RESPONSE)

            client.check(checkRequest())
            val probes = List(2) { client.testConnection(config.profile, config.credentials) }

            assertEquals(listOf(true, true), probes.map { it.ok })
            assertEquals(3, server.requestCount)
        }

    @Test
    fun `cancelling a check hangs up on the server at once`() =
        runBlocking<Unit> {
            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { silentServer ->
                silentServer.soTimeout = 5_000
                config.profile =
                    BackendProfile.SelfHosted("http://127.0.0.1:${silentServer.localPort}", AuthType.NONE)
                val check = launch { client.check(checkRequest()) }
                val connection = withContext(Dispatchers.IO) { silentServer.accept() }
                // Shorter than the client's own read timeout, so only a cancelled call can end the stream in time.
                connection.soTimeout = 5_000
                connection.getInputStream().read()

                check.cancelAndJoin()

                connection.use { it.getInputStream().readAllBytes() }
            }
        }

    @Test
    fun `cancelled checks do not open the circuit`() =
        runBlocking<Unit> {
            repeat(4) { cancelCheckInFlight() }
            respond(200, EMPTY_RESPONSE)

            assertTrue(client.check(checkRequest()) is GatewayResult.Success)
        }

    @Test
    fun `cancelling the probe of an open circuit lets the next check probe again`() =
        runBlocking<Unit> {
            openCircuit()
            nowMs += 30_000
            cancelCheckInFlight()
            respond(200, EMPTY_RESPONSE)

            assertTrue(client.check(checkRequest()) is GatewayResult.Success)
        }

    @ParameterizedTest
    @ValueSource(ints = [502, 503, 504])
    fun `stops calling a self-hosted server after three gateway failures until the cooldown ends`(status: Int) =
        runBlocking<Unit> {
            repeat(3) { respond(status, HTML_PAGE) }
            repeat(3) {
                assertEquals(GatewayResult.Failure(GatewayError.ServerError(status)), client.check(checkRequest()))
            }

            assertEquals(GatewayResult.Failure(GatewayError.CircuitOpen), client.check(checkRequest()))
            assertEquals(3, server.requestCount)

            nowMs += 30_000
            respond(200, EMPTY_RESPONSE)
            assertTrue(client.check(checkRequest()) is GatewayResult.Success)
        }

    @ParameterizedTest
    @ValueSource(ints = [302, 400, 401, 403, 413, 429, 500])
    fun `keeps calling a self-hosted server that answers with other failures`(status: Int) =
        runBlocking<Unit> {
            repeat(4) { respond(status, HTML_PAGE) }

            repeat(4) { client.check(checkRequest()) }

            assertEquals(4, server.requestCount)
        }

    @Test
    fun `keeps calling Premium Cloud after gateway failures`() =
        runBlocking<Unit> {
            config.profile = BackendProfile.PremiumCloud
            config.credentials = PREMIUM_KEY
            repeat(4) { respond(503, HTML_PAGE) }

            repeat(4) {
                assertEquals(GatewayResult.Failure(GatewayError.ServerError(503)), client.check(checkRequest()))
            }
        }

    @Test
    fun `tests the given backend with one synthetic check even while the circuit is open`() =
        runBlocking<Unit> {
            openCircuit()
            config.profile = BackendProfile.Unconfigured
            respond(200, """{"software":{"version":"6.5"},"matches":[]}""")

            val probe =
                client.testConnection(selfHosted(AuthType.BEARER), BackendCredentials.BearerToken("candidate"))

            val expected =
                ConnectionProbeResult(
                    ok = true,
                    failureKind = null,
                    httpStatus = 200,
                    serverVersion = "6.5",
                    rttMs = probe.rttMs,
                )
            assertEquals(expected, probe)
            val request = takeRequest()
            assertEquals("/v2/check", request.path)
            assertEquals("Bearer candidate", request.getHeader("Authorization"))
            assertEquals(mapOf("text" to "This is a tset.", "language" to "en-US"), request.form())
            assertEquals(4, server.requestCount)
        }

    @Test
    fun `measures the full round trip of a connection test`() =
        runBlocking<Unit> {
            server.enqueue(MockResponse().setBody(EMPTY_RESPONSE).setBodyDelay(50, TimeUnit.MILLISECONDS))

            val probe = client.testConnection(config.profile, config.credentials)

            assertTrue(probe.rttMs >= 50, "reported ${probe.rttMs} ms")
        }

    @OptIn(OkHttpInternalApi::class)
    @ParameterizedTest
    @CsvSource("false, 2000, 8000, 10000", "true, 5000, 10000, 15000")
    fun `bounds all calls by the latency budget of their backend and caches nothing`(
        premium: Boolean,
        connectMs: Int,
        readMs: Int,
        callMs: Int,
    ) = runBlocking<Unit> {
        if (premium) {
            config.profile = BackendProfile.PremiumCloud
            config.credentials = PREMIUM_KEY
        }
        repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }

        withContext(Dispatchers.Default) {
            val check = launch { client.check(checkRequest()) }
            val connectionTest = launch { client.testConnection(config.profile, config.credentials) }
            repeat(2) { takeRequest() }
            val clientsInUse =
                client.baseHttp.dispatcher
                    .runningCalls()
                    .map { (it as RealCall).client }
            check.cancelAndJoin()
            connectionTest.cancelAndJoin()

            val budgets =
                clientsInUse.map { listOf(it.connectTimeoutMillis, it.readTimeoutMillis, it.callTimeoutMillis) }
            assertEquals(List(2) { listOf(connectMs, readMs, callMs) }, budgets)
            assertTrue(clientsInUse.all { it.cache == null })
        }
    }

    private fun selfHosted(
        authType: AuthType,
        path: String = "",
    ) = BackendProfile.SelfHosted(serverUrl + path, authType)

    private fun respond(
        status: Int,
        body: String,
    ) = server.enqueue(MockResponse().setResponseCode(status).setBody(body))

    private fun takeRequest(): RecordedRequest =
        checkNotNull(server.takeRequest(5, TimeUnit.SECONDS)) { "no request arrived" }

    private suspend fun openCircuit() {
        repeat(3) { respond(503, HTML_PAGE) }
        repeat(3) {
            client.check(checkRequest())
            takeRequest()
        }
        assertEquals(GatewayResult.Failure(GatewayError.CircuitOpen), client.check(checkRequest()))
    }

    private suspend fun cancelCheckInFlight() =
        withContext(Dispatchers.Default) {
            val queue = server.dispatcher
            val arrived = CompletableDeferred<Unit>()
            // Not enqueued, because the next check could be given a reply that is still in the queue.
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        arrived.complete(Unit)
                        return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                    }
                }
            val check = launch { client.check(checkRequest()) }
            withTimeout(5_000) { arrived.await() }
            takeRequest()
            check.cancelAndJoin()
            server.dispatcher = queue
        }

    companion object {
        @JvmStatic
        fun selfHostedAuthentication() =
            listOf(
                arguments(AuthType.NONE, BackendCredentials.None, "Authorization", null),
                // Base64 of the UTF-8 bytes of "jürgen:pässwörd€".
                arguments(
                    AuthType.BASIC,
                    BackendCredentials.BasicAuth("jürgen", "pässwörd€"),
                    "Authorization",
                    "Basic asO8cmdlbjpww6Rzc3fDtnJk4oKs",
                ),
                arguments(
                    AuthType.BEARER,
                    BackendCredentials.BearerToken("abc.def"),
                    "Authorization",
                    "Bearer abc.def",
                ),
                arguments(
                    AuthType.CUSTOM_HEADER,
                    BackendCredentials.CustomHeader("X-Api-Key", "s3cret"),
                    "X-Api-Key",
                    "s3cret",
                ),
            )

        /** A null auth type stands for Premium Cloud. */
        @JvmStatic
        fun unusableCredentials(): List<Arguments> {
            val mismatches =
                AuthType.entries.flatMap { authType ->
                    (CREDENTIALS_BY_AUTH_TYPE - authType).values.plus(PREMIUM_KEY).map { arguments(authType, it) }
                }
            val premiumMismatches = CREDENTIALS_BY_AUTH_TYPE.values.map { arguments(null, it) }
            val invalidHeaders =
                listOf(
                    arguments(AuthType.BEARER, BackendCredentials.BearerToken("tok€n")),
                    arguments(AuthType.CUSTOM_HEADER, BackendCredentials.CustomHeader("", "value")),
                    arguments(AuthType.CUSTOM_HEADER, BackendCredentials.CustomHeader("X Api Key", "value")),
                    arguments(AuthType.CUSTOM_HEADER, BackendCredentials.CustomHeader("X-Api-Key", "two\nlines")),
                )
            return mismatches + premiumMismatches + invalidHeaders
        }

        @JvmStatic
        fun responsesWithoutOptionalMetadata(): List<Arguments> {
            val match =
                RawCheckMatch(
                    offset = 0,
                    length = 1,
                    message = "m",
                    shortMessage = null,
                    ruleId = "R",
                    issueType = null,
                    categoryId = null,
                    replacements = emptyList(),
                )
            val bareMatch = """{"offset":0,"length":1,"message":"m","replacements":[],"rule":{"id":"R"}}"""
            return listOf(
                arguments("""{"matches":[$bareMatch]}""", CheckResponse(null, listOf(match), null)),
                arguments("""{"software":{},"language":{},"matches":[]}""", CheckResponse(null, emptyList(), null)),
                arguments("""{"language":{"code":"fr"},"matches":[]}""", CheckResponse("fr", emptyList(), null)),
                arguments(
                    """{"language":{"code":"fr","detectedLanguage":{}},"matches":[]}""",
                    CheckResponse("fr", emptyList(), null),
                ),
            )
        }

        @JvmStatic
        fun inflatedResponses() =
            listOf(
                arguments(MAX_RESPONSE_BYTES, GatewayResult.Success(CheckResponse(null, emptyList(), null))),
                arguments(MAX_RESPONSE_BYTES + 1, GatewayResult.Failure(GatewayError.MalformedBody)),
            )

        @JvmStatic
        fun httpFailures() =
            listOf(
                arguments(302, "", GatewayError.RedirectBlocked, ProbeFailureKind.REDIRECT_BLOCKED),
                arguments(400, "Error: bad", GatewayError.ServerError(400), ProbeFailureKind.HTTP_ERROR),
                arguments(401, HTML_PAGE, GatewayError.AuthFailed, ProbeFailureKind.AUTH_FAILED),
                arguments(403, "Error: wrong API key", GatewayError.AuthFailed, ProbeFailureKind.AUTH_FAILED),
                arguments(404, HTML_PAGE, GatewayError.ServerError(404), ProbeFailureKind.HTTP_ERROR),
                arguments(413, HTML_PAGE, GatewayError.PayloadTooLarge, ProbeFailureKind.HTTP_ERROR),
                arguments(429, HTML_PAGE, GatewayError.RateLimited(null), ProbeFailureKind.HTTP_ERROR),
                arguments(500, "Error: internal", GatewayError.ServerError(500), ProbeFailureKind.HTTP_ERROR),
                arguments(502, HTML_PAGE, GatewayError.ServerError(502), ProbeFailureKind.HTTP_ERROR),
            )

        @JvmStatic
        fun transportExceptions() =
            listOf(
                arguments(UnknownHostException("lt.example"), GatewayError.DnsFailure),
                arguments(SocketTimeoutException("timeout"), GatewayError.ConnectTimeout),
                arguments(ConnectException("refused"), GatewayError.ConnectTimeout),
                arguments(SocketException("Connection reset"), GatewayError.ConnectTimeout),
                arguments(EOFException(), GatewayError.ConnectTimeout),
                arguments(SSLHandshakeException("untrusted"), GatewayError.TlsError),
                arguments(SSLPeerUnverifiedException("wrong host"), GatewayError.TlsError),
                arguments(SSLProtocolException("certificate required"), GatewayError.TlsError),
                arguments(SSLException("Read error: Software caused connection abort"), GatewayError.ConnectTimeout),
                arguments(
                    ConnectException("IPv6 refused").apply { addSuppressed(SSLHandshakeException("IPv4 untrusted")) },
                    GatewayError.TlsError,
                ),
            )
    }
}

private fun unsentProbe(failureKind: ProbeFailureKind) =
    ConnectionProbeResult(ok = false, failureKind = failureKind, httpStatus = null, serverVersion = null, rttMs = 0)

private fun checkRequest(
    rawText: String = "Hello",
    segments: List<AnnotationSegment>? = null,
    language: String = "fr",
    preferredVariants: List<String> = emptyList(),
) = CheckRequest(
    rawText = rawText,
    segments = segments,
    language = language,
    preferredVariants = preferredVariants,
    motherTongue = null,
    disabledCategories = emptyList(),
    disabledRules = emptyList(),
)

private fun RecordedRequest.form(): Map<String, String> =
    body.readUtf8().split("&").associate { parameter ->
        val (name, value) = parameter.split("=", limit = 2).map { URLDecoder.decode(it, Charsets.UTF_8) }
        name to value
    }

private fun rejectTlsHandshakes(
    server: ServerSocket,
    connections: Int,
) = repeat(connections) {
    server.accept().use { connection ->
        connection.getOutputStream().write(FATAL_HANDSHAKE_FAILURE_ALERT)
        connection.getInputStream().readAllBytes()
    }
}

private class FakeBackendConfig(
    var profile: BackendProfile,
    var credentials: BackendCredentials,
) : BackendConfigPort {
    var beforeCredentialsRead: () -> Unit = {}

    override suspend fun activeProfile() = profile

    override suspend fun activeCredentials(): BackendCredentials {
        beforeCredentialsRead()
        return credentials
    }

    override fun isBackendReady(): Boolean = throw UnsupportedOperationException()

    override fun observeBackendReady(): StateFlow<Boolean> = throw UnsupportedOperationException()

    override fun observeCredentialState(): StateFlow<CredentialState> = throw UnsupportedOperationException()

    override suspend fun updateBackend(
        profile: BackendProfile,
        credentials: BackendCredentials,
    ) = throw UnsupportedOperationException()

    override suspend fun clearCredentials() = throw UnsupportedOperationException()
}
