package com.qleex.masters.dto

import com.qleex.masters.entity.MasterCredential
import java.util.UUID

data class MasterCredentialDto(
    val id: UUID,
    val title: String,
    val url: String,
    val kind: String,
    val issuer: String?,
    val issuedYear: Int?,
    val sortOrder: Int,
    val moderationStatus: String,
) {
    companion object {
        fun from(c: MasterCredential) = MasterCredentialDto(
            id = c.id!!,
            title = c.title,
            url = c.url,
            kind = c.kind.name,
            issuer = c.issuer,
            issuedYear = c.issuedYear,
            sortOrder = c.sortOrder,
            moderationStatus = c.moderationStatus.name,
        )
    }
}
