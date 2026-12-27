package io.github.clementpoiret.ltandroid.transport

import io.github.clementpoiret.ltandroid.session.AuthType
import io.github.clementpoiret.ltandroid.session.BackendProfile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.Callable
import java.util.concurrent.Executors

class TransportCircuitBreakerTest {
    private var nowMs = 1_000_000L
    private val breaker = TransportCircuitBreaker { nowMs }
    private val home = BackendProfile.SelfHosted("http://home.example", AuthType.NONE)
    private val work = BackendProfile.SelfHosted("https://work.example", AuthType.NONE)

    @Test
    fun `opens after three consecutive failures`() {
        fail(times = 2)
        assertNotNull(breaker.tryAcquire(home))

        fail(times = 1)

        assertNull(breaker.tryAcquire(home))
    }

    @Test
    fun `starts counting again after the server answered`() {
        fail(times = 2)
        breaker.recordReachable(acquire())

        fail(times = 2)

        assertNotNull(breaker.tryAcquire(home))
    }

    @Test
    fun `cools down longer after every failed probe up to fifteen minutes`() {
        fail(times = 3)

        for (cooldownMs in listOf(30_000L, 60_000L, 120_000L, 300_000L, 900_000L, 900_000L)) {
            nowMs += cooldownMs - 1
            assertNull(breaker.tryAcquire(home), "admitted a call before $cooldownMs ms")
            nowMs += 1
            fail(times = 1)
        }
    }

    @Test
    fun `closes after a successful probe and forgets earlier cooldowns`() {
        fail(times = 3)
        nowMs += 30_000
        fail(times = 1)
        nowMs += 60_000
        breaker.recordReachable(acquire())

        fail(times = 2)
        assertNotNull(breaker.tryAcquire(home))
        fail(times = 1)

        nowMs += 29_999
        assertNull(breaker.tryAcquire(home))
        nowMs += 1
        assertNotNull(breaker.tryAcquire(home))
    }

    @Test
    fun `admits a single probe when many calls race after the cooldown`() {
        fail(times = 3)
        nowMs += 30_000
        val executor = Executors.newFixedThreadPool(8)

        val permits = executor.invokeAll(List(64) { Callable { breaker.tryAcquire(home) } }).map { it.get() }

        executor.shutdown()
        assertEquals(1, permits.count { it != null })
    }

    @Test
    fun `lets another call probe when the previous probe was abandoned`() {
        fail(times = 3)
        nowMs += 30_000
        val abandoned = acquire()
        assertNull(breaker.tryAcquire(home))

        breaker.recordAbandoned(abandoned)

        assertNotNull(breaker.tryAcquire(home))
        assertNull(breaker.tryAcquire(home))
    }

    @Test
    fun `ignores calls that were already in flight when it opened`() {
        val slowFailure = acquire()
        val slowSuccess = acquire()
        val slowCancellation = acquire()
        fail(times = 3)

        breaker.recordUnreachable(slowFailure)
        breaker.recordReachable(slowSuccess)
        nowMs += 29_999
        assertNull(breaker.tryAcquire(home))

        nowMs += 1
        assertNotNull(breaker.tryAcquire(home))
        breaker.recordAbandoned(slowCancellation)
        assertNull(breaker.tryAcquire(home))
    }

    @Test
    fun `reset closes it at once and discards failures of calls still in flight`() {
        val slowFailure = acquire()
        fail(times = 3)

        breaker.reset()

        fail(times = 2)
        breaker.recordUnreachable(slowFailure)
        assertNotNull(breaker.tryAcquire(home))
    }

    @Test
    fun `does not carry failures over to another server`() {
        fail(times = 3)

        fail(times = 2, profile = work)

        assertNotNull(breaker.tryAcquire(work))
    }

    @Test
    fun `never blocks Premium Cloud nor lets it influence the self-hosted state`() {
        fail(times = 4, profile = BackendProfile.PremiumCloud)
        assertNotNull(breaker.tryAcquire(BackendProfile.PremiumCloud))

        fail(times = 3)
        breaker.recordReachable(acquire(BackendProfile.PremiumCloud))

        assertNull(breaker.tryAcquire(home))
    }

    private fun acquire(profile: BackendProfile = home) =
        checkNotNull(breaker.tryAcquire(profile)) { "the circuit is open" }

    private fun fail(
        times: Int,
        profile: BackendProfile = home,
    ) = repeat(times) { breaker.recordUnreachable(acquire(profile)) }
}
