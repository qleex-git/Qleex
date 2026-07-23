package com.qleex.clientnotes.dto

import com.qleex.clientnotes.entity.ClientBlock
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class BlockedClientDto(
    val clientId: UUID,
    val reason: String?,
    val blockedAt: Instant,
) {
    companion object {
        fun from(b: ClientBlock) = BlockedClientDto(
            clientId = b.client.id!!,
            reason = b.reason,
            blockedAt = b.createdAt,
        )
    }
}

data class BlockClientDto(
    @field:Size(max = 500) val reason: String? = null,
)
