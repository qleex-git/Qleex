package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.location.GeoFieldValidator
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.users.dto.SavedAddressDto
import com.qleex.users.dto.UpsertSavedAddressDto
import com.qleex.users.entity.User
import com.qleex.users.entity.UserSavedAddress
import com.qleex.users.enums.SavedAddressLabel
import com.qleex.users.repository.UserSavedAddressRepository
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

/**
 * Per-client saved addresses (Home / Work / Other).
 *
 * Privacy: every query is keyed on `user.id`. The service never accepts a
 * userId from input — always takes the authenticated `User` object from
 * the controller, so cross-tenant reads are impossible.
 *
 * Consent: 152-ФЗ — client must have consented to personal-data processing
 * before saving. Consent checked upstream in the auth flow; deletion of
 * the user cascades to saved addresses via ON DELETE CASCADE.
 */
@Service
@Transactional(readOnly = true)
class UserSavedAddressService(
    private val repository: UserSavedAddressRepository,
    private val bookingRepository: BookingRepository,
    private val auditService: AuditService,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    fun list(user: User): List<SavedAddressDto> =
        repository.findAllByUserIdOrderByCreatedAtDesc(user.id!!).map(SavedAddressDto::from)

    @Transactional
    fun create(user: User, dto: UpsertSavedAddressDto): SavedAddressDto {
        validate(dto)
        val entity = UserSavedAddress(
            user = user,
            label = dto.label,
            title = dto.title,
            address = dto.address,
            shortAddress = dto.shortAddress,
            latitude = dto.latitude,
            longitude = dto.longitude,
            precisionLevel = dto.precisionLevel ?: PrecisionLevel.EXACT,
            geoSource = dto.geoSource ?: GeoSource.MANUAL,
            accessNotes = dto.accessNotes?.takeIf { it.isNotEmpty() },
            landmark = dto.landmark,
            fiasId = dto.fiasId,
            kladrId = dto.kladrId,
            confidence = dto.confidence,
        )
        val saved = try {
            repository.save(entity)
        } catch (_: DataIntegrityViolationException) {
            // HOME/WORK uniqueness violated — surface the existing row so UI
            // can switch to "update" instead of throwing a dup-key 500.
            throw BusinessRuleException(
                "Адрес с меткой ${dto.label.name} уже существует. Обновите его вместо создания нового.",
            )
        }
        auditService.log(
            action = "SAVED_ADDRESS_CREATED",
            actorId = user.id,
            entityType = "SAVED_ADDRESS",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("label" to dto.label.name)),
        )
        return SavedAddressDto.from(saved)
    }

    @Transactional
    fun update(user: User, id: UUID, dto: UpsertSavedAddressDto): SavedAddressDto {
        validate(dto)
        val entity = repository.findByIdAndUserId(id, user.id!!)
            ?: throw NotFoundException("Сохранённый адрес не найден")
        if (entity.label != dto.label) {
            throw BusinessRuleException("Метку адреса нельзя поменять после создания")
        }
        entity.title = dto.title
        entity.address = dto.address
        entity.shortAddress = dto.shortAddress
        entity.latitude = dto.latitude
        entity.longitude = dto.longitude
        entity.precisionLevel = dto.precisionLevel ?: entity.precisionLevel
        entity.geoSource = dto.geoSource ?: GeoSource.MANUAL
        entity.accessNotes = dto.accessNotes?.takeIf { it.isNotEmpty() }
        dto.landmark?.let { entity.landmark = it }
        // Saved address = the row itself; the write replaces it wholesale, so assign
        // directly (null clears) — matches shortAddress above.
        entity.fiasId = dto.fiasId
        entity.kladrId = dto.kladrId
        dto.confidence?.let { entity.confidence = it }
        entity.updatedAt = Instant.now(clock)
        return SavedAddressDto.from(entity)
    }

    @Transactional
    fun delete(user: User, id: UUID) {
        val entity = repository.findByIdAndUserId(id, user.id!!)
            ?: throw NotFoundException("Сохранённый адрес не найден")
        repository.delete(entity)
        auditService.log(
            action = "SAVED_ADDRESS_DELETED",
            actorId = user.id,
            entityType = "SAVED_ADDRESS",
            entityId = id.toString(),
            metadata = objectMapper.writeValueAsString(mapOf("label" to entity.label.name)),
        )
    }

    /**
     * Re-bookable place: after a visit completes, let the client save the
     * master's studio / salon as one of their OTHER addresses. The copy
     * flows from the booking's `master` (entity), so the address that
     * was revealed through the status gate becomes a durable bookmark
     * only the client sees.
     *
     * Requires:
     *   * booking exists and is owned by the caller
     *   * booking status is COMPLETED (the gate that already revealed
     *     the address — we don't re-reveal it here)
     *   * master has coordinates (otherwise there's nothing to save)
     *
     * Returns the new DTO. HOME/WORK uniqueness does not apply — all
     * studios saved this way get label=OTHER with a generated title.
     */
    @Transactional
    fun saveFromBooking(user: User, bookingId: UUID): SavedAddressDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Бронирование не найдено") }

        // Ownership: only the client who booked can save the studio as
        // their place. Cross-user reads are blocked here AND by the
        // repository queries above.
        if (booking.client.id != user.id) {
            throw NotFoundException("Бронирование не найдено")
        }
        if (booking.status != BookingStatus.COMPLETED) {
            throw BusinessRuleException(
                "Сохранить студию можно только после завершённого визита",
            )
        }

        val master = booking.master
        val lat = master.latitude
        val lng = master.longitude
        if (lat == null || lng == null || master.address.isNullOrBlank()) {
            throw BusinessRuleException("У мастера ещё не заполнен адрес")
        }

        // Pre-flight validation — surfaces the same nice IllegalArgumentException
        // message the user sees on manual upsert, instead of a DataIntegrity
        // violation from the CHECK(confidence IS NULL OR 0..1) constraint.
        // Master data is assumed clean (Phase 5 migrations enforce pair +
        // range) but we belt-and-suspender in case admin override set a
        // weird value.
        GeoFieldValidator.validate(
            address = master.address,
            latitude = lat,
            longitude = lng,
            accessNotes = master.accessNotes,
            confidence = master.confidence,
        )

        val title = "Студия ${master.displayName}"
        val entity = UserSavedAddress(
            user = user,
            label = SavedAddressLabel.OTHER,
            title = title,
            address = master.address!!,
            shortAddress = master.shortAddress,
            latitude = lat,
            longitude = lng,
            precisionLevel = PrecisionLevel.EXACT,
            geoSource = GeoSource.IMPORT, // copy from master profile
            accessNotes = master.accessNotes,
            landmark = master.landmark,
            confidence = master.confidence,
        )
        val saved = repository.save(entity)
        auditService.log(
            action = "SAVED_ADDRESS_CREATED_FROM_BOOKING",
            actorId = user.id,
            entityType = "SAVED_ADDRESS",
            entityId = saved.id.toString(),
            metadata = objectMapper.writeValueAsString(
                mapOf("bookingId" to bookingId.toString(), "masterId" to master.id.toString()),
            ),
        )
        return SavedAddressDto.from(saved)
    }

    private fun validate(dto: UpsertSavedAddressDto) {
        require(dto.latitude in -90.0..90.0) { "latitude должна быть от -90 до 90" }
        require(dto.longitude in -180.0..180.0) { "longitude должна быть от -180 до 180" }
        require(dto.address.isNotBlank()) { "address обязателен" }
        dto.accessNotes?.forEach { (k, v) ->
            val rendered = v?.toString().orEmpty()
            require(rendered.length <= 200) { "accessNotes.$k слишком длинное (макс. 200 символов)" }
        }
    }
}
