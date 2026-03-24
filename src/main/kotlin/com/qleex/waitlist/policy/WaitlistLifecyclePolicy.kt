package com.qleex.waitlist.policy

import com.qleex.waitlist.enums.WaitlistEntryStatus
import com.qleex.waitlist.enums.WaitlistEntryStatus.ACTIVE
import com.qleex.waitlist.enums.WaitlistEntryStatus.BOOKED
import com.qleex.waitlist.enums.WaitlistEntryStatus.CANCELLED
import com.qleex.waitlist.enums.WaitlistEntryStatus.EXPIRED
import com.qleex.waitlist.enums.WaitlistEntryStatus.OFFERED

class WaitlistLifecyclePolicy {

    private val allowedTransitions: Map<WaitlistEntryStatus, Set<WaitlistEntryStatus>> = mapOf(
        ACTIVE to setOf(OFFERED, BOOKED, CANCELLED, EXPIRED),
        OFFERED to setOf(BOOKED, CANCELLED, EXPIRED),
    )

    private val terminalStatuses = setOf(BOOKED, CANCELLED, EXPIRED)

    fun validateTransition(from: WaitlistEntryStatus, to: WaitlistEntryStatus): WaitlistTransitionResult {
        if (from == to) return WaitlistTransitionResult.AlreadyInState
        val allowed = allowedTransitions[from] ?: return WaitlistTransitionResult.Rejected("No transitions allowed from $from (terminal state)")
        return if (to in allowed) WaitlistTransitionResult.Allowed
        else WaitlistTransitionResult.Rejected("Transition from $from to $to is not allowed")
    }

    fun isTerminal(status: WaitlistEntryStatus): Boolean = status in terminalStatuses

    fun canOffer(status: WaitlistEntryStatus): Boolean = status == ACTIVE

    fun canCancel(status: WaitlistEntryStatus): Boolean = status == ACTIVE || status == OFFERED
}

sealed class WaitlistTransitionResult {
    data object Allowed : WaitlistTransitionResult()
    data object AlreadyInState : WaitlistTransitionResult()
    data class Rejected(val reason: String) : WaitlistTransitionResult()
}
