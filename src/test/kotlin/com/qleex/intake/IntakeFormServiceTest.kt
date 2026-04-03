package com.qleex.intake

import com.qleex.bookings.entity.Booking
import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.intake.dto.*
import com.qleex.intake.entity.IntakeForm
import com.qleex.intake.entity.IntakeResponse
import com.qleex.intake.model.IntakeQuestionType
import com.qleex.intake.repository.IntakeFormRepository
import com.qleex.intake.repository.IntakeResponseRepository
import com.qleex.masters.entity.MasterProfile
import com.qleex.masters.entity.MasterService
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.testUser
import com.qleex.users.enums.Role
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.*
import org.springframework.dao.DataIntegrityViolationException
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.*

@ExtendWith(MockitoExtension::class)
class IntakeFormServiceTest {

    @Mock lateinit var intakeFormRepository: IntakeFormRepository
    @Mock lateinit var intakeResponseRepository: IntakeResponseRepository
    @Mock lateinit var masterProfileRepository: MasterProfileRepository
    @Mock lateinit var masterServiceRepository: MasterServiceRepository
    @Mock lateinit var bookingRepository: BookingRepository

    private val objectMapper: ObjectMapper = JsonMapper.builder().build()
    private val fixedClock = Clock.fixed(Instant.parse("2025-06-01T12:00:00Z"), ZoneOffset.UTC)

    private lateinit var service: IntakeFormService

    private val clientId = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val masterUserId = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val masterId = UUID.fromString("00000000-0000-0000-0000-000000000010")
    private val serviceId = UUID.fromString("00000000-0000-0000-0000-000000000020")
    private val formId = UUID.fromString("00000000-0000-0000-0000-000000000030")
    private val bookingId = UUID.fromString("00000000-0000-0000-0000-000000000040")

    private val clientUser = testUser(id = clientId, role = Role.CLIENT)
    private val masterUser = testUser(id = masterUserId, role = Role.MASTER)

    private fun setId(entity: Any, id: UUID) {
        val field = entity.javaClass.getDeclaredField("id")
        field.isAccessible = true
        field.set(entity, id)
    }

    private fun testMasterProfile(): MasterProfile {
        val profile = MasterProfile(user = masterUser, displayName = "Master", city = "Moscow")
        setId(profile, masterId)
        return profile
    }

    private fun testMasterService(master: MasterProfile = testMasterProfile()): MasterService {
        val ms = MasterService(master = master, name = "Haircut", priceKopecks = 200000, durationMinutes = 60)
        setId(ms, serviceId)
        return ms
    }

    private fun testBooking(
        status: BookingStatus = BookingStatus.CONFIRMED,
        startsAt: Instant = Instant.now(fixedClock).plus(1, ChronoUnit.DAYS),
    ): Booking {
        val master = testMasterProfile()
        val svc = testMasterService(master)
        val booking = Booking(
            client = clientUser,
            master = master,
            service = svc,
            startsAt = startsAt,
            endsAt = startsAt.plus(60, ChronoUnit.MINUTES),
            status = status,
        )
        setId(booking, bookingId)
        return booking
    }

    private fun validQuestions() = listOf(
        IntakeQuestionDto(id = "q1", text = "Any allergies?", type = IntakeQuestionType.TEXT, required = true, maxLength = 500),
        IntakeQuestionDto(id = "q2", text = "First time?", type = IntakeQuestionType.BOOLEAN, required = true),
        IntakeQuestionDto(id = "q3", text = "Hair length", type = IntakeQuestionType.CHOICE, required = false, options = listOf("Short", "Medium", "Long")),
    )

    private fun validCreateDto() = CreateIntakeFormDto(
        serviceId = serviceId,
        name = "Pre-visit questionnaire",
        questions = validQuestions(),
    )

    @BeforeEach
    fun setUp() {
        service = IntakeFormService(
            intakeFormRepository = intakeFormRepository,
            intakeResponseRepository = intakeResponseRepository,
            masterProfileRepository = masterProfileRepository,
            masterServiceRepository = masterServiceRepository,
            bookingRepository = bookingRepository,
            objectMapper = objectMapper,
            clock = fixedClock,
        )
    }

    @Test
    fun `create_success`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterSvc)
        whenever(intakeFormRepository.save(any<IntakeForm>())).thenAnswer { invocation ->
            val form = invocation.getArgument<IntakeForm>(0)
            setId(form, formId)
            form
        }

        val result = service.create(masterUser, validCreateDto())

        assertEquals(formId, result.id)
        assertEquals("Pre-visit questionnaire", result.name)
        assertEquals(3, result.questions.size)
        assertTrue(result.active)
        verify(intakeFormRepository).save(any<IntakeForm>())
    }

    @Test
    fun `create_onePerService_conflict`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterSvc)
        whenever(intakeFormRepository.save(any<IntakeForm>())).thenThrow(DataIntegrityViolationException("unique"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.create(masterUser, validCreateDto())
        }
        assertTrue(ex.message!!.contains("уже существует"))
    }

    @Test
    fun `create_maxTenQuestions`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterSvc)

        val questions = (1..11).map {
            IntakeQuestionDto(id = "q$it", text = "Question $it", type = IntakeQuestionType.TEXT, required = false)
        }
        val dto = CreateIntakeFormDto(serviceId = serviceId, name = "Too many", questions = questions)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.create(masterUser, dto)
        }
        assertTrue(ex.message!!.contains("1-10"))
    }

    @Test
    fun `create_uniqueQuestionIds`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterSvc)

        val questions = listOf(
            IntakeQuestionDto(id = "q1", text = "Q1", type = IntakeQuestionType.TEXT, required = false),
            IntakeQuestionDto(id = "q1", text = "Q2", type = IntakeQuestionType.TEXT, required = false),
        )
        val dto = CreateIntakeFormDto(serviceId = serviceId, name = "Dupe IDs", questions = questions)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.create(masterUser, dto)
        }
        assertTrue(ex.message!!.contains("уникальными"))
    }

    @Test
    fun `create_choiceNeedsOptions`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterSvc)

        val questions = listOf(
            IntakeQuestionDto(id = "q1", text = "Pick one", type = IntakeQuestionType.CHOICE, required = false, options = listOf("Only")),
        )
        val dto = CreateIntakeFormDto(serviceId = serviceId, name = "Bad choice", questions = questions)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.create(masterUser, dto)
        }
        assertTrue(ex.message!!.contains("2-10"))
    }

    @Test
    fun `create_textMaxLength`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(masterServiceRepository.findByIdAndMasterId(serviceId, masterId)).thenReturn(masterSvc)

        val questions = listOf(
            IntakeQuestionDto(id = "q1", text = "Q", type = IntakeQuestionType.TEXT, required = false, maxLength = 5000),
        )
        val dto = CreateIntakeFormDto(serviceId = serviceId, name = "Bad max", questions = questions)

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.create(masterUser, dto)
        }
        assertTrue(ex.message!!.contains("1-2000"))
    }

    @Test
    fun `update_success`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val form = IntakeForm(master = profile, service = masterSvc, name = "Old", questions = objectMapper.writeValueAsString(validQuestions()))
        setId(form, formId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(intakeFormRepository.findByIdAndMasterId(formId, masterId)).thenReturn(form)
        whenever(intakeFormRepository.save(any<IntakeForm>())).thenAnswer { it.getArgument(0) }

        val updatedQuestions = listOf(
            IntakeQuestionDto(id = "q1", text = "Updated question", type = IntakeQuestionType.TEXT, required = false),
        )
        val dto = CreateIntakeFormDto(serviceId = serviceId, name = "Updated", questions = updatedQuestions)

        val result = service.update(masterUser, formId, dto)

        assertEquals("Updated", result.name)
        assertEquals(1, result.questions.size)
    }

    @Test
    fun `delete_softDelete`() {
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val form = IntakeForm(master = profile, service = masterSvc, name = "Delete me", questions = "[]")
        setId(form, formId)

        whenever(masterProfileRepository.findByUserId(masterUserId)).thenReturn(profile)
        whenever(intakeFormRepository.findByIdAndMasterId(formId, masterId)).thenReturn(form)
        whenever(intakeFormRepository.save(any<IntakeForm>())).thenAnswer { it.getArgument(0) }

        service.delete(masterUser, formId)

        assertFalse(form.isActive)
        verify(intakeFormRepository).save(form)
    }

    @Test
    fun `submitResponse_success`() {
        val booking = testBooking()
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val form = IntakeForm(master = profile, service = masterSvc, name = "Form", questions = objectMapper.writeValueAsString(validQuestions()))
        setId(form, formId)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(intakeFormRepository.findByServiceIdAndIsActiveTrue(serviceId)).thenReturn(form)
        whenever(intakeResponseRepository.save(any<IntakeResponse>())).thenAnswer { invocation ->
            val resp = invocation.getArgument<IntakeResponse>(0)
            setId(resp, UUID.randomUUID())
            resp
        }

        val answers = listOf(
            IntakeAnswerDto(questionId = "q1", textValue = "No allergies"),
            IntakeAnswerDto(questionId = "q2", booleanValue = true),
            IntakeAnswerDto(questionId = "q3", textValue = "Short"),
        )
        val result = service.submitResponse(clientUser, bookingId, SubmitIntakeResponseDto(answers))

        assertNotNull(result.id)
        assertEquals(3, result.questions.size)
        assertEquals(3, result.answers.size)
        verify(intakeResponseRepository).save(any<IntakeResponse>())
    }

    @Test
    fun `submitResponse_storesQuestionsSnapshot`() {
        val booking = testBooking()
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val questionsJson = objectMapper.writeValueAsString(validQuestions())
        val form = IntakeForm(master = profile, service = masterSvc, name = "Form", questions = questionsJson)
        setId(form, formId)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(intakeFormRepository.findByServiceIdAndIsActiveTrue(serviceId)).thenReturn(form)

        val savedCaptor = argumentCaptor<IntakeResponse>()
        whenever(intakeResponseRepository.save(savedCaptor.capture())).thenAnswer { invocation ->
            val resp = invocation.getArgument<IntakeResponse>(0)
            setId(resp, UUID.randomUUID())
            resp
        }

        val answers = listOf(
            IntakeAnswerDto(questionId = "q1", textValue = "None"),
            IntakeAnswerDto(questionId = "q2", booleanValue = false),
        )
        service.submitResponse(clientUser, bookingId, SubmitIntakeResponseDto(answers))

        assertEquals(questionsJson, savedCaptor.firstValue.questionsSnapshot)
    }

    @Test
    fun `submitResponse_requiredValidation`() {
        val booking = testBooking()
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val form = IntakeForm(master = profile, service = masterSvc, name = "Form", questions = objectMapper.writeValueAsString(validQuestions()))
        setId(form, formId)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(intakeFormRepository.findByServiceIdAndIsActiveTrue(serviceId)).thenReturn(form)

        // q1 and q2 are required but not provided
        val answers = listOf(IntakeAnswerDto(questionId = "q3", textValue = "Short"))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.submitResponse(clientUser, bookingId, SubmitIntakeResponseDto(answers))
        }
        assertTrue(ex.message!!.contains("q1"))
    }

    @Test
    fun `submitResponse_choiceValidation`() {
        val booking = testBooking()
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val form = IntakeForm(master = profile, service = masterSvc, name = "Form", questions = objectMapper.writeValueAsString(validQuestions()))
        setId(form, formId)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(intakeFormRepository.findByServiceIdAndIsActiveTrue(serviceId)).thenReturn(form)

        val answers = listOf(
            IntakeAnswerDto(questionId = "q1", textValue = "No"),
            IntakeAnswerDto(questionId = "q2", booleanValue = true),
            IntakeAnswerDto(questionId = "q3", textValue = "ExtraLong"),  // Not in options
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.submitResponse(clientUser, bookingId, SubmitIntakeResponseDto(answers))
        }
        assertTrue(ex.message!!.contains("Недопустимый вариант"))
    }

    @Test
    fun `submitResponse_duplicateSubmit_409`() {
        val booking = testBooking()
        val profile = testMasterProfile()
        val masterSvc = testMasterService(profile)
        val form = IntakeForm(master = profile, service = masterSvc, name = "Form", questions = objectMapper.writeValueAsString(validQuestions()))
        setId(form, formId)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))
        whenever(intakeFormRepository.findByServiceIdAndIsActiveTrue(serviceId)).thenReturn(form)
        whenever(intakeResponseRepository.save(any<IntakeResponse>())).thenThrow(DataIntegrityViolationException("unique"))

        val answers = listOf(
            IntakeAnswerDto(questionId = "q1", textValue = "No"),
            IntakeAnswerDto(questionId = "q2", booleanValue = true),
        )

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.submitResponse(clientUser, bookingId, SubmitIntakeResponseDto(answers))
        }
        assertTrue(ex.message!!.contains("уже отправлен"))
    }

    @Test
    fun `submitResponse_cancelledBooking_400`() {
        val booking = testBooking(status = BookingStatus.CANCELLED)

        whenever(bookingRepository.findById(bookingId)).thenReturn(Optional.of(booking))

        val ex = assertThrows(BusinessRuleException::class.java) {
            service.submitResponse(clientUser, bookingId, SubmitIntakeResponseDto(emptyList()))
        }
        assertTrue(ex.message!!.contains("отменённой"))
    }
}
