package com.qleex.common.validation

import jakarta.validation.Constraint
import jakarta.validation.ConstraintValidator
import jakarta.validation.ConstraintValidatorContext
import jakarta.validation.Payload
import kotlin.reflect.KClass

/**
 * The six slot-step cadences a master may choose, in minutes. Single source of
 * truth for the API edge; mirrored by the DB CHECK
 * `master_profiles_slot_step_minutes_check` (V83) and by the default in
 * [com.qleex.bookings.SlotEngine.DEFAULT_SLOT_STEP_MINUTES].
 */
val ALLOWED_SLOT_STEP_MINUTES: Set<Int> = setOf(5, 10, 15, 20, 30, 60)

/**
 * «Шаг записи» must be one of the six offered cadences (5/10/15/20/30/60 minutes).
 * A plain @Min/@Max range would admit meaningless steps like 7 or 43, so the
 * allowed set is enumerated — the same set the DB CHECK
 * `master_profiles_slot_step_minutes_check` enforces.
 *
 * `null` is valid: the upsert DTO is preserve-on-omit (an omitted field must not
 * reset a master's configured step), exactly like minAdvanceMinutes/bufferMinutes.
 */
@Target(AnnotationTarget.FIELD)
@Retention(AnnotationRetention.RUNTIME)
@Constraint(validatedBy = [SlotStepValidator::class])
annotation class ValidSlotStep(
    val message: String = "Шаг записи должен быть одним из: 5, 10, 15, 20, 30, 60 минут",
    val groups: Array<KClass<*>> = [],
    val payload: Array<KClass<out Payload>> = [],
)

class SlotStepValidator : ConstraintValidator<ValidSlotStep, Int?> {
    override fun isValid(value: Int?, ctx: ConstraintValidatorContext): Boolean =
        value == null || value in ALLOWED_SLOT_STEP_MINUTES
}
