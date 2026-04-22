package com.qleex.users

import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.masters.enums.GeoSource
import com.qleex.masters.enums.PrecisionLevel
import com.qleex.testUser
import com.qleex.users.dto.UpsertSavedAddressDto
import com.qleex.users.entity.UserSavedAddress
import com.qleex.users.enums.SavedAddressLabel
import com.qleex.users.repository.UserSavedAddressRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.springframework.dao.DataIntegrityViolationException
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@ExtendWith(MockitoExtension::class)
class UserSavedAddressServiceTest {

    @Mock lateinit var repository: UserSavedAddressRepository

    @Mock lateinit var bookingRepository: com.qleex.bookings.repository.BookingRepository

    @Mock lateinit var auditService: AuditService

    private val objectMapper = ObjectMapper()
    private val clock = Clock.fixed(Instant.parse("2026-04-18T10:00:00Z"), ZoneOffset.UTC)

    private lateinit var service: UserSavedAddressService

    private val owner = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000001"))
    private val otherUser = testUser(id = UUID.fromString("00000000-0000-0000-0000-000000000002"))

    @BeforeEach
    fun setUp() {
        service = UserSavedAddressService(repository, bookingRepository, auditService, objectMapper, clock)
    }

    private fun validDto(
        label: SavedAddressLabel = SavedAddressLabel.HOME,
        address: String = "Москва, Тверская 7",
        latitude: Double = 55.765,
        longitude: Double = 37.605,
    ) = UpsertSavedAddressDto(
        label = label,
        title = "Дом",
        address = address,
        shortAddress = "Тверская 7",
        latitude = latitude,
        longitude = longitude,
        precisionLevel = PrecisionLevel.EXACT,
        geoSource = GeoSource.GEOCODER,
        accessNotes = mapOf("entrance" to "3", "floor" to 5),
    )

    private fun entityFromDto(dto: UpsertSavedAddressDto, id: UUID = UUID.randomUUID()) =
        UserSavedAddress(
            user = owner,
            label = dto.label,
            title = dto.title,
            address = dto.address,
            shortAddress = dto.shortAddress,
            latitude = dto.latitude,
            longitude = dto.longitude,
            precisionLevel = dto.precisionLevel ?: PrecisionLevel.EXACT,
            geoSource = dto.geoSource,
            accessNotes = dto.accessNotes,
        ).apply {
            val field = UserSavedAddress::class.java.getDeclaredField("id")
            field.isAccessible = true
            field.set(this, id)
        }

    @Test
    fun `create persists and returns dto`() {
        val dto = validDto()
        doAnswer { inv ->
            (inv.arguments[0] as UserSavedAddress).also { ent ->
                val field = UserSavedAddress::class.java.getDeclaredField("id")
                field.isAccessible = true
                field.set(ent, UUID.randomUUID())
            }
        }.whenever(repository).save(any())

        val result = service.create(owner, dto)

        assertEquals(SavedAddressLabel.HOME, result.label)
        assertEquals("Москва, Тверская 7", result.address)
        assertEquals(55.765, result.latitude)
        assertEquals(37.605, result.longitude)
        verify(auditService).log(
            action = eq("SAVED_ADDRESS_CREATED"),
            actorId = eq(owner.id),
            entityType = eq("SAVED_ADDRESS"),
            entityId = any(),
            metadata = any(),
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `create surfaces duplicate HOME as BusinessRuleException`() {
        val dto = validDto(label = SavedAddressLabel.HOME)
        doThrow(DataIntegrityViolationException("unique violation"))
            .whenever(repository).save(any())

        val ex = assertThrows<BusinessRuleException> { service.create(owner, dto) }
        assertNotNull(ex.message)
        // Error message includes the label so UI can offer an "update existing" action.
        assert(ex.message!!.contains("HOME"))
    }

    @Test
    fun `create rejects latitude out of range via service validate`() {
        val dto = validDto(latitude = 91.0)
        assertThrows<IllegalArgumentException> { service.create(owner, dto) }
    }

    @Test
    fun `create rejects longitude out of range`() {
        val dto = validDto(longitude = -181.0)
        assertThrows<IllegalArgumentException> { service.create(owner, dto) }
    }

    @Test
    fun `create rejects blank address`() {
        val dto = validDto().copy(address = "   ")
        assertThrows<IllegalArgumentException> { service.create(owner, dto) }
    }

    @Test
    fun `create rejects accessNotes value longer than 200 chars`() {
        val dto = validDto().copy(accessNotes = mapOf("comment" to "x".repeat(201)))
        assertThrows<IllegalArgumentException> { service.create(owner, dto) }
    }

    @Test
    fun `create tolerates numeric accessNotes values via toString`() {
        val dto = validDto().copy(accessNotes = mapOf("floor" to 5, "apartment" to 45))
        doAnswer { inv ->
            (inv.arguments[0] as UserSavedAddress).also { ent ->
                val field = UserSavedAddress::class.java.getDeclaredField("id")
                field.isAccessible = true
                field.set(ent, UUID.randomUUID())
            }
        }.whenever(repository).save(any())

        val result = service.create(owner, dto)

        assertEquals(5, result.accessNotes?.get("floor"))
        assertEquals(45, result.accessNotes?.get("apartment"))
    }

    @Test
    fun `update modifies existing row and bumps updatedAt`() {
        val existing = entityFromDto(validDto())
        whenever(repository.findByIdAndUserId(existing.id!!, owner.id!!))
            .thenReturn(existing)

        val dto = validDto().copy(address = "Москва, Арбат 10", latitude = 55.749, longitude = 37.593)
        val result = service.update(owner, existing.id!!, dto)

        assertEquals("Москва, Арбат 10", result.address)
        assertEquals(55.749, result.latitude)
        assertEquals(Instant.parse("2026-04-18T10:00:00Z"), existing.updatedAt)
    }

    @Test
    fun `update rejects changing label after creation`() {
        val existing = entityFromDto(validDto(label = SavedAddressLabel.HOME))
        whenever(repository.findByIdAndUserId(existing.id!!, owner.id!!))
            .thenReturn(existing)

        val dto = validDto(label = SavedAddressLabel.WORK)

        assertThrows<BusinessRuleException> { service.update(owner, existing.id!!, dto) }
    }

    @Test
    fun `update of another users address yields NotFoundException`() {
        val dto = validDto()
        val id = UUID.randomUUID()
        whenever(repository.findByIdAndUserId(id, otherUser.id!!))
            .thenReturn(null)

        assertThrows<NotFoundException> { service.update(otherUser, id, dto) }
    }

    @Test
    fun `delete removes owned row and audits`() {
        val existing = entityFromDto(validDto())
        whenever(repository.findByIdAndUserId(existing.id!!, owner.id!!))
            .thenReturn(existing)

        service.delete(owner, existing.id!!)

        verify(repository).delete(existing)
        verify(auditService).log(
            action = eq("SAVED_ADDRESS_DELETED"),
            actorId = eq(owner.id),
            entityType = eq("SAVED_ADDRESS"),
            entityId = eq(existing.id.toString()),
            metadata = any(),
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `delete of another users address yields NotFoundException`() {
        val id = UUID.randomUUID()
        whenever(repository.findByIdAndUserId(id, otherUser.id!!))
            .thenReturn(null)

        assertThrows<NotFoundException> { service.delete(otherUser, id) }
    }

    @Test
    fun `list returns addresses for the caller only`() {
        val home = entityFromDto(validDto(label = SavedAddressLabel.HOME))
        val work = entityFromDto(validDto(label = SavedAddressLabel.WORK, address = "Работа"))
        whenever(repository.findAllByUserIdOrderByCreatedAtDesc(owner.id!!))
            .thenReturn(listOf(home, work))

        val result = service.list(owner)

        assertEquals(2, result.size)
        assertEquals(SavedAddressLabel.HOME, result[0].label)
        assertEquals(SavedAddressLabel.WORK, result[1].label)
    }

    @Test
    fun `create with empty accessNotes map stores null to avoid JSONB noise`() {
        val dto = validDto().copy(accessNotes = emptyMap())
        doAnswer { inv ->
            (inv.arguments[0] as UserSavedAddress).also { ent ->
                val field = UserSavedAddress::class.java.getDeclaredField("id")
                field.isAccessible = true
                field.set(ent, UUID.randomUUID())
            }
        }.whenever(repository).save(any())

        val result = service.create(owner, dto)

        assertNull(result.accessNotes)
    }
}
