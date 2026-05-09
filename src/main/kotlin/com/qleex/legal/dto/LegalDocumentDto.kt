package com.qleex.legal.dto

import com.qleex.legal.entity.LegalDocument
import com.qleex.legal.enums.LegalDocumentType
import java.time.Instant
import java.util.UUID

data class LegalDocumentDto(
    val id: UUID,
    val type: LegalDocumentType,
    val version: Int,
    val locale: String,
    val effectiveAt: Instant,
    val contentUrl: String,
    val contentHash: String,
) {
    companion object {
        fun from(entity: LegalDocument): LegalDocumentDto = LegalDocumentDto(
            id = requireNotNull(entity.id) { "LegalDocument must be persisted before mapping to DTO" },
            type = entity.type,
            version = entity.version,
            locale = entity.locale,
            effectiveAt = entity.effectiveAt,
            contentUrl = entity.contentUrl,
            contentHash = entity.contentHash,
        )
    }
}
