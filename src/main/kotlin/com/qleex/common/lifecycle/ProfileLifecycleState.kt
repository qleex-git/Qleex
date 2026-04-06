package com.qleex.common.lifecycle

import java.time.Instant

enum class ProfileLifecycleState {
    ACTIVE,
    DEACTIVATED,
    DELETION_PENDING,
    DELETION_FINALIZED,
    ;

    companion object {
        fun resolve(
            isActive: Boolean,
            deletionRequestedAt: Instant?,
            deletionFinalizedAt: Instant?,
        ): ProfileLifecycleState = when {
            deletionFinalizedAt != null -> DELETION_FINALIZED
            deletionRequestedAt != null -> DELETION_PENDING
            !isActive -> DEACTIVATED
            else -> ACTIVE
        }
    }
}
