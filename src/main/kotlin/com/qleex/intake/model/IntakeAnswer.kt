package com.qleex.intake.model

data class IntakeAnswer(
    val questionId: String,
    val textValue: String? = null,
    val booleanValue: Boolean? = null,
)
