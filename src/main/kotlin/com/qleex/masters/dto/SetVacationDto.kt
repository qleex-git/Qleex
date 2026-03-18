package com.qleex.masters.dto

import java.time.LocalDate

data class SetVacationDto(
    val vacationStart: LocalDate? = null,
    val vacationEnd: LocalDate? = null,
)
