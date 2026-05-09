package com.qleex.legal.dto

import com.qleex.legal.entity.UserLegalAcceptance
import com.qleex.legal.enums.LegalDocumentType
import java.time.Instant
import java.util.UUID

data class UserLegalAcceptanceDto(
    val id: UUID,
    val documentId: UUID,
    val documentType: LegalDocumentType,
    val documentVersion: Int,
    val acceptedAt: Instant,
    val withdrawnAt: Instant?,
) {
    companion object {
        fun from(entity: UserLegalAcceptance, type: LegalDocumentType): UserLegalAcceptanceDto =
            UserLegalAcceptanceDto(
                id = requireNotNull(entity.id) { "Acceptance must be persisted before mapping to DTO" },
                documentId = entity.documentId,
                documentType = type,
                documentVersion = entity.documentVersion,
                acceptedAt = entity.acceptedAt,
                withdrawnAt = entity.withdrawnAt,
            )
    }
}
