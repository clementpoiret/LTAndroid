package io.github.clementpoiret.ltandroid.transport

import io.github.clementpoiret.ltandroid.session.BackendProfile

private const val TRIP_THRESHOLD = 3
private val COOLDOWNS_MS = longArrayOf(30_000, 60_000, 120_000, 300_000, 900_000)

/**
 * Stops hammering an unreachable self-hosted server. Three consecutive failures open the circuit; once the cooldown has
 * elapsed a single probe decides whether it closes or opens again for longer. Premium Cloud calls are never tracked.
 *
 * Any answer that proves the server reachable, including HTTP errors such as 401 or 500, clears the failure count and
 * closes a half-open circuit.
 *
 * [clock] returns monotonic milliseconds.
 */
class TransportCircuitBreaker(
    private val clock: () -> Long,
) {
    /**
     * Admission of one call, whose outcome must be recorded exactly once. It is only honoured while it is still the
     * [current] one, so calls that were already in flight when the circuit opened or was reset cannot affect it.
     */
    internal class Permit

    private var current = Permit()
    private var trackedProfile: BackendProfile? = null
    private var consecutiveFailures = 0
    private var retryAtMs: Long? = null
    private var probeInFlight = false

    /** Forgets all failures, for when the network changed or the user explicitly asked to retry. */
    @Synchronized
    fun reset() {
        close()
        current = Permit()
    }

    /** Returns null when the call must not be made. */
    @Synchronized
    internal fun tryAcquire(profile: BackendProfile): Permit? {
        if (profile == BackendProfile.PremiumCloud) return Permit()
        if (profile != trackedProfile) {
            reset()
            trackedProfile = profile
        }
        val retryAt = retryAtMs ?: return current
        if (probeInFlight || clock() < retryAt) return null
        probeInFlight = true
        return current
    }

    @Synchronized
    internal fun recordReachable(permit: Permit) {
        if (permit === current) close()
    }

    @Synchronized
    internal fun recordUnreachable(permit: Permit) {
        if (permit !== current) return
        consecutiveFailures++
        if (consecutiveFailures < TRIP_THRESHOLD) return
        val cooldownIndex = (consecutiveFailures - TRIP_THRESHOLD).coerceAtMost(COOLDOWNS_MS.lastIndex)
        retryAtMs = clock() + COOLDOWNS_MS[cooldownIndex]
        probeInFlight = false
        current = Permit()
    }

    /** The call ended without telling anything about the server, so another call may probe instead. */
    @Synchronized
    internal fun recordAbandoned(permit: Permit) {
        if (permit === current) probeInFlight = false
    }

    private fun close() {
        consecutiveFailures = 0
        retryAtMs = null
        probeInFlight = false
    }
}
