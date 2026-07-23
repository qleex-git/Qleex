package com.qleex.masters.dto

import com.qleex.masters.enums.MasterCredentialKind
import jakarta.validation.constraints.Max
import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/**
 * Metadata-only edit of an existing credential — image/url are immutable (delete
 * + re-add to change the file, same as portfolio). All fields required so a PUT
 * fully replaces the editable metadata.
 */
data class UpdateMasterCredentialDto(
    @field:NotBlank @field:Size(max = 200) val title: String,
    val kind: MasterCredentialKind,
    @field:Size(max = 200) val issuer: String? = null,
    @field:Min(1950) @field:Max(2100) val issuedYear: Int? = null,
)
