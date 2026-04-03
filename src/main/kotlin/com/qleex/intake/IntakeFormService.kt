package com.qleex.intake

import com.qleex.bookings.enums.BookingStatus
import com.qleex.bookings.repository.BookingRepository
import com.qleex.common.exception.BusinessRuleException
import com.qleex.common.exception.NotFoundException
import com.qleex.intake.dto.CreateIntakeFormDto
import com.qleex.intake.dto.IntakeAnswerDto
import com.qleex.intake.dto.IntakeFormDto
import com.qleex.intake.dto.IntakeQuestionDto
import com.qleex.intake.dto.IntakeResponseDto
import com.qleex.intake.dto.SubmitIntakeResponseDto
import com.qleex.intake.entity.IntakeForm
import com.qleex.intake.entity.IntakeResponse
import com.qleex.intake.model.IntakeQuestionType
import com.qleex.intake.repository.IntakeFormRepository
import com.qleex.intake.repository.IntakeResponseRepository
import com.qleex.masters.repository.MasterProfileRepository
import com.qleex.masters.repository.MasterServiceRepository
import com.qleex.users.entity.User
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.time.Clock
import java.time.Instant
import java.util.UUID

@Service
class IntakeFormService(
    private val intakeFormRepository: IntakeFormRepository,
    private val intakeResponseRepository: IntakeResponseRepository,
    private val masterProfileRepository: MasterProfileRepository,
    private val masterServiceRepository: MasterServiceRepository,
    private val bookingRepository: BookingRepository,
    private val objectMapper: ObjectMapper,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Transactional
    fun create(user: User, dto: CreateIntakeFormDto): IntakeFormDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val serviceId = dto.serviceId ?: throw BusinessRuleException("serviceId обязателен")
        val service = masterServiceRepository.findByIdAndMasterId(serviceId, profile.id!!)
            ?: throw NotFoundException("Услуга не найдена")
        val name = dto.name?.trim() ?: throw BusinessRuleException("name обязателен")
        if (name.isEmpty() || name.length > 100)
            throw BusinessRuleException("name должен быть от 1 до 100 символов")

        validateQuestions(dto.questions)

        val questionsJson = objectMapper.writeValueAsString(dto.questions)
        val form = IntakeForm(
            master = profile,
            service = service,
            name = name,
            questions = questionsJson,
        )
        try {
            intakeFormRepository.save(form)
        } catch (e: DataIntegrityViolationException) {
            throw BusinessRuleException("Форма приёма уже существует для этой услуги")
        }
        return IntakeFormDto.from(form, objectMapper)
    }

    @Transactional
    fun update(user: User, formId: UUID, dto: CreateIntakeFormDto): IntakeFormDto {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val form = intakeFormRepository.findByIdAndMasterId(formId, profile.id!!)
            ?: throw NotFoundException("Форма приёма не найдена")
        val name = dto.name?.trim() ?: throw BusinessRuleException("name обязателен")
        if (name.isEmpty() || name.length > 100)
            throw BusinessRuleException("name должен быть от 1 до 100 символов")

        validateQuestions(dto.questions)

        form.name = name
        form.questions = objectMapper.writeValueAsString(dto.questions)
        form.updatedAt = Instant.now(clock)
        intakeFormRepository.save(form)
        return IntakeFormDto.from(form, objectMapper)
    }

    @Transactional
    fun delete(user: User, formId: UUID) {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        val form = intakeFormRepository.findByIdAndMasterId(formId, profile.id!!)
            ?: throw NotFoundException("Форма приёма не найдена")
        form.isActive = false
        form.updatedAt = Instant.now(clock)
        intakeFormRepository.save(form)
    }

    @Transactional(readOnly = true)
    fun list(user: User): List<IntakeFormDto> {
        val profile = masterProfileRepository.findByUserId(user.id!!)
            ?: throw NotFoundException("Профиль мастера не найден")
        return intakeFormRepository.findByMasterIdAndIsActiveTrue(profile.id!!)
            .map { IntakeFormDto.from(it, objectMapper) }
    }

    @Transactional(readOnly = true)
    fun getFormForBooking(user: User, bookingId: UUID): IntakeFormDto? {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.client.id != user.id) throw NotFoundException("Запись не найдена")
        val form = intakeFormRepository.findByServiceIdAndIsActiveTrue(booking.service.id!!)
            ?: return null
        return IntakeFormDto.from(form, objectMapper)
    }

    @Transactional
    fun submitResponse(user: User, bookingId: UUID, dto: SubmitIntakeResponseDto): IntakeResponseDto {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.client.id != user.id) throw NotFoundException("Запись не найдена")
        if (booking.status == BookingStatus.CANCELLED)
            throw BusinessRuleException("Невозможно отправить форму для отменённой записи")
        if (booking.status !in listOf(BookingStatus.PENDING, BookingStatus.CONFIRMED))
            throw BusinessRuleException("Форму можно отправить только для ожидающих или подтверждённых записей")
        val now = Instant.now(clock)
        if (!now.isBefore(booking.startsAt))
            throw BusinessRuleException("Форму необходимо отправить до начала приёма")

        val form = intakeFormRepository.findByServiceIdAndIsActiveTrue(booking.service.id!!)
            ?: throw NotFoundException("Нет формы приёма для этой услуги")

        val questions: List<IntakeQuestionDto> = objectMapper.readValue(
            form.questions,
            objectMapper.typeFactory.constructCollectionType(List::class.java, IntakeQuestionDto::class.java),
        )
        validateAnswers(questions, dto.answers)

        val response = IntakeResponse(
            booking = booking,
            form = form,
            questionsSnapshot = form.questions,
            answers = objectMapper.writeValueAsString(dto.answers),
            submittedAt = now,
        )
        try {
            intakeResponseRepository.save(response)
        } catch (e: DataIntegrityViolationException) {
            throw BusinessRuleException("Ответ уже отправлен для этой записи")
        }
        return IntakeResponseDto.from(response, objectMapper)
    }

    @Transactional(readOnly = true)
    fun getResponseForMaster(user: User, bookingId: UUID): IntakeResponseDto? {
        val booking = bookingRepository.findById(bookingId)
            .orElseThrow { NotFoundException("Запись не найдена") }
        if (booking.master.user.id != user.id) throw NotFoundException("Запись не найдена")
        val response = intakeResponseRepository.findByBookingId(bookingId) ?: return null
        return IntakeResponseDto.from(response, objectMapper)
    }

    private fun validateQuestions(questions: List<IntakeQuestionDto>) {
        if (questions.isEmpty() || questions.size > 10)
            throw BusinessRuleException("Форма приёма должна содержать 1-10 вопросов")

        val ids = questions.mapNotNull { it.id }
        if (ids.size != ids.toSet().size)
            throw BusinessRuleException("ID вопросов должны быть уникальными")

        for (q in questions) {
            if (q.id.isNullOrBlank()) throw BusinessRuleException("Каждый вопрос должен иметь id")
            val text = q.text?.trim() ?: throw BusinessRuleException("Каждый вопрос должен иметь текст")
            if (text.isEmpty() || text.length > 300)
                throw BusinessRuleException("Текст вопроса должен быть 1-300 символов")
            val type = q.type ?: throw BusinessRuleException("Каждый вопрос должен иметь тип")

            when (type) {
                IntakeQuestionType.TEXT -> {
                    if (q.maxLength != null && (q.maxLength < 1 || q.maxLength > 2000))
                        throw BusinessRuleException("TEXT maxLength должен быть 1-2000")
                }
                IntakeQuestionType.BOOLEAN -> {
                    if (q.maxLength != null) throw BusinessRuleException("Вопросы типа BOOLEAN не могут иметь maxLength")
                    if (!q.options.isNullOrEmpty()) throw BusinessRuleException("Вопросы типа BOOLEAN не могут иметь варианты ответов")
                }
                IntakeQuestionType.CHOICE -> {
                    if (q.options.isNullOrEmpty() || q.options.size < 2 || q.options.size > 10)
                        throw BusinessRuleException("Вопросы типа CHOICE должны иметь 2-10 вариантов")
                    if (q.options.any { it.isBlank() })
                        throw BusinessRuleException("Варианты CHOICE не должны быть пустыми")
                    if (q.options.size != q.options.toSet().size)
                        throw BusinessRuleException("Варианты CHOICE должны быть уникальными")
                }
            }
        }
    }

    private fun validateAnswers(questions: List<IntakeQuestionDto>, answers: List<IntakeAnswerDto>) {
        val answerMap = answers.associateBy { it.questionId }

        for (q in questions) {
            val answer = answerMap[q.id]
            if (q.required && answer == null)
                throw BusinessRuleException("На обязательный вопрос '${q.id}' не дан ответ")
            if (answer == null) continue

            when (q.type) {
                IntakeQuestionType.TEXT -> {
                    val text = answer.textValue
                    if (q.required && text.isNullOrBlank())
                        throw BusinessRuleException("Обязательный вопрос TEXT '${q.id}' должен иметь текстовое значение")
                    if (text != null && q.maxLength != null && text.length > q.maxLength)
                        throw BusinessRuleException("Ответ на '${q.id}' превышает максимальную длину ${q.maxLength}")
                }
                IntakeQuestionType.BOOLEAN -> {
                    if (answer.booleanValue == null)
                        throw BusinessRuleException("Вопрос BOOLEAN '${q.id}' должен иметь булево значение")
                }
                IntakeQuestionType.CHOICE -> {
                    val value = answer.textValue
                    if (value.isNullOrBlank())
                        throw BusinessRuleException("Вопрос CHOICE '${q.id}' должен иметь текстовое значение")
                    if (value !in (q.options ?: emptyList()))
                        throw BusinessRuleException("Недопустимый вариант для вопроса CHOICE '${q.id}'")
                }
                null -> throw BusinessRuleException("У вопроса '${q.id}' не указан тип")
            }
        }
    }
}
