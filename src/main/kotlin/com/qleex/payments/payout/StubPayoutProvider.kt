package com.qleex.payments.payout

import org.slf4j.LoggerFactory
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

enum class StubPayoutMode {
    IMMEDIATE_SUCCESS,
    DELAYED_PROCESSING,
    ALWAYS_FAIL,
}

class StubPayoutProvider(
    private val mode: StubPayoutMode = StubPayoutMode.IMMEDIATE_SUCCESS,
) : PayoutProviderPort {

    private val log = LoggerFactory.getLogger(javaClass)

    /** Tracks poll count per operation for DELAYED_PROCESSING mode. */
    private val pollCounts = ConcurrentHashMap<String, Int>()

    override fun submitPayout(request: SubmitPayoutRequest): SubmitPayoutResponse {
        val payoutId = "stub_${UUID.randomUUID()}"
        log.info("[STUB] submitPayout operationKey={}, amount={}, mode={}", request.operationKey, request.amountKopecks, mode)

        return when (mode) {
            StubPayoutMode.IMMEDIATE_SUCCESS -> SubmitPayoutResponse(
                providerPayoutId = payoutId,
                status = ProviderPayoutStatus.SUCCEEDED,
            )
            StubPayoutMode.DELAYED_PROCESSING -> SubmitPayoutResponse(
                providerPayoutId = payoutId,
                status = ProviderPayoutStatus.PROCESSING,
            )
            StubPayoutMode.ALWAYS_FAIL -> SubmitPayoutResponse(
                providerPayoutId = payoutId,
                status = ProviderPayoutStatus.FAILED,
            )
        }
    }

    override fun getOperationStatus(operationId: String): ProviderPayoutStatusResponse {
        log.info("[STUB] getOperationStatus operationId={}, mode={}", operationId, mode)

        return when (mode) {
            StubPayoutMode.IMMEDIATE_SUCCESS -> ProviderPayoutStatusResponse(
                status = ProviderPayoutStatus.SUCCEEDED,
            )
            StubPayoutMode.DELAYED_PROCESSING -> {
                val count = pollCounts.merge(operationId, 1) { old, _ -> old + 1 } ?: 1
                if (count >= 2) {
                    ProviderPayoutStatusResponse(status = ProviderPayoutStatus.SUCCEEDED)
                } else {
                    ProviderPayoutStatusResponse(status = ProviderPayoutStatus.PROCESSING)
                }
            }
            StubPayoutMode.ALWAYS_FAIL -> ProviderPayoutStatusResponse(
                status = ProviderPayoutStatus.FAILED,
                errorMessage = "Stub provider configured to always fail",
            )
        }
    }
}
