package com.qleex.intake.model

data class IntakeQuestion(
    val id: String,
    val text: String,
    val type: IntakeQuestionType,
    val required: Boolean,
    val maxLength: Int? = null,
    val options: List<String>? = null,
)

enum class IntakeQuestionType { TEXT, BOOLEAN, CHOICE }
