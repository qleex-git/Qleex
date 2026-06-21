package com.qleex.clientnotes.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size

/** T1.1 — add a phone to a STUB client to promote it (ClientContactService.addPhone). */
data class AddClientContactDto(
    @field:NotBlank @field:Size(max = 20) val phone: String,
)
