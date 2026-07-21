package com.qleex.integration

import com.qleex.auth.AccountContext
import com.qleex.common.exception.BusinessRuleException
import com.qleex.masters.dto.ScheduleSlotDto
import com.qleex.masters.dto.UpsertMasterProfileDto
import com.qleex.masters.dto.UpsertScheduleDto
import com.qleex.masters.enums.DayOfWeek
import com.qleex.masters.repository.MasterScheduleRepository
import com.qleex.salons.SalonMasterService
import com.qleex.salons.dto.CreateSalonMasterDto
import com.qleex.salons.dto.SalonMasterScheduleDto
import com.qleex.salons.entity.Salon
import com.qleex.salons.repository.SalonRepository
import com.qleex.users.entity.User
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import java.time.LocalTime

/**
 * `PUT /app/masters/me/schedule` (and its salon-master twin) is a REPLACE of the whole
 * week. Several windows on one weekday are legal — that is a split day — but genuinely
 * overlapping windows are not, and until this test the ONLY thing rejecting them was
 * `validateWeeklySchedule` in the web client.
 *
 * Runs against real PostgreSQL so it also proves the reject happens BEFORE the
 * delete-then-insert replace touches the stored rows.
 */
class WeeklyScheduleOverlapIntegrationTest : AbstractIntegrationTest() {

    @Autowired lateinit var masterScheduleRepository: MasterScheduleRepository

    @Autowired lateinit var salonRepository: SalonRepository

    @Autowired lateinit var salonMasterService: SalonMasterService

    private lateinit var masterUser: User

    @BeforeEach
    fun setUp() {
        masterUser = userRepository.save(User(role = Role.MASTER, accountContext = AccountContext.MASTER))
        masterProfileService.createProfile(
            masterUser,
            UpsertMasterProfileDto(displayName = "Test Master", city = "Moscow", timezone = "Europe/Moscow"),
        )
    }

    private fun slot(day: DayOfWeek, from: String, to: String) =
        ScheduleSlotDto(day, LocalTime.parse(from), LocalTime.parse(to))

    @Test
    fun `a split day with a lunch gap is accepted and stored as two rows`() {
        val saved = masterScheduleCommandService.replaceSchedule(
            masterUser,
            UpsertScheduleDto(
                listOf(
                    slot(DayOfWeek.WEDNESDAY, "09:00", "13:00"),
                    slot(DayOfWeek.WEDNESDAY, "14:00", "18:00"),
                ),
            ),
        )
        assertEquals(2, saved.size)
    }

    @Test
    fun `touching windows are accepted (zero-gap split day)`() {
        val saved = masterScheduleCommandService.replaceSchedule(
            masterUser,
            UpsertScheduleDto(
                listOf(
                    slot(DayOfWeek.WEDNESDAY, "13:00", "14:00"),
                    slot(DayOfWeek.WEDNESDAY, "14:00", "15:00"),
                ),
            ),
        )
        assertEquals(2, saved.size)
    }

    @Test
    fun `overlapping windows are rejected and the previously stored week survives`() {
        val profileId = masterProfileRepository.findByUserId(masterUser.id!!)!!.id!!
        masterScheduleCommandService.replaceSchedule(
            masterUser,
            UpsertScheduleDto(listOf(slot(DayOfWeek.MONDAY, "09:00", "18:00"))),
        )

        val ex = assertThrows<BusinessRuleException> {
            masterScheduleCommandService.replaceSchedule(
                masterUser,
                UpsertScheduleDto(
                    listOf(
                        slot(DayOfWeek.WEDNESDAY, "13:00", "15:00"),
                        slot(DayOfWeek.WEDNESDAY, "14:00", "16:00"),
                    ),
                ),
            )
        }
        assertEquals(
            "Рабочие окна в один день пересекаются (среда): 13:00–15:00 и 14:00–16:00",
            ex.message,
        )

        // The replace must not have partially applied: Monday is still there, Wednesday absent.
        val stored = masterScheduleRepository.findAllByMasterId(profileId)
        assertEquals(1, stored.size)
        assertEquals(DayOfWeek.MONDAY, stored.first().dayOfWeek)
    }

    @Test
    fun `the salon-master schedule replace rejects overlaps too`() {
        salonRepository.saveAndFlush(Salon(name = "Салон", owner = masterUser, city = "Moscow"))
        val salonMaster = salonMasterService.createMaster(masterUser, CreateSalonMasterDto(displayName = "Мастер"))

        val ex = assertThrows<BusinessRuleException> {
            salonMasterService.replaceSchedule(
                masterUser,
                salonMaster.id,
                listOf(
                    SalonMasterScheduleDto(DayOfWeek.TUESDAY, LocalTime.of(9, 0), LocalTime.of(14, 0)),
                    SalonMasterScheduleDto(DayOfWeek.TUESDAY, LocalTime.of(13, 0), LocalTime.of(18, 0)),
                ),
            )
        }
        assertEquals(
            "Рабочие окна в один день пересекаются (вторник): 09:00–14:00 и 13:00–18:00",
            ex.message,
        )
    }
}
