package com.qleex.intake.dto

import com.qleex.intake.entity.IntakeForm
import com.qleex.intake.entity.IntakeResponse
import com.qleex.intake.model.IntakeQuestionType
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

data class IntakeFormDto(
    val id: UUID,
    val serviceId: UUID,
    val name: String,
    val questions: List<IntakeQuestionDto>,
    val active: Boolean,
) {
    companion object {
        fun from(f: IntakeForm, mapper: ObjectMapper): IntakeFormDto {
            val questions: List<IntakeQuestionDto> = mapper.readValue(
                f.questions,
                mapper.typeFactory.constructCollectionType(List::class.java, IntakeQuestionDto::class.java),
            )
            return IntakeFormDto(
                id = f.id!!,
                serviceId = f.service.id!!,
                name = f.name,
                questions = questions,
                active = f.isActive,
            )
        }
    }
}

data class IntakeQuestionDto(
    val id: String? = null,
    val text: String? = null,
    val type: IntakeQuestionType? = null,
    val required: Boolean = false,
    val maxLength: Int? = null,
    val options: List<String>? = null,
)

data class CreateIntakeFormDto(
    val serviceId: UUID? = null,
    @field:NotBlank @field:Size(max = 100) val name: String? = null,
    val questions: List<IntakeQuestionDto> = emptyList(),
)

data class IntakeAnswerDto(
    @field:Size(max = 128)
    val questionId: String? = null,
    @field:Size(max = 2000)
    val textValue: String? = null,
    val booleanValue: Boolean? = null,
)

data class SubmitIntakeResponseDto(
    // Cap matches the service-side per-question loop — anything beyond this
    // is abuse. validateAnswers in IntakeFormService still applies the
    // domain check (required questions, type match) after the list-size
    // gate rejects outsized payloads.
    @field:Valid
    @field:Size(max = 50)
    val answers: List<IntakeAnswerDto> = emptyList(),
)

data class IntakeResponseDto(
    val id: UUID,
    val questions: List<IntakeQuestionDto>,
    val answers: List<IntakeAnswerDto>,
    val submittedAt: Instant,
) {
    companion object {
        fun from(r: IntakeResponse, mapper: ObjectMapper): IntakeResponseDto {
            val questions: List<IntakeQuestionDto> = mapper.readValue(
                r.questionsSnapshot,
                mapper.typeFactory.constructCollectionType(List::class.java, IntakeQuestionDto::class.java),
            )
            val answers: List<IntakeAnswerDto> = mapper.readValue(
                r.answers,
                mapper.typeFactory.constructCollectionType(List::class.java, IntakeAnswerDto::class.java),
            )
            return IntakeResponseDto(
                id = r.id!!,
                questions = questions,
                answers = answers,
                submittedAt = r.submittedAt,
            )
        }
    }
}
