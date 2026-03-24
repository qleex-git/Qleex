package com.qleex.bookings.policy

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.enums.BookingStatus.CANCELLED
import com.qleex.bookings.enums.BookingStatus.CLIENT_ARRIVED
import com.qleex.bookings.enums.BookingStatus.COMPLETED
import com.qleex.bookings.enums.BookingStatus.CONFIRMED
import com.qleex.bookings.enums.BookingStatus.NO_SHOW
import com.qleex.bookings.enums.BookingStatus.PENDING
import org.springframework.stereotype.Component

/**
 * Pure domain rules for booking state transitions.
 * No I/O — unit-testable with no dependencies.
 */
@Component
class BookingLifecyclePolicy {

    private val allowedTransitions: Map<BookingStatus, Set<BookingStatus>> = mapOf(
        PENDING to setOf(CONFIRMED, CANCELLED),
        CONFIRMED to setOf(CLIENT_ARRIVED, COMPLETED, CANCELLED, NO_SHOW),
        CLIENT_ARRIVED to setOf(COMPLETED, NO_SHOW, CANCELLED),
    )

    private val terminalStatuses = setOf(COMPLETED, NO_SHOW, CANCELLED)

    fun validateTransition(from: BookingStatus, to: BookingStatus, actor: TransitionActor): TransitionResult {
        if (from == to) return TransitionResult.AlreadyInState

        if (isTerminal(from)) {
            return TransitionResult.Rejected("Status $from is terminal, no further transitions allowed")
        }

        val allowed = allowedTransitions[from] ?: emptySet()
        if (to !in allowed) {
            return TransitionResult.Rejected("Transition from $from to $to is not allowed")
        }

        // Actor-specific rules
        return when (to) {
            CONFIRMED -> when (actor) {
                TransitionActor.MASTER, TransitionActor.SYSTEM -> TransitionResult.Allowed
                else -> TransitionResult.Rejected("Only MASTER or SYSTEM can confirm bookings")
            }
            CANCELLED -> TransitionResult.Allowed // CLIENT, MASTER, or SYSTEM can cancel
            CLIENT_ARRIVED -> when (actor) {
                TransitionActor.MASTER -> TransitionResult.Allowed
                else -> TransitionResult.Rejected("Only MASTER can mark client as arrived")
            }
            COMPLETED -> when (actor) {
                TransitionActor.MASTER, TransitionActor.SYSTEM -> TransitionResult.Allowed
                else -> TransitionResult.Rejected("Only MASTER or SYSTEM can complete bookings")
            }
            NO_SHOW -> when (actor) {
                TransitionActor.MASTER, TransitionActor.SYSTEM -> TransitionResult.Allowed
                else -> TransitionResult.Rejected("Only MASTER or SYSTEM can mark no-show")
            }
            else -> TransitionResult.Rejected("Unknown target status: $to")
        }
    }

    fun isTerminal(status: BookingStatus): Boolean = status in terminalStatuses

    fun canReschedule(status: BookingStatus, rescheduleCount: Int, maxReschedules: Int): Boolean =
        status in setOf(PENDING, CONFIRMED) && rescheduleCount < maxReschedules
}

enum class TransitionActor { CLIENT, MASTER, SYSTEM }

sealed class TransitionResult {
    data object Allowed : TransitionResult()
    data object AlreadyInState : TransitionResult()
    data class Rejected(val reason: String) : TransitionResult()
}
