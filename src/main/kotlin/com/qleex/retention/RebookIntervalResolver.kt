package com.qleex.retention

/**
 * The single, named place where "how many days until this client is due back?" is decided.
 *
 * PRECEDENCE (documented contract — do not inline this as a `?:` chain):
 *
 *  1. **OBSERVED** — the client's own average gap between completed visits with this
 *     master ([com.qleex.clientnotes.ClientCrmAssembler.computeInterval], needs >= 2 visits).
 *     Real behaviour always beats a declared default.
 *  2. **SERVICE_CADENCE** — the master's declared
 *     [com.qleex.masters.entity.MasterService.rebookIntervalDays] for the last booked
 *     service. This is what unlocks first-time clients, who have no observed interval
 *     at all and therefore previously had no predicted next visit.
 *  3. **null** — neither exists. Callers must behave exactly as they did before this
 *     resolver existed (i.e. skip with INSUFFICIENT_HISTORY).
 *
 * Non-positive values on either input are treated as absent: an interval of 0 or fewer
 * days cannot produce a meaningful prediction, and silently using it would fabricate
 * an "overdue" client.
 *
 * Resolving an interval does NOT grant a send. Quiet hours, the overdue threshold, the
 * cooldown pre-filter and the per-client daily cap are all applied downstream and apply
 * identically no matter which source won here.
 */
object RebookIntervalResolver {

    enum class IntervalSource {
        /** Derived from the client's own completed-visit history. */
        OBSERVED,

        /** Declared by the master on the service. */
        SERVICE_CADENCE,
    }

    data class ResolvedInterval(val days: Int, val source: IntervalSource)

    fun resolve(observedIntervalDays: Int?, serviceCadenceDays: Int?): ResolvedInterval? {
        observedIntervalDays?.takeIf { it > 0 }?.let {
            return ResolvedInterval(it, IntervalSource.OBSERVED)
        }
        serviceCadenceDays?.takeIf { it > 0 }?.let {
            return ResolvedInterval(it, IntervalSource.SERVICE_CADENCE)
        }
        return null
    }
}
