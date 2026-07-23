package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.bookings.RescheduleCommandService
import com.qleex.bookings.dto.RescheduleBookingDto
import com.qleex.bookings.repository.BookingRepository
import com.qleex.clientnotes.ClientBlockService
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.CreateMasterServiceDto
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.enums.MasterModerationStatus
import com.qleex.masters.enums.MasterProfileType
import com.qleex.salons.SalonBookingService
import com.qleex.salons.dto.CreateSalonBookingDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.entity.SalonMaster
import com.qleex.salons.entity.SalonMasterSchedule
import com.qleex.salons.entity.SalonMasterService
import com.qleex.salons.entity.SalonResource
import com.qleex.salons.entity.SalonService
import com.qleex.salons.repository.SalonMasterRepository
import com.qleex.salons.repository.SalonMasterScheduleRepository
import com.qleex.salons.repository.SalonMasterServiceRepository
import com.qleex.salons.repository.SalonRepository
import com.qleex.salons.repository.SalonResourceRepository
import com.qleex.salons.repository.SalonServiceRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

/**
 * Two reschedule-path guarantees for salon bookings, end-to-end against a real PostgreSQL.
 *
 *  1. Resource carry (F1, fix BE a4652c00) — reschedule = cancel + re-create; the successor
 *     MUST keep the salon RESOURCE (room/chair). Regression cover for the silent-drop bug where
 *     a rescheduled booking fell into «Без ресурса» and freed the room.
 *  2. Blacklist gate on reschedule (F2) — a blocked client cannot keep moving an existing
 *     booking with that master (blocking does not auto-cancel, mirroring PAUSED, but must stop
 *     them choosing new times). Only unit-level cover existed before.
 */
class SalonRescheduleResourceAndBlockIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var salonBookingService: SalonBookingService

    @Autowired lateinit var rescheduleCommandService: RescheduleCommandService

    @Autowired lateinit var clientBlockService: ClientBlockService

    @Autowired lateinit var salonRepository: SalonRepository

    @Autowired lateinit var salonMasterRepository: SalonMasterRepository

    @Autowired lateinit var salonServiceRepository: SalonServiceRepository

    @Autowired lateinit var salonMasterServiceRepository: SalonMasterServiceRepository

    @Autowired lateinit var salonMasterScheduleRepository: SalonMasterScheduleRepository

    @Autowired lateinit var salonResourceRepository: SalonResourceRepository

    @Autowired lateinit var bookingRepository: BookingRepository

    private val zone: ZoneId = ZoneId.of("Europe/Moscow")
    private val sunday: LocalDate = LocalDate.now(zone)
        .plusWeeks(2)
        .with(TemporalAdjusters.nextOrSame(java.time.DayOfWeek.SUNDAY))

    private lateinit var owner: User
    private lateinit var client: User
    private lateinit var salon: Salon
    private lateinit var salonMaster: SalonMaster
    private lateinit var salonServiceId: UUID
    private lateinit var room: SalonResource

    @BeforeEach
    fun setUp() {
        owner = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        client = userRepository.save(User(role = Role.CLIENT))

        masterProfileService.createProfile(
            owner,
            UpsertMasterProfileDto(displayName = "Salon Owner", city = "Moscow", timezone = zone.id),
        )
        val ownerService = masterServiceCrudService.addService(
            owner,
            CreateMasterServiceDto(title = "Стрижка", price = 3000, durationMinutes = 60),
        )
        masterScheduleCommandService.replaceSchedule(
            owner,
            UpsertScheduleDto(
                slots = listOf(
                    ScheduleSlotDto(
                        dayOfWeek = com.qleex.masters.enums.DayOfWeek.MONDAY,
                        startTime = LocalTime.of(9, 0),
                        endTime = LocalTime.of(18, 0),
                    ),
                ),
            ),
        )
        masterProfileRepository.findByUserId(owner.id!!)!!.apply {
            moderationStatus = MasterModerationStatus.APPROVED
            profileType = MasterProfileType.SALON_OWNER
            masterProfileRepository.saveAndFlush(this)
        }

        salon = salonRepository.saveAndFlush(Salon(name = "Тест-салон", owner = owner, city = "Moscow"))
        salonMaster = salonMasterRepository.saveAndFlush(SalonMaster(salon = salon, displayName = "Мастер"))
        salonMasterScheduleRepository.saveAndFlush(
            SalonMasterSchedule(
                salonMaster = salonMaster,
                dayOfWeek = com.qleex.masters.enums.DayOfWeek.SUNDAY,
                startTime = LocalTime.of(10, 0),
                endTime = LocalTime.of(18, 0),
            ),
        )
        room = salonResourceRepository.saveAndFlush(SalonResource(salon = salon, name = "Кабинет 1"))

        val catalogService = salonServiceRepository.saveAndFlush(
            SalonService(salon = salon, name = "Стрижка", priceKopecks = 300_000L, durationMinutes = 60),
        )
        salonServiceId = catalogService.id!!
        salonMasterServiceRepository.saveAndFlush(
            SalonMasterService(
                salonMaster = salonMaster,
                salonService = catalogService,
                masterService = masterServiceRepository.findById(ownerService.id).orElseThrow(),
            ),
        )
    }

    private fun bookAt(hour: Int) = salonBookingService.createSalonBooking(
        client,
        CreateSalonBookingDto(
            salonId = salon.id!!,
            salonMasterId = salonMaster.id!!,
            salonServiceId = salonServiceId,
            startsAt = sunday.atTime(hour, 0).atZone(zone).toInstant(),
        ),
    )

    @Test
    fun `rescheduling a booking keeps its salon resource on the successor`() {
        val booking = bookAt(11)
        salonBookingService.setBookingResource(owner, booking.id, room.id)

        val result = rescheduleCommandService.rescheduleBooking(
            client,
            booking.id,
            RescheduleBookingDto(startsAt = sunday.atTime(13, 0).atZone(zone).toInstant()),
        )

        val successor = bookingRepository.findById(result.newBooking.id).orElseThrow()
        assertNotNull(successor.salonResource, "rescheduled booking must retain its room")
        assertEquals(room.id, successor.salonResource?.id)
        assertEquals(salonMaster.id, successor.salonMaster?.id)
    }

    @Test
    fun `a blacklisted client cannot reschedule an existing booking with that master`() {
        val booking = bookAt(11)
        clientBlockService.block(owner, client.id!!, reason = "no-show")

        val ex = assertThrows<BusinessRuleException> {
            rescheduleCommandService.rescheduleBooking(
                client,
                booking.id,
                RescheduleBookingDto(startsAt = sunday.atTime(13, 0).atZone(zone).toInstant()),
            )
        }
        assertEquals("Запись к этому мастеру недоступна", ex.message)
    }
}
