package com.qleex.salons.dto

import com.qleex.bookings.enums.SlotType
import com.qleex.common.validation.ValidSlotStep
import jakarta.validation.constraints.NotNull

/**
 * Request body for the targeted «сетка записи» update of ONE salon master
 * (PUT /app/salons/me/salon-masters/{id}/slot-step). Salon counterpart of
 * [com.qleex.masters.dto.SetSlotStepDto], modelled on the neighbouring
 * [SetBufferDto] endpoint — salon masters are edited one setting at a time from
 * the team page, never through a full-replace PUT.
 *
 * [slotStepMinutes] is REQUIRED (the endpoint exists precisely to set it; a
 * missing value is a client bug, not "leave as is"). It is nullable only so that
 * absence surfaces as a 400 VALIDATION_ERROR instead of an opaque Jackson failure.
 *
 * [slotType] is OPTIONAL and preserve-on-omit, which is what keeps the body
 * backward compatible: `{"slotStepMinutes":30}` — the shape shipped before the
 * type existed — still validates and leaves the type untouched.
 */
data class SetSalonMasterSlotStepDto(
    @field:NotNull(message = "Шаг записи обязателен")
    @field:ValidSlotStep
    val slotStepMinutes: Int?,
    val slotType: SlotType? = null,
)
