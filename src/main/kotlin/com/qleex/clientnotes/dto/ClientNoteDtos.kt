package com.qleex.clientnotes.dto

import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import java.time.Instant
import java.util.UUID

data class ClientNoteDto(
    val clientId: UUID,
    val note: String,
    val alert: String?,
    val tags: List<TagDto>,
    val updatedAt: Instant,
)

data class UpsertClientNoteDto(
    @field:Size(max = 2000) val note: String?,
    @field:Size(max = 500) val alert: String?,
)

data class TagDto(
    val id: UUID,
    val name: String,
    val color: String?,
)

data class CreateTagDto(
    @field:NotBlank @field:Size(max = 30) val name: String,
    val color: String? = null,
)

data class UpdateTagDto(
    @field:Size(max = 30) val name: String? = null,
    val color: String? = null,
)

data class UpdateBookingNoteDto(
    @field:Size(max = 500) val note: String?,
)
