package com.qleex.masters.dto

import com.qleex.bookings.enums.SlotType
import com.qleex.common.validation.ValidSlotStep
import jakarta.validation.constraints.NotNull

/**
 * Request body for the targeted «шаг записи» update (PUT /app/masters/me/slot-step).
 * Mirrors [SetBufferDto] / [SetMaxBookingsPerDayDto].
 *
 * The field is declared nullable ONLY so that a missing/explicit-null value is
 * reported as a field validation error (400 + VALIDATION_ERROR) instead of an
 * opaque Jackson deserialization failure. @NotNull makes it mandatory: unlike
 * [UpsertMasterProfileDto.slotStepMinutes], which is preserve-on-omit, this
 * endpoint is called precisely to SET the step, so "field absent" is a client
 * bug, not "leave as is". @ValidSlotStep stays null-permissive by design (it is
 * shared with the preserve-on-omit upsert DTO) — mandatoriness is expressed
 * here, at the use site, not baked into the reusable annotation.
 */
data class SetSlotStepDto(
    @field:NotNull(message = "Шаг записи обязателен")
    @field:ValidSlotStep
    val slotStepMinutes: Int?,
    /**
     * «Тип слотов» — OPTIONAL, preserve-on-omit. Carried by this endpoint rather
     * than a `/slot-type` sibling because step and type are one control group
     * («сетка записи»): they are read together, changed together on the schedule
     * page, and only make sense as a pair — a `/slot-type` call that could not see
     * the step would be the same partial-write trap the full-replace PUT was.
     *
     * Backward compatible: `{"slotStepMinutes":30}`, the body shipped before the
     * type existed, still validates and leaves the type untouched.
     */
    val slotType: SlotType? = null,
)
