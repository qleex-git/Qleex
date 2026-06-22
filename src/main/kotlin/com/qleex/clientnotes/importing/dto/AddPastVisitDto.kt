package com.qleex.clientnotes.importing.dto

import jakarta.validation.constraints.Min
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.NotNull
import jakarta.validation.constraints.PastOrPresent
import jakarta.validation.constraints.Size
import java.time.Instant

/**
 * T1.2 — a master manually records a client's PAST visit (digitizing a paper book) → an
 * `imported_visit(source=MANUAL)`. `price` is rubles (converted to kopecks on save, per the DTO
 * money convention). The visit cannot be in the future.
 */
data class AddPastVisitDto(
    @field:NotBlank @field:Size(max = 200) val serviceName: String,
    @field:NotNull @field:PastOrPresent val startsAt: Instant,
    @field:NotNull @field:Min(0) val price: Int = 0,
)
