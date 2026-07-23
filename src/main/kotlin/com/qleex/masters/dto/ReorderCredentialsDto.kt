package com.qleex.masters.dto

import jakarta.validation.constraints.Size
import java.util.UUID

/**
 * Full ordered list of the master's credential ids — index in the list becomes
 * the new `sortOrder`. Mirrors [ReorderPortfolioDto]. Cap matches the 20-credential
 * limit (MasterCredentialService.addCredential).
 */
data class ReorderCredentialsDto(
    @field:Size(min = 1, max = 20) val credentialIds: List<UUID>,
)
