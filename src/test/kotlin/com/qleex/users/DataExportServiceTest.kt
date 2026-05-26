package com.qleex.users

import com.qleex.audit.AuditEvent
import com.qleex.audit.AuditService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.common.response.ErrorCode
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterSchedule
import com.qleex.masters.entity.MasterService
import com.qleex.masters.enums.DayOfWeek
import com.qleex.notifications.entity.InboxNotification
import com.qleex.notifications.enums.NotificationType
import com.qleex.testUser
import com.qleex.users.dto.DataExportDto
import com.qleex.users.entity.User
import com.qleex.users.entity.UserAuthIdentity
import com.qleex.users.enums.AuthProvider
import com.qleex.users.enums.Role
import com.qleex.users.repository.UserRepository
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.data.domain.PageImpl
import org.springframework.data.domain.Pageable
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.io.ByteArrayInputStream
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.zip.ZipInputStream

@ExtendWith(MockitoExtension::class)
class DataExportServiceTest {

    @Mock lateinit var collector: DataExportCollector

    @Mock lateinit var userRepository: UserRepository

    @Mock lateinit var auditService: AuditService

    private lateinit var service: DataExportService
    private lateinit var assembler: DataExportAssembler
    private lateinit var serializer: DataExportSerializer

    private val userId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val objectMapper: ObjectMapper = JsonMapper.builder().findAndAddModules().build()
    private val fixedClock = java.time.Clock.fixed(java.time.Instant.parse("2026-01-15T10:00:00Z"), java.time.ZoneId.of("UTC"))

    @BeforeEach
    fun setUp() {
        assembler = DataExportAssembler()
        serializer = DataExportSerializer(objectMapper)
        service = DataExportService(collector, assembler, serializer, userRepository, auditService, objectMapper, fixedClock)
    }

    private fun clientUser(
        lastExportAt: Instant? = null,
    ): User = testUser(id = userId, role = Role.CLIENT).also {
        it.lastDataExportAt = lastExportAt
    }

    private fun masterUser(
        lastExportAt: Instant? = null,
    ): User = testUser(id = userId, role = Role.MASTER).also {
        it.lastDataExportAt = lastExportAt
    }

    private fun emptyRawData() = RawExportData(
        identities = emptyList(),
        clientBookings = emptyList(),
        clientReviews = emptyList(),
        favorites = emptyList(),
        favoritesMasterNames = emptyMap(),
        payments = emptyList(),
        tickets = emptyList(),
        ticketReplies = emptyMap(),
        notifications = PageImpl(emptyList()),
        notificationPreferences = emptyList(),
        auditEvents = PageImpl(emptyList()),
        masterProfile = null,
        masterServices = null,
        masterSchedules = null,
        masterScheduleExceptions = null,
        masterPortfolioPhotos = null,
        masterBookings = null,
        masterReviews = null,
        masterPayouts = null,
        bookingMasterNames = emptyMap(),
        bookingServiceTitles = emptyMap(),
        sessions = emptyList(),
        pendingPhoneChanges = emptyList(),
        pendingEmailChanges = emptyList(),
        // Stage 5
        notificationSettings = null,
        notificationCategoryOptOuts = emptyList(),
    )

    private fun testMasterProfile(): MasterProfile {
        val user = testUser(id = userId, role = Role.MASTER)
        return MasterProfile(
            user = user,
            displayName = "Test Master",
            city = "Москва",
        ).apply {
            val idField = MasterProfile::class.java.getDeclaredField("id")
            idField.isAccessible = true
            idField.set(this, masterId)
        }
    }

    @Test
    fun `export clientUser — valid ZIP containing export json with schemaVersion`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(collector.collect(user)).thenReturn(emptyRawData())

        val zip = service.export(user)

        assertTrue(zip.isNotEmpty())
        val dto = extractDtoFromZip(zip)
        // Stage 3 review C2 — bumped to 2 when pendingEmailChanges +
        // pendingPhoneChanges + sessions sections were added as required
        // fields. v1 → v2 is additive non-optional; consumers must gate.
        assertEquals(3, dto.schemaVersion)
        assertEquals("Qleex", dto.platform)
        assertNotNull(dto.exportedAt)
    }

    @Test
    fun `export masterUser — includes masterProfile, services, schedule`() {
        val user = masterUser()
        val profile = testMasterProfile()
        val svcId = UUID.randomUUID()
        val svc = MasterService(master = profile, name = "Маникюр", priceKopecks = 200000, durationMinutes = 60).apply {
            val f = MasterService::class.java.getDeclaredField("id")
            f.isAccessible = true
            f.set(this, svcId)
        }
        val schedule = MasterSchedule(master = profile, dayOfWeek = DayOfWeek.MONDAY, startTime = LocalTime.of(9, 0), endTime = LocalTime.of(18, 0))

        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(collector.collect(user)).thenReturn(
            emptyRawData().copy(
                masterProfile = profile,
                masterServices = listOf(svc),
                masterSchedules = listOf(schedule),
                masterScheduleExceptions = emptyList(),
                masterPortfolioPhotos = emptyList(),
                masterBookings = emptyList(),
                masterReviews = emptyList(),
                masterPayouts = emptyList(),
            ),
        )

        val zip = service.export(user)
        val dto = extractDtoFromZip(zip)

        assertNotNull(dto.masterProfile)
        assertEquals("Test Master", dto.masterProfile!!.displayName)
        assertEquals(1, dto.masterServices!!.size)
        assertEquals("Маникюр", dto.masterServices!![0].name)
        assertEquals(200000, dto.masterServices!![0].priceKopecks)
        assertEquals(1, dto.masterSchedule!!.size)
    }

    @Test
    fun `export rateLimited — throws BusinessRuleException with nextAvailableAt`() {
        val user = clientUser(lastExportAt = fixedClock.instant().minus(1, ChronoUnit.HOURS))
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)

        val ex = assertThrows<BusinessRuleException> { service.export(user) }
        assertEquals(ErrorCode.DATA_EXPORT_RATE_LIMITED, ex.errorCode)
        assertNotNull(ex.details)
        assertTrue(ex.details!!.containsKey("nextAvailableAt"))
    }

    @Test
    fun `export cooldownExpired — succeeds`() {
        val user = clientUser(lastExportAt = fixedClock.instant().minus(25, ChronoUnit.HOURS))
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(collector.collect(user)).thenReturn(emptyRawData())

        val zip = service.export(user)
        assertTrue(zip.isNotEmpty())
    }

    @Test
    fun `export firstExport — succeeds when lastDataExportAt null`() {
        val user = clientUser(lastExportAt = null)
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(collector.collect(user)).thenReturn(emptyRawData())

        val zip = service.export(user)
        assertTrue(zip.isNotEmpty())
    }

    @Test
    fun `reserveExportSlot updates lastDataExportAt`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(userRepository.save(any<User>())).thenAnswer { it.arguments[0] }

        service.reserveExportSlot(user)

        assertNotNull(user.lastDataExportAt)
        verify(userRepository).save(user)
    }

    @Test
    fun `reserveExportSlot throws NotFoundException when user not found`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(null)

        assertThrows<NotFoundException> { service.reserveExportSlot(user) }
    }

    @Test
    fun `export logs audit event`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(collector.collect(user)).thenReturn(emptyRawData())

        service.export(user)

        verify(auditService).log(
            action = eq("DATA_EXPORT_COMPLETED"),
            actorId = eq(userId),
            entityType = isNull(),
            entityId = isNull(),
            metadata = argThat { contains("sizeBytes") },
            ipAddress = isNull(),
            userAgent = isNull(),
            reason = isNull(),
            requestId = isNull(),
        )
    }

    @Test
    fun `export contains raw phone and email — no masking`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)

        val phoneIdentity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.PHONE,
            providerUserId = "+79991234567",
            verified = true,
        )
        val emailIdentity = UserAuthIdentity(
            user = user,
            provider = AuthProvider.EMAIL,
            providerUserId = "test@example.com",
            verified = true,
        )

        whenever(collector.collect(user)).thenReturn(
            emptyRawData().copy(identities = listOf(phoneIdentity, emailIdentity)),
        )

        val zip = service.export(user)
        val dto = extractDtoFromZip(zip)

        assertEquals(2, dto.authIdentities.size)
        assertEquals("+79991234567", dto.authIdentities[0].providerUserId)
        assertEquals("test@example.com", dto.authIdentities[1].providerUserId)
    }

    @Test
    fun `capped notifications include truncation metadata`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)

        val notifs = (1..5).map { i ->
            InboxNotification(
                user = user,
                type = NotificationType.BOOKING_CONFIRMED,
                title = "Title $i",
                body = "Body $i",
            )
        }
        val page = PageImpl(notifs, Pageable.ofSize(5), 15000)

        whenever(collector.collect(user)).thenReturn(
            emptyRawData().copy(notifications = page),
        )

        val zip = service.export(user)
        val dto = extractDtoFromZip(zip)

        assertEquals(15000, dto.notifications.total)
        assertEquals(5, dto.notifications.exported)
        assertTrue(dto.notifications.truncated)
    }

    @Test
    fun `capped audit includes truncation metadata`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)

        val events = (1..3).map {
            AuditEvent(actorId = userId, action = "TEST_ACTION")
        }
        val page = PageImpl(events, Pageable.ofSize(3), 20000)

        whenever(collector.collect(user)).thenReturn(
            emptyRawData().copy(auditEvents = page),
        )

        val zip = service.export(user)
        val dto = extractDtoFromZip(zip)

        assertEquals(20000, dto.auditLog.total)
        assertEquals(3, dto.auditLog.exported)
        assertTrue(dto.auditLog.truncated)
    }

    @Test
    fun `empty master section for client user — null fields`() {
        val user = clientUser()
        whenever(userRepository.findByIdForUpdate(userId)).thenReturn(user)
        whenever(collector.collect(user)).thenReturn(emptyRawData())

        val zip = service.export(user)
        val dto = extractDtoFromZip(zip)

        assertNull(dto.masterProfile)
        assertNull(dto.masterServices)
        assertNull(dto.masterSchedule)
        assertNull(dto.masterScheduleExceptions)
        assertNull(dto.masterPortfolioPhotos)
        assertNull(dto.masterBookings)
        assertNull(dto.reviewsReceived)
        assertNull(dto.payouts)
    }

    private fun extractDtoFromZip(zipBytes: ByteArray): DataExportDto {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            val entry = zis.nextEntry
            assertNotNull(entry)
            assertEquals("export.json", entry!!.name)
            val json = zis.readAllBytes()
            return objectMapper.readValue(json, DataExportDto::class.java)
        }
    }
}
